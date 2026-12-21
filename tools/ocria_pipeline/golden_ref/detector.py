"""Text-line detector (`det.onnx`) + adaptive fine pass, faint tokens, tiling & gutter split.

Ported directly from `run-llama/liteparse` (`ocr/ocria/det.rs`, `ocr/ocria/page.rs`).
"""

from __future__ import annotations

import json
import math
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import numpy as np
import onnxruntime as ort

from .img_ops import (
    Quad,
    bounds_of_quad,
    box_points,
    components4,
    min_area_rect,
    order_quad,
    otsu_threshold,
    resize_area,
    rgb_to_gray,
    round_ties_even,
)

SHRINK = 0.3
DET_MERGE = 0.6
ADAPTIVE_MIN_GAIN = 1.15
ADAPTIVE_MIN_TEXT_H = 6.0
DISPLAY_RATIO = 3.0
TILE_MIN_BOXES = 400
TILE_MAX_MEDIAN_H = 15.0
TILE_MIN_TEXT_COVER = 0.15


@dataclass(slots=True)
class AdaptiveConfig:
    min_h: float = 14.0
    target_h: float = 22.0
    max_side: int = 3200
    quantile: float = 0.25
    min_cover: float = 0.003


@dataclass(slots=True)
class FaintConfig:
    thresh: float = 0.1
    max_count: int = 24


def _quad_extent(q: Quad) -> tuple[float, float, float, float]:
    return bounds_of_quad(q)


def _sort_reading(boxes: list[Quad]) -> list[Quad]:
    return sorted(boxes, key=lambda q: (round(q[0][1] / 10.0), q[0][0]))


def merge_collinear(boxes: list[Quad], max_gap_h: float = DET_MERGE) -> list[Quad]:
    """Merge horizontal collinear boxes separated by <= `max_gap_h` line heights."""
    if not boxes:
        return []
    items = []
    for q in boxes:
        x0, y0, x1, y1 = bounds_of_quad(q)
        items.append([x0, y0, x1, y1, max(y1 - y0, 1.0)])
    items.sort(key=lambda b: ((b[1] + b[3]) * 0.5, b[0]))

    merged: list[list[float]] = []
    for cur in items:
        placed = False
        for m in reversed(merged):
            ov = min(m[3], cur[3]) - max(m[1], cur[1])
            mh = min(m[4], cur[4])
            if ov > 0.5 * mh:
                gap = max(cur[0] - m[2], m[0] - cur[2])
                if 0.0 <= gap <= max_gap_h * max(m[4], cur[4]):
                    # Keep same vertical alignment; avoid gluing across large skews
                    m[0] = min(m[0], cur[0])
                    m[1] = min(m[1], cur[1])
                    m[2] = max(m[2], cur[2])
                    m[3] = max(m[3], cur[3])
                    m[4] = max(m[3] - m[1], 1.0)
                    placed = True
                    break
        if not placed:
            merged.append(cur)

    return [[[b[0], b[1]], [b[2], b[1]], [b[2], b[3]], [b[0], b[3]]] for b in merged]


def split_gutters(img: np.ndarray, boxes: list[Quad]) -> list[Quad]:
    """Split long horizontal text boxes that cross a blank vertical column gutter."""
    if not boxes:
        return boxes
    gray = rgb_to_gray(img)
    h_img, w_img = gray.shape
    out: list[Quad] = []
    for q in boxes:
        x0, y0, x1, y1 = bounds_of_quad(q)
        bw = x1 - x0
        bh = max(y1 - y0, 1.0)
        # Check horizontal box with potential multi-column gap >= 2.2 * bh
        ix0 = max(int(math.floor(x0)), 0)
        iy0 = max(int(math.floor(y0)), 0)
        ix1 = min(int(math.ceil(x1)), w_img)
        iy1 = min(int(math.ceil(y1)), h_img)
        if bw < 6.0 * bh or ix1 - ix0 < 20 or iy1 - iy0 < 4:
            out.append(q)
            continue
        sub = gray[iy0:iy1, ix0:ix1]
        thr = min(otsu_threshold(sub), 220)
        col_ink = (sub < thr).any(axis=0)
        min_gap = max(int(math.ceil(2.2 * bh)), 12)
        gaps: list[tuple[int, int]] = []
        run_start: int | None = None
        for cx, has_ink in enumerate(col_ink):
            if not has_ink:
                if run_start is None:
                    run_start = cx
            else:
                if run_start is not None:
                    if run_start > 0 and (cx - run_start) >= min_gap:
                        gaps.append((run_start, cx))
                    run_start = None
        if not gaps:
            out.append(q)
            continue
        cuts = [0] + [(a + b) // 2 for a, b in gaps] + [ix1 - ix0]
        added = False
        for s_idx in range(len(cuts) - 1):
            a, b = cuts[s_idx], cuts[s_idx + 1]
            seg_cols = col_ink[a:b]
            ink_idx = np.where(seg_cols)[0]
            if ink_idx.size == 0:
                continue
            sx0 = float(ix0 + a + int(ink_idx[0])) - 1.0
            sx1 = float(ix0 + a + int(ink_idx[-1]) + 1) + 1.0
            sx0 = max(x0, min(sx0, x1))
            sx1 = min(x1, max(sx1, sx0 + 2.0))
            if sx1 - sx0 >= 3.0:
                out.append([[sx0, y0], [sx1, y0], [sx1, y1], [sx0, y1]])
                added = True
        if not added:
            out.append(q)
    return out


class Detector:
    """ONNX text-line probability detector with adaptive and faint recovery."""

    def __init__(
        self,
        session: ort.InferenceSession,
        long_side: int = 1600,
        thresh: float = 0.55,
        merge: float = DET_MERGE,
        min_score: float = 0.6,
        adaptive: AdaptiveConfig | None = None,
        faint: FaintConfig | None = None,
    ) -> None:
        self.session = session
        self.input_name = session.get_inputs()[0].name
        self.output_name = session.get_outputs()[0].name
        self.long_side = long_side
        self.thresh = thresh
        self.merge = merge
        self.min_score = min_score
        self.adaptive = AdaptiveConfig() if adaptive is None else adaptive
        self.faint = FaintConfig() if faint is None else faint

    @classmethod
    def from_model_dir(
        cls,
        models_dir: Path,
        providers: list[str] | None = None,
        long_side: int = 1600,
        thresh: float | None = None,
        adaptive: AdaptiveConfig | None = None,
        faint: FaintConfig | None = None,
        det_onnx_path: Path | None = None,
    ) -> "Detector":
        meta_path = models_dir / "det.meta.json"
        if thresh is None and meta_path.is_file():
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
            thresh = float(meta.get("thresh", 0.55))
        model_path = det_onnx_path or (models_dir / "det.onnx")
        opts = ort.SessionOptions()
        opts.log_severity_level = 3
        sess = ort.InferenceSession(str(model_path), sess_options=opts, providers=providers or ["CPUExecutionProvider"])
        return cls(
            session=sess,
            long_side=long_side,
            thresh=0.55 if thresh is None else thresh,
            adaptive=adaptive or AdaptiveConfig(),
            faint=faint or FaintConfig(),
        )

    def detect_at(
        self,
        img: np.ndarray,
        long_side: int,
        capture_tensors: dict[str, Any] | None = None,
    ) -> tuple[list[Quad], float, list[Quad]]:
        img_h, img_w = img.shape[:2]
        big = max(img_w, img_h, 1)
        scale = min(1.0, float(long_side) / float(big))
        tw = max(32, round_ties_even(img_w * scale / 32.0) * 32)
        th = max(32, round_ties_even(img_h * scale / 32.0) * 32)
        sx = tw / float(img_w)
        sy = th / float(img_h)
        small = resize_area(img, tw, th)
        # NCHW normalized (v / 127.5 - 1.0)
        x = (small.astype(np.float32) / 127.5) - 1.0
        x = np.transpose(x, (2, 0, 1))[None, ...].copy()
        prob = self.session.run([self.output_name], {self.input_name: x})[0]
        if capture_tensors is not None:
            capture_tensors["det_input"] = x
            capture_tensors["det_prob"] = prob

        pmap = prob[0, 0]
        ph, pw = pmap.shape
        stride = float(th) / float(ph)
        mask = pmap > self.thresh
        boxes: list[Quad] = []

        for comp in components4(mask):
            if len(comp.pixels) < 2:
                continue
            ys = [p[1] for p in comp.pixels]
            xs = [p[0] for p in comp.pixels]
            mean_val = float(np.mean(pmap[ys, xs]))
            if mean_val < self.min_score:
                continue

            rows = comp.y1 - comp.y0 + 1
            span_min = [10**9] * rows
            span_max = [-1] * rows
            for px, py in comp.pixels:
                ri = py - comp.y0
                if px < span_min[ri]:
                    span_min[ri] = px
                if px > span_max[ri]:
                    span_max[ri] = px
            pts: list[tuple[float, float]] = []
            for ri in range(rows):
                lx0, lx1 = span_min[ri], span_max[ri]
                if lx0 > lx1:
                    continue
                fy = float(comp.y0 + ri)
                for cx_f, cy_f in ((float(lx0), fy), (float(lx0), fy + 1.0), (float(lx1 + 1), fy), (float(lx1 + 1), fy + 1.0)):
                    pts.append((cx_f * stride, cy_f * stride))

            (cx, cy), (rw, rh), angle = min_area_rect(np.array(pts, dtype=np.float32))
            w_is_horiz = abs(((angle + 90.0) % 180.0) - 90.0) < 45.0
            kernel_h = rh if w_is_horiz else rw
            line_h = kernel_h / (1.0 - 2.0 * SHRINK)
            pad = SHRINK * line_h
            quad = box_points(((cx, cy), (rw + 2.0 * pad, rh + 2.0 * pad), angle))
            for p in quad:
                p[0] = float(np.clip(p[0] / sx, 0.0, float(img_w)))
                p[1] = float(np.clip(p[1] / sy, 0.0, float(img_h)))
            boxes.append(order_quad(quad))

        if self.merge > 0.0:
            boxes = merge_collinear(boxes, self.merge)
        boxes = _sort_reading(boxes)

        faint: list[Quad] = []
        if self.faint is not None:
            faint = self._extract_faint(pmap, mask, stride, sx, sy, boxes, img_w, img_h)
        return boxes, scale, faint

    def _extract_faint(
        self,
        pmap: np.ndarray,
        mask: np.ndarray,
        stride: float,
        sx: float,
        sy: float,
        boxes: list[Quad],
        img_w: int,
        img_h: int,
    ) -> list[Quad]:
        """Exact port of `det.rs::faint_boxes`: recovers dim narrow cell tokens along level rows."""
        fcfg = self.faint
        assert fcfg is not None
        PAD = 0.35
        line_b = [bounds_of_quad(q) for q in boxes]
        rows = [
            b
            for q, b in zip(boxes, line_b)
            if abs(q[1][1] - q[0][1]) <= 0.1 * max(b[2] - b[0], 1e-3)
        ]
        if not rows:
            return []

        weak = pmap > fcfg.thresh
        if not np.any(weak):
            return []
        cands: list[tuple[float, Quad]] = []
        for comp in components4(weak):
            if not comp.pixels:
                continue
            in_line = False
            for px, py in comp.pixels:
                if not mask[py, px]:
                    continue
                cx = ((float(px) + 0.5) * stride) / sx
                cy = ((float(py) + 0.5) * stride) / sy
                if any(lx0 <= cx <= lx1 and ly0 <= cy <= ly1 for lx0, ly0, lx1, ly1 in line_b):
                    in_line = True
                    break
            if in_line:
                continue

            fx0 = float(comp.x0) * stride / sx
            fy0 = float(comp.y0) * stride / sy
            fx1 = float(comp.x1 + 1) * stride / sx
            fy1 = float(comp.y1 + 1) * stride / sy
            fcy = 0.5 * (fy0 + fy1)

            row_hits = [
                r for r in rows
                if r[1] + 0.25 * (r[3] - r[1]) <= fcy <= r[3] - 0.25 * (r[3] - r[1])
            ]
            if not row_hits:
                continue
            row_box = min(row_hits, key=lambda r: abs(r[1] + r[3] - 2.0 * fcy))
            rh = row_box[3] - row_box[1]
            if (fy1 - fy0) > 0.8 * rh or (fx1 - fx0) > 1.5 * rh:
                continue

            bx0 = max(0.0, fx0 - PAD * rh)
            bx1 = min(float(img_w), fx1 + PAD * rh)
            by0 = max(0.0, row_box[1])
            by1 = min(float(img_h), row_box[3])
            area = max((bx1 - bx0) * (by1 - by0), 1e-6)
            covered = any(
                max(0.0, min(bx1, l2) - max(bx0, l0)) * max(0.0, min(by1, l3) - max(by0, l1)) > 0.2 * area
                for l0, l1, l2, l3 in line_b
            )
            if covered:
                continue

            ys = [p[1] for p in comp.pixels]
            xs = [p[0] for p in comp.pixels]
            peak = float(np.max(pmap[ys, xs]))
            cands.append((peak, [[bx0, by0], [bx1, by0], [bx1, by1], [bx0, by1]]))
        cands.sort(key=lambda t: -t[0])
        return [q for _, q in cands[: fcfg.max_count]]

    def _adaptive_scale(self, boxes: list[Quad], s1: float, img_w: int, img_h: int) -> int | None:
        ac = self.adaptive
        if ac is None or len(boxes) < 8:
            return None
        lens_hs = []
        small_area = 0.0
        for q in boxes:
            x0, y0, x1, y1 = bounds_of_quad(q)
            h_in = (y1 - y0) * s1
            w_in = (x1 - x0) * s1
            if h_in < ADAPTIVE_MIN_TEXT_H:
                continue
            lens_hs.append((w_in, h_in))
            if h_in < ac.min_h:
                small_area += (x1 - x0) * (y1 - y0)
        if len(lens_hs) < 8:
            return None
        cover = small_area / float(max(img_w * img_h, 1))
        if cover < ac.min_cover:
            return None
        lens_hs.sort(key=lambda t: t[1])
        total_w = sum(w for w, _ in lens_hs)
        target_w = total_w * ac.quantile
        acc = 0.0
        qh = lens_hs[-1][1]
        for w, h in lens_hs:
            acc += w
            if acc >= target_w:
                qh = h
                break
        if qh >= ac.min_h:
            return None
        big = max(img_w, img_h)
        new_long = min(big, ac.max_side, int(round(self.long_side * (ac.target_h / max(qh, 1.0)))))
        if new_long < int(round(self.long_side * ADAPTIVE_MIN_GAIN)):
            return None
        return new_long

    def detect_with_faint(
        self,
        img: np.ndarray,
        capture_tensors: dict[str, Any] | None = None,
    ) -> tuple[list[Quad], list[Quad]]:
        img_h, img_w = img.shape[:2]
        b1, s1, f1 = self.detect_at(img, self.long_side, capture_tensors=capture_tensors)
        new_side = self._adaptive_scale(b1, s1, img_w, img_h)
        if new_side is None:
            return b1, f1
        b2, _, f2 = self.detect_at(img, new_side, capture_tensors=None)
        merged = self._merge_scales(b1, b2)
        return merged, f2 or f1

    @staticmethod
    def _merge_scales(coarse: list[Quad], fine: list[Quad]) -> list[Quad]:
        if not coarse:
            return fine
        if not fine:
            return coarse
        hs = sorted(bounds_of_quad(q)[3] - bounds_of_quad(q)[1] for q in fine)
        med_h = hs[len(hs) // 2] if hs else 16.0
        keep = list(fine)
        fb = [bounds_of_quad(q) for q in fine]
        for q in coarse:
            x0, y0, x1, y1 = bounds_of_quad(q)
            h = y1 - y0
            area = max((x1 - x0) * h, 1.0)
            ov_sum = 0.0
            for fx0, fy0, fx1, fy1 in fb:
                iw = max(0.0, min(x1, fx1) - max(x0, fx0))
                ih = max(0.0, min(y1, fy1) - max(y0, fy0))
                ov_sum += iw * ih
            if h >= DISPLAY_RATIO * med_h and ov_sum < 0.7 * area:
                keep.append(q)
            elif ov_sum < 0.1 * area:
                keep.append(q)
        return _sort_reading(keep)

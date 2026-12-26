"""Full 17-stage OCRia-nano-1.5 Golden Reference Engine.

Connects Page Rendering, Image Preprocessing, Detection, Rectification, Routing,
48px Recognition, CTC Decoding, Unicode Handling, Coordinate Reconstruction,
PDF Native+OCR Merge, LayoutNet, Reading Order, AxialGridHead, and Structured Output.
"""

from __future__ import annotations

import json
import math
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

import numpy as np
import onnxruntime as ort
import pymupdf

from .detector import AdaptiveConfig, Detector, FaintConfig, split_gutters
from .img_ops import (
    Quad,
    bounds_of_quad,
    crop_quad,
    looks_sideways,
    reading_frame,
    rgb_to_gray,
)
from .router_and_rec import (
    GROUPS,
    RecognizedLine,
    Recognizer,
    Router,
    clean_latin,
    is_junk,
    is_short_token,
    is_table_symbol,
    latin_letters,
    majority_group,
    script_chars,
)
from .table_pipeline import (
    DEFAULT_IMG_SIDE,
    AxialGridHead,
    LayoutUnit,
    build_layout_blocks,
    decode_tables_from_logits,
    detect_rules,
    input_with_side,
    pair_rule_features,
    unit_features,
)

DEFAULT_OCRIA_DPI = 250.0
MAX_OCR_RENDER_LONG_EDGE_PX = 4096.0


@dataclass(slots=True)
class OcriaOptions:
    long_side: int = 1600
    det_thresh: float | None = None
    det_merge: float = 0.6
    adaptive: bool = True
    faint: bool = True
    rescue: bool = True
    apply_clean_latin: bool = True
    run_layout: bool = True
    dpi: float = DEFAULT_OCRIA_DPI
    enable_optional_cjk_rtl: bool = True


@dataclass(slots=True)
class WordBox:
    text: str
    bbox_px: list[float]


@dataclass(slots=True)
class OcrLineOutput:
    text: str
    conf: float
    group: str
    quad_px: Quad
    bbox_px: list[float]
    bbox_pt: list[float]
    words: list[WordBox] = field(default_factory=list)
    from_faint: bool = False
    is_table_sym: bool = False


@dataclass(slots=True)
class TableOutput:
    n_rows: int
    n_cols: int
    head_rows: list[int]
    bbox_pt: list[float]
    html: str
    cells: list[dict[str, Any]]


@dataclass(slots=True)
class PageOcrOutcome:
    page_number: int
    width_pt: float
    height_pt: float
    dpi: float
    flipped_180: bool
    sideways: bool
    group_share: list[float]
    orient_share: list[float]
    ocr_lines: list[OcrLineOutput]
    native_units_count: int
    merged_units_count: int
    tables: list[TableOutput]
    layout_blocks: list[dict[str, Any]]
    text: str
    markdown: str
    warnings: list[str] = field(default_factory=list)


def _overlaps_existing(box_pt: list[float], native_boxes: list[list[float]]) -> bool:
    bw = max(box_pt[2] - box_pt[0], 1e-3)
    bh = max(box_pt[3] - box_pt[1], 1e-3)
    ba = bw * bh
    for nb in native_boxes:
        iw = max(0.0, min(box_pt[2], nb[2]) - max(box_pt[0], nb[0]))
        ih = max(0.0, min(box_pt[3], nb[3]) - max(box_pt[1], nb[1]))
        if iw <= 0.0 or ih <= 0.0:
            continue
        inter = iw * ih
        na = max((nb[2] - nb[0]) * (nb[3] - nb[1]), 1e-3)
        if inter / min(ba, na) >= 0.45:
            return True
    return False


class OcriaReferenceEngine:
    """Complete OCRia-nano-1.5 engine over ONNX Runtime + TNET AxialGridHead."""

    def __init__(
        self,
        models_dir: Path,
        options: OcriaOptions | None = None,
        providers: list[str] | None = None,
        model_overrides: dict[str, Path] | None = None,
        axial_head_override: AxialGridHead | None = None,
    ) -> None:
        self.models_dir = Path(models_dir)
        self.opts = options or OcriaOptions()
        self.providers = providers or ["CPUExecutionProvider"]
        overrides = model_overrides or {}

        self.detector = Detector.from_model_dir(
            self.models_dir,
            providers=self.providers,
            long_side=self.opts.long_side,
            thresh=self.opts.det_thresh,
            adaptive=AdaptiveConfig() if self.opts.adaptive else None,
            faint=FaintConfig() if self.opts.faint else None,
            det_onnx_path=overrides.get("det.onnx"),
        )
        self.detector.merge = self.opts.det_merge
        self.router = Router.from_model_dir(
            self.models_dir,
            providers=self.providers,
            onnx_path=overrides.get("router.onnx"),
        )

        self.recognizers: dict[str, Recognizer] = {}
        for grp in ("latin", "world"):
            self.recognizers[grp] = Recognizer.from_model_dir(
                self.models_dir,
                group=grp,
                providers=self.providers,
                onnx_path=overrides.get(f"rec_{grp}.onnx"),
            )
        if self.opts.enable_optional_cjk_rtl:
            for grp in ("cjk", "rtl"):
                p = overrides.get(f"rec_{grp}.onnx") or (self.models_dir / f"rec_{grp}.onnx")
                if p.is_file():
                    self.recognizers[grp] = Recognizer.from_model_dir(
                        self.models_dir,
                        group=grp,
                        providers=self.providers,
                        onnx_path=p,
                    )

        self.tablenet_sess: ort.InferenceSession | None = None
        self.tablenet_img_side = DEFAULT_IMG_SIDE
        self.axial_head: AxialGridHead | None = axial_head_override

        tn_path = overrides.get("tablenet.onnx") or (self.models_dir / "tablenet.onnx")
        if self.opts.run_layout and tn_path.is_file():
            sopts = ort.SessionOptions()
            sopts.log_severity_level = 3
            self.tablenet_sess = ort.InferenceSession(str(tn_path), sess_options=sopts, providers=self.providers)
            meta = self.tablenet_sess.get_modelmeta().custom_metadata_map
            if "liteparse.tablenet" in meta:
                hdr = json.loads(meta["liteparse.tablenet"])
                self.tablenet_img_side = int(hdr.get("cfg", {}).get("img", {}).get("side", DEFAULT_IMG_SIDE))
        ax_path = self.models_dir / "tablenet_axial.bin"
        if self.opts.run_layout and self.axial_head is None and ax_path.is_file():
            self.axial_head, _ = AxialGridHead.from_tnet_bin(ax_path)

    def _rec_for(self, gi: int) -> Recognizer:
        gname = GROUPS[gi]
        if gname in self.recognizers:
            return self.recognizers[gname]
        return self.recognizers["world"] if gi != 0 else self.recognizers["latin"]

    def _read_lines(
        self,
        img: np.ndarray,
        boxes: list[Quad],
        capture_tensors: dict[str, Any] | None = None,
    ) -> tuple[list[int], list[RecognizedLine], bool, list[float], list[float]]:
        if not boxes:
            return [], [], False, [0.0, 0.0, 0.0, 0.0], [1.0, 0.0, 0.0, 0.0]

        crops = [crop_quad(img, q) for q in boxes]
        groups, flip, share, orient_share = self.router.route(crops, capture_tensors=capture_tensors)
        if flip:
            crops = [np.ascontiguousarray(np.rot90(c, 2)) for c in crops]

        n = len(crops)
        out: list[RecognizedLine] = [RecognizedLine("", 0.0, []) for _ in range(n)]
        for gi in range(len(GROUPS)):
            idxs = [i for i in range(n) if groups[i] == gi]
            if not idxs:
                continue
            sub_crops = [crops[i] for i in idxs]
            reads = self._rec_for(gi).read(sub_crops, capture_tensors=capture_tensors)
            for i, rd in zip(idxs, reads):
                out[i] = rd

        dom = majority_group(groups)
        KEEP_CONF = 0.75
        if self.opts.rescue and dom == 0:
            RESCUE_CONF = 0.75
            RESCUE_MARGIN = 0.15
            RESCUE_SHARE = 0.2
            lat = [i for i in range(n) if groups[i] == dom]
            if lat and any(s >= RESCUE_SHARE for s in share[1:]):
                lat_conf = sum(out[i].conf for i in lat) / float(len(lat))
                if lat_conf < RESCUE_CONF:
                    sample = lat[:40]
                    best_gi: int | None = None
                    best_conf = lat_conf + RESCUE_MARGIN
                    for gi in range(1, len(GROUPS)):
                        if share[gi] < RESCUE_SHARE:
                            continue
                        reads_s = self._rec_for(gi).read([crops[i] for i in sample])
                        mc = sum(r.conf for r in reads_s) / float(max(len(reads_s), 1))
                        if mc >= best_conf:
                            best_gi = gi
                            best_conf = mc
                    if best_gi is not None:
                        full_reads = self._rec_for(best_gi).read([crops[i] for i in lat])
                        for i, rd in zip(lat, full_reads):
                            if not (out[i].conf >= KEEP_CONF and out[i].conf >= rd.conf):
                                out[i] = rd
                                groups[i] = best_gi
                        dom = best_gi

            if dom == 0:
                LINE_MARGIN = 0.1
                LINE_SHARE = 0.15
                LINE_CONF = 0.8
                for gi in range(1, len(GROUPS)):
                    if share[gi] < LINE_SHARE:
                        continue
                    weak = [i for i in range(n) if groups[i] == 0]
                    if not weak:
                        break
                    reads_w = self._rec_for(gi).read([crops[i] for i in weak])
                    for i, rd in zip(weak, reads_w):
                        if (
                            rd.conf >= out[i].conf + LINE_MARGIN
                            and rd.conf >= LINE_CONF
                            and script_chars(gi, rd.text) >= 3
                            and script_chars(gi, rd.text) > latin_letters(rd.text)
                        ):
                            out[i] = rd
                            groups[i] = gi

        return groups, out, flip, share, orient_share

    def _run_layout_and_tables(
        self,
        gray_img: np.ndarray,
        units: list[LayoutUnit],
        wh_pt: tuple[float, float],
        dpi: float,
        capture_tensors: dict[str, Any] | None = None,
    ) -> tuple[list[TableOutput], list[dict[str, Any]]]:
        n = len(units)
        if self.tablenet_sess is None or n < 2 or sum(len(u.text) for u in units) < 20:
            return [], []

        scale_pt_to_px = dpi / 72.0
        rules = detect_rules(gray_img, scale_pt_to_px)
        feats = unit_features(units, wh_pt, rules)[None, :, :]  # [1, N, 68]
        pboxes = [u.pbox for u in units]
        pairf = pair_rule_features(np.asarray(pboxes, dtype=np.float32), rules)[None, :, :, :]  # [1, N, N, 2]
        mask = np.ones((1, n), dtype=bool)
        img_canvas, img_boxes, img_valid = input_with_side(
            gray_img, pboxes, dpi=dpi, side=self.tablenet_img_side
        )

        feed = {
            "feats": feats,
            "mask": mask,
            "pairf": pairf,
            "image": img_canvas,
            "boxes": img_boxes,
            "valid": img_valid,
        }
        out_names = [o.name for o in self.tablenet_sess.get_outputs()]
        raw_out = dict(zip(out_names, self.tablenet_sess.run(out_names, feed)))
        if capture_tensors is not None:
            capture_tensors["tablenet_feats"] = feats
            capture_tensors["tablenet_valid"] = img_valid
            for k, v in raw_out.items():
                capture_tensors[f"tablenet_{k}"] = v

        node_l = raw_out["node"][0]       # [N, 2]
        pair_l = raw_out["pair"][0]       # [5, N, N]
        cls_l = raw_out["cls"][0]         # [N, 13]
        order_l = raw_out.get("order")
        order_2d = order_l[0] if order_l is not None else None
        x_emb = raw_out.get("x")
        x_2d = x_emb[0] if x_emb is not None else None

        decoded_tables = decode_tables_from_logits(
            units=units,
            node_logits=node_l,
            pair_logits=pair_l,
            axial_head=self.axial_head,
            x_emb=x_2d,
            capture_tensors=capture_tensors,
        )
        tables_out = [
            TableOutput(
                n_rows=t.n_rows,
                n_cols=t.n_cols,
                head_rows=t.head_rows,
                bbox_pt=t.bbox,
                html=t.to_html(),
                cells=[asdict(c) for c in t.cells],
            )
            for t in decoded_tables
        ]
        blocks = build_layout_blocks(units, pair_l, cls_l, order_2d)
        return tables_out, blocks

    def run_image(
        self,
        img_rgb: np.ndarray,
        dpi: float = 72.0,
        native_units: list[LayoutUnit] | None = None,
        page_number: int = 1,
        capture_tensors: dict[str, Any] | None = None,
    ) -> PageOcrOutcome:
        """Execute full 17-stage OCR + Layout + Table pipeline on an RGB uint8 image."""
        img_h, img_w = img_rgb.shape[:2]
        pt_scale = 72.0 / float(dpi)
        w_pt = float(img_w) * pt_scale
        h_pt = float(img_h) * pt_scale

        # Stages 3-4: Line detection + gutter split
        main_boxes, faint_boxes = self.detector.detect_with_faint(img_rgb, capture_tensors=capture_tensors)
        main_boxes = split_gutters(img_rgb, main_boxes)

        # Filter faint boxes too close to main boxes
        filtered_faint: list[Quad] = []
        main_bounds = [bounds_of_quad(q) for q in main_boxes]
        for fq in faint_boxes:
            fx0, fy0, fx1, fy1 = bounds_of_quad(fq)
            if not any(
                min(fx1, mx1) > max(fx0, mx0) and min(fy1, my1) > max(fy0, my0)
                for mx0, my0, mx1, my1 in main_bounds
            ):
                filtered_faint.append(fq)

        # Stages 5-8: Rectification, Routing, 48px Recognition, CTC Decode on main boxes
        groups, reads, flip, share, orient_share = self._read_lines(
            img_rgb, main_boxes, capture_tensors=capture_tensors
        )
        sideways = looks_sideways(main_boxes)
        dom_gi = majority_group(groups) if groups else 0

        # Faint short tokens bypass router (too short for script router) & use page dominant recognizer
        all_boxes = list(main_boxes)
        all_groups = list(groups)
        all_reads = list(reads)
        is_faint_flag = [False] * len(main_boxes)
        if filtered_faint and not flip:
            FAINT_CONF = 0.9
            faint_crops = [crop_quad(img_rgb, fq) for fq in filtered_faint]
            faint_reads = self._rec_for(dom_gi).read(faint_crops)
            for fq, rd in zip(filtered_faint, faint_reads):
                ftxt = clean_latin(rd.text) if self.opts.apply_clean_latin and dom_gi in (0, 3) else rd.text
                if (rd.conf >= FAINT_CONF and is_short_token(ftxt)) or is_table_symbol(ftxt, rd.conf):
                    all_boxes.append(fq)
                    all_groups.append(dom_gi)
                    all_reads.append(RecognizedLine(text=ftxt, conf=rd.conf, word_spans=[]))
                    is_faint_flag.append(True)

        # Stages 9-10: Unicode cleaning, word coordinate reconstruction, junk filter
        ocr_lines: list[OcrLineOutput] = []
        for idx, (q, gi, rd, from_faint) in enumerate(zip(all_boxes, all_groups, all_reads, is_faint_flag)):
            txt = rd.text.strip()
            if not txt:
                continue
            if not from_faint and self.opts.apply_clean_latin and gi in (0, 3):
                txt = clean_latin(txt)
            sym = is_table_symbol(txt, rd.conf)
            if is_junk(txt, rd.conf) and not sym:
                continue

            x0, y0, x1, y1 = bounds_of_quad(q)
            wboxes: list[WordBox] = []
            parts = txt.split()
            for p_txt, (s0, s1) in zip(parts, rd.word_spans):
                wx0 = x0 + s0 * (x1 - x0)
                wx1 = x0 + s1 * (x1 - x0)
                wboxes.append(WordBox(text=p_txt, bbox_px=[wx0, y0, wx1, y1]))

            ocr_lines.append(
                OcrLineOutput(
                    text=txt,
                    conf=rd.conf,
                    group=GROUPS[gi],
                    quad_px=q,
                    bbox_px=[x0, y0, x1, y1],
                    bbox_pt=[x0 * pt_scale, y0 * pt_scale, x1 * pt_scale, y1 * pt_scale],
                    words=wboxes,
                    from_faint=from_faint,
                    is_table_sym=sym,
                )
            )

        # Sort lines in reading frame
        ocr_lines.sort(
            key=lambda ln: (
                round(reading_frame(ln.quad_px, flip, sideways, img_w)[0][1] / 8.0),
                reading_frame(ln.quad_px, flip, sideways, img_w)[0][0],
            )
        )

        # Stage 11: Merge native PDF text units and non-overlapping OCR units
        merged_units: list[LayoutUnit] = list(native_units or [])
        native_boxes_pt = [u.pbox for u in merged_units]
        for ln in ocr_lines:
            if not _overlaps_existing(ln.bbox_pt, native_boxes_pt):
                lh = max(ln.bbox_pt[3] - ln.bbox_pt[1], 1.0)
                merged_units.append(
                    LayoutUnit(
                        bx=list(ln.bbox_pt),
                        pbox=list(ln.bbox_pt),
                        text=ln.text,
                        h=lh,
                        bold=None,
                        minor=False,
                    )
                )

        # Stages 12-16: LayoutNet + AxialGridHead + Table & Reading-Order Reconstruction
        gray = rgb_to_gray(img_rgb)
        tables_out, blocks = self._run_layout_and_tables(
            gray_img=gray,
            units=merged_units,
            wh_pt=(w_pt, h_pt),
            dpi=dpi,
            capture_tensors=capture_tensors,
        )

        # Stage 17: Structured document output
        text_lines = [ln.text for ln in ocr_lines] if not merged_units else [u.text for u in merged_units]
        md_parts: list[str] = []
        if blocks:
            table_idx = 0
            for blk in blocks:
                if blk["class_name"] == "Table" and table_idx < len(tables_out):
                    md_parts.append(tables_out[table_idx].html)
                    table_idx += 1
                elif blk["class_name"] in ("Title", "Heading"):
                    prefix = "# " if blk["class_name"] == "Title" else "## "
                    md_parts.append(prefix + blk["text"])
                else:
                    md_parts.append(blk["text"])
            while table_idx < len(tables_out):
                md_parts.append(tables_out[table_idx].html)
                table_idx += 1
        else:
            md_parts.extend(ln.text for ln in ocr_lines)
            for tb in tables_out:
                md_parts.append(tb.html)

        return PageOcrOutcome(
            page_number=page_number,
            width_pt=w_pt,
            height_pt=h_pt,
            dpi=dpi,
            flipped_180=flip,
            sideways=sideways,
            group_share=share,
            orient_share=orient_share,
            ocr_lines=ocr_lines,
            native_units_count=len(native_units or []),
            merged_units_count=len(merged_units),
            tables=tables_out,
            layout_blocks=blocks,
            text="\n".join(text_lines),
            markdown="\n\n".join(md_parts),
        )

    def run_pdf_page(
        self,
        pdf_path: Path,
        page_index: int = 0,
        capture_tensors: dict[str, Any] | None = None,
    ) -> PageOcrOutcome:
        """Render a PDF page at OCRia's 250 DPI default, extract native text, and run full pipeline."""
        with pymupdf.open(str(pdf_path)) as doc:
            page = doc[page_index]
            rect = page.rect
            w_pt = float(rect.width)
            h_pt = float(rect.height)
            long_pt = max(w_pt, h_pt, 1.0)
            dpi = min(self.opts.dpi, MAX_OCR_RENDER_LONG_EDGE_PX * 72.0 / long_pt)
            zoom = dpi / 72.0
            pix = page.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), colorspace=pymupdf.csRGB, alpha=False)
            img = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width, 3).copy()

            native_units: list[LayoutUnit] = []
            text_dict = page.get_text("dict")
            for blk in text_dict.get("blocks", []):
                if blk.get("type") != 0:
                    continue
                for line in blk.get("lines", []):
                    for span in line.get("spans", []):
                        stxt = span.get("text", "").strip()
                        if not stxt:
                            continue
                        sb = list(span["bbox"])
                        sh = max(sb[3] - sb[1], 1.0)
                        flags = int(span.get("flags", 0))
                        is_bold = bool(flags & 16)
                        native_units.append(
                            LayoutUnit(
                                bx=sb,
                                pbox=sb,
                                text=stxt,
                                h=sh,
                                bold=is_bold,
                                minor=False,
                            )
                        )

        return self.run_image(
            img_rgb=img,
            dpi=dpi,
            native_units=native_units,
            page_number=page_index + 1,
            capture_tensors=capture_tensors,
        )


def save_golden_fixture(out_dir: Path, name: str, outcome: PageOcrOutcome, tensors: dict[str, Any]) -> Path:
    """Persist structured JSON output and `.npz` tensor fixture inside gitignored `scratch/`."""
    out_dir.mkdir(parents=True, exist_ok=True)
    json_path = out_dir / f"{name}.json"
    npz_path = out_dir / f"{name}_tensors.npz"
    payload = asdict(outcome)
    json_path.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    np.savez_compressed(npz_path, **{k: np.asarray(v) for k, v in tensors.items()})
    return json_path

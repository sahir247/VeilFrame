"""Script/orientation router, bucketed CTC recognizers, Unicode homoglyph cleanup, and filtering.

Ported directly from `run-llama/liteparse` (`ocr/ocria/rec.rs`, `ocr/ocria/page.rs`).
"""

from __future__ import annotations

import json
import math
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np
import onnxruntime as ort
from bidi.algorithm import get_display

from .img_ops import (
    Quad,
    bounds_of_quad,
    resize_area,
    resize_linear,
    rgb_to_gray,
    round_ties_even,
)

H_BASE = 32
STRIDE_DEFAULT = 4
MAX_W_BASE = 1280
BUCKET_W = 128
BATCH_SIZE = 32
ROUTER_H = 32
ROUTER_W = 512

GROUPS = ("latin", "cjk", "rtl", "world")

HOMO_FROM = "аеорсухкіјѕԁԛԝАВЕКМНОРСТХІЈЅΑΒΕΖΗΙΚΜΝΟΡΤΥΧοαν"
HOMO_TO = "aeopcyxkijsdqwABEKMHOPCTXIJSABEZHIKMNOPTYXoav"
HOMO_EXTRA_FROM = "ՍսՕօոհցզաԼՏนทรอบ๐ບນຣ໐၀ဝ"
HOMO_EXTRA_TO = "UuOonhgqwLSunsououusooo"
CYR_FROM = "aceopxyiABCEHKMOPTXYIΑΒΓΕΗΚΜΟΠΡΤΧαο"
CYR_TO = "асеорхуіАВСЕНКМОРТХУІАВГЕНКМОПРТХао"

HOMO_MAP = dict(zip(HOMO_FROM, HOMO_TO)) | dict(zip(HOMO_EXTRA_FROM, HOMO_EXTRA_TO))
CYR_MAP = dict(zip(CYR_FROM, CYR_TO))

DIGIT_ZEROS = (
    0x0660, 0x06F0, 0x0966, 0x09E6, 0x0A66, 0x0AE6, 0x0B66, 0x0BE6, 0x0C66,
    0x0CE6, 0x0D66, 0x0DE6, 0x0E50, 0x0ED0, 0x0F20, 0x1040, 0x1090, 0x17E0,
)

JUNK_CONF = 0.8
SYMBOL_CONF = 0.7


def _softmax(x: np.ndarray, axis: int = -1) -> np.ndarray:
    m = np.max(x, axis=axis, keepdims=True)
    e = np.exp(x - m)
    return e / np.sum(e, axis=axis, keepdims=True)


def _is_rtl_char(ch: str) -> bool:
    cp = ord(ch)
    return (0x0590 <= cp <= 0x08FF) or (0xFB1D <= cp <= 0xFEFF)


def visual_to_logical(text: str) -> str:
    """Reorder visual RTL string to logical Unicode order matching `python-bidi`."""
    return get_display(text, base_dir="R")


def _is_latin_letter(c: str) -> bool:
    if not c.isalpha():
        return False
    cp = ord(c)
    return ("A" <= c <= "Z") or ("a" <= c <= "z") or (0x00C0 <= cp <= 0x024F)


def latin_letters(text: str) -> int:
    return sum(1 for c in text if _is_latin_letter(c))


def script_chars(group: int, text: str) -> int:
    """Count script-specific code points validating recognizer group routing."""
    cnt = 0
    for c in text:
        u = ord(c)
        if group == 0:
            if ("A" <= c <= "Z") or ("a" <= c <= "z") or (0x00C0 <= u <= 0x024F) or (0x0370 <= u <= 0x04FF):
                cnt += 1
        elif group == 1:
            if (0x3040 <= u <= 0x30FF) or (0x3400 <= u <= 0x9FFF) or (0xAC00 <= u <= 0xD7AF) or (0xF900 <= u <= 0xFAFF):
                cnt += 1
        elif group == 2:
            if (0x0590 <= u <= 0x08FF) or (0xFB1D <= u <= 0xFDFF) or (0xFE70 <= u <= 0xFEFF):
                cnt += 1
        else:
            if any(a <= u <= b for a, b in (
                (0x0900, 0x0DFF), (0x0E00, 0x0EFF), (0x0F00, 0x109F),
                (0x10A0, 0x10FF), (0x0530, 0x058F), (0x1200, 0x139F), (0x1780, 0x17FF),
            )):
                cnt += 1
    return cnt


def _latin_lookalike(c: str, upper: bool) -> str | None:
    if c in HOMO_MAP:
        return HOMO_MAP[c]
    if c == "т":
        return "T" if upper else "t"
    if c == "н":
        return "H" if upper else "h"
    if c == "м":
        return "M" if upper else "m"
    if c in ("п", "л"):
        return "n"
    if c == "г":
        return "r"
    return None


def clean_latin(text: str) -> str:
    """Fold non-Latin lookalikes in predominantly Latin text (`page.rs::clean_latin`)."""
    lat = latin_letters(text)
    oth = sum(1 for c in text if c.isalpha() and not _is_latin_letter(c))
    latin_line = lat > 0 and lat >= 2 * oth
    cyr_line = sum(1 for c in text if 0x0400 <= ord(c) <= 0x04FF) > lat

    out_words: list[str] = []
    for word in text.split():
        wl = latin_letters(word)
        wo = sum(1 for c in word if c.isalpha() and not _is_latin_letter(c))
        upper = sum(1 for c in word if c.isupper()) > sum(1 for c in word if c.islower())
        all_lookalike = wo > 0 and all(
            (not c.isalpha())
            or _is_latin_letter(c)
            or (_latin_lookalike(c, upper) is not None and not (0x0370 <= ord(c) <= 0x03FF))
            for c in word
        )
        cg = sum(1 for c in word if 0x0370 <= ord(c) <= 0x04FF)
        fold_cg = cg > 0 and wl >= cg
        fold = latin_line and wo > 0 and (wl >= wo or all_lookalike)

        cyr = sum(1 for c in word if 0x0400 <= ord(c) <= 0x04FF)
        lookalikes_only = all(
            c in CYR_FROM for c in word if c.isalpha() and not (0x0400 <= ord(c) <= 0x04FF)
        )
        to_cyr = (cyr >= 2 and cyr > wl + (cg - cyr)) or (cyr >= 1 and cyr_line and lookalikes_only)

        chars_out = []
        for c in word:
            ch = c
            if to_cyr:
                ch = CYR_MAP.get(c, c)
            elif fold or (fold_cg and 0x0370 <= ord(c) <= 0x04FF):
                ch = _latin_lookalike(c, upper) or c
            u = ord(ch)
            mapped_digit = False
            if latin_line:
                for z in DIGIT_ZEROS:
                    if z <= u < z + 10:
                        chars_out.append(chr(ord("0") + (u - z)))
                        mapped_digit = True
                        break
            if not mapped_digit:
                chars_out.append(ch)
        out_words.append("".join(chars_out))
    return " ".join(out_words)


def is_short_token(text: str) -> bool:
    t = text.strip()
    return bool(t) and len(t) <= 6 and not any(c.isspace() for c in t) and any(c.isalnum() for c in t)


def is_table_symbol(text: str, conf: float) -> bool:
    symbols = "-\u2013\u2014*%#+=/~"
    t = text.strip()
    return conf >= SYMBOL_CONF and (1 <= len(t) <= 3) and all(c in symbols for c in t)


def is_junk(text: str, conf: float) -> bool:
    word_chars = sum(1 for c in text if c.isalnum())
    return word_chars == 0 or (word_chars <= 2 and conf < JUNK_CONF)


def majority_group(groups: list[int]) -> int:
    counts = [0, 0, 0, 0]
    for g in groups:
        counts[g] += 1
    best = 0
    for i in range(1, 4):
        if counts[i] > counts[best]:
            best = i
    return best


class Router:
    """Line script and orientation router (`router.onnx`)."""

    def __init__(self, session: ort.InferenceSession) -> None:
        self.session = session
        self.input_name = session.get_inputs()[0].name
        self.output_names = [o.name for o in session.get_outputs()]

    @classmethod
    def from_model_dir(cls, models_dir: Path, providers: list[str] | None = None, onnx_path: Path | None = None) -> "Router":
        path = onnx_path or (models_dir / "router.onnx")
        opts = ort.SessionOptions()
        opts.log_severity_level = 3
        sess = ort.InferenceSession(str(path), sess_options=opts, providers=providers or ["CPUExecutionProvider"])
        return cls(sess)

    @staticmethod
    def prep_crop(crop: np.ndarray) -> np.ndarray:
        """Prepare [32, 512] grayscale float32 crop tiled horizontally."""
        g = rgb_to_gray(crop)
        h0, w0 = g.shape
        nw = max(1, min(ROUTER_W, round_ties_even(w0 * float(ROUTER_H) / float(max(h0, 1)))))
        resized = resize_area(g, nw, ROUTER_H) if h0 > ROUTER_H else resize_linear(g, nw, ROUTER_H)
        norm = (resized.astype(np.float32) / 127.5) - 1.0
        # Tile modulo width to 512
        if nw == ROUTER_W:
            return norm
        reps = (ROUTER_W + nw - 1) // nw
        tiled = np.tile(norm, (1, reps))[:, :ROUTER_W]
        return tiled.astype(np.float32, copy=False)

    def route(
        self,
        crops: list[np.ndarray],
        capture_tensors: dict[str, Any] | None = None,
    ) -> tuple[list[int], bool, list[float], list[float]]:
        OVERRIDE = 0.9
        MIN_ASPECT = 4.0
        FLIP_MIN_LINES = 3
        FLIP_VOTE = 0.7
        OTHER_SHARE = 0.65

        if not crops:
            return [], False, [0.0, 0.0, 0.0, 0.0], [1.0, 0.0, 0.0, 0.0]

        gp_list: list[np.ndarray] = []
        op_list: list[np.ndarray] = []
        for s_idx in range(0, len(crops), BATCH_SIZE):
            part = crops[s_idx : s_idx + BATCH_SIZE]
            x = np.stack([self.prep_crop(c) for c in part], axis=0)[:, None, :, :].astype(np.float32)
            raw_g, raw_f = self.session.run(self.output_names, {self.input_name: x})
            if capture_tensors is not None and s_idx == 0:
                capture_tensors["router_input"] = x
                capture_tensors["router_group_logits"] = raw_g
                capture_tensors["router_flip_logits"] = raw_f
            pg = _softmax(raw_g, axis=1)
            pf = _softmax(raw_f, axis=1)
            gp_list.append(pg)
            if pf.shape[1] == 4:
                op_list.append(pf)
            else:
                padded = np.zeros((pf.shape[0], 4), dtype=np.float32)
                padded[:, 0] = pf[:, 0]
                padded[:, 2] = pf[:, 1]
                op_list.append(padded)

        gp = np.concatenate(gp_list, axis=0)
        op = np.concatenate(op_list, axis=0)
        widths = np.array([float(c.shape[1]) for c in crops], dtype=np.float64)
        wsum = max(float(np.sum(widths)), 1.0)
        share = ((gp.astype(np.float64) * widths[:, None]).sum(axis=0) / wsum).tolist()
        orient_share = ((op.astype(np.float64) * widths[:, None]).sum(axis=0) / wsum).tolist()

        dom = int(np.argmax(share))
        if dom != 0 and share[dom] <= OTHER_SHARE:
            dom = 0

        groups: list[int] = []
        for p, c in zip(gp, crops):
            own = int(np.argmax(p))
            pmax = float(np.max(p))
            ch, cw = c.shape[:2]
            if own != dom and pmax > OVERRIDE and float(cw) >= MIN_ASPECT * float(max(ch, 1)):
                groups.append(own)
            else:
                groups.append(dom)

        flip = len(crops) >= FLIP_MIN_LINES and orient_share[2] > FLIP_VOTE
        return groups, flip, share, orient_share


@dataclass(slots=True)
class RecognizedLine:
    text: str
    conf: float
    word_spans: list[tuple[float, float]]


class Recognizer:
    """Width-bucketed CTC line recognizer (`rec_<group>.onnx`)."""

    def __init__(
        self,
        group: str,
        session: ort.InferenceSession,
        chars: list[str],
        visual_rtl: bool,
        input_h: int = 48,
        xscale: float = 1.0,
    ) -> None:
        self.group = group
        self.session = session
        self.input_name = session.get_inputs()[0].name
        self.chars = chars
        self.visual_rtl = visual_rtl
        self.input_h = input_h
        self.xscale = xscale

        probe = np.ones((1, 1, input_h, 64), dtype=np.float32)
        ids = session.run(["ids"], {self.input_name: probe})[0]
        steps = max(int(ids.shape[1]), 1)
        self.stride = 64 // steps
        eff_scale = max((float(input_h) * xscale) / float(H_BASE), 1.0)
        self.max_w = max(int(math.ceil(float(MAX_W_BASE) * eff_scale)), MAX_W_BASE)
        self.min_w = max(self.stride * 2, 8)

    @classmethod
    def from_model_dir(
        cls,
        models_dir: Path,
        group: str,
        providers: list[str] | None = None,
        onnx_path: Path | None = None,
    ) -> "Recognizer":
        charset = json.loads((models_dir / f"rec_{group}.charset.json").read_text(encoding="utf-8"))
        meta = json.loads((models_dir / f"rec_{group}.meta.json").read_text(encoding="utf-8"))
        mpath = onnx_path or (models_dir / f"rec_{group}.onnx")
        opts = ort.SessionOptions()
        opts.log_severity_level = 3
        sess = ort.InferenceSession(str(mpath), sess_options=opts, providers=providers or ["CPUExecutionProvider"])
        return cls(
            group=group,
            session=sess,
            chars=charset,
            visual_rtl=bool(meta.get("visual_rtl", False)),
            input_h=int(meta.get("input_h", 48)),
            xscale=float(meta.get("xscale", 1.0)),
        )

    def _prep_line(self, crop: np.ndarray) -> np.ndarray:
        g = rgb_to_gray(crop)
        h0, w0 = g.shape
        nw = round_ties_even(float(w0) * float(self.input_h) * self.xscale / float(max(h0, 1)))
        nw = max(self.min_w, min(self.max_w, nw))
        if h0 > self.input_h:
            return resize_area(g, nw, self.input_h)
        return resize_linear(g, nw, self.input_h)

    def read(
        self,
        crops: list[np.ndarray],
        capture_tensors: dict[str, Any] | None = None,
    ) -> list[RecognizedLine]:
        if not crops:
            return []
        lines = [self._prep_line(c) for c in crops]
        order = sorted(range(len(lines)), key=lambda i: lines[i].shape[1])
        results: list[RecognizedLine] = [RecognizedLine("", 0.0, []) for _ in lines]

        for b_start in range(0, len(order), BATCH_SIZE):
            batch_idx = order[b_start : b_start + BATCH_SIZE]
            maxw = max(lines[i].shape[1] for i in batch_idx)
            w_pad = ((maxw + BUCKET_W - 1) // BUCKET_W) * BUCKET_W
            x = np.ones((len(batch_idx), 1, self.input_h, w_pad), dtype=np.float32)
            for j, li in enumerate(batch_idx):
                lw = lines[li].shape[1]
                x[j, 0, :, :lw] = (lines[li].astype(np.float32) / 127.5) - 1.0

            ids_arr, conf_arr = self.session.run(["ids", "conf"], {self.input_name: x})
            if capture_tensors is not None and b_start == 0:
                capture_tensors[f"rec_{self.group}_input"] = x
                capture_tensors[f"rec_{self.group}_ids"] = ids_arr
                capture_tensors[f"rec_{self.group}_conf"] = conf_arr

            t_all = int(ids_arr.shape[1])
            for j, li in enumerate(batch_idx):
                lw = lines[li].shape[1]
                t_steps = min(lw // self.stride, t_all)
                prev = 0
                chars_out: list[str] = []
                confs: list[float] = []
                spans: list[tuple[int, int]] = []
                in_word = False

                for k in range(t_steps):
                    cid = int(ids_arr[j, k])
                    if cid != 0 and cid != prev:
                        idx = cid - 1
                        if 0 <= idx < len(self.chars):
                            s = self.chars[idx]
                            chars_out.append(s)
                            if not s.strip():
                                in_word = False
                            elif in_word and spans:
                                spans[-1] = (spans[-1][0], k)
                            else:
                                spans.append((k, k))
                                in_word = True
                        confs.append(float(conf_arr[j, k]))
                    prev = cid

                text = "".join(chars_out)
                words: list[tuple[float, float]] = []
                if self.visual_rtl and any(_is_rtl_char(ch) for ch in text):
                    text = visual_to_logical(text)
                else:
                    wl = float(max(lw, 1))
                    px = float(self.stride)
                    for a, b in spans:
                        wx0 = max(0.0, float(a) * px - px) / wl
                        wx1 = min(wl, float(b + 1) * px + px) / wl
                        words.append((wx0, wx1))

                mean_conf = float(sum(confs) / len(confs)) if confs else 0.0
                results[li] = RecognizedLine(text=text, conf=mean_conf, word_spans=words)

        return results


def dedup_tiled(items: list[tuple[dict[str, Any], bool]]) -> list[dict[str, Any]]:
    """Deduplicate overlapping OCR lines across dense image tiles (`page.rs::dedup_tiled`)."""
    kept: list[dict[str, Any]] = []
    for res, from_core in items:
        b = res["bbox"]  # [x0, y0, x1, y1]
        ba = max((b[2] - b[0]) * (b[3] - b[1]), 1.0)
        dup = False
        for idx, k in enumerate(kept):
            kb = k["bbox"]
            iw = max(0.0, min(b[2], kb[2]) - max(b[0], kb[0]))
            ih = max(0.0, min(b[3], kb[3]) - max(b[1], kb[1]))
            inter = iw * ih
            ka = max((kb[2] - kb[0]) * (kb[3] - kb[1]), 1.0)
            iou = inter / max(ba + ka - inter, 1.0)
            ov = inter / min(ba, ka)
            if iou > 0.4 or ov > 0.65:
                if (from_core and not k.get("_from_core", True)) or (
                    len(res["text"]) * res["conf"] > len(k["text"]) * k["conf"]
                ):
                    res_copy = dict(res)
                    res_copy["_from_core"] = from_core
                    kept[idx] = res_copy
                dup = True
                break
        if not dup:
            res_copy = dict(res)
            res_copy["_from_core"] = from_core
            kept.append(res_copy)
    for k in kept:
        k.pop("_from_core", None)
    return kept

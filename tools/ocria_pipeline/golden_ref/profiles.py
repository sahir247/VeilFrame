"""Stage 3 upstream accuracy enhancements & Stage 4 FAST / ACCURATE / PRIVACY profiles.

All three profiles reuse the EXACT SAME `28.97 MB` model weights (`det.onnx` FP32,
`router.onnx` FP32, `rec_latin.onnx` QDQ INT8, `rec_world.onnx` QDQ INT8,
`tablenet_E_attn_ffn_int8.onnx`, `tablenet_axial_E_keep_heads_proj.tnmx`).

Every enhancement is independently toggleable for 1-by-1 ablation benchmarking on `val_v2/`.
"""

from __future__ import annotations

import math
import re
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import numpy as np

from .detector import AdaptiveConfig, Detector, FaintConfig, merge_collinear, split_gutters
from .engine import OcriaOptions, OcriaReferenceEngine, PageOcrOutcome, OcrLineOutput, WordBox
from .img_ops import Quad, bounds_of_quad, crop_quad, looks_sideways, rgb_to_gray
from .router_and_rec import GROUPS, RecognizedLine, clean_latin, is_junk, is_short_token, is_table_symbol, latin_letters, majority_group, script_chars
from .table_pipeline import AxialGridHead, LayoutUnit


# Supported Unicode script ranges inside `rec_world` / `rec_latin` / `rec_cjk` / `rec_rtl`
_SCRIPT_RANGES: dict[str, tuple[int, int]] = {
    "Devanagari": (0x0900, 0x097F),
    "Bengali_Assamese": (0x0980, 0x09FF),
    "Gurmukhi": (0x0A00, 0x0A7F),
    "Gujarati": (0x0A80, 0x0AFF),
    "Odia": (0x0B00, 0x0B7F),
    "Tamil": (0x0B80, 0x0BFF),
    "Telugu": (0x0C00, 0x0C7F),
    "Kannada": (0x0C80, 0x0CFF),
    "Malayalam": (0x0D00, 0x0D7F),
    "Thai": (0x0E00, 0x0E7F),
    "Arabic": (0x0600, 0x06FF),
    "Hebrew": (0x0590, 0x05FF),
    "CJK": (0x4E00, 0x9FFF),
    "Hangul": (0xAC00, 0xD7AF),
}

_PRIVACY_DIGIT_PAT = re.compile(r"(?:\d[\s\-]?){6,}")
# Protected ASCII PII tokens that must never be corrupted during Latin -> World retry swaps.
_PAN_PAT = re.compile(r"\b[A-Z]{5}\d{4}[A-Z]\b")
_GSTIN_PAT = re.compile(r"\b\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]\b")
_IFSC_PAT = re.compile(r"\b[A-Z]{4}0[A-Z0-9]{6}\b")
_ALNUM_ID_PAT = re.compile(r"\b(?=[A-Z0-9\-]*[A-Z])(?=[A-Z0-9\-]*\d)[A-Z0-9][A-Z0-9\-]{5,}\b")
_EMAIL_PAT = re.compile(r"[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}")


def extract_protected_ascii_pii(text: str) -> list[str]:
    """Extract ASCII PII identifiers (PAN, GSTIN, IFSC, alnum IDs, emails, >=6 digit runs)."""
    tokens: list[str] = []
    for pat in (_EMAIL_PAT, _GSTIN_PAT, _PAN_PAT, _IFSC_PAT, _ALNUM_ID_PAT):
        for m in pat.finditer(text):
            tokens.append(m.group(0))
    for m in _PRIVACY_DIGIT_PAT.finditer(text):
        digits = re.sub(r"\D+", "", m.group(0))
        if len(digits) >= 6:
            tokens.append(digits)
    # Deduplicate preserving order
    return list(dict.fromkeys(tokens))


def preserves_protected_ascii_pii(orig_text: str, alt_text: str, alt_conf: float, orig_conf: float) -> bool:
    """Return True iff `alt_text` preserves all protected ASCII PII tokens from `orig_text`."""
    orig_digits = re.sub(r"\D+", "", orig_text)
    alt_digits = re.sub(r"\D+", "", alt_text)
    if len(orig_digits) >= 6 and orig_digits not in alt_digits:
        return False
    if "@" in orig_text and ("@" not in alt_text or alt_conf < orig_conf):
        return False

    alt_upper = alt_text.upper()
    alt_compact = re.sub(r"[^A-Z0-9@._%+\-]", "", alt_upper)
    for tok in extract_protected_ascii_pii(orig_text):
        if tok.isdigit():
            if tok not in alt_digits:
                return False
        elif "@" in tok:
            if tok.upper() not in alt_compact or alt_conf < orig_conf:
                return False
        else:
            norm_tok = tok.upper().replace("-", "")
            if norm_tok not in re.sub(r"[^A-Z0-9]", "", alt_upper):
                return False
    return True


@dataclass(slots=True)
class EnhancementConfig:
    """10 independently toggleable Stage 3 accuracy & coverage enhancements."""

    profile_name: str = "custom"
    # 1. Adaptive multi-resolution detection
    adaptive_multires: bool = False
    multires_long_side: int = 2400
    multires_min_median_h: float = 20.0
    # 2. Overlapping region-based scanning (tile large/dense pages)
    overlapping_tiling: bool = False
    tile_size: int = 1024
    tile_overlap: int = 280
    # 3. Small-text & faint-text recovery (lower threshold / min_score)
    enhanced_faint_small: bool = False
    faint_thresh: float = 0.08
    det_thresh_override: float | None = None
    det_min_score_override: float | None = None
    # 4. Improved text-line rectification (aspect-aware vertical padding for Indic matras)
    improved_rectification_pad: bool = False
    rect_pad_v_frac: float = 0.16
    # 5. Confidence-aware script routing (ignore strict share floor when text is suspiciously short/digits)
    confidence_aware_routing: bool = False
    # 6. Alternate recognizer retry (compare rec_world vs rec_latin when output looks truncated/low-conf/digits)
    alternate_rec_retry: bool = False
    # 7. Script-specific recognition diagnostics
    script_diagnostics: bool = True
    # 8. Appropriate Unicode normalization (NFC preserving Indic ZWNJ/ZWJ & combining marks; avoid destructive Latin clean on Indic)
    unicode_nfc_safe: bool = False
    # 9. Native PDF text + OCR deduplication (IoU + normalized token Jaccard)
    enhanced_pdf_dedup: bool = False
    # 10. Selective recovery pass for privacy-sensitive regions (re-run zoomed/padded crops on digit/PII candidates)
    privacy_selective_recovery: bool = False
    # 11. Preserve multiple plausible recognition hypotheses per line for union PII scanning (P4)
    multi_hypothesis_pii: bool = False
    # Profile-level behaviors
    run_layout: bool = True
    strict_privacy_mode: bool = False
    min_privacy_coverage_lines: int = 1
    enabled_groups: tuple[str, ...] = ("latin", "world")


def profile_fast(run_layout: bool = False) -> EnhancementConfig:
    return EnhancementConfig(
        profile_name="FAST",
        adaptive_multires=False,
        overlapping_tiling=False,
        enhanced_faint_small=False,
        improved_rectification_pad=False,
        confidence_aware_routing=False,
        alternate_rec_retry=False,
        script_diagnostics=True,
        unicode_nfc_safe=True,
        enhanced_pdf_dedup=True,
        privacy_selective_recovery=False,
        run_layout=run_layout,
        strict_privacy_mode=False,
    )


def profile_accurate(run_layout: bool = True) -> EnhancementConfig:
    """Ablation-verified ACCURATE profile (drops harmful vertical pad, tiling, and thresh=0.45)."""
    return EnhancementConfig(
        profile_name="ACCURATE",
        adaptive_multires=True,
        multires_long_side=2400,
        overlapping_tiling=False,
        enhanced_faint_small=False,
        improved_rectification_pad=False,
        confidence_aware_routing=True,
        alternate_rec_retry=True,
        script_diagnostics=True,
        unicode_nfc_safe=True,
        enhanced_pdf_dedup=True,
        privacy_selective_recovery=False,
        run_layout=run_layout,
        strict_privacy_mode=False,
    )


def profile_privacy(run_layout: bool = False) -> EnhancementConfig:
    """Ablation-verified PRIVACY profile: keeps PII intact, avoids destructive pad/tiling, fail-closed coverage."""
    return EnhancementConfig(
        profile_name="PRIVACY",
        adaptive_multires=True,
        multires_long_side=2560,
        overlapping_tiling=False,
        enhanced_faint_small=False,
        improved_rectification_pad=False,
        confidence_aware_routing=True,
        alternate_rec_retry=True,
        script_diagnostics=True,
        unicode_nfc_safe=True,
        enhanced_pdf_dedup=True,
        privacy_selective_recovery=True,
        multi_hypothesis_pii=True,
        run_layout=run_layout,
        strict_privacy_mode=True,
        min_privacy_coverage_lines=1,
    )


def _box_iou(a: tuple[float, float, float, float], b: tuple[float, float, float, float]) -> float:
    iw = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    ih = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = iw * ih
    if inter <= 0.0:
        return 0.0
    aa = max((a[2] - a[0]) * (a[3] - a[1]), 1e-3)
    ab = max((b[2] - b[0]) * (b[3] - b[1]), 1e-3)
    return inter / max(aa + ab - inter, 1e-3)


def _pad_quad_vert(q: Quad, img_h: int, img_w: int, v_frac: float, h_frac: float = 0.04) -> Quad:
    x0, y0, x1, y1 = bounds_of_quad(q)
    bh = max(y1 - y0, 1.0)
    bw = max(x1 - x0, 1.0)
    py = bh * v_frac
    px = min(bw * h_frac, bh * 0.45)
    nx0 = max(0.0, x0 - px)
    ny0 = max(0.0, y0 - py)
    nx1 = min(float(img_w), x1 + px)
    ny1 = min(float(img_h), y1 + py)
    return [[nx0, ny0], [nx1, ny0], [nx1, ny1], [nx0, ny1]]


def _dedup_boxes_nms(boxes: list[Quad], iou_thr: float = 0.45) -> list[Quad]:
    # Sort widest/largest first so full line boxes survive over clipped tile fragments
    ranked = sorted(boxes, key=lambda q: -((bounds_of_quad(q)[2] - bounds_of_quad(q)[0]) * (bounds_of_quad(q)[3] - bounds_of_quad(q)[1])))
    kept: list[Quad] = []
    kept_b: list[tuple[float, float, float, float]] = []
    for q in ranked:
        qb = bounds_of_quad(q)
        dup = False
        for kb in kept_b:
            if _box_iou(qb, kb) >= iou_thr:
                dup = True
                break
            # Containment check (tile fragment strictly inside full-page line)
            iw = max(0.0, min(qb[2], kb[2]) - max(qb[0], kb[0]))
            ih = max(0.0, min(qb[3], kb[3]) - max(qb[1], kb[1]))
            qa = max((qb[2] - qb[0]) * (qb[3] - qb[1]), 1e-3)
            if (iw * ih) / qa >= 0.78:
                dup = True
                break
        if not dup:
            kept.append(q)
            kept_b.append(qb)
    return sorted(kept, key=lambda q: (round(bounds_of_quad(q)[1] / 12.0), bounds_of_quad(q)[0]))


def _norm_for_dedup(s: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", s).lower().split())


def deduplicate_native_and_ocr(native_texts: list[tuple[list[float], str]], ocr_lines: list[OcrLineOutput]) -> list[OcrLineOutput]:
    """Deduplicate OCR lines against embedded native PDF text using IoU + token Jaccard."""
    out: list[OcrLineOutput] = []
    for ln in ocr_lines:
        ob = (ln.bbox_pt[0], ln.bbox_pt[1], ln.bbox_pt[2], ln.bbox_pt[3])
        otoks = set(_norm_for_dedup(ln.text).split())
        is_dup = False
        for nb_list, ntxt in native_texts:
            nb = (nb_list[0], nb_list[1], nb_list[2], nb_list[3])
            if _box_iou(ob, nb) >= 0.40:
                ntoks = set(_norm_for_dedup(ntxt).split())
                if not otoks or not ntoks:
                    is_dup = True
                    break
                jacc = len(otoks & ntoks) / float(len(otoks | ntoks))
                if jacc >= 0.55 or _norm_for_dedup(ln.text) in _norm_for_dedup(ntxt):
                    is_dup = True
                    break
        if not is_dup:
            out.append(ln)
    return out


def normalize_output_unicode(text: str, group: str, safe_nfc: bool) -> str:
    if not safe_nfc:
        return text.strip()
    # NFC preserves Indic combining vowel signs (matras), virama, nukta, ZWNJ (\u200c), ZWJ (\u200d)
    normed = unicodedata.normalize("NFC", text).strip()
    if group == "latin":
        return clean_latin(normed)
    return normed


def diagnose_scripts(lines: list[OcrLineOutput], enabled_groups: tuple[str, ...]) -> tuple[dict[str, int], list[str]]:
    counts: dict[str, int] = {}
    warnings: list[str] = []
    for ln in lines:
        for ch in ln.text:
            cp = ord(ch)
            for sname, (lo, hi) in _SCRIPT_RANGES.items():
                if lo <= cp <= hi:
                    counts[sname] = counts.get(sname, 0) + 1
                    break
    if "cjk" not in enabled_groups and (counts.get("CJK", 0) > 0 or counts.get("Hangul", 0) > 0):
        warnings.append("UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: CJK/Hangul detected without rec_cjk loaded")
    if "rtl" not in enabled_groups and (counts.get("Arabic", 0) > 0 or counts.get("Hebrew", 0) > 0):
        warnings.append("UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: Arabic/Hebrew detected without rec_rtl loaded")
    return counts, warnings


@dataclass(slots=True)
class HypothesisEntry:
    text: str
    conf: float
    source: str  # "primary_latin" | "primary_world" | "alt_latin" | "alt_world" | "privacy_pad"
    page_number: int = 1
    route_group: str = ""
    reason: str = "primary"
    bbox_px: list[float] | None = None
    bbox_pt: list[float] | None = None
    quad_px: list[list[float]] | None = None


def collect_pii_across_hypotheses(line_hypotheses: list[list[HypothesisEntry]]) -> list[dict[str, Any]]:
    """Scan EVERY plausible recognition hypothesis per line, preserving coordinates & provenance."""
    found: dict[tuple[int, str], dict[str, Any]] = {}
    for line_idx, hyps in enumerate(line_hypotheses):
        for h in hyps:
            if h.conf < 0.45 and not extract_protected_ascii_pii(h.text):
                continue
            for tok in extract_protected_ascii_pii(h.text):
                norm = re.sub(r"[^A-Z0-9@._%+\-]", "", tok.upper())
                key = (line_idx, norm)
                prev = found.get(key)
                if prev is None:
                    found[key] = {
                        "line_index": line_idx,
                        "token": tok,
                        "conf": round(float(h.conf), 4),
                        "source": h.source,
                        "page_number": h.page_number,
                        "route_group": h.route_group,
                        "reason": h.reason,
                        "bbox_px": h.bbox_px,
                        "bbox_pt": h.bbox_pt,
                        "quad_px": h.quad_px,
                        "hypothesis_sources": [h.source],
                    }
                else:
                    if h.source not in prev["hypothesis_sources"]:
                        prev["hypothesis_sources"].append(h.source)
                    if h.conf > prev["conf"]:
                        prev.update({
                            "token": tok,
                            "conf": round(float(h.conf), 4),
                            "source": h.source,
                            "page_number": h.page_number,
                            "route_group": h.route_group or prev["route_group"],
                            "reason": h.reason,
                            "bbox_px": h.bbox_px or prev["bbox_px"],
                            "bbox_pt": h.bbox_pt or prev["bbox_pt"],
                            "quad_px": h.quad_px or prev["quad_px"],
                        })
                    else:
                        if prev["bbox_px"] is None and h.bbox_px is not None:
                            prev["bbox_px"] = h.bbox_px
                        if prev["bbox_pt"] is None and h.bbox_pt is not None:
                            prev["bbox_pt"] = h.bbox_pt
                        if prev["quad_px"] is None and h.quad_px is not None:
                            prev["quad_px"] = h.quad_px
    return list(found.values())


@dataclass(slots=True)
class ProfiledOcrOutcome:
    profile_name: str
    processing_succeeded: bool  # Execution finished without crash/engine failure
    coverage_status: str  # "VERIFIED" | "PARTIAL" | "UNVERIFIED_FAILED" (distinct from processing_succeeded!)
    page_outcome: PageOcrOutcome
    script_char_counts: dict[str, int]
    diagnostics: dict[str, Any]
    line_hypotheses: list[list[HypothesisEntry]] = field(default_factory=list)
    pii_candidates: list[dict[str, Any]] = field(default_factory=list)
    residual_pii_guaranteed_absent: bool = False


def run_profiled_ocr(
    engine: OcriaReferenceEngine,
    img_rgb: np.ndarray,
    cfg: EnhancementConfig,
    dpi: float = 200.0,
    native_units: list[LayoutUnit] | None = None,
    page_number: int = 1,
) -> ProfiledOcrOutcome:
    """Execute Stage 3 enhanced pipeline under FAST / ACCURATE / PRIVACY policy sharing exact same weights."""
    img_h, img_w = img_rgb.shape[:2]
    pt_scale = 72.0 / float(dpi)
    warnings: list[str] = []
    diag: dict[str, Any] = {
        "multires_triggered": False,
        "tiling_triggered": False,
        "tiles_run": 0,
        "alt_retries": 0,
        "alt_rescued": 0,
        "privacy_retries": 0,
        "privacy_improved": 0,
    }

    # Save/override detector thresholds temporarily without mutating shared weights
    orig_th, orig_ms, orig_faint = engine.detector.thresh, engine.detector.min_score, engine.detector.faint
    try:
        if cfg.det_thresh_override is not None:
            engine.detector.thresh = cfg.det_thresh_override
        if cfg.det_min_score_override is not None:
            engine.detector.min_score = cfg.det_min_score_override
        if cfg.enhanced_faint_small:
            engine.detector.faint = FaintConfig(thresh=cfg.faint_thresh, max_count=48)

        # Pass 1: standard detector + faint
        main_boxes, faint_boxes = engine.detector.detect_with_faint(img_rgb)

        # Enhancement 1: Adaptive multi-resolution detection
        if cfg.adaptive_multires:
            heights = [bounds_of_quad(q)[3] - bounds_of_quad(q)[1] for q in main_boxes]
            med_h = float(np.median(heights)) if heights else 0.0
            if not main_boxes or med_h < cfg.multires_min_median_h:
                hi_boxes, _, _ = engine.detector.detect_at(img_rgb, cfg.multires_long_side)
                if hi_boxes:
                    main_boxes = _dedup_boxes_nms(main_boxes + hi_boxes, iou_thr=0.45)
                    diag["multires_triggered"] = True

        # Enhancement 2: Overlapping region-based scanning (tiling)
        if cfg.overlapping_tiling and (img_w > cfg.tile_size or img_h > cfg.tile_size):
            step = max(128, cfg.tile_size - cfg.tile_overlap)
            tile_boxes: list[Quad] = []
            tiles_run = 0
            for y0 in range(0, img_h, step):
                y1 = min(img_h, y0 + cfg.tile_size)
                for x0 in range(0, img_w, step):
                    x1 = min(img_w, x0 + cfg.tile_size)
                    if (x1 - x0) < 96 or (y1 - y0) < 96:
                        continue
                    tile = img_rgb[y0:y1, x0:x1]
                    tb, _, _ = engine.detector.detect_at(tile, cfg.tile_size)
                    tiles_run += 1
                    for q in tb:
                        tile_boxes.append([[pt[0] + x0, pt[1] + y0] for pt in q])
                    if x1 == img_w:
                        break
                if y1 == img_h:
                    break
            if tile_boxes:
                main_boxes = _dedup_boxes_nms(main_boxes + tile_boxes, iou_thr=0.42)
            diag["tiling_triggered"] = True
            diag["tiles_run"] = tiles_run

        main_boxes = merge_collinear(main_boxes, max_gap_h=engine.detector.merge)
        main_boxes = split_gutters(img_rgb, main_boxes)
    finally:
        engine.detector.thresh, engine.detector.min_score, engine.detector.faint = orig_th, orig_ms, orig_faint

    # Enhancement 4: Improved vertical padding for Indic matras/ascenders/descenders
    rec_boxes = [_pad_quad_vert(q, img_h, img_w, cfg.rect_pad_v_frac) for q in main_boxes] if cfg.improved_rectification_pad else main_boxes

    # Route & recognize lines
    crops = [crop_quad(img_rgb, q) for q in rec_boxes]
    if crops:
        groups, flip, share, orient_share = engine.router.route(crops)
        if flip:
            crops = [np.ascontiguousarray(np.rot90(c, 2)) for c in crops]
    else:
        groups, flip, share, orient_share = [], False, [0.0, 0.0, 0.0, 0.0], [1.0, 0.0, 0.0, 0.0]

    reads: list[RecognizedLine] = [RecognizedLine("", 0.0, []) for _ in range(len(crops))]
    for gi in range(len(GROUPS)):
        idxs = [i for i, g in enumerate(groups) if g == gi]
        if not idxs:
            continue
        sub = [crops[i] for i in idxs]
        r_out = engine._rec_for(gi).read(sub)
        for i, rd in zip(idxs, r_out):
            reads[i] = rd

    # Retain every plausible hypothesis per line with coordinates & provenance (P2: never discard primary ASCII PII on retry!)
    def _make_hyp(box_q: Quad, txt: str, conf: float, source: str, grp: str, reason: str) -> HypothesisEntry:
        bx0, by0, bx1, by1 = bounds_of_quad(box_q)
        return HypothesisEntry(
            text=txt,
            conf=float(conf),
            source=source,
            page_number=page_number,
            route_group=grp,
            reason=reason,
            bbox_px=[round(bx0, 2), round(by0, 2), round(bx1, 2), round(by1, 2)],
            bbox_pt=[round(bx0 * pt_scale, 2), round(by0 * pt_scale, 2), round(bx1 * pt_scale, 2), round(by1 * pt_scale, 2)],
            quad_px=[[round(float(p[0]), 2), round(float(p[1]), 2)] for p in box_q],
        )

    line_hyps: list[list[HypothesisEntry]] = [
        [_make_hyp(q, rd.text, rd.conf, f"primary_{GROUPS[gi]}", GROUPS[gi], "primary")]
        for q, gi, rd in zip(rec_boxes, groups, reads)
    ]

    # Enhancement 5 & 6: Confidence-aware routing & alternate recognizer retry
    # Fixes upstream `gu`/`or`/`ml`/`kn`/`te`/`as` mixed-script bug where rec_latin drops Indic text
    # and scores high conf on trailing ASCII digits alone, blocking LINE_MARGIN=0.10 rescue!
    if crops and (cfg.confidence_aware_routing or cfg.alternate_rec_retry):
        retry_idxs: list[int] = []
        for i, (q, gi, rd) in enumerate(zip(rec_boxes, groups, reads)):
            if gi != 0:
                # Non-latin box with very low confidence: try latin fallback in accurately routed retry
                if cfg.alternate_rec_retry and rd.conf < 0.72:
                    retry_idxs.append(i)
                continue
            bx = bounds_of_quad(q)
            bw, bh = max(bx[2] - bx[0], 1.0), max(bx[3] - bx[1], 1.0)
            aspect = bw / bh
            txt_clean = rd.text.strip()
            # Trigger world retry when:
            #  (a) confidence-aware routing detects suspicious short/digit-only output on a wide box
            #  (b) low confidence (< 0.88) or significant router world share (>= 0.05)
            suspicious_drop = (aspect >= 3.5 and len(txt_clean) <= max(2, int(aspect * 0.55))) or (
                bool(txt_clean) and sum(ch.isdigit() for ch in txt_clean) / max(len(txt_clean), 1) >= 0.45 and aspect >= 4.0
            )
            if (cfg.confidence_aware_routing and (suspicious_drop or share[3] >= 0.05)) or (cfg.alternate_rec_retry and rd.conf < 0.88):
                retry_idxs.append(i)

        if retry_idxs and "world" in engine.recognizers:
            diag["alt_retries"] = len(retry_idxs)
            for i in retry_idxs:
                orig_g = groups[i]
                orig_rd = reads[i]
                alt_g = 3 if orig_g == 0 else 0
                alt_rd = engine._rec_for(alt_g).read([crops[i]])[0]
                if cfg.multi_hypothesis_pii or alt_rd.conf >= 0.45:
                    line_hyps[i].append(
                        _make_hyp(rec_boxes[i], alt_rd.text, alt_rd.conf, f"alt_{GROUPS[alt_g]}", GROUPS[alt_g], "alt_retry")
                    )
                if alt_g == 3:
                    w_sc = script_chars(3, alt_rd.text)
                    l_sc = latin_letters(orig_rd.text)
                    # Guard: never sacrifice ASCII digit, email, PAN, GSTIN, IFSC, or alphanumeric ID PII during world swap!
                    preserves_pii = preserves_protected_ascii_pii(
                        orig_rd.text, alt_rd.text, alt_rd.conf, orig_rd.conf
                    )
                    if preserves_pii and (
                        (w_sc >= 3 and alt_rd.conf >= 0.60 and (w_sc > l_sc or len(alt_rd.text.strip()) > len(orig_rd.text.strip()) + 2))
                        or (alt_rd.conf >= orig_rd.conf + 0.05 and len(alt_rd.text.strip()) >= len(orig_rd.text.strip()))
                    ):
                        reads[i] = alt_rd
                        groups[i] = 3
                        diag["alt_rescued"] += 1
                else:
                    if alt_rd.conf >= orig_rd.conf + 0.12 and latin_letters(alt_rd.text) >= 4:
                        reads[i] = alt_rd
                        groups[i] = 0
                        diag["alt_rescued"] += 1

    # Enhancement 10: Selective recovery pass for privacy-sensitive regions (re-crop w/ extra pad + retry)
    if cfg.privacy_selective_recovery and crops:
        priv_idxs = [
            i for i, rd in enumerate(reads)
            if rd.conf < 0.86 or bool(_PRIVACY_DIGIT_PAT.search(rd.text))
        ]
        if priv_idxs:
            diag["privacy_retries"] = len(priv_idxs)
            for i in priv_idxs:
                pq = _pad_quad_vert(main_boxes[i], img_h, img_w, v_frac=0.30, h_frac=0.10)
                pc = crop_quad(img_rgb, pq)
                if flip:
                    pc = np.ascontiguousarray(np.rot90(pc, 2))
                rd_new = engine._rec_for(groups[i]).read([pc])[0]
                if cfg.multi_hypothesis_pii or rd_new.conf >= 0.45:
                    line_hyps[i].append(
                        _make_hyp(pq, rd_new.text, rd_new.conf, "privacy_pad", GROUPS[groups[i]], "privacy_pad_retry")
                    )
                if rd_new.conf > reads[i].conf + 0.02 and len(rd_new.text.strip()) >= len(reads[i].text.strip()):
                    reads[i] = rd_new
                    diag["privacy_improved"] += 1

    # Append faint short tokens (non-overlapping)
    main_bounds = [bounds_of_quad(q) for q in main_boxes]
    filtered_faint = [
        fq for fq in faint_boxes
        if not any(
            min(bounds_of_quad(fq)[2], mb[2]) > max(bounds_of_quad(fq)[0], mb[0])
            and min(bounds_of_quad(fq)[3], mb[3]) > max(bounds_of_quad(fq)[1], mb[1])
            for mb in main_bounds
        )
    ]
    all_boxes = list(main_boxes)
    all_groups = list(groups)
    all_reads = list(reads)
    faint_flags = [False] * len(main_boxes)
    dom_gi = majority_group(groups) if groups else 0
    if filtered_faint and not flip:
        f_crops = [crop_quad(img_rgb, fq) for fq in filtered_faint]
        f_reads = engine._rec_for(dom_gi).read(f_crops)
        conf_floor = 0.82 if cfg.enhanced_faint_small else 0.90
        for fq, rd in zip(filtered_faint, f_reads):
            ftxt = normalize_output_unicode(rd.text, GROUPS[dom_gi], cfg.unicode_nfc_safe)
            if (rd.conf >= conf_floor and is_short_token(ftxt)) or is_table_symbol(ftxt, rd.conf):
                all_boxes.append(fq); all_groups.append(dom_gi); all_reads.append(rd); faint_flags.append(True)

    # Assemble OCR lines with Unicode-safe normalization
    ocr_lines: list[OcrLineOutput] = []
    for q, gi, rd, is_f in zip(all_boxes, all_groups, all_reads, faint_flags):
        gname = GROUPS[gi]
        txt = normalize_output_unicode(rd.text, gname, cfg.unicode_nfc_safe)
        if not txt:
            continue
        sym = is_table_symbol(txt, rd.conf)
        if is_junk(txt, rd.conf) and not sym:
            continue
        x0, y0, x1, y1 = bounds_of_quad(q)
        ocr_lines.append(OcrLineOutput(
            text=txt,
            conf=float(rd.conf),
            group=gname,
            quad_px=q,
            bbox_px=[round(x0, 2), round(y0, 2), round(x1, 2), round(y1, 2)],
            bbox_pt=[round(x0 * pt_scale, 2), round(y0 * pt_scale, 2), round(x1 * pt_scale, 2), round(y1 * pt_scale, 2)],
            words=[WordBox(text=w[0], bbox_px=[round(x0, 1), round(y0, 1), round(x1, 1), round(y1, 1)]) for w in getattr(rd, "word_spans", [])],
            from_faint=is_f,
            is_table_sym=sym,
        ))

    # Enhancement 9: Native PDF text + OCR deduplication
    if native_units and cfg.enhanced_pdf_dedup:
        native_pairs = [(u.bbox, u.text) for u in native_units]
        ocr_lines = deduplicate_native_and_ocr(native_pairs, ocr_lines)

    # Enhancement 7: Script diagnostics & unsupported-script warnings
    # Check BOTH recognized Unicode ranges AND router CJK/RTL probability share so
    # unsupported scripts mis-decoded as Latin junk still fail closed (never VERIFIED!).
    script_counts: dict[str, int] = {}
    if cfg.script_diagnostics:
        script_counts, swarns = diagnose_scripts(ocr_lines, cfg.enabled_groups)
        warnings.extend(swarns)
        if "cjk" not in cfg.enabled_groups and len(share) >= 2 and share[1] >= 0.30:
            w_cjk = f"UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: router CJK share={share[1]:.3f} without rec_cjk loaded"
            if not any("CJK" in w for w in warnings):
                warnings.append(w_cjk)
        if "rtl" not in cfg.enabled_groups and len(share) >= 3 and share[2] >= 0.30:
            w_rtl = f"UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: router RTL share={share[2]:.3f} without rec_rtl loaded"
            if not any("Arabic/Hebrew" in w or "RTL" in w for w in warnings):
                warnings.append(w_rtl)

    # Optional layout / table reconstruction (only when requested!)
    tables_out, blocks_out = [], []
    if cfg.run_layout and engine.tablenet_sess is not None:
        units = [LayoutUnit(bx=list(ln.bbox_pt), pbox=list(ln.bbox_pt), text=ln.text, h=max(ln.bbox_pt[3] - ln.bbox_pt[1], 1.0)) for ln in ocr_lines]
        if native_units:
            units = list(native_units) + units
        tables_out, blocks_out = engine._run_layout_and_tables(rgb_to_gray(img_rgb), units, (img_w * pt_scale, img_h * pt_scale), dpi)

    full_text = "\n".join(ln.text for ln in ocr_lines)
    # Coverage status contract (PRIVACY never returns VERIFIED on empty/low-conf/unsupported-script warning!)
    if not ocr_lines and cfg.min_privacy_coverage_lines > 0:
        coverage = "UNVERIFIED_FAILED"
        warnings.append("NO_OCR_TEXT_DETECTED")
    elif cfg.strict_privacy_mode and (
        any(w.startswith("UNSUPPORTED_SCRIPT") for w in warnings)
        or (ocr_lines and float(np.mean([l.conf for l in ocr_lines])) < 0.72)
    ):
        coverage = "PARTIAL"
        warnings.append("PRIVACY_COVERAGE_PARTIAL_MANUAL_REVIEW_REQUIRED")
    else:
        coverage = "VERIFIED"

    outcome = PageOcrOutcome(
        page_number=page_number,
        width_pt=img_w * pt_scale,
        height_pt=img_h * pt_scale,
        dpi=dpi,
        flipped_180=flip,
        sideways=looks_sideways(main_boxes),
        group_share=share,
        orient_share=orient_share,
        ocr_lines=ocr_lines,
        native_units_count=len(native_units) if native_units else 0,
        merged_units_count=len(ocr_lines) + (len(native_units) if native_units else 0),
        tables=tables_out,
        layout_blocks=blocks_out,
        text=full_text,
        markdown=full_text,
        warnings=warnings,
    )
    # Collect union of PII tokens across ALL plausible hypotheses (primary + alt + privacy pad)
    pii_candidates = collect_pii_across_hypotheses(line_hyps) if cfg.multi_hypothesis_pii else []
    diag["multi_hypotheses_total"] = sum(len(hs) for hs in line_hyps)
    diag["pii_candidates_union"] = len(pii_candidates)

    return ProfiledOcrOutcome(
        profile_name=cfg.profile_name,
        processing_succeeded=True,
        coverage_status=coverage,
        page_outcome=outcome,
        script_char_counts=script_counts,
        diagnostics=diag,
        line_hypotheses=line_hyps,
        pii_candidates=pii_candidates,
    )

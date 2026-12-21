"""Hardened evaluation metrics, geometry+structure table matching, and strict acceptance gates.

All percentage / F1 / TEDS / accuracy metrics use an explicit `0.0..100.0` scale
(annotated `*_0_100` or `*_pct`). Unit equivalences:
  - 0.2 points on 0..100 scale == 0.002 on 0..1 scale.
  - 0.1 percentage points (pp) == 0.001 fraction.
  - 0.5 points on 0..100 scale == 0.005 on 0..1 scale.

Strict anti-optimism rule:
  Empty datasets, zero GT denominator, missing metrics, absent tensors, or crashed runs
  NEVER return `100.0` or silently pass. They return `None` with explicit status
  `"INCONCLUSIVE"` or `"FAIL"`.
"""

from __future__ import annotations

import html.parser
import math
import unicodedata
from dataclasses import dataclass, field
from typing import Any

from scipy.optimize import linear_sum_assignment


STATUS_PASS = "PASS"
STATUS_FAIL = "FAIL"
STATUS_INCONCLUSIVE = "INCONCLUSIVE"
STATUS_BLOCKED_BASELINE = "BLOCKED_BASELINE_FAILED"


def normalize_text(s: str) -> str:
    """NFKC-normalize and collapse whitespace for fair cross-script text evaluation."""
    return " ".join(unicodedata.normalize("NFKC", s).split())


def levenshtein(seq_a: list[Any] | str, seq_b: list[Any] | str) -> int:
    if len(seq_a) < len(seq_b):
        seq_a, seq_b = seq_b, seq_a
    if not seq_b:
        return len(seq_a)
    prev = list(range(len(seq_b) + 1))
    for i, ca in enumerate(seq_a, 1):
        curr = [i]
        for j, cb in enumerate(seq_b, 1):
            cost = 0 if ca == cb else 1
            curr.append(min(curr[-1] + 1, prev[j] + 1, prev[j - 1] + cost))
        prev = curr
    return prev[-1]


def compute_cer_wer(gt: str, pred: str) -> tuple[float | None, float | None]:
    """Return `(cer_pct_0_100, wer_pct_0_100)`. Empty GT returns `(None, None)` if pred empty."""
    ga = normalize_text(gt)
    pb = normalize_text(pred)
    if not ga:
        if not pb:
            return None, None
        return 100.0, 100.0
    char_dist = levenshtein(ga, pb)
    cer = (char_dist / float(len(ga))) * 100.0

    wa = ga.split()
    wb = pb.split()
    if not wa:
        wer = 0.0 if not wb else 100.0
    else:
        wer = (levenshtein(wa, wb) / float(len(wa))) * 100.0
    return cer, wer


def bbox_iou(a: list[float], b: list[float]) -> float:
    iw = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    ih = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = iw * ih
    if inter <= 0.0:
        return 0.0
    aa = max((a[2] - a[0]) * (a[3] - a[1]), 1e-6)
    ab = max((b[2] - b[0]) * (b[3] - b[1]), 1e-6)
    return inter / max(aa + ab - inter, 1e-6)


def detection_prf(
    gt_boxes: list[list[float]],
    pred_boxes: list[list[float]],
    iou_thresh: float = 0.5,
) -> tuple[float | None, float | None, float | None, int, int, int]:
    """Greedy one-to-one matched detection `(precision, recall, f1, tp, fp, fn)` on 0..100 scale.

    Returns `(None, None, None, 0, 0, 0)` when both GT and predictions are empty (no optimistic 100%).
    """
    if not gt_boxes and not pred_boxes:
        return None, None, None, 0, 0, 0
    if not gt_boxes:
        return 0.0, None, 0.0, 0, len(pred_boxes), 0
    if not pred_boxes:
        return None, 0.0, 0.0, 0, 0, len(gt_boxes)
    pairs: list[tuple[float, int, int]] = []
    for gi, gb in enumerate(gt_boxes):
        for pi, pb in enumerate(pred_boxes):
            iou = bbox_iou(gb, pb)
            if iou >= iou_thresh:
                pairs.append((iou, gi, pi))
    pairs.sort(key=lambda t: -t[0])
    used_g: set[int] = set()
    used_p: set[int] = set()
    tp = 0
    for _, gi, pi in pairs:
        if gi not in used_g and pi not in used_p:
            used_g.add(gi)
            used_p.add(pi)
            tp += 1
    fp = len(pred_boxes) - tp
    fn = len(gt_boxes) - tp
    p = (tp / float(len(pred_boxes))) * 100.0
    r = (tp / float(len(gt_boxes))) * 100.0
    f1 = (2.0 * p * r / (p + r)) if (p + r) > 0.0 else 0.0
    return p, r, f1, tp, fp, fn


@dataclass
class _TreeNode:
    tag: str
    attrs: tuple[tuple[str, str], ...] = ()
    text: str = ""
    children: list["_TreeNode"] = field(default_factory=list)


class _HtmlTableParser(html.parser.HTMLParser):
    def __init__(self, structure_only: bool = False) -> None:
        super().__init__()
        self.structure_only = structure_only
        self.root = _TreeNode(tag="root")
        self.stack: list[_TreeNode] = [self.root]

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        t = tag.lower()
        if t not in {"table", "thead", "tbody", "tr", "th", "td"}:
            return
        kept_attrs = tuple(
            sorted((k.lower(), v or "") for k, v in attrs if k.lower() in {"colspan", "rowspan"} and (v or "1") != "1")
        )
        node = _TreeNode(tag=t, attrs=kept_attrs)
        self.stack[-1].children.append(node)
        self.stack.append(node)

    def handle_endtag(self, tag: str) -> None:
        t = tag.lower()
        if len(self.stack) > 1 and self.stack[-1].tag == t:
            self.stack.pop()

    def handle_data(self, data: str) -> None:
        if self.structure_only or len(self.stack) <= 1:
            return
        cur = self.stack[-1]
        if cur.tag in {"th", "td"}:
            s = normalize_text(data)
            if s:
                cur.text = f"{cur.text} {s}".strip()


def _parse_html_tree(raw_html: str, structure_only: bool = False) -> _TreeNode:
    parser = _HtmlTableParser(structure_only=structure_only)
    parser.feed(raw_html)
    for child in parser.root.children:
        if child.tag == "table":
            return child
    return parser.root


def _node_size(node: _TreeNode) -> int:
    return 1 + sum(_node_size(c) for c in node.children)


def _node_sub_cost(a: _TreeNode, b: _TreeNode, structure_only: bool) -> float:
    if a.tag != b.tag or a.attrs != b.attrs:
        return 1.0
    if structure_only:
        return 0.0
    ta = a.text
    tb = b.text
    if ta == tb:
        return 0.0
    mx = max(len(ta), len(tb), 1)
    return levenshtein(ta, tb) / float(mx)


def _tree_edit_distance(a: _TreeNode, b: _TreeNode, structure_only: bool) -> float:
    """Zhang-Shasha ordered labeled tree edit distance."""
    def postorder(root: _TreeNode) -> tuple[list[_TreeNode], list[int], list[int]]:
        nodes: list[_TreeNode] = []
        lmd: list[int] = []

        def dfs(n: _TreeNode) -> int:
            child_lmds = [dfs(c) for c in n.children]
            idx = len(nodes)
            nodes.append(n)
            my_lmd = child_lmds[0] if child_lmds else idx
            lmd.append(my_lmd)
            return my_lmd

        dfs(root)
        last_seen: dict[int, int] = {}
        for idx, val in enumerate(lmd):
            last_seen[val] = idx
        keyroots = sorted(last_seen.values())
        return nodes, lmd, keyroots

    nodes_a, lmd_a, kr_a = postorder(a)
    nodes_b, lmd_b, kr_b = postorder(b)
    na, nb = len(nodes_a), len(nodes_b)
    td = [[0.0] * (nb + 1) for _ in range(na + 1)]

    for i_idx in kr_a:
        for j_idx in kr_b:
            li = lmd_a[i_idx]
            lj = lmd_b[j_idx]
            rows = i_idx - li + 2
            cols = j_idx - lj + 2
            fd = [[0.0] * cols for _ in range(rows)]
            for r in range(1, rows):
                fd[r][0] = fd[r - 1][0] + 1.0
            for c in range(1, cols):
                fd[0][c] = fd[0][c - 1] + 1.0

            for r in range(1, rows):
                ai = li + r - 1
                for c in range(1, cols):
                    bj = lj + c - 1
                    cost_sub = _node_sub_cost(nodes_a[ai], nodes_b[bj], structure_only)
                    if lmd_a[ai] == li and lmd_b[bj] == lj:
                        val = min(
                            fd[r - 1][c] + 1.0,
                            fd[r][c - 1] + 1.0,
                            fd[r - 1][c - 1] + cost_sub,
                        )
                        fd[r][c] = val
                        td[ai + 1][bj + 1] = val
                    else:
                        p = lmd_a[ai] - li
                        q = lmd_b[bj] - lj
                        fd[r][c] = min(
                            fd[r - 1][c] + 1.0,
                            fd[r][c - 1] + 1.0,
                            fd[p][q] + td[ai + 1][bj + 1],
                        )
    return td[na][nb]


def compute_teds(gt_html: str, pred_html: str, structure_only: bool = False) -> float:
    """Tree-Edit-Distance Similarity on explicit `0.0..100.0` scale."""
    ta = _parse_html_tree(gt_html, structure_only=structure_only)
    tb = _parse_html_tree(pred_html, structure_only=structure_only)
    if not ta.children or not tb.children:
        return 0.0
    dist = _tree_edit_distance(ta, tb, structure_only=structure_only)
    denom = float(max(_node_size(ta), _node_size(tb), 1))
    return max(0.0, (1.0 - dist / denom) * 100.0)


def extract_table_text_tokens(raw_html: str) -> set[str]:
    tree = _parse_html_tree(raw_html, structure_only=False)
    toks: set[str] = set()

    def walk(node: _TreeNode) -> None:
        if node.text:
            for w in normalize_text(node.text).lower().split():
                if len(w) >= 2:
                    toks.add(w)
        for c in node.children:
            walk(c)

    walk(tree)
    return toks


def infer_gt_table_bbox_pt(gt_table: dict[str, Any], gt_lines: list[dict[str, Any]], dpi: float) -> list[float] | None:
    """Return explicit `bbox_pt` if present, else infer from matching `gt_lines` containing table tokens."""
    if "bbox_pt" in gt_table and gt_table["bbox_pt"] and len(gt_table["bbox_pt"]) == 4:
        return [float(v) for v in gt_table["bbox_pt"]]
    tokens = extract_table_text_tokens(gt_table.get("html", ""))
    if not tokens or not gt_lines:
        return None
    scale = 72.0 / float(max(dpi, 1.0))
    matched_boxes: list[list[float]] = []
    for ln in gt_lines:
        ltoks = set(normalize_text(ln.get("text", "")).lower().split())
        if ltoks and len(ltoks & tokens) >= max(1, min(2, len(ltoks))):
            bx = ln["bbox_px"]
            matched_boxes.append([bx[0] * scale, bx[1] * scale, bx[2] * scale, bx[3] * scale])
    if not matched_boxes:
        return None
    return [
        min(b[0] for b in matched_boxes),
        min(b[1] for b in matched_boxes),
        max(b[2] for b in matched_boxes),
        max(b[3] for b in matched_boxes),
    ]


def match_tables_geo_struct(
    gt_tables: list[dict[str, Any]],
    pred_tables: list[dict[str, Any]],
    gt_lines: list[dict[str, Any]] | None = None,
    dpi: float = 190.0,
    min_match_score: float = 0.25,
) -> dict[str, Any]:
    """Optimally match predicted tables to GT tables by geometry (IoU) + structure (S-TEDS) + text.

    Penalizes BOTH missed GT tables (FN) and extra false-positive predictions (FP).
    `pred_tables` items must have keys `html` and optional `bbox_pt`.
    """
    n_gt = len(gt_tables)
    n_pr = len(pred_tables)
    if n_gt == 0 and n_pr == 0:
        return {
            "tp": 0, "fp": 0, "fn": 0,
            "matched_teds": [], "matched_steds": [],
            "penalized_teds_sum": 0.0, "penalized_steds_sum": 0.0,
            "penalized_denom": 0,
            "match_modes": [],
        }
    if n_gt == 0:
        return {
            "tp": 0, "fp": n_pr, "fn": 0,
            "matched_teds": [], "matched_steds": [],
            "penalized_teds_sum": 0.0, "penalized_steds_sum": 0.0,
            "penalized_denom": n_pr,
            "match_modes": [],
        }
    if n_pr == 0:
        return {
            "tp": 0, "fp": 0, "fn": n_gt,
            "matched_teds": [], "matched_steds": [],
            "penalized_teds_sum": 0.0, "penalized_steds_sum": 0.0,
            "penalized_denom": n_gt,
            "match_modes": [],
        }

    score_mat = [[0.0] * n_pr for _ in range(n_gt)]
    teds_mat = [[0.0] * n_pr for _ in range(n_gt)]
    steds_mat = [[0.0] * n_pr for _ in range(n_gt)]
    mode_mat = [["structure+text"] * n_pr for _ in range(n_gt)]

    gt_bboxes = [infer_gt_table_bbox_pt(gt_t, gt_lines or [], dpi) for gt_t in gt_tables]
    gt_toks = [extract_table_text_tokens(gt_t.get("html", "")) for gt_t in gt_tables]
    pr_toks = [extract_table_text_tokens(pr_t.get("html", "")) for pr_t in pred_tables]

    for gi in range(n_gt):
        for pi in range(n_pr):
            t_val = compute_teds(gt_tables[gi].get("html", ""), pred_tables[pi].get("html", ""), structure_only=False)
            s_val = compute_teds(gt_tables[gi].get("html", ""), pred_tables[pi].get("html", ""), structure_only=True)
            teds_mat[gi][pi] = t_val
            steds_mat[gi][pi] = s_val

            gb = gt_bboxes[gi]
            pb = pred_tables[pi].get("bbox_pt")
            union_tok = gt_toks[gi] | pr_toks[pi]
            tok_jacc = (len(gt_toks[gi] & pr_toks[pi]) / float(len(union_tok))) if union_tok else 0.0
            if gb is not None and pb is not None and len(pb) == 4:
                iou = bbox_iou(gb, pb)
                score_mat[gi][pi] = 0.45 * iou + 0.35 * (s_val / 100.0) + 0.20 * tok_jacc
                mode_mat[gi][pi] = "bbox+structure+text"
            else:
                score_mat[gi][pi] = 0.55 * (s_val / 100.0) + 0.45 * tok_jacc
                mode_mat[gi][pi] = "structure+text"

    cost = [[-score_mat[gi][pi] for pi in range(n_pr)] for gi in range(n_gt)]
    row_ind, col_ind = linear_sum_assignment(cost)

    tp = 0
    matched_teds: list[float] = []
    matched_steds: list[float] = []
    match_modes: list[str] = []
    for gi, pi in zip(row_ind, col_ind):
        if score_mat[gi][pi] >= min_match_score:
            tp += 1
            matched_teds.append(teds_mat[gi][pi])
            matched_steds.append(steds_mat[gi][pi])
            match_modes.append(mode_mat[gi][pi])

    fp = n_pr - tp
    fn = n_gt - tp
    denom = tp + fp + fn  # Penalizes BOTH missed GT and hallucinated FP tables!
    return {
        "tp": tp,
        "fp": fp,
        "fn": fn,
        "matched_teds": matched_teds,
        "matched_steds": matched_steds,
        "penalized_teds_sum": float(sum(matched_teds)),
        "penalized_steds_sum": float(sum(matched_steds)),
        "penalized_denom": denom,
        "match_modes": match_modes,
    }


def compute_reading_order_score(gt_texts: list[str], pred_texts: list[str]) -> float | None:
    """Pairwise order concordance (0..100 scale). Returns `None` when fewer than 2 GT blocks exist."""
    valid_gt = [normalize_text(g) for g in gt_texts if normalize_text(g)]
    if len(valid_gt) < 2:
        return None
    pred_norm = [normalize_text(p) for p in pred_texts]
    if not pred_norm:
        return 0.0
    matched_pos: list[int] = []
    for gn in valid_gt:
        best_idx = -1
        for pi, pn in enumerate(pred_norm):
            if gn in pn or (len(pn) > 8 and pn in gn):
                best_idx = pi
                break
        if best_idx < 0:
            prefix = gn[:18]
            for pi, pn in enumerate(pred_norm):
                if prefix and prefix in pn:
                    best_idx = pi
                    break
        if best_idx >= 0:
            matched_pos.append(best_idx)
    if len(matched_pos) < 2:
        return 0.0 if not matched_pos else (100.0 * (len(matched_pos) / float(len(valid_gt))) * 0.5)
    conc = 0
    total = 0
    for i in range(len(matched_pos)):
        for j in range(i + 1, len(matched_pos)):
            total += 1
            if matched_pos[i] < matched_pos[j]:
                conc += 1
    coverage = len(matched_pos) / float(len(valid_gt))
    return (conc / float(total)) * coverage * 100.0


def binary_prf(gt_flags: list[bool], pred_flags: list[bool]) -> dict[str, Any]:
    """Binary precision/recall/F1/accuracy on 0..100 scale with explicit counts (never optimistic)."""
    if len(gt_flags) != len(pred_flags) or not gt_flags:
        return {"status": STATUS_INCONCLUSIVE, "count": 0, "acc_pct": None, "precision_pct": None, "recall_pct": None, "f1_0_100": None}
    tp = sum(1 for g, p in zip(gt_flags, pred_flags) if g and p)
    fp = sum(1 for g, p in zip(gt_flags, pred_flags) if not g and p)
    fn = sum(1 for g, p in zip(gt_flags, pred_flags) if g and not p)
    tn = sum(1 for g, p in zip(gt_flags, pred_flags) if not g and not p)
    acc = 100.0 * (tp + tn) / float(len(gt_flags))
    prec = 100.0 * tp / float(tp + fp) if (tp + fp) > 0 else (None if (tp + fn) == 0 else 0.0)
    rec = 100.0 * tp / float(tp + fn) if (tp + fn) > 0 else None
    if prec is not None and rec is not None and (prec + rec) > 0:
        f1 = 2.0 * prec * rec / (prec + rec)
    elif (tp + fn) == 0 and fp == 0:
        f1 = None  # No positive examples in GT: do not claim F1=100%!
    else:
        f1 = 0.0
    return {
        "status": STATUS_PASS,
        "count": len(gt_flags),
        "tp": tp, "fp": fp, "fn": fn, "tn": tn,
        "acc_pct": round(acc, 4),
        "precision_pct": round(prec, 4) if prec is not None else None,
        "recall_pct": round(rec, 4) if rec is not None else None,
        "f1_0_100": round(f1, 4) if f1 is not None else None,
    }


def multiclass_metrics(gt_labels: list[int], pred_labels: list[int]) -> dict[str, Any]:
    if len(gt_labels) != len(pred_labels) or not gt_labels:
        return {"status": STATUS_INCONCLUSIVE, "count": 0, "acc_pct": None, "macro_f1_0_100": None, "per_class_recall_pct": {}}
    acc = 100.0 * sum(1 for g, p in zip(gt_labels, pred_labels) if g == p) / float(len(gt_labels))
    classes = sorted(set(gt_labels) | set(pred_labels))
    gt_present = sorted(set(gt_labels))
    f1s: list[float] = []
    recalls: dict[str, float] = {}
    for c in gt_present:
        tp = sum(1 for g, p in zip(gt_labels, pred_labels) if g == c and p == c)
        fp = sum(1 for g, p in zip(gt_labels, pred_labels) if g != c and p == c)
        fn = sum(1 for g, p in zip(gt_labels, pred_labels) if g == c and p != c)
        prec = tp / float(tp + fp) if (tp + fp) > 0 else 0.0
        rec = tp / float(tp + fn) if (tp + fn) > 0 else 0.0
        f1 = (2.0 * prec * rec / (prec + rec)) * 100.0 if (prec + rec) > 0 else 0.0
        f1s.append(f1)
        recalls[str(c)] = round(rec * 100.0, 4)
    return {
        "status": STATUS_PASS,
        "count": len(gt_labels),
        "classes_in_gt": gt_present,
        "classes_in_pred": classes,
        "acc_pct": round(acc, 4),
        "macro_f1_0_100": round(sum(f1s) / float(len(f1s)), 4) if f1s else None,
        "per_class_recall_pct": recalls,
    }


# Explicit unit specification (0..100 scale, equivalent 0..1 deltas documented alongside)
ACCEPTANCE_GATES = {
    "scale_note": "All F1/TEDS/RO/accuracy metrics are 0..100 scale (0.2 on 0..100 == 0.002 on 0..1).",
    "max_per_lang_cer_increase_pp": 0.1,
    "max_per_lang_wer_increase_pp": 0.2,
    "max_det_f1_drop_0_100": 0.2,           # == 0.002 on 0..1 scale
    "max_router_acc_drop_pp": 0.1,
    "max_flip_acc_drop_pp": 0.1,
    "max_teds_drop_0_100": 0.5,             # == 0.005 on 0..1 scale
    "max_struct_teds_drop_0_100": 0.5,
    "max_table_det_f1_drop_0_100": 0.5,
    "max_extra_fp_tables": 0,
    "max_layout_cls_acc_drop_pp": 0.5,
    "max_heading_recall_drop_pp": 0.5,
    "max_paragraph_recall_drop_pp": 0.5,
    "max_reading_order_drop_0_100": 0.5,
    "max_pii_recall_drop_pp": 0.0,
}

# Backwards-compatible alias for earlier tests referencing PHASE5_GATES
PHASE5_GATES = {
    "max_per_lang_cer_increase_pp": ACCEPTANCE_GATES["max_per_lang_cer_increase_pp"],
    "max_per_lang_wer_increase_pp": ACCEPTANCE_GATES["max_per_lang_wer_increase_pp"],
    "max_det_f1_drop": ACCEPTANCE_GATES["max_det_f1_drop_0_100"],
    "max_router_acc_drop_pp": ACCEPTANCE_GATES["max_router_acc_drop_pp"],
    "max_teds_drop": ACCEPTANCE_GATES["max_teds_drop_0_100"],
    "max_struct_teds_drop": ACCEPTANCE_GATES["max_struct_teds_drop_0_100"],
    "max_reading_order_drop": ACCEPTANCE_GATES["max_reading_order_drop_0_100"],
}


def _check_drop(
    failures: list[str],
    inconclusive: list[str],
    label: str,
    base_val: Any,
    cand_val: Any,
    max_drop: float,
    unit: str = "",
) -> None:
    if base_val is None or cand_val is None:
        inconclusive.append(f"{label} unavailable (base={base_val}, cand={cand_val})")
        return
    drop = float(base_val) - float(cand_val)
    if drop > max_drop:
        failures.append(f"{label} dropped {drop:.4f}{unit} > {max_drop}{unit} (base={base_val}, cand={cand_val})")


def check_phase5_gates(
    baseline: dict[str, Any],
    candidate: dict[str, Any],
    required_metrics: list[str] | None = None,
) -> dict[str, Any]:
    """Strict Phase 4/5 acceptance gate check returning `PASS | FAIL | INCONCLUSIVE | BLOCKED_BASELINE_FAILED`.

    Never permits optimistic pass on missing metrics, empty evaluation sets, or failed baselines.
    """
    if not baseline or baseline.get("status") in (STATUS_FAIL, STATUS_INCONCLUSIVE) or baseline.get("evaluation_ok") is False:
        return {
            "status": STATUS_BLOCKED_BASELINE,
            "passed": False,
            "failures": [f"Baseline invalid or failed: status={baseline.get('status')}, error={baseline.get('error')}"],
            "inconclusive_reasons": [],
            "worst_language": None,
            "worst_cer_delta_pp": None,
        }

    failures: list[str] = []
    inconclusive: list[str] = []

    if candidate.get("status") == STATUS_FAIL or candidate.get("evaluation_ok") is False:
        failures.append(f"Candidate evaluation failed: {candidate.get('error', 'unknown')}")

    for hard_zero_key in ("nan_inf_count", "crash_count", "missing_pages", "invalid_table_grids", "absent_tensors_count"):
        val = candidate.get(hard_zero_key)
        if val is None:
            if hard_zero_key in ("nan_inf_count", "crash_count"):
                inconclusive.append(f"Missing required safety counter: {hard_zero_key}")
        elif int(val) > 0:
            failures.append(f"{hard_zero_key}={val} > 0")

    req = required_metrics or []
    for k in req:
        if k not in baseline or baseline[k] is None:
            inconclusive.append(f"Baseline missing required metric: {k}")
        if k not in candidate or candidate[k] is None:
            inconclusive.append(f"Candidate missing required metric: {k}")

    # Check scalar drop metrics whenever present in baseline or required
    drop_specs = [
        ("det_f1", ACCEPTANCE_GATES["max_det_f1_drop_0_100"], " pts (0-100)"),
        ("router_acc_pct", ACCEPTANCE_GATES["max_router_acc_drop_pp"], " pp"),
        ("router_crop_acc_pct", ACCEPTANCE_GATES["max_router_acc_drop_pp"], " pp"),
        ("flip_acc_pct", ACCEPTANCE_GATES["max_flip_acc_drop_pp"], " pp"),
        ("teds", ACCEPTANCE_GATES["max_teds_drop_0_100"], " pts (0-100)"),
        ("struct_teds", ACCEPTANCE_GATES["max_struct_teds_drop_0_100"], " pts (0-100)"),
        ("penalized_teds", ACCEPTANCE_GATES["max_teds_drop_0_100"], " pts (0-100)"),
        ("table_det_f1", ACCEPTANCE_GATES["max_table_det_f1_drop_0_100"], " pts (0-100)"),
        ("layout_cls_acc_pct", ACCEPTANCE_GATES["max_layout_cls_acc_drop_pp"], " pp"),
        ("layout_cls_macro_f1", ACCEPTANCE_GATES["max_layout_cls_acc_drop_pp"], " pts (0-100)"),
        ("heading_recall_pct", ACCEPTANCE_GATES["max_heading_recall_drop_pp"], " pp"),
        ("paragraph_recall_pct", ACCEPTANCE_GATES["max_paragraph_recall_drop_pp"], " pp"),
        ("reading_order", ACCEPTANCE_GATES["max_reading_order_drop_0_100"], " pts (0-100)"),
        ("pii_recall_pct", ACCEPTANCE_GATES["max_pii_recall_drop_pp"], " pp"),
    ]
    for key, max_drop, unit in drop_specs:
        if key in baseline or key in candidate or key in req:
            _check_drop(failures, inconclusive, key, baseline.get(key), candidate.get(key), max_drop, unit)

    # Extra false-positive tables check
    if "false_positive_tables" in baseline and "false_positive_tables" in candidate:
        b_fp = baseline["false_positive_tables"]
        c_fp = candidate["false_positive_tables"]
        if b_fp is not None and c_fp is not None and int(c_fp) > int(b_fp) + ACCEPTANCE_GATES["max_extra_fp_tables"]:
            failures.append(f"false_positive_tables increased: {c_fp} > {b_fp}")

    # Per-language strict check: every baseline language MUST exist in candidate!
    base_langs = baseline.get("per_language")
    cand_langs = candidate.get("per_language")
    worst_cer_delta: float | None = None
    worst_lang: str | None = None
    if isinstance(base_langs, dict) and base_langs:
        if not isinstance(cand_langs, dict) or not cand_langs:
            failures.append("Candidate missing per_language evaluation map")
        else:
            for lang, bstats in sorted(base_langs.items()):
                if lang not in cand_langs:
                    failures.append(f"[{lang}] missing from candidate per_language evaluation")
                    continue
                cstats = cand_langs[lang]
                b_cer, c_cer = bstats.get("cer_pct"), cstats.get("cer_pct")
                b_wer, c_wer = bstats.get("wer_pct"), cstats.get("wer_pct")
                if b_cer is None or c_cer is None or b_wer is None or c_wer is None:
                    inconclusive.append(f"[{lang}] incomplete CER/WER values")
                    continue
                d_cer = float(c_cer) - float(b_cer)
                d_wer = float(c_wer) - float(b_wer)
                if worst_cer_delta is None or d_cer > worst_cer_delta:
                    worst_cer_delta = d_cer
                    worst_lang = lang
                if d_cer > ACCEPTANCE_GATES["max_per_lang_cer_increase_pp"]:
                    failures.append(f"[{lang}] CER delta +{d_cer:.4f}pp > +{ACCEPTANCE_GATES['max_per_lang_cer_increase_pp']}pp")
                if d_wer > ACCEPTANCE_GATES["max_per_lang_wer_increase_pp"]:
                    failures.append(f"[{lang}] WER delta +{d_wer:.4f}pp > +{ACCEPTANCE_GATES['max_per_lang_wer_increase_pp']}pp")

    if failures:
        status = STATUS_FAIL
    elif inconclusive:
        status = STATUS_INCONCLUSIVE
    else:
        status = STATUS_PASS

    return {
        "status": status,
        "passed": status == STATUS_PASS,
        "failures": failures,
        "inconclusive_reasons": inconclusive,
        "worst_language": worst_lang,
        "worst_cer_delta_pp": round(worst_cer_delta, 4) if worst_cer_delta is not None else None,
    }

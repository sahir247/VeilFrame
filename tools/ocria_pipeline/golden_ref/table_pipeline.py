"""LayoutNet multimodal preprocessor, AxialGridHead TNET executor, and table/layout decoder.

Ported directly from `run-llama/liteparse` (`table_model/{features.rs,net.rs,decode.rs,mod.rs}`).
"""

from __future__ import annotations

import json
import math
import re
import struct
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import numpy as np
import onnxruntime as ort
import torch
import torch.nn as nn
import torch.nn.functional as F

from .img_ops import resize_area, rgb_to_gray

BLOCK_CLASSES = (
    "Text",
    "Heading",
    "Title",
    "PageHeader",
    "PageFooter",
    "List",
    "Table",
    "Caption",
    "Footnote",
    "Formula",
    "Code",
    "FigureText",
    "KeyValue",
)

FEAT_DIM = 68
N_FOURIER = 8
DARK = 170
DEFAULT_IMG_SIDE = 768
CELL_MARGIN = 1.5
STACK_GAP = 0.8
STACK_GAP_HDR = 0.8
GATE = 3.0


@dataclass(slots=True)
class LayoutUnit:
    bx: list[float]       # reading-frame [x0, y0, x1, y1] in points
    pbox: list[float]     # rendered-page [x0, y0, x1, y1] in points
    text: str
    h: float
    bold: bool | None = None
    minor: bool = False
    proj: dict[str, Any] | None = None


@dataclass(slots=True)
class Rules:
    h: list[list[float]]  # [y_pt, x0_pt, x1_pt]
    v: list[list[float]]  # [x_pt, y0_pt, y1_pt]


def _is_numeric_text(t: str) -> bool:
    s = t.strip().rstrip("%").replace(",", "").replace(" ", "")
    if not s:
        return False
    has_digit = any(ch.isdigit() for ch in s)
    return has_digit and all(ch.isdigit() or ch in "+-.()$€£¥₹" for ch in s)


def _is_caption(text: str) -> bool:
    return bool(re.match(r"^\s*(?:table|tab\.|figure|fig\.|exhibit|chart|source|note)s?\b", text, re.I))


def detect_rules(gray: np.ndarray, scale: float) -> Rules:
    """Detect horizontal and vertical rule lines via 8-connected union-find (`features.rs::detect_rules`)
    with dark-background interior sliver suppression."""
    h_px, w_px = gray.shape
    if h_px <= 0 or w_px <= 0:
        return Rules(h=[], v=[])
    safe_scale = max(float(scale), 0.01)
    ink = gray < DARK
    lh = max(15, int(float(w_px) * 0.03))
    lv = max(15, int(float(h_px) * 0.03))
    max_thick = 2.5 * safe_scale
    flank_off = max(2, int(round(1.2 * safe_scale)))

    def has_light_flank(is_h: bool, l0: int, l1: int, a0: int, a1: int) -> bool:
        ortho_max = (h_px - 1) if is_h else (w_px - 1)
        p_low = l0 - flank_off
        p_high = l1 + flank_off
        if p_low < 0 or p_high > ortho_max:
            return True
        span = max(a1 - a0 + 1, 1)
        step = max(1, span // 48)
        idx = np.arange(a0, a1 + 1, step)
        if is_h:
            low_ratio = float(np.mean(gray[p_low, idx] >= DARK))
            high_ratio = float(np.mean(gray[p_high, idx] >= DARK))
        else:
            low_ratio = float(np.mean(gray[idx, p_low] >= DARK))
            high_ratio = float(np.mean(gray[idx, p_high] >= DARK))
        return low_ratio >= 0.35 or high_ratio >= 0.35

    def extract_components(mask_2d: np.ndarray, min_len: int, is_h: bool) -> list[list[float]]:
        n_lines, _ = mask_2d.shape
        padded = np.pad(mask_2d.astype(np.uint8), ((0, 0), (1, 1)), constant_values=0)
        diffs = np.diff(padded, axis=1)
        ids: list[tuple[int, int, int]] = []
        first = [0] * (n_lines + 1)
        for line in range(n_lines):
            first[line] = len(ids)
            starts = np.where(diffs[line] == 1)[0]
            ends = np.where(diffs[line] == 255)[0] - 1  # uint8 wrap -1 -> 255
            for s, e in zip(starts, ends):
                if (e - s + 1) >= min_len:
                    ids.append((line, int(s), int(e)))
        first[n_lines] = len(ids)
        total = len(ids)
        if total == 0:
            return []
        parent = list(range(total))

        def root(x: int) -> int:
            while parent[x] != x:
                parent[x] = parent[parent[x]]
                x = parent[x]
            return x

        for line in range(1, n_lines):
            ai, a_end = first[line - 1], first[line]
            bi, b_end = first[line], first[line + 1]
            while ai < a_end and bi < b_end:
                _, s0, e0 = ids[ai]
                _, s1, e1 = ids[bi]
                if s1 <= e0 + 1 and e1 + 1 >= s0:
                    ra, rb = root(ai), root(bi)
                    if ra != rb:
                        parent[ra] = rb
                if e0 <= e1:
                    ai += 1
                else:
                    bi += 1

        comp: dict[int, list[int]] = {}
        for i, (line, s, e) in enumerate(ids):
            r = root(i)
            c = comp.get(r)
            if c is None:
                comp[r] = [line, line, s, e]
            else:
                if line < c[0]:
                    c[0] = line
                if line > c[1]:
                    c[1] = line
                if s < c[2]:
                    c[2] = s
                if e > c[3]:
                    c[3] = e

        def round1(v: float) -> float:
            return round(v * 10.0) / 10.0

        out: list[list[float]] = []
        for l0, l1, s, e in comp.values():
            thick = float(l1 - l0 + 1)
            if thick > max_thick:
                continue
            if not has_light_flank(is_h, l0, l1, s, e):
                continue
            mid = (float(l0) + thick * 0.5) / safe_scale
            out.append([round1(mid), round1(float(s) / safe_scale), round1(float(e + 1) / safe_scale)])
        return out

    return Rules(h=extract_components(ink, lh, True), v=extract_components(ink.T, lv, False))


def unit_rule_features(boxes: np.ndarray, rules: Rules | None, hs: np.ndarray) -> np.ndarray:
    """[N, 4] flags for rule segments near top/bottom/left/right of each unit."""
    n = len(boxes)
    out = np.zeros((n, 4), dtype=np.float32)
    if rules is None:
        return out
    for i in range(n):
        x0, y0, x1, y1 = boxes[i]
        hh = max(float(hs[i]), 0.5)
        for ry, rx0, rx1 in rules.h:
            if min(x1, rx1) - max(x0, rx0) > 0.0:
                above = y0 - ry
                below = ry - y1
                if -0.3 * hh <= above < 1.5 * hh:
                    out[i, 0] = 1.0
                if -0.3 * hh <= below < 1.5 * hh:
                    out[i, 1] = 1.0
        for rx, ry0, ry1 in rules.v:
            if min(y1, ry1) - max(y0, ry0) > 0.0:
                left = x0 - rx
                right = rx - x1
                if -0.3 * hh <= left < 2.0 * hh:
                    out[i, 2] = 1.0
                if -0.3 * hh <= right < 2.0 * hh:
                    out[i, 3] = 1.0
    return out


def pair_rule_features(boxes: np.ndarray, rules: Rules | None) -> np.ndarray:
    """[N, N, 2] rule-crossing counts normalized by cap=3.0."""
    n = len(boxes)
    out = np.zeros((n, n, 2), dtype=np.float32)
    if rules is None or n == 0:
        return out
    cx = 0.5 * (boxes[:, 0] + boxes[:, 2])
    cy = 0.5 * (boxes[:, 1] + boxes[:, 3])
    cap = 3.0

    if rules.h:
        h_arr = np.asarray(rules.h, dtype=np.float32)  # [R, 3]
        hcov = (h_arr[:, 1][None, :] <= boxes[:, 2][:, None]) & (h_arr[:, 2][None, :] >= boxes[:, 0][:, None])
        ry = h_arr[:, 0][None, None, :]
        cy_lo = np.minimum(cy[:, None], cy[None, :])[:, :, None]
        cy_hi = np.maximum(cy[:, None], cy[None, :])[:, :, None]
        cov_ij = hcov[:, None, :] & hcov[None, :, :]
        cnt_h = np.sum((ry > cy_lo) & (ry < cy_hi) & cov_ij, axis=2)
        out[:, :, 0] = np.minimum(cnt_h.astype(np.float32), cap) / cap

    if rules.v:
        v_arr = np.asarray(rules.v, dtype=np.float32)
        vcov = (v_arr[:, 1][None, :] <= boxes[:, 3][:, None]) & (v_arr[:, 2][None, :] >= boxes[:, 1][:, None])
        rx = v_arr[:, 0][None, None, :]
        cx_lo = np.minimum(cx[:, None], cx[None, :])[:, :, None]
        cx_hi = np.maximum(cx[:, None], cx[None, :])[:, :, None]
        cov_ij = vcov[:, None, :] & vcov[None, :, :]
        cnt_v = np.sum((rx > cx_lo) & (rx < cx_hi) & cov_ij, axis=2)
        out[:, :, 1] = np.minimum(cnt_v.astype(np.float32), cap) / cap

    return out


def unit_features(units: list[LayoutUnit], wh: tuple[float, float], rules: Rules | None) -> np.ndarray:
    """Build exact `[N, 68]` unit feature matrix (`features.rs::unit_features`)."""
    n = len(units)
    if n == 0:
        return np.zeros((0, FEAT_DIM), dtype=np.float32)
    w_pg = max(float(wh[0]), 1.0)
    h_pg = max(float(wh[1]), 1.0)
    f = np.zeros((n, FEAT_DIM), dtype=np.float32)
    bx = np.asarray([u.bx for u in units], dtype=np.float32)
    pb = np.asarray([u.pbox for u in units], dtype=np.float32)
    hs = np.maximum(np.asarray([u.h for u in units], dtype=np.float32), 0.5)
    hm = max(float(np.median(hs)), 0.5)
    mid = 0.5 * (bx[:, 1] + bx[:, 3])
    rf = unit_rule_features(pb, rules, hs)

    for i, u in enumerate(units):
        same = np.abs(mid - mid[i]) < 0.5 * np.maximum(hs, hs[i])
        n_row = float(np.sum(same))
        mask_l = same & (np.arange(n) != i) & (bx[:, 2] <= bx[i, 0] + 0.5 * hs[i])
        mask_r = same & (np.arange(n) != i) & (bx[:, 0] >= bx[i, 2] - 0.5 * hs[i])
        gap_l = min(20.0, float(bx[i, 0] - np.max(bx[mask_l, 2])) / hm) if np.any(mask_l) else 20.0
        gap_r = min(20.0, float(np.min(bx[mask_r, 0]) - bx[i, 2]) / hm) if np.any(mask_r) else 20.0

        cx = float((bx[i, 0] + bx[i, 2]) * 0.5 / w_pg)
        cy = float((bx[i, 1] + bx[i, 3]) * 0.5 / h_pg)
        t = (u.proj or {}).get("feat_text", u.text) if u.proj else u.text
        tlen = float(len(t))
        n_alpha = float(sum(1 for c in t if c.isalpha()))
        n_dig = float(sum(1 for c in t if c.isdigit()))
        n_up = float(sum(1 for c in t if c.isupper()))
        tr = t.rstrip()
        words = float(len(t.split()))

        f[i, 0] = cx
        f[i, 1] = cy
        f[i, 2] = float(bx[i, 2] - bx[i, 0]) / w_pg
        f[i, 3] = float(bx[i, 3] - bx[i, 1]) / h_pg
        f[i, 4] = float(bx[i, 0]) / w_pg
        f[i, 5] = float(bx[i, 2]) / w_pg
        f[i, 6] = float(bx[i, 1]) / h_pg
        f[i, 7] = float(bx[i, 3]) / h_pg
        f[i, 8] = float(hs[i]) / hm
        f[i, 9] = math.log1p(tlen) / 5.0
        f[i, 10] = math.log1p(words) / 3.0
        f[i, 11] = n_dig / max(tlen, 1.0)
        f[i, 12] = n_alpha / max(tlen, 1.0)
        f[i, 13] = n_up / max(n_alpha, 1.0)
        f[i, 14] = 1.0 if _is_numeric_text(t) else 0.0
        f[i, 15] = 1.0 if tr.endswith((".", ":", ";", ",")) else 0.0
        f[i, 16] = math.log1p(n_row) / 3.0
        f[i, 17] = gap_l / 20.0
        f[i, 18] = gap_r / 20.0
        f[i, 19] = 1.0 if u.bold is True else 0.0
        f[i, 20] = 0.0 if u.bold is None else 1.0

        k = 21
        for q in range(N_FOURIER):
            fr = (2.0 ** q) * math.pi
            f[i, k] = math.sin(fr * cx)
            f[i, k + 1] = math.cos(fr * cx)
            f[i, k + 2] = math.sin(fr * cy)
            f[i, k + 3] = math.cos(fr * cy)
            k += 4

        if u.proj:
            f[i, k] = 1.0
            f[i, k + 1] = float(u.proj.get("flow", 0.0))
            f[i, k + 2] = math.log1p(float(u.proj.get("lc", 0.0))) / 3.0
            f[i, k + 3] = math.log1p(float(u.proj.get("rc", 0.0))) / 3.0
            f[i, k + 4] = math.log1p(float(u.proj.get("cc", 0.0))) / 3.0
            snap = u.proj.get("snap", "")
            f[i, k + 5] = 1.0 if snap == "L" else 0.0
            f[i, k + 6] = 1.0 if snap == "R" else 0.0
            f[i, k + 7] = 1.0 if snap == "C" else 0.0
        k += 8

        if rules is not None:
            f[i, k : k + 4] = rf[i]
            f[i, k + 4] = 1.0
        k += 5

        f[i, k] = float(u.proj.get("block", -1.0)) if u.proj else -1.0
        f[i, k + 1] = float(u.proj.get("leaf", -1.0)) if u.proj else -1.0
    return f


def input_with_side(
    gray: np.ndarray,
    pboxes: list[list[float]],
    dpi: float,
    side: int = DEFAULT_IMG_SIDE,
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Build `(image [1,1,side,side], boxes [1,N,4], valid [1,2])` for LayoutNet."""
    h0, w0 = gray.shape
    scale_pt_to_px = dpi / 72.0
    s = float(side) / float(max(w0, h0, 1))
    tw = max(8, min(side, int(round(w0 * s))))
    th = max(8, min(side, int(round(h0 * s))))
    resized = resize_area(gray, tw, th)
    canvas = np.zeros((1, 1, side, side), dtype=np.float32)
    canvas[0, 0, :th, :tw] = (255.0 - resized.astype(np.float32)) / 255.0

    k_eff = scale_pt_to_px * s
    f_box = k_eff / float(side)
    boxes_arr = np.clip(np.asarray(pboxes, dtype=np.float32) * f_box, 0.0, 1.0)[None, :, :]
    valid_arr = np.array([[float(tw) / float(side), float(th) / float(side)]], dtype=np.float32)
    return canvas, boxes_arr, valid_arr


class AxialBlockTorch(nn.Module):
    """Exact PyTorch implementation of `AxialBlock` matching `tablenet_axial.bin` / `TN16` / `TNMX`."""

    def __init__(self, d: int = 128, heads: int = 4) -> None:
        super().__init__()
        self.d = d
        self.heads = heads
        self.rn = nn.LayerNorm(d, eps=1e-5)
        self.ra_in = nn.Linear(d, 3 * d)
        self.ra_out = nn.Linear(d, d)
        self.cn = nn.LayerNorm(d, eps=1e-5)
        self.ca_in = nn.Linear(d, 3 * d)
        self.ca_out = nn.Linear(d, d)
        self.fn_norm = nn.LayerNorm(d, eps=1e-5)
        self.ff0 = nn.Linear(d, 2 * d)  # sized from loaded weights below
        self.ff2 = nn.Linear(2 * d, d)
        self.compute_dtypes: dict[str, str] = {}

    def _run_linear(self, mod: nn.Linear, key: str, x: torch.Tensor) -> torch.Tensor:
        if self.compute_dtypes.get(key, "float32") == "float16":
            w = mod.weight.half()
            b = mod.bias.half() if mod.bias is not None else None
            return F.linear(x.half(), w, b).float()
        return mod(x)

    def _run_ln(self, mod: nn.LayerNorm, key: str, x: torch.Tensor) -> torch.Tensor:
        if self.compute_dtypes.get(key, "float32") == "float16":
            return F.layer_norm(
                x.half(),
                mod.normalized_shape,
                mod.weight.half() if mod.weight is not None else None,
                mod.bias.half() if mod.bias is not None else None,
                mod.eps,
            ).float()
        return mod(x)

    def _mha_1d(
        self,
        in_proj: nn.Linear,
        in_key: str,
        out_proj: nn.Linear,
        out_key: str,
        heads: int,
        x: torch.Tensor,
    ) -> torch.Tensor:
        bsz, seq_len, d = x.shape
        hd = d // heads
        qkv = self._run_linear(in_proj, in_key, x).view(bsz, seq_len, 3, heads, hd).permute(2, 0, 3, 1, 4)
        q, k, v = qkv[0], qkv[1], qkv[2]
        attn = F.softmax(torch.matmul(q, k.transpose(-2, -1)) / math.sqrt(hd), dim=-1)
        ctx = torch.matmul(attn, v).permute(0, 2, 1, 3).contiguous().view(bsz, seq_len, d)
        return self._run_linear(out_proj, out_key, ctx)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        # x: [R, C, D]
        h = self._run_ln(self.rn, "rn", x)
        x = x + self._mha_1d(self.ra_in, "ra_in", self.ra_out, "ra_out", self.heads, h)
        h_c = self._run_ln(self.cn, "cn", x).transpose(0, 1)  # [C, R, D]
        x = x + self._mha_1d(self.ca_in, "ca_in", self.ca_out, "ca_out", self.heads, h_c).transpose(0, 1)
        ff_h = self._run_linear(self.ff0, "ff0", self._run_ln(self.fn_norm, "fn_norm", x))
        x = x + self._run_linear(self.ff2, "ff2", F.relu(ff_h))
        return x


class AxialGridHead(nn.Module):
    """Custom `TNET` / `TN16` / `TNMX` binary loader and executor for `tablenet_axial`."""

    def __init__(self, cell_in: int, d: int, layers: int, heads: int, ffn_dim: int) -> None:
        super().__init__()
        self.d = d
        self.cell_proj = nn.Linear(cell_in, d)
        blocks = []
        for _ in range(layers):
            blk = AxialBlockTorch(d=d, heads=heads)
            blk.ff0 = nn.Linear(d, ffn_dim)
            blk.ff2 = nn.Linear(ffn_dim, d)
            blocks.append(blk)
        self.blocks = nn.ModuleList(blocks)
        self.merge_r = nn.Linear(2 * d, 1)
        self.merge_d = nn.Linear(2 * d, 1)
        self.hdr = nn.Linear(d, 1)
        self.precision_map: dict[str, dict[str, Any]] = {}
        self.module_compute_dtypes: dict[str, str] = {}
        self.source_format: str = "TNET"

    def _run_top_linear(self, mod: nn.Linear, key: str, x: torch.Tensor) -> torch.Tensor:
        if self.module_compute_dtypes.get(key, "float32") == "float16":
            w = mod.weight.half()
            b = mod.bias.half() if mod.bias is not None else None
            return F.linear(x.half(), w, b).float()
        return mod(x)

    @classmethod
    def from_tnet_bin(cls, bin_path: Path) -> tuple["AxialGridHead", dict[str, Any]]:
        """Load any supported Axial Head container (`TNET`, `TN16`, or `TNMX`) with exact decoded weights."""
        import sys
        _pdir = str(Path(__file__).resolve().parents[1])
        if _pdir not in sys.path:
            sys.path.insert(0, _pdir)
        from axial_codec import apply_axial_compute_dtypes, read_axial_archive

        tensors_np, hdr, precision_map = read_axial_archive(bin_path)
        tensors = {k: torch.from_numpy(v) for k, v in tensors_np.items()}

        ax_cfg = hdr["cfg"]["axial"]
        d = int(ax_cfg["d"])
        layers = int(ax_cfg["layers"])
        heads = int(ax_cfg["heads"])
        cell_in = int(tensors["axial.cell_proj.weight"].shape[1])
        ffn_dim = int(tensors["axial.blocks.0.ff.0.weight"].shape[0])

        model = cls(cell_in=cell_in, d=d, layers=layers, heads=heads, ffn_dim=ffn_dim)
        model.precision_map = precision_map
        model.source_format = str(hdr.get("_container_magic", "TNET"))
        with torch.no_grad():
            model.cell_proj.weight.copy_(tensors["axial.cell_proj.weight"])
            model.cell_proj.bias.copy_(tensors["axial.cell_proj.bias"])
            for li, blk in enumerate(model.blocks):
                p = f"axial.blocks.{li}"
                blk.rn.weight.copy_(tensors[f"{p}.rn.weight"])
                blk.rn.bias.copy_(tensors[f"{p}.rn.bias"])
                blk.ra_in.weight.copy_(tensors[f"{p}.ra.in_proj_weight"])
                blk.ra_in.bias.copy_(tensors[f"{p}.ra.in_proj_bias"])
                blk.ra_out.weight.copy_(tensors[f"{p}.ra.out_proj.weight"])
                blk.ra_out.bias.copy_(tensors[f"{p}.ra.out_proj.bias"])
                blk.cn.weight.copy_(tensors[f"{p}.cn.weight"])
                blk.cn.bias.copy_(tensors[f"{p}.cn.bias"])
                blk.ca_in.weight.copy_(tensors[f"{p}.ca.in_proj_weight"])
                blk.ca_in.bias.copy_(tensors[f"{p}.ca.in_proj_bias"])
                blk.ca_out.weight.copy_(tensors[f"{p}.ca.out_proj.weight"])
                blk.ca_out.bias.copy_(tensors[f"{p}.ca.out_proj.bias"])
                blk.fn_norm.weight.copy_(tensors[f"{p}.fn.weight"])
                blk.fn_norm.bias.copy_(tensors[f"{p}.fn.bias"])
                blk.ff0.weight.copy_(tensors[f"{p}.ff.0.weight"])
                blk.ff0.bias.copy_(tensors[f"{p}.ff.0.bias"])
                blk.ff2.weight.copy_(tensors[f"{p}.ff.2.weight"])
                blk.ff2.bias.copy_(tensors[f"{p}.ff.2.bias"])
            model.merge_r.weight.copy_(tensors["axial.merge_r.weight"])
            model.merge_r.bias.copy_(tensors["axial.merge_r.bias"])
            model.merge_d.weight.copy_(tensors["axial.merge_d.weight"])
            model.merge_d.bias.copy_(tensors["axial.merge_d.bias"])
            model.hdr.weight.copy_(tensors["axial.hdr.weight"])
            model.hdr.bias.copy_(tensors["axial.hdr.bias"])

        mod_comp = apply_axial_compute_dtypes(model, precision_map)
        model.module_compute_dtypes = mod_comp
        for li, blk in enumerate(model.blocks):
            prefix = f"blocks.{li}."
            blk.compute_dtypes = {k[len(prefix):]: v for k, v in mod_comp.items() if k.startswith(prefix)}
        model.eval()
        return model, hdr

    def forward(self, grid_feats: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        """Run 2D axial attention over `[R, C, d_in]` returning `(merge_r, merge_d, hdr)`."""
        h = self._run_top_linear(self.cell_proj, "cell_proj", grid_feats)
        for blk in self.blocks:
            h = blk(h)
        r_pairs = torch.cat([h[:, :-1, :], h[:, 1:, :]], dim=-1)  # [R, C-1, 2d]
        d_pairs = torch.cat([h[:-1, :, :], h[1:, :, :]], dim=-1)  # [R-1, C, 2d]
        mr = self._run_top_linear(self.merge_r, "merge_r", r_pairs).squeeze(-1).reshape(-1)
        md = self._run_top_linear(self.merge_d, "merge_d", d_pairs).squeeze(-1).reshape(-1)
        hd = self._run_top_linear(self.hdr, "hdr", h).squeeze(-1).reshape(-1)
        return mr, md, hd


def avg_link(p: np.ndarray, thresh: float = 0.0) -> list[list[int]]:
    """Average-linkage clustering while mean pair score > thresh (`decode.rs::avg_link`)."""
    n = p.shape[0]
    if n == 0:
        return []
    groups = [[i] for i in range(n)]
    s = p.astype(np.float64, copy=True)
    cnt = np.ones((n, n), dtype=np.float64)
    alive = list(range(n))

    while len(alive) > 1:
        best_val = -float("inf")
        best_pair: tuple[int, int] | None = None
        for ia in range(len(alive)):
            ga = alive[ia]
            for ib in range(ia + 1, len(alive)):
                gb = alive[ib]
                val = s[ga, gb] / cnt[ga, gb]
                if val > best_val:
                    best_val = val
                    best_pair = (ia, ib)
        if best_pair is None or best_val <= thresh:
            break
        ia, ib = best_pair
        ga, gb = alive[ia], alive[ib]
        groups[ga].extend(groups[gb])
        s[ga, :] += s[gb, :]
        s[:, ga] += s[:, gb]
        cnt[ga, :] += cnt[gb, :]
        cnt[:, ga] += cnt[:, gb]
        alive.pop(ib)

    return [sorted(groups[g]) for g in alive]


def _span_link(p: np.ndarray) -> list[list[int]]:
    n = p.shape[0]
    if n <= 1:
        return [[i] for i in range(n)]
    br: list[int] = []
    for i in range(n):
        nb = [j for j in range(n) if j != i and p[i, j] > 0.0]
        if len(nb) < 2:
            continue
        tot = 0
        negc = 0
        for a in range(len(nb)):
            for b in range(a + 1, len(nb)):
                tot += 1
                if p[nb[a], nb[b]] < -1.0:
                    negc += 1
        if tot > 0 and (negc / float(tot)) > 0.3:
            br.append(i)
    core = [i for i in range(n) if i not in br]
    if not core:
        return avg_link(p, 0.0)
    sub = p[np.ix_(core, core)]
    groups = [[core[i] for i in g] for g in avg_link(sub, 0.0)]
    for i in br:
        means = [sum(float(p[i, j]) for j in g) / max(len(g), 1) for g in groups]
        hits = [k for k, m in enumerate(means) if m > 0.0]
        if not hits:
            hits = [int(np.argmax(means))]
        for k in hits:
            groups[k].append(i)
    return [sorted(g) for g in groups]


@dataclass(slots=True)
class GridCell:
    r0: int
    c0: int
    r1: int
    c1: int
    text: str
    bx: list[float]


@dataclass(slots=True)
class DecodedTable:
    cells: list[GridCell]
    head_rows: list[int]
    n_rows: int
    n_cols: int
    bbox: list[float]
    group_indices: list[int]

    def to_html(self) -> str:
        occ: set[tuple[int, int]] = set()
        by_pos = {(c.r0, c.c0): c for c in self.cells}
        lines = ["<table>"]
        for r in range(self.n_rows):
            tag = "th" if r in self.head_rows else "td"
            row_cells = []
            for c in range(self.n_cols):
                if (r, c) in occ:
                    continue
                cell = by_pos.get((r, c))
                if cell is None:
                    row_cells.append(f"<{tag}></{tag}>")
                    continue
                rs = cell.r1 - cell.r0 + 1
                cs = cell.c1 - cell.c0 + 1
                for rr in range(cell.r0, cell.r1 + 1):
                    for cc in range(cell.c0, cell.c1 + 1):
                        occ.add((rr, cc))
                attrs = ""
                if rs > 1:
                    attrs += f' rowspan="{rs}"'
                if cs > 1:
                    attrs += f' colspan="{cs}"'
                txt = (
                    cell.text.replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                )
                row_cells.append(f"<{tag}{attrs}>{txt}</{tag}>")
            lines.append("<tr>" + "".join(row_cells) + "</tr>")
        lines.append("</table>")
        return "\n".join(lines)


def _reading_order_boxes(boxes: list[list[float]]) -> list[int]:
    order = sorted(range(len(boxes)), key=lambda i: boxes[i][1])
    lines: list[list[Any]] = []  # [y0, y1, [idx]]
    for k in order:
        b = boxes[k]
        placed = False
        for ln in lines:
            ov = min(ln[1], b[3]) - max(ln[0], b[1])
            if ov > 0.5 * min(ln[1] - ln[0], b[3] - b[1]):
                ln[2].append(k)
                ln[0] = min(ln[0], b[1])
                ln[1] = max(ln[1], b[3])
                placed = True
                break
        if not placed:
            lines.append([b[1], b[3], [k]])
    lines.sort(key=lambda ln: ln[0])
    out: list[int] = []
    for _, _, ks in lines:
        ks.sort(key=lambda idx: boxes[idx][0])
        out.extend(ks)
    return out


def _bbox_of(units: list[LayoutUnit], idxs: list[int]) -> list[float]:
    return [
        min(units[i].bx[0] for i in idxs),
        min(units[i].bx[1] for i in idxs),
        max(units[i].bx[2] for i in idxs),
        max(units[i].bx[3] for i in idxs),
    ]


def decode_tables_from_logits(
    units: list[LayoutUnit],
    node_logits: np.ndarray,
    pair_logits: np.ndarray,
    axial_head: AxialGridHead | None = None,
    x_emb: np.ndarray | None = None,
    capture_tensors: dict[str, Any] | None = None,
) -> list[DecodedTable]:
    """Decode tables from LayoutNet logits and refine via `AxialGridHead`."""
    n = len(units)
    on = [i for i in range(n) if float(node_logits[i, 0]) > 0.0]
    if len(on) < 2:
        return []
    sub_p0 = pair_logits[0][np.ix_(on, on)]
    groups = [[on[i] for i in g] for g in avg_link(sub_p0, 0.0) if len(g) >= 2]
    if not groups:
        return []

    taken = [False] * n
    for g in groups:
        for i in g:
            taken[i] = True
    for g in groups:
        gb = _bbox_of(units, g)
        for i in range(n):
            if taken[i] or float(node_logits[i, 0]) < -8.0:
                continue
            ux = 0.5 * (units[i].bx[0] + units[i].bx[2])
            uy = 0.5 * (units[i].bx[1] + units[i].bx[3])
            if gb[0] <= ux <= gb[2] and gb[1] <= uy <= gb[3]:
                g.append(i)
                taken[i] = True
        g.sort()

    tables: list[DecodedTable] = []
    for t_idx, g in enumerate(groups):
        grid = _decode_one_grid(units, g, node_logits, pair_logits)
        if axial_head is not None and x_emb is not None and grid.n_rows >= 2 and grid.n_cols >= 2:
            ax_cap = capture_tensors if (capture_tensors is not None and t_idx == 0) else None
            refined = _refine_grid_axial(axial_head, x_emb, units, g, grid, capture_tensors=ax_cap)
            if refined is not None:
                grid = refined
        tables.append(grid)
    tables.sort(key=lambda t: (t.bbox[1], t.bbox[0]))
    return tables


def _decode_one_grid(
    units: list[LayoutUnit],
    idx: list[int],
    node_logits: np.ndarray,
    pair_logits: np.ndarray,
) -> DecodedTable:
    m = len(idx)
    bxs = [units[i].bx for i in idx]
    hh = [max(b[3] - b[1], 1e-3) for b in bxs]
    cell_p = np.zeros((m, m), dtype=np.float64)
    for a in range(m):
        for b in range(m):
            vgap = max(bxs[b][1] - bxs[a][3], bxs[a][1] - bxs[b][3])
            xov = min(bxs[a][2], bxs[b][2]) - max(bxs[a][0], bxs[b][0])
            both_hdr = float(node_logits[idx[a], 1]) > 0.0 and float(node_logits[idx[b], 1]) > 0.0
            lim = (STACK_GAP_HDR if both_hdr else STACK_GAP) * min(hh[a], hh[b])
            if -0.5 * hh[a] < vgap < lim and xov > 0.0:
                f = min(float(pair_logits[1, idx[a], idx[b]]), float(pair_logits[2, idx[a], idx[b]])) - CELL_MARGIN
            else:
                f = -float("inf")
            cell_p[a, b] = max(float(pair_logits[3, idx[a], idx[b]]), f)

    cells_idx = avg_link(cell_p, 0.0)
    nc = len(cells_idx)
    cb = [_bbox_of(units, [idx[i] for i in c]) for c in cells_idx]

    def cell_logits(head_k: int, lo: int, hi: int) -> np.ndarray:
        mat = np.zeros((nc, nc), dtype=np.float64)
        for a in range(nc):
            for b in range(a + 1, nc):
                s = sum(float(pair_logits[head_k, idx[i], idx[j]]) for i in cells_idx[a] for j in cells_idx[b])
                v = s / float(len(cells_idx[a]) * len(cells_idx[b]))
                if min(cb[a][hi], cb[b][hi]) - max(cb[a][lo], cb[b][lo]) <= 0.0:
                    v -= GATE
                mat[a, b] = mat[b, a] = v
        return mat

    rows = _span_link(cell_logits(1, 1, 3)) if nc > 1 else [[0]]
    cols = _span_link(cell_logits(2, 0, 2)) if nc > 1 else [[0]]
    rows.sort(key=lambda g: sum((cb[c][1] + cb[c][3]) * 0.5 for c in g) / len(g))
    cols.sort(key=lambda g: sum((cb[c][0] + cb[c][2]) * 0.5 for c in g) / len(g))

    r_in = [[] for _ in range(nc)]
    c_in = [[] for _ in range(nc)]
    for r, g in enumerate(rows):
        for c in g:
            r_in[c].append(r)
    for col, g in enumerate(cols):
        for c in g:
            c_in[c].append(col)

    n_rows0, n_cols0 = len(rows), len(cols)
    owner = [[-1] * n_cols0 for _ in range(n_rows0)]
    placed: list[GridCell] = []
    order = sorted(range(nc), key=lambda c: (min(r_in[c]), min(c_in[c])))
    for c in order:
        r0, r1 = min(r_in[c]), max(r_in[c])
        c0, c1 = min(c_in[c]), max(c_in[c])
        text_boxes = [units[idx[i]].bx for i in cells_idx[c]]
        txt = " ".join(units[idx[cells_idx[c][k]]].text for k in _reading_order_boxes(text_boxes))
        slots = [(rr, cc) for rr in range(r0, r1 + 1) for cc in range(c0, c1 + 1)]
        if any(owner[rr][cc] != -1 for rr, cc in slots):
            free = [(rr, cc) for rr, cc in slots if owner[rr][cc] == -1]
            if not free:
                o = owner[r0][c0]
                placed[o].text = f"{placed[o].text} {txt}".strip()
                continue
            r0 = r1 = free[0][0]
            c0 = c1 = free[0][1]
            slots = [(r0, c0)]
        pi = len(placed)
        placed.append(GridCell(r0=r0, c0=c0, r1=r1, c1=c1, text=txt, bx=cb[c]))
        for rr, cc in slots:
            owner[rr][cc] = pi

    head_rows = []
    for r, g in enumerate(rows):
        us = [i for c in g for i in cells_idx[c]]
        if us and (sum(1 for i in us if float(node_logits[idx[i], 1]) > 0.0) / float(len(us))) > 0.5:
            head_rows.append(r)

    return DecodedTable(
        cells=placed,
        head_rows=head_rows,
        n_rows=n_rows0,
        n_cols=n_cols0,
        bbox=_bbox_of(units, idx),
        group_indices=list(idx),
    )


def _refine_grid_axial(
    axial_head: AxialGridHead,
    x_emb: np.ndarray,
    units: list[LayoutUnit],
    group: list[int],
    grid: DecodedTable,
    merge_r_th: float = 3.0,
    merge_d_th: float = 99.0,
    capture_tensors: dict[str, Any] | None = None,
) -> DecodedTable | None:
    """Port of `table_model/mod.rs::refine_grid_axial` (strictly rectangular greedy merge)."""
    n_rows, n_cols = grid.n_rows, grid.n_cols
    d = x_emb.shape[1]
    if n_rows < 2 or n_cols < 2 or n_rows > 110 or n_cols > 48:
        return None
    tb = _bbox_of(units, group)
    tw = max(tb[2] - tb[0], 1.0)
    th = max(tb[3] - tb[1], 1.0)
    nx = lambda v: min(1.0, max(0.0, (v - tb[0]) / tw))
    ny = lambda v: min(1.0, max(0.0, (v - tb[1]) / th))

    row_lo = [float("inf")] * n_rows
    row_hi = [-float("inf")] * n_rows
    col_lo = [float("inf")] * n_cols
    col_hi = [-float("inf")] * n_cols
    for c in grid.cells:
        if c.r0 == c.r1 < n_rows:
            row_lo[c.r0] = min(row_lo[c.r0], ny(c.bx[1]))
            row_hi[c.r0] = max(row_hi[c.r0], ny(c.bx[3]))
        if c.c0 == c.c1 < n_cols:
            col_lo[c.c0] = min(col_lo[c.c0], nx(c.bx[0]))
            col_hi[c.c0] = max(col_hi[c.c0], nx(c.bx[2]))

    def fill_bands(lo: list[float], hi: list[float]) -> None:
        m = len(lo)
        valid = [k for k in range(m) if math.isfinite(lo[k]) and math.isfinite(hi[k]) and hi[k] > lo[k]]
        if not valid:
            for k in range(m):
                lo[k] = k / float(m)
                hi[k] = (k + 1) / float(m)
            return
        for k in range(m):
            if math.isfinite(lo[k]) and math.isfinite(hi[k]) and hi[k] > lo[k]:
                continue
            lt = max((j for j in valid if j < k), default=None)
            rt = min((j for j in valid if j > k), default=None)
            if lt is not None and rt is not None:
                t = (k - lt) / float(rt - lt)
                center = (1.0 - t) * 0.5 * (lo[lt] + hi[lt]) + t * 0.5 * (lo[rt] + hi[rt])
                band_h = 0.5 * ((hi[lt] - lo[lt]) + (hi[rt] - lo[rt]))
            elif lt is not None:
                band_h = hi[lt] - lo[lt]
                center = hi[lt] + (k - lt) * band_h - 0.5 * band_h
            elif rt is not None:
                band_h = hi[rt] - lo[rt]
                center = lo[rt] - (rt - k) * band_h + 0.5 * band_h
            else:
                center, band_h = 0.5, 1.0 / float(m)
            lo[k] = min(1.0, max(0.0, center - 0.45 * band_h))
            hi[k] = min(1.0, max(min(1.0, lo[k] + 1e-3), center + 0.45 * band_h))
        for k in range(m - 1):
            if hi[k] > lo[k + 1]:
                mid_v = 0.5 * (hi[k] + lo[k + 1])
                hi[k] = max(lo[k] + 1e-4, mid_v)
                lo[k + 1] = min(hi[k + 1] - 1e-4, mid_v)

    fill_bands(row_lo, row_hi)
    fill_bands(col_lo, col_hi)
    row_mid = [0.5 * (row_lo[r] + row_hi[r]) for r in range(n_rows)]
    col_mid = [0.5 * (col_lo[c] + col_hi[c]) for c in range(n_cols)]

    gf = np.zeros((n_rows, n_cols, d + 7), dtype=np.float32)
    cnt = np.zeros((n_rows, n_cols), dtype=np.int32)
    for ui in group:
        b = units[ui].bx
        ux = nx(0.5 * (b[0] + b[2]))
        uy = ny(0.5 * (b[1] + b[3]))
        r = min(range(n_rows), key=lambda a: abs(row_mid[a] - uy))
        c = min(range(n_cols), key=lambda a: abs(col_mid[a] - ux))
        gf[r, c, :d] += x_emb[ui]
        cnt[r, c] += 1
    for r in range(n_rows):
        for c in range(n_cols):
            if cnt[r, c] > 0:
                gf[r, c, :d] /= float(cnt[r, c])
                gf[r, c, d] = 1.0
            gf[r, c, d + 1] = col_lo[c]
            gf[r, c, d + 2] = row_lo[r]
            gf[r, c, d + 3] = col_hi[c]
            gf[r, c, d + 4] = row_hi[r]
            gf[r, c, d + 5] = col_hi[c] - col_lo[c]
            gf[r, c, d + 6] = row_hi[r] - row_lo[r]

    with torch.no_grad():
        mr_t, md_t, hd_t = axial_head(torch.from_numpy(gf))
    merge_r = mr_t.cpu().numpy()
    merge_d = md_t.cpu().numpy()
    hdr_np = hd_t.cpu().numpy()
    if capture_tensors is not None:
        capture_tensors["axial_grid_feats"] = gf
        capture_tensors["axial_merge_r"] = merge_r
        capture_tensors["axial_merge_d"] = merge_d
        capture_tensors["axial_hdr"] = hdr_np

    total = n_rows * n_cols
    owner = list(range(total))
    comps = [[idx // n_cols, idx // n_cols, idx % n_cols, idx % n_cols, 1] for idx in range(total)]
    comp_occ = [False] * total
    cell_slots: list[tuple[int, int] | None] = []

    for cell in grid.cells:
        if not cell.text.strip():
            cell_slots.append(None)
            continue
        r0 = min(cell.r0, n_rows - 1)
        r1 = max(r0, min(cell.r1, n_rows - 1))
        c0 = min(cell.c0, n_cols - 1)
        c1 = max(c0, min(cell.c1, n_cols - 1))
        sr = r0 if r0 == r1 else min(range(r0, r1 + 1), key=lambda a: abs(row_mid[a] - ny(0.5 * (cell.bx[1] + cell.bx[3]))))
        sc = c0 if c0 == c1 else min(range(c0, c1 + 1), key=lambda a: abs(col_mid[a] - nx(0.5 * (cell.bx[0] + cell.bx[2]))))
        cell_slots.append((sr, sc))
        if r0 == r1 and c0 == c1:
            comp_occ[sr * n_cols + sc] = True
        else:
            ok = all(
                owner[rr * n_cols + cc] == rr * n_cols + cc and not comp_occ[rr * n_cols + cc]
                for rr in range(r0, r1 + 1) for cc in range(c0, c1 + 1)
            )
            if ok:
                root = r0 * n_cols + c0
                comps[root] = [r0, r1, c0, c1, (r1 - r0 + 1) * (c1 - c0 + 1)]
                comp_occ[root] = True
                for rr in range(r0, r1 + 1):
                    for cc in range(c0, c1 + 1):
                        idx = rr * n_cols + cc
                        if idx != root:
                            owner[idx] = root
                            comps[idx][4] = 0
            else:
                comp_occ[sr * n_cols + sc] = True

    edges: list[tuple[float, int, int]] = []
    for r in range(n_rows):
        for c in range(n_cols - 1):
            w = float(merge_r[r * (n_cols - 1) + c])
            if w > merge_r_th:
                edges.append((w, r * n_cols + c, r * n_cols + c + 1))
    for r in range(n_rows - 1):
        for c in range(n_cols):
            w = float(merge_d[r * n_cols + c])
            if w > merge_d_th:
                edges.append((w, r * n_cols + c, (r + 1) * n_cols + c))
    edges.sort(key=lambda e: -e[0])

    for _, a, b in edges:
        ca, cb_id = owner[a], owner[b]
        if ca == cb_id or (comp_occ[ca] and comp_occ[cb_id]):
            continue
        ar0, ar1, ac0, ac1, an = comps[ca]
        br0, br1, bc0, bc1, bn = comps[cb_id]
        same_rows = ar0 == br0 and ar1 == br1 and (ac1 + 1 == bc0 or bc1 + 1 == ac0)
        same_cols = ac0 == bc0 and ac1 == bc1 and (ar1 + 1 == br0 or br1 + 1 == ar0)
        if not same_rows and not same_cols:
            continue
        comps[ca] = [min(ar0, br0), max(ar1, br1), min(ac0, bc0), max(ac1, bc1), an + bn]
        comp_occ[ca] = comp_occ[ca] or comp_occ[cb_id]
        comps[cb_id][4] = 0
        for rr in range(br0, br1 + 1):
            for cc in range(bc0, bc1 + 1):
                owner[rr * n_cols + cc] = ca

    comp_to_idx: dict[int, int] = {}
    rects: list[tuple[int, int, int, int]] = []
    for cid, (r0, r1, c0, c1, sz) in enumerate(comps):
        if sz > 0:
            comp_to_idx[cid] = len(rects)
            rects.append((r0, r1, c0, c1))

    buckets: list[list[int]] = [[] for _ in rects]
    for ci, slot in enumerate(cell_slots):
        if slot is None:
            continue
        bi = comp_to_idx[owner[slot[0] * n_cols + slot[1]]]
        buckets[bi].append(ci)

    new_cells: list[GridCell] = []
    for (r0, r1, c0, c1), cis in zip(rects, buckets):
        if not cis:
            continue
        if len(cis) == 1:
            src = grid.cells[cis[0]]
            new_cells.append(GridCell(r0=r0, c0=c0, r1=r1, c1=c1, text=src.text, bx=list(src.bx)))
        else:
            boxes = [grid.cells[i].bx for i in cis]
            txt = " ".join(grid.cells[cis[k]].text for k in _reading_order_boxes(boxes))
            bx_u = [
                min(grid.cells[i].bx[0] for i in cis),
                min(grid.cells[i].bx[1] for i in cis),
                max(grid.cells[i].bx[2] for i in cis),
                max(grid.cells[i].bx[3] for i in cis),
            ]
            new_cells.append(GridCell(r0=r0, c0=c0, r1=r1, c1=c1, text=txt, bx=bx_u))

    new_cells.sort(key=lambda c: (c.r0, c.c0))
    return DecodedTable(
        cells=new_cells,
        head_rows=list(grid.head_rows),
        n_rows=n_rows,
        n_cols=n_cols,
        bbox=list(grid.bbox),
        group_indices=list(grid.group_indices),
    )


def build_layout_blocks(
    units: list[LayoutUnit],
    pair_logits: np.ndarray,
    cls_logits: np.ndarray,
    order_logits: np.ndarray | None,
) -> list[dict[str, Any]]:
    """Build layout blocks sorted by reading-order head (`same_block` + `cls` + `order`)."""
    n = len(units)
    if n == 0 or pair_logits.shape[0] < 5:
        return []
    groups = avg_link(pair_logits[4], 0.0)
    blocks: list[dict[str, Any]] = []
    for g in groups:
        b = _bbox_of(units, g)
        cls_sum = np.sum(cls_logits[g], axis=0)
        cls_id = int(np.argmax(cls_sum))
        ord_items = _reading_order_boxes([units[i].bx for i in g])
        txt = " ".join(units[g[k]].text for k in ord_items)
        blocks.append({
            "bbox": b,
            "class_id": cls_id,
            "class_name": BLOCK_CLASSES[cls_id],
            "text": txt,
            "unit_indices": g,
        })

    if order_logits is not None and len(blocks) > 1:
        # Antisymmetric block-pair precedence score
        m = len(blocks)
        prec = np.zeros((m, m), dtype=np.float64)
        for a in range(m):
            for b in range(m):
                if a == b:
                    continue
                ua = blocks[a]["unit_indices"]
                ub = blocks[b]["unit_indices"]
                sub_ab = order_logits[np.ix_(ua, ub)]
                sub_ba = order_logits[np.ix_(ub, ua)]
                prec[a, b] = float(np.mean(sub_ab - sub_ba.T))
        wins = np.sum(prec > 0.0, axis=1)
        block_order = sorted(
            range(m),
            key=lambda i: (-int(wins[i]), blocks[i]["bbox"][1], blocks[i]["bbox"][0]),
        )
        blocks = [blocks[i] for i in block_order]
    return blocks

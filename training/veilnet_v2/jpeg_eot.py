"""
Differentiable JPEG 4:2:0 8x8 DCT + Real-World EOT Transforms for VeilNet V2.

Also includes the exact OpenCV Stage-2 transform (matching PrnuSanitizerEngine.kt)
for honest end-to-end evaluation (Stage 1 alone vs Stage 1 + Stage 2).
"""
import random
import numpy as np
import cv2
import torch
import torch.nn as nn
import torch.nn.functional as F

# Standard IJG Annex K luminance and chrominance quantization matrices.
_QY = np.array([
    [16, 11, 10, 16, 24, 40, 51, 61],
    [12, 12, 14, 19, 26, 58, 60, 55],
    [14, 13, 16, 24, 40, 57, 69, 56],
    [14, 17, 22, 29, 51, 87, 80, 62],
    [18, 22, 37, 56, 68, 109, 103, 77],
    [24, 35, 55, 64, 81, 104, 113, 92],
    [49, 64, 78, 87, 103, 121, 120, 101],
    [72, 92, 95, 98, 112, 100, 103, 99],
], dtype=np.float32)

_QC = np.array([
    [17, 18, 24, 47, 99, 99, 99, 99],
    [18, 21, 26, 66, 99, 99, 99, 99],
    [24, 26, 56, 99, 99, 99, 99, 99],
    [47, 66, 99, 99, 99, 99, 99, 99],
    [99, 99, 99, 99, 99, 99, 99, 99],
    [99, 99, 99, 99, 99, 99, 99, 99],
    [99, 99, 99, 99, 99, 99, 99, 99],
    [99, 99, 99, 99, 99, 99, 99, 99],
], dtype=np.float32)


def _dct_matrix(n: int = 8) -> np.ndarray:
    m = np.zeros((n, n), dtype=np.float32)
    for k in range(n):
        scale = np.sqrt(1.0 / n) if k == 0 else np.sqrt(2.0 / n)
        for i in range(n):
            m[k, i] = scale * np.cos(np.pi * (2 * i + 1) * k / (2.0 * n))
    return m


def _diff_round(x: torch.Tensor) -> torch.Tensor:
    """Straight-through rounding estimator (zero bias, preserves gradient flow)."""
    return x + (torch.round(x) - x).detach()


class DiffJpeg420(nn.Module):
    """Differentiable JPEG compression: RGB[0,1] -> YCbCr -> 4:2:0 -> 8x8 DCT -> Quant -> IDCT -> RGB[0,1]."""

    def __init__(self):
        super().__init__()
        d = torch.from_numpy(_dct_matrix(8))
        self.register_buffer("dct", d)
        self.register_buffer("qy", torch.from_numpy(_QY))
        self.register_buffer("qc", torch.from_numpy(_QC))

    @staticmethod
    def _quality_scale(q: float) -> float:
        q = max(1.0, min(100.0, q))
        return 5000.0 / q if q < 50.0 else 200.0 - 2.0 * q

    def _quant_blocks(self, plane: torch.Tensor, qmat: torch.Tensor, scale: float) -> torch.Tensor:
        b, h, w = plane.shape
        ph = (8 - h % 8) % 8
        pw = (8 - w % 8) % 8
        if ph or pw:
            plane = F.pad(plane, (0, pw, 0, ph), mode="reflect")
        _, hp, wp = plane.shape
        blocks = plane.view(b, hp // 8, 8, wp // 8, 8).permute(0, 1, 3, 2, 4).contiguous()
        blocks = blocks - 128.0
        d = self.dct.to(dtype=plane.dtype)
        freq = d @ blocks @ d.t()
        qt = torch.clamp(torch.floor((qmat.to(dtype=plane.dtype) * scale + 50.0) / 100.0), min=1.0)
        qfreq = _diff_round(freq / qt) * qt
        rec = d.t() @ qfreq @ d + 128.0
        rec = rec.permute(0, 1, 3, 2, 4).contiguous().view(b, hp, wp)
        return rec[:, :h, :w]

    def forward(self, x_rgb: torch.Tensor, quality: float) -> torch.Tensor:
        # Always run 8x8 DCT + quantization in FP32 to prevent BF16/FP16 rounding collapse.
        orig_dtype = x_rgb.dtype
        with torch.amp.autocast("cuda", enabled=False):
            x = x_rgb.float().clamp(0.0, 1.0) * 255.0
            r, g, b = x[:, 0], x[:, 1], x[:, 2]
            y = 0.299 * r + 0.587 * g + 0.114 * b
            cb = -0.168736 * r - 0.331264 * g + 0.5 * b + 128.0
            cr = 0.5 * r - 0.418688 * g - 0.081312 * b + 128.0

            scale = self._quality_scale(quality)
            y_q = self._quant_blocks(y, self.qy, scale)

            # 4:2:0 chroma subsampling
            cb_s = F.avg_pool2d(cb.unsqueeze(1), kernel_size=2, stride=2).squeeze(1)
            cr_s = F.avg_pool2d(cr.unsqueeze(1), kernel_size=2, stride=2).squeeze(1)
            cb_q = self._quant_blocks(cb_s, self.qc, scale)
            cr_q = self._quant_blocks(cr_s, self.qc, scale)
            cb_u = F.interpolate(cb_q.unsqueeze(1), size=(y.shape[1], y.shape[2]), mode="bilinear", align_corners=False).squeeze(1)
            cr_u = F.interpolate(cr_q.unsqueeze(1), size=(y.shape[1], y.shape[2]), mode="bilinear", align_corners=False).squeeze(1)

            cb0 = cb_u - 128.0
            cr0 = cr_u - 128.0
            rr = y_q + 1.402 * cr0
            gg = y_q - 0.344136 * cb0 - 0.714136 * cr0
            bb = y_q + 1.772 * cb0
            out = torch.stack((rr, gg, bb), dim=1).clamp(0.0, 255.0) / 255.0
        return out.to(dtype=orig_dtype)


class RealWorldEOT(nn.Module):
    """
    Realistic differentiable EOT simulating social sharing & mild geometric re-framing.
    Does NOT bake in a fixed zoom (so VeilNet must actually erase the sensor/ISP signal itself).
    """

    def __init__(self, q_min: float = 72.0, q_max: float = 95.0):
        super().__init__()
        self.jpeg = DiffJpeg420()
        self.q_min = q_min
        self.q_max = q_max

    def sample_params(self, x: torch.Tensor) -> dict:
        b, _, _, _ = x.shape
        params = {}
        if random.random() < 0.85:
            scale = random.uniform(0.955, 1.00)
            tx = random.uniform(-(1.0 - scale), 1.0 - scale)
            ty = random.uniform(-(1.0 - scale), 1.0 - scale)
            params["affine"] = (scale, tx, ty)
        if random.random() < 0.70:
            params["gain"] = torch.empty(b, 3, 1, 1, device=x.device, dtype=torch.float32).uniform_(0.985, 1.015)
            params["gam"] = torch.empty(b, 1, 1, 1, device=x.device, dtype=torch.float32).uniform_(0.95, 1.05)
        if random.random() < 0.50:
            sigma = random.uniform(0.001, 0.005)
            params["noise"] = torch.randn(x.shape, device=x.device, dtype=torch.float32) * sigma
        if random.random() < 0.85:
            params["jpeg_q"] = random.uniform(self.q_min, self.q_max)
        return params

    def apply(self, x: torch.Tensor, params: dict) -> torch.Tensor:
        orig_dtype = x.dtype
        out = x.float()
        b = out.shape[0]
        if "affine" in params:
            scale, tx, ty = params["affine"]
            theta = torch.zeros(b, 2, 3, device=out.device, dtype=torch.float32)
            theta[:, 0, 0] = scale
            theta[:, 1, 1] = scale
            theta[:, 0, 2] = tx
            theta[:, 1, 2] = ty
            grid = F.affine_grid(theta, out.size(), align_corners=False)
            out = F.grid_sample(out, grid, mode="bilinear", padding_mode="reflection", align_corners=False)
        if "gain" in params:
            out = torch.pow(torch.clamp(out * params["gain"], 1e-4, 1.0), params["gam"])
        if "noise" in params:
            out = torch.clamp(out + params["noise"], 0.0, 1.0)
        if "jpeg_q" in params:
            out = self.jpeg(out, quality=params["jpeg_q"])
        return out.clamp(0.0, 1.0).to(dtype=orig_dtype)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        return self.apply(x, self.sample_params(x))


def real_jpeg_recompress_np(img_rgb_u8: np.ndarray, quality: int = 85) -> np.ndarray:
    """Actual OpenCV libjpeg round-trip for honest evaluation."""
    bgr = cv2.cvtColor(img_rgb_u8, cv2.COLOR_RGB2BGR)
    ok, buf = cv2.imencode(".jpg", bgr, [int(cv2.IMWRITE_JPEG_QUALITY), int(quality)])
    if not ok:
        raise RuntimeError("JPEG encode failed")
    dec = cv2.imdecode(buf, cv2.IMREAD_COLOR)
    return cv2.cvtColor(dec, cv2.COLOR_BGR2RGB)


def apply_stage2_opencv(img_rgb_u8: np.ndarray, amplitude_px: float = 1.0, iso_scale: float = 0.992, quality: int = 89, seed: int = 0) -> np.ndarray:
    """Mirrors PrnuSanitizerEngine.kt Stage 2 + Stage 3 (coarse remap + chroma blur + S-curve + IJG JPEG)."""
    rng = np.random.default_rng(seed)
    bgr = cv2.cvtColor(img_rgb_u8, cv2.COLOR_RGB2BGR)
    h, w = bgr.shape[:2]

    gw = max(16, w // 16)
    gh = max(16, h // 16)
    cx = rng.normal(0.0, 1.0, (gh, gw)).astype(np.float32)
    cy = rng.normal(0.0, 1.0, (gh, gw)).astype(np.float32)
    cx = cv2.GaussianBlur(cx, (5, 5), 1.5, borderType=cv2.BORDER_REFLECT_101)
    cy = cv2.GaussianBlur(cy, (5, 5), 1.5, borderType=cv2.BORDER_REFLECT_101)
    target_rms = float(np.clip(0.70 * amplitude_px, 0.40, 0.85))
    cx = (cx - cx.mean()) * (target_rms / (cx.std() + 1e-6))
    cy = (cy - cy.mean()) * (target_rms / (cy.std() + 1e-6))
    dx = cv2.resize(cx, (w, h), interpolation=cv2.INTER_CUBIC)
    dy = cv2.resize(cy, (w, h), interpolation=cv2.INTER_CUBIC)

    sx = float(rng.uniform(-0.4, 0.4))
    sy = float(rng.uniform(-0.4, 0.4))
    mx0 = (1.0 - iso_scale) * 0.5 * w + sx
    my0 = (1.0 - iso_scale) * 0.5 * h + sy
    gx = (mx0 + np.arange(w, dtype=np.float32) * iso_scale)[None, :]
    gy = (my0 + np.arange(h, dtype=np.float32) * iso_scale)[:, None]
    out = cv2.remap(bgr, dx + gx, dy + gy, cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT_101)

    # Color manifold twist
    eps = 0.0012
    m = np.eye(3, dtype=np.float32) + rng.uniform(-eps, eps, (3, 3)).astype(np.float32)
    out = cv2.transform(out, m)

    # Chroma smoothing (Cr/Cb only) + subtle Y S-curve LUT
    ycrcb = cv2.cvtColor(out, cv2.COLOR_BGR2YCrCb)
    y, cr, cb = cv2.split(ycrcb)
    cr = cv2.GaussianBlur(cr, (3, 3), 0.65, borderType=cv2.BORDER_REFLECT_101)
    cb = cv2.GaussianBlur(cb, (3, 3), 0.65, borderType=cv2.BORDER_REFLECT_101)
    gamma = float(rng.uniform(0.996, 1.004))
    idx = np.arange(256, dtype=np.float32) / 255.0
    sc = np.clip(idx + 0.012 * np.sin(2.0 * np.pi * idx), 0.0, 1.0)
    lut = np.clip(np.rint(np.power(sc, gamma) * 255.0), 0, 255).astype(np.uint8)
    y = cv2.LUT(y, lut)
    out = cv2.cvtColor(cv2.merge([y, cr, cb]), cv2.COLOR_YCrCb2BGR)
    ok, buf = cv2.imencode(".jpg", out, [int(cv2.IMWRITE_JPEG_QUALITY), int(quality), int(cv2.IMWRITE_JPEG_OPTIMIZE), 1])
    if not ok:
        raise RuntimeError("Stage 2 JPEG encode failed")
    return cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)

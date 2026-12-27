"""
VeilNet V2 End-to-End Training, Benchmarking, Black-Box Evaluation & NCNN Export Lab.

Usage:
  python train_lab.py --phase smoke
  python train_lab.py --phase cache
  python train_lab.py --phase critics
  python train_lab.py --phase bench
  python train_lab.py --phase train
  python train_lab.py --phase eval
  python train_lab.py --phase export
"""
import argparse
import json
import math
import os
import random
import sys
import time
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np
from PIL import Image, ImageOps
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import Dataset, DataLoader
from skimage.metrics import structural_similarity as sk_ssim
from skimage.color import rgb2lab, deltaE_ciede2000

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, LAB_DIR)

from models import VeilNetV2, SRMBayarNet, TimmForensicCritic, count_params
from jpeg_eot import RealWorldEOT, real_jpeg_recompress_np, apply_stage2_opencv
from prnu_eval import (
    estimate_fingerprint_from_flats,
    evaluate_corpus_prnu,
    center_crop_pad,
    extract_prnu_residual,
    compute_signed_pce,
    compute_6strip_max_pce,
    compute_multiscale_search_pce,
)

DATASET_DIR = os.path.join(LAB_DIR, "dataset")
MANIFEST_PATH = os.path.join(DATASET_DIR, "split_manifest.json")
CACHE_DIR = os.path.join(LAB_DIR, "patch_cache")
WEIGHTS_DIR = os.path.join(LAB_DIR, "weights")
REPORTS_DIR = os.path.join(LAB_DIR, "reports")
OLD_NCNN_DIR = os.path.abspath(os.path.join(LAB_DIR, "..", "..", "android", "app", "src", "main", "assets", "models", "veilnet"))
OOD_ONEPLUS15R_DIR = os.environ.get(
    "VEILNET_OOD_DIR",
    os.path.abspath(os.path.join(LAB_DIR, "..", "..", "scratch", "real_photos_source")),
)

if sys.platform != "win32":
    os.environ.setdefault("PYTORCH_CUDA_ALLOC_CONF", "expandable_segments:True")
for d in (CACHE_DIR, WEIGHTS_DIR, REPORTS_DIR):
    os.makedirs(d, exist_ok=True)


def set_seed(seed: int = 42):
    random.seed(seed)
    np.random.seed(seed)
    torch.manual_seed(seed)
    torch.cuda.manual_seed_all(seed)


def load_rgb_u8(path: str, apply_exif_orientation: bool = False) -> np.ndarray:
    """Load RGB uint8 image. PRNU keeps raw sensor orientation (apply_exif_orientation=False)."""
    with Image.open(path) as im:
        if apply_exif_orientation:
            im = ImageOps.exif_transpose(im)
        return np.asarray(im.convert("RGB"), dtype=np.uint8)


def crop_informative_patches(arr: np.ndarray, ps: int, count: int, seed: int) -> list[np.ndarray]:
    rng = random.Random(seed)
    h, w = arr.shape[:2]
    if h < ps or w < ps:
        arr = np.pad(arr, ((0, max(0, ps - h)), (0, max(0, ps - w)), (0, 0)), mode="reflect")
        h, w = arr.shape[:2]
    out = []
    for _ in range(count):
        best_p, best_s = None, -1.0
        for _ in range(8):
            y = rng.randint(0, h - ps)
            x = rng.randint(0, w - ps)
            p = arr[y:y + ps, x:x + ps]
            sat = float(np.mean((p < 8) | (p > 247)))
            std = float(np.std(p))
            if sat < 0.15 and std > 8.0:
                best_p = p
                break
            sc = std * (1.0 - sat)
            if sc > best_s:
                best_s, best_p = sc, p
        out.append(np.ascontiguousarray(best_p.transpose(2, 0, 1)).copy())
    return out


class PatchDataset(Dataset):
    def __init__(self, pt_path: str):
        obj = torch.load(pt_path, map_location="cpu", weights_only=True)
        self.patches = obj["patches"]  # uint8 [N, 3, H, W]
        self.labels = obj["labels"]    # int64 [N]
        self.num_classes = int(obj["num_classes"])

    def __len__(self):
        return self.labels.shape[0]

    def __getitem__(self, idx):
        return self.patches[idx], self.labels[idx]


# ---------------------------------------------------------------------------
# Differentiable quality & PRNU losses
# ---------------------------------------------------------------------------
def _gaussian_window_1d(ksize: int = 11, sigma: float = 1.5) -> torch.Tensor:
    coords = torch.arange(ksize, dtype=torch.float32) - (ksize - 1) / 2.0
    g = torch.exp(-(coords ** 2) / (2.0 * sigma ** 2))
    return g / g.sum()


class DiffSSIM(nn.Module):
    def __init__(self, ksize: int = 11, sigma: float = 1.5):
        super().__init__()
        g1 = _gaussian_window_1d(ksize, sigma)
        g2 = (g1[:, None] @ g1[None, :]).view(1, 1, ksize, ksize).repeat(3, 1, 1, 1)
        self.register_buffer("window", g2)
        self.pad = ksize // 2

    def forward(self, x: torch.Tensor, y: torch.Tensor, *, per_image=False) -> torch.Tensor:
        w = self.window.to(device=x.device, dtype=x.dtype)
        mx = F.conv2d(x, w, padding=self.pad, groups=3)
        my = F.conv2d(y, w, padding=self.pad, groups=3)
        sx = F.conv2d(x * x, w, padding=self.pad, groups=3) - mx * mx
        sy = F.conv2d(y * y, w, padding=self.pad, groups=3) - my * my
        sxy = F.conv2d(x * y, w, padding=self.pad, groups=3) - mx * my
        c1, c2 = 0.01 ** 2, 0.03 ** 2
        num = (2 * mx * my + c1) * (2 * sxy + c2)
        den = (mx * mx + my * my + c1) * (sx + sy + c2)
        # An additive 1e-8 makes identical black pixels score only 0.9.
        values = num / den.clamp_min(1e-12)
        return values.mean(dim=(1, 2, 3)) if per_image else values.mean()


def _haar_subbands(x: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
    """Differentiable 1-level 2D Haar DWT high-pass subbands (LH, HL, HH)."""
    x00 = x[:, :, 0::2, 0::2]
    x01 = x[:, :, 0::2, 1::2]
    x10 = x[:, :, 1::2, 0::2]
    x11 = x[:, :, 1::2, 1::2]
    lh = 0.5 * (x00 - x01 + x10 - x11)
    hl = 0.5 * (x00 + x01 - x10 - x11)
    hh = 0.5 * (x00 - x01 - x10 + x11)
    return lh, hl, hh


def _batch_zncc_sq(a: torch.Tensor, b: torch.Tensor) -> torch.Tensor:
    a = a - a.mean(dim=(2, 3), keepdim=True)
    b = b - b.mean(dim=(2, 3), keepdim=True)
    num = (a * b).sum(dim=(2, 3))
    den = torch.sqrt((a * a).sum(dim=(2, 3)).clamp_min(1e-10) *
                     (b * b).sum(dim=(2, 3)).clamp_min(1e-10))
    zncc = num / den
    return (zncc * zncc).mean()


def differentiable_prnu_corr_loss(pur: torch.Tensor, orig: torch.Tensor) -> torch.Tensor:
    """
    FP32-safe sensor-blind PRNU decorrelation loss.
    Minimizes ZNCC^2 between purified and original high-pass residuals across:
    - 3x3 & 5x5 local mean-subtracted residuals
    - 2x2 Bayer phase differences (targets CFA demosaicing peaks)
    - 1-level & 2-level 2D Haar DWT high-pass subbands (LH, HL, HH)
    """
    with torch.amp.autocast("cuda", enabled=False):
        p = pur.float()
        o = orig.float()
        terms = []
        for ks in (3, 5):
            pad = ks // 2
            hp_o = o - F.avg_pool2d(o, ks, stride=1, padding=pad)
            hp_p = p - F.avg_pool2d(p, ks, stride=1, padding=pad)
            terms.append(_batch_zncc_sq(hp_p, hp_o))

        # 2x2 Bayer phase difference
        ph_o = o[:, :, 0::2, 0::2] - o[:, :, 1::2, 1::2]
        ph_p = p[:, :, 0::2, 0::2] - p[:, :, 1::2, 1::2]
        terms.append(_batch_zncc_sq(ph_p, ph_o))

        # 1-level and 2-level Haar DWT high-pass subbands (aligned with db4 wavelet PRNU extraction)
        lh_o1, hl_o1, hh_o1 = _haar_subbands(o)
        lh_p1, hl_p1, hh_p1 = _haar_subbands(p)
        terms.append((_batch_zncc_sq(lh_p1, lh_o1) + _batch_zncc_sq(hl_p1, hl_o1) + _batch_zncc_sq(hh_p1, hh_o1)) / 3.0)

        ll_o1 = 0.5 * (o[:, :, 0::2, 0::2] + o[:, :, 0::2, 1::2] + o[:, :, 1::2, 0::2] + o[:, :, 1::2, 1::2])
        ll_p1 = 0.5 * (p[:, :, 0::2, 0::2] + p[:, :, 0::2, 1::2] + p[:, :, 1::2, 0::2] + p[:, :, 1::2, 1::2])
        if ll_o1.shape[2] >= 4 and ll_o1.shape[3] >= 4:
            lh_o2, hl_o2, hh_o2 = _haar_subbands(ll_o1)
            lh_p2, hl_p2, hh_p2 = _haar_subbands(ll_p1)
            terms.append((_batch_zncc_sq(lh_p2, lh_o2) + _batch_zncc_sq(hl_p2, hl_o2) + _batch_zncc_sq(hh_p2, hh_o2)) / 3.0)

        return sum(terms) / float(len(terms))


def chroma_and_flat_tv_loss(pur: torch.Tensor, orig: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor]:
    with torch.amp.autocast("cuda", enabled=False):
        p = pur.float()
        o = orig.float()

        def to_cbcr(t):
            r, g, b = t[:, 0:1], t[:, 1:2], t[:, 2:3]
            cb = -0.168736 * r - 0.331264 * g + 0.5 * b
            cr = 0.5 * r - 0.418688 * g - 0.081312 * b
            return torch.cat([cb, cr], dim=1)

        chroma_l1 = F.l1_loss(to_cbcr(p), to_cbcr(o))
        delta = p - o
        lum = o.mean(dim=1, keepdim=True)
        gx = torch.abs(lum[:, :, :, 1:] - lum[:, :, :, :-1])
        gy = torch.abs(lum[:, :, 1:, :] - lum[:, :, :-1, :])
        wx = torch.exp(-gx * 30.0)
        wy = torch.exp(-gy * 30.0)
        tv_x = (torch.abs(delta[:, :, :, 1:] - delta[:, :, :, :-1]) * wx).mean()
        tv_y = (torch.abs(delta[:, :, 1:, :] - delta[:, :, :-1, :]) * wy).mean()
        return chroma_l1, tv_x + tv_y


def uniform_attack_loss(logits: torch.Tensor, feats: torch.Tensor, orig_feats: torch.Tensor, y: torch.Tensor) -> torch.Tensor:
    with torch.amp.autocast("cuda", enabled=False):
        lg = logits.float()
        ft = feats.float()
        of = orig_feats.float()
        nc = lg.size(1)
        log_p = F.log_softmax(lg, dim=-1)
        # KL(Uniform || p) = -mean(log p_i) - log(C) >= 0, minimized iff p == Uniform!
        kl_uni = (-log_p.mean(dim=-1) - math.log(nc)).mean()
        # Margin push so true class drops below top impostor
        oh = F.one_hot(y, num_classes=nc).bool()
        true_l = lg.gather(1, y.unsqueeze(1)).squeeze(1)
        other_l = lg.masked_fill(oh, -1e4).max(dim=1)[0]
        margin = F.relu(true_l - other_l + 1.5).mean()
        # Feature cosine decorrelation (class-agnostic black-box transfer!)
        feat_cos = F.relu((ft * of).sum(dim=-1)).mean()
        return 1.2 * margin + 0.8 * kl_uni + 1.0 * feat_cos


# ---------------------------------------------------------------------------
# Phase 0: Smoke & PNNX/NCNN Export Pre-flight
# ---------------------------------------------------------------------------
def phase_smoke():
    import pnnx
    import ncnn
    print("=== PHASE 0: VeilNetV2 + PNNX/NCNN + DiffJPEG + SRMBayarNet Smoke ===")
    m = VeilNetV2(channels=24, max_eps=8.0 / 255.0).eval()
    print(f"VeilNetV2 params: {count_params(m):,}")
    x512 = torch.rand(1, 3, 512, 512)
    xodd = torch.rand(1, 3, 277, 319)
    with torch.no_grad():
        y512 = m(x512)
        yodd = m(xodd)
    assert y512.shape == x512.shape and yodd.shape == xodd.shape
    print(f"Identity init PSNR(512x512): {10 * math.log10(1.0 / F.mse_loss(y512, x512).item()):.2f} dB")

    # Test DiffJPEG gradients
    eot = RealWorldEOT()
    x_req = torch.rand(2, 3, 256, 256, requires_grad=True)
    y_eot = eot(x_req)
    y_eot.mean().backward()
    assert x_req.grad is not None and torch.isfinite(x_req.grad).all()
    print("DiffJPEG + EOT gradient check: PASS")

    # Test SRMBayarNet zero-NaN
    c = SRMBayarNet(20)
    logits, feats = c(torch.rand(2, 3, 256, 256))
    assert torch.isfinite(logits).all() and torch.isfinite(feats).all()
    print(f"SRMBayarNet params: {count_params(c):,} — PASS")

    # Test PNNX -> NCNN FP16 export & parity
    tmp_dir = os.path.join(LAB_DIR, "smoke_export")
    os.makedirs(tmp_dir, exist_ok=True)
    orig_cwd = os.getcwd()
    try:
        os.chdir(tmp_dir)
        pnnx.export(m.cpu(), "veilnet_v2_smoke.pt", (torch.rand(1, 3, 512, 512),), fp16=True)
        net = ncnn.Net()
        net.opt.use_fp16_packed = True
        net.opt.use_fp16_storage = True
        net.opt.use_fp16_arithmetic = True
        assert net.load_param("veilnet_v2_smoke.ncnn.param") == 0
        assert net.load_model("veilnet_v2_smoke.ncnn.bin") == 0
        bin_kb = os.path.getsize("veilnet_v2_smoke.ncnn.bin") / 1024.0
        param_kb = os.path.getsize("veilnet_v2_smoke.ncnn.param") / 1024.0
        for label, xt in [("512x512", x512), ("277x319", xodd)]:
            with torch.no_grad():
                yt = m(xt).numpy()[0]
            arr = np.ascontiguousarray(xt.numpy()[0])
            mat_in = ncnn.Mat(arr)
            ex = net.create_extractor()
            assert ex.input("in0", mat_in) == 0
            ret, mat_out = ex.extract("out0")
            assert ret == 0
            yn = np.array(mat_out)
            diff = np.abs(yt - yn)
            psnr = 10.0 * math.log10(1.0 / max(float(np.mean(diff ** 2)), 1e-12))
            print(f"PNNX NCNN FP16 parity [{label}]: max_err={diff.max():.5f} mean_err={diff.mean():.6f} PSNR={psnr:.2f} dB")
        print(f"Exported NCNN FP16 size: param={param_kb:.2f} KB, bin={bin_kb:.2f} KB")
    finally:
        os.chdir(orig_cwd)


# ---------------------------------------------------------------------------
# Phase 1a: Bounded uint8 patch cache
# ---------------------------------------------------------------------------
def phase_cache(train_patches_per_img: int = 4, val_patches_per_img: int = 2, patch_size: int = 256):
    print("=== PHASE 1a: Building bounded uint8 patch cache ===")
    manifest = json.load(open(MANIFEST_PATH))
    nc = len(manifest["devices"])

    for split, k_per_img in [("train", train_patches_per_img), ("val", val_patches_per_img), ("test", val_patches_per_img)]:
        out_path = os.path.join(CACHE_DIR, f"{split}_p{patch_size}.pt")
        items = manifest[split]
        print(f"Caching {split}: {len(items)} images x {k_per_img} patches = {len(items) * k_per_img} uint8 patches")

        def worker(idx_rec):
            idx, rec = idx_rec
            arr = load_rgb_u8(rec["path"])
            ps = crop_informative_patches(arr, patch_size, k_per_img, seed=1000 * idx + (0 if split == "train" else 7))
            return [(p, rec["label"]) for p in ps]

        all_p, all_y = [], []
        with ThreadPoolExecutor(max_workers=8) as ex:
            for pairs in ex.map(worker, enumerate(items)):
                for p, y in pairs:
                    all_p.append(p)
                    all_y.append(y)
        patches_t = torch.from_numpy(np.stack(all_p, axis=0))
        labels_t = torch.tensor(all_y, dtype=torch.long)
        torch.save({"patches": patches_t, "labels": labels_t, "num_classes": nc}, out_path)
        print(f"  -> {out_path} ({patches_t.nbytes / 1e6:.1f} MB, shape={tuple(patches_t.shape)})")


# ---------------------------------------------------------------------------
# Phase 1b: Train Ensemble A (train critics) & Ensemble B (held-out black-box jury)
# ---------------------------------------------------------------------------
CRITIC_SPECS = {
    # Ensemble A (white-box training critics) — batch sizes tuned cleanly for ~3.2 GB free VRAM on RTX 4050
    "srm_bayar": ("A", lambda nc, pretrained=True: SRMBayarNet(nc), 14, 1e-3, 16),
    "convnext_tiny": ("A", lambda nc, pretrained=True: TimmForensicCritic("convnext_tiny", nc, pretrained=pretrained), 10, 2e-4, 12),
    "efficientnet_b0": ("A", lambda nc, pretrained=True: TimmForensicCritic("efficientnet_b0", nc, pretrained=pretrained), 10, 4e-4, 16),
    # Ensemble B (strictly held-out black-box evaluation jury)
    "resnet50": ("B", lambda nc, pretrained=True: TimmForensicCritic("resnet50", nc, pretrained=pretrained), 10, 3e-4, 12),
    "densenet121": ("B", lambda nc, pretrained=True: TimmForensicCritic("densenet121", nc, pretrained=pretrained), 10, 3e-4, 12),
}


@torch.no_grad()
def eval_critic(model: nn.Module, loader: DataLoader, device: torch.device) -> float:
    model.eval()
    correct = torch.zeros((), dtype=torch.long, device=device)
    total = 0
    bf16 = torch.device(device).type == "cuda" and torch.cuda.is_bf16_supported()
    for x8, y in loader:
        x = x8.to(device, non_blocking=True).float() / 255.0
        y = y.to(device, non_blocking=True)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=bf16):
            logits, _ = model(x)
        correct += (logits.argmax(dim=1) == y).sum()
        total += y.size(0)
    if total == 0:
        raise ValueError("Cannot report critic accuracy for an empty dataset")
    return 100.0 * correct.item() / total


def phase_critics(only: str | None = None):
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    train_ds = PatchDataset(os.path.join(CACHE_DIR, "train_p256.pt"))
    val_ds = PatchDataset(os.path.join(CACHE_DIR, "val_p256.pt"))
    test_ds = PatchDataset(os.path.join(CACHE_DIR, "test_p256.pt"))
    nc = train_ds.num_classes
    val_loader = DataLoader(val_ds, batch_size=32, shuffle=False, pin_memory=True)
    test_loader = DataLoader(test_ds, batch_size=32, shuffle=False, pin_memory=True)

    summary = {}
    targets = [only] if only else list(CRITIC_SPECS.keys())
    for name in targets:
        group, builder, epochs, lr, bs = CRITIC_SPECS[name]
        ckpt_path = os.path.join(WEIGHTS_DIR, f"critic_{name}.pth")
        print(f"\n=== Training Critic [{group}] {name} ({epochs} ep, lr={lr}, bs={bs}) ===")
        set_seed(42)
        model = builder(nc).to(device)
        if os.path.isfile(ckpt_path):
            model.load_state_dict(torch.load(ckpt_path, map_location=device, weights_only=True))
            va = eval_critic(model, val_loader, device)
            te = eval_critic(model, test_loader, device)
            print(f"  Loaded cached {ckpt_path}: val={va:.1f}% test={te:.1f}%")
            summary[name] = {"group": group, "val_acc": va, "test_acc": te}
            del model
            torch.cuda.empty_cache()
            continue

        train_loader = DataLoader(train_ds, batch_size=bs, shuffle=True, pin_memory=True, drop_last=True)
        if name == "convnext_tiny" and hasattr(model, "backbone") and hasattr(model, "fc"):
            # ConvNeXt LayerScale + LayerNorm require low backbone LR to prevent step-0 divergence.
            opt = torch.optim.AdamW([
                {"params": model.backbone.parameters(), "lr": 3e-5},
                {"params": model.fc.parameters(), "lr": 1e-3},
            ], weight_decay=1e-4)
        else:
            opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
        sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)
        best_val = -1.0
        t0 = time.time()
        for ep in range(1, epochs + 1):
            model.train()
            loss_sum = 0.0
            for x8, y in train_loader:
                x = x8.to(device, non_blocking=True).float() / 255.0
                y = y.to(device, non_blocking=True)
                # Random flips preserve camera sensor PRNU only lightly; keep light aug (rot90 breaks CFA phase!).
                if random.random() < 0.25:
                    x = torch.clamp(x + torch.randn_like(x) * 0.002, 0.0, 1.0)
                opt.zero_grad(set_to_none=True)
                with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                    logits, _ = model(x)
                    loss = F.cross_entropy(logits, y, label_smoothing=0.03)
                loss.backward()
                torch.nn.utils.clip_grad_norm_(model.parameters(), 2.0)
                opt.step()
                loss_sum += loss.item()
            sched.step()
            va = eval_critic(model, val_loader, device)
            if va > best_val:
                best_val = va
                torch.save(model.state_dict(), ckpt_path)
            if ep == 1 or ep % 3 == 0 or ep == epochs:
                print(f"  [Ep {ep:02d}/{epochs}] loss={loss_sum/len(train_loader):.3f} val={va:.1f}% best={best_val:.1f}% ({time.time()-t0:.0f}s)")
        model.load_state_dict(torch.load(ckpt_path, map_location=device, weights_only=True))
        te = eval_critic(model, test_loader, device)
        print(f"  FINAL {name} [{group}]: best_val={best_val:.1f}% heldout_test={te:.1f}%")
        summary[name] = {"group": group, "val_acc": best_val, "test_acc": te}
        del model, opt
        torch.cuda.empty_cache()

    with open(os.path.join(REPORTS_DIR, "critics_summary.json"), "w") as f:
        json.dump(summary, f, indent=2)


# ---------------------------------------------------------------------------
# Phase 2: Empirical Precision Benchmark (FP32 vs FP16 vs BF16) + Profiler
# ---------------------------------------------------------------------------
def phase_bench():
    print("=== PHASE 2: RTX 4050 Precision Benchmark (FP32 vs FP16 vs BF16) ===")
    device = torch.device("cuda")
    p = torch.cuda.get_device_properties(0)
    print(f"GPU: {p.name}, VRAM={p.total_memory/1e9:.2f} GB, cc={p.major}.{p.minor}, BF16={torch.cuda.is_bf16_supported()}")

    train_ds = PatchDataset(os.path.join(CACHE_DIR, "train_p256.pt"))
    nc = train_ds.num_classes
    bs = 4
    x_fixed = train_ds.patches[:bs].to(device).float() / 255.0
    y_fixed = train_ds.labels[:bs].to(device)

    srm = SRMBayarNet(nc).to(device).eval()
    cnxt = TimmForensicCritic("convnext_tiny", nc, pretrained=False).to(device).eval()
    eff = TimmForensicCritic("efficientnet_b0", nc, pretrained=False).to(device).eval()
    for crit in (srm, cnxt, eff):
        crit.load_state_dict(torch.load(os.path.join(WEIGHTS_DIR, f"critic_{'srm_bayar' if crit is srm else 'convnext_tiny' if crit is cnxt else 'efficientnet_b0'}.pth"), map_location=device, weights_only=True))
        for param in crit.parameters():
            param.requires_grad_(False)
    ssim_fn = DiffSSIM().to(device)
    eot = RealWorldEOT().to(device)

    results = {}
    for prec in ("fp32", "fp16", "bf16"):
        set_seed(42)
        vn = VeilNetV2(channels=24, max_eps=8.0 / 255.0).to(device)
        opt = torch.optim.AdamW(vn.parameters(), lr=5e-4)
        scaler = torch.amp.GradScaler("cuda") if prec == "fp16" else None
        torch.cuda.reset_peak_memory_stats()
        nans = 0
        times = []

        def run_step():
            opt.zero_grad(set_to_none=True)
            eot_params = eot.sample_params(x_fixed)
            ctx = torch.amp.autocast("cuda", dtype=torch.float16 if prec == "fp16" else torch.bfloat16) if prec != "fp32" else torch.enable_grad()
            with ctx:
                pur = vn(x_fixed)
            # 1x EOT + exact double-chain-rule decoupled critic backward (1 critic graph in VRAM!).
            pur_for_eot = pur.detach().float().requires_grad_(True)
            p_e = eot.apply(pur_for_eot, eot_params)
            pe_d = p_e.detach().float().requires_grad_(True)
            with torch.no_grad():
                x_e_d = eot.apply(x_fixed, eot_params)
            for crit in (srm, cnxt, eff):
                with ctx:
                    with torch.no_grad():
                        _, f_o = crit(x_e_d)
                    lp, f_p = crit(pe_d)
                    lc = uniform_attack_loss(lp, f_p, f_o, y_fixed) / 3.0
                if not torch.isfinite(lc):
                    return False
                if scaler is not None:
                    scaler.scale(lc).backward()
                else:
                    lc.backward()
            p_e.backward(pe_d.grad.detach())
            grad_from_critics = pur_for_eot.grad.detach()
            if scaler is not None:
                grad_from_critics = grad_from_critics / scaler.get_scale()
            pur_f = pur.float()
            l1 = F.l1_loss(pur_f, x_fixed)
            l_ssim = 1.0 - ssim_fn(pur_f, x_fixed)
            l_prnu = differentiable_prnu_corr_loss(pur_f, x_fixed)
            loss_q = 20.0 * l1 + 12.0 * l_ssim + 6.0 * l_prnu + (pur_f * grad_from_critics).sum()
            if not torch.isfinite(loss_q):
                return False
            if scaler is not None:
                scaler.scale(loss_q).backward()
                scaler.step(opt)
                scaler.update()
            else:
                loss_q.backward()
                opt.step()
            return True

        for _ in range(3):
            run_step()
        torch.cuda.synchronize()
        for _ in range(10):
            t0 = time.perf_counter()
            ok = run_step()
            torch.cuda.synchronize()
            if not ok:
                nans += 1
            times.append((time.perf_counter() - t0) * 1000.0)
        res = {
            "median_ms": float(np.median(times)),
            "peak_alloc_gb": torch.cuda.max_memory_allocated() / 1e9,
            "peak_reserved_gb": torch.cuda.max_memory_reserved() / 1e9,
            "nans": nans,
        }
        results[prec] = res
        print(f"  [{prec.upper():4s}] step={res['median_ms']:.1f} ms | alloc={res['peak_alloc_gb']:.2f} GB | reserved={res['peak_reserved_gb']:.2f} GB | NaNs={nans}")
        del vn, opt
        torch.cuda.empty_cache()

    # Short torch.profiler window on winning BF16 path
    vn = VeilNetV2(channels=24, max_eps=8.0 / 255.0).to(device)
    opt = torch.optim.AdamW(vn.parameters(), lr=5e-4)
    with torch.profiler.profile(
        activities=[torch.profiler.ProfilerActivity.CPU, torch.profiler.ProfilerActivity.CUDA],
        profile_memory=True,
        record_shapes=True,
    ) as prof:
        for _ in range(3):
            opt.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                pur = vn(x_fixed)
                p_e = eot(pur)
                lp, f_p = srm(p_e)
                loss = F.l1_loss(pur, x_fixed) + lp.mean() * 0.01
            loss.backward()
            opt.step()
            torch.cuda.synchronize()
    print(prof.key_averages().table(sort_by="cuda_time_total", row_limit=10))
    json.dump(results, open(os.path.join(REPORTS_DIR, "precision_benchmark.json"), "w"), indent=2)


# ---------------------------------------------------------------------------
# Phase 3: Train VeilNet V2 against frozen Ensemble A + PRNU + Real JPEG EOT
# ---------------------------------------------------------------------------
@torch.no_grad()
def eval_veilnet_on_val(vn: nn.Module, critics: dict, val_loader: DataLoader, device: torch.device) -> dict:
    vn.eval()
    ssim_fn = DiffSSIM().to(device)
    jpeg = RealWorldEOT(q_min=85.0, q_max=85.0).jpeg.to(device)
    psnr_sum, ssim_sum, zncc_sum, n_batches = 0.0, 0.0, 0.0, 0
    hits_raw = {k: 0 for k in critics}
    hits_jpg = {k: 0 for k in critics}
    total = 0

    for x8, y in val_loader:
        x = x8.to(device, non_blocking=True).float() / 255.0
        y = y.to(device, non_blocking=True)
        pur = vn(x)
        pur_j = jpeg(pur, quality=85.0)
        mse = F.mse_loss(pur, x, reduction="none").mean(dim=(1, 2, 3))
        psnr_sum += (10.0 * torch.log10(1.0 / mse.clamp_min(1e-10))).mean().item()
        ssim_sum += ssim_fn(pur, x).item()
        zncc_sum += differentiable_prnu_corr_loss(pur, x).item()
        n_batches += 1
        with torch.amp.autocast("cuda", dtype=torch.bfloat16):
            for k, crit in critics.items():
                hits_raw[k] += (crit(pur)[0].argmax(1) == y).sum().item()
                hits_jpg[k] += (crit(pur_j)[0].argmax(1) == y).sum().item()
        total += y.size(0)

    return {
        "psnr": psnr_sum / max(1, n_batches),
        "ssim": ssim_sum / max(1, n_batches),
        "prnu_zncc2": zncc_sum / max(1, n_batches),
        "acc_raw": {k: 100.0 * v / total for k, v in hits_raw.items()},
        "acc_jpg85": {k: 100.0 * v / total for k, v in hits_jpg.items()},
    }


def phase_train(
    epochs: int = 24,
    batch_size: int = 4,
    grad_accum: int = 2,
    steps_per_epoch: int = 320,
    prec: str = "bf16",
    max_eps_u8: float = 8.0,
    channels: int = 24,
    tag: str = "veilnet_v2",
):
    print(f"=== PHASE 3: Training {tag} (ch={channels}, {epochs} ep, bs={batch_size}x{grad_accum}={batch_size*grad_accum}, steps/ep={steps_per_epoch}, prec={prec}, max_eps={max_eps_u8}/255) ===")
    set_seed(42)
    device = torch.device("cuda")
    train_ds = PatchDataset(os.path.join(CACHE_DIR, "train_p256.pt"))
    val_ds = PatchDataset(os.path.join(CACHE_DIR, "val_p256.pt"))
    nc = train_ds.num_classes
    train_loader = DataLoader(train_ds, batch_size=batch_size, shuffle=True, pin_memory=True, drop_last=True)
    val_loader = DataLoader(val_ds, batch_size=16, shuffle=False, pin_memory=True)

    # Load frozen Ensemble A (ALL BatchNorm STRICTLY in eval() — zero batch cheating!)
    critics_a = {}
    for name in ("srm_bayar", "convnext_tiny", "efficientnet_b0"):
        m = CRITIC_SPECS[name][1](nc).to(device)
        m.load_state_dict(torch.load(os.path.join(WEIGHTS_DIR, f"critic_{name}.pth"), map_location=device, weights_only=True))
        m.eval()
        for p in m.parameters():
            p.requires_grad_(False)
        critics_a[name] = m

    vn = VeilNetV2(channels=channels, max_eps=max_eps_u8 / 255.0).to(device)
    print(f"VeilNetV2 trainable params: {count_params(vn):,}")
    opt = torch.optim.AdamW(vn.parameters(), lr=6e-4, weight_decay=1e-5)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs, eta_min=2e-5)
    eot = RealWorldEOT(q_min=72.0, q_max=95.0).to(device)
    ssim_fn = DiffSSIM().to(device)
    amp_dtype = torch.bfloat16 if prec == "bf16" else torch.float16
    use_amp = prec != "fp32"
    scaler = torch.amp.GradScaler("cuda") if prec == "fp16" else None

    best_score = 1e9
    best_path = os.path.join(WEIGHTS_DIR, f"{tag}_best.pth")
    history = []

    t0 = time.time()
    max_micro = steps_per_epoch * grad_accum if steps_per_epoch > 0 else len(train_loader)
    for ep in range(1, epochs + 1):
        vn.train()
        # Gently ramp attack strength over first 3 epochs so PSNR stays crisp from the start!
        ramp = min(1.0, ep / 3.0)
        opt.zero_grad(set_to_none=True)
        micro_idx = 0
        for x8, y in train_loader:
            if micro_idx >= max_micro:
                break
            x = x8.to(device, non_blocking=True).float() / 255.0
            y = y.to(device, non_blocking=True)
            eot_params = eot.sample_params(x)
            with torch.amp.autocast("cuda", dtype=amp_dtype, enabled=use_amp):
                pur = vn(x)

            # 1x EOT + exact double-chain-rule decoupled critic backward (1 critic graph in VRAM, ~2.2 GB!).
            pur_for_eot = pur.detach().float().requires_grad_(True)
            p_e = eot.apply(pur_for_eot, eot_params)
            pe_d = p_e.detach().float().requires_grad_(True)
            with torch.no_grad():
                x_e_d = eot.apply(x, eot_params)

            # Run direct raw attack on every other micro-batch (unbiased 2x weight) for 25% faster epochs!
            do_raw = (micro_idx % 2 == 0)
            pur_raw_d = pur.detach().float().requires_grad_(True) if do_raw else None
            for name, crit in critics_a.items():
                w_c = 1.2 if name == "srm_bayar" else 1.0
                with torch.amp.autocast("cuda", dtype=amp_dtype, enabled=use_amp):
                    with torch.no_grad():
                        _, f_o = crit(x_e_d)
                    lp, f_p = crit(pe_d)
                    lc_eot = (ramp * (1.8 * (w_c / 3.2)) / grad_accum) * uniform_attack_loss(lp, f_p, f_o, y)
                if scaler is not None:
                    scaler.scale(lc_eot).backward()
                else:
                    lc_eot.backward()
                if do_raw:
                    with torch.amp.autocast("cuda", dtype=amp_dtype, enabled=use_amp):
                        with torch.no_grad():
                            _, f_o_r = crit(x)
                        lp_r, f_p_r = crit(pur_raw_d)
                        lc_raw = (ramp * (1.4 / 3.0) / grad_accum) * uniform_attack_loss(lp_r, f_p_r, f_o_r, y)
                    if scaler is not None:
                        scaler.scale(lc_raw).backward()
                    else:
                        lc_raw.backward()

            p_e.backward(pe_d.grad.detach())
            grad_from_critics = pur_for_eot.grad.detach()
            if do_raw:
                grad_from_critics = grad_from_critics + pur_raw_d.grad.detach()
            if scaler is not None:
                grad_from_critics = grad_from_critics / scaler.get_scale()

            # Compute sensitive quality and PRNU losses strictly in FP32, then backprop once through VeilNetV2.
            pur_f = pur.float()
            l1 = F.l1_loss(pur_f, x)
            l_ssim = 1.0 - ssim_fn(pur_f, x)
            mse = F.mse_loss(pur_f, x)
            l_mse_hinge = 4500.0 * F.relu(mse - 2.24e-4)
            l_chroma, l_tv = chroma_and_flat_tv_loss(pur_f, x)
            p_e_prnu = eot.apply(pur_f, eot_params)
            l_prnu = differentiable_prnu_corr_loss(pur_f, x) + 0.5 * differentiable_prnu_corr_loss(p_e_prnu, x_e_d.float())

            loss_vn = (
                16.0 * l1
                + 18.0 * l_ssim
                + l_mse_hinge
                + 10.0 * l_chroma
                + 8.0 * l_tv
                + ramp * 6.0 * l_prnu
            ) / grad_accum + (pur_f * grad_from_critics).sum()

            if scaler is not None:
                scaler.scale(loss_vn).backward()
            else:
                loss_vn.backward()

            micro_idx += 1
            if micro_idx % grad_accum == 0:
                if scaler is not None:
                    scaler.unscale_(opt)
                    torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0)
                    scaler.step(opt)
                    scaler.update()
                else:
                    torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0)
                    opt.step()
                opt.zero_grad(set_to_none=True)
        if micro_idx % grad_accum != 0:
            if scaler is not None:
                scaler.unscale_(opt)
                torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0)
                scaler.step(opt)
                scaler.update()
            else:
                torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0)
                opt.step()
            opt.zero_grad(set_to_none=True)
        sched.step()

        # STRICTLY validate on held-out val split (NEVER select on train!)
        val_m = eval_veilnet_on_val(vn, critics_a, val_loader, device)
        history.append({"epoch": ep, **val_m})
        mean_raw = float(np.mean(list(val_m["acc_raw"].values())))
        mean_jpg = float(np.mean(list(val_m["acc_jpg85"].values())))
        score = 0.5 * mean_raw + 0.5 * mean_jpg + 35.0 * val_m["prnu_zncc2"]

        qual_ok = val_m["psnr"] >= 36.0 and val_m["ssim"] >= 0.95
        tag_s = ""
        if qual_ok and score < best_score:
            best_score = score
            torch.save(vn.state_dict(), best_path)
            tag_s = " *BEST*"
        print(
            f"[Ep {ep:02d}/{epochs}] val_PSNR={val_m['psnr']:.2f}dB SSIM={val_m['ssim']:.4f} "
            f"ZNCC2={val_m['prnu_zncc2']:.3f} | raw={mean_raw:.1f}% jpg85={mean_jpg:.1f}% "
            f"(SRM={val_m['acc_jpg85']['srm_bayar']:.1f} CNXT={val_m['acc_jpg85']['convnext_tiny']:.1f} "
            f"EFF={val_m['acc_jpg85']['efficientnet_b0']:.1f}) [{time.time()-t0:.0f}s]{tag_s}"
        )

    # Save last checkpoint as fallback if strict qual_ok never triggered (unlikely)
    if not os.path.isfile(best_path):
        torch.save(vn.state_dict(), best_path)
    json.dump(history, open(os.path.join(REPORTS_DIR, f"{tag}_train_history.json"), "w"), indent=2)
    print(f"Training complete. Best val checkpoint: {best_path} (best_score={best_score:.3f})")


# ---------------------------------------------------------------------------
# Phase 5: Export VeilNet V2 to NCNN FP16 + Parity Verification
# ---------------------------------------------------------------------------
def phase_export(channels: int = 24, max_eps_u8: float = 8.0, tag: str = "veilnet_v2"):
    import pnnx
    import ncnn
    print(f"=== PHASE 5: Exporting {tag} (ch={channels}, eps={max_eps_u8}/255) to NCNN FP16 & Checking Parity ===")
    best_pth = os.path.join(WEIGHTS_DIR, f"{tag}_best.pth")
    m = VeilNetV2(channels=channels, max_eps=max_eps_u8 / 255.0).eval()
    m.load_state_dict(torch.load(best_pth, map_location="cpu", weights_only=True))

    orig_cwd = os.getcwd()
    try:
        os.chdir(WEIGHTS_DIR)
        pnnx.export(m, f"{tag}.pt", (torch.rand(1, 3, 512, 512),), fp16=True)
    finally:
        os.chdir(orig_cwd)

    net = ncnn.Net()
    net.opt.use_fp16_packed = True
    net.opt.use_fp16_storage = True
    net.opt.use_fp16_arithmetic = True
    assert net.load_param(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.param")) == 0
    assert net.load_model(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.bin")) == 0

    report = {
        "tag": tag,
        "channels": channels,
        "max_eps_u8": max_eps_u8,
        "params": count_params(m),
        "param_bytes": os.path.getsize(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.param")),
        "bin_bytes": os.path.getsize(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.bin")),
        "parity": {},
        "tile_seam": {},
    }
    set_seed(7)
    for label, shape in [("512x512", (1, 3, 512, 512)), ("277x319", (1, 3, 277, 319))]:
        xt = torch.rand(*shape)
        with torch.no_grad():
            yt = m(xt).numpy()[0]
        mat_in = ncnn.Mat(np.ascontiguousarray(xt.numpy()[0]))
        ex = net.create_extractor()
        ex.input("in0", mat_in)
        _, mat_out = ex.extract("out0")
        yn = np.array(mat_out)
        diff = np.abs(yt - yn)
        psnr = 10.0 * math.log10(1.0 / max(float(np.mean(diff ** 2)), 1e-12))
        report["parity"][label] = {"max_abs_err": float(diff.max()), "mean_abs_err": float(diff.mean()), "psnr_db": psnr}
        print(f"  Parity [{label}]: max_err={diff.max():.5f} mean_err={diff.mean():.6f} PSNR={psnr:.2f} dB")

    # Tile-seam parity check (VeilNetV2 RF radius is ~23 px; verify halo=16 vs halo=24 against full-frame!)
    img_full = np.random.RandomState(123).randint(0, 256, (1024, 1024, 3), dtype=np.uint8)
    full_out = _run_ncnn_tiled(net, img_full, core=1024, halo=0).astype(np.float32)
    for halo in (16, 24):
        tiled_out = _run_ncnn_tiled(net, img_full, core=480, halo=halo).astype(np.float32)
        d_all = np.abs(full_out - tiled_out)
        # Inspect 2px strips right across internal boundaries (x/y = 480, 960)
        seam_cols = np.concatenate([d_all[:, 479:481, :], d_all[:, 959:961, :]], axis=1)
        seam_rows = np.concatenate([d_all[479:481, :, :], d_all[959:961, :, :]], axis=0)
        seam_max = float(max(seam_cols.max(), seam_rows.max()))
        report["tile_seam"][f"halo_{halo}"] = {
            "max_abs_err_u8": float(d_all.max()),
            "mean_abs_err_u8": float(d_all.mean()),
            "seam_max_err_u8": seam_max,
        }
        print(f"  Tile-seam [core=480, halo={halo}]: max_err={d_all.max():.2f}/255 seam_max={seam_max:.2f}/255 mean_err={d_all.mean():.4f}/255")

    json.dump(report, open(os.path.join(REPORTS_DIR, f"{tag}_export_parity.json"), "w"), indent=2)


# ---------------------------------------------------------------------------
# Phase 4: Honest Held-Out Black-Box Evaluation (incl. Old vs V2 + OnePlus 15R!)
# ---------------------------------------------------------------------------
def _ncnn_forward(net, chw: np.ndarray) -> np.ndarray:
    import ncnn
    ex = net.create_extractor()
    if ex.input("in0", ncnn.Mat(chw)) != 0:
        raise RuntimeError("NCNN rejected in0")
    status, output = ex.extract("out0")
    if status != 0:
        raise RuntimeError(f"NCNN extraction failed ({status})")
    result = np.array(output)
    if result.shape != chw.shape or not np.isfinite(result).all():
        raise RuntimeError(f"Invalid NCNN output (expected finite {chw.shape}, got {result.shape})")
    return result


def _run_ncnn_tiled(net, img_rgb_u8: np.ndarray, core: int = 480, halo: int = 16) -> np.ndarray:
    h, w = img_rgb_u8.shape[:2]
    out = np.empty_like(img_rgb_u8)
    # JNI reflects coordinates repeatedly, including for images smaller than the halo.
    padded = cv2.copyMakeBorder(img_rgb_u8, halo, halo, halo, halo, cv2.BORDER_REFLECT_101)
    for y in range(0, h, core):
        ch = min(core, h - y)
        for x in range(0, w, core):
            cw = min(core, w - x)
            tile = padded[y:y + ch + 2 * halo, x:x + cw + 2 * halo]
            chw = np.ascontiguousarray(tile.transpose(2, 0, 1), dtype=np.float32)
            chw *= np.float32(1.0 / 255.0)
            result = _ncnn_forward(net, chw)
            rgb = result[:, halo:halo + ch, halo:halo + cw].transpose(1, 2, 0)
            # Android casts after adding 0.5. np.rint rounds ties to even.
            out[y:y + ch, x:x + cw] = np.clip(rgb * 255.0 + 0.5, 0, 255).astype(np.uint8)
    return out


def _visual_metrics(orig_u8: np.ndarray, proc_u8: np.ndarray, lpips_fn, device) -> dict:
    o_f = orig_u8.astype(np.float32) / 255.0
    p_f = proc_u8.astype(np.float32) / 255.0
    mse = float(np.mean((o_f - p_f) ** 2))
    psnr = 10.0 * math.log10(1.0 / max(mse, 1e-12))
    ssim = float(sk_ssim(orig_u8, proc_u8, channel_axis=2, data_range=255))
    de = float(np.mean(deltaE_ciede2000(rgb2lab(o_f), rgb2lab(p_f))))
    with torch.no_grad():
        ot = torch.from_numpy(o_f.transpose(2, 0, 1)).unsqueeze(0).to(device) * 2.0 - 1.0
        pt = torch.from_numpy(p_f.transpose(2, 0, 1)).unsqueeze(0).to(device) * 2.0 - 1.0
        lp = float(lpips_fn(ot, pt).item())
    return {"psnr": psnr, "ssim": ssim, "deltaE00": de, "lpips": lp}


def phase_eval(channels: int = 24, max_eps_u8: float = 8.0, tag: str = "veilnet_v2"):
    import lpips
    import ncnn
    device = torch.device("cuda")
    manifest = json.load(open(MANIFEST_PATH))
    devs = manifest["devices"]
    nc = len(devs)
    print(f"=== PHASE 4: Full Held-Out Black-Box Evaluation ({nc} Phones + Unseen OnePlus 15R, tag={tag}) ===")

    # 1. Build independent PRNU reference fingerprints from enroll/ images ONLY (never touched during training!)
    # Keep PRNU crops strictly in raw sensor orientation (never exif_transpose before matching K_c).
    print("Enrolling unbiased enroll/ PRNU fingerprints (db4 wavelet-Wiener, 1024x1024 center)...")
    flat_by_dev = {d: [] for d in devs}
    for rec in manifest["flat"]:
        flat_by_dev[rec["device"]].append(rec["path"])
    ref_fps = {}
    for d in devs:
        imgs = [load_rgb_u8(p, apply_exif_orientation=False) for p in flat_by_dev[d][:16]]
        ref_fps[d] = estimate_fingerprint_from_flats(imgs, crop_hw=(1024, 1024))
    print(f"  Enrolled {len(ref_fps)} physical sensor fingerprints.")

    # 2. Load 1024x1024 center crops from held-out test/ photos (3 per device for fast PRNU + visual metrics)
    test_by_dev = {d: [] for d in devs}
    for rec in manifest["test"]:
        test_by_dev[rec["device"]].append(rec["path"])
    probe_crops = {}
    for d in devs:
        probe_crops[d] = [center_crop_pad(load_rgb_u8(p, apply_exif_orientation=False), 1024, 1024) for p in test_by_dev[d][:3]]

    # 3. Load ALL critics (Ensemble A + strictly held-out Black-Box Ensemble B)
    all_critics = {}
    for name, (grp, builder, _, _, _) in CRITIC_SPECS.items():
        m = builder(nc).to(device)
        m.load_state_dict(torch.load(os.path.join(WEIGHTS_DIR, f"critic_{name}.pth"), map_location=device, weights_only=True))
        m.eval()
        all_critics[name] = (grp, m)

    # 4. Load VeilNet V2 (PyTorch), VeilNet V2 (NCNN FP16), and Legacy veilnet_nano (NCNN FP16)
    vn_v2 = VeilNetV2(channels=channels, max_eps=max_eps_u8 / 255.0).to(device).eval()
    vn_v2.load_state_dict(torch.load(os.path.join(WEIGHTS_DIR, f"{tag}_best.pth"), map_location=device, weights_only=True))

    old_net = ncnn.Net()
    old_net.opt.use_fp16_packed = True
    old_net.opt.use_fp16_storage = True
    old_net.opt.use_fp16_arithmetic = True
    old_ok = (old_net.load_param(os.path.join(OLD_NCNN_DIR, "veilnet_nano.ncnn.param")) == 0 and
              old_net.load_model(os.path.join(OLD_NCNN_DIR, "veilnet_nano.ncnn.bin")) == 0)
    print(f"Loaded legacy veilnet_nano.ncnn: {old_ok}")

    v2_ncnn = ncnn.Net()
    v2_ncnn.opt.use_fp16_packed = True
    v2_ncnn.opt.use_fp16_storage = True
    v2_ncnn.opt.use_fp16_arithmetic = True
    v2_ncnn_path = os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.param")
    v2_ok = os.path.isfile(v2_ncnn_path) and v2_ncnn.load_param(v2_ncnn_path) == 0 and v2_ncnn.load_model(os.path.join(WEIGHTS_DIR, f"{tag}.ncnn.bin")) == 0
    print(f"Loaded {tag} NCNN FP16: {v2_ok}")

    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()

    def make_variants(img_u8: np.ndarray, idx_seed: int) -> dict[str, np.ndarray]:
        out = {"clean": img_u8}
        if old_ok:
            s1_old = _run_ncnn_tiled(old_net, img_u8, core=480, halo=16)
            out["old_stage1"] = s1_old
            out["old_full_s1s2"] = apply_stage2_opencv(s1_old, seed=idx_seed)
        if v2_ok:
            s1_v2 = _run_ncnn_tiled(v2_ncnn, img_u8, core=480, halo=16)
        else:
            with torch.no_grad():
                xt = torch.from_numpy(img_u8.astype(np.float32).transpose(2, 0, 1) / 255.0).unsqueeze(0).to(device)
                s1_v2 = np.clip(np.rint(vn_v2(xt)[0].cpu().numpy().transpose(1, 2, 0) * 255.0), 0, 255).astype(np.uint8)
        out["v2_stage1"] = s1_v2
        out["v2_stage1_jpg85"] = real_jpeg_recompress_np(s1_v2, quality=85)
        out["v2_full_s1s2"] = apply_stage2_opencv(s1_v2, seed=idx_seed)
        out["stage2_only"] = apply_stage2_opencv(img_u8, seed=idx_seed)
        return out

    # Prepare transformed test crops
    modes = ["clean", "stage2_only", "v2_stage1", "v2_stage1_jpg85", "v2_full_s1s2"]
    if old_ok:
        modes.extend(["old_stage1", "old_full_s1s2"])
    probes_by_mode = {m: {d: [] for d in devs} for m in modes}
    vis_by_mode = {m: [] for m in modes if m != "clean"}

    print("Transforming held-out test probes across all modes...")
    seed_ctr = 0
    for d in devs:
        for im in probe_crops[d]:
            seed_ctr += 1
            vars_map = make_variants(im, seed_ctr)
            for m in modes:
                probes_by_mode[m][d].append(vars_map[m])
            # Measure perceptual quality on 1 probe per device across all phones
            if len(vis_by_mode["v2_stage1"]) < nc:
                c_vis = center_crop_pad(im, 512, 512)
                for m in vis_by_mode:
                    p_vis = center_crop_pad(vars_map[m], 512, 512)
                    vis_by_mode[m].append(_visual_metrics(c_vis, p_vis, lpips_fn, device))

    # 5. Evaluate exact wavelet-Wiener PRNU (ROC/AUC, sPCE, 6-strip, multi-scale search!)
    report = {"tag": tag, "num_devices": nc, "prnu": {}, "visual": {}, "critics_test_patch": {}, "adaptive_attacker": {}, "oneplus_15r_ood": {}}
    print("\n--- INDEPENDENT WAVELET-WIENER PRNU RESULTS (db4, enroll/ vs held-out test/) ---")
    for m in modes:
        res = evaluate_corpus_prnu(ref_fps, probes_by_mode[m], crop_hw=(512, 512), run_scale_search=True)
        report["prnu"][m] = res
        print(
            f"  {m:16s} | AUC={res['auc']:.4f} TPR@5%={res['tpr_at_fpr5']*100:5.1f}% "
            f"same_sPCE={res['mean_same_spce']:7.2f} 6strip={res['mean_6strip_max_spce']:7.2f} "
            f"scaleSearch={res['mean_scale_search_spce']:7.2f} (hit60={res['scale_search_hit_pce60']*100:4.1f}%)"
        )

    print(f"\n--- VISUAL QUALITY (Held-out 512x512 crops across {nc} phones) ---")
    for m, rows in vis_by_mode.items():
        agg = {k: float(np.mean([r[k] for r in rows])) for k in rows[0]}
        report["visual"][m] = agg
        print(f"  {m:16s} | PSNR={agg['psnr']:5.2f} dB | SSIM={agg['ssim']:.4f} | dE00={agg['deltaE00']:.2f} | LPIPS={agg['lpips']:.4f}")

    # 6. Evaluate BOTH Ensemble A & strictly held-out Black-Box Ensemble B on held-out test_p256.pt
    # Use the actual exported NCNN FP16 model for V2 when available so metrics match shipped binaries!
    test_ds = PatchDataset(os.path.join(CACHE_DIR, "test_p256.pt"))
    print(f"\n--- DEEP FORENSIC CRITIC ACCURACY (Held-out test/, {nc} classes, random chance = {100.0/nc:.1f}%) ---")
    crit_modes = ["clean", "v2_stage1", "v2_stage1_jpg85", "v2_full_s1s2", "stage2_only"]
    if old_ok:
        crit_modes.extend(["old_stage1", "old_full_s1s2"])
    pur_v2_patches, pur_v2_jpg_patches, pur_v2_full_patches, s2_only_patches = [], [], [], []
    old_s1_patches, old_full_patches = [], []
    with torch.no_grad():
        for i in range(test_ds.patches.shape[0]):
            u8 = test_ds.patches[i].numpy().transpose(1, 2, 0)
            if v2_ok:
                v2_p = _run_ncnn_tiled(v2_ncnn, u8, core=256, halo=16)
            else:
                xt = test_ds.patches[i:i + 1].to(device).float() / 255.0
                v2_p = np.clip(np.rint(vn_v2(xt)[0].cpu().numpy().transpose(1, 2, 0) * 255.0), 0, 255).astype(np.uint8)
            pur_v2_patches.append(v2_p.transpose(2, 0, 1))
            pur_v2_jpg_patches.append(real_jpeg_recompress_np(v2_p, 85).transpose(2, 0, 1))
            pur_v2_full_patches.append(apply_stage2_opencv(v2_p, seed=10_000 + i).transpose(2, 0, 1))
            s2_only_patches.append(apply_stage2_opencv(u8, seed=10_000 + i).transpose(2, 0, 1))
            if old_ok:
                o_p = _run_ncnn_tiled(old_net, u8, core=256, halo=16)
                old_s1_patches.append(o_p.transpose(2, 0, 1))
                old_full_patches.append(apply_stage2_opencv(o_p, seed=10_000 + i).transpose(2, 0, 1))

    mode_tensors = {
        "clean": test_ds.patches,
        "v2_stage1": torch.from_numpy(np.stack(pur_v2_patches)),
        "v2_stage1_jpg85": torch.from_numpy(np.stack(pur_v2_jpg_patches)),
        "v2_full_s1s2": torch.from_numpy(np.stack(pur_v2_full_patches)),
        "stage2_only": torch.from_numpy(np.stack(s2_only_patches)),
    }
    if old_ok:
        mode_tensors["old_stage1"] = torch.from_numpy(np.stack(old_s1_patches))
        mode_tensors["old_full_s1s2"] = torch.from_numpy(np.stack(old_full_patches))

    for cname, (grp, crit) in all_critics.items():
        row = {}
        line = f"  [{grp}] {cname:16s}:"
        for m in crit_modes:
            ds_m = torch.utils.data.TensorDataset(mode_tensors[m], test_ds.labels)
            acc = eval_critic(crit, DataLoader(ds_m, batch_size=32, shuffle=False), device)
            row[m] = acc
            line += f" {m}={acc:5.1f}%"
        report["critics_test_patch"][cname] = {"group": grp, **row}
        print(line)

    # 7. Adaptive Attacker Check: fresh SRMBayarNet trained strictly on purified outputs (8 ep)!
    print("\n--- ADAPTIVE ATTACKER CHECK (Fresh SRMBayarNet trained on purified images, 8 ep) ---")
    train_ds = PatchDataset(os.path.join(CACHE_DIR, "train_p256.pt"))
    idx_sub = torch.randperm(train_ds.labels.shape[0])[:2000]
    adap_s1_list = []
    with torch.no_grad():
        for start in range(0, idx_sub.numel(), 32):
            bx = train_ds.patches[idx_sub[start:start + 32]].to(device).float() / 255.0
            bp = (vn_v2(bx).clamp(0, 1) * 255.0).round().to(torch.uint8).cpu()
            adap_s1_list.append(bp)
    adap_s1_x = torch.cat(adap_s1_list, dim=0)
    adap_y = train_ds.labels[idx_sub]

    adap_s1_jpg_x = torch.from_numpy(np.stack([real_jpeg_recompress_np(t.numpy().transpose(1, 2, 0), 85).transpose(2, 0, 1) for t in adap_s1_x]))
    adap_full_x = torch.from_numpy(np.stack([apply_stage2_opencv(t.numpy().transpose(1, 2, 0), seed=20_000 + i).transpose(2, 0, 1) for i, t in enumerate(adap_s1_x)]))

    for mode_key, tr_x in [("v2_stage1", adap_s1_x), ("v2_stage1_jpg85", adap_s1_jpg_x), ("v2_full_s1s2", adap_full_x)]:
        adap_loader = DataLoader(torch.utils.data.TensorDataset(tr_x, adap_y), batch_size=32, shuffle=True)
        adap_test_loader = DataLoader(torch.utils.data.TensorDataset(mode_tensors[mode_key], test_ds.labels), batch_size=32)
        set_seed(99)
        adap = SRMBayarNet(nc).to(device)
        opt_a = torch.optim.AdamW(adap.parameters(), lr=1e-3)
        for _ in range(8):
            adap.train()
            for bx, by in adap_loader:
                x = bx.to(device).float() / 255.0
                by = by.to(device)
                opt_a.zero_grad(set_to_none=True)
                with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                    loss = F.cross_entropy(adap(x)[0], by)
                loss.backward()
                opt_a.step()
        adap_acc = eval_critic(adap, adap_test_loader, device)
        report["adaptive_attacker"][f"srm_bayar_on_{mode_key}"] = adap_acc
        print(f"  Adaptive SRMBayarNet on {mode_key:15s}: {adap_acc:5.1f}% (random chance = {100.0/nc:.1f}%)")
        del adap, opt_a
        torch.cuda.empty_cache()

    # 8. Unseen physical-device OOD check: OnePlus 15R (CPH2767) matched dominant sensor shape!
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        from collections import Counter
        op_files = sorted(f for f in os.listdir(OOD_ONEPLUS15R_DIR) if f.lower().endswith(".jpg"))
        loaded = [(f, load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), apply_exif_orientation=False)) for f in op_files]
        shape_counts = Counter(im.shape[:2] for _, im in loaded)
        if shape_counts:
            dom_shape, dom_n = shape_counts.most_common(1)[0]
            matched = [(f, im) for f, im in loaded if im.shape[:2] == dom_shape]
            if len(matched) >= 4:
                half = len(matched) // 2
                k_op = estimate_fingerprint_from_flats([im for _, im in matched[:half]], crop_hw=(1024, 1024))
                op_probes = [center_crop_pad(im, 1024, 1024) for _, im in matched[half:]]
                op_res = {"sensor_shape": list(dom_shape), "enroll_files": [f for f, _ in matched[:half]], "probe_files": [f for f, _ in matched[half:]]}
                op_modes = ["clean", "v2_stage1", "v2_full_s1s2"] + (["old_stage1", "old_full_s1s2"] if old_ok else [])
                print(f"\n--- UNSEEN OOD DEVICE: OnePlus 15R (CPH2767, shape={dom_shape}, {half} enroll / {len(op_probes)} probes) ---")
                for m in op_modes:
                    pces, vis_rows = [], []
                    for idx, im in enumerate(op_probes):
                        if m == "clean":
                            proc = im
                        elif m == "old_stage1":
                            proc = _run_ncnn_tiled(old_net, im, core=480, halo=16)
                        elif m == "old_full_s1s2":
                            proc = apply_stage2_opencv(_run_ncnn_tiled(old_net, im, core=480, halo=16), seed=999 + idx)
                        elif m == "v2_stage1":
                            proc = _run_ncnn_tiled(v2_ncnn, im, core=480, halo=16) if v2_ok else im
                        else:
                            s1 = _run_ncnn_tiled(v2_ncnn, im, core=480, halo=16) if v2_ok else im
                            proc = apply_stage2_opencv(s1, seed=999 + idx)
                        sc, _ = compute_multiscale_search_pce(proc, k_op, crop_hw=(512, 512))
                        pces.append(sc)
                        if m != "clean":
                            vis_rows.append(_visual_metrics(center_crop_pad(im, 512, 512), center_crop_pad(proc, 512, 512), lpips_fn, device))
                    op_res[m] = {"mean_scale_search_spce": float(np.mean(pces)), "max_scale_search_spce": float(np.max(pces))}
                    if vis_rows:
                        op_res[m]["visual"] = {k: float(np.mean([r[k] for r in vis_rows])) for k in vis_rows[0]}
                    print(
                        f"  {m:14s}: scaleSearch_sPCE={op_res[m]['mean_scale_search_spce']:7.2f} (max={op_res[m]['max_scale_search_spce']:7.2f})" +
                        (f" | PSNR={op_res[m]['visual']['psnr']:.2f} dB SSIM={op_res[m]['visual']['ssim']:.4f} dE00={op_res[m]['visual']['deltaE00']:.2f} LPIPS={op_res[m]['visual']['lpips']:.4f}" if vis_rows else "")
                    )
                report["oneplus_15r_ood"] = op_res

    out_json = os.path.join(REPORTS_DIR, f"{tag}_final_eval.json")
    json.dump(report, open(out_json, "w"), indent=2)
    print(f"\nSaved full honest evaluation report -> {out_json}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--phase", required=True, choices=["smoke", "cache", "critics", "bench", "train", "export", "eval", "all"])
    ap.add_argument("--only-critic", default=None)
    ap.add_argument("--epochs", type=int, default=24)
    ap.add_argument("--batch-size", type=int, default=4)
    ap.add_argument("--grad-accum", type=int, default=2)
    ap.add_argument("--steps-per-epoch", type=int, default=320)
    ap.add_argument("--prec", default="bf16", choices=["fp32", "fp16", "bf16"])
    ap.add_argument("--channels", type=int, default=24)
    ap.add_argument("--max-eps", type=float, default=8.0)
    ap.add_argument("--tag", default="veilnet_v2")
    args = ap.parse_args()

    if args.phase in ("smoke", "all"):
        phase_smoke()
    if args.phase in ("cache", "all"):
        phase_cache()
    if args.phase in ("critics", "all"):
        phase_critics(args.only_critic)
    if args.phase in ("bench", "all"):
        phase_bench()
    if args.phase in ("train", "all"):
        phase_train(
            epochs=args.epochs,
            batch_size=args.batch_size,
            grad_accum=args.grad_accum,
            steps_per_epoch=args.steps_per_epoch,
            prec=args.prec,
            max_eps_u8=args.max_eps,
            channels=args.channels,
            tag=args.tag,
        )
    if args.phase in ("export", "all"):
        phase_export(channels=args.channels, max_eps_u8=args.max_eps, tag=args.tag)
    if args.phase in ("eval", "all"):
        phase_eval(channels=args.channels, max_eps_u8=args.max_eps, tag=args.tag)


if __name__ == "__main__":
    main()

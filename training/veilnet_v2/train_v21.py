"""Train and evaluate the V2.1 or V2.2 VeilNet candidate in an isolated run."""
import argparse
from dataclasses import asdict, dataclass
import hashlib
import json
import math
import os
from pathlib import Path
import re
import sys
import tempfile
import time

import numpy as np
import pywt
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader
import lpips
import ncnn
import pnnx

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, LAB_DIR)

from models import VeilNetV2, SRMBayarNet, count_params
from jpeg_eot import RealWorldEOT, real_jpeg_recompress_np, apply_stage2_opencv
from prnu_eval import estimate_fingerprint_from_flats, evaluate_corpus_prnu, center_crop_pad, compute_multiscale_search_pce
from train_lab import (
    CRITIC_SPECS,
    OLD_NCNN_DIR,
    OOD_ONEPLUS15R_DIR,
    DiffSSIM,
    PatchDataset,
    _ncnn_forward,
    _run_ncnn_tiled,
    _visual_metrics,
    chroma_and_flat_tv_loss,
    eval_critic,
    load_rgb_u8,
    set_seed,
    uniform_attack_loss,
)


# head + four residual blocks + tail + 7- and 15-pixel pooling radii
HALO = 1 + (2 + 3 + 5 + 3) + 1 + 3 + 7


@dataclass(frozen=True)
class Profile:
    name: str
    eps_u8: float
    min_psnr: float
    min_ssim: float
    max_lpips: float
    lpips_weight: float

    def accepts(self, metrics):
        return (metrics["psnr"] >= self.min_psnr and metrics["ssim"] >= self.min_ssim
                and metrics["lpips"] <= self.max_lpips)


V21 = Profile("v21", 10.0, 35.8, 0.945, 0.11, 6.5)
V22 = Profile("v22", 8.0, 36.5, 0.950, 0.05, 10.0)


def quality_penalty(mse, ssim, perceptual, profile):
    # Penalize individual V2.2 patches before reducing. A smooth patch must
    # not pay for the error budget of a different patch in the same batch.
    if profile == V22:
        hinge = 6500.0 * F.relu(mse - 10.0 ** (-36.8 / 10.0)).mean()
        hinge = hinge + 48.0 * F.relu(0.955 - ssim).mean()
    else:
        hinge = 4500.0 * F.relu(mse.mean() - 2.51e-4)
    return 18.0 * (1.0 - ssim.mean()) + profile.lpips_weight * perceptual.mean() + hinge


def stage1(vn, x, profile):
    if profile == V21:
        return vn(x)
    # The sensor model sees reflected pixels at image boundaries on Android.
    # Match its uint8 rounding in the forward pass and pass gradients through.
    padded = F.pad(x, (HALO,) * 4, mode="reflect")
    out = vn(padded)[:, :, HALO:-HALO, HALO:-HALO].float()
    rounded = torch.floor(out * 255.0 + 0.5) / 255.0
    return out + (rounded - out).detach()


def load_critic(name, classes, lab, device):
    # The fine-tuned checkpoint already includes the entire backbone.
    model = CRITIC_SPECS[name][1](classes, pretrained=False)
    state = torch.load(lab / "weights" / f"critic_{name}.pth", map_location="cpu", weights_only=True)
    model.load_state_dict(state)
    return model.eval().requires_grad_(False).to(device)


def write_json(path, data):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2, allow_nan=False), encoding="utf-8")
    tmp.replace(path)


def selection_score(vm):
    raw = float(np.mean(list(vm["acc_raw"].values())))
    jpg = float(np.mean(list(vm["acc_jpg85"].values())))
    return (0.45 * raw + 0.45 * jpg + 45.0 * vm["db4_flat_zncc2"]
            + 15.0 * vm["db4_flat_eratio"] + 80.0 * vm["lpips"])


class Db4FlatPrnuLoss(nn.Module):
    """
    One-level db4 proxy on smooth regions. The independent evaluation uses
    multilevel wavelet-Wiener residuals and enrolled sensor references.
    """

    def __init__(self):
        super().__init__()
        wv = pywt.Wavelet("db4")
        lo = np.array(wv.dec_lo, dtype=np.float32)
        hi = np.array(wv.dec_hi, dtype=np.float32)
        lh = np.outer(lo, hi)
        hl = np.outer(hi, lo)
        hh = np.outer(hi, hi)
        # Shape [3, 1, 8, 8] -> run per luminance channel with stride=2
        k = np.stack([lh, hl, hh], axis=0)[:, None, :, :]
        self.register_buffer("k", torch.from_numpy(k))

    def _subbands(self, x_rgb: torch.Tensor) -> torch.Tensor:
        y = 0.299 * x_rgb[:, 0:1] + 0.587 * x_rgb[:, 1:2] + 0.114 * x_rgb[:, 2:3]
        yp = F.pad(y, (3, 3, 3, 3), mode="reflect")
        return F.conv2d(yp, self.k.to(device=y.device, dtype=torch.float32), stride=2)

    def forward(self, pur: torch.Tensor, orig: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        with torch.amp.autocast("cuda", enabled=False):
            p = pur.float()
            o = orig.float()
            # Flat-region mask on original luminance (isolates smooth sky/walls where PRNU dominates!)
            yo = 0.299 * o[:, 0:1] + 0.587 * o[:, 1:2] + 0.114 * o[:, 2:3]
            dx = F.pad(torch.abs(yo[:, :, :, 1:] - yo[:, :, :, :-1]), (0, 1, 0, 0))
            dy = F.pad(torch.abs(yo[:, :, 1:, :] - yo[:, :, :-1, :]), (0, 0, 0, 1))
            grad = torch.sqrt(dx * dx + dy * dy + 1e-10)
            # Downsample flat mask to match DWT subbands
            w_flat_full = torch.exp(-(grad / 0.035) ** 2)
            sb_o = self._subbands(o)
            sb_p = self._subbands(p)
            w_flat = F.avg_pool2d(w_flat_full, kernel_size=2, stride=2)
            if w_flat.shape[-2:] != sb_o.shape[-2:]:
                w_flat = F.interpolate(w_flat, size=sb_o.shape[-2:], mode="bilinear", align_corners=False)

            # 1) Weighted ZNCC^2 in flat regions (decorrelates residual pattern from sensor K_c)
            wo = sb_o * w_flat
            wp = sb_p * w_flat
            wo = wo - wo.mean(dim=(2, 3), keepdim=True)
            wp = wp - wp.mean(dim=(2, 3), keepdim=True)
            num = (wo * wp).sum(dim=(2, 3))
            den = torch.sqrt((wo * wo).sum(dim=(2, 3)).clamp_min(1e-10) *
                             (wp * wp).sum(dim=(2, 3)).clamp_min(1e-10))
            zncc2 = (num / den).pow(2).mean()

            # 2) Flat-region residual energy ratio (teaches true NLM-like PRNU denoising!)
            e_orig = (wo * wo).sum(dim=(2, 3)).clamp_min(1e-8)
            e_pur = (wp * wp).sum(dim=(2, 3))
            energy_ratio = (e_pur / e_orig).clamp(0.0, 2.0).mean()

            # 3) Also suppress 2x2 Bayer phase difference in flat regions
            h, w = w_flat.shape[-2:]
            ph_o = (o[:, :, :2*h:2, :2*w:2] - o[:, :, 1::2, 1::2]) * w_flat
            ph_p = (p[:, :, :2*h:2, :2*w:2] - p[:, :, 1::2, 1::2]) * w_flat
            ph_o = ph_o - ph_o.mean(dim=(2, 3), keepdim=True)
            ph_p = ph_p - ph_p.mean(dim=(2, 3), keepdim=True)
            ph_z2 = ((ph_o * ph_p).sum(dim=(2, 3)) / torch.sqrt(
                (ph_o * ph_o).sum(dim=(2, 3)).clamp_min(1e-10) * (ph_p * ph_p).sum(dim=(2, 3)).clamp_min(1e-10)
            )).pow(2).mean()

            return zncc2, energy_ratio, ph_z2


@torch.no_grad()
def eval_val(vn, critics, lpips_fn, db4_fn, val_loader, device, profile=V21):
    vn.eval()
    ssim_fn = DiffSSIM().to(device)
    jpeg = RealWorldEOT(q_min=85.0, q_max=85.0).jpeg.to(device)
    amp = device.type == "cuda" and torch.cuda.is_bf16_supported()
    names = ("psnr", "ssim", "lpips", "db4_flat_zncc2", "db4_flat_eratio")
    sums = torch.zeros(len(names), device=device, dtype=torch.float64)
    hits = torch.zeros((2, len(critics)), device=device, dtype=torch.long)
    total = 0
    for x8, y in val_loader:
        x = x8.to(device, non_blocking=True).float() / 255.0
        y = y.to(device, non_blocking=True)
        pur = stage1(vn, x, profile)
        pur_j = jpeg(pur, quality=85.0)
        mse = (pur - x).square().mean(dim=(1, 2, 3))
        psnr = (-10.0 * torch.log10(mse.clamp_min(1e-10))).mean()
        lp = lpips_fn(pur * 2.0 - 1.0, x * 2.0 - 1.0).mean()
        z2, er, _ = db4_fn(pur, x)
        sums += torch.stack([psnr, ssim_fn(pur, x), lp, z2, er]).double() * y.size(0)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=amp):
            for idx, c in enumerate(critics.values()):
                hits[0, idx] += (c(pur)[0].argmax(1) == y).sum()
                hits[1, idx] += (c(pur_j)[0].argmax(1) == y).sum()
        total += y.size(0)
    if total == 0:
        raise ValueError("Empty validation cache")
    # Transfer the aggregates only once per epoch, including partial batches.
    raw, jpg = (hits.double() * (100.0 / total)).tolist()
    return {**dict(zip(names, (sums / total).tolist())),
            "acc_raw": dict(zip(critics, raw)), "acc_jpg85": dict(zip(critics, jpg))}


def train(lab, run, profile, model_args, device, epochs=16, steps_per_epoch=280,
          batch_size=4, grad_accum=2, eval_batch_size=32):
    set_seed(42)
    tag = run.name
    if run.exists():
        raise FileExistsError(f"Choose a fresh run directory. Already exists: {run}")
    train_ds = PatchDataset(lab / "patch_cache/train_p256.pt")
    val_ds = PatchDataset(lab / "patch_cache/val_p256.pt")
    nc = train_ds.num_classes
    if nc != val_ds.num_classes or not len(val_ds):
        raise ValueError("Empty validation cache or class count mismatch")
    if min(steps_per_epoch, epochs, batch_size, grad_accum, eval_batch_size) < 1:
        raise ValueError("Epochs, steps, batch size and gradient accumulation must be positive")
    if steps_per_epoch * batch_size * grad_accum > len(train_ds):
        raise ValueError("Insufficient cached patches for the requested optimizer steps per epoch")
    pin = device.type == "cuda"
    train_loader = DataLoader(train_ds, batch_size=batch_size, shuffle=True, pin_memory=pin, drop_last=True)
    val_loader = DataLoader(val_ds, batch_size=min(eval_batch_size, 16), shuffle=False, pin_memory=pin)
    critics_a = {name: load_critic(name, nc, lab, device)
                 for name, spec in CRITIC_SPECS.items() if spec[0] == "A"}

    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    for p in lpips_fn.parameters():
        p.requires_grad_(False)
    db4_fn = Db4FlatPrnuLoss().to(device)
    ssim_fn = DiffSSIM().to(device)
    eot = RealWorldEOT(q_min=72.0, q_max=95.0).to(device)

    vn = VeilNetV2(**model_args).to(device)
    print(f"Training {tag}, {count_params(vn):,} parameters, {model_args}")
    # Exclusive creation keeps a prior run (including a failed one) untouched.
    run.mkdir(parents=True, exist_ok=False)
    config = dict(profile=asdict(profile), model=model_args, epochs=epochs, seed=42,
                  steps_per_epoch=steps_per_epoch, batch_size=batch_size, grad_accum=grad_accum,
                  eval_batch_size=eval_batch_size)
    manifest = lab / "dataset/split_manifest.json"
    if manifest.exists():
        manifest_bytes = manifest.read_bytes()
        config["manifest_sha256"] = hashlib.sha256(manifest_bytes).hexdigest()
    write_json(run / "config.json", config)
    opt = torch.optim.AdamW(vn.parameters(), lr=6e-4, weight_decay=1e-5)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs, eta_min=2e-5)

    best_score = math.inf
    best_path = run / f"{tag}_best.pth"
    history = []
    t0 = time.time()
    max_micro = steps_per_epoch * grad_accum
    amp = device.type == "cuda" and torch.cuda.is_bf16_supported()

    for ep in range(1, epochs + 1):
        if device.type == "cuda":
            torch.cuda.reset_peak_memory_stats(device)
        epoch_start = time.perf_counter()
        vn.train()
        ramp = min(1.0, ep / 3.0)
        opt.zero_grad(set_to_none=True)
        micro_idx = 0
        for x8, y in train_loader:
            if micro_idx >= max_micro:
                break
            x = x8.to(device, non_blocking=True).float() / 255.0
            y = y.to(device, non_blocking=True)
            eot_params = eot.sample_params(x)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=amp):
                pur = stage1(vn, x, profile)

            # Backpropagate one critic at a time to bound peak memory.
            pur_for_eot = pur.detach().float().requires_grad_(True)
            p_e = eot.apply(pur_for_eot, eot_params)
            pe_d = p_e.detach().float().requires_grad_(True)
            with torch.no_grad():
                x_e_d = eot.apply(x, eot_params)

            do_raw = (micro_idx % 2 == 0)
            pur_raw_d = pur.detach().float().requires_grad_(True) if do_raw else None
            for name, crit in critics_a.items():
                w_c = 1.2 if name == "srm_bayar" else 1.0
                with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=amp):
                    with torch.no_grad():
                        _, f_o = crit(x_e_d)
                    lp, f_p = crit(pe_d)
                    lc_eot = (ramp * (1.8 * (w_c / 3.2)) / grad_accum) * uniform_attack_loss(lp, f_p, f_o, y)
                lc_eot.backward()
                if do_raw:
                    with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=amp):
                        with torch.no_grad():
                            _, f_o_r = crit(x)
                        lp_r, f_p_r = crit(pur_raw_d)
                        lc_raw = (ramp * (1.3 / 3.0) / grad_accum) * uniform_attack_loss(lp_r, f_p_r, f_o_r, y)
                    lc_raw.backward()

            p_e.backward(pe_d.grad.detach())
            grad_from_critics = pur_for_eot.grad.detach()
            if do_raw:
                grad_from_critics = grad_from_critics + pur_raw_d.grad.detach()

            # Keep the small image residuals and quality metrics in FP32.
            pur_f = pur.float()
            l1 = F.l1_loss(pur_f, x)
            ssim = ssim_fn(pur_f, x, per_image=True)
            mse = (pur_f - x).square().mean(dim=(1, 2, 3))
            l_chroma, l_tv = chroma_and_flat_tv_loss(pur_f, x)
            lp = lpips_fn(pur_f * 2.0 - 1.0, x * 2.0 - 1.0)
            z2_f, e_ratio, ph_z2 = db4_fn(pur_f, x)

            loss_vn = (
                12.0 * l1 + quality_penalty(mse, ssim, lp, profile)
                + 8.0 * l_chroma + 6.0 * l_tv
                + ramp * (14.0 * z2_f + 4.5 * e_ratio + 4.0 * ph_z2)
            ) / grad_accum + (pur_f * grad_from_critics).sum()
            loss_vn.backward()

            micro_idx += 1
            if micro_idx % grad_accum == 0:
                torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0, error_if_nonfinite=True)
                opt.step()
                opt.zero_grad(set_to_none=True)
        sched.step()

        vm = eval_val(vn, critics_a, lpips_fn, db4_fn, val_loader, device, profile)
        mean_raw = float(np.mean(list(vm["acc_raw"].values())))
        mean_jpg = float(np.mean(list(vm["acc_jpg85"].values())))
        score = selection_score(vm)
        if not all(math.isfinite(x) for x in (score, vm["psnr"], vm["ssim"])):
            raise RuntimeError(f"Non-finite validation metrics at epoch {ep}")
        row = {"epoch": ep, "score": score, "qualified": profile.accepts(vm),
               "epoch_seconds": time.perf_counter() - epoch_start, **vm}
        if device.type == "cuda":
            row["peak_allocated_mib"] = torch.cuda.max_memory_allocated(device) / 2**20
        history.append(row)
        write_json(run / f"{tag}_train_history.json", history)
        mark = ""
        if row["qualified"] and score < best_score:
            best_score = score
            tmp = best_path.with_suffix(".tmp")
            torch.save({"state_dict": vn.state_dict(), "config": config, "validation": row}, tmp)
            tmp.replace(best_path)
            mark = " *BEST*"
        print(
            f"[Ep {ep:02d}/{epochs}] PSNR={vm['psnr']:.2f}dB SSIM={vm['ssim']:.4f} LPIPS={vm['lpips']:.4f} "
            f"db4Z2={vm['db4_flat_zncc2']:.3f} Erat={vm['db4_flat_eratio']:.3f} | "
            f"raw={mean_raw:.1f}% jpg85={mean_jpg:.1f}% (SRM={vm['acc_jpg85']['srm_bayar']:.1f} "
            f"CNXT={vm['acc_jpg85']['convnext_tiny']:.1f} EFF={vm['acc_jpg85']['efficientnet_b0']:.1f}) "
            f"[{time.time()-t0:.0f}s]{mark}"
        )

    if best_score == math.inf:
        raise RuntimeError(f"No epoch passed {profile.name} quality gates. See history in {run}. Export skipped.")
    print(f"Best checkpoint {best_path} (score={best_score:.3f})")


def load_ncnn(directory, tag):
    net = ncnn.Net()
    net.opt.use_fp16_packed = True
    net.opt.use_fp16_storage = True
    net.opt.use_fp16_arithmetic = True
    for ext, load in (("param", net.load_param), ("bin", net.load_model)):
        path = directory / f"{tag}.ncnn.{ext}"
        if not path.is_file() or load(str(path)) != 0:
            raise RuntimeError(f"Could not load {path}")
    return net


def check_parity(model, net):
    results = {}
    gen = torch.Generator().manual_seed(7)
    with torch.no_grad():
        for h, w in ((512, 512), (277, 319)):
            x = torch.rand(1, 3, h, w, generator=gen)
            y = model(x).numpy()[0]
            diff = np.abs(y - _ncnn_forward(net, x.numpy()[0]))
            if not np.isfinite(diff).all() or diff.max() > 0.5 / 255:
                raise RuntimeError(f"NCNN parity failed for {h}x{w}, maximum error {diff.max()}")
            psnr = -10.0 * math.log10(max(float(np.mean(diff ** 2)), 1e-12))
            results[f"{h}x{w}"] = dict(max_err=float(diff.max()), mean_err=float(diff.mean()), psnr_db=psnr)
    return results


def check_tiles(net):
    # Include incomplete last tiles on both axes with the same reflected exterior.
    rgb = np.random.default_rng(7).integers(0, 256, (503, 517, 3), dtype=np.uint8)
    tiled = _run_ncnn_tiled(net, rgb, core=480, halo=HALO)
    full = _run_ncnn_tiled(net, rgb, core=517, halo=HALO)
    err = np.abs(tiled.astype(np.int16) - full)
    if err.max() > 1:
        raise RuntimeError(f"Tiled NCNN differs by up to {err.max()} RGB levels")
    return dict(halo=HALO, core=480, max_u8=int(err.max()), changed_channels=int(np.count_nonzero(err)))


def export_candidate(run, model, tag):
    # A failed pnnx conversion must never reuse artifacts from a prior export.
    with tempfile.TemporaryDirectory(dir=run) as tmp:
        folder = Path(tmp).resolve()
        cwd = Path.cwd()
        try:
            os.chdir(folder)
            pnnx.export(model, f"{tag}.pt", (torch.rand(1, 3, 512, 512),), fp16=True)
        finally:
            os.chdir(cwd)
        net = load_ncnn(folder, tag)
        report = dict(params=count_params(model), parity=check_parity(model, net), tiles=check_tiles(net))
        for ext in ("param", "bin"):
            path = folder / f"{tag}.ncnn.{ext}"
            report[f"{ext}_bytes"] = path.stat().st_size
            path.replace(run / path.name)
    print(f"FP16 export verified for {tag} {report}")
    return net, report


def load_candidate(run, profile):
    tag = run.name
    best = run / f"{tag}_best.pth"
    checkpoint = torch.load(best, map_location="cpu", weights_only=True)
    config = checkpoint["config"]
    vm = checkpoint["validation"]
    if (config["profile"] != asdict(profile) or not profile.accepts(vm)
            or not math.isfinite(selection_score(vm))):
        raise ValueError("Checkpoint does not match the selected training profile or gates")
    # max_eps and the gating floors are plain floats, absent from state_dict.
    model = VeilNetV2(**config["model"]).eval()
    model.load_state_dict(checkpoint["state_dict"])
    return model, dict(config=config, validation=vm)


def probe_paths(manifest):
    devices = manifest["devices"]
    if len(set(devices)) != len(devices) or len(devices) < 2:
        raise ValueError("Expected distinct device labels in the split manifest")
    groups = {"flat": {d: [] for d in devices}, "test": {d: [] for d in devices}}
    seen = set()
    for split in ("train", "val", "flat", "test"):
        for item in manifest[split]:
            path = os.path.normcase(os.path.abspath(item["path"]))
            if path in seen:
                raise ValueError(f"Repeated image in split manifest: {path}")
            seen.add(path)
            label = item["label"]
            if not 0 <= label < len(devices) or devices[label] != item["device"]:
                raise ValueError(f"Incorrect device label for {path}")
            if split in groups:
                groups[split][item["device"]].append(path)
    for d in devices:
        if len(groups["flat"][d]) < 16 or len(groups["test"][d]) < 3:
            raise ValueError(f"{d} requires 16 enrollment and 3 test images")
    return {d: (groups["flat"][d][:16], groups["test"][d][:3]) for d in devices}


def variants(im, models, seed, *, references=True):
    # Identical inputs and random transforms for each candidate.
    outputs = {"clean": im, "stage2_only": apply_stage2_opencv(im, seed=seed)} if references else {}
    for key, (net, halo) in models.items():
        s1 = _run_ncnn_tiled(net, im, core=480, halo=halo)
        outputs[f"{key}_stage1"] = s1
        outputs[f"{key}_stage1_jpg85"] = real_jpeg_recompress_np(s1, 85)
        outputs[f"{key}_full_s1s2"] = apply_stage2_opencv(s1, seed=seed)
    return outputs


def average_metrics(rows):
    return {k: float(np.mean([r[k] for r in rows])) for k in rows[0]}


def evaluate_photos(report, manifest, models, lpips_fn, device):
    paths = probe_paths(manifest)
    probes, refs = {}, {}
    per_device = {}
    seed = 0
    for index, (d, (enroll, test)) in enumerate(paths.items(), start=1):
        if index == 1 or index % 5 == 0 or index == len(paths):
            print(f"Evaluating photo quality on device {index}/{len(paths)}")
        # Decode one full-resolution photo at a time. A crop view would otherwise
        # keep its entire source photo alive for the duration of the evaluation.
        crops = [center_crop_pad(load_rgb_u8(path, False), 1024, 1024).copy() for path in enroll]
        refs[d] = estimate_fingerprint_from_flats(crops, (1024, 1024))
        visual = {}
        for path in test:
            seed += 1
            im = center_crop_pad(load_rgb_u8(path, False), 1024, 1024).copy()
            orig = center_crop_pad(im, 512, 512)
            for mode, result in variants(im, models, seed).items():
                probes.setdefault(mode, {}).setdefault(d, []).append(result)
                if mode != "clean":
                    metrics = _visual_metrics(orig, center_crop_pad(result, 512, 512), lpips_fn, device)
                    visual.setdefault(mode, []).append(metrics)
        per_device[d] = {key: average_metrics(rows) for key, rows in visual.items()}

    report["visual_per_device"] = per_device
    report["visual_probe_count"] = seed
    for mode, images in probes.items():
        if mode != "clean":
            report["visual"][mode] = average_metrics([row[mode] for row in per_device.values()])
            print(f"{mode} across {len(paths)} phones, {seed} probes: {report['visual'][mode]}")
        result = evaluate_corpus_prnu(refs, images, crop_hw=(512, 512),
                                      run_scale_search=True, all_impostors=True)
        report["prnu"][mode] = result
        print(f"{mode} AUC={result['auc']:.4f} TPR@5%={result['tpr_at_fpr5']:.1%} "
              f"scaleSearch={result['mean_scale_search_spce']:.2f}")


def patch_variants(patches, models, first_seed, *, references=True):
    # Preallocate to avoid stacking a second copy of every transformed patch.
    outputs = {"clean": patches} if references else {}
    for i, patch in enumerate(patches):
        if i % 200 == 0:
            print(f"NCNN {', '.join(models)} patch {i + 1}/{len(patches)}")
        im = patch.numpy().transpose(1, 2, 0)
        for key, result in variants(im, models, first_seed + i, references=references).items():
            if key == "clean":
                continue
            if key not in outputs:
                outputs[key] = torch.empty_like(patches)
            outputs[key][i].copy_(torch.from_numpy(result.transpose(2, 0, 1)))
    return outputs


def adaptive_accuracy(train_x, train_y, test_x, test_y, classes, device, batch_size):
    set_seed(99)
    adap = SRMBayarNet(classes).to(device)
    opt = torch.optim.AdamW(adap.parameters(), lr=1e-3)
    dl = DataLoader(torch.utils.data.TensorDataset(train_x, train_y), batch_size=batch_size, shuffle=True)
    amp = device.type == "cuda" and torch.cuda.is_bf16_supported()
    for _ in range(8):
        adap.train()
        for bx, by in dl:
            opt.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=amp):
                loss = F.cross_entropy(adap(bx.to(device).float() / 255.0)[0], by.to(device))
            loss.backward()
            opt.step()
    test_loader = DataLoader(torch.utils.data.TensorDataset(test_x, test_y), batch_size=batch_size)
    return eval_critic(adap, test_loader, device)


def evaluate_patches(report, lab, models, classes, device, batch_size):
    ds = PatchDataset(lab / "patch_cache/test_p256.pt")
    if ds.num_classes != classes or not len(ds):
        raise ValueError("Invalid test patch cache")
    test = patch_variants(ds.patches, models, 10_000)
    for name, spec in CRITIC_SPECS.items():
        critic = load_critic(name, classes, lab, device)
        row = {"group": spec[0]}
        for mode, patches in test.items():
            loader = DataLoader(torch.utils.data.TensorDataset(patches, ds.labels), batch_size=batch_size)
            row[mode] = eval_critic(critic, loader, device)
        report["critics_test_patch"][name] = row
        print(f"{name} {row}")
        del critic

    train_ds = PatchDataset(lab / "patch_cache/train_p256.pt")
    if train_ds.num_classes != classes or not len(train_ds):
        raise ValueError("Invalid training patch cache")
    idx = torch.randperm(len(train_ds), generator=torch.Generator().manual_seed(7))[:2000]
    patches, labels = train_ds.patches[idx], train_ds.labels[idx]
    del train_ds
    for key, model in models.items():
        if key == "old":
            continue
        # The adaptive model must train on the same tiled FP16 and uint8 pipeline
        # it sees at test time. Every candidate gets the same patches and seeds.
        transformed = patch_variants(patches, {key: model}, 20_000, references=False)
        for mode in list(transformed):
            acc = adaptive_accuracy(transformed.pop(mode), labels, test[mode], ds.labels, classes, device, batch_size)
            report["adaptive_attacker"][mode] = acc
            print(f"Adaptive SRMBayarNet {mode} {acc:.2f}%")


def export_and_eval(lab, run, profile, device, baseline_dir, model_args, eval_batch_size):
    tag = run.name
    if profile == V21 and not (run / "config.json").exists():
        # Compatibility with pre-profile V2.1 state_dict files. Only read the original.
        best = lab / "weights" / f"{tag}_best.pth"
        model = VeilNetV2(**model_args).eval()
        model.load_state_dict(torch.load(best, map_location="cpu", weights_only=True))
        metadata = {"legacy_state_dict": True, "model": model_args}
        run.mkdir(parents=True, exist_ok=True)
    else:
        model, metadata = load_candidate(run, profile)
    manifest_bytes = (lab / "dataset/split_manifest.json").read_bytes()
    manifest = json.loads(manifest_bytes)
    manifest_hash = hashlib.sha256(manifest_bytes).hexdigest()
    if metadata.get("config", {}).get("manifest_sha256", manifest_hash) != manifest_hash:
        raise ValueError("The split manifest changed since training. Use the original dataset.")
    net, exp_rep = export_candidate(run, model, tag)
    models = {profile.name: (net, HALO)}
    if profile == V22:
        models["v21"] = (load_ncnn(baseline_dir, "veilnet_v21"), HALO)
    elif (Path(OLD_NCNN_DIR) / "veilnet_nano.ncnn.param").exists():
        models["old"] = (load_ncnn(Path(OLD_NCNN_DIR), "veilnet_nano"), 16)

    set_seed(7)
    report = {
        "tag": tag, "checkpoint": metadata, "export": exp_rep,
        "manifest_sha256": manifest_hash, "eval_batch_size": eval_batch_size,
        "prnu": {}, "visual": {}, "critics_test_patch": {}, "adaptive_attacker": {},
        "oneplus_15r_ood": {},
    }
    if profile == V22:
        report["baseline_tiles"] = check_tiles(models["v21"][0])
        report["model_sha256"] = {
            key: {ext: hashlib.sha256((folder / f"{name}.ncnn.{ext}").read_bytes()).hexdigest()
                  for ext in ("param", "bin")}
            for key, folder, name in (("v21", baseline_dir, "veilnet_v21"), ("v22", run, tag))
        }
        if report["model_sha256"]["v21"] == report["model_sha256"]["v22"]:
            raise RuntimeError("Candidate and baseline files are identical")
    lpips_fn = lpips.LPIPS(net="alex").to(device).eval()
    evaluate_photos(report, manifest, models, lpips_fn, device)
    write_json(run / f"{tag}_photo_eval.json", report)
    evaluate_patches(report, lab, models, len(manifest["devices"]), device, eval_batch_size)

    # Unseen OnePlus 15R OOD visual quality
    if os.path.isdir(OOD_ONEPLUS15R_DIR):
        from collections import Counter
        loaded = [(f, load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), False)) for f in sorted(os.listdir(OOD_ONEPLUS15R_DIR)) if f.lower().endswith(".jpg")]
        dom_shape = Counter(im.shape[:2] for _, im in loaded).most_common(1)[0][0] if loaded else None
        matched = [(f, im) for f, im in loaded if im.shape[:2] == dom_shape]
        if len(matched) >= 4:
            half = len(matched) // 2
            k_op = estimate_fingerprint_from_flats([im for _, im in matched[:half]], (1024, 1024))
            op_probes = [center_crop_pad(im, 1024, 1024) for _, im in matched[half:]]
            print(f"\n--- UNSEEN OOD: OnePlus 15R (CPH2767, shape={dom_shape}, {half} enroll / {len(op_probes)} probes) ---")
            op_res = {}
            for idx, im in enumerate(op_probes):
                for mm, proc in variants(im, models, 999 + idx).items():
                    if mm != "clean" and not mm.endswith(("_stage1", "_full_s1s2")):
                        continue
                    row = op_res.setdefault(mm, {"pces": [], "visual": []})
                    row["pces"].append(compute_multiscale_search_pce(proc, k_op, crop_hw=(512, 512))[0])
                    if mm != "clean":
                        row["visual"].append(_visual_metrics(center_crop_pad(im, 512, 512),
                                                            center_crop_pad(proc, 512, 512), lpips_fn, device))
            for mm, row in op_res.items():
                result = {"mean_scale_search_spce": float(np.mean(row["pces"])),
                          "max_scale_search_spce": float(np.max(row["pces"]))}
                if row["visual"]:
                    result["visual"] = average_metrics(row["visual"])
                report["oneplus_15r_ood"][mm] = result

    out_json = run / f"{tag}_final_eval.json"
    write_json(out_json, report)
    print(f"Saved {out_json}")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--profile", choices=("v21", "v22"), default="v21")
    ap.add_argument("--lab-dir", type=Path, default=Path(LAB_DIR), help="Directory with dataset, patch_cache and weights")
    ap.add_argument("--baseline-dir", type=Path, help="Folder containing the saved veilnet_v21.ncnn.param and .bin")
    ap.add_argument("--epochs", type=int, default=16)
    ap.add_argument("--steps-per-epoch", type=int, default=280)
    ap.add_argument("--batch-size", type=int, default=4)
    ap.add_argument("--grad-accum", type=int, default=2)
    ap.add_argument("--eval-batch-size", type=int, default=32, help="Batch size for both adaptive and fixed critics")
    ap.add_argument("--channels", type=int)
    ap.add_argument("--max-eps", type=float)
    ap.add_argument("--tag", help="Unique run name under LAB_DIR/runs")
    group = ap.add_mutually_exclusive_group()
    group.add_argument("--eval-only", action="store_true")
    group.add_argument("--train-only", action="store_true")
    args = ap.parse_args()
    if args.eval_batch_size < 1:
        ap.error("--eval-batch-size must be positive")
    profile = V22 if args.profile == "v22" else V21
    tag = args.tag or f"veilnet_{profile.name}"
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", tag):
        ap.error("Use only letters, digits, hyphens and underscores in a tag, starting with a letter or digit")
    lab = args.lab_dir.resolve()
    run = lab / "runs" / tag
    baseline = args.baseline_dir.resolve() if args.baseline_dir else lab / "weights"
    if not args.eval_only and run.exists():
        ap.error(f"Run already exists at {run}. Use --eval-only or a new --tag.")
    if args.eval_only and (run / "config.json").exists() and (args.max_eps is not None or args.channels is not None):
        ap.error("Export uses the model settings saved in the checkpoint. Omit --channels and --max-eps.")
    eps = profile.eps_u8 if args.max_eps is None else args.max_eps
    if not 0 < eps <= 255 or (args.channels is not None and args.channels < 1):
        ap.error("Expected 0 < max-eps <= 255 and positive model width")
    if profile == V22 and (run.resolve() == baseline or tag.lower() == "veilnet_v21"):
        ap.error("V2.2 needs a separate run from the V2.1 baseline")
    if profile == V22 and not args.train_only:
        for ext in ("param", "bin"):
            path = baseline / f"veilnet_v21.ncnn.{ext}"
            if not path.is_file():
                ap.error(f"Missing {path}. Provide --baseline-dir or use --train-only.")
    model_args = dict(channels=args.channels or 24, max_eps=eps / 255.0, flat_floor=0.85,
                      midtone_floor=0.55, bound_delta=profile == V22)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    if not args.eval_only:
        train(lab, run, profile, model_args, device, args.epochs, args.steps_per_epoch,
              args.batch_size, args.grad_accum, args.eval_batch_size)
    if not args.train_only:
        export_and_eval(lab, run, profile, device, baseline, model_args, args.eval_batch_size)


if __name__ == "__main__":
    main()

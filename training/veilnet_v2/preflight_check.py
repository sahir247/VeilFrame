"""Synthetic pre-flight test for VeilNet V2 fixes + OnePlus 15R clean/legacy PRNU baseline."""
import math
import os
import sys
import numpy as np
import torch
import torch.nn.functional as F

LAB_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, LAB_DIR)

from models import VeilNetV2, SRMBayarNet, TimmForensicCritic, count_params
from jpeg_eot import RealWorldEOT, apply_stage2_opencv, real_jpeg_recompress_np
from prnu_eval import estimate_fingerprint_from_flats, center_crop_pad, compute_multiscale_search_pce, extract_prnu_residual, compute_signed_pce
from train_lab import (
    differentiable_prnu_corr_loss,
    uniform_attack_loss,
    chroma_and_flat_tv_loss,
    DiffSSIM,
    OOD_ONEPLUS15R_DIR,
    OLD_NCNN_DIR,
    load_rgb_u8,
    _run_ncnn_tiled,
)


def main():
    device = torch.device("cuda")
    print("=== 1. Math check: KL(Uniform || p) sign ===")
    nc = 27
    uni_logits = torch.zeros(4, nc, device=device)
    peaked_logits = torch.zeros(4, nc, device=device)
    peaked_logits[:, 0] = 10.0
    feats = F.normalize(torch.randn(4, 16, device=device), dim=-1)
    y = torch.zeros(4, dtype=torch.long, device=device)
    l_uni = uniform_attack_loss(uni_logits, feats, feats, y).item()
    l_pk = uniform_attack_loss(peaked_logits, feats, feats, y).item()
    print(f"  uniform={l_uni:.4f} vs peaked_wrong_or_true={l_pk:.4f} (expect peaked >> uniform)")
    assert l_pk > l_uni + 5.0
    # Peaked on WRONG class (class 1) should also have strictly higher KL than uniform
    peaked_wrong = torch.zeros(4, nc, device=device)
    peaked_wrong[:, 1] = 10.0
    l_wr = uniform_attack_loss(peaked_wrong, feats, feats, y).item()
    print(f"  uniform={l_uni:.4f} vs peaked_wrong={l_wr:.4f} (expect peaked_wrong > uniform)")
    assert l_wr > l_uni + 3.0

    print("\n=== 2. VRAM & AMP stability check (Ensemble A + VeilNetV2, bs=8, 256x256) ===")
    srm = SRMBayarNet(nc).to(device).eval()
    cnxt = TimmForensicCritic("convnext_tiny", nc, pretrained=False).to(device).eval()
    eff = TimmForensicCritic("efficientnet_b0", nc, pretrained=False).to(device).eval()
    for c in (srm, cnxt, eff):
        for p in c.parameters():
            p.requires_grad_(False)
    vn = VeilNetV2(channels=40, max_eps=8.0 / 255.0).to(device)
    eot = RealWorldEOT().to(device)
    ssim_fn = DiffSSIM().to(device)
    x = torch.rand(8, 3, 256, 256, device=device)
    for prec in ("bf16", "fp16"):
        torch.cuda.empty_cache()
        torch.cuda.reset_peak_memory_stats()
        dtype = torch.bfloat16 if prec == "bf16" else torch.float16
        vn.zero_grad(set_to_none=True)
        params = eot.sample_params(x)
        with torch.amp.autocast("cuda", dtype=dtype):
            pur = vn(x)
            x_e = eot.apply(x, params)
            p_e = eot.apply(pur, params)
            l_att = 0.0
            for c in (srm, cnxt, eff):
                with torch.no_grad():
                    _, fo = c(x_e)
                lp, fp = c(p_e)
                l_att = l_att + uniform_attack_loss(lp, fp, fo, y.repeat(2))
        pf = pur.float()
        l_prnu = differentiable_prnu_corr_loss(pf, x)
        l_c, l_tv = chroma_and_flat_tv_loss(pf, x)
        loss = 16 * F.l1_loss(pf, x) + 18 * (1 - ssim_fn(pf, x)) + 10 * l_c + 8 * l_tv + 6 * l_prnu + l_att.float()
        assert torch.isfinite(loss), f"Non-finite loss in {prec}!"
        loss.backward()
        gn = torch.nn.utils.clip_grad_norm_(vn.parameters(), 2.0).item()
        assert math.isfinite(gn) and gn > 0, f"Bad grad norm {gn} in {prec}!"
        print(f"  [{prec.upper()}] loss={loss.item():.4f} l_prnu={l_prnu.item():.4f} grad_norm={gn:.4f} peak_alloc={torch.cuda.max_memory_allocated()/1e9:.2f} GB peak_res={torch.cuda.max_memory_reserved()/1e9:.2f} GB")

    print("\n=== 3. OnePlus 15R (CPH2767) clean vs legacy veilnet_nano vs Stage-2-only baseline ===")
    import ncnn
    op_files = sorted(f for f in os.listdir(OOD_ONEPLUS15R_DIR) if f.lower().endswith(".jpg"))
    print(f"  Found {len(op_files)} real photos: {op_files}")
    op_imgs = [load_rgb_u8(os.path.join(OOD_ONEPLUS15R_DIR, f), apply_exif_orientation=False) for f in op_files]
    print("  Raw image shapes:", [im.shape[:2] for im in op_imgs])
    half = len(op_imgs) // 2
    k_op = estimate_fingerprint_from_flats(op_imgs[:half], crop_hw=(1024, 1024))
    k512 = k_op[256:768, 256:768]
    probes = [center_crop_pad(im, 1024, 1024) for im in op_imgs[half:]]

    old_net = ncnn.Net()
    old_net.opt.use_fp16_packed = True
    old_net.opt.use_fp16_storage = True
    old_net.opt.use_fp16_arithmetic = True
    assert old_net.load_param(os.path.join(OLD_NCNN_DIR, "veilnet_nano.ncnn.param")) == 0
    assert old_net.load_model(os.path.join(OLD_NCNN_DIR, "veilnet_nano.ncnn.bin")) == 0

    for mode in ("clean", "old_stage1", "stage2_only", "old_full_s1s2", "jpg85_only"):
        pces_0, pces_sc, psnrs = [], [], []
        for idx, im in enumerate(probes):
            if mode == "clean":
                proc = im
            elif mode == "old_stage1":
                proc = _run_ncnn_tiled(old_net, im, core=480, halo=16)
            elif mode == "stage2_only":
                proc = apply_stage2_opencv(im, seed=999 + idx)
            elif mode == "old_full_s1s2":
                proc = apply_stage2_opencv(_run_ncnn_tiled(old_net, im, core=480, halo=16), seed=999 + idx)
            else:
                proc = real_jpeg_recompress_np(im, quality=85)
            w = extract_prnu_residual(center_crop_pad(proc, 512, 512))
            pces_0.append(compute_signed_pce(w, k512, aligned_zero_shift=True))
            sc, best_s = compute_multiscale_search_pce(proc, k_op, crop_hw=(512, 512))
            pces_sc.append(sc)
            if mode != "clean":
                mse = float(np.mean(((im.astype(np.float32) - proc.astype(np.float32)) / 255.0) ** 2))
                psnrs.append(10.0 * math.log10(1.0 / max(mse, 1e-12)))
        pstr = f" PSNR={np.mean(psnrs):.2f}dB" if psnrs else ""
        print(f"  {mode:14s}: zero_sPCE={np.mean(pces_0):8.2f} (max={np.max(pces_0):8.2f}) | scaleSearch={np.mean(pces_sc):8.2f} (max={np.max(pces_sc):8.2f}){pstr}")

    print("\nALL PRE-FLIGHT CHECKS PASSED!")


if __name__ == "__main__":
    main()

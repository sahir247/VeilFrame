"""
Independent Wavelet-Wiener PRNU Evaluator (Lukas-Fridrich 2006 / Polimi prnu-python math).

Features:
- 4-level db4 2D DWT BayesShrink/MAP Wiener denoising (exact sensor noise residual W = I - F(I))
- Zero-mean total (ZM) row/column artifact suppression to remove CFA/JPEG periodicities
- Circular FFT cross-correlation signed PCE (sPCE) with 11x11 peak exclusion box
- 6-strip local block max sPCE
- Multi-scale search sPCE (defeats fixed isotropic micro-zoom tricks like isoScale=0.992)
- Multi-device enrollment (Flat/) vs strictly held-out natural probe (test/) ROC/AUC evaluation
"""
import math
import numpy as np
import pywt
import cv2
from scipy.ndimage import uniform_filter
from sklearn.metrics import roc_auc_score, roc_curve


def rgb_to_gray_f32(img_rgb_u8: np.ndarray) -> np.ndarray:
    im = img_rgb_u8.astype(np.float32)
    return 0.299 * im[:, :, 0] + 0.587 * im[:, :, 1] + 0.114 * im[:, :, 2]


def _wiener_adaptive(coeff: np.ndarray, noise_var: float) -> np.ndarray:
    """Minimum local variance Wiener shrinkage across window sizes {3, 5, 7, 9} (Mihcak 1999)."""
    c2 = coeff * coeff
    min_var = None
    for win in (3, 5, 7, 9):
        loc_mean_sq = uniform_filter(c2, size=win, mode="reflect")
        loc_var = np.maximum(0.0, loc_mean_sq - noise_var)
        min_var = loc_var if min_var is None else np.minimum(min_var, loc_var)
    return coeff * (min_var / (min_var + noise_var + 1e-12))


def zero_mean_total(w: np.ndarray) -> np.ndarray:
    """Subtract row and column means (kills linear/periodic CFA & JPEG border artifacts)."""
    w = w - np.mean(w, axis=1, keepdims=True)
    w = w - np.mean(w, axis=0, keepdims=True)
    # Remove even/odd checkerboard mean (Bayer 2x2 residual bias)
    out = w.copy()
    for r in (0, 1):
        for c in (0, 1):
            sub = out[r::2, c::2]
            sub -= np.mean(sub)
            out[r::2, c::2] = sub
    return out


def extract_prnu_residual(img_rgb_u8: np.ndarray, sigma: float = 3.0, levels: int = 4) -> np.ndarray:
    """Extract wavelet-Wiener PRNU noise residual W = I - F(I) from an RGB uint8 image."""
    gray = rgb_to_gray_f32(img_rgb_u8)
    h, w = gray.shape
    noise_var = float(sigma * sigma)
    # Pad to multiple of 2^levels so DWT/IDWT dimensions match exactly.
    mult = 1 << levels
    ph = (mult - (h % mult)) % mult
    pw = (mult - (w % mult)) % mult
    if ph or pw:
        gray_pad = np.pad(gray, ((0, ph), (0, pw)), mode="reflect")
    else:
        gray_pad = gray

    coeffs = pywt.wavedec2(gray_pad, "db4", level=levels)
    denoised = [coeffs[0]]
    for cH, cV, cD in coeffs[1:]:
        denoised.append((
            _wiener_adaptive(cH, noise_var),
            _wiener_adaptive(cV, noise_var),
            _wiener_adaptive(cD, noise_var),
        ))
    rec = pywt.waverec2(denoised, "db4")[:h, :w]
    residual = gray - rec
    return zero_mean_total(residual).astype(np.float32)


def estimate_fingerprint_from_flats(flat_images_rgb: list[np.ndarray], crop_hw: tuple[int, int] = (1024, 1024)) -> np.ndarray:
    """MLE-weighted PRNU reference K_hat = sum(W_i * I_i) / sum(I_i^2) on aligned center crop."""
    ch, cw = crop_hw
    num = np.zeros((ch, cw), dtype=np.float64)
    den = np.zeros((ch, cw), dtype=np.float64)
    for im in flat_images_rgb:
        crop = center_crop_pad(im, ch, cw)
        g = rgb_to_gray_f32(crop).astype(np.float64) / 255.0
        # Exclude saturated highlights/deep shadows where PRNU vanishes.
        w_img = extract_prnu_residual(crop).astype(np.float64)
        mask = ((g > 0.05) & (g < 0.96)).astype(np.float64)
        num += w_img * g * mask
        den += (g * g) * mask
    k = num / (den + 1e-6)
    return zero_mean_total(k).astype(np.float32)


def center_crop_pad(img: np.ndarray, ch: int, cw: int) -> np.ndarray:
    h, w = img.shape[:2]
    if h < ch or w < cw:
        pad_h = max(0, ch - h)
        pad_w = max(0, cw - w)
        img = np.pad(img, ((pad_h // 2, pad_h - pad_h // 2), (pad_w // 2, pad_w - pad_w // 2), (0, 0)), mode="reflect")
        h, w = img.shape[:2]
    y0 = (h - ch) // 2
    x0 = (w - cw) // 2
    return img[y0:y0 + ch, x0:x0 + cw]


def compute_signed_pce(
    w_query: np.ndarray,
    k_ref: np.ndarray,
    exclusion_radius: int = 5,
    aligned_zero_shift: bool = False,
) -> float:
    """
    Exact Goljan-Fridrich / Polimi prnu-python circular FFT cross-correlation signed PCE.

    Uses exact same-shape `(mh, mw)` circular correlation (never inflates PCE by dividing
    zero-padded empty border energy). When `aligned_zero_shift=True`, evaluates the peak at
    `(0, 0)` as required for aligned full-frame / enrollment-matched comparisons.
    """
    wq = w_query.astype(np.float64)
    kr = k_ref.astype(np.float64)
    mh = min(wq.shape[0], kr.shape[0])
    mw = min(wq.shape[1], kr.shape[1])
    wq = wq[:mh, :mw] - np.mean(wq[:mh, :mw])
    kr = kr[:mh, :mw] - np.mean(kr[:mh, :mw])
    nw = float(np.linalg.norm(wq))
    nk = float(np.linalg.norm(kr))
    if nw < 1e-9 or nk < 1e-9:
        return 0.0

    # Same-shape circular cross-correlation matches polimi-ispl/prnu-python exactly.
    fw_q = np.fft.rfft2(wq, s=(mh, mw))
    fk_r = np.fft.rfft2(kr, s=(mh, mw))
    corr = np.fft.irfft2(fw_q * np.conj(fk_r), s=(mh, mw)) / (nw * nk + 1e-12)

    if aligned_zero_shift:
        pr, pc = 0, 0
    else:
        peak_idx = int(np.argmax(np.abs(corr)))
        pr, pc = divmod(peak_idx, mw)
    peak_val = float(corr[pr, pc])

    # Cyclic exclusion box around peak.
    r_idx = np.arange(mh)[:, None]
    c_idx = np.arange(mw)[None, :]
    dr = np.minimum(np.abs(r_idx - pr), mh - np.abs(r_idx - pr))
    dc = np.minimum(np.abs(c_idx - pc), mw - np.abs(c_idx - pc))
    mask = (dr > exclusion_radius) | (dc > exclusion_radius)
    energy = float(np.mean(corr[mask] ** 2))
    if energy <= 1e-18:
        return 0.0
    sign = 1.0 if peak_val >= 0.0 else -1.0
    return sign * (peak_val * peak_val) / energy


def compute_6strip_max_pce(w_query: np.ndarray, k_ref: np.ndarray) -> float:
    """Compute max signed PCE over 6 overlapping horizontal/vertical strips."""
    h, w = w_query.shape
    sh = h // 3
    sw = w // 2
    scores = []
    for ri in range(3):
        for ci in range(2):
            y0, y1 = ri * sh, (ri + 1) * sh
            x0, x1 = ci * sw, (ci + 1) * sw
            scores.append(compute_signed_pce(w_query[y0:y1, x0:x1], k_ref[y0:y1, x0:x1], aligned_zero_shift=True))
    return max(scores) if scores else 0.0


def compute_multiscale_search_pce(
    img_rgb_u8: np.ndarray,
    k_ref: np.ndarray,
    scales=(0.985, 0.990, 0.992, 0.995, 1.000, 1.005, 1.010, 1.015),
    crop_hw=(512, 512),
) -> tuple[float, float]:
    """
    Search over candidate crop/zoom scales to defeat fixed isotropic zoom (e.g. isoScale=0.992).
    Returns (max_abs_pce, best_scale).
    """
    ch, cw = crop_hw
    kh, kw = k_ref.shape
    k_sub = k_ref[(kh - ch) // 2:(kh - ch) // 2 + ch, (kw - cw) // 2:(kw - cw) // 2 + cw]
    best_pce = -1.0
    best_scale = 1.0
    for s in scales:
        if s == 1.0:
            crop = center_crop_pad(img_rgb_u8, ch, cw)
        else:
            ih, iw = img_rgb_u8.shape[:2]
            nh, nw = max(ch + 4, int(round(ih * s))), max(cw + 4, int(round(iw * s)))
            resized = cv2.resize(img_rgb_u8, (nw, nh), interpolation=cv2.INTER_CUBIC)
            crop = center_crop_pad(resized, ch, cw)
        wq = extract_prnu_residual(crop)
        pce = compute_signed_pce(wq, k_sub, aligned_zero_shift=True)
        if pce > best_pce:
            best_pce = pce
            best_scale = s
    return float(best_pce), float(best_scale)


def evaluate_corpus_prnu(
    ref_fps: dict[str, np.ndarray],
    probe_images_by_dev: dict[str, list[np.ndarray]],
    crop_hw: tuple[int, int] = (512, 512),
    run_scale_search: bool = False,
    all_impostors: bool = False,
) -> dict:
    """Evaluate enrolled Flat/ fingerprints against held-out natural probes (ROC/AUC, sPCE, 6-strip)."""
    devs = sorted(ref_fps.keys())
    ch, cw = crop_hw
    # Prepare center-aligned reference crops
    k_crops = {
        d: ref_fps[d][(ref_fps[d].shape[0] - ch) // 2:(ref_fps[d].shape[0] - ch) // 2 + ch,
                      (ref_fps[d].shape[1] - cw) // 2:(ref_fps[d].shape[1] - cw) // 2 + cw]
        for d in devs
    }
    same_scores, diff_scores = [], []
    same_6strip = []
    same_scale = []
    for d in devs:
        for im in probe_images_by_dev.get(d, []):
            crop = center_crop_pad(im, ch, cw)
            wq = extract_prnu_residual(crop)
            k_same = k_crops[d]
            p_same = compute_signed_pce(wq, k_same, aligned_zero_shift=True)
            same_scores.append(p_same)
            same_6strip.append(compute_6strip_max_pce(wq, k_same))
            if run_scale_search:
                p_sc, _ = compute_multiscale_search_pce(im, ref_fps[d], crop_hw=crop_hw)
                same_scale.append(p_sc)
            # Reserve the three-camera shortcut for quick diagnostics.
            others = [od for od in devs if od != d]
            step = max(1, len(others) // 3)
            impostors = others if all_impostors else others[::step][:3]
            for od in impostors:
                diff_scores.append(compute_signed_pce(wq, k_crops[od], aligned_zero_shift=True))

    y_true = [1] * len(same_scores) + [0] * len(diff_scores)
    y_score = same_scores + diff_scores
    auc = float(roc_auc_score(y_true, y_score))
    fpr, tpr, thr = roc_curve(y_true, y_score)
    idx5 = int(np.searchsorted(fpr, 0.05, side="right")) - 1
    tpr_at_5 = float(tpr[max(0, idx5)])
    tpr_pce60 = float(np.mean([s >= 60.0 for s in same_scores]))
    fpr_pce60 = float(np.mean([s >= 60.0 for s in diff_scores]))

    res = {
        "n_same": len(same_scores),
        "n_diff": len(diff_scores),
        "auc": auc,
        "tpr_at_fpr5": tpr_at_5,
        "tpr_pce60": tpr_pce60,
        "fpr_pce60": fpr_pce60,
        "mean_same_spce": float(np.mean(same_scores)),
        "median_same_spce": float(np.median(same_scores)),
        "max_same_spce": float(np.max(same_scores)),
        "mean_diff_spce": float(np.mean(diff_scores)),
        "mean_6strip_max_spce": float(np.mean(same_6strip)),
    }
    if run_scale_search and same_scale:
        res["mean_scale_search_spce"] = float(np.mean(same_scale))
        res["max_scale_search_spce"] = float(np.max(same_scale))
        res["scale_search_hit_pce60"] = float(np.mean([s >= 60.0 for s in same_scale]))
    return res

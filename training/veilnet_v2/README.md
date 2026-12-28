# VeilNet training and evaluation for V2, V2.1 and V2.2

> These V2 experiments predate the [V3.1 deployment and evaluation](../veilnet_v3/README.md). The Android asset basename stayed the same after promotion.

Standalone, reproducible training, benchmarking, PNNX/NCNN FP16 export, and black-box evaluation pipeline for VeilFrame's on-device `VeilNet` purifier (`in0 -> out0`, RGB `[0, 1]`, drop-in compatible with `android/app/src/main/cpp/veilnet_jni.cpp`).

Raw datasets, temporary archive chunks, uint8 patch caches, and `.pth`/`.pt`/`.ncnn.*` binaries are excluded from git via `.gitignore`. Historical V2 and V2.1 reports live in `reports/`. New V2.1 and V2.2 runs stay in the local lab.

## V2.2 candidate and paired comparison

Keep the original V2.1 checkpoint and both NCNN files in the existing lab. Run this command from the repository root with the training environment from section 3. It reuses the original FODB manifest, patch cache and five trained critics.

```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_v21.py --profile v22 --lab-dir scratch\veilnet_v2_lab
```

The default run takes 16 epochs with 280 optimizer steps each. Results go to `scratch/veilnet_v2_lab/runs/veilnet_v22/`. A new training run requires a fresh directory. Use `--tag veilnet_v22_b` for another trial. No command here copies a model into Android assets.

- Add `--train-only` to stop after validation. Add `--eval-only` to the original command to export a selected checkpoint and evaluate it separately. Keep the same profile, lab directory and tag. Export restores the saved architecture and pixel budget.
- The baseline files are `weights/veilnet_v21.ncnn.param` and `weights/veilnet_v21.ncnn.bin` under the lab directory. Use `--baseline-dir` to point at a different folder containing those files. A fresh V2.1 run with the updated trainer puts them in `runs/veilnet_v21/`.
- On a GPU with limited memory, try `--batch-size 2 --grad-accum 4 --eval-batch-size 8`. This keeps eight training patches per optimizer step. It changes the number of patches sharing each random transform and the adaptive critic batch size. Use the same evaluation settings for both candidates. Epoch timings and peak CUDA allocation are recorded in the history.
- Run the offline regression suite with `ml-venv\Scripts\python.exe -m unittest discover -s training\veilnet_v2 -p test_train_v22.py`.

### Training settings

| Setting | V2.1 | V2.2 candidate |
|---|---:|---:|
| Width and parameters | 24, 43,951 | 24, 43,951 |
| Residual scale | 10/255 | 8/255 with a hard per-channel cap |
| Perceptual loss weight | 6.5 | 10 |
| MSE penalty | 4,500 above the batch threshold of 0.000251 | 6,500 per patch above the MSE equivalent of 36.8 dB |
| SSIM loss | 18 × (1 − SSIM) | Same plus 48 × max(0, 0.955 − SSIM) per patch |
| Validation gate | PSNR ≥ 35.8, SSIM ≥ 0.945, LPIPS ≤ 0.11 | PSNR ≥ 36.5, SSIM ≥ 0.950, LPIPS ≤ 0.05 |

These are starting settings for a new experiment. The saved V2.1 validation history has just one qualifying epoch. Its highest SSIM was 0.94524. The V2.2 loss gives extra weight to patches below the target while keeping the same network width. V2.2 includes reflected borders and straight-through 8-bit rounding during training. The shared SSIM implementation now gives identical black patches 1.0. This correction changes new validation scores slightly.

The trainer selects the lowest validation score among eligible epochs. The score uses Ensemble A, simulated JPEG, perceptual error and a single-level db4 proxy. No eligible epoch means no best checkpoint or export. The history still records every completed epoch. The final photo report uses real JPEG, a separate four-level wavelet-Wiener evaluator and scikit-image SSIM. Interpret validation and photo metrics separately.

### How to choose the production candidate

1. Compare `v21_*` and `v22_*` in the **same** `veilnet_v22_final_eval.json`. The paired evaluation uses the same 81 FODB probes, 26 other phones per probe, random transforms and adaptive training indices. Both sides use tiled NCNN FP16 outputs for the adaptive training and test samples. The original historical reports used a different protocol. The paired pass takes extra CPU time.
2. Check `visual_per_device` for exceptions hidden by the mean. Inspect dark scenes, skin tones, gradients, text and fine detail. Review Stage 1 and the full output separately. The geometric remap in Stage 2 affects pixel-aligned metrics. The OpenCV simulation approximates the phone pipeline.
3. Compare full-pipeline scale-search hit rate, TPR at 5% FPR, held-out critics and adaptive accuracy. Keep V2.1 if V2.2's quality gain costs a material regression in these measures. Use a separate set of previously unseen phones and scenes for release confirmation. Repeated tuning on the reported test data would invalidate it as a final check.
4. Verify the exact candidate binary on Android. The longest network path needs a 25-pixel halo around the 480-pixel core. The lab checks odd dimensions, export error and split tiles. Repeat these checks on the phone, confirm the neural pass executed, and measure cold startup, p50/p95 latency, peak memory and sustained performance at native resolution. The existing Android model and halo remain unchanged.

---

## 1. Datasets & Links

### Primary Training & PRNU Evaluation Corpus: FODB (Forchheim Image Database)
- **Archive mirror used (multi-part ZIP, 15.20 GB, 454 x 32 MiB chunks, zero HTTP 429 throttling):**
  - Base URL: `https://huggingface.co/datasets/xenon9/dresden-forchheim-archives/resolve/main/`
  - Files:
    - `https://huggingface.co/datasets/xenon9/dresden-forchheim-archives/resolve/main/forchheim.zip.part_aa`
    - `https://huggingface.co/datasets/xenon9/dresden-forchheim-archives/resolve/main/forchheim.zip.part_ab`
    - `https://huggingface.co/datasets/xenon9/dresden-forchheim-archives/resolve/main/forchheim.zip.part_ac`
    - `https://huggingface.co/datasets/xenon9/dresden-forchheim-archives/resolve/main/forchheim.zip.part_ad`
- **Archive contents verified:** `3,851` native smartphone camera JPEGs (`DXX_Model/DXX_img_orig_YYYY.jpg`, no wasted social-media duplicates inside this archive) across **27 real smartphones**, including duplicate-sensor pairs (`Galaxy A6 #1/#2`, `Huawei P9 lite #1/#2`).
- **Why this mirror was chosen:**
  - Direct FloreView HTTP downloads returned `HTTP Error 429: Too Many Requests` at 12 workers and stalled at ~14 files per 10 minutes even at 2 workers.
  - `https://huggingface.co/datasets/unibuc-cs/PRNU` (`128` 2025 cameras, `1920x1080` RGB PNG, `CC BY-SA 4.0`) was also verified, but consists of indoor camera/webcam frames (`view_1`/`view_2`), so FODB provides much stronger real-world smartphone ISP + PRNU diversity for training and evaluation.
- **Note on dataset licensing:** Verify upstream FODB / HuggingFace mirror terms before redistributing derived datasets or public model artifacts.

### Optional Local Out-of-Distribution (OOD) Visual-Quality Set
- Local directory (override via `VEILNET_OOD_DIR`): `<repo_root>/scratch/real_photos_source/`
- Used in evaluation: `12` real OnePlus 15R (`CPH2767`) JPEGs grouped to the dominant raw shape (`3072x4096`, `6` matched frames: `3` enroll / `3` probes). Because only 3 mixed daylight/night scenes are available, PRNU sits at the noise floor even clean (`1.52`), so this set validates **OOD visual quality only**, not OnePlus 15R PRNU erasure.

### Extracted 27-Smartphone FODB Split (`split_manifest.json`)
Each device reserves the first 16 images by sequence index for PRNU enrollment. The rest are split into 70% training, 15% validation and 15% test images. This separates files. It does not establish scene independence across phones.

Totals: **`27` devices, `3,851` images (`enroll=432`, `train=2,375`, `val=504`, `test=540`).**

| Label | Device Folder | Raw Resolution | Total | Enroll | Train | Val | Test |
|---:|---|---|---:|---:|---:|---:|---:|
| 00 | `D01_Motorola_E3_1` | `3280x2464` | 143 | 16 | 88 | 19 | 20 |
| 01 | `D02_LG_OptimusL50_1` | `2048x1536` | 143 | 16 | 88 | 19 | 20 |
| 02 | `D03_Wiko_Lenny2_1` | `2560x1920` | 143 | 16 | 88 | 19 | 20 |
| 03 | `D04_LG_G3_1` | `4160x3120` | 142 | 16 | 88 | 18 | 20 |
| 04 | `D05_Apple_iPhone6s_1` | `4032x3024` | 143 | 16 | 88 | 19 | 20 |
| 05 | `D06_LG_G6_1` | `4160x3120` | 143 | 16 | 88 | 19 | 20 |
| 06 | `D07_Motorola_Z2Play_1` | `4032x3024` | 143 | 16 | 88 | 19 | 20 |
| 07 | `D08_Motorola_G8Plus_1` | `4000x3000` | 142 | 16 | 88 | 18 | 20 |
| 08 | `D09_Samsung_GalaxyS4mini_1` | `3264x2448` | 143 | 16 | 88 | 19 | 20 |
| 09 | `D10_Samsung_GalaxyJ1_1` | `2592x1944` | 142 | 16 | 88 | 18 | 20 |
| 10 | `D11_Samsung_GalaxyJ3_1` | `3264x2448` | 143 | 16 | 88 | 19 | 20 |
| 11 | `D12_Samsung_GalaxyStar5280_1` | `1600x1200` | 143 | 16 | 88 | 19 | 20 |
| 12 | `D13_Sony_XperiaE5_1` | `4160x3120` | 141 | 16 | 87 | 18 | 20 |
| 13 | `D14_Apple_iPhone3_1` | `2592x1936` | 142 | 16 | 88 | 18 | 20 |
| 14 | `D15_Samsung_GalaxyA6_1` | `4608x3456` | 143 | 16 | 88 | 19 | 20 |
| 15 | `D16_Samsung_GalaxyA6_2` | `4608x3456` | 142 | 16 | 88 | 18 | 20 |
| 16 | `D17_Apple_iPhone7_1` | `4032x3024` | 142 | 16 | 88 | 18 | 20 |
| 17 | `D18_Samsung_GalaxyS4_1` | `4128x3096` | 143 | 16 | 88 | 19 | 20 |
| 18 | `D19_Apple_iPhone8Plus_1` | `4032x3024` | 143 | 16 | 88 | 19 | 20 |
| 19 | `D20_Google_Pixel3_1` | `4032x3024` | 143 | 16 | 88 | 19 | 20 |
| 20 | `D21_Google_Nexus5_1` | `4032x3024` | 143 | 16 | 88 | 19 | 20 |
| 21 | `D22_BQ_AquarisX_1` | `4608x3456` | 143 | 16 | 88 | 19 | 20 |
| 22 | `D23_Huawei_P9lite_1` | `4160x3120` | 143 | 16 | 88 | 19 | 20 |
| 23 | `D24_Huawei_P8lite_1` | `4160x3120` | 142 | 16 | 88 | 18 | 20 |
| 24 | `D25_Huawei_P9lite_2` | `4160x3120` | 143 | 16 | 88 | 19 | 20 |
| 25 | `D26_Huawei_P20lite_1` | `4608x3456` | 142 | 16 | 88 | 18 | 20 |
| 26 | `D27_Google_PixelXL_1` | `4048x3036` | 143 | 16 | 88 | 19 | 20 |

---

## 2. Files in This Folder

| File | Purpose |
|---|---|
| `download_fodb_hf.py` | Multi-worker resumable downloader (6 workers, 32 MiB range chunks) + seekable virtual `ConcatReader` (no duplicate 15.2 GB zip copy on disk) |
| `extract_fodb.py` | Extracts `_img_orig_*.jpg` directly through `ConcatReader`, filters `min(W, H) >= 1024 px` and `>= 50` photos, writes `split_manifest.json`, deletes `fodb_parts/` |
| `sanity_prnu.py` | Verifies clean real-sensor `db4` wavelet-Wiener PRNU baselines per device before training |
| `prewarm_weights.py` | Pre-downloads `convnext_tiny`, `efficientnet_b0`, `resnet50`, `densenet121`, and LPIPS AlexNet weights |
| `models.py` | `VeilNetV2` (`43,951` params, dense 3x3 dilated residuals + fused `LeakyReLU(0.1)` + separable `1x15`/`15x1` pooling), `SRMBayarNet` (`4,345,624` params, 30 fixed SRM kernels + FP32-safe `SafeBayarConv2d`), `TimmForensicCritic` |
| `jpeg_eot.py` | FP32-safe differentiable 4:2:0 8x8 DCT `DiffJpeg420`, `RealWorldEOT.sample_params/apply`, `real_jpeg_recompress_np`, and `apply_stage2_opencv` (mirrors `PrnuSanitizerEngine.kt`) |
| `prnu_eval.py` | Exact 4-level `db4` wavelet-Wiener denoising + `zero_mean_total` + same-shape circular FFT Goljan-Fridrich/Polimi `compute_signed_pce` + `compute_6strip_max_pce` + `compute_multiscale_search_pce` |
| `preflight_check.py` | Verifies `KL(Uniform || p)` loss sign, AMP stability, and OOD baseline |
| `train_lab.py` | Phased CLI (`--phase smoke|cache|critics|bench|train|export|eval|all`): patch cache, 5-critic training, RTX 4050 FP32/FP16/BF16 benchmark + `torch.profiler`, V2 training, PNNX/NCNN export, black-box eval |
| `train_v21.py` | Shared V2.1 and V2.2 trainer, checkpoint selection, FP16 export and paired evaluation |
| `diag_v21.py` | Tile-seam check (`halo=16/24/32` on real photo vs white noise) + classic filter (`Gaussian`, `bilateral`, `NLM`) `db4` PRNU physics test |
| `requirements.txt` | Exact tested Python package versions (`torch 2.11.0+cu128`, `pnnx`, `ncnn`, `timm`, `lpips`, `PyWavelets`) |
| `reports/` | Consolidated JSON metrics, precision benchmark, export parity, and epoch-by-epoch validation histories |

---

## 3. Hardware & Environment Setup

Tested hardware:
- GPU: `NVIDIA GeForce RTX 4050 Laptop GPU` (`6.44 GB` VRAM, Ada Lovelace `cc 8.9`, `BF16=True`)
- RAM: `15.8 GB`
- OS: Windows (PowerShell 5.1), Python `3.12.14`

Install into a dedicated venv (example using `uv`):
```powershell
uv venv ml-venv --python 3.12
uv pip install --python ml-venv\Scripts\python.exe --index-url https://download.pytorch.org/whl/cu128 torch==2.11.0+cu128 torchvision==0.26.0+cu128
uv pip install --python ml-venv\Scripts\python.exe -r training\veilnet_v2\requirements.txt
```

Disk budget peak during FODB download + extraction: ~`31 GB` free recommended (`15.2 GB` chunks + `~15 GB` extracted JPEGs; chunks auto-delete right after manifest creation, leaving `~17 GB` total for dataset + patch cache).

---

## 4. End-to-End Reproduction Process

Run commands from the repository root (`ml-venv\Scripts\python.exe` is shown below):

### Step 1: Smoke Check & Pre-warm Backbone Weights
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase smoke
ml-venv\Scripts\python.exe -u training\veilnet_v2\prewarm_weights.py
```

### Step 2: Download & Extract FODB + Verify Clean PRNU Baseline
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\download_fodb_hf.py
ml-venv\Scripts\python.exe -u training\veilnet_v2\extract_fodb.py
ml-venv\Scripts\python.exe -u training\veilnet_v2\sanity_prnu.py
```
Note: `download_fodb_hf.py`'s built-in extractor checks `/orig/` paths, prints `WARNING: No /orig/ paths matched!`, and intentionally leaves all 454 chunks intact. `extract_fodb.py` then extracts the actual `_img_orig_*.jpg` layout directly via `ConcatReader`, writes `split_manifest.json`, and deletes `fodb_parts/`.

Clean FODB baseline verified by `sanity_prnu.py` (`db4`, `512x512` center, raw sensor orientation without EXIF transpose):
- `AUC = 0.9741`, `TPR@FPR=5% = 91.7%`, `TPR@PCE=60 = 46.3%`, `FPR@PCE=60 = 0.0%`
- `mean_same_sPCE = 539.66`, `median_same_sPCE = 55.06`, `mean_diff_sPCE = -0.04`, `6-strip max = 160.16`
- Duplicate-sensor pairs separated cleanly (`Galaxy A6 #1` `82.39` vs `3.29`, `Galaxy A6 #2` `133.57` vs `2.47`; Huawei `P9lite #1/#2` & `P20lite` showed expected `~19.1-19.9` cross-model ISP correlation vs `22-33` same-sensor).

### Step 3: Build Bounded uint8 Patch Cache (~2.28 GB)
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase cache
```
Creates `patch_cache/{train,val,test}_p256.pt` (`9,500` train / `1,008` val / `1,080` test `256x256` uint8 patches, raw sensor orientation).

### Step 4: Train Separated Forensic Critic Ensembles
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase critics
```
- **Ensemble A (white-box training critics, strictly frozen in `.eval()` during purifier training):** `convnext_tiny`, `efficientnet_b0`, `srm_bayar`.
- **Ensemble B (strictly held-out black-box jury, never used for gradients or checkpoint selection):** `resnet50`, `densenet121`.
- **Critical convergence note:** `convnext_tiny` stalled at `3.1%` (step-0 gradient norms `120-347`) with a uniform `lr=2e-4`; switching to differential learning rates (`backbone=3e-5, fc=1e-3`) fixed it immediately (`87.9%` held-out test).

### Step 5: Precision Benchmark & Memory Optimization
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase bench
```
Two key empirical changes from profiling:
1. **Exact chain-rule decoupled critic backward + 1x EOT:** holding only one critic activation graph in VRAM at a time matched coupled FP32 gradients to `1.106e-09` while cutting peak VRAM from `>5.5 GB` (WDDM RAM spill) down to `1.20 GB` reserved.
2. **Architecture rewrite:** `torch.profiler` showed the initial dilated depthwise-separable `Hardswish` trunk (`47,807` params) spent `107.99 ms` fwd+bwd at `bs=4, 256x256` — `4.6x` slower than `ConvNeXt-Tiny` (`23.43 ms`). Switching to dense 3x3 dilated residuals + fused `LeakyReLU(0.1)` + separable `1x15`/`15x1` pooling (`43,951` params) cut fwd+bwd to **`33.12 ms` (3.26x faster)**.

Precision benchmark (`bs=4`, decoupled 1x EOT + 3 critics, RTX 4050):

| Precision | Median Step | Peak Alloc | Peak Reserved | NaNs |
|---|---:|---:|---:|---:|
| `FP32` | `221.0 ms` | `1.77 GB` | `2.42 GB` | `0` |
| `FP16` | `150.5 ms` | `1.03 GB` | `1.20 GB` | `10/10` |
| `BF16` | `183.8 ms` | `1.03 GB` | `1.20 GB` | `0` |

`BF16` won cleanly (`FP16` produced NaNs on every step; `FP32` used `2x` VRAM and ran slower). Sensitive losses (`DiffSSIM`, `chroma_and_flat_tv_loss`, `uniform_attack_loss`, `DiffJpeg420`, `SafeBayarConv2d`, `Db4FlatPrnuLoss`, `LPIPS`) always compute in FP32.

### Step 6: Train, Export, and Evaluate V2 (Baseline)
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase train --prec bf16 --epochs 20 --batch-size 4 --grad-accum 2 --steps-per-epoch 280 --channels 24 --max-eps 8.0 --tag veilnet_v2
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase export --channels 24 --max-eps 8.0 --tag veilnet_v2
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_lab.py --phase eval --channels 24 --max-eps 8.0 --tag veilnet_v2
```
What V2 revealed:
- Strong attribution drop (`DenseNet121` unseen black-box `50.5% -> 16.9%`, `ResNet50` `49.3% -> 26.8%`, `v2_full_s1s2` `AUC=0.4893`).
- Two weaknesses: pure Stage-1 `db4` PRNU stayed high (`537.77 -> 402.42`, `-25%`), and `LPIPS` rose to `0.1614` (`0.1867` on OnePlus 15R) vs legacy `0.0619`.

### Step 7: Physics & Tile-Seam Diagnostic (`diag_v21.py`)
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\diag_v21.py
```
Key findings:
- **Tile seams:** on a real iPhone 6s `1024x1024` crop (`core=480`), `halo=16` interior/seam max diff at `x/y=480, 960` is `1.00/255`; `halo=24` is `0.00/255`. (The `15/255` diff in `veilnet_v2_export_parity.json` occurred solely at the outer `halo=0` image border.)
- **PRNU physics (5 strongest phones, clean `mean_sPCE = 2,600.32`):**
  - `v2_stage1` (`37.06 dB`): `1,924.04` (`-26%`)
  - `bilateral d=7 sc=25 ss=2.5` (`41.18 dB`): `867.64` (`-67%`)
  - `NLM h=5` (`37.34 dB`): `301.73` (`-88.4%`)
  - Insight: V2's full-image `ZNCC^2` wasted gradients moving edges instead of suppressing flat-region sensor noise.

### Step 8: Train, Export, and Evaluate VeilNet V2.1
```powershell
ml-venv\Scripts\python.exe -u training\veilnet_v2\train_v21.py --epochs 16 --steps-per-epoch 280 --channels 24 --max-eps 10.0 --tag veilnet_v21
```
Key upgrades over V2:
- Added a differentiable 1-level Daubechies-4 (`db4`) proxy loss (`Db4FlatPrnuLoss`: flat-masked `ZNCC^2` + flat residual energy ratio + flat 2x2 Bayer phase).
- Added frozen AlexNet `LPIPS` perceptual loss (`6.5x`).
- Relaxed gating floors (`flat_floor=0.85`, `midtone_floor=0.55`, `max_eps=10/255`).
- Checkpointing strictly on held-out `val/` under `PSNR >= 35.8 dB`, `SSIM >= 0.945`, `LPIPS <= 0.11`.

---

## 5. Key Flaws Avoided vs Legacy Training
- Real differentiable PRNU / `db4` flat-region loss instead of relying solely on fixed `isoScale=0.992` to hide 6-strip PCE.
- Strict `val/` checkpoint selection (never selecting on `train_loader`).
- Fixed `KL(Uniform || p)` sign (`-mean(log p_i) - log(C)` minimized, not negated).
- Numerically safe `SafeBayarConv2d` (`softplus` + FP32 L1 normalization) and all critic BatchNorm layers frozen in `.eval()` during purifier optimization.
- Exact same-shape circular FFT Goljan-Fridrich/Polimi PCE (avoids zero-padded border energy inflation) plus multi-scale zoom search (`0.985..1.015`).
- Separate training and evaluation critics, enrollment images and test files.
- Critic evaluation runs on the actual exported **NCNN FP16** binary rather than PyTorch weights alone.

---

## 6. Historical results (`reports/veilnet_v21_final_eval.json`)

### Export Parity (`VeilNet V2.1`, `43,951` params, `5,368 B` `.param` + `88,588 B` `.bin`)
- `512x512`: `max_err=0.00007`, `mean_err=0.000002`, `PSNR=107.71 dB`
- `277x319`: `max_err=0.00008`, `mean_err=0.000002`, `PSNR=107.72 dB`

### Independent `db4` Wavelet-Wiener PRNU (`27` phones, `enroll/` vs held-out `test/`)
| Mode | AUC | TPR@5% | mean sPCE | 6-strip max | scaleSearch sPCE | hit@PCE>=60 |
|---|---:|---:|---:|---:|---:|---:|
| `clean` | 0.9732 | 92.6% | 537.77 | 160.47 | 538.05 | 43.2% |
| `old_stage1` (legacy) | 0.9734 | 92.6% | 527.96 | 156.63 | 528.22 | 43.2% |
| `v2_stage1` | 0.9662 | 87.7% | 402.42 | 111.04 | 402.61 | 39.5% |
| `v21_stage1` (pure neural) | 0.9178 | 79.0% | 49.09 | 20.49 | 49.86 | 9.9% |
| `v21_stage1_jpg85` | 0.8897 | 67.9% | 34.00 | 15.40 | 34.98 | 12.3% |
| `stage2_only` | 0.5410 | 12.3% | 1.87 | 5.84 | 56.97 | 13.6% |
| `old_full_s1s2` (legacy) | 0.5483 | 11.1% | 1.87 | 6.09 | 57.04 | 13.6% |
| `v21_full_s1s2` | 0.5656 | 13.6% | 1.73 | 4.72 | 17.56 | 7.4% |

### Visual Quality (`512x512` held-out crops)

**Sampling limitation.** The original V2.1 evaluator stopped collecting visual metrics after 27 probes. With three consecutive images per phone, this covered the first nine phones. The original PRNU loop continued across all 27. Use the new paired report for model selection.

| Dataset / Mode | PSNR | SSIM | dE00 | LPIPS (lower=better) |
|---|---:|---:|---:|---:|
| FODB `old_stage1` | 40.33 dB | 0.9793 | 2.85 | 0.0619 |
| FODB `v2_stage1` | 36.96 dB | 0.9484 | 2.94 | 0.1614 |
| FODB `v21_stage1` | 37.48 dB | 0.9533 | 1.66 | 0.0413 |
| FODB `v21_stage1_jpg85` | 36.18 dB | 0.9426 | 1.58 | 0.0512 |
| OnePlus 15R `old_stage1` | 45.72 dB | 0.9901 | 1.61 | 0.0267 |
| OnePlus 15R `v21_stage1` | 41.72 dB | 0.9728 | 0.95 | 0.0261 |

### Deep Forensic Critics & Adaptive Attacker (`27` phones, random chance = `3.7%`, NCNN FP16)
| Critic | Group | Clean | `old_stage1` | `old_full_s1s2` | `v21_stage1` | `v21_stage1_jpg85` | `v21_full_s1s2` |
|---|---|---:|---:|---:|---:|---:|---:|
| `srm_bayar` | A (train) | 80.2% | 64.1% | 11.9% | 18.5% | 5.1% | 5.6% |
| `convnext_tiny` | A (train) | 87.9% | 42.2% | 37.7% | 20.7% | 18.5% | 17.2% |
| `efficientnet_b0` | A (train) | 84.4% | 55.3% | 41.1% | 18.2% | 21.7% | 21.1% |
| `resnet50` | B (held-out) | 78.9% | 65.7% | 49.3% | 30.6% | 20.6% | 20.6% |
| `densenet121` | B (held-out) | 77.4% | 69.4% | 50.5% | 24.1% | 22.5% | 24.6% |
| Adaptive `SRMBayarNet` (8 ep) | Fresh | 80.2% | - | - | 19.5% | 15.8% | 13.9% |

---

## 7. Honest Limitations & Evidence Levels
- `CODE VERIFIED` / `SOURCE VERIFIED`: Android `veilnet_jni.cpp` contract (`in0 -> out0`, RGB `[0, 1]`, FP16, `halo <= 64`) matches exported `veilnet_v21.ncnn.{param,bin}`.
- `UNIT TEST VERIFIED`: Trained PyTorch vs NCNN FP16 numeric parity (`107.71 dB` at `512x512`, `107.72 dB` at `277x319`), gradient equivalence of decoupled critic backward (`1.106e-09`), and KL sign check.
- **Selected checkpoint:** `veilnet_v21_best.pth` is **Epoch 01** (strictly chosen on `val` under `PSNR >= 35.8 dB, SSIM >= 0.945, LPIPS <= 0.11`; later epochs pushed raw Ensemble A down to `7.3%` and `db4_flat ZNCC^2` to `0.202`, but dipped to `PSNR=35.13 dB / SSIM=0.9190 / LPIPS=0.1023`).
- **Pure Stage-1 PRNU ranking:** `v21_stage1` alone drops `mean_sPCE` by `90.9%` (`537.77 -> 49.09`), yet relative ranking AUC remains `0.9178`; pairing with Stage 2 drops AUC to `0.5656` (`mean_sPCE=1.73`, `scaleSearch=17.56`).
- **Adaptive attacker:** a fresh 8-epoch `SRMBayarNet` trained directly on purified outputs still achieves `13.9%` on `v21_full_s1s2` (vs `3.7%` random chance).
- **OnePlus 15R (`CPH2767`) PRNU:** 3-shot mixed-lighting enrollment stays at the noise floor even clean (`1.52`), so it validates OOD visual quality only.
- **V2.1 device coverage.** This run did not measure hardware Vulkan or CPU timing on CPH2767. For later hardware results see [the V3.1 evaluation](../veilnet_v3/README.md).

### Local Trained Artifact Locations (Untracked)
- `scratch/veilnet_v2_lab/weights/veilnet_v21.ncnn.param` (`5,368 B`)
- `scratch/veilnet_v2_lab/weights/veilnet_v21.ncnn.bin` (`88,588 B`)
- `scratch/veilnet_v2_lab/weights/veilnet_v21_best.pth` (`185,537 B`)

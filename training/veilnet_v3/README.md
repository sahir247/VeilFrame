# VeilNet V3 / V3.1 Modern Smartphone PRNU Training and Evaluation

Standalone, reproducible pipeline for training, benchmarking, exporting, and evaluating VeilFrame's on-device `VeilNet` purifier (`in0 -> out0`, RGB `[0, 1]`, drop-in compatible with `android/app/src/main/cpp/veilnet_jni.cpp`).

Raw datasets, patch caches, checkpoints, and `.ncnn.{param,bin}` binaries are excluded from git via `.gitignore`. Promoted Android model binary lives in `android/app/src/main/assets/models/veilnet/veilnet_nano.ncnn.{param,bin}`. Verified JSON reports live in `reports/`.

## 1. Datasets and Links (2019-2026 Modern Corpus, 40 Devices)

All three sources download directly over HTTPS without browser login. Verified split: `enroll=627`, `train=933`, `val=206`, `test=217` (`40` sensors; zero pre-2018 phones).

1. **Samsung NUAs 2026 (`S26_2026`, ACM IH&MMSec '26, ~3.0 GB zip):**
   - Google Drive file ID: `1RSNFRcLuH4kt2DVFniTvl_HfPZnTbrOl`
   - Contains Galaxy S24 #1 (shot 2026-01-15), S24 #2 (2026-01-05), A56 5G (2025-08), A54 5G (2025-07), S10 wide/tele (2025-06/07).
   - Reference paper: Vazquez-Padin, Perez-Gonzalez, Martin-Del-Rio, *"Diagonal Artifacts in Samsung Images: PRNU Challenges and Solutions"*, `https://arxiv.org/abs/2510.09509` (Oct 2025).
2. **Zenodo 18136670 (`Z26_2026`, Feb 2026):**
   - Base URL: `https://zenodo.org/api/records/18136670/files/device_00X.zip/content`
   - Kept modern phones only after EXIF screening: `Honor 200` (`ELP-AN00`), `Honor V20` (`PCT-AL10` x2), `Xiaomi M2007J17C` x2 (shot Aug 2025). Excluded and deleted pre-2016/DSLR archives (`device_002`, `005`, `006`, `007`, `009`).
3. **PRNU-Bench 2025 (`PB25`, Sept 2025, `CC BY-SA 4.0`):**
   - Mirror: `https://huggingface.co/datasets/unibuc-cs/PRNU`
   - `29` complete `1920x1080` RGB PNG cameras sampled evenly across the dataset roster.

Zero-shot cross-era evaluation also uses the untouched FODB 27-smartphone corpus from `training/veilnet_v2/` (`scratch/veilnet_v2_lab/dataset/split_manifest.json`).

## 2. Winning Architecture and Pipeline (`v31_ep09` + `s2_smooth_12_r32`)

- **Model (`VeilNetV2`):** `channels=32`, `77,031` params, `max_eps=8/255` with hard `bound_delta=True`, `flat_floor=0.85`, `midtone_floor=0.55`, exported FP16 NCNN (`5,461 B` param, `154,956 B` bin, `40.48G` FLOPS @ `512x512`).
- **Stage 2 (`s2_smooth_12_r32`, implemented in `PrnuSanitizerEngine.kt`):**
  - Asymmetric fractional scale `sx != sy` with proportional corner-bounds guard (preserves asymmetry and avoids border reflections).
  - Mild random rotation (`+/-0.30 deg` in Stealth) and smooth optical radial distortion `k1` (`+/- [0.012, 0.024]`).
  - Resolution-invariant `12x12` bicubic control grid with hard displacement-gradient cap (`strainCap = 0.045`), `10x` lower curvature than the legacy `w/16` grid (`0.0012` vs `0.0122`).
  - Existing `3x3` color twist (`eps = 0.0012`), `Cr/Cb` `3x3` `sigma=0.65` smoothing, subtle luminance S-curve, and randomized IJG JPEG re-encode.
  - Rejected after ablation/visual inspection: `div=6` high-frequency elastic jitter (visibly wavy text), FFT periodic-peak notch (`0.96%` bins damped, no-op on broadband Samsung NUAs), and flat-gated luma denoise (worsened aligned LPIPS).
- **V3.1 training upgrades over V3:**
  - `ModernStage2EOT`: differentiable emulation of smooth Stage 2 (`p=0.65`: asymmetric scale, rotation, radial `k1`, chroma blur, S-curve, color twist, DiffJPEG `Q=76-93`).
  - `DctSpectralCritic` (`922,696` params, `43.0%` held-out test accuracy across 40 devices, `17.2x` random): added to Ensemble A alongside `SRMBayarNet`, `ConvNeXt-Tiny`, and `EfficientNet-B0`. Held-out black-box Ensemble B: `ResNet50` and `DenseNet121`.
  - Multi-epoch Pareto checkpointing (`Ep 1, 3, 6, 9, 12`) plus `8x` amplified difference visual inspection. Selected **`v31_ep09`** (`p512 = 102.75 dB` FP16 NCNN parity, `halo=25` x86 `max_u8 = 0`, neutral grayscale residual tint).

## 3. Scripts and Commands

Copy or run from the repository root with your CUDA Python environment (`training/veilnet_v2/requirements.txt`, `scratch/modern_prnu_lab/` holds local downloads and weights):

```powershell
# 1. Download and build balanced 40-device modern corpus
ml-venv\Scripts\python.exe -u training\veilnet_v3\download_modern_corpus.py
ml-venv\Scripts\python.exe -u training\veilnet_v3\build_modern_corpus.py

# 2. Build patch cache and train 5 base critics + DctSpectralCritic
ml-venv\Scripts\python.exe -u training\veilnet_v3\train_v3_modern.py --phase cache
ml-venv\Scripts\python.exe -u training\veilnet_v3\train_v3_modern.py --phase critics
ml-venv\Scripts\python.exe -u training\veilnet_v3\train_v31_modern.py --phase dct_critic

# 3. Train V3.1 (12 ep, ~35 min on RTX 4050 BF16, ~1.3 GB VRAM)
ml-venv\Scripts\python.exe -u training\veilnet_v3\train_v31_modern.py --phase train --epochs 12

# 4. Stage-2 benchmarks, GPU-first low-RAM Pareto screen, and exact pywt verification
ml-venv\Scripts\python.exe -u training\veilnet_v3\bench_stage2_upgrades.py
ml-venv\Scripts\python.exe -u training\veilnet_v3\bench_stage2_smooth.py
ml-venv\Scripts\python.exe -u training\veilnet_v3\eval_pareto_gpu.py
ml-venv\Scripts\python.exe -u training\veilnet_v3\final_verify_v31_ep09.py
```

Note: `eval_pareto_gpu.py`'s CUDA `db4` PRNU approximation failed its own sanity check against `pywt` (`1139.6` vs `4.6` on clean Samsung #0), so only its exact visual metrics and 6-critic columns were used; all PRNU results below come from `final_verify_v31_ep09.py` using exact `pywt` `prnu_eval.py` math.

## 4. Verified Results (`reports/final_verify_v31_ep09.json`, `s2_smooth_12_r32`)

| Metric | `v3_ep01 + s2_smooth` | `v31_ep09 + s2_smooth` |
|---|---:|---:|
| Samsung 2026 (`6` sensors, `18` probes) `s512` / `wsc` / `1k` | `1.65` / `56.6 (38.9%)` / `30.1 (0.0%)` | `1.82` / `36.4 (11.1%)` / `29.0 (0.0%)` (NCNN FP16) |
| Modern All 40 (`120` probes) `AUC` / `s512` / `wsc` / `1k` | `0.5536` / `0.55` / `35.6 (5.8%)` / `32.4 (0.0%)` | `0.5492` / `0.20` / `32.6 (1.7%)` / `32.2 (0.0%)` |
| FODB 27 Zero-Shot (`81` probes) `AUC` / `s512` / `wsc` / `1k` | `0.5232` / `0.44` / `33.0 (1.2%)` / `32.7 (0.0%)` | `0.5117` / `0.03` / `31.5 (0.0%)` / `33.1 (0.0%)` |
| Adaptive `SRMBayarNet` (`800` patches, 8 ep, random `2.5%`) | `18.49%` | `12.84%` |
| Modern 6 Fixed Critics (`SRM` / `CNX` / `EFF` / `RN50` / `DN121` / `DCT`) | `11.5 / 20.9 / 22.3 / 24.0 / 25.3 / 12.5` | `7.4 / 16.8 / 16.8 / 16.3 / 18.2 / 6.2` |

## 5. Physical Hardware Verification (`CPH2767`, Android 17)

- **Tile-seam verification (`517x503`, `halo=32`):**
  - ARM64 CPU FP16 sweep: `halo=25 -> maxDelta=5 (gt1=14)`, `halo=26 -> 3 (gt1=17)`, `halo=28 -> 1 (gt1=0, diffPx=160)`, `halo=32 -> 1 (gt1=0, diffPx=67/260051)`.
  - Vulkan FP16 (`halo=32`): `maxDelta=0`, `diffPx=0/260051`, `gt1Px=0`.
- **CPU vs Vulkan parity (`halo=32`):**
  - Real `1024x1024` portrait photo (`test_portrait.jpg`): `meanDelta=0.0423/255`, `maxDelta=4`, `gt1Px=22/1048576` (`0.0021%`).
  - Synthetic `512x512` random noise (worst case): `CPU=457.4 ms`, `Vulkan=261.1 ms` (`1.75x` faster), `meanDelta=0.1977/255`, `maxDelta=7`, `gt1Px=1690/262144` (`0.64%`).
- **`12 MP` (`3072x4096`) latency and production default:**
  - `vk_core480`: `9,788.2 ms` (warm; `21,598.5 ms` cold-order run)
  - `vk_core960`: `9,384.5 ms`
  - `vk_core1024`: **`9,100.4 ms`** (`cpu_core1024`: `12,195.0 ms`; prior `cpu_core480`: `15,829.0 ms`).
  - Production default updated to **`useGpu = true`, `coreSize = 1024`, `halo = 32`** with automatic one-shot CPU fallback (`coreSize <= 480`) in `VeilNetNanoNative.purifyResult` if Vulkan execution fails on a driver.
- **Multi-shot `CPH2767` real camera PRNU (`reports/cph2767_multishot_prnu.json`, temp photos deleted):**
  - `12` smoothest `(3072x4096)` main-sensor enrollment shots (split-half consistency `sPCE = 44.87`, real handheld/natural photos rather than tripod flat-walls) vs `9` strictly held-out probes and `3` modern impostors:
    - `clean`: `AUC=0.7572`, `s512=24.99 (max=121.48, hit60=22.2%)`, `wsc=46.73 (22.2%)`, `1k=169.25 (44.4%)`
    - `stage2_only`: `s512=1.65 (0.0%)`, `wsc=30.88 (0.0%)`, `1k=33.41 (0.0%)`
    - `v31_stage1` (neural alone): `AUC=0.3663`, `s512=-1.70 (0.0%)`, `wsc=30.83 (0.0%)`, `1k=32.49 (0.0%)`
    - `v31_full_s1s2`: `s512=0.54 (max=2.08, 0.0%)`, `wsc=30.63 (0.0%)`, `1k=31.18 (0.0%)`

## 6. Remaining Limitations

- Deep forensic critics (`16.3-18.2%` vs `2.5%` random), adaptive `SRMBayarNet` (`12.84%`), and Samsung wide-scale search (`36.4`, `11.1% hit >= 60`) remain above random chance because low/mid-frequency ISP rendering cues are entangled with visual appearance.
- Sanitization-detection traces (noise residual shifts, resampling, double-JPEG) remain possible even when camera attribution fails.
- The `CPH2767` multi-shot check used real handheld/natural shots (`split-half sPCE = 44.87`, `n_probes = 9`) rather than dedicated bright flat-wall/sky captures; stronger tripod flat-wall enrollment could reveal weaker surviving residuals.

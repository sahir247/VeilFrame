# Downloads, Models & Build Guide

Package matrix, live-verified optional model downloads, and build/test commands for VeilFrame.

---

## Release Downloads

Get signed packages from [GitHub Releases](https://github.com/sahir247/VeilFrame/releases). Check the tag before selecting an installer:

- **Android source in this branch:** **2.3.2 (`232`)** — requires **Android 13 (API 33+)** on ARM64-v8a.
- **Earlier desktop/Python packages:** [Version 2.3.1](https://github.com/sahir247/VeilFrame/releases/tag/v2.3.1) holds the last published desktop installers, wheel, and the older API 26+ Android APK (`VeilFrame-android-arm64.apk`).

| Platform | Package / Asset | Target | Notes |
|---|---|---|---|
| **Android** | `VeilFrame-android-arm64-v8a.apk` | ARM64-v8a (Android 13+ / API 33+) | Expected 2.3.2 asset after signed release CI |
| **Windows** | `VeilFrame-windows-x86_64.exe` | x86_64 (Windows 10/11) | Published in `v2.3.1` |
| **Linux (deb)** | `VeilFrame-linux-x86_64.deb` | x86_64 (`glibc 2.31+`) | Published in `v2.3.1` |
| **Linux (portable)** | `VeilFrame-linux-x86_64.tar.gz` | x86_64 | Published in `v2.3.1` |
| **macOS (DMG)** | `VeilFrame-macos-arm64.dmg` | Apple Silicon (M1–M4) | Published in `v2.3.1` |
| **macOS (portable)** | `VeilFrame-macos-arm64.tar.gz` | Apple Silicon (M1–M4) | Published in `v2.3.1` |
| **Python** | `veilframe-2.3.1-py3-none-any.whl` | Universal (`pip install`) | Published in `v2.3.1` |

```bash
# Install last published Python package (desktop/CLI builds are paused)
pip install veilframe-2.3.1-py3-none-any.whl

# Or install from source
git clone https://github.com/sahir247/VeilFrame.git
cd VeilFrame
pip install -e .
```

---

## Optional Model Downloads (verified live `2026-12-29`)

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'secondaryColor': '#111115', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    App["VeilFrame App"] --> Bundled["Bundled in APK\n(Offline immediately)"]
    App --> Remote["On-Demand Manager\n(SHA-256 verified)"]
    Remote --> GH["GitHub Releases\n(ocria-models-v1.5.2)"]
    Remote --> HF["Hugging Face / Raw GitHub\n(Primary & Fallback)"]
    style Bundled fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
```

| Model Family | Delivery | Live Verification Status |
|---|---|---|
| **U^2-Net-P, `fairscan-segmentation-model.tflite`, `Deblurring_0209_BCHW.tflite`** | Bundled in APK | Available offline with zero download |
| **OCRia-nano v1.5.2** (5 packs, 17 artifacts) | [`ocria-models-v1.5.2`](https://github.com/sahir247/VeilFrame/releases/tag/ocria-models-v1.5.2) + pinned Hugging Face fallback | All `17/17` GitHub Release assets match expected byte sizes & SHA-256 digests; `15/15` HF fallbacks return `HTTP 200` (`DOC_INTELLIGENCE` is GitHub Release only). ML Kit remains the default OCR backend. |
| **ColorOS Lift & Shift** (`image_matting_mobile.tflite`) | Pinned raw GitHub primary + release fallback | Primary returns `HTTP 200` (`8,409,160 B`). Fallback `v2.3.1` URL returns **`HTTP 404`** (not uploaded in `v2.3.1`; release CI attaches it for future `v2.3.2` publication). |
| **MODNet** (`modnet.ncnn.bin`/`.param`) | Pinned raw GitHub primary + release fallback | Primary URLs return `HTTP 200` (`12,959,008 B` / `21,166 B`). Fallback `v2.3.1` URLs return **`HTTP 404`** (release CI attaches them for future `v2.3.2` publication). |
| **RIFE v4** (4 packs + fallback) | On-demand GitHub raw | All `28/28` checked URLs return `HTTP 200` (minor LF vs Windows CRLF byte difference on `flownet.param`) |
| **Real-ESRGAN / Upscale NCNN** | Hugging Face (`edgetools/realesrgan`, `tumuyan2/realsr-models`) | All `30/30` checked URLs return `HTTP 200` |

See [AI Upscale Model Catalog](AI_UPSCALE_MODEL_CATALOG.md) and [OCRia Licensing Architecture](OCRIA_LICENSING_ARCHITECTURE.md) for pack specifics.

---

## Building & Verification

### Android
```powershell
# Build debug APK
.\gradlew.bat assembleDebug

# Run unit tests
.\gradlew.bat :app:testDebugUnitTest
```

### Python Desktop & CLI
```bash
# Run Python tests
pytest

# Lint & type-check
ruff check .
mypy veilframe
```

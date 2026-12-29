<p align="center">
  <img src="docs/images/veilframe_hero.svg" width="100%" alt="VeilFrame — Media, documents & privacy — entirely on your device." />
</p>

<p align="center">
  <a href="https://github.com/sahir247/VeilFrame/releases"><img src="https://img.shields.io/badge/Android%20source-2.3.2-FF5520?style=flat-square&labelColor=18181B" alt="Android source version 2.3.2" /></a>
  <a href="https://github.com/sahir247/VeilFrame"><img src="https://img.shields.io/badge/platform-Android%2013%2B%20%7C%20Desktop%20%7C%20CLI-27272A?style=flat-square&labelColor=18181B" alt="Platform Support" /></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/kotlin-API%2037-27272A?style=flat-square&labelColor=18181B" alt="Kotlin Android SDK 37" /></a>
  <a href="https://python.org/"><img src="https://img.shields.io/badge/python-3.11%2B-27272A?style=flat-square&labelColor=18181B" alt="Python 3.11+" /></a>
  <a href="https://github.com/Tencent/ncnn"><img src="https://img.shields.io/badge/inference-NCNN%20%C2%B7%20Vulkan%20%C2%B7%20LiteRT-27272A?style=flat-square&labelColor=18181B" alt="Tencent NCNN, Vulkan, LiteRT" /></a>
  <a href="https://ed25519.cr.yp.to/"><img src="https://img.shields.io/badge/updates-Ed25519%20Signed-27272A?style=flat-square&labelColor=18181B" alt="Ed25519 Signed Updates" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-FF5520?style=flat-square&labelColor=18181B" alt="GPL-3.0 License" /></a>
</p>

<p align="center">
  <b>Offline-first media editing, document tooling, on-device AI, and privacy utilities — in one workspace.</b><br />
  Android source targets <b>2.3.2</b> (API 33+ / ARM64-v8a). See <a href="RELEASE_NOTES.md">RELEASE_NOTES.md</a> for release details.
</p>

> [!IMPORTANT]
> **Offline-first, honestly scoped.** Android media processing runs on the device. Updates and optional model downloads use the network. HTML opens offline by default — only allow Internet for trusted files. Local processing cannot guarantee anonymity or perfect visual fidelity.

---

## What's Inside

| Domain | Highlights | Deep Dive |
|---|---|---|
| **AI & Vision** | Real-ESRGAN super-resolution (NCNN + Vulkan), RIFE v4 60 FPS Motion Lab, Background Remover & ColorOS Lift & Shift, QR Studio (12 styles + animated verification) | [Android Workspaces](docs/guides/ANDROID_WORKSPACES.md) |
| **Media Studios** | Video Studio (FFmpegKit 8.1.9, Pro `libvidstab` EIS, AI Auto-Reframe, PII tracking, range Audio Extractor & Multi-Track Mixer), Image Studio & Lanczos-3 compressor | [Android Workspaces](docs/guides/ANDROID_WORKSPACES.md) |
| **Documents** | 24-tool PDF Studio (Merge/Split, AES-128/256 Lock, Print Studio, Office & HTML to PDF, Bézier Signatures), Document Scanner, Offline Markdown Studio | [Android Workspaces](docs/guides/ANDROID_WORKSPACES.md) |
| **Privacy & Quality** | Video Privacy Sanitizer, Image Privacy Compiler (5 normative contracts), Image Quality Forensics, independent `QualityGate` | [Privacy & Architecture](docs/guides/PRIVACY_AND_ARCHITECTURE.md) |
| **Desktop & CLI** | PySide6/Qt GUI, `veilframe` CLI, Folder Forensics & 3-stage duplicate finder, `.aibundle` v1 LLM context bundler | [Desktop & CLI](docs/guides/DESKTOP_AND_CLI.md) |

---

## Architecture at a Glance

> **Providers measure. VeilFrame decides.** Engines never grade their own output — pass/fail verdicts belong exclusively to the independent **QualityGate**.

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'secondaryColor': '#111115', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    IN["Local Media\n& Documents"] --> ENG["On-Device Engines\nNCNN · Vulkan · OpenCV\nLiteRT · FFmpegKit · PDFBox"]
    ENG --> QG{"QualityGate\nContracts & Metrics"}
    QG -->|Pass| OUT["Verified Output"]
    QG -->|Fail| REJ["Rollback & Report"]

    style QG fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
    style OUT fill:#18181B,stroke:#FF5520,stroke-width:1.25px,color:#F4F4F5
```

Full pipeline diagram, forensic policy presets (`5%`, `10%`, `Privacy Clean`), and manifest schema live in [Privacy & Architecture](docs/guides/PRIVACY_AND_ARCHITECTURE.md).

---

## Downloads & Models

Get signed packages from [GitHub Releases](https://github.com/sahir247/VeilFrame/releases). Check the tag before downloading:

- **Android (2.3.2 source):** `VeilFrame-android-arm64-v8a.apk` — Android 13+ (API 33+, ARM64) after signed release CI.
- **Desktop & Python (last published `v2.3.1`):** Windows `.exe`, Linux `.deb`/`.tar.gz`, macOS `.dmg`/`.tar.gz`, and `veilframe-2.3.1-py3-none-any.whl`.
- **Optional models:** `U^2-Net-P`, `fairscan-segmentation-model.tflite`, and `Deblurring_0209_BCHW.tflite` ship in the APK. OCRia `v1.5.2` (`17/17` GitHub Release assets + `15/15` HF fallbacks), RIFE v4, and Upscale models are live; Lift & Shift and MODNet primary URLs are live while their `v2.3.1` fallback URLs return `HTTP 404` until `v2.3.2` publishes.

See the full package matrix and live verification table in [Downloads, Models & Build Guide](docs/guides/MODELS_AND_DOWNLOADS.md).

---

## Quick Start

```powershell
# Android — build & run unit tests
.\gradlew.bat assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

```bash
# Python / Desktop / CLI — install & launch
pip install -e .
veilframe doctor
veilframe gui
```

---

## Documentation Hub

| Guide | What You'll Find |
|---|---|
| [Android Workspaces](docs/guides/ANDROID_WORKSPACES.md) | All 17 routes, 24 PDF tools, HTML viewer guide, QR styles, Audio Extractor/Mixer, 6 launcher icons |
| [Downloads, Models & Build](docs/guides/MODELS_AND_DOWNLOADS.md) | Release asset table, live-verified model URLs, build/test commands |
| [Desktop GUI & CLI](docs/guides/DESKTOP_AND_CLI.md) | PySide6 GUI, complete CLI reference, Folder Forensics, `.aibundle` v1, Markdown Studio |
| [Privacy & Architecture](docs/guides/PRIVACY_AND_ARCHITECTURE.md) | Sovereign `QualityGate`, policy presets, Ed25519 manifest caveat, limitations |
| [Release Notes](RELEASE_NOTES.md) | What changed in Android `2.3.2` and earlier releases |
| [OCRia Model Notes](docs/guides/OCRIA_LICENSING_ARCHITECTURE.md) | Optional OCRia-nano `v1.5.2` packs and licensing architecture |
| [Full Docs Index](docs/README.md) | ADRs, audits, CV contracts, and validation reports |

---

## License & Security

- **License:** [GNU General Public License v3.0 (GPL-3.0)](LICENSE)
- **Security:** See [SECURITY.md](SECURITY.md) for disclosure procedures and threat model notes.
- **Limits:** Metadata scrubbing, optional FFmpeg temporal noise, and PII masks do **not** guarantee camera anonymity or complete identifier removal. Android verifies signed update manifests with Ed25519 — it does **not** sign media exports.
- **JPEG codec attribution:** Based in part on the work of the Independent JPEG Group; uses the classic libjpeg API from [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo/tree/7b4993786d856cbccabfc0ed2f923ba000e326cc) built from pinned upstream source.

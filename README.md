<p align="center">
  <img src="docs/images/veilframe_hero.svg" width="100%" alt="VeilFrame — Media, documents & privacy — entirely on your device." />
</p>

<p align="center">
  <a href="https://sahir247.github.io/VeilFrame/"><img src="https://img.shields.io/badge/website-sahir247.github.io%2FVeilFrame-FF5520?style=flat-square&labelColor=18181B" alt="VeilFrame Website" /></a>
  <a href="https://github.com/sahir247/VeilFrame/releases"><img src="https://img.shields.io/badge/Android%20source-2.3.2-FF5520?style=flat-square&labelColor=18181B" alt="Android source version 2.3.2" /></a>
  <a href="https://github.com/sahir247/VeilFrame"><img src="https://img.shields.io/badge/platform-Android%2013%2B%20%7C%20Desktop%20%7C%20CLI-27272A?style=flat-square&labelColor=18181B" alt="Platform Support" /></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/kotlin-API%2037-27272A?style=flat-square&labelColor=18181B" alt="Kotlin Android SDK 37" /></a>
  <a href="https://python.org/"><img src="https://img.shields.io/badge/python-3.11%2B-27272A?style=flat-square&labelColor=18181B" alt="Python 3.11+" /></a>
  <a href="https://github.com/Tencent/ncnn"><img src="https://img.shields.io/badge/inference-NCNN%20%C2%B7%20Vulkan%20%C2%B7%20LiteRT-27272A?style=flat-square&labelColor=18181B" alt="Tencent NCNN, Vulkan, LiteRT" /></a>
  <a href="https://ed25519.cr.yp.to/"><img src="https://img.shields.io/badge/updates-Ed25519%20Signed-27272A?style=flat-square&labelColor=18181B" alt="Ed25519 Signed Updates" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-FF5520?style=flat-square&labelColor=18181B" alt="GPL-3.0 License" /></a>
</p>

<p align="center">
  <strong><a href="https://sahir247.github.io/VeilFrame/">Official Website &amp; Showcase</a></strong> ·
  <a href="https://github.com/sahir247/VeilFrame/releases/tag/v2.3.2">Download v2.3.2 APK</a> ·
  <a href="https://sahir247.github.io/VeilFrame/privacy.html">Privacy Policy</a>
</p>

---

## What Is VeilFrame?

**VeilFrame** is an open-source, offline-first toolkit for editing media, managing documents, running on-device AI, and protecting sensitive details in your files — without uploading anything to the cloud.

Instead of juggling separate ad-filled apps for video trimming, PDF tools, document scanning, QR codes, background removal, upscaling, and metadata scrubbing, VeilFrame packs them into one fast, local workspace on **Android** (with companion **Desktop GUI** and **CLI** tools for forensics and code bundling).

- **Private by architecture:** Photos, videos, PDFs, and scans are processed directly on your device.
- **No black-box claims:** Engines measure results independently, and outputs are verified before completion.
- **Modular & lean:** Core engines ship offline; larger AI packs download on demand with SHA-256 checks.

> [!IMPORTANT]
> Updates and optional model downloads use the network. HTML opens offline by default — only enable Internet for trusted files. Local tools cannot guarantee anonymity or perfect visual fidelity.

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

> **Providers measure. VeilFrame decides.** Transformation engines and detectors never grade their own output — pass/fail verdicts belong exclusively to the independent **QualityGate**.

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'secondaryColor': '#111115', 'tertiaryColor': '#0E0E11', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart TD
    subgraph Inputs["Local Sources (On-Device)"]
        V["Video"]
        I["Photos & Images"]
        D["PDF, Office & HTML"]
        F["Folders & Codebases"]
    end

    subgraph Engines["Native Processing Engines"]
        direction LR
        subgraph Neural["Neural & Vision"]
            NCNN["NCNN C++ / Vulkan\nReal-ESRGAN · RIFE v4\nU²-Net-P · MODNet"]
            LRT["LiteRT 2.5.0\nLift & Shift · Deblur"]
            CV["OpenCV 5.1.0\nWeChatQR · Flow · Quad"]
        end
        subgraph Media["Media & Docs"]
            FF["FFmpegKit 8.1.9\nYUV420p · EIS · Audio Mix"]
            M3["Media3 ExoPlayer\nPreview & Trim"]
            PDF["PDFBox & WebView\n24 Tools · Signatures"]
        end
        subgraph Tools["Forensics & CLI"]
            SAN["Signal Sanitizer\nMetadata · Noise · ENF"]
            DUP["Folder Forensics\nSQLite · SHA-256"]
            AIB["AST Bundler\n.aibundle v1 · Masking"]
        end
    end

    subgraph Verify["Verification & Trust Boundary"]
        QG{"Sovereign QualityGate\nSSIM / PSNR · 5 Contracts\nQR Decode · Readback"}
        UPD["Ed25519 Signed\nUpdate Manifests"]
    end

    subgraph Results["Outcomes"]
        OUT["Verified Output Files"]
        REJ["Rollback / Unverified Retry"]
        MOD["Optional Models\nSHA-256 Checked"]
    end

    V & I --> Neural
    V & I --> Media
    D --> PDF
    V & I --> SAN
    F --> DUP & AIB

    Neural & Media & SAN & DUP & AIB --> QG
    QG -->|Pass| OUT
    QG -->|Fail / Unverified| REJ
    MOD -.->|On-demand| Neural
    UPD -.->|App updates only| Verify

    style QG fill:#18181B,stroke:#FF5520,stroke-width:2px,color:#F4F4F5
    style OUT fill:#18181B,stroke:#FF5520,stroke-width:1.25px,color:#F4F4F5
    style Neural fill:#101014,stroke:#27272A,color:#E4E4E7
    style Media fill:#101014,stroke:#27272A,color:#E4E4E7
    style Tools fill:#101014,stroke:#27272A,color:#E4E4E7
```

Full system design, threat model, HTML/QR/playback contracts, and CI/CD release gate: [ARCHITECTURE.md](ARCHITECTURE.md). Policy presets (`5%`, `10%`, `Privacy Clean`) and manifest caveats: [Privacy & Architecture](docs/guides/PRIVACY_AND_ARCHITECTURE.md).

---

## Downloads & Models

Get signed packages from [GitHub Releases](https://github.com/sahir247/VeilFrame/releases). See [RELEASE_NOTES.md](RELEASE_NOTES.md) for what changed.

- **Android (2.3.2 source):** `VeilFrame-android-arm64-v8a.apk` — Android 13+ (API 33+, ARM64) after signed release CI.
- **Desktop & Python (last published `v2.3.1`):** Windows `.exe`, Linux `.deb`/`.tar.gz`, macOS `.dmg`/`.tar.gz`, and `veilframe-2.3.1-py3-none-any.whl`.
- **Models:** `U^2-Net-P`, `fairscan-segmentation-model.tflite`, and `Deblurring_0209_BCHW.tflite` are bundled. OCRia `v1.5.2` (`17/17` GH + `15/15` HF), RIFE v4, and Upscale models are live; Lift & Shift and MODNet primary URLs are live while their `v2.3.1` fallback URLs return `HTTP 404` until `v2.3.2` publishes.

Full matrix and live checks: [Downloads, Models & Build Guide](docs/guides/MODELS_AND_DOWNLOADS.md).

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
| [Architecture](ARCHITECTURE.md) | Authoritative system design: platform topology, invariants, HTML/QR/playback contracts, CI/CD release gate |
| [Android Workspaces](docs/guides/ANDROID_WORKSPACES.md) | All 17 routes, 24 PDF tools, HTML viewer guide, QR styles, Audio Extractor/Mixer, 6 launcher icons |
| [Downloads, Models & Build](docs/guides/MODELS_AND_DOWNLOADS.md) | Release asset table, live-verified model URLs, build/test commands |
| [Desktop GUI & CLI](docs/guides/DESKTOP_AND_CLI.md) | PySide6 GUI, complete CLI reference, Folder Forensics, `.aibundle` v1, Markdown Studio |
| [Privacy & Architecture](docs/guides/PRIVACY_AND_ARCHITECTURE.md) | Sovereign `QualityGate`, policy presets, Ed25519 manifest caveat, limitations |
| [Release Notes](RELEASE_NOTES.md) | Concise `v2.3.2` highlights and release history |
| [OCRia Model Notes](docs/guides/OCRIA_LICENSING_ARCHITECTURE.md) | Optional OCRia-nano `v1.5.2` packs and licensing architecture |
| [Full Docs Index](docs/README.md) | ADRs, audits, CV contracts, and validation reports |

---

## License & Security

- **License:** [GNU General Public License v3.0 (GPL-3.0)](LICENSE)
- **Security:** See [SECURITY.md](SECURITY.md) for disclosure procedures and threat model notes.
- **Limits:** Metadata scrubbing, optional FFmpeg temporal noise, and PII masks do **not** guarantee camera anonymity or complete identifier removal. Android verifies signed update manifests with Ed25519 — it does **not** sign media exports.
- **JPEG codec attribution:** Based in part on the work of the Independent JPEG Group; uses the classic libjpeg API from [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo/tree/7b4993786d856cbccabfc0ed2f923ba000e326cc) built from pinned upstream source.

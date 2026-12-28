# System Architecture: VeilFrame

## Executive Overview

**VeilFrame** is an auditable, privacy-preserving multimedia sanitization and forensic anti-fingerprinting system engineered with independent visual-fidelity verification and cryptographically signed audit manifests.

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                                       VEILFRAME SYSTEM CORE                                      │
├─────────────────────────┬─────────────────────────┬──────────────────────────────────────────────┤
│    SANITIZATION &       │   INDEPENDENT MULTI-    │             CRYPTOGRAPHIC AUDIT              │
│    TRANSFORMATION       │     CONTRACT GATES      │              & PROVENANCE                    │
│                         │                         │                                              │
│ • Video: Container Scrub│ • Video: 3-Tier Gate    │ • RFC 8785 JSON Canonicalization (JCS)       │
│ • Video: SEI Stripper   │   - Policy Budget       │ • Ed25519 Digital Signature & Keypair        │
│ • Video: CFA PRNU       │   - Visual Fidelity     │ • Pinned Public Key Fingerprints             │
│ • Video: 2D DCT Dither  │   - Temporal Integrity  │ • Standalone Zero-Dependency Verifier        │
│ • Video: ENF Acoustic   │ • Image: 5 Contracts    │ • Immutable SHA-256 Bitstream Binding        │
│ • Image: Layer A Meta   │   - Privacy, Geometry,  │ • Full Reproducibility Proofs                │
│ • Image: Layer B Repr   │     Fidelity, Integrity,│                                              │
│ • Image: Layer C Pixels │     Completeness        │                                              │
└─────────────────────────┴─────────────────────────┴──────────────────────────────────────────────┘
```

### Core Invariant
> **"Providers measure. VeilFrame decides."**  
> Transformation engines, red-team detectors, and metric measurement providers never control gate thresholds or declare their own success. Pass/fail verdicts are owned strictly and exclusively by the independent, read-only `QualityGate`.

---

## Threat Model & Forensic Attack Vectors

```
                               ┌────────────────────────────────┐
                               │   RAW MULTIMEDIA DATA LEAKS    │
                               └───────────────┬────────────────┘
                                               │
             ┌───────────────────┬─────────────┴──────┬───────────────────┐
             ▼                   ▼                    ▼                   ▼
    ┌─────────────────┐ ┌─────────────────┐  ┌─────────────────┐ ┌─────────────────┐
    │ Metadata & EXIF │ │ Sensor & Silicon│  │ Semantic PII &  │ │ Mains ENF Hum   │
    │ GPS, Device ID, │ │ PRNU noise, CFA │  │ Faces, Plates,  │ │ 50Hz / 60Hz     │
    │ Creation Times  │ │ color mosaics   │  │ Text OCR, pHash │ │ Acoustic Grid   │
    └────────┬────────┘ └────────┬────────┘  └────────┬────────┘ └────────┬────────┘
             │                   │                    │                   │
             └───────────────────┼────────────────────┴───────────────────┘
                                 ▼
                     [ AUTOMATED SURVEILLANCE & ]
                     [ PLATFORM IDENTIFICATION  ]
```

### 1. Metadata & Container Tracking
- **Vector:** MP4/MOV atoms (`udta`, `moov`, `meta`, `QuickTime Keys`), JPEG/PNG EXIF/XMP/IPTC tags, GPS coordinates, camera serial numbers, creation timestamps, and software tags.
- **Threat Mitigation:** Full container sanitization strips all user-data atoms and metadata blocks, zeroes creation/modification timestamps to Unix Epoch 0 (`1970-01-01T00:00:00Z`), and purges embedded preview thumbnails.

### 2. Bitstream & Encoder Leaks
- **Vector:** Supplementary Enhancement Information (SEI) NAL units, x264/x265 configuration strings, encoder build strings, and vendor-specific bitstream markers.
- **Threat Mitigation:** Bitstream filtering removes unreferenced SEI user-data packets and normalizes SPS/PPS headers without corrupting decode syntax.

### 3. Sensor Photo-Response Non-Uniformity (PRNU)
- **Vector:** Microscopic physical variations in individual CMOS/CCD pixels create a unique, deterministic noise pattern acting as a silicon ballistics fingerprint.
- **Threat Mitigation:** Physical Bayer Color Filter Array (CFA) noise modeling injects sub-pixel synthetic sensor perturbations through non-linear saturation clamping and reconstructive demosaicing.

### 4. Semantic PII Leaks (Images & Stills)
- **Vector:** Human biometric facial features, vehicle license plates, printed documents/credentials, and scannable QR/barcode payloads.
- **Threat Mitigation:** Isolated `ConstantFill` solid bounding box redaction with safety margin expansion, linear sRGB pixel replacement, and complete prohibition of anti-aliasing ($\alpha \in \{0, 1\}$).

### 5. Perceptual Hashes & Motion Trajectories
- **Vector:** Spatial DCT grids (pHash, aHash, dHash) and temporal motion vector trees calculated across adjacent frames for automated indexing and dragnet cross-matching.
- **Threat Mitigation:** 2D DCT transform-domain perturbation subtly shifts AC coefficient medians across $8 \times 8$ blocks, altering spatial hashes while strictly preserving structural similarity.

### 6. Electric Network Frequency (ENF) Acoustic Grid Signatures
- **Vector:** Microphones capture subtle 50Hz (Europe/Asia) or 60Hz (Americas) electromagnetic and acoustic hums emitted by power lines. The subtle frequency drift of the power grid over time forms a unique temporal/geographic clock.
- **Threat Mitigation:** Multi-order IIR notch filters with high quality factors ($Q = 30$) attenuate primary grid frequencies (50Hz / 60Hz) and secondary harmonics (100Hz / 120Hz).

---

## Video Multi-Pass Pipeline Architecture

```
                             ┌──────────────────────────┐
                             │       INPUT VIDEO        │
                             └────────────┬─────────────┘
                                          │
                                          ▼
                        ┌─────────────────────────────────┐
                        │  Pass 1: Pre-Sanitization       │
                        │ • Demux elementary streams      │
                        │ • Drop container atoms & SEI    │
                        │ • Record SHA-256 Input Digest   │
                        └────────────────┬────────────────┘
                                         │
                                         ▼
                        ┌─────────────────────────────────┐
                        │  Pass 2: Bounded Transformation │
                        │ • Bayer CFA PRNU Sensor Engine  │
                        │ • 2D DCT Block Perturbation     │
                        │ • Decimal FPS Micro-Time Warp   │
                        │ • Non-Linear Gamma Color Drift  │
                        │ • 50/60/100/120Hz ENF Filtering │
                        │ • Deterministic IDR/GOP Cadence │
                        └────────────────┬────────────────┘
                                         │
                                         ▼
                        ┌─────────────────────────────────┐
                        │  Pass 3: Post-Sanitization      │
                        │ • Bitexact container packaging  │
                        │ • Epoch 0 timestamp zeroing     │
                        │ • Record SHA-256 Output Digest  │
                        └────────────────┬────────────────┘
                                         │
                                         ▼
                        ┌─────────────────────────────────┐
                        │  Pass 4: VeilFrame Quality Gate │
                        │ • Native-domain stream audit    │
                        │ • Decoded YUV energy metrics    │
                        │ • Pre-resampling PTS audit      │
                        │ • Canonical SSIM & PSNR metrics │
                        │ • Temporal Integrity Audit      │
                        │ • Three-Tier Verdict            │
                        └────────────────┬────────────────┘
                                         │
                                         ▼
                        ┌─────────────────────────────────┐
                        │  Pass 5: Cryptographic Audit    │
                        │ • RFC 8785 Canonical JCS JSON   │
                        │ • Ed25519 digital signature     │
                        │ • Pinned public key fingerprint │
                        │ • Export audit manifest bundle  │
                        └─────────────────────────────────┘
```

### Video Transformation Engines

1. **Physical Bayer CFA Mosaic PRNU Sensor Engine (`veilframe/core/cfa_prnu.py`):**
   - Converts RGB frames into single-channel Bayer mosaic planes (`RGGB`, `BGGR`, `GRBG`, `GBRG`).
   - Injects channel-specific photon quantum noise ($\sigma_R, \sigma_G, \sigma_B$).
   - Applies non-linear saturation clamping $M(I) = \sin(\pi \cdot I / 255)^\gamma$.
   - Reconstructs frames via bilinear demosaicing to naturally disperse synthetic noise across channels.

2. **2D DCT Transform-Domain Hash Perturbation (`veilframe/core/hash_perturbation.py`):**
   - Decomposes luminance plane into non-overlapping $8 \times 8$ blocks.
   - Micro-shifts AC coefficients near the median boundary ($\pm \delta$) to decorrelate pHash/dHash signatures.
   - Enforces strict $\|I_{\text{new}} - I_{\text{orig}}\|_\infty \le 0.02$ spatial bounds ($\text{SSIM} \ge 0.95$).

---

## Image Privacy Compiler Architecture (Phase 2)

The Image Privacy Compiler (`veilframe/image/`) treats privacy redaction not as an ad-hoc brush tool, but as a deterministic, formal compilation pass over an input image $I \in \mathcal{I}$.

```
                 IMAGE PRIVACY COMPILATION PIPELINE
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │      INPUT IMAGE      │
                     └───────────┬───────────┘
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │ LAYER A: CONTAINER    │
                     │ • Strip EXIF/XMP/IPTC │
                     │ • Purge Thumbnails    │
                     │ • Zero Timestamps     │
                     └───────────┬───────────┘
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │ LAYER B: REPR NORM    │
                     │ • Convert to 8-bit sRGB│
                     │ • Linear Color Space  │
                     │ • Geometry Invariance │
                     └───────────┬───────────┘
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │ LAYER C: REDACTION    │
                     │ • ConstantFill (RGB)  │
                     │ • Box Safety Margins  │
                     │ • Binary Alpha {0, 1} │
                     └───────────┬───────────┘
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │ 7 RED-TEAM PROBES     │
                     │ (Level-3 Independent) │
                     │ • Face / Plate / OCR  │
                     │ • QR / Alpha / Palette│
                     └───────────┬───────────┘
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │ 5-CONTRACT QUALITYGATE│
                     │ Privacy, Geometry,    │
                     │ Fidelity, Integrity,  │
                     │ Completeness          │
                     └───────────┬───────────┘
                                 │
                                 ▼
                     ┌───────────────────────┐
                     │ CRYPTOGRAPHIC MANIFEST│
                     │ RFC 8785 + Ed25519    │
                     └───────────────────────┘
```

### Three-Layer Image Pipeline

1. **Layer A: Container Sanitization (`veilframe/image/sanitizers/container.py`):**
   - Drops all proprietary EXIF, XMP, IPTC, and vendor application tags (`APP1`-`APP15`).
   - Completely removes embedded thumbnail streams (which often preserve unredacted views).
   - Enforces epoch timestamp normalization.

2. **Layer B: Representation Normalization (`veilframe/image/sanitizers/representation.py`):**
   - Normalizes non-standard bit depths ($\ge 16$-bit, CMYK, LAB, YCbCr) into standardized 8-bit sRGB arrays.
   - Guarantees exact coordinate geometry invariance.

3. **Layer C: Semantic Pixel Redaction (`veilframe/image/sanitizers/semantic.py`):**
   - Renders opaque `ConstantFill` solid color blocks over target regions.
   - Enforces binary alpha masks ($\alpha \in \{0, 1\}$); partial alpha, Gaussian blurring, and pixelation are strictly prohibited because they leak reversible mathematical boundary information.

### 7 Independent Red-Team Probes (`veilframe/image/redteam/`)
All probes implement Level-3 Fingerprint-Distinct Independence (distinct algorithm, distinct feature representation, distinct training family):
- `FaceProbe`: Evaluates residual facial biometrics.
- `PlateProbe`: Evaluates vehicle license plate character patterns.
- `TextOCRProbe`: Evaluates residual optical character text.
- `QRBarcodeProbe`: Evaluates 2D QR matrix codes and 1D bar codes.
- `ContainerResidualProbe`: Scans output file structure for leaked metadata tags.
- `AlphaFringeProbe`: Scans redaction perimeters for semi-transparent alpha leakages.
- `PaletteIndexingProbe`: Verifies palette/indexed image representations do not retain hidden original color indices.

### 5 Normative QualityGate Contracts (`veilframe/image/verification/`)
- **Privacy Contract:** All red-team probes must return `PASS` (zero residual detections).
- **Geometry Contract:** Output dimensions must match expected dimensions exactly ($\|Observed - Expected\|_\infty = 0$).
- **Fidelity Contract:** Unredacted pixels must preserve source fidelity within configured budget ($D_{TV} \le \text{budget}$, $\text{SSIM} \ge \text{target}$).
- **Integrity Contract:** Every redacted pixel must be fully opaque ($\alpha \in \{0, 1\}$) with zero anti-aliasing edge fringe.
- **Completeness Contract:** Redaction mask coverage must be complete for all target nodes in the privacy graph.

---

## Cryptographic Audit Provenance

```
     ┌──────────────────┐
     │  manifest.json   │  (RFC 8785 Canonical JCS JSON)
     └────────┬─────────┘
              │
              ├──────────────────────────────────┐
              ▼                                  ▼
     ┌──────────────────┐               ┌──────────────────┐
     │     SHA-256      │               │ Ed25519 Sign     │
     │  manifest.sha256 │               │ manifest.sig     │
     └──────────────────┘               └────────┬─────────┘
                                                 │
                                                 ▼
                                        ┌──────────────────┐
                                        │  public_key.pem  │
                                        │  + Pinned Hash   │
                                        └──────────────────┘
```

1. **RFC 8785 JSON Canonicalization Scheme (JCS):** Produces byte-for-byte deterministic JSON hashing across all platforms, operating systems, and architectures.
2. **Dual Signing Modes:**
   - **Ephemeral Mode (`mode: "ephemeral"`):** Fresh Ed25519 keypair generated in memory per export audit.
   - **Persistent Signer Mode (`mode: "persistent"`):** Signs using a persistent organizational key identity (`key_id: "veilframe-production-01"`).
3. **Standalone Verifier (`examples/verify_manifest.py` & `veilframe image verify`):** Self-contained, zero-dependency auditor requiring only standard Python and `cryptography`.

---

---

## Folder Analyzer & Staged Duplicate Detection Architecture

```
                               ┌──────────────────────────┐
                               │     TARGET DIRECTORY     │
                               └────────────┬─────────────┘
                                            │
                                            ▼
                           ┌─────────────────────────────────┐
                           │   Selective os.scandir() Walk   │
                           │ • Zero unselected field I/O     │
                           │ • Configurable scan profiles    │
                           │ • Non-blocking streaming events │
                           └────────┬───────────────┬────────┘
                                    │               │
                                    ▼               ▼
                 ┌───────────────────────┐   ┌─────────────────────────────┐
                 │   SQLite Index DB     │   │   Staged Duplicate Engine   │
                 │ • Persistent / Memory │   │ • Stage 1: Size grouping    │
                 │ • Instant text filter │   │ • Stage 2: Head/tail 16KiB  │
                 │ • Size & depth rollup │   │ • Stage 3: Streaming SHA-256│
                 └───────────┬───────────┘   └──────────────┬──────────────┘
                             │                              │
                             └──────────────┬───────────────┘
                                            │
                                            ▼
                           ┌─────────────────────────────────┐
                           │   Multi-Format Report Engine    │
                           │ • Interactive HTML (Live Search)│
                           │ • Full 64-char SHA-256 in MD    │
                           │ • JSON, CSV, Structured TXT     │
                           │ • Standardized Folder Naming    │
                           └─────────────────────────────────┘
```

### 1. Selective Field-Driven Scanning
- Traversal strictly avoids unnecessary syscalls (e.g. `stat()`, `created`, `accessed`, `permissions`) when those fields are not explicitly selected by the user.
- Emits non-blocking progressive events (`folderDiscovered`, `fileDiscovered`, `progress`) to keep the user interface fully interactive and animated without GUI freezing.

### 2. Staged 3-Tier Duplicate Filtering
- **Stage 1 (Exact Size Matching)**: Instant $O(1)$ grouping. Files with unique sizes are filtered out immediately without disk reads.
- **Stage 2 (Head/Tail Staged Fingerprint)**: Hashes `[file_size] + [head 8KiB] + [tail 8KiB]`. Reads at most 16 KiB even for massive multi-gigabyte media files.
- **Stage 3 (Parallel Streaming Hash Verification)**: Parallel `ThreadPoolExecutor` streams 1 MiB chunks through cryptographic hashers (SHA-256) only for candidate collisions.

### 3. Full Cryptographic Integrity & Report Generation
- Uncut 64-character SHA-256 digests are stored internally and preserved across all export formats.
- Generates interactive, self-contained HTML dashboards with one-click clipboard copying, searchable inventory tables, and collapsible directory trees.

---

## AI Project Intelligence & LLM Context Subsystem

```
                    PROJECT DIRECTORY
                           │
                           ▼
                    FAST INVENTORY
                           │
                 ┌─────────┴─────────┐
                 ▼                   ▼
           PROJECT CONTEXT    FILE CLASSIFIER
                 │                   │
                 ▼                   ▼
           ECOSYSTEM ENGINE    RULE REGISTRY (YAML)
                 │                   │
                 └─────────┬─────────┘
                           ▼
                    SECURITY ENGINE
                           │
                           ▼
           ┌───────────────┼───────────────┐
           ▼               ▼               ▼
      LOGICAL TREE   DEPENDENCIES   RELATIONSHIPS
           │               │               │
           └───────────────┼───────────────┘
                           ▼
                    PRIORITY ENGINE
                           │
                 ┌─────────┴─────────┐
                 ▼                   ▼
           CONTENT SELECTOR    TOKEN BUDGET
                 │                   │
                 └─────────┬─────────┘
                           ▼
                    CONTENT READER
                 (Zero-Truncation Guarantee)
                           │
                           ▼
                   CONTEXT ASSEMBLER
                           │
                 ┌─────────┴─────────┐
                 ▼                   ▼
              INDEX                FILES
           (IDs F001..)     (Complete Source)
                 │                   │
                 └─────────┬─────────┘
                           ▼
                     AI BUNDLE
                           │
              ┌────────────┼────────────┐
              ▼            ▼            ▼
          .aibundle       .md         .html
```

### 1. Two-Layer Context Package Architecture
Designed to maximize **information density per token** while eliminating AI hallucination:
- **Layer A (Project Index)**: Highly structured metadata layer containing:
  - Project Manifest (primary language, ecosystems, frameworks, libraries, package manager, build system)
  - Logical Tree (with collapsed exclusions accurately labeled: `node_modules/ [EXCLUDED: dependency]`, `veilframe/ [EXCLUDED: Context budget exhausted]`)
  - Dependency manifests (runtime, development, standard library)
  - Module import relationships graph with `[INTERNAL]` vs `[EXTERNAL]` classification
  - Master file index mapping IDs (`F001`, `F002`) to paths, roles, and token counts
- **Layer B (File Contents)**: Complete, untruncated source, test, config, and doc files wrapped in unambiguous boundaries:
  ```text
  @FILE id="F001" path="veilframe/core/pipeline.py" type="source" language="python"
  <<<
  ...
  >>>
  ```

### 2. Language-Family Modular Secret Detectors
Rather than relying on a fragile, universal assignment regex that introduces false positives or corrupts syntax, VeilFrame utilizes a modular hierarchy of language-aware detectors:
- **Generic Token Formats (`generic.py`)**: Identifies high-entropy signatures (AWS access keys, GitHub PATs, Slack tokens, Stripe keys, OpenAI/Anthropic keys, private key blocks, JWT tokens).
- **Language-Family Assignment Detectors**:
  - `python.py`: Evaluates Python variable assignments and type annotations (`api_key: str = "..."`).
  - `javascript.py`: TypeScript / JavaScript declarations (`const apiKey: string = "..."`, `let secret = "..."`).
  - `go.py`: Go declarations (`var stripeKey string = "..."`, `apiKey := "..."`).
  - `rust.py`: Rust constants and let bindings (`const API_KEY: &str = "..."`).
  - `jvm.py`: Java and Kotlin declarations (`val secretToken: String = "..."`, `private static final String API_KEY = "..."`).
  - `c_family.py`: C, C++, C#, Dart, and Swift (`let signingKey: String = "..."`, `final String token = "..."`).
  - `php.py`: PHP variable assignments (`$apiPassword = "..."`).
  - `shell.py`: Bash / Shell environment exports (`export PRIVATE_KEY="..."`).
  - `config.py`: Key-value configuration formats (YAML, JSON, TOML, `.env`).
- **Syntax-Preserving Redaction Guarantee**: Inline redaction replaces only the secret payload while preserving 100% of surrounding declarations, type annotations, sigils, and semicolons.

### 3. Resilient Multi-Encoding Reader (`TextReadResult`)
- Evaluates text files through a strict decoding hierarchy:
  1. Byte Order Mark (BOM) sniffing (`UTF-8-SIG`, `UTF-16-LE`, `UTF-16-BE`).
  2. Strict UTF-8 decoding.
  3. Validated UTF-16 with null-rate heuristics (differentiating valid PowerShell/Windows UTF-16 text from binary streams).
  4. CP1252 / Latin-1 fallback with strict non-silent binary discrimination: files with high rates of unprintable control characters are identified as `is_binary=True`, preventing binary blobs from being decoded into corrupt pseudo-source.

### 4. The 10 Invariants of `.aibundle` v1
Every generated `.aibundle` adheres to a strict formal contract:
1. **Invariant 1 (Credential Shield)**: Dedicated credential files (`.env`, `id_rsa`, `*.pem`) are never included in context.
2. **Invariant 2 (Zero Secret Leaks)**: Detected inline secret tokens are 100% masked/redacted.
3. **Invariant 3 (Token Budget Ceiling)**: Total estimated tokens never exceed the configured budget.
4. **Invariant 4 (Deterministic Paths)**: Every `@FILE` entry has a normalized relative path.
5. **Invariant 5 (One-to-One File Mapping)**: Every included file has exactly one corresponding `@FILE` block.
6. **Invariant 6 (Mandatory File Survival)**: Core architecture files (`README.md`, `ARCHITECTURE.md`, `pyproject.toml`, `main.py`) survive under extreme budget pressure.
7. **Invariant 7 (No Binary Serialization)**: Binary executables, images, and compiled data are never serialized into code blocks.
8. **Invariant 8 (Security Segregation)**: `@SECURITY` contains security findings only.
9. **Invariant 9 (Context Segregation)**: `@EXCLUDED` contains context-selection explanations only.
10. **Invariant 10 (UTF-8 Integrity)**: The bundle output is 100% valid, decodable UTF-8 text.

---

## Multi-Platform & Android Architecture

VeilFrame decouples the core media processing and intelligence engines from desktop GUI assumptions, enabling native execution across Desktop (Windows, Linux, macOS) and Mobile (Android):

```
                   VEILFRAME SYSTEM
                          │
          ┌───────────────┴───────────────┐
          │                               │
     CORE ENGINE                  PLATFORM ADAPTERS
          │                               │
   ┌──────┼──────┐                 ┌──────┴──────┐
   │      │      │                 │             │
 Video  Image  Folder           Desktop       Android
Engine Engine Intelligence      (Python/Qt)   (Native Kotlin/C++)
   │      │      │                 │             │
Media  Raster  Security         PySide6       Compose M3E
Backend Graph  Detectors         Desktop     + NCNN/OpenCV/SAF
```

### 1. `MediaBackend` & `MediaSource` Abstraction (Python Desktop/CLI)
- **`MediaSource`**: Exposes a uniform interface across raw filesystem paths, streams, and materialized scratch files via `open_read()`, `open_write()`, and `as_path()`.
- **`MediaBackend`**: Isolates FFmpeg and platform codec invocation on desktop/CLI (`DesktopFFmpegBackend` with NVENC/QSV/AMF/VideoToolbox). On Android, media, CV, and PDF engines run natively in Kotlin/C++ (`FFmpegKit 8.1.9`, Media3 ExoPlayer `1.11.1`, OpenCV `5.1.0`, Tencent NCNN, LiteRT `2.5.0`, PDFBox `2.0.27.0`, Apache POI `6.0.0`) without Python/Chaquopy.

### 2. Android Scoped Storage & Platform Baseline (`minSdk = 33`)
- Targets **Android 13–16+ (`minSdk = 33`, `targetSdk = 36`, `versionCode = 232`, `versionName = "2.3.2"`)**:
  - Uses the Android Storage Access Framework (SAF) and system file pickers to access media (`content://` URIs) with fail-closed atomic export handoff.
  - Eliminates deprecated, overbroad permissions (`WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`) and pre-API 33 fallback paths.
  - Uses platform-native JCA Ed25519 signature verification (`ManifestSignatureStatus`) and scoped `READ_MEDIA_VIDEO` / `READ_MEDIA_IMAGES` permissions.

### 3. Native Android Runtime Stack (No Chaquopy, No ONNX Runtime)
- The Android host application (`android/app/src/main/java/com/veilframe/app/MainActivity.kt`) executes all multimedia, CV, neural, and document pipelines natively in Kotlin/C++ (`ndkVersion = "27.2.12479018"`) with zero external cloud uploads.

---

## CI/CD & Automated Release Pipeline Topology

VeilFrame utilizes a comprehensive multi-stage GitHub Actions release pipeline (`.github/workflows/ci.yml`):

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                            GITHUB ACTIONS WORKFLOW                          │
├─────────────────────────────────────────────────────────────────────────────┤
│ 1. TEST MATRIX                                                              │
│    • Ubuntu (Python 3.10, 3.11, 3.12)                                       │
│    • Windows (Python 3.10, 3.11, 3.12)                                      │
│    • macOS (Python 3.10, 3.11, 3.12)                                        │
│    • 3-Layer Blackbox & 10-Invariant Test Gate                              │
├─────────────────────────────────────────────────────────────────────────────┤
│ 2. RELEASE GATE                                                             │
│    • Full regression gate on Linux, Windows, macOS                          │
├─────────────────────────────────────────────────────────────────────────────┤
│ 3. MULTI-PLATFORM PACKAGING                                                 │
│    • Windows: PyInstaller Standalone (VeilFrame-windows-x86_64.exe)         │
│    • Linux: Debian Package (.deb) & Portable Tarball (.tar.gz)              │
│    • macOS: Apple Silicon DMG (.dmg) & Portable Tarball (.tar.gz)           │
│    • Android: Release APK (arm64-v8a) & Release AAB (Universal)             │
│    • Python: Universal Wheel (.whl) & Source Dist (.tar.gz)                 │
├─────────────────────────────────────────────────────────────────────────────┤
│ 4. AGGREGATE & PUBLISH                                                      │
│    • Compute SHA256SUMS.txt across all 7 platform distribution packages     │
│    • Create GitHub Release with signed artifacts and release notes          │
└─────────────────────────────────────────────────────────────────────────────┘
```

---

## Developer Interfaces: 4-Mode GUI & CLI

VeilFrame offers both a modern terminal CLI and a 4-mode desktop GUI built on PySide6 / Qt:

### Desktop GUI (`veilframe-gui` / `veilframe gui`)
- **4-Mode Segmented Switcher:** Instant toggling between `Video Sanitizer`, `Image Privacy`, `Folder Analyzer`, and the dedicated `AI Project Lister`.
- **Dedicated AI Project Lister:** Features upfront tab priority, real-time token gauge, file inclusion/exclusion policies, and one-click export to native `.aibundle` v1, Markdown, HTML, JSON, and ZIP.
- **Drag-and-Drop Auto-Detection:** Automatically switches pipelines based on file extension (`.mp4`, `.mov`, `.mkv` vs `.png`, `.jpg`, `.webp`) or directory drop.
- **Live Progressive Tree:** Animated directory tree rendering during active folder scans.
- **Pulsing Telemetry:** Animated gradient progress bar with items/sec throughput and millisecond timers.
- **Semantic Detector Toggles:** Individual switches for Face, Plate, Text, and QR/Barcode detectors with safety margin controls.
- **Live 5-Contract Checklist:** Visual indicator badges for Privacy, Geometry, Fidelity, Integrity, and Completeness contracts.
- **Red-Team Results Table:** Tabular inspection of all 7 independent probe verdicts.
- **Signed Manifest Inspector:** Built-in viewer and clipboard exporter for canonical RFC 8785 JSON audit manifests.
- **Clipboard & Context Menu Actions:** One-click full SHA-256 copying and direct OS file manager integration.

### Command-Line Interface (`veilframe`)
- `veilframe sanitize <video> -o <output>`: Multi-pass video sanitization with quality gate audit.
- `veilframe video compress <video> [opts]`: Precision video compression, visual range timeline trimmer, and platform size presets.
- `veilframe image sanitize <image> -o <output>`: Deterministic image privacy compilation.
- `veilframe image compress <image> [opts]`: Smart image quality compression, Lanczos resize, EXIF scrub, rotation, and color filters.
- `veilframe image verify <image> <manifest.json>`: Cryptographic image provenance verification.
- `veilframe image inspect <image>`: Deep inspection of container tags, thumbnails, and bit depths.
- `veilframe image doctor`: System diagnostics for image backends, neural detectors, and OCR engines.
- `veilframe folder scan <dir>`: Selective directory analysis with configurable presets and reports.
- `veilframe folder dupes <dir>`: 3-stage duplicate file detection with wasted space calculations.
- `veilframe folder stats <dir>`: Summary size rollups, file type distributions, and directory depth.
- `veilframe folder export <dir> -o <out>`: Export comprehensive reports to interactive HTML, MD, JSON, CSV, TXT.
- `veilframe folder ai <dir> -o <out>`: Compile codebases into native `.aibundle` or Markdown AI context packages.
- `veilframe inspect <video>`: Elementary stream and container atom inspection.
- `veilframe audit <ref> <trans>`: Independent 3-tier visual fidelity audit.
- `veilframe verify <manifest.json>`: Standalone Ed25519 signature and SHA-256 bitstream verification.
- `veilframe doctor`: Video environment and hardware encoder diagnostics.
- `veilframe presets`: Inspection of transformation presets and policy budgets.

---

## Media Compression & Studio Subsystems (v2.2.5 Architecture)

The media compression subsystem (`veilframe.core.media_compressor`) exposes compression and editing pipelines on Desktop GUI and CLI, paired with native Kotlin/FFmpegKit `8.1.9` implementations on Android:

```
┌────────────────────────────────────────────────────────────────────────────┐
│                    MEDIA COMPRESSION & STUDIO SUBSYSTEM                    │
├──────────────────────────────────────┬─────────────────────────────────────┤
│        VIDEO COMPRESSOR STUDIO       │        IMAGE COMPRESSOR STUDIO      │
│                                      │                                     │
│ • Precision Timeline Range Trimmer   │ • Target File Size Solver (KB/MB)   │
│   Fast-seek arbitrary start/end      │   Iterative binary search (5-95)    │
│ • Multi-Container Output Engine      │ • Quality Percentage Slider (1-100%)│
│   (MP4, MOV, MKV, WebM, AVI, GIF)    │ • Dimension Lanczos Grid Resampling │
│ • Multi-Codec Video Encoding         │ • Aspect Ratio Center Cropping      │
│   (H.264, H.265, VP9, AV1, Copy)     │ • Text Watermark / Overlay Studio   │
│ • Audio Studio Processing            │   9-point anchor, size, color & drop│
│   Volume (0–200%), Channels          │ • Horizontal & Vertical Flips       │
│   (Stereo/Mono/Keep), Codecs (AAC,   │ • Alpha Background Fill Compositing │
│   MP3, Opus, FLAC, Mute)             │   (White, Black, Transparent)       │
│ • Platform Target Bitrate Allocators │ • Vectorized NumPy Color Grading    │
│   (WhatsApp 16MB, Discord 25MB/50MB, │ • Zero-Leakage EXIF/GPS Scrubbing   │
│    Email 8MB, Web 10MB)              │ • Lossless 90°/180°/270° Rotation   │
│ • Lanczos Resolution Resampling      │ • Multi-Format Output Encoding      │
│ • 0.25x–4.0x Speed/Pitch Chaining    │   (JPEG, PNG, WebP)                 │
└──────────────────────────────────────┴─────────────────────────────────────┘
```

1. **Target File Size Solver:** Employs an iterative binary search optimizer (5–95% quality range, $\le 7$ iterations) to compress images directly to a bounded maximum file size budget without manual trial and error.
2. **Watermark & Alpha Fill Engine:** Non-destructive overlay rendering featuring 9-point spatial anchoring, font scaling, drop-shadow contrast protection, and alpha background replacement for transparent graphics.
3. **Multi-Container & Codec Pipeline:** Transmuxes and re-encodes video streams across MP4, MOV, MKV, WebM, AVI, and animated GIF formats utilizing H.264 (`libx264`), H.265 (`libx265`), VP9 (`libvpx-vp9`), and AV1 (`libsvtav1`).
4. **Audio Matrix Processor:** Dynamic audio gain adjustment (0% to 200%), downmixing/upmixing (mono, stereo, channel pass-through), and resampling across AAC, MP3, Opus, and FLAC codecs.
5. **Precision Range Trimming:** Employs two-phase fast keyframe seeking (`-ss` before `-i`) combined with exact output clamping (`-to`), eliminating decode lag and drift.
6. **Target Bitrate Allocation:** Calculates video bitrates using explicit audio overhead budgets and byte safety margins:
   $$\text{Bitrate}_{\text{target}} = \frac{\text{TargetBytes} \times 8 \times \text{SafetyMargin}}{\text{Duration}} - \text{AudioBitrate}$$
7. **Android APK Signature Scheme V2/V3 & Signed Update Manifests:** Release packaging enforces pure block-level APK Signature Scheme v2/v3 verified against `minSdk = 33`, fail-closed keystore checks (`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), and `assemble_release_assets.py` validation requiring matching `pyproject.toml`, `build.gradle.kts`, and Ed25519-signed `android/update.json`.

---

## AI Image Upscaler Subsystem (v2.3.0 Architecture)

VeilFrame v2.3.0 elevates the on-device AI Image Upscaler (`com.veilframe.app.upscale.*`) to native Tencent NCNN C++ with dedicated Vulkan compute queues and zero ONNX dependencies, operating under 100% offline local privacy guarantees:

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                   AI IMAGE UPSCALER & ADAPTIVE INFERENCE SUBSYSTEM (v2.3.0)                      │
├──────────────────────────────────────┬───────────────────────────────────────────────────────────┤
│        POINT 7 MODEL REGISTRY        │        ADAPTIVE EXECUTION & BENCHMARKING ENGINE           │
│                                      │                                                           │
│ • Real-ESRGAN General 2× (33.8 MB)   │ • Tencent NCNN Native C++ Engine (Zero ONNX Dependencies) │
│   Residual-in-Residual Dense Blocks  │ • Dedicated Vulkan Compute Queues (Adreno & Mali-G615)    │
│ • Real-ESRGAN General 4× (33.8 MB)   │ • Decoupled Dual-Domain Memory Budgeting (Java + Native)  │
│   Maximum photographic detail        │ • Progressive Worker Concurrency Search (Uncapped)        │
│ • Real-ESRGAN Anime 4× (9.1 MB)      │ • Adaptive Thermal Ladder (8 -> 6 -> 4 -> 3 -> 2 -> 1)    │
│   Crisp edges & vibrant illustration │ • RealSR / NCNN Native JNI Pipeline (Direct Bitmaps)      │
│ • AnimeVideo-v3 2× / 4× NCNN Models  │ • Benchmark-Gated EP Selection with Persistent Cache      │
│ • Lanczos 3-Lobe Sinc (Built-in)     │ • Streaming Band Processing (StreamingPngWriter to Disk)  │
│ • Bicubic Spline (Built-in)          │ • Material 3 Expressive Motion System (Spring Physics)    │
│ • Nearest Neighbor (Built-in)        │ • Background Model Download Service with Status Bar Alerts│
└──────────────────────────────────────┴───────────────────────────────────────────────────────────┘
```

### 1. Hardware-Aware Adaptive Execution Flow

```text
                                MODEL
                                  │
                                  ▼
                      ModelExecutionCapabilities
                       (FP32 vs FP16 Precision)
                                  │
                                  ▼
                                DEVICE
                                  │
                                  ▼
                        DeviceCapabilityProfile
                                  │
                                  ▼
                  Runtime / Backend Capability Discovery
                                  │
                      ┌───────────┴───────────┐
                      ▼                       ▼
                    NNAPI               CPU / XNNPACK
                      │                       │
                      └───────────┬───────────┘
                                  ▼
                       Legal Candidate Profiles
                                  ▼
                        Memory / Model Filter
                 (Safe Rejection if maxSafeWorkers=0)
                                  │
                    ┌─────────────┴─────────────┐
                    ▼                           ▼
            Single-Tile Probe           Multi-Tile Probe
            backend / precision         workers 1 → 2 → 3 → ... → N
            (3 samples, median MP/s)    (median MP/s, scaling efficiency)
                    │                           │
                    └─────────────┬─────────────┘
                                  ▼
                      AdaptiveExecutionPlanner
                                  │
                                  ▼
                          ExecutionProfile
                                  │
                                  ▼
                        Bounded Tile Executor
                                  │
                    ┌─────────────┼─────────────┐
                    ▼             ▼             ▼
                Telemetry      Thermal       Progress
            (Approx Peak PSS) (Progressive Step)
                    │             │             │
                    └─────────────┼─────────────┘
                                  ▼
                         Runtime Adaptation
                     (Next-Lower Sustainable)
                                  │
                                  ▼
                         Cached Best Profile
                    (Exact Config ID + Confidence)
```

### 2. Native NCNN / Vulkan Execution & Streaming Disk Sinks (Zero ONNX Runtime)
- **Zero ONNX Runtime & Zero QNN in Android APK (ADR 0006):** All proprietary Qualcomm QNN libraries and ONNX Runtime dependencies are excluded from `android/app/build.gradle.kts`. Super-resolution runs exclusively via native Tencent NCNN C++ (`realsr_jni.cpp`) with Vulkan compute queues and multi-threaded CPU fallback; Background Remover runs NCNN (`U^2-Net-P`, `MODNet`) and LiteRT `2.5.0` (`image_matting_mobile.tflite`).
- **Dynamic Memory Governor:** Evaluates live device `MemAvailable` at execution start to tune tile dimensions (512–2048 px) and worker thread concurrency across 6–16 GB device profiles.
- **Streaming Band Processing (`StreamingPngWriter`):** For ultra-high-resolution images where the final canvas exceeds available RAM budgets, tiles are composed into horizontal bands and streamed directly to disk sinks, eliminating full-bitmap allocation crashes.

### 3. Progressive Worker Concurrency & Memory Safety
- **No Artificial Ceilings:** Concurrency is bounded strictly by genuine hardware and safety boundaries:
  $$\text{candidateWorkerUpperBound} = \min(\text{memorySafeWorkers}, \text{providerSafeWorkers}, \text{eligibleTileCount}, \text{benchmarkSearchLimit})$$
  CPU cores only influence intra-op thread allocation on CPU/XNNPACK, never capping accelerator concurrency.
- **Decoupled Memory Domains:** Evaluates Java heap headroom and native system budgets independently:
  $$\text{JavaSafeWorkers} = \max\left(0, \left\lfloor \frac{\text{JavaBudget}}{\text{JavaPerWorker}} \right\rfloor\right),\quad \text{NativeSafeWorkers} = \max\left(0, \left\lfloor \frac{\text{NativeBudget}}{\text{NativePerWorker}} \right\rfloor\right)$$
  When $\text{memorySafeWorkers} == 0$, execution is safely rejected or routed to minimal footprint fallback rather than risking out-of-memory crashes.
- **Unpenalized Throughput:** Evaluates real measured megapixels per second without artificial contention penalty multipliers, tracking:
  $$\text{scalingEfficiency}(N) = \frac{\text{throughput}(N)}{N \times \text{throughput}(1)}$$

### 4. Material 3 Expressive UI & Zero-Emoji Compliance
- **Physics-Based Spring Transitions:** Damped spring interpolations across dialogs, modal sheets, and tool transitions.
- **Strict Zero-Emoji Compliance:** Universal replacement of emoji characters with accessible vector drawables and Material Symbols across all UI surfaces and strings.

---

## Decoupled Research Attribution Benchmark Layer

The research attribution benchmark suite (`research/attribution_benchmarks/`) provides an empirical evaluation framework:

```
┌────────────────────────────────────────────────────────────────────────┐
│                   RESEARCH ATTRIBUTION BENCHMARK LAYER                 │
├────────────────────────────────────────────────────────────────────────┤
│ • Layer 1 (Physical/Signal): PRNU PCE / NCC, ENF Welch PSD Attenuation │
│ • Layer 2 (Detector Decisions): pHash / dHash Hamming Distance Margins │
│ • Layer 3 (Multi-Camera ROC): True Positive Rate, FPR, and ROC AUC     │
└────────────────────────────────────────────────────────────────────────┘
```

1. **PRNU Cross-Correlation Detector:** Measures Peak-to-Correlation Energy (PCE) and Normalized Cross-Correlation (NCC).
2. **Perceptual Hash Detector:** Computes spatial DCT Hamming distances across frame sequences.
3. **ENF Acoustic Detector:** Evaluates Welch Power Spectral Density attenuation across electrical grid fundamental and harmonic bands.
4. **Synthetic Corpus Generator:** Synthesizes multi-camera video streams with parameterized PRNU noise, color calibration, and lens distortion for offline evaluation.

---

---

## QR Code Studio & Safe Payload Subsystem (v2.3.0 Architecture)

VeilFrame integrates **QR Code Studio** (`com.veilframe.app.qr.*`), providing an offline creative generation engine across **12 visual rendering styles** (`QrStyleRegistry`), animated media synthesis, and a live CameraX scanner with defensive payload validation:

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                     QR CODE STUDIO & SAFE PAYLOAD SUBSYSTEM (v2.3.0)                             │
├──────────────────────────────────────┬───────────────────────────────────────────────────────────┤
│        12 ARTISTIC RENDERERS         │          DEFENSIVE SCANNER & VERIFICATION ENGINE          │
│                                      │                                                           │
│ • Basic: Custom corner module shapes │ • Primary Verification: WeChatQRCode CNN                  │
│ • Bubble: Organic clustered circles  │ • Fallback Verification: Google ML Kit BarcodeScanning    │
│ • 2.5D: Isometric 3D cube projection │ • CameraX Analysis: Live PlanarYUV Luminance Stream       │
│ • DSJ: Turntable concentric markers  │ • Multi-Media Animated Picker: Photo / GIF / WebP / Video │
│ • Image Fill: Hardware BitmapShader  │ • 11-Format Safe Payload Parser:                          │
│ • Image Overlay: Dynamic mask blend  │   - Wi-Fi (WPA/WPA2/WPA3 credentials)                     │
│ • Image Resample: Luminance dithering│   - UPI Payment Strings (with merchant verification)      │
│ • Line: Planets finder + eye split   │   - URL with IDN homograph phishing defenses              │
│ • Random Rectangle: Pseudo-jitter    │   - Phone (tel:), SMS (smsto:), Email (mailto:)           │
│ • Function & Style Function waves    │   - Geo Coordinates, vCard/MeCard, Calendar, OtpAuth     │
│ • Connected Organic: Graph paths     │ • Multi-Format Exporter: PNG, JPEG, vector SVG & GIF      │
└──────────────────────────────────────┴───────────────────────────────────────────────────────────┘
```

### 1. Matrix Generation, Capability Registry & The 12 Visual Renderers
- **`QrStyleRegistry` & `QrGenerator` Core Pipeline:** Binds all 12 `QrStyle` modes (10 canonical EFQRCode styles plus `STYLE_FUNCTION` and `CONNECTED_ORGANIC`) to default module/finder geometry (`Bubble -> Circle`, `Line -> Planets`, `DSJ -> DSJ`) and UI capability flags so unsupported options remain hidden.
- **Position Detection Pattern (PDP) & Eye Split:** Finder patterns ($7 \times 7$ outer rings, $5 \times 5$ separators, $3 \times 3$ inner cores) preserve independent outer/inner eye colors across styles including `LINE`.
- **Animated Media & Hardware Shaders:** `AnimatedMediaHelper` decodes animated GIF, WebP, and video sources selected via `OpenDocument` across a configurable `12–360` frame budget (`maxAnimationFrames`, default `120`) while `ImageFillRenderer` binds raster textures via Android `BitmapShader`.
- **Verification Chain (`ScanabilityValidator`):** Validates strict export readiness and preview scannability using **WeChatQRCode CNN** (`WeChatQrDecoder`) first, falling back to **Google ML Kit BarcodeScanning** (`MlKitQrDecoder`) and ZXing for JVM host coverage.

### 2. Defensive Payload Parsing & Phishing Countermeasures
- **IDN Homograph & Punycode Normalization:** Web URLs are scrutinized for mixed Cyrillic/Latin homoglyphs and Punycode spoofing (`xn--`) before displaying host identities.
- **Opaque URI Query Parsing:** Manual query parameter decoding for opaque URI schemes (`mailto:`, `sms:`), handling malformed query delimiters without throwing unhandled parsing exceptions.
- **Strict Intent Guard:** Scanning an external action payload (payment, dialer, browser URL) presents an immutable breakdown card; intents are never dispatched automatically without explicit user authorization.

### 3. Vector Path Exporter (Pure SVG & PDF)
- **Zero Pixelation Guarantee:** `SvgExporter` and `QrExporter` compile the active matrix into clean, deterministic vector SVG `<path>` / `<rect>` elements alongside high-resolution PNG/JPEG and looping animated GIF outputs.

---

## Mobile Shell, Compose M3 Expressive & 24-Tool PDF Studio Architecture (v2.3.2)

VeilFrame pairs **Jetpack Compose + Material 3 Expressive (`1.5.0-beta02`, `compose-bom:2026.09.00`)** with a 4-tier surface-container tonal ladder, solid horizontal edge-reveal Predictive Back choreography (`BackActionResolver`, `BackSession`, `NavigationMotionController`), global IME focus-dismiss (`vfClearFocusOnTapOutside`), multi-modal PII redaction (`PiiMultiModalDetector`, `VideoPiiRedactionEngine`), and LiteRT `2.5.0` ColorOS Lift & Shift matting (`ColorOsMattingPlugin`):

```text
                                 ┌────────────────────────┐
                                 │   APP SHELL (ROOT)     │
                                 │ Insets / Motion / Nav  │
                                 └───────────┬────────────┘
                                             │
                   ┌─────────────────────────┼─────────────────────────┐
                   ▼                         ▼                         ▼
             [   HOME   ]              [  TOOLS  ]               [  LIBRARY  ]
         • Intent Launcher          • 17 routes               • Recent Work
         • Quick Tools (<=6)        • 24 PDF Operations       • Scanner Sessions
         • Status / Privacy         • Inline Search           • Completed Exports
                   │                         │                         │
                   └─────────────────────────┼─────────────────────────┘
                                             ▼
                                  ┌────────────────────┐
                                  │   WORKSPACE ROUTE  │
                                  └──────────┬─────────┘
                                             │
      ┌──────────────────┬───────────────────┼───────────────────┬──────────────────┬──────────────────┐
      ▼                  ▼                   ▼                   ▼                  ▼                  ▼
[ IMAGE STUDIO ]  [ VIDEO STUDIO ]    [ PDF STUDIO ]      [ QR STUDIO ]      [ DOC SCANNER ]    [ MOTION LAB ]
• Multi-Modal PII • Tracked PII Mask  • 24 Tools / 4 Sec  • 12 Art Styles    • OpenCV 5.1.0     • RIFE v4 AI (60fps)
• Smart Crop      • 2-Pass libvidstab • Print Vector PDF  • WeChatQR/ML Kit  • QuadStabilizer   • Streaming Timing
• 36-1200 DPI     • Source-Aware Crop • AES-128 / AES-256 • Anim/Vector SVG  • Custom DPI PDF   • Disk Budget Guard
                                      • DOCX Carlito/Ind  • CameraX Scanner  • Page Adjust      • MediaStore Out
                                      • Optional OCRia
```

### 1. Architectural Invariants
1. **Jetpack Compose M3 Expressive UI (`1.5.0-beta02`)**: Modern studio, PDF, scanner, QR, and hub screens are implemented in Compose using `MaterialExpressiveTheme`, `MotionScheme` springs, `FlowRow` responsive wrapping (no fixed-height inner option clipping such as `PdfExtractPagesComposeScreen`), and unified `VfDpiSelectorSection` DPI controls. Only hardware drawing canvases (`SignaturePadView`, `PdfSignCanvasView`, `RefineBrushCanvasView`) remain wrapped via `AndroidView`.
2. **`WorkspaceRoute` vs `ToolMode` Decoupling**: User-facing navigation routes (`WorkspaceRoute`) are cleanly decoupled from batch-execution state machines.
3. **24-Tool PDF Studio Suite (`ToolOperationRegistry.pdfOperations`)**: Organized into `Organize` (6), `Convert & OCR` (9), `Security & Verify` (7), and `Print & Forms` (2). Key architectural guarantees:
   - **Real AES-128 / AES-256 (`PdfSecurityManager`)**: `StandardProtectionPolicy.isPreferAES = true`, split user/owner passwords, and independent form-fill permissions.
   - **Print Studio Vector & Raster Imposition (`ImpositionPdfExporter`)**: PDFBox `LayerUtility` / `PDFormXObject` vector placement preserving text selectability, `nonClosingOutput` stream safety, quarter-turn cropBox alignment, and raster bleed fallback (`EXTEND_EDGE` / `MIRROR_EDGE`, blocking vector export when bleed `> 0.5 pt`).
   - **DOCX Rendering (`DocxStyledRunHelper`, `OpenXmlDocumentParser`, `DocxToPdfRenderer`)**: Bundled SIL OFL `Carlito` (Calibri metric-compatible) fonts with fail-closed `OfficeVisibleFonts` fallback, plus `w:ind`/`w:numPr/w:ilvl` hanging bullet indentation.
   - **HTML import and rendering.** See [HTML, QR and playback contracts](#html-qr-and-playback-contracts) for file selection, document isolation and pagination.
   - **Optional OCRia-nano `v1.5.2` Packs (`OcrModelPack`)**: 5 SHA-256-pinned separately licensed packs (`CORE_LATIN`, `LANG_WORLD`, `DOC_INTELLIGENCE`, `LANG_CJK`, `LANG_RTL`) hosted under GitHub prerelease tag `ocria-models-v1.5.2` (runtime backend migration remains gated behind `MIGRATION_GATES_PASSED = false`).
4. **Tri-Destination Shell & Predictive Back**: `Home`, `Tools`, and `Library` with `Compact` bottom bar and `Medium`/`Expanded` rail adaptation, opaque stacked-card transitions, and `vfClearFocusOnTapOutside` global keyboard dismissal.
5. **Shared Workflows & Isolated CV Contracts**: Reusable `SharedSourcePickerSheet`, streaming/file-backed PDF export handoffs, and isolated Kotlin CV contracts (`DocumentDetectionResult`, `SegmentationResult`, `QualityScore`) backed by in-tree **OpenCV 5.1.0** (`:opencv-sdk`).
6. **Models and packaging.** RIFE v4 and Lift & Shift assets are available in `models/`. The bundled Deep Unblur model runs only for pages that enable it. CI targets ARM64 for releases. Desktop and Python package jobs depend on the changed source paths.

---

## HTML, QR and playback contracts

### HTML

[HtmlDocument](android/app/src/main/java/com/veilframe/app/html/HtmlDocument.kt) separates the main document from related files. Open HTML requests one `text/html` or `application/xhtml+xml` document. A supplied extension must be HTML, HTM or XHTML. An extensionless provider result needs an HTML MIME type. A page can include up to 64 linked assets, each at most 12 MiB. The HTML limit is 24 MiB and the combined limit is 40 MiB.

[HtmlFileSetup](android/app/src/main/java/com/veilframe/app/html/HtmlFileSetup.kt) handles local files before internet access in both entry points. [HtmlLinkedFiles](android/app/src/main/java/com/veilframe/app/html/HtmlLinkedFiles.kt) follows detected references from markup, stylesheets and scripts under a user-selected document tree. Lookup preserves relative paths, limits depth and directory entries, avoids duplicate reads and never follows paths outside that folder. Manual selection can fill remaining gaps. Files are checked again for newly discovered dependencies and network requests. A script that constructs a URL at runtime can still require user action.

[HtmlViewerActivity](android/app/src/main/java/com/veilframe/app/html/HtmlViewerActivity.kt) handles file-manager VIEW intents. PDF Studio embeds the same viewer. [OfflineHtml](android/app/src/main/java/com/veilframe/app/html/OfflineHtml.kt) maps the snapshot to a unique origin. Direct filesystem and content URL access are disabled. External requests start blocked. The user can allow HTTPS for the current document or disable scripts. User-confirmed inline PNG saving uses a system document picker.

[HtmlPdfRenderer](android/app/src/main/java/com/veilframe/app/html/HtmlPdfRenderer.kt) handles PDF Studio preview and export. It bounds the software viewport to 16 million pixels, waits for stable layout and assets, and checks page boundaries before writing. Direct output supports A4 and US Letter in both orientations. Explicitly skipped local paths and a deliberate offline choice are accounted for during rendering. Unexpected missing local files, incomplete page coverage or more than 50 pages fail conversion. Interactive system printing uses the viewer’s current WebView state and a separate print adapter.

### QR Studio

ASCII and ASCII Image share the Image Resample renderer. Letter and Plain `##` render deterministic shapes around solid module centres while keeping function patterns intact. [AsciiProtection](android/app/src/main/java/com/veilframe/app/qr/model/AsciiProtection.kt) defines the order for picture-based Auto. The output is rechecked at the selected size. ASCII starts at 2048 px, and the regular and ASCII export sizes are tracked separately. A manual protection level takes one attempt.

### Playback and capture

[VideoPlayerController](android/app/src/main/java/com/veilframe/app/media/VideoPlayerController.kt) pauses the workspace player even when buffering, grants playback to one Trim preview and releases it on dismissal. Closing the editor keeps the workspace paused. Motion Lab inspects metadata off the main thread and estimates disk use from the planned encode.

The document camera checks recent focus, exposure and lens state before submission. The 250 ms bound applies to that decision. Delivery, correction and page insertion run afterward. The scanner exposes left and right rotation, hold-to-compare and per-page Deep Unblur. Rendering failure must leave the last committed page intact.

### Model and release identity

The [VeilNet evaluation](training/veilnet_v3/README.md) describes V3.1. The Android asset basename remains `veilnet_nano` for compatibility. Android source 2.3.2 uses version code 232, minimum API 33, target API 36 and compile SDK 37. Release CI signs the updater manifest. The checked-in [update manifest](android/update.json) follows the last signed release and may lag the branch.

---

## Summary of System Invariants

1. **Zero Silent Modification:** Every byte modification is constrained by an explicit, self-describing mathematical policy budget or privacy contract.
2. **Quality Separation:** The transformation pipeline never evaluates its own visual fidelity.
3. **Cryptographic Binding:** Bitstreams and images are bound to their evaluation metrics via SHA-256 digests and Ed25519 digital signatures.
4. **Platform Independence:** Deterministic RFC 8785 canonicalization ensures identical verification results across Linux, macOS, and Windows.

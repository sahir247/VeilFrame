# Privacy, Forensics & System Architecture

> **"Providers measure. VeilFrame decides."**
> Transformation engines, neural models, and red-team detectors never decide whether media passes. Pass/fail verdicts belong exclusively to the independent, read-only **QualityGate**.

---

## Pipeline Architecture

![VeilFrame System Architecture](../images/veilframe_architecture.svg)

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'clusterBkg': '#0B0B0E', 'clusterBorder': '#27272A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart TD
    SRC["Source Media / Document / Directory"]

    subgraph Engines["Local-Native Transformation Engines"]
        NCNN["Tencent NCNN C++ & Vulkan\n(Super-Res, RIFE v4, U2NetP, MODNet)"]
        CV["OpenCV 5.1.0 & LiteRT 2.5.0\n(DIS/Farneback, QuadStabilizer, Matting)"]
        FF["FFmpegKit 8.1.9 & Media3\n(YUV420p, Trim, EIS, Audio Mix)"]
        DOC["PDFBox & Vector Engines\n(Bezier Signatures, GFM, KaTeX)"]
        SAN["Signal Sanitizer\n(Temporal Noise, DCT, ENF Notch)"]
    end

    subgraph Gate["Sovereign QualityGate"]
        QG1{"Contract Audit\n(Privacy, Geometry, Fidelity)"}
        QG2{"Fidelity Thresholds\n(SSIM >= 0.95, PSNR >= 30 dB)"}
        QG3{"Adversarial Probes\n(7 Level-3 Detectors)"}
    end

    OUT["Verified Local Output"]
    MAN["RFC 8785 Canonical Manifest\n(Desktop/CLI Ed25519 + SHA-256)"]
    REJ["Atomic Rollback & Report"]

    SRC --> Engines --> QG1 --> QG2 --> QG3
    QG3 -->|Pass| OUT
    QG3 -->|Pass| MAN
    QG3 -->|Fail| REJ

    style QG3 fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
    style OUT fill:#18181B,stroke:#FF5520,stroke-width:1.25px,color:#F4F4F5
```

---

## Video Privacy & Bounded Disruption

- **Video sensor-pattern disruption (unverified):** The current Android video path applies metadata/bitstream scrubbing and selectable FFmpeg temporal noise with optional scale/pad and audio handling. It has **no independent camera-attribution resistance result** and does not implement physical Bayer CFA PRNU subtraction.
- **2D DCT perturbation:** Adjusts frequency-domain perceptual hashes (desktop/policy pipeline).
- **Acoustic ENF mains filter:** High-Q multi-order IIR notch filters targeting `50 / 60 / 100 / 120 Hz` power-grid hums.
- **Three-tier QualityGate:** Mean SSIM $\ge 0.95$, Tail P5 SSIM $\ge 0.90$, Worst-Case SSIM $\ge 0.85$, Mean PSNR $\ge 30.0\text{ dB}$, and strictly monotonic presentation timestamps.

## Image Privacy Compiler & Quality Forensics

For Android sensor-noise processing, see [VeilNet training and evaluation](../../training/veilnet_v3/README.md). If the neural pass is skipped, the app reports it and continues the second stage.

- **Image compiler pipeline:** Container metadata stripping $\to$ 8-bit sRGB quantization normalization $\to$ ConstantFill solid redaction.
- **7 Level-3 red-team probes:** Face, license plate, OCR text, QR/barcode, boundary fringe.
- **5 normative contracts:** Privacy (`0` residual detections), Geometry ($\|Obs - Exp\|_\infty = 0$), Fidelity ($D_{TV} \le \text{budget}$), Integrity ($\alpha \in \{0, 1\}$), and Completeness.
- **Image Quality Forensics:** Laplacian variance sharpness, Gaussian noise variance, dynamic range entropy, and exposure clipping — categorized honestly without fabricated fallback scores.

---

## Forensic Disruption Policy Presets

| Policy Dimension | 5% Forensic Disruption | 10% Forensic Disruption | Privacy Clean |
|---|:---:|:---:|:---:|
| **Aggregate Ceiling ($S_{\text{policy}}$)** | $\le 5.0\%$ | $\le 10.0\%$ | $0.0\%$ |
| **Spatial Geometry ($\Delta_{\text{spatial}}$)** | $\le 2.0\%$ (99.8% Lanczos) | $\le 4.0\%$ (99.5% Lanczos, 2–4 px crop) | $0.0\%$ |
| **Temporal Dynamics ($\Delta_{\text{temporal}}$)** | $\le 1.0\%$ ($\pm 0.2\%$ speed) | $\le 2.0\%$ ($\pm 0.5\%$ speed) | $0.0\%$ |
| **Luminance Drift ($\Delta_{\text{luma}}$)** | $\le 1.0\%$ (0.5% luma, 1.5% gamma) | $\le 2.0\%$ (0.8% luma, 2.5% gamma) | $0.0\%$ |
| **Chrominance Drift ($\Delta_{\text{chroma}}$)** | $\le 1.0\%$ (2.0% sat) | $\le 2.0\%$ (3.0% sat) | $0.0\%$ |
| **Frequency Noise ($\Delta_{\text{freq}}$)** | $\le 1.0\%$ (Gaussian noise) | $\le 2.0\%$ (Bayer CFA PRNU) | $0.0\%$ |
| **DCT Hash Perturbation** | Off | Enabled ($\text{SSIM} \ge 0.95$) | Off |
| **Audio ENF Notch Filter** | 50/60/100/120 Hz | 50/60/100/120 Hz | Off |
| **QualityGate: Mean SSIM** | $\ge 0.9500$ | $\ge 0.9000$ | $\ge 0.9500$ |
| **QualityGate: Worst-Case SSIM** | $\ge 0.8500$ | $\ge 0.8000$ | $\ge 0.8500$ |
| **QualityGate: Mean PSNR** | $\ge 30.0\text{ dB}$ | $\ge 28.0\text{ dB}$ | $\ge 30.0\text{ dB}$ |
| **Metadata & SEI NAL Scrub** | Full scrub | Full scrub | Full scrub |

---

## Cryptographic Evidence Manifest

The JSON below is an **illustrative evidence-manifest schema**. The Android app currently hashes files and verifies signed update-style manifests against its app-pinned public key using native Ed25519 JCA (`minSdk = 33`, Android 13+); **it does not sign exported photos/videos, sign arbitrary manifests, or authenticate every ZIP member against a manifest**. Desktop/CLI signing must be validated independently.

```json
{
  "schema_version": "2.0.0",
  "media_type": "image",
  "input_sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
  "output_sha256": "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b",
  "contracts": {
    "privacy": "PASS",
    "geometry": "PASS",
    "fidelity": "PASS",
    "integrity": "PASS",
    "completeness": "PASS"
  },
  "signature": {
    "algorithm": "Ed25519",
    "public_key_fingerprint": "SHA256:...",
    "signature_bytes_base64": "..."
  }
}
```

---

## Limitations & Non-Guarantees

1. **Privacy limits:** Metadata scrubbing, optional temporal noise, and PII masks do not prove camera anonymity or removal of every identifier. Video FFmpeg noise is not a validated sensor-fingerprint removal method; missed detections, speech, and visual context can remain.
2. **Manual adversaries:** Out-of-band context and unredacted surroundings can still reveal identity or location.
3. **Lossless identity:** Bounded perturbation intentionally modifies pixels within perceptual budgets; choose privacy-clean/identity-preserving modes for untouched output.

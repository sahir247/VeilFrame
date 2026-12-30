# Desktop GUI, CLI & Developer Tools

Reference for VeilFrame's PySide6/Qt desktop application, command-line interface, Folder Forensics, AI Context Bundler (`.aibundle`), and Offline Markdown Studio.

---

## Desktop Graphical Interface (GUI)

![VeilFrame GUI Overview](../images/veilframe_gui_overview.svg)

```bash
veilframe gui
# or directly:
veilframe-gui
```

---

## Command-Line Interface (CLI)

![VeilFrame CLI Overview](../images/veilframe_cli_overview.svg)

| Command | Action |
|---|---|
| `veilframe sanitize <video> -o <out>` | Multi-pass video privacy sanitization with 3-tier QualityGate audit |
| `veilframe video compress <video> [opts]` | Video compression, range trimming, scaling & platform presets |
| `veilframe image sanitize <image> -o <out>` | Deterministic image compilation with 5-Contract QualityGate |
| `veilframe image compress <image> [opts]` | Image compression, Lanczos-3 resize, EXIF scrub, rotation & grading |
| `veilframe image verify <image> <manifest>` | Cryptographic image provenance and bitstream verification |
| `veilframe image inspect <image>` | Inspect EXIF, XMP, IPTC, and embedded thumbnails |
| `veilframe folder scan <dir>` | Selective directory analysis with configurable presets |
| `veilframe folder dupes <dir>` | 3-stage duplicate file detection with wasted-space rollups |
| `veilframe folder stats <dir>` | Size rollups, file-type distributions, and directory depth |
| `veilframe folder export <dir> -o <out>` | Export reports to HTML, Markdown, JSON, CSV, or TXT |
| `veilframe folder ai <dir> -o <out>` | Compile codebase into `.aibundle` v1, Markdown, HTML, JSON, or ZIP |
| `veilframe inspect <video>` | Deep inspection of container atoms, streams, and GPS tags |
| `veilframe audit <ref> <trans>` | Independent visual-fidelity audit of reference vs transformed media |
| `veilframe verify <manifest>` | Standalone Ed25519 signature and SHA-256 bitstream verification |
| `veilframe doctor` | Check OS, Python, FFmpeg, and GPU encoder availability |

---

## Folder Forensics & Staged Duplicate Finder

```mermaid
%%{init: {'theme': 'base', 'themeVariables': {'primaryColor': '#18181B', 'primaryTextColor': '#F4F4F5', 'primaryBorderColor': '#3F3F46', 'lineColor': '#71717A', 'edgeLabelBackground': '#111115', 'fontFamily': 'Inter, Segoe UI, sans-serif'}}}%%
flowchart LR
    Scan["os.scandir()\n+ SQLite3 Index"] --> Size["Tier 1\nExact Byte Size"]
    Size --> Edge["Tier 2\n16 KiB Head/Tail"]
    Edge --> Hash["Tier 3\nStreaming SHA-256"]
    Hash --> Out["HTML / MD / CSV / JSON\n(Full 64-char hashes)"]
    style Hash fill:#18181B,stroke:#FF5520,stroke-width:1.5px,color:#F4F4F5
```

---

## AI Context Bundler (`.aibundle` v1)

Deterministic codebase packaging compiler for LLMs and coding agents:

- **Zero truncation:** Selected files are included intact with no middle-slicing.
- **Priority knapsack budgets:** Strict ceilings (`32k`, `64k`, `128k`, `200k`, `1M`, or Unlimited).
- **Syntax-preserving secret masking:** Shannon entropy scanners and regexes replace secrets with `[REDACTED]` without breaking file syntax.
- **Structural outlining:** AST signature extraction for Python, TypeScript, Go, Rust, Java, and C++.

---

## Offline Markdown Studio

- **Dual-pane GFM preview:** Live split-view or full-screen rendering without internet access.
- **Offline math & diagrams:** Embedded KaTeX formulas and Mermaid diagrams.
- **Multi-format export:** Markdown (`.md`), PDF (`.pdf`, with LibreOffice), and Word (`.docx`) with Light/Dark print styles.

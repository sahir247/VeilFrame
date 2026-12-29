# VeilFrame documentation

Start with the [README](../README.md), [release notes](../RELEASE_NOTES.md), [architecture](../ARCHITECTURE.md), [roadmap](../ROADMAP.md), [security policy](../SECURITY.md) or [third-party notices](../THIRD_PARTY_LICENSES.md).

## Feature & User Guides

- [Android Workspaces & Studios](guides/ANDROID_WORKSPACES.md) — 17 routes, 24 PDF tools, HTML viewer guide, QR Studio, Audio Extractor/Mixer, launcher icons
- [Downloads, Models & Build Guide](guides/MODELS_AND_DOWNLOADS.md) — release packages, live-verified model URLs, build/test commands
- [Desktop GUI, CLI & Developer Tools](guides/DESKTOP_AND_CLI.md) — PySide6 GUI, CLI command reference, Folder Forensics, `.aibundle`, Markdown Studio
- [Privacy, Forensics & System Architecture](guides/PRIVACY_AND_ARCHITECTURE.md) — `QualityGate` pipeline, policy presets, manifest caveat, limitations

## Android 2.3.2

- [PR 47 overview](audits/PR47_DESCRIPTION.md) and [GitHub checks](https://github.com/sahir247/VeilFrame/pull/47/checks)
- [HTML import, QR styles and preview behaviour](../ARCHITECTURE.md#html-qr-and-playback-contracts)
- [Build configuration](../android/app/build.gradle.kts) and [dependency review](guides/runtime-optimization-and-dependency-matrix.md)
- [UI decisions](adr/0009-jetpack-compose-m3-expressive-architecture.md) and [architecture decision register](adr/README.md)
- [VeilNet training and evaluation](../training/veilnet_v3/README.md) and [OCRia licensing](guides/OCRIA_LICENSING_ARCHITECTURE.md)

## Engineering records

[Guides](guides/) cover design, build and model choices. [Computer vision notes](cv/) describe engine contracts. [Reports](reports/) and [audits](audits/) contain evidence at specific dates and revisions. Check their scope before applying measurements or open findings to another build. [Device validation samples](device_validation_artifacts/) and [documentation images](images/) accompany these records.

## Frozen calibration references

The [calibration archive](../calibration/v1.0/README.md) has a [manifest of fixed hashes](../calibration/v1.0/manifest.json). Its original report and summary use four paths relative to the historical workspace. The table resolves those paths without changing the recorded files.

| Path in the frozen reports | Repository location |
| --- | --- |
| `provenance_license_ledger.json` | [Provenance ledger](../research/vmaf/provenance/provenance_license_ledger.json) |
| `calibration_corpus/manifest.json` | [Corpus manifest](../calibration_corpus/manifest.json) |
| `vmaf_corpus_results.json` | [VMAF results](../research/vmaf/reports/vmaf_corpus_results.json) |
| `calibration_corpus/evidence/` | [Raw evidence](../calibration_corpus/evidence/) |

# Adobe Acrobat DC & Microsoft Office 16.0 REA Audit of VeilFrame PDF Tool Hub

**Date:** 2026-12-25  
**Scope:** Static shipped-artifact REA (`inspect_pe_resources`) on locally installed Windows Adobe Acrobat DC and Microsoft Office 16.0 binaries, plus read-only inspection of Acrobat DC's `AcroApp/ENU/*.aapp` workflow definitions and `PDF Optimizer/Mobile.optimize`, audited against VeilFrame's PDF Tool Hub (`ToolOperationRegistry.kt`, `PdfStudioComposeScreen.kt`, `PdfQuickToolController.kt`, `PdfQuickToolUiState.kt`, `PdfQuickToolOptions.kt`, `PdfQuickOperationExecutor.kt`).

> **Clean-room notice:** Only structural resource inventories, workflow taxonomy names, and optimization profile settings were inspected to identify functional bugs and missing controls in VeilFrame. No proprietary code, UI assets, or binaries were extracted or copied.

## 1. REA Evidence Ledger

| Artifact | Evidence ID | SHA-256 | Resources / Icons | Key Observed Structure |
|---|---|---|---|---|
| `C:\Program Files\Adobe\Acrobat DC\Acrobat\Acrobat.exe` | `ev_43f2634420380255ac7d3c911c053bf684864542c7c730a730f164f6ac6a6c90` | `4c6d471f834e4503...` | 49 / 2 | PE32+ (`machine=34404`), `TYPELIB`, `PNG`, `LIMITEDACCESSFEATURE` |
| `C:\Program Files\Microsoft Office\root\Office16\WINWORD.EXE` | `ev_8b748ecb9b1b5fd2cc329040dc5119eac066e3eedf2bdf868c71844a5edacf87` | `920f588877dad9d9...` | 223 / 13 | PE32+ (`machine=34404`), `EDPENLIGHTENEDAPPINFOID`, `LIMITEDACCESSFEATURE` |
| `C:\Program Files\Microsoft Office\root\Office16\POWERPNT.EXE` | `ev_74d696b5eb473a06c3895b38ac121f8a36af4fa5b953c877b4e65b1848690e62` | `9930780aef58f9e1...` | 250 / 11 | PE32+ (`machine=34404`), `EDPENLIGHTENEDAPPINFOID`, `LIMITEDACCESSFEATURE` |
| `C:\Program Files\Microsoft Office\root\Office16\EXCEL.EXE` | `ev_a51dd2178e3437375b149cd4e923348f9591c8d70cc1396ed321c9f17ccb6f83` | `3760cc65c19f087a...` | 1,227 / 27 | PE32+ (`machine=34404`), 15 `UIFILE` resources, `EDPENLIGHTENEDAPPINFOID` |
| `C:\Program Files\Microsoft Office\root\Office16\PDFREFLOW.EXE` | `ev_1bcc50f80aecb2054a26766076badfced563d8b9f86526700d560f743a1c1c40` | `fc073299f16ea079...` | 14 / 0 | Word's dedicated PDF-to-DOCX reflow binary (12 `RAW` resources) |

**Acrobat DC `AcroApp/ENU/*.aapp` workflows observed:**
- `Combine.aapp` (combine files, rearrange pages, thumbnails vs list), `Pages.aapp` (delete, rotate CCW/CW, extract, insert, replace, split)
- `CreatePDF.aapp` (`.docx`, `.xlsx`, `.pptx`, `.txt`, images), `Export.aapp` (Word, Excel, PowerPoint, RTF, Image)
- `OptimizePDF.aapp` + `CompressPDF.aapp` + `PDF Optimizer/Mobile.optimize` (`ConvertText: false`, `FlattenFormFields: false`, `DiscardBookmarks: false`, `ColorDownsampleAbove: 144 -> 96`, `Linearize: true`, `DoSubsetEmbeddedFonts: true`, `OptimizeContentStms: true`)
- `Protect.aapp` (password, `RemoveHiddenInfo`), `Redact.aapp` (redact, `SanitizeDocumentCmd`), `Certificates.aapp` (sign, timestamp, validate all)
- `Forms.aapp` / `FillSign.aapp`, `Stamp.aapp` (`BatesNumbering`, stamps), `Edit.aapp` (`Crop`, `HeaderFooter`, `Watermark`), `compare.aapp`, `Accessibility.aapp`, `ReadAloud.aapp`, `Standards.aapp` (`PDF/A`, `PDF/X`, `PDF/E`)
- **Action Wizard sequences (`Sequences/ENU/Action01..06.sequ`)**: `Action02`/`Action05` explicitly surface `Title`, `Author`, `Subject`, `Keywords` (confirming HUB-04); `Action03`/`Action06` run `RemoveHiddenInfo` (`RmAnnots`, `RmAttachments`, `RmBookmarks`, `RmDeletedContent`, `RmFormFields`, `RmHiddenLayers`, `RmHiddenText`, `RmLinksActionsJS`, `RmMetadata`).
- **Distiller presets (`Settings/*.joboptions`)**:
  - `Smallest File Size.joboptions`: `Color 100 dpi` (`DCTEncode`), `Gray 150 dpi`, `Mono 300 dpi`, `CompressObjects /All`, `SubsetFonts true`, `Optimize true`.
  - `Standard.joboptions`: `Color 300 dpi`, `Gray 300 dpi`, `Mono 1200 dpi`, `PassThroughJPEGImages true`, `EmbedAllFonts true`.
- **Conversion backend separation**: Acrobat DC ships `plug_ins/SaveAsNonPDF/Solid` (Solid Documents) for PDF → Office, and Office 16.0 ships `PDFREFLOW.EXE` (`13.5 MB`), `WWLIB.DLL` (`58.8 MB`), `OART.DLL` (`16.6 MB`), and `OARTODF.DLL` (`2.8 MB`). VeilFrame runs 100% offline on-device using PDFBox + OCRia-nano-1.5.2 / ML Kit + `StructuredDocxExporter` / `StructuredXlsxExporter`.

## 2. Five Concrete VeilFrame PDF Tool Hub Bugs Found & Fixed

| ID | Severity | Defect Observed in VeilFrame | Root Cause | Fix Applied |
|---|---|---|---|---|
| **HUB-01** | **P0 Crash / Broken Save** | Editing PDF metadata and tapping **"Save PDF Metadata"** threw `IllegalStateException("Unsupported quick export mode")`. | `PdfMetadataManager.updateMetadata(...)` had **zero** production callers; `QuickMode.METADATA` fell into `else -> error(...)` in `PdfQuickToolController.executeActiveOperation()`. | Added `QuickPdfRequest.Metadata` in `PdfQuickOperationExecutor.kt` wired to `metadataManager.updateMetadata(...)` and connected `QuickMode.METADATA` in `PdfQuickToolController.kt`. |
| **HUB-02** | **P1 Unsafe Default** | **Compress PDF** defaulted to **`compressImageOnly = true`** (destructive rasterization that wipes searchable text, vectors, forms, links, and bookmarks), contradicting both `PdfCompressor.kt` and Acrobat `Mobile.optimize` (`ConvertText: false`). | `PdfQuickToolUiState.compressImageOnly` initialized to `true`. | Changed default to **`false` (`Preserve structure`)**, added Acrobat-style quick presets (`Small 35%`, `Balanced 65%`, `High 85%`), and wired optional **Target size (MB)** directly to existing `PdfCompressor.compressPdfToTargetSizeStrict(...)`. |
| **HUB-03** | **P1 Broken Capability** | **`PDF to Image`** advertised `"Export WebP, PNG, or JPEG"` and `"dpi"`, but `PdfQuickOperationExecutor.kt` hardcoded **`ImageFormat.WEBP, dpi = 150, quality = 90`** with zero UI controls. | `QuickPdfRequest.PdfImages` carried no format or DPI parameters, and `PdfQuickToolComposeScreen.kt` rendered static text only. | Added `pdfToImageFormat` (`WebP`/`PNG`/`JPEG`) + `pdfToImageDpi` (`72`/`150`/`300`) chips in `PdfToImagePanel`, wired through `PdfQuickToolUiState`, `PdfQuickToolController`, and `QuickPdfRequest.PdfImages`. |
| **HUB-04** | **P1 Hidden Fields** | **`PDF Metadata`** read/wrote all 6 Info fields (`title`, `author`, `subject`, `keywords`, `creator`, `producer`) + 6 read-only properties, but `PdfMetadataPanel` only exposed `Title`, `Author`, and `Keywords`. | Omitted UI fields in `PdfQuickToolUiState.kt` / `PdfQuickToolOptions.kt` / `PdfQuickToolController.kt`. | Exposed all 6 editable fields (`Title`, `Author`, `Subject`, `Keywords`, `Creator`, `Producer`) plus a read-only Document Info summary (`pages`, `size`, `PDF version`, `encrypted`, dates). |
| **HUB-05** | **P1 Hidden Format** | **`doc_to_pdf`** supported `.docx`, `.xlsx`, **`.pptx`**, and `.txt` in `OfficeSourceFormat.kt` / `OfficeConverter.kt`, yet `ToolOperationRegistry.kt`, `strings.xml`, and `QuickMode.DOC_TO_PDF` advertised only `"Word / Excel"` — searching `"PowerPoint"` or `"pptx"` returned nothing. | Stale labels and synonyms after PPTX support was added. | Renamed to **`Office to PDF`** (`Convert DOCX, XLSX, PPTX & TXT to PDF`), added `powerpoint`/`pptx`/`slides`/`presentation`/`txt`/`text` synonyms, and added `sanitize`/`hidden info`/`target size` synonyms. |

## 3. Honest Remaining Gaps vs Acrobat DC / Office 16.0 (Roadmap)

Not implemented as stubs — explicitly documented as future work:
- **Document Compare** (`compare.aapp`): side-by-side text/visual diff between two PDFs.
- **Crop PDF Pages / Header & Footer / Bates Numbering** (`Edit.aapp`, `Stamp.aapp`).
- **PDF to PowerPoint (`.pptx`)** (`Export.aapp`) and **dedicated reflow engine** (`PDFREFLOW.EXE`-class multi-column reflow).
- **PDF/A & PDF/X validation/export** (`Standards.aapp`), **object stream / font subsetting & linearization** (`Mobile.optimize` `Linearize`, `DoSubsetEmbeddedFonts`, `OptimizeContentStms`).
- **Accessibility checker / Tagging / Read Aloud** (`Accessibility.aapp`, `ReadAloud.aapp`).
- **Trusted cryptographic timestamping & PDF signing UI** (`Certificates.aapp`): VeilFrame supports PKIX/CCA signature *verification* and visual ink stamps, not PKCS#12 cryptographic *signing* with TSA timestamps.
- **Non-PDF legacy binary formats** (`.doc`, `.xls`, `.ppt`, `.rtf`): remain explicitly unsupported; users are told to convert to OOXML first.

## 4. Limitations & Evidence Boundaries
- Only static PE resource metadata and plaintext `.aapp` / `.optimize` configuration files were inspected; proprietary C++ DLLs (`Acrobat.dll`, `AdobePDFL.dll`, `wwlib.dll`, `excel.exe` internals) were not disassembled or executed.
- All fixes in Section 2 are verified at source, JVM unit test, and lint level; full physical-device interactive testing of the newly exposed PDF Hub panels is tracked separately.

# PowerPoint & Office reference-rendering acceptance

Status: **verified runs executed against licensed Microsoft Office `16.0.20326.20498` (`POWERPNT.EXE`, `WINWORD.EXE`, `EXCEL.EXE`) on 2026-12-24/26** — Wave 16 eliminated the Slide 2 table-band tint delta (`30.56% → 0.69%`) and passed 36/36 `accent1..6` swatches; Wave 17 fixed PPTX Slide 3 dotted connectors (`4,596 → 1,903` ROI diff px, `-58.6%`), DOCX US Letter geometry + H1/run colors + underline + table shading/bold/white text, and XLSX custom currency formatId `164` (`$25.50`/`$1,507.00`); Wave 24 fixed DOCX `Heading2` `#595959 → #2F5496` (`Subtitle` style clobber) + `tblBorders` (`0.5 pt` `#000000`) and XLSX ECMA-376 `"general"` numeric right-alignment / boolean center-alignment; Wave 26 honored DOCX `word/styles.xml` heading sizes/weights/spacing, `docDefaults` line-spacing/table-row padding, and baseline-below-lineTop placement (`250,360 → 169,822` px, **`-32.2%`**). Exact full-page pixel identity is not achieved (font metrics + documented gaps below). Not a universal Office parity claim.

## Wave 26 measured run on physical ARM64 `CPH2767` (`3C161H0023500000`, Android 17 / API 37, base `68ec09d9` + Wave 26 edits)

- **`fixture_broad.docx` (Word `16.0.20326`, 150 DPI, `1275×1650`)**:
  - Root causes fixed in [OpenXmlDocumentParser.kt](../../android/app/src/main/java/com/veilframe/app/pdf/operations/OpenXmlDocumentParser.kt), [DocxToPdfRenderer.kt](../../android/app/src/main/java/com/veilframe/app/pdf/operations/DocxToPdfRenderer.kt), and [DocxStyledRunHelper.kt](../../android/app/src/main/java/com/veilframe/app/pdf/operations/DocxStyledRunHelper.kt):
    - Parsed `word/styles.xml` `docDefaults` (`w:sz`, `w:spacing/@w:after`, `w:spacing/@w:line` with `lineRule="auto"`) and `Heading1/2/3` (`w:sz` `20/16/14 pt`, `w:b` absent → regular weight matching Word `16.0`, `w:spacing` before/after), keeping explicit headings ahead of `Title`/`Subtitle` aliases.
    - Stopped forcing `isHeading -> bold` in `DocxStyledRunHelper.kt` and `OpenXmlDocumentParser.kt` when `word/styles.xml` defines the style without `<w:b/>` (legacy XML without `word/styles.xml` keeps bold headings).
    - Used `doc.defaultTableCellSpaceAfterPt` for ECMA-376 default table-row height (`24.0–24.5 pt` vs Word `24.5–25.0 pt`), fixed ECMA-376 default `spaceBeforePt = 0f` (was `4f`), and drew line baselines at `yPosition - fontSize` (was `yPosition`).
  - Expanded `OpenXmlDocumentParserTest.parsesQuotedCurrencyFormatAndDocxLayoutColorsShading` to assert `20/16/12 pt`, regular heading weight, heading spacing, `defaultTableCellSpaceAfterPt = 8f`, and `defaultLineSpacingMult = 278/240`.
  - Exact pixel diff vs Word `16.0`: **`250,360 → 169,822 / 2,103,750` px (`11.90% → 8.07%`, `-32.2%`)**, **`meanAbs 11.40 → 6.85` (`-39.9%`)**, `max = 255`.
  - Vertical band alignment (`pt` from top): `Heading1` `77.8` vs Word `78.2` (`-0.4 pt`), `Heading2 #1` `132.5` vs `132.5` (`0.0 pt`), `Bullet 2` `175.7` vs `176.2` (`-0.5 pt`), `Table header` `233.3–256.8` (`23.5 pt`) vs `225.1–249.1` (`24.0 pt`).
  - **Remaining gaps**: Helvetica vs Calibri glyph metrics and bullet left-indent.

## Wave 25 measured run on `emulator-5554` (`sdk_gphone64_x86_64`, API 37, `libndk_translation`, base `aa07fbb7` + Wave 25 edits)

- **`fixture_broad.xlsx` (Excel `16.0.20326`, 150 DPI, `1650×1275`)**:
  - Fixed in [SpreadsheetLayoutEngine.kt](../../android/app/src/main/java/com/veilframe/app/pdf/operations/SpreadsheetLayoutEngine.kt) and [XlsxToPdfRenderer.kt](../../android/app/src/main/java/com/veilframe/app/pdf/operations/XlsxToPdfRenderer.kt): when `respectSavedDimensions = true`, single-line non-wrapping rows whose font size fits `sheetFormatPr defaultRowHeight` now use `defaultRowHeight` (e.g. `14.4 pt`) instead of inflating to `20 pt`, while wrapped/rotated/tall/shaped rows continue growing cleanly. Added `spreadsheetFirstBaseline` symmetric vertical padding clamping (`0.5–4 pt`) so text stays centered with zero descender clipping inside `14.4 pt` rows.
  - Added regression test `savedPrintHonorsDefaultRowHeightForSingleLineRowsAndGrowsForWrappedRows` in `OfficeConverterFidelityTest.kt`.
  - Exact pixel diff vs Excel `16.0`: **`228,238 → 155,199 / 2,103,750` px (`10.85% → 7.38%`, `−32.0%`)**, **`meanAbs 8.67 → 5.90`**, `max = 255` (down from Wave 16 baseline `231,490` px, `11.00%`, `meanAbs 8.99`).
  - **Remaining gaps**: Helvetica vs Calibri glyph metrics, footer `"Approximate saved print layout"`, and physical ARM64 `CPH2767` re-capture (disconnected).

## Wave 24 measured runs on `emulator-5554` (`sdk_gphone64_x86_64`, API 37, `libndk_translation`, base `ebea5f15` + Wave 24 edits)

- **`fixture_broad.docx` (Word `16.0.20326`, 150 DPI, `1275×1650`)**:
  - Root cause found via PDF stream inspection: `OpenXmlDocumentParser.parseDocxStyleColors()` mapped `"subtitle" -> 2` unconditionally, so Word's built-in `Subtitle` (`#595959`) overwrote `Heading2` (`#2F5496`). Fixed so explicit `Heading1`/`Heading2`/`Heading3` take precedence over `Title`/`Subtitle` aliases regardless of XML order. Also parsed `w:tblPr/w:tblBorders` (`val="single"`, `sz="4"`, `color="auto"` → `0.5 pt` `#000000`) into `DocxTable` and applied it in `DocxToPdfRenderer.kt`.
  - PDF stream + visual check (`RASTER VERIFIED`): `Bulleted & Numbered Items` and `Styled Table with Merged Header` now emit exact `#2F5496` (`0.18431 0.32941 0.58824 rg`), and table borders emit `0.5 pt` `#000000` (`0 0 0 RG`).
  - Exact pixel diff vs Word `16.0`: `250,360 / 2,103,750` px (`11.90%`), `meanAbs = 11.40` (up slightly from `10.82` because `#000000` borders differ more sharply than `#C8C8C8` against Word's slightly vertically offset row baselines), `max = 255`. **Remaining gaps**: Helvetica vs Calibri font metrics and row-baseline offsets.
- **`fixture_broad.xlsx` (Excel `16.0.20326`, 150 DPI, `1650×1275`)**:
  - Fixed in `OpenXmlDocumentParser.kt`: default `Xf.align` changed from `"left"` to `"general"`, tracked separately via `ParsedXlsxStyles.rawHorizontal` and resolved *after* `formatter.format` (preserving `IllegalArgumentException` on invalid style indices) so numeric cells (`""`/`"n"` parsing as number) right-align, booleans/errors center-align, explicit `"left"` stays left, and downstream renderers never see `"general"`. Added regression test `xlsxGeneralAlignmentRightAlignsNumbersAndCentersBooleans` in `OpenXmlDocumentParserTest.kt`.
  - Visual check (`RASTER VERIFIED`): all numeric and currency cells (`12`, `8`, `20`, `5`, `45`, `$25.50`, `$42.00`, `$15.75`, `$110.00`, `$306.00`, `$336.00`, `$315.00`, `$550.00`, `$1,507.00`) now right-align, text cells remain left-aligned, and the banner remains centered.
  - Exact pixel diff vs Excel `16.0`: `228,238 / 2,103,750` px (`10.85%`), `meanAbs = 8.67` (was `8.69`), `max = 255`. **Remaining gaps**: taller row/padding heights (`14.4 pt` default rows), font metrics, and footer `"Approximate saved print layout"`.
- *Note*: physical ARM64 `CPH2767` was disconnected during Wave 24; these captures ran on `emulator-5554`.

## Wave 17 measured runs on physical ARM64 (`CPH2767`, `3C161H0023500000`, Android 17 / API 37, base `293917bb` + Wave 17 edits)

- **`fixture_broad.pptx` Slide 3 (dotted diagonal connector `prstDash="dot"` + `cap="sq"`)**:
  - Fixed in `PptxStrokeStyle.kt`: compensated `cap="sq"`/`"rnd"` stroke extension (`[0.05f, 3.95f]` instead of POI's `[1, 1]` which closed solidly) + unit test `PptxStrokeStyleTest.dotPatternCompensatesSquareAndRoundCapExtension`.
  - Full slide: `154,862 → 152,169` diff px (`7.47% → 7.34%`, `meanAbs 1.24 → 1.08`, `max = 255`).
  - Connector ROI `[980,700..1740,920]`: **`4,596 → 1,903` diff px (`-58.6%`)** (`>20` channel delta: **`4,139 → 1,675`, `-59.5%`**); visually crisp square dots matching PowerPoint `16.0.20326`.
  - Slides 1, 2, 4, 5, 6 unchanged (`1.49%`, `1.37%`, `2.01%`, `0.56%`, `0.37%`).
- **`fixture_broad.docx` (Word `16.0.20326`, 150 DPI)**:
  - Fixed in `OpenXmlDocumentParser.kt`, `DocxToPdfRenderer.kt` (`934` lines after extracting `DocxStyledRunHelper.kt` to stay `< 1,000` lines), and `OpenXmlDocumentParserTest.kt`.
  - Dimensions: **`1239×1752` (A4) → `1275×1650` (US Letter, matches Word `16.0`)**.
  - Visually verified (`RASTER VERIFIED`): Heading 1 `#2F5496`, bold, italic, underline, `#C00000` crimson text, `#4472C4` header row + white bold text, merged header `"Component & Metric"`, and `#E9EBF5` zebra row all render.
  - Exact pixel diff vs Word `16.0`: `250,360` px (`11.90%`), `meanAbs = 10.82`, `max = 255`. **Remaining gaps**: Heading 2/3 still render dark gray instead of `#2F5496` (Word `16.0` theme/style inheritance), Helvetica vs Calibri font metrics, and thinner gray borders.
- **`fixture_broad.xlsx` (Excel `16.0.20326`, 150 DPI, `1650×1275`)**:
  - Fixed in `XlsxValueFormatter.kt`: handles quoted single-char currency literals (`"$"#,##0.00` emitted as custom formatId `164`).
  - Full page: **`231,490 → 228,073` diff px (`11.00% → 10.84%`, `meanAbs 8.99 → 8.69`, `max = 255`)**.
  - Visually verified (`RASTER VERIFIED`): all currency values (`$25.50`, `$306.00`, `$42.00`, `$336.00`, `$15.75`, `$315.00`, `$110.00`, `$550.00`, `$1,507.00`) render cleanly with zero `[format 164 unsupported]` output. **Remaining gaps**: numeric cells left-aligned vs Excel right-alignment, slightly taller row/padding heights, thinner borders, and footer `"Approximate saved print layout"`.

## Wave 16 measured runs on physical ARM64 (`CPH2767`, `3C161H0023500000`, Android 17 / API 37, commit base `786253a7`)

- **Root-cause fix (`DrawingMlColorMath.kt` + `PptxTableStyle.kt`)**: DrawingML `a:tint` and `a:shade` were previously applied in sRGB instead of IEC 61966-2-1 linear RGB (`srgbToLinear`/`linearToSrgb`). Verified exact `0/255` channel match against PowerPoint `16.0.20326` on Office `accent1` (`#4472C4`):
  - `tint=20000`: `(233, 235, 245)` exact (was `(218, 227, 243)`)
  - `tint=40000`: `(207, 213, 234)` exact (was `(180, 199, 231)`)
  - `shade=15000`: `(23, 44, 81)` exact (was `(10, 17, 29)`)
  - Regression tests added in `PptxTableStyleTest.tintAndShadeOperateInLinearRgbMatchingPowerPoint16`; updated `PptxChartCacheTest` line 76 (`0x204060` `shade=50000` → `0x142c44`).
- **`fixture.pptx` (3 slides, `1920×1080`, `scripts/compare_pptx_reference.py`)**:
  - Slide 1 (shapes, rounded rect, rotated oval): `30,971 → 30,053` diff px (`1.49% → 1.45%`), `meanAbs = 2.43 → 2.41`, `max = 255` (oval outline delta eliminated; remaining diff is glyph metrics/AA).
  - Slide 2 (3×3 merged table): **`633,754 → 14,257` diff px (`30.56% → 0.69%`, −97.75%)**, `meanAbs = 4.16 → 0.74`, `max = 245`.
  - Slide 3 (triangle + flipped arrow): `18,034 → 13,795` diff px (`0.87% → 0.67%`), `meanAbs = 0.99 → 0.90`, `max = 255`.
- **`fixture_broad.pptx` (6 slides, `1920×1080`, SHA-256 `97d3ed3e399592f2154ad9005138a4730c34f3f051a9bc321446374daceba889`)**:
  - Slide 1 (shapes, star, flipped arrow, rotated oval): `30,802` px (`1.49%`), `meanAbs = 1.76`, `max = 255`.
  - Slide 2 (4×4 merged table, explicit fill, right alignment): `28,360` px (`1.37%`), `meanAbs = 1.56`, `max = 255`.
  - Slide 3 (gradient, dashed oval, shadow, connectors): `154,862` px (`7.47%`), `meanAbs = 1.24`, `max = 255` — **real gap found:** dotted diagonal connector (`prstDash`) rendered solid (`2,470` px `(255,255,255)` vs `(0,112,192)`), plus minor shadow feathering differences.
  - Slide 4 (bullets, bold/italic/underline/color, alignments): `41,711` px (`2.01%`), `meanAbs = 3.34`, `max = 255` (glyph metrics/spacing).
  - Slide 5 (36-swatch `accent1..6` tint/shade matrix): `11,616` px (`0.56%`), `meanAbs = 0.97`, **`difference_bounds_xyxy: [111, 67, 944, 105]`** — **0 differing pixels on all 36 swatches**.
  - Slide 6 (4-bar shape fallback — headless `AddChart` returned `E_FAIL`): `7,673` px (`0.37%`), `meanAbs = 0.53`, **`difference_bounds_xyxy: [113, 67, 820, 105]`** — **0 differing pixels on all shapes**.
- **`fixture_broad.docx` (Word `16.0.20326`, 150 DPI)**:
  - Reference `1275×1650` (US Letter) vs candidate `1239×1752` (A4) — **real gaps found:** `DocxToPdfRenderer` defaults to A4 rather than section `pgSz`, and omits heading theme color (`#2F5496`), run color/underline, header fill (`#4472C4`) + white text, and zebra shading (`#E9EBF5`). Structure, bold/italic, bullets, merged cell layout, and borders preserved.
- **`fixture_broad.xlsx` (Excel `16.0.20326`, 150 DPI, `1650×1275`)**:
  - `231,490` px (`11.00%`), `meanAbs = 8.99`, `max = 255` — **real gap found:** Excel saved `$#,##0.00` as custom formatId `164`, which rendered literally as `[format 164 unsupported]` and clipped cell widths; row margins/heights also shifted slightly. Merged banner, `#4472C4` header, `#E9EBF5` zebra, `#CFD5EA` totals, borders, bold, and cached formula totals (`306`, `336`, `315`, `550`, `45`, `1507`) matched visually.

## Initial measured run (2026-12-24, Wave 15 baseline)

- **Reference**: Microsoft PowerPoint `16.0` (`Windows NT 10.0.29639.0`), synthetic `fixture.pptx` (`40,633 B`, SHA-256 `86b6b62709ab644c7dd42bc931db1eb27d484a92450eec0d0ea8088f1c184608`), exported via `scripts/export_powerpoint_reference.ps1` at `1920×1080`.
- **Candidate**: VeilFrame Android (`emulator-5554`, `sdk_gphone64_x86_64`, API 37, `libndk_translation`, built from `26d47077` + Wave 15 `<a:spAutoFit/>` fix), captured via `OfficeRenderingDeviceTest#capturePowerPointReferenceCandidate`.
- **Real bug caught & fixed**: PowerPoint 16.0's default `AddTextbox` emits `<a:spAutoFit/>` with tight `cy` (`43.62 pt`), which previously triggered `OfficeTextEncodingException` under Android font metrics. Parsed `<a:spAutoFit/>` in `PptxShapeTransform` and passed `allowAutoFitOverflow` through `PptxToPdfRenderer` → `PptxTextLayout` while keeping fixed boxes fail-closed.
- **Comparison (`scripts/compare_pptx_reference.py`, no resampling/tolerance)**:
  - Slide 1 (shapes, rounded rect w/ border, rotated oval, bold Arial title): `30,971` differing pixels (`1.49%`), `meanAbsChErr = 2.43`, `max = 255` (glyph metrics + rotated oval outline color).
  - Slide 2 (3×3 table with merged header): `633,754` differing pixels (`30.56%`), `meanAbsChErr = 4.16`, `max = 245` (subtle `accent1` table-band tint mismatch; layout/merge/text positions aligned visually).
  - Slide 3 (triangle + horizontally flipped arrow + title): `18,034` differing pixels (`0.87%`), `meanAbsChErr = 0.99`, `max = 255` (font metrics + AA edges).

Use trusted, synthetic PPTX fixtures with no user data. Include isolated slides for CJK punctuation and mixed Latin, Mongolian connected words and column order, mirrored and nested nonuniform/sheared upright shapes, inherited text properties, vertical WordArt, crop/rotation, charts, tables and themes. Use the same fonts where licensing and platform support permit; record font substitutions separately. A whole deck must fit the current Android batch raster limit (32 million pixels); use small independent decks for larger corpora.

## Capture both renderers

1. On Windows with licensed PowerPoint, export the untouched fixture at 1920 pixels wide using `powershell -File scripts/export_powerpoint_reference.ps1 -Fixture fixture.pptx -Output reference`. Record the exact Office build and installed font versions alongside the manifest. Do not enable macros or external links. PowerPoint may apply its own export size limits; mismatched dimensions are rejected.
2. On the target Android device, install the exact candidate APK and test APK. Copy the identical fixture to the target app's external-files subdirectory `pptx_reference_inputs` (use the package ID from the installed build). Run the opt-in test `com.veilframe.app.pdf.operations.OfficeRenderingDeviceTest#capturePowerPointReferenceCandidate` with instrumentation arguments `pptxReferenceFixture=fixture.pptx` and `pptxReferenceCommit=<40-character tested commit>`. Pull the evidence folder printed as `VeilFrame.OfficeDevice`. Without the argument the test is skipped, not counted as reference acceptance. No PowerPoint installation or reference artifact is available in ordinary GitHub runners.
3. Run `python scripts/compare_pptx_reference.py reference candidate --report report.json`. The comparator validates source SHA-256, capture provenance fields, exact slide count, opaque PNG and native pixel dimensions. It performs no resampling, registration or tolerance-based pass. Exit 0 = exact pixel equality for all supplied slides, 1 = at least one different pixel, 2 = invalid input/capture. Report includes hashes, count/fraction of changed pixels, channel errors and changed region bounds. A manifest identifies the reported renderer; it is not a signed attestation.
4. Inspect diffs, distinguish font/platform rasterizer variation from genuine geometry/content differences, and retain reviewed reference images and reports with provenance. An exact match proves equality only for the supplied fixtures and versions. Pixel identity across arbitrary PowerPoint documents is not a general supported guarantee.

No baseline reference images are fabricated, and ordinary CI does not mark this acceptance step complete.

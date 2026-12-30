package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.poi.ss.usermodel.CellType

import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTOnOff
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFShape
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.xslf.usermodel.XSLFSimpleShape
import org.apache.poi.xslf.usermodel.XSLFPictureShape
import org.apache.poi.xslf.usermodel.XSLFGroupShape
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.sl.usermodel.Shape
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream


internal object XlsxToPdfRenderer {
    /**
     * Converts a XLSX spreadsheet sheet-by-sheet to PDF using a three-level export architecture:
     * - Level 1 (Natural-size): Single continuous page when width and height are <= 14,400 pt.
     * - Level 2 (Extended-size via /UserUnit): Single page with /UserUnit scaling for dimensions > 14,400 pt up to 75,000 pt.
     * - Level 3 (Lossless 2D Tiling): Row-major two-dimensional panel tiling with continuation banners and optional frozen columns.
     * Uses OpenXmlDocumentParser to execute offline on Android ART with zero Apache POI crashes.
     */
    internal suspend fun convertXlsxToPdf(owner: OfficeConverter, xlsxFile: File, pdfFile: File, context: android.content.Context,
        savedPrintLayout: Boolean = false) = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)

        val workbookData = OpenXmlDocumentParser.parseXlsx(xlsxFile)
        if (workbookData.sheets.isEmpty()) {
            throw IllegalStateException("Spreadsheet contains no readable sheets or is corrupted")
        }

        var pdf: PDDocument? = null
        var shapeOwner: OfficeShapedText? = null
        var mediaZip: java.util.zip.ZipFile? = null
        var imageCache: XlsxImageCache? = null

        try {
            pdf = PDDocument()
            if (workbookData.sheets.any { it.images.isNotEmpty() }) {
                val zip = java.util.zip.ZipFile(xlsxFile)
                mediaZip = zip
                imageCache = XlsxImageCache(zip, pdf)
            }

            val fontNormal = PDType1Font.HELVETICA
            val fontBold = PDType1Font.HELVETICA_BOLD
            val visibleFonts = OfficeVisibleFonts(context,pdf)
            val shaped = OfficeShapedText(context,pdf).also { shapeOwner = it }
            val shapedCells = SpreadsheetShapedCells(shaped,visibleFonts)
            // Unsupported glyphs outside the printed area must not prevent printing.
            val fontSelector: (PDFont,String) -> PDFont = { preferred,text ->
                try { visibleFonts.select(preferred,text) }
                catch (_: OfficeTextEncodingException) { preferred }
            }
            if (savedPrintLayout) pdf.documentInformation.subject = "Approximate saved Excel print layout; out-of-area charts omitted, unplaceable drawings rejected. No printer-exact guarantee."
            val limits = LayoutLimits(
                minPageWidth = 842f,
                minPageHeight = 595f,
                maxStandardCoord = 14400f,
                maxExtendedCoord = 75000f,
                maxTileWidth = 14400f,
                maxTileHeight = 14400f,
                maxTileWidthOverride = owner.maxPdfPageWidthOverride,
                maxTileHeightOverride = owner.maxPdfPageHeightOverride,
                forceStrategy = owner.forceExportStrategy,
                repeatFrozenColumnsInTiling = owner.repeatFrozenColumnsInTiling
            )

            val renderContext = currentCoroutineContext()
            val checkpoint: () -> Unit = { renderContext.ensureActive() }
            for ((sheetIdx, sheet) in workbookData.sheets.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (savedPrintLayout && !sheet.visible) continue
                if (savedPrintLayout && (sheet.charts.any { it.printsWithSheet } || sheet.unsupportedDrawings > 0)) {
                    require(sheet.unsupportedDrawings == 0) {
                        "Saved print layout contains unplaceable drawing objects; use full worksheet export"
                    }
                    // Reconstructed appendix charts would leak cached data outside
                    // a saved print range and add pages Excel never requested.
                    require(sheet.printSettings.area != null) {
                        "Saved print layout cannot locate charts without an explicit print area; use full worksheet export"
                    }
                    val areas = XlsxSavedPrintLayout.areas(
                        sheet.name,sheet.printSettings,sheet.rows,sheet.mergedRegions)
                    for (chart in sheet.charts.filter { it.printsWithSheet }) {
                        require(chart.printAreaAnchorTrusted || chart.drawingOffsets != null) {
                            "A saved chart intersects the print area or lacks a verifiable anchor; use full worksheet export"
                        }
                        // A chart wholly outside the selected area is omitted.
                        // An intersecting one is admitted later only when it can
                        // be painted at its exact cell-boundary anchor in one tile.
                    }
                }
                val maxCol = sheet.rows.maxOfOrNull { it.size } ?: 0
                if (maxCol == 0 && sheet.mergedRegions.isEmpty() && sheet.charts.isEmpty() && sheet.images.isEmpty() &&
                    sheet.unsupportedDrawings == 0 && !(savedPrintLayout && sheet.printSettings.area != null)) continue // Empty sheet

                val notes = buildList {
                    if (sheet.cachedFormulaCount > 0) add("cached formulas; not recalculated")
                    if (sheet.uncachedFormulaCount > 0) add("uncached formulas left blank")
                    if (sheet.unsupportedConditionalRules > 0) add("conditional formatting partial")
                    if (sheet.charts.isNotEmpty()) add("cached charts follow")
                    if (sheet.unsupportedDrawings > 0) add("some drawing objects unsupported")
                }
                val displayedSheet = if (notes.isEmpty()) sheet else sheet.copy(name = sheet.name + " [" + notes.joinToString("; ") + "]")
                if (savedPrintLayout && (maxCol > 0 || sheet.mergedRegions.isNotEmpty() || sheet.images.isNotEmpty() || sheet.printSettings.area != null)) {
                    renderSavedPrintSheet(pdf, sheet, sheetIdx, fontNormal, limits, checkpoint, fontSelector, shapedCells, imageCache)
                } else if (maxCol > 0 || sheet.mergedRegions.isNotEmpty() || sheet.images.isNotEmpty()) {
                val plan = SpreadsheetLayoutEngine.createExportPlan(displayedSheet, sheetIdx, fontNormal, limits, fontSelector,shapedCells::measure,shapedCells::measureWidth)
                require(pdf.numberOfPages.toLong() + maxOf(1, plan.tiles.size) <= SpreadsheetGeometry.MAX_PAGES) {
                    "Workbook exceeds PDF page budget"
                }

                when (plan.strategy) {
                    ExportStrategy.NATURAL_SIZE -> {
                        renderNaturalOrExtendedSheet(
                            pdf = pdf,
                            plan = plan,
                            fontNormal = fontNormal,
                            fontBold = fontBold,
                            limits = limits,
                            isExtended = false,
                            checkpoint = checkpoint, shapedCells = shapedCells,
                            images = sheet.images, imageCache = imageCache,
                        )
                    }
                    ExportStrategy.EXTENDED_SIZE -> {
                        renderNaturalOrExtendedSheet(
                            pdf = pdf,
                            plan = plan,
                            fontNormal = fontNormal,
                            fontBold = fontBold,
                            limits = limits,
                            isExtended = true,
                            checkpoint = checkpoint, shapedCells = shapedCells,
                            images = sheet.images, imageCache = imageCache,
                        )
                    }
                    ExportStrategy.TILED -> {
                        renderTiledSheet(
                            pdf = pdf,
                            plan = plan,
                            fontNormal = fontNormal,
                            fontBold = fontBold,
                            limits = limits,
                            checkpoint = checkpoint, shapedCells = shapedCells,
                            images = sheet.images, imageCache = imageCache,
                        )
                    }
                }
                }
                if (!savedPrintLayout) for (chart in sheet.charts)
                    XlsxChartPdfRenderer.renderCachedSpreadsheetChart(pdf, sheet.name, chart, checkpoint,shapedCells)
                if (sheet.unsupportedDrawings > 0 && maxCol == 0 && sheet.mergedRegions.isEmpty()) {
                    require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
                    val page = PDPage(PDRectangle(842f, 595f))
                    pdf.addPage(page)
                    PDPageContentStream(pdf, page).use { stream ->
                        shapedCells.label(page,stream,sheet.name + ": unsupported drawing objects",30f,550f,12f,782f,bold=true)
                    }
                }
            }

            require(pdf.numberOfPages > 0) {
                if (savedPrintLayout) "No visible printable worksheets in saved print layout"
                else "Workbook contains no printable worksheet content"
            }
            require(pdf.numberOfPages <= SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
            shaped.append(checkpoint)
            OfficePdfSharedHelpers.publishOfficePdf(pdf, pdfFile) { shaped.verify(it,checkpoint) }
        } finally {
            try { imageCache?.close() } finally {
                try { mediaZip?.close() } finally {
                    try { shapeOwner?.close() } finally { pdf?.close() }
                }
            }
        }
    }

    private fun renderSavedPrintSheet(pdf: PDDocument, sheet: OpenXmlDocumentParser.XlsxSheetData, index: Int,
        font: PDType1Font, limits: LayoutLimits, checkpoint: () -> Unit,
        fontSelector: (PDFont,String) -> PDFont, shapedCells: SpreadsheetShapedCells,
        imageCache: XlsxImageCache? = null) {
        val settings = sheet.printSettings
        val areas = XlsxSavedPrintLayout.areas(sheet.name, settings, sheet.rows, sheet.mergedRegions)
        val titles = XlsxSavedPrintLayout.titles(sheet.name, settings)
        val requiredRows = maxOf(sheet.rows.size, areas.maxOf { it.lastRow } + 1, (titles.rows?.last ?: -1) + 1)
        val requiredCols = maxOf(sheet.rows.maxOfOrNull { it.size } ?: 0, areas.maxOf { it.lastCol } + 1,
            (titles.columns?.last ?: -1) + 1)
        require(requiredRows.toLong() * requiredCols <= SpreadsheetGeometry.MAX_GRID_CELLS) { "Print area exceeds layout budget" }
        val rows = List(requiredRows) { r ->
            val existing = sheet.rows.getOrNull(r).orEmpty()
            if (r == requiredRows - 1 && existing.size < requiredCols)
                existing + List(requiredCols - existing.size) { "" } else existing
        }
        val layout = SpreadsheetLayoutEngine.buildSheetLayout(sheet.copy(rows = rows,
            styles = sheet.styles.copy(showGridLines = settings.gridLines)), index, font, limits,
            respectSavedDimensions = true, fontSelector = fontSelector,shapedHeight = shapedCells::measure,shapedWidth = shapedCells::measureWidth)
        val plans = areas.map { XlsxSavedPrintLayout.plan(layout, it, settings, titles) }
        val anchoredCharts = sheet.charts.filter { chart -> chart.printsWithSheet &&
            areas.any { XlsxSavedPrintLayout.chartMayIntersectPrintArea(chart.sourceAnchor,it) }
        }.map { chart ->
            val placement = XlsxAnchoredChartRenderer.locate(chart,layout,plans)
            require(placement != null) {
                "A saved chart intersects the print area but cannot fit on one complete printable tile; use full worksheet export"
            }
            chart to placement
        }
        require(plans.sumOf { it.tiles.size.toLong() } + pdf.numberOfPages <= SpreadsheetGeometry.MAX_PAGES) {
            "Saved print areas exceed PDF page budget"
        }
        val merges = SpreadsheetMergeIndex(layout.rowCount, layout.colCount, layout.mergedRegions)
        val sheetPages = plans.sumOf { it.tiles.size }
        var sheetPageNumber = 0
        for ((planIndex,plan) in plans.withIndex()) for ((tileIndex,tile) in plan.tiles.withIndex()) {
            sheetPageNumber++
            checkpoint()
            require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
            val rowRange = tile.first
            val colRange = tile.second
            val tableW = colRange.sumOf { layout.colWidths[it].toDouble() }.toFloat()
            val tableH = rowRange.sumOf { layout.rowHeights[it].toDouble() }.toFloat()
            val left = plan.left + if (settings.centerHorizontal) (plan.contentWidth - tableW * plan.scale) / 2f else 0f
            val top = plan.height - plan.top - if (settings.centerVertical) (plan.contentHeight - tableH * plan.scale) / 2f else 0f
            val page = PDPage(PDRectangle(plan.width, plan.height))
            pdf.addPage(page)
            PDPageContentStream(pdf, page).use { stream ->
                stream.saveGraphicsState()
                try {
                    stream.transform(Matrix(plan.scale, 0f, 0f, plan.scale, left, top))
                    val xs = mutableMapOf<Int,Float>()
                    val ys = mutableMapOf<Int,Float>()
                    var runningX = 0f; var runningY = 0f
                    for (c in colRange) { xs[c] = runningX; runningX += layout.colWidths[c] }
                    for (r in rowRange) { ys[r] = -runningY; runningY += layout.rowHeights[r] }
                    fun x(c: Int) = xs.getValue(c)
                    fun y(r: Int) = ys.getValue(r)
                    for (r in rowRange) {
                        checkpoint()
                        for (c in colRange) {
                            if (merges.at(r,c) >= 0) continue
                            drawCellChunk(stream, x(c), y(r), layout.colWidths[c], layout.rowHeights[r],
                                layout.rowWrappedLines[r][c], font, limits.fontSizeCell, limits.lineHeight, layout.cellStyles.at(r,c),
                                fontOverride = layout.fontAt(r,c,font),shapedCells = shapedCells,page = page,
                                coordinateScale = plan.scale,offsetX = left,offsetY = top,savedPrint = true,
                                richRuns = layout.richRunsAt(r, c), wrapEnabled = layout.cellStyles.at(r, c).wrapText)
                        }
                    }
                    for (geom in layout.mergedGeometries) {
                        if (rowRange.none { it in geom.firstRow..geom.lastRow } ||
                            colRange.none { it in geom.firstCol..geom.lastCol }) continue
                        require((geom.firstRow..geom.lastRow).all { it in ys } &&
                            (geom.firstCol..geom.lastCol).all { it in xs }) {
                            "Saved print boundary cuts through a merged cell; use content-preserving export"
                        }
                        drawCellChunk(stream, x(geom.firstCol), y(geom.firstRow), geom.totalWidth, geom.totalHeight,
                            geom.wrappedLines, font, limits.fontSizeCell, limits.lineHeight,
                            layout.cellStyles.at(geom.firstRow,geom.firstCol),
                            fontOverride = layout.fontAt(geom.firstRow,geom.firstCol,font),shapedCells = shapedCells,page = page,
                            coordinateScale = plan.scale,offsetX = left,offsetY = top,savedPrint = true,
                            richRuns = layout.richRunsAt(geom.firstRow, geom.firstCol),
                            wrapEnabled = layout.cellStyles.at(geom.firstRow, geom.firstCol).wrapText)
                    }
                    if (imageCache != null && sheet.images.isNotEmpty()) {
                        XlsxImagePdfRenderer.drawImagesForRegion(
                            stream = stream,
                            cache = imageCache,
                            images = sheet.images,
                            layout = layout,
                            visibleRows = rowRange,
                            visibleCols = colRange,
                            pdfOriginX = 0f,
                            pdfOriginY = 0f,
                            savedPrintOnly = true,
                            checkpoint = checkpoint,
                        )
                    }
                    renderSpreadsheetEdges(stream, layout, merges, rowRange, colRange, { y(it) },
                        { y(it) - layout.rowHeights[it] }, { x(it) }, true, true, checkpoint)
                    for ((chart,placement) in anchoredCharts) if (placement.plan == planIndex && placement.tile == tileIndex) {
                        checkpoint()
                        XlsxAnchoredChartRenderer.draw(stream,chart,placement,checkpoint,pdf) { value,x,y,size,width ->
                            shapedCells.label(page,stream,value,x,y,size,width,
                                coordinateScale=plan.scale,offsetX=left,offsetY=top)
                        }
                    }
                    if (settings.printHeadings) {
                        // Inverse font scaling keeps heading glyphs 8 pt even
                        // when cells use an explicitly saved 10-400% print scale.
                        val titleSize = 8f / plan.scale
                        val topY = 6f / plan.scale
                        stream.setNonStrokingColor(65,70,76)
                        for (c in colRange) {
                            checkpoint()
                            val label = SpreadsheetLayoutEngine.colIndexToRef(c)
                            val width = font.getStringWidth(label) * titleSize / 1000f
                            val cx = x(c) + (layout.colWidths[c] - width)/2f
                            stream.beginText(); stream.setFont(font, titleSize)
                            stream.newLineAtOffset(cx, topY)
                            OfficePdfSharedHelpers.showSpreadsheetText(stream,label,font); stream.endText()
                        }
                        for (r in rowRange) {
                            checkpoint()
                            val label = (r+1).toString()
                            val width = font.getStringWidth(label) * titleSize / 1000f
                            val rightEdge = -5f/plan.scale
                            val baseline = y(r) - layout.rowHeights[r]/2f - titleSize/3f
                            stream.beginText(); stream.setFont(font, titleSize)
                            stream.newLineAtOffset(rightEdge-width,baseline)
                            OfficePdfSharedHelpers.showSpreadsheetText(stream,label,font); stream.endText()
                        }
                    }
                } finally { stream.restoreGraphicsState() }
                drawSavedPrintHeaderFooter(stream, settings, plan, sheet.name, sheetPageNumber, sheetPages,page,shapedCells)
                if (plan.bottom >= 12f) {
                    stream.setNonStrokingColor(130, 136, 144)
                    stream.beginText(); stream.setFont(font, 7f); stream.newLineAtOffset(plan.left, 5f)
                    val note = if (settings.unsupportedFeatures || sheet.unsupportedConditionalRules > 0 ||
                        sheet.unsupportedDrawings > 0 || sheet.charts.isNotEmpty()) " - some features reconstructed or omitted" else ""
                    OfficePdfSharedHelpers.showSpreadsheetText(stream, "Approximate saved print layout" + note, font); stream.endText()
                }
            }
        }
    }

    private fun drawSavedPrintHeaderFooter(stream: PDPageContentStream, settings: XlsxSavedPrintSettings,
        plan: XlsxSavedPrintLayout.Plan, sheet: String, page: Int, pages: Int,pdfPage: PDPage,shapedCells: SpreadsheetShapedCells) {
        val print = settings.headerFooter
        val numbered = when (settings.setup["useFirstPageNumber"]) {
            null, "", "0", "false" -> false
            "1", "true" -> true
            else -> throw IllegalArgumentException("Invalid Excel first-page-number flag")
        }
        val firstPage = if (numbered) settings.setup["firstPageNumber"]?.toIntOrNull()
            ?: throw IllegalArgumentException("Missing Excel first page number") else 1
        require(firstPage in 1..999_999 && firstPage.toLong() + pages - 1 <= 999_999L) {
            "Excel printed page number exceeds supported budget"
        }
        val printedPage = firstPage + page - 1
        fun draw(raw: String, header: Boolean) {
            if (raw.isEmpty()) return
            require(print.alignWithMargins) {
                "Unaligned Excel header/footer margins are not reproducible; use full worksheet export"
            }
            val sections = XlsxPrintHeaderFooter.expand(raw, sheet, printedPage, pages)
            // OOXML defaults scaleWithDoc and alignWithMargins to true.
            // Excel scales the header font along with worksheet print scale.
            val fontSize = if (print.scaleWithDoc) 9f*plan.scale else 9f
            require(fontSize.isFinite() && fontSize in 0.75f..36f) {
                "Saved header/footer font scaling exceeds supported physical geometry"
            }
            val edge = if (header) "header" else "footer"
            val marginInches = settings.margins[edge]?.toFloatOrNull() ?: 0.3f
            require(marginInches.isFinite() && marginInches in 0f..20f) { "Invalid saved $edge margin" }
            val y = if (header) plan.height - marginInches*72f - fontSize else marginInches*72f
            require(if (header) y >= plan.height - (plan.top - plan.headingTop) + 4f
                    else y + fontSize + 2f <= plan.bottom) {
                "Saved $edge collides with worksheet content; use full worksheet export"
            }
            val zone = plan.contentWidth / 3f
            for ((i,value) in listOf(sections.left, sections.center, sections.right).withIndex()) {
                if (value.isEmpty()) continue
                shapedCells.label(pdfPage,stream,value,plan.left+i*zone+4f,y,fontSize,zone-8f,
                    alignment=when(i) { 1 -> "center"; 2 -> "right"; else -> "left" })
            }
        }
        draw(print.headerFor(page, printedPage), true)
        draw(print.footerFor(page, printedPage), false)
    }


    private fun renderNaturalOrExtendedSheet(
        pdf: PDDocument,
        plan: ExportPlan,
        fontNormal: PDType1Font,
        fontBold: PDType1Font,
        limits: LayoutLimits,
        isExtended: Boolean,
        checkpoint: () -> Unit, shapedCells: SpreadsheetShapedCells,
        images: List<XlsxEmbeddedImage> = emptyList(),
        imageCache: XlsxImageCache? = null,
    ) {
        val layout = plan.sheetLayout
        val mergeIndex = SpreadsheetMergeIndex(layout.rowCount, layout.colCount,
            layout.mergedGeometries.map { it.range })
        fun addPage(page: PDPage) {
            checkpoint()
            require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
            pdf.addPage(page)
        }
        val page = PDPage(PDRectangle(plan.pageWidth, plan.pageHeight))
        if (isExtended && plan.userUnit > 1f) page.setUserUnit(plan.userUnit)
        addPage(page)
        PDPageContentStream(pdf, page).use { stream ->
            if (isExtended && plan.userUnit > 1f) {
                stream.transform(Matrix.getScaleInstance(1f / plan.userUnit, 1f / plan.userUnit))
            }
            val naturalHeight = layout.naturalPageHeight
            shapedCells.label(page,stream,"Spreadsheet: ${layout.name}",limits.margin,naturalHeight-limits.margin+12f,
                12f,layout.naturalPageWidth-2*limits.margin,bold=true,coordinateScale=1f/plan.userUnit)
            val tableTop = naturalHeight - limits.margin - 20f
            fun rowTop(row: Int) = tableTop - layout.rowY[row]
            for (r in 0 until layout.rowCount) {
                checkpoint()
                val top = rowTop(r)
                val height = layout.rowHeights[r]
                require(top - height >= limits.margin - 0.1f) { "Natural worksheet exceeds page geometry" }
                for (c in 0 until layout.colCount) {
                    if (mergeIndex.at(r, c) >= 0) continue
                    drawCellChunk(stream, layout.colX[c], top, layout.colWidths[c], height,
                        layout.rowWrappedLines[r][c], fontNormal, limits.fontSizeCell, limits.lineHeight,
                        layout.cellStyles.at(r, c), fontOverride = layout.fontAt(r,c,fontNormal),
                        shapedCells = shapedCells,page = page,coordinateScale = 1f/plan.userUnit,
                        richRuns = layout.richRunsAt(r, c))
                }
            }
            for (geom in layout.mergedGeometries) {
                checkpoint()
                drawCellChunk(stream, layout.colX[geom.firstCol], rowTop(geom.firstRow),
                    geom.totalWidth, geom.totalHeight, geom.wrappedLines,
                    fontNormal, limits.fontSizeCell, limits.lineHeight,
                    layout.cellStyles.at(geom.firstRow, geom.firstCol),
                    fontOverride = layout.fontAt(geom.firstRow,geom.firstCol,fontNormal),
                    shapedCells = shapedCells,page = page,coordinateScale = 1f/plan.userUnit,
                    richRuns = layout.richRunsAt(geom.firstRow, geom.firstCol))
            }
            if (imageCache != null && images.isNotEmpty() && layout.colCount > 0 && layout.rowCount > 0) {
                XlsxImagePdfRenderer.drawImagesForRegion(
                    stream = stream,
                    cache = imageCache,
                    images = images,
                    layout = layout,
                    visibleRows = (0 until layout.rowCount).toList(),
                    visibleCols = (0 until layout.colCount).toList(),
                    pdfOriginX = layout.colX[0],
                    pdfOriginY = tableTop,
                    savedPrintOnly = false,
                    checkpoint = checkpoint,
                )
            }
            renderSpreadsheetEdges(stream, layout, mergeIndex, 0 until layout.rowCount,
                (0 until layout.colCount).toList(), { rowTop(it) },
                { rowTop(it) - layout.rowHeights[it] }, { layout.colX[it] },
                true, true, checkpoint)
        }
    }

    private fun renderTiledSheet(
        pdf: PDDocument,
        plan: ExportPlan,
        fontNormal: PDType1Font,
        fontBold: PDType1Font,
        limits: LayoutLimits,
        checkpoint: () -> Unit, shapedCells: SpreadsheetShapedCells,
        images: List<XlsxEmbeddedImage> = emptyList(),
        imageCache: XlsxImageCache? = null,
    ) {
        val layout = plan.sheetLayout
        val mergeIndex = SpreadsheetMergeIndex(layout.rowCount, layout.colCount,
            layout.mergedGeometries.map { it.range })
        val margin = limits.margin

        for (tile in plan.tiles) {
            checkpoint()
            require(pdf.numberOfPages < SpreadsheetGeometry.MAX_PAGES) { "Workbook exceeds PDF page budget" }
            val pageBounds = PDRectangle(tile.tilePageWidth, tile.tilePageHeight)
            val page = PDPage(pageBounds)
            pdf.addPage(page)
            PDPageContentStream(pdf, page).use { contentStream ->

                val pageW = tile.tilePageWidth
                val pageH = tile.tilePageHeight

                // 1. Title Banner
                val startColRef = SpreadsheetLayoutEngine.colIndexToRef(tile.colGroup.startCol)
                val endColRef = SpreadsheetLayoutEngine.colIndexToRef(tile.colGroup.endCol)
                val startRowDisplay = tile.rowGroup.startRow + 1
                val endRowDisplay = tile.rowGroup.endRow + 1
                val panelNum = tile.colGroup.groupIndex + 1
                val totalPanels = tile.colGroup.totalGroups

                val headerText = "Spreadsheet: ${layout.name} | Rows $startRowDisplay–$endRowDisplay | Columns $startColRef–$endColRef | Panel $panelNum of $totalPanels"

                shapedCells.label(page,contentStream,headerText,margin,pageH-margin+10f,11f,pageW-2*margin,bold=true)

                // 2. Horizontal Continuation Banners
                val topOffset = margin + 14f
                if (tile.colGroup.hasLeftContinuation) {
                    val prevColRef = SpreadsheetLayoutEngine.colIndexToRef(tile.colGroup.startCol - 1)
                    contentStream.beginText()
                    contentStream.setFont(fontBold, 9f)
                    contentStream.newLineAtOffset(margin, pageH - topOffset)
                    OfficePdfSharedHelpers.showSpreadsheetText(contentStream, "Continued from $prevColRef <-", fontBold)
                    contentStream.endText()
                }
                if (tile.colGroup.hasRightContinuation) {
                    val nextColRef = SpreadsheetLayoutEngine.colIndexToRef(tile.colGroup.endCol + 1)
                    contentStream.beginText()
                    contentStream.setFont(fontBold, 9f)
                    val rightText = "Continues right -> $nextColRef"
                    val textW = try { fontBold.getStringWidth(rightText) / 1000f * 9f } catch (_: Exception) { rightText.length * 5f }
                    contentStream.newLineAtOffset(pageW - margin - textW, pageH - topOffset)
                    OfficePdfSharedHelpers.showSpreadsheetText(contentStream, rightText, fontBold)
                    contentStream.endText()
                }

                // 3. Down Continuation Banner
                if (tile.rowGroup.hasDownContinuation) {
                    val nextRowDisplay = tile.rowGroup.endRow + 2
                    contentStream.beginText()
                    contentStream.setFont(fontBold, 9f)
                    contentStream.newLineAtOffset(margin, margin - 14f)
                    OfficePdfSharedHelpers.showSpreadsheetText(contentStream, "Continues down v Row $nextRowDisplay", fontBold)
                    contentStream.endText()
                }

                // 4. Calculate Column Positions on this tile
                val colsToDraw = mutableListOf<Int>()
                if (tile.colGroup.frozenCols.isNotEmpty()) {
                    colsToDraw.addAll(tile.colGroup.frozenCols)
                }
                colsToDraw.addAll(tile.colGroup.activeCols)

                val tileColX = mutableMapOf<Int, Float>()
                var runningX = margin
                for (c in colsToDraw) {
                    tileColX[c] = runningX
                    runningX += layout.colWidths[c]
                }

                // 5. Calculate row vertical positions on this tile
                val rowsOnTile = (tile.rowGroup.startRow..tile.rowGroup.endRow).toList()
                val rowTopMap = mutableMapOf<Int, Float>()
                val rowBottomMap = mutableMapOf<Int, Float>()
                val rowHeightMap = mutableMapOf<Int, Float>()
                var yPosition = pageH - margin - 22f

                for (rIdx in rowsOnTile) {
                    val rowHeight = if (tile.rowGroup.linesInStartRow != -1) {
                        tile.rowGroup.groupTableHeight
                    } else {
                        layout.rowHeights[rIdx]
                    }
                    rowTopMap[rIdx] = yPosition
                    rowBottomMap[rIdx] = yPosition - rowHeight
                    rowHeightMap[rIdx] = rowHeight
                    yPosition -= rowHeight
                }

                // 6. Draw unmerged cells
                for (rIdx in rowsOnTile) {
                    checkpoint()
                    val cellTop = rowTopMap[rIdx]!!
                    val cellH = rowHeightMap[rIdx]!!
                    val rowLines = layout.rowWrappedLines[rIdx]

                    for (colIndex in colsToDraw) {
                        // Skip cells that belong to any merged region
                        if (mergeIndex.at(rIdx, colIndex) >= 0) {
                            continue
                        }

                        val cellLeft = tileColX[colIndex] ?: margin
                        val cellW = layout.colWidths[colIndex]
                        val fullLines = rowLines[colIndex]
                        val chunkLines = if (tile.rowGroup.linesInStartRow != -1) {
                            if (fullLines.isNotEmpty() && tile.rowGroup.startLineOfStartRow < fullLines.size) {
                                fullLines.subList(
                                    tile.rowGroup.startLineOfStartRow,
                                    minOf(fullLines.size, tile.rowGroup.startLineOfStartRow + tile.rowGroup.linesInStartRow)
                                )
                            } else {
                                emptyList()
                            }
                        } else {
                            fullLines
                        }

                        drawCellChunk(
                            contentStream = contentStream,
                            cellLeft = cellLeft,
                            cellTop = cellTop,
                            cellW = cellW,
                            cellH = cellH,
                            chunkLines = chunkLines,
                            fontNormal = fontNormal,
                            fontSizeCell = limits.fontSizeCell,
                            lineHeight = limits.lineHeight,
                            style = layout.cellStyles.at(rIdx, colIndex),
                            completeCell = tile.rowGroup.linesInStartRow == -1,
                            fontOverride = layout.fontAt(rIdx,colIndex,fontNormal),shapedCells = shapedCells,page = page,
                            richRuns = if (tile.rowGroup.linesInStartRow == -1) layout.richRunsAt(rIdx, colIndex) else null,
                        )
                    }
                }

                // 7. Draw merged cell geometries that intersect this tile
                for (geom in layout.mergedGeometries) {
                    checkpoint()
                    if (geom.lastRow < tile.rowGroup.startRow || geom.firstRow > tile.rowGroup.endRow) continue
                    val visCols = colsToDraw.filter { it in geom.firstCol..geom.lastCol }
                    val visRows = rowsOnTile.filter { it in geom.firstRow..geom.lastRow }
                    if (visCols.isEmpty() || visRows.isEmpty()) continue

                    val sliceLeft = tileColX[visCols.first()]!!
                    val sliceRight = tileColX[visCols.last()]!! + layout.colWidths[visCols.last()]
                    val sliceWidth = sliceRight - sliceLeft
                    val sliceTop = rowTopMap[visRows.first()]!!
                    val sliceBottom = rowBottomMap[visRows.last()]!!
                    val sliceHeight = sliceTop - sliceBottom
                    val style = layout.cellStyles.at(geom.firstRow, geom.firstCol)
                    val font = layout.fontAt(geom.firstRow,geom.firstCol,fontNormal)
                    val cellSize = style.fontSizePt ?: limits.fontSizeCell
                    val cellLeading = limits.lineHeight * cellSize / limits.fontSizeCell
                    fillSpreadsheetCell(contentStream, sliceLeft, sliceTop, sliceWidth, sliceHeight, style)

                    val isLeftTrueEdge = (visCols.first() == geom.firstCol)
                    val isTopTrueEdge = (visRows.first() == geom.firstRow && tile.rowGroup.startLineOfStartRow == 0)

                    // Text rendering: only on anchor slice to prevent duplicate text across panels
                    val isAnchor = (isLeftTrueEdge && isTopTrueEdge && geom.firstCol in tile.colGroup.activeCols)
                    if (isAnchor && geom.wrappedLines.isNotEmpty() &&
                        (style.textRotation != 0 || needsOfficeShaping(geom.text))) {
                        drawCellChunk(contentStream, sliceLeft, sliceTop, sliceWidth, sliceHeight,
                            geom.wrappedLines, fontNormal, limits.fontSizeCell, limits.lineHeight, style,
                            fontOverride = font,shapedCells = shapedCells,page = page,
                            completeCell = tile.rowGroup.linesInStartRow == -1)
                    } else if (isAnchor && geom.wrappedLines.isNotEmpty()) {
                        // Wrapping across the entire merge is invalid on a narrower
                        // anchor tile. Rewrap inside its actual visible rectangle.
                        val anchorLines = SpreadsheetLayoutEngine.wrapCellText(geom.text,
                            font, cellSize, (sliceWidth - 8f - (if (style.icon?.let { it.shape!="none" } == true) 13f else 0f)).coerceAtLeast(1f))
                        val requiredHeight = 4f + cellSize +
                            (anchorLines.size - 1).coerceAtLeast(0) * cellLeading
                        require(requiredHeight <= sliceHeight - 1f) {
                            "Merged cell text does not fit its anchor tile; increase tile dimensions"
                        }
                        contentStream.saveGraphicsState()
                        contentStream.addRect(
                            sliceLeft + 1f,
                            sliceBottom + 1f,
                            (sliceWidth - 2f).coerceAtLeast(1f),
                            (sliceHeight - 2f).coerceAtLeast(1f)
                        )
                        contentStream.clip()

                        setSpreadsheetTextColor(contentStream, style)
                        val completeMerge = visRows.size == geom.lastRow - geom.firstRow + 1 &&
                            visCols.size == geom.lastCol - geom.firstCol + 1 && tile.rowGroup.linesInStartRow == -1
                        var textY = spreadsheetFirstBaseline(sliceTop, sliceHeight, cellSize,
                            cellLeading, anchorLines.size, if (completeMerge) style.vertical else "top")
                        for (lineText in anchorLines) {
                            contentStream.beginText()
                            contentStream.setFont(font, cellSize)
                            contentStream.newLineAtOffset(spreadsheetTextX(lineText, font, cellSize, sliceLeft, sliceWidth, style), textY)
                            OfficePdfSharedHelpers.showSpreadsheetText(contentStream, lineText, font)
                            contentStream.endText()
                            textY -= cellLeading
                        }
                        contentStream.restoreGraphicsState()
                    }
                }

                val endsRow = tile.rowGroup.linesInStartRow == -1 ||
                    tile.rowGroup.startLineOfStartRow + tile.rowGroup.linesInStartRow >=
                    maxOf(1, layout.rowWrappedLines[tile.rowGroup.endRow].maxOfOrNull { it.size } ?: 1)
                if (imageCache != null && images.isNotEmpty() && tile.colGroup.activeCols.isNotEmpty()) {
                    val firstActive = tile.colGroup.activeCols.first()
                    XlsxImagePdfRenderer.drawImagesForRegion(
                        stream = contentStream,
                        cache = imageCache,
                        images = images,
                        layout = layout,
                        visibleRows = rowsOnTile,
                        visibleCols = tile.colGroup.activeCols,
                        pdfOriginX = tileColX[firstActive] ?: margin,
                        pdfOriginY = rowTopMap[rowsOnTile.first()] ?: (pageH - margin - 22f),
                        savedPrintOnly = false,
                        checkpoint = checkpoint,
                    )
                }
                renderSpreadsheetEdges(contentStream, layout, mergeIndex,
                    tile.rowGroup.startRow..tile.rowGroup.endRow, colsToDraw,
                    { rowTopMap.getValue(it) }, { rowBottomMap.getValue(it) },
                    { tileColX.getValue(it) }, tile.rowGroup.startLineOfStartRow == 0,
                    endsRow, checkpoint)
            }
        }
    }

    private fun drawCellChunk(
        contentStream: PDPageContentStream?,
        cellLeft: Float,
        cellTop: Float,
        cellW: Float,
        cellH: Float,
        chunkLines: List<String>,
        fontNormal: PDFont,
        fontSizeCell: Float,
        lineHeight: Float,
        style: XlsxCellStyle,
        completeCell: Boolean = true,
        fontOverride: PDFont? = null,shapedCells: SpreadsheetShapedCells? = null,page: PDPage? = null,
        coordinateScale: Float = 1f,offsetX: Float = 0f,offsetY: Float = 0f,savedPrint: Boolean = false,
        richRuns: List<XlsxRichRun>? = null,
        wrapEnabled: Boolean = true,
    ) {
        if (contentStream == null) return
        val font = fontOverride ?: style.font(fontNormal)
        val cellSize = style.fontSizePt ?: fontSizeCell
        val cellLeading = lineHeight * cellSize / fontSizeCell
        fillSpreadsheetCell(contentStream, cellLeft, cellTop, cellW, cellH, style)

        if (cellW < 2f || cellH < 2f) return
        if (style.dataBar?.showValue == false || style.icon?.showValue == false) return
        if (shapedCells != null && chunkLines.any(::needsOfficeShaping)) {
            require(completeCell) { "Complex-script fragmented spreadsheet cell is unsupported" }
            shapedCells.draw(requireNotNull(page),contentStream,chunkLines.joinToString("\n"),style,
                cellSize,cellLeft,cellTop,cellW,cellH,coordinateScale,offsetX,offsetY,savedPrint)
            return
        }
        if (richRuns != null && completeCell && style.textRotation == 0) {
            XlsxRichTextLayout.drawRichCellText(contentStream, cellLeft, cellTop, cellW, cellH, richRuns, fontNormal, fontSizeCell, style, wrapEnabled)
            return
        }
        if (style.textRotation != 0 && chunkLines.isNotEmpty()) {
            require(completeCell) { "Cannot split rotated cell text across row fragments" }
            drawRotatedSpreadsheetText(contentStream, cellLeft, cellTop, cellW, cellH,
                chunkLines, font, cellSize, cellLeading, style)
            return
        }

        // 2. Draw cell string values safely clipped within cell boundaries
        if (chunkLines.isNotEmpty()) {
            contentStream.saveGraphicsState()
            contentStream.addRect(
                cellLeft + 1f,
                cellTop - cellH + 1f,
                (cellW - 2f).coerceAtLeast(1f),
                (cellH - 2f).coerceAtLeast(1f)
            )
            contentStream.clip()

            setSpreadsheetTextColor(contentStream, style)
            var textY = spreadsheetFirstBaseline(cellTop, cellH, cellSize, cellLeading,
                chunkLines.size, if (completeCell) style.vertical else "top")
            for (lineText in chunkLines) {
                contentStream.beginText()
                contentStream.setFont(font, cellSize)
                contentStream.newLineAtOffset(spreadsheetTextX(lineText, font, cellSize, cellLeft, cellW, style), textY)
                OfficePdfSharedHelpers.showSpreadsheetText(contentStream, lineText, font)
                contentStream.endText()
                textY -= cellLeading
            }
            contentStream.restoreGraphicsState()
        }
    }

    private fun drawRotatedSpreadsheetText(stream: PDPageContentStream, left: Float, top: Float,
        width: Float, height: Float, lines: List<String>, font: PDFont, size: Float,
        lineHeight: Float, style: XlsxCellStyle) {
        val block = XlsxRotatedText.measureLines(lines, style.textRotation, font, size, lineHeight)
        require(block.width <= width - 8f + 0.05f && block.height <= height - 8f + 0.05f) {
            "Rotated cell text does not fit its visible rectangle; increase tile dimensions"
        }
        val xSpare = (width - 8f - block.width).coerceAtLeast(0f)
        val ySpare = (height - 8f - block.height).coerceAtLeast(0f)
        val x = left + 4f + when (style.horizontal) { "center" -> xSpare / 2f; "right" -> xSpare; else -> 0f }
        val y = top - 4f - block.height - when (style.vertical) { "center" -> ySpare / 2f; "bottom" -> ySpare; else -> 0f }
        stream.saveGraphicsState()
        try {
            stream.transform(Matrix(block.cosine, block.sine, -block.sine, block.cosine,
                x - block.minX, y - block.minY))
            setSpreadsheetTextColor(stream, style)
            var baseline = block.unrotatedHeight - size
            for (line in lines) {
                stream.beginText()
                stream.setFont(font, size)
                stream.newLineAtOffset(spreadsheetTextX(line, font, size, -4f, block.unrotatedWidth + 8f, style), baseline)
                OfficePdfSharedHelpers.showSpreadsheetText(stream, line, font)
                stream.endText()
                baseline -= lineHeight
            }
        } finally { stream.restoreGraphicsState() }
    }

    /** Overlay shared edges only after all fills/text for this page are complete. */
    private fun renderSpreadsheetEdges(
        stream: PDPageContentStream, layout: SheetLayout, mergeIndex: SpreadsheetMergeIndex,
        rows: Iterable<Int>, cols: List<Int>, top: (Int) -> Float, bottom: (Int) -> Float,
        left: (Int) -> Float, startsRow: Boolean, endsRow: Boolean, checkpoint: () -> Unit
    ) {
        val visibleRows = rows.toList()
        if (visibleRows.isEmpty() || cols.isEmpty()) return
        val resolver = SpreadsheetBorderResolver(layout, mergeIndex)
        var previous: XlsxBorderLine? = null
        stream.saveGraphicsState()
        try {
            fun segment(line: XlsxBorderLine?, x1: Float, y1: Float, x2: Float, y2: Float) {
                if (line == null) return
                if (previous != line) {
                    stream.setStrokingColor(line.rgb ushr 16 and 255, line.rgb ushr 8 and 255, line.rgb and 255)
                    stream.setLineWidth(if (line.kind == "double") 0.75f else line.width)
                    stream.setLineDashPattern(line.dash(), 0f)
                    previous = line
                }
                if (line.kind == "double") {
                    val dx = if (x1 == x2) 0.85f else 0f
                    val dy = if (y1 == y2) 0.85f else 0f
                    stream.moveTo(x1 - dx, y1 - dy); stream.lineTo(x2 - dx, y2 - dy)
                    stream.moveTo(x1 + dx, y1 + dy); stream.lineTo(x2 + dx, y2 + dy)
                } else {
                    stream.moveTo(x1, y1); stream.lineTo(x2, y2)
                }
                stream.stroke()
            }
            // Each horizontal boundary is emitted once (top of each row;
            // bottom of the final row). Split text-row fragments have no fake edges.
            for ((rowIndex,r) in visibleRows.withIndex()) {
                checkpoint()
                if (rowIndex != 0 || startsRow) for (c in cols) {
                    val prior = visibleRows.getOrNull(rowIndex - 1) ?: (r - 1)
                    segment(resolver.horizontalBetween(prior, r, c), left(c), top(r),
                        left(c) + layout.colWidths[c], top(r))
                }
                if (rowIndex == visibleRows.lastIndex && endsRow) for (c in cols) {
                    segment(resolver.horizontal(r + 1, c), left(c), bottom(r),
                        left(c) + layout.colWidths[c], bottom(r))
                }
                for ((i, c) in cols.withIndex()) {
                    val prior = cols.getOrNull(i - 1) ?: (c - 1).takeIf { it >= 0 }
                    segment(resolver.vertical(r, prior, c), left(c), top(r), left(c), bottom(r))
                }
                val final = cols.last()
                val x = left(final) + layout.colWidths[final]
                segment(resolver.vertical(r, final, (final + 1).takeIf { it < layout.colCount }),
                    x, top(r), x, bottom(r))
            }
        } finally { stream.restoreGraphicsState() }
    }

    private fun fillSpreadsheetCell(stream: PDPageContentStream?, left: Float, top: Float,
                                    width: Float, height: Float, style: XlsxCellStyle) {
        if (stream == null) return
        style.fillRgb?.let { rgb ->
            stream.saveGraphicsState()
            try {
                stream.setNonStrokingColor(rgb ushr 16 and 255, rgb ushr 8 and 255, rgb and 255)
                stream.addRect(left, top - height, width, height)
                stream.fill()
            } finally { stream.restoreGraphicsState() }
        }
        style.dataBar?.let { bar ->
            val available = (width - 8f).coerceAtLeast(0f)
            val x1 = left + 4f + minOf(bar.start,bar.end)*available
            val x2 = left + 4f + maxOf(bar.start,bar.end)*available
            if (height > 6f) {
                stream.saveGraphicsState()
                try {
                    if (x2 > x1) {
                        XlsxDataBarPainter.draw(stream,bar,x1,x2,top-height+3f,height-6f)
                    }
                    val axis = bar.axis
                    val axisRgb = bar.axisRgb
                    if (axis != null && axisRgb != null) {
                        val x = left+4f+axis*available
                        stream.setStrokingColor(axisRgb ushr 16 and 255,axisRgb ushr 8 and 255,axisRgb and 255)
                        stream.setLineWidth(0.5f)
                        stream.moveTo(x,top-height+2f)
                        stream.lineTo(x,top-2f)
                        stream.stroke()
                    }
                } finally { stream.restoreGraphicsState() }
            }
        }
        style.icon?.let { icon ->
            if(icon.shape=="none") return@let
            if (width < 14f || height < 12f) return@let
            val cx = left + 8f; val cy = top - height/2f; val radius = 4f
            val k = radius * 0.55228475f
            stream.saveGraphicsState()
            try {
                stream.setNonStrokingColor(icon.rgb ushr 16 and 255,icon.rgb ushr 8 and 255,icon.rgb and 255)
                when (icon.shape) {
                    "up" -> {
                        stream.moveTo(cx-2f,cy-4f); stream.lineTo(cx+2f,cy-4f)
                        stream.lineTo(cx+2f,cy); stream.lineTo(cx+4f,cy)
                        stream.lineTo(cx,cy+4f); stream.lineTo(cx-4f,cy)
                        stream.lineTo(cx-2f,cy)
                    }
                    "down" -> {
                        stream.moveTo(cx-2f,cy+4f); stream.lineTo(cx+2f,cy+4f)
                        stream.lineTo(cx+2f,cy); stream.lineTo(cx+4f,cy)
                        stream.lineTo(cx,cy-4f); stream.lineTo(cx-4f,cy)
                        stream.lineTo(cx-2f,cy)
                    }
                    "right" -> {
                        stream.moveTo(cx-4f,cy-2f); stream.lineTo(cx,cy-2f)
                        stream.lineTo(cx,cy-4f); stream.lineTo(cx+4f,cy)
                        stream.lineTo(cx,cy+4f); stream.lineTo(cx,cy+2f)
                        stream.lineTo(cx-4f,cy+2f)
                    }
                    "up-right", "down-right" -> {
                        // Rotate a single arrow polygon; no raster emoji or
                        // device-specific glyph fallback can change its shape.
                        val angle = if (icon.shape == "up-right") Math.PI / 4 else 3 * Math.PI / 4
                        val co = kotlin.math.cos(angle).toFloat()
                        val si = kotlin.math.sin(angle).toFloat()
                        val vertices = arrayOf(-2f to -4f,2f to -4f,2f to 0f,
                            4f to 0f,0f to 4f,-4f to 0f,-2f to 0f)
                        for ((index,vertex) in vertices.withIndex()) {
                            val rx = cx + vertex.first*co + vertex.second*si
                            val ry = cy - vertex.first*si + vertex.second*co
                            if (index == 0) stream.moveTo(rx,ry) else stream.lineTo(rx,ry)
                        }
                    }
                    else -> {
                        stream.moveTo(cx+radius,cy)
                        stream.curveTo(cx+radius,cy+k,cx+k,cy+radius,cx,cy+radius)
                        stream.curveTo(cx-k,cy+radius,cx-radius,cy+k,cx-radius,cy)
                        stream.curveTo(cx-radius,cy-k,cx-k,cy-radius,cx,cy-radius)
                        stream.curveTo(cx+k,cy-radius,cx+radius,cy-k,cx+radius,cy)
                    }
                }
                stream.closePath(); stream.fill()
            } finally { stream.restoreGraphicsState() }
        }
    }

    private fun setSpreadsheetTextColor(stream: PDPageContentStream?, style: XlsxCellStyle) {
        val rgb = style.textRgb ?: 0
        stream?.setNonStrokingColor(rgb ushr 16 and 255, rgb ushr 8 and 255, rgb and 255)
    }

    // Lay out the complete wrapped text block, preserving symmetric padding.
    // Fragmented rows/merges deliberately remain top-aligned on each panel.
    private fun spreadsheetFirstBaseline(top: Float, height: Float, size: Float,
                                         lineHeight: Float, lines: Int, vertical: String): Float {
        val textHeight = size + (lines - 1).coerceAtLeast(0) * lineHeight
        val pad = ((height - textHeight) / 2f).coerceIn(0.5f, 4f)
        val spare = (height - 2f * pad - textHeight).coerceAtLeast(0f)
        val offset = when (vertical) {
            "center" -> spare / 2f
            "bottom" -> spare
            else -> 0f
        }
        return top - pad - size - offset
    }

    private fun spreadsheetTextX(text: String, font: PDFont, size: Float, left: Float,
                                 width: Float, style: XlsxCellStyle): Float {
        if (style.horizontal == "left") return left + if (style.icon?.let { it.shape!="none" } == true) 17f else 4f
        val textWidth = try { font.getStringWidth(text) / 1000f * size }
            catch (_: Exception) { return left + 4f }
        val offset = if (style.horizontal == "center") (width - textWidth) / 2f
            else width - textWidth - 4f
        return left + offset.coerceAtLeast(4f)
    }

}

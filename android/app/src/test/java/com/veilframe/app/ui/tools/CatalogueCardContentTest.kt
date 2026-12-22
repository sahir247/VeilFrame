package com.veilframe.app.ui.tools

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.TextView
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutPdfStudioBinding
import com.veilframe.app.navigation.ToolOperationRegistry
import com.veilframe.app.navigation.WorkspaceRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CatalogueCardContentTest {
    @Test fun registryExposesCleanTitlesForImageBgAndQrTools() {
        val byId = ToolOperationRegistry.topLevelOperations.associateBy { it.destinationRoute }
        assertEquals("Image Studio", byId.getValue(WorkspaceRoute.IMAGE_STUDIO).title)
        assertEquals("BG Remover", byId.getValue(WorkspaceRoute.BACKGROUND_REMOVER).title)
        assertEquals("QR Code Studio", byId.getValue(WorkspaceRoute.QR_STUDIO).title)
        assertEquals("PDF Studio Hub", byId.getValue(WorkspaceRoute.PDF_STUDIO).title)
    }

    @Test fun pdfCardUsesSharedContentWithoutTruncatingOperationName() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame)
        val binding = LayoutPdfStudioBinding.inflate(LayoutInflater.from(context))
        val card = binding.cardStudioMerge
        val title = card.findViewById<TextView>(R.id.catalogueContentTitle)
        val description = card.findViewById<TextView>(R.id.catalogueContentDescription)
        assertEquals(context.getString(R.string.ui_merge_pdf), title.text.toString())
        assertEquals(context.getString(R.string.ui_combine_multiple_pdfs), description.text.toString())
        assertTrue(title.maxLines > 1)
        assertTrue(description.maxLines > 2)
    }

    @Test fun pdfFeaturedCardPreservesArrowCue() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame)
        val pdf = LayoutPdfStudioBinding.inflate(LayoutInflater.from(context))
        val signature = pdf.cardStudioSignatureValidator
        assertEquals(
            context.getString(R.string.ui_verify_pdf),
            signature.findViewById<TextView>(R.id.catalogueContentTitle).text.toString(),
        )
        assertEquals(
            android.view.View.VISIBLE,
            signature.findViewById<android.view.View>(R.id.catalogueFeaturedArrow).visibility,
        )
    }
}

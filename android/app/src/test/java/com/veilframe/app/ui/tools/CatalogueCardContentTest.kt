package com.veilframe.app.ui.tools

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.TextView
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutPdfStudioBinding
import com.veilframe.app.databinding.LayoutToolsCatalogueBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CatalogueCardContentTest {
    @Test fun ordinaryToolsCardUsesLocalizedContentAndPreservesOuterClickTarget() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame)
        val binding = LayoutToolsCatalogueBinding.inflate(LayoutInflater.from(context))
        val card = binding.cardToolImageStudio
        val title = card.findViewById<TextView>(R.id.catalogueContentTitle)
        val description = card.findViewById<TextView>(R.id.catalogueContentDescription)
        assertEquals(context.getString(R.string.ui_image_studio), title.text.toString())
        assertEquals(context.getString(R.string.ui_crop_color_compress), description.text.toString())
        assertTrue(title.maxLines > 1)
        assertTrue(card.isClickable)
    }

    @Test fun backgroundRemoverAndQrStudioKeepTheirLocalizedLabels() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame)
        val binding = LayoutToolsCatalogueBinding.inflate(LayoutInflater.from(context))
        assertEquals(context.getString(R.string.tool_bg_remover_title),
            binding.cardToolBgRemover.findViewById<TextView>(R.id.catalogueContentTitle).text.toString())
        assertEquals(context.getString(R.string.tool_qr_studio_subtitle),
            binding.cardToolQrStudio.findViewById<TextView>(R.id.catalogueContentDescription).text.toString())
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

    @Test fun maturityBadgesAndFeaturedCardsUseSharedBody() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame)
        val inflater = LayoutInflater.from(context)
        val tools = LayoutToolsCatalogueBinding.inflate(inflater)
        val quality = tools.cardToolImageQuality.findViewById<TextView>(R.id.catalogueContentBadge)
        val motion = tools.cardToolMotionLab.findViewById<TextView>(R.id.catalogueContentBadge)
        assertEquals(context.getString(R.string.ui_beta), quality.text.toString())
        assertEquals(context.getString(R.string.ui_alpha), motion.text.toString())
        assertEquals(android.view.View.VISIBLE, quality.visibility)
        assertEquals(android.view.View.VISIBLE, motion.visibility)
        val hub = tools.cardToolPdfStudio.findViewById<TextView>(R.id.catalogueContentTitle)
        assertEquals(context.getString(R.string.ui_pdf_studio_hub), hub.text.toString())
        val pdf = LayoutPdfStudioBinding.inflate(inflater)
        val signature = pdf.cardStudioSignatureValidator
        assertEquals(context.getString(R.string.ui_verify_pdf),
            signature.findViewById<TextView>(R.id.catalogueContentTitle).text.toString())
        assertEquals(android.view.View.VISIBLE,
            signature.findViewById<android.view.View>(R.id.catalogueFeaturedArrow).visibility)
    }
}

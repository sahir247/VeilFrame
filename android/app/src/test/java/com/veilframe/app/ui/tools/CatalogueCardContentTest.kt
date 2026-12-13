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
}

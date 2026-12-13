package com.veilframe.app.ui.library

import android.net.Uri
import com.veilframe.app.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryItemTest {
    @Test fun providerRowsUseUriIdentityWithoutRawPath() {
        val one = LibraryItem(null, Uri.parse("content://media/external_primary/file/1"), "export.avif", "image/avif", 10, 20)
        val two = one.copy(contentUri = Uri.parse("content://media/external_primary/file/2"))
        assertNull(one.file)
        assertNotEquals(one.identity, two.identity)
        assertTrue(one.matchesFilter(R.id.chipLibraryImages))
        assertFalse(one.matchesFilter(R.id.chipLibraryVideos))
    }

    @Test fun pdfAndModernImageFormatsUseMimeClassification() {
        val pdf = LibraryItem(File("report.pdf"), null, "report.pdf", "application/pdf", 10, 20)
        assertTrue(pdf.matchesFilter(R.id.chipLibraryDocs))
        assertFalse(pdf.matchesFilter(R.id.chipLibraryImages))
        for (mime in listOf("image/tiff", "image/heic", "image/heif", "image/avif")) {
            assertTrue(pdf.copy(mimeType = mime).matchesFilter(R.id.chipLibraryImages))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rowCannotOwnBothAProviderUriAndAFile() {
        LibraryItem(File("report.pdf"), Uri.parse("content://media/external_primary/file/1"), "report.pdf", "application/pdf", 10, 20)
    }
}

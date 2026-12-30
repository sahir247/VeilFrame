package com.veilframe.app.pdf.operations

import android.content.Context
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.cos.COSName
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Full rewrites invalidate digital signatures. Refuse instead of silently doing so. */
internal fun requirePdfRewriteAllowed(document: PDDocument) {
    if (document.numberOfPages <= 0) throw IOException("PDF contains no pages")
    if (document.signatureDictionaries.isNotEmpty() ||
        document.documentCatalog.cosObject.containsKey(COSName.getPDFName("Perms"))) {
        throw IOException("This digitally signed or rights-enabled PDF cannot be safely rewritten")
    }
    if (!document.currentAccessPermission.canModify()) throw IOException("PDF modification is not permitted")
    if (document.isEncrypted) throw IOException("Encrypted PDF rewrite is unsupported; unlock a permitted copy first")
}

/** Stage and reopen the actual serialized document before opening a destination.
 * A SAF provider can still fail while copying; that failure must propagate.
 */
internal suspend fun exportVerifiedPdf(
    context: Context,
    document: PDDocument,
    expectedPages: Int,
    verify: (PDDocument) -> Unit = {},
    reopenDestination: (() -> InputStream?)? = null,
    openDestination: () -> OutputStream
) {
    if(expectedPages<=0 || document.numberOfPages!=expectedPages)
        throw IOException("Invalid expected PDF page count before serialization")
    val staged = File.createTempFile("vf_verified_", ".pdf", context.cacheDir)
    var verifiedTransfer = false
    try {
        currentCoroutineContext().ensureActive()
        document.save(staged)
        val expectedBytes = staged.length()
        if (expectedBytes <= 0) throw IOException("Saved PDF is empty")
        val expectedDigest=staged.inputStream().use { readVerifiedPdfBytes(it,null,expectedBytes) }
        PDDocument.load(staged, MemoryUsageSetting.setupTempFileOnly()).use { saved ->
            if (saved.numberOfPages != expectedPages) throw IOException("Saved PDF page count changed")
            verify(saved)
        }
        currentCoroutineContext().ensureActive()
        if (staged.length() != expectedBytes ||
            !MessageDigest.isEqual(expectedDigest,staged.inputStream().use { readVerifiedPdfBytes(it,null,expectedBytes) }))
            throw IOException("Verified PDF changed before transfer")
        openDestination().use { output ->
            staged.inputStream().use { input -> copyVerifiedPdfBytes(input,output,expectedBytes,expectedDigest) }
            output.flush()
        }
        currentCoroutineContext().ensureActive()
        // S03: Reopen destination when caller supplies a readback opener to catch short/non-truncating writes.
        if (reopenDestination != null) {
            val readback = reopenDestination()
            if (readback != null) {
                readback.use { input ->
                    val actualDigest = readVerifiedPdfBytes(input, null, expectedBytes)
                    if (!MessageDigest.isEqual(expectedDigest, actualDigest)) {
                        throw IOException("Destination PDF readback digest mismatch; staged copy retained at ${staged.name}")
                    }
                }
            }
        }
        verifiedTransfer = true
    } finally {
        if (verifiedTransfer) staged.delete()
    }
}

/** Copy exactly the admitted bytes. A truncated, growing or same-length
 * mutated staged file cannot produce success. Destination errors propagate. */
internal suspend fun copyVerifiedPdfBytes(input: InputStream,output: OutputStream,expectedBytes: Long,
    expectedDigest: ByteArray?=null) {
    require(expectedDigest==null || expectedDigest.size==32) { "Invalid PDF SHA-256 digest" }
    val actual=readVerifiedPdfBytes(input,output,expectedBytes)
    if(expectedDigest!=null && !MessageDigest.isEqual(expectedDigest,actual))
        throw IOException("Verified PDF content changed during copy")
}

private suspend fun readVerifiedPdfBytes(input: InputStream,output: OutputStream?,expectedBytes: Long): ByteArray {
    require(expectedBytes>0)
    val digest=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(64*1024)
    var copied=0L
    while(true) {
        currentCoroutineContext().ensureActive()
        val n=input.read(buffer)
        if(n<0) break
        if(n==0 || n.toLong()>expectedBytes-copied) throw IOException("Verified PDF changed during copy")
        digest.update(buffer,0,n)
        output?.write(buffer,0,n)
        copied+=n
    }
    if(copied!=expectedBytes) throw IOException("Verified PDF copy was incomplete")
    currentCoroutineContext().ensureActive()
    return digest.digest()
}

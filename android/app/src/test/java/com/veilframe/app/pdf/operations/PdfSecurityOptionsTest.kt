package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.Security

class PdfSecurityOptionsTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun registerBouncyCastle() {
            if (Security.getProvider("BC") == null) {
                Security.addProvider(BouncyCastleProvider())
            }
        }
    }

    @Test
    fun ownerPasswordDefaultsToUserPasswordAndSupportsOverride() {
        val same = PdfSecurityOptions(password = "open123")
        assertEquals("open123", same.userPassword)
        assertEquals("open123", same.ownerPassword)
        assertEquals(256, same.keyLength)

        val blankOverride = PdfSecurityOptions(password = "open123", ownerPasswordOverride = "")
        assertEquals("open123", blankOverride.ownerPassword)

        val split = PdfSecurityOptions(
            password = "open123",
            ownerPasswordOverride = "admin456",
            allowFillForms = true,
            allowModifying = false,
            keyLength = 128,
        )
        assertEquals("open123", split.userPassword)
        assertEquals("admin456", split.ownerPassword)
        assertTrue(split.allowFillForms)
        assertFalse(split.allowModifying)
        assertEquals(128, split.keyLength)
    }

    @Test
    fun aes128ProtectionPolicyWritesAesV4R4AndIndependentPermissions() {
        val manager = PdfSecurityManager()
        val options = PdfSecurityOptions(
            password = "user123",
            ownerPasswordOverride = "owner456",
            allowPrinting = true,
            allowCopying = false,
            allowModifying = false,
            allowFillForms = true,
            allowAnnotations = false,
            keyLength = 128,
        )
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.protect(manager.buildProtectionPolicy(options))
            doc.save(out)
        }
        PDDocument.load(out.toByteArray(), "user123").use { reopened ->
            assertTrue(reopened.isEncrypted)
            val enc = reopened.encryption.cosObject
            assertEquals(4, enc.getInt(COSName.V))
            assertEquals(4, enc.getInt(COSName.R))
            assertEquals(128, enc.getInt(COSName.LENGTH))
            val cf = enc.getDictionaryObject(COSName.getPDFName("CF")) as com.tom_roush.pdfbox.cos.COSDictionary
            val stdCf = cf.getDictionaryObject(COSName.getPDFName("StdCF")) as com.tom_roush.pdfbox.cos.COSDictionary
            assertEquals("AESV2", stdCf.getNameAsString(COSName.getPDFName("CFM")))
            val perm = reopened.currentAccessPermission
            assertTrue(perm.canPrint())
            assertFalse(perm.canExtractContent())
            assertFalse(perm.canModify())
            assertTrue(perm.canFillInForm())
            assertFalse(perm.canModifyAnnotations())
        }
    }

    @Test
    fun aes256ProtectionPolicyWritesV5R6AesV3() {
        val manager = PdfSecurityManager()
        val options = PdfSecurityOptions(
            password = "user123",
            ownerPasswordOverride = "owner456",
            keyLength = 256,
        )
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.protect(manager.buildProtectionPolicy(options))
            doc.save(out)
        }
        PDDocument.load(out.toByteArray(), "user123").use { reopened ->
            assertTrue(reopened.isEncrypted)
            val enc = reopened.encryption.cosObject
            assertEquals(5, enc.getInt(COSName.V))
            assertEquals(6, enc.getInt(COSName.R))
            val cf = enc.getDictionaryObject(COSName.getPDFName("CF")) as com.tom_roush.pdfbox.cos.COSDictionary
            val stdCf = cf.getDictionaryObject(COSName.getPDFName("StdCF")) as com.tom_roush.pdfbox.cos.COSDictionary
            assertEquals("AESV3", stdCf.getNameAsString(COSName.getPDFName("CFM")))
        }
    }
}

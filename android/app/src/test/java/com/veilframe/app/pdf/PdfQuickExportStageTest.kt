package com.veilframe.app.pdf

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class PdfQuickExportStageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyTransferredFileSurvives() = runBlocking<Unit> {
        val dir = temp.newFolder()
        PdfQuickExportStage.generate(dir,{ it.write(7); true }) { success,file ->
            assertTrue(success); assertEquals(1L,file.length()); false
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
        PdfQuickExportStage.generate(dir,{ it.write(7); true }) { success,_ -> success }
        assertEquals(1,dir.listFiles().orEmpty().size)
    }

    @Test fun failureAndEmptyOutputAreNotSuccessfulAndCleanUp() = runBlocking<Unit> {
        val dir = temp.newFolder()
        PdfQuickExportStage.generate(dir,{ true }) { success,_ -> assertFalse(success); false }
        assertTrue(runCatching {
            PdfQuickExportStage.generate(dir,{ throw java.io.IOException("failure") }) { _,_ ->
                fail("Must not publish"); false
            }
        }.isFailure)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun failedPublicationCannotTransferPartialFile() = runBlocking<Unit> {
        val dir=temp.newFolder()
        PdfQuickExportStage.generate(dir,{ it.write(42); false }) { success,file ->
            assertFalse(success)
            assertTrue(file.exists())
            true
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun legacyTransferIsBounded() {
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1,2,3)) }
        assertArrayEquals(byteArrayOf(1,2,3),PdfQuickExportStage.legacyBytes(file))
        RandomAccessFile(file,"rw").use { it.setLength(16L*1024*1024+1) }
        assertThrows(IllegalArgumentException::class.java) { PdfQuickExportStage.legacyBytes(file) }
    }
    @org.junit.Test fun typedOperationFailureCannotTransferPartialOutput() = kotlinx.coroutines.runBlocking<Unit> {
        val root=java.nio.file.Files.createTempDirectory("typed_pdf_stage").toFile()
        data class Result(val success: Boolean,val diagnostic: String)
        try {
            var seen=false
            PdfQuickExportStage.generateResult(root,{ out ->
                out.write(byteArrayOf(1,2,3))
                Result(false,"invalid field")
            },{ it.success }) { result,complete,file ->
                org.junit.Assert.assertFalse(complete)
                org.junit.Assert.assertEquals("invalid field",result.diagnostic)
                org.junit.Assert.assertTrue(file.isFile)
                seen=true
                true
            }
            org.junit.Assert.assertTrue(seen)
            org.junit.Assert.assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun explicitHandoffSurvivesCancellationAfterPickerAcceptance() = runBlocking<Unit> {
        val dir=temp.newFolder()
        var accepted: java.io.File?=null
        val result=runCatching {
            PdfQuickExportStage.generateOwnedResult(dir,{ it.write(42); true },{ it }) { _,complete,file,handoff ->
                assertTrue(complete)
                accepted=file
                handoff.claim()
                throw kotlinx.coroutines.CancellationException("dispatcher return cancelled")
            }
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(requireNotNull(accepted).isFile)
        assertArrayEquals(byteArrayOf(42),requireNotNull(accepted).readBytes())
        requireNotNull(accepted).delete()
        val rejected=runCatching {
            PdfQuickExportStage.generateOwnedResult(dir,{ it.write(42); false },{ it }) { _,complete,_,handoff ->
                assertFalse(complete)
                handoff.claim()
            }
        }
        assertTrue(rejected.isFailure)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

}

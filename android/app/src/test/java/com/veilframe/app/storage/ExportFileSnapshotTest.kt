package com.veilframe.app.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ExportFileSnapshotTest {
    private fun fixture(block: (File,File)->Unit) {
        val dir=kotlin.io.path.createTempDirectory("picker-snapshot").toFile()
        try {
            val source=File(dir,"source.bin").apply { writeBytes(byteArrayOf(1,2,3,4)) }
            val staged=File.createTempFile("staged",".bin",dir)
            block(source,staged)
        } finally { dir.deleteRecursively() }
    }

    @Test fun originalMutationAndRemovalAfterAdmissionDoNotChangeExport()=fixture { source,staged ->
        val snapshot=ExportFileSnapshot.prepare(source,staged,source.length(),source.lastModified()) {}
        source.writeBytes(byteArrayOf(9,8,7,6))
        assertTrue(source.delete())
        val output=ByteArrayOutputStream()
        snapshot.publish({output},{output.toByteArray().inputStream()}) {}
        assertArrayEquals(byteArrayOf(1,2,3,4),output.toByteArray())
        snapshot.release()
        assertFalse(staged.exists())
    }

    @Test fun changedStageDoesNotOpenExternalDestination()=fixture { source,staged ->
        val snapshot=ExportFileSnapshot.prepare(source,staged,source.length(),source.lastModified()) {}
        staged.writeBytes(byteArrayOf(1,2,3,0))
        var opened=false
        assertThrows(IOException::class.java) {
            snapshot.publish({opened=true;ByteArrayOutputStream()},{staged.inputStream()}) {}
        }
        assertFalse(opened)
    }

    @Test fun failedAdmissionAndCorruptReadbackCannotSucceed()=fixture { source,staged ->
        assertThrows(IOException::class.java) {
            ExportFileSnapshot.prepare(source,staged,source.length()+1,source.lastModified()) {}
        }
        val snapshot=ExportFileSnapshot.prepare(source,staged,source.length(),source.lastModified()) {}
        assertThrows(IOException::class.java) {
            snapshot.publish({ByteArrayOutputStream()},{byteArrayOf(0,2,3,4).inputStream()}) {}
        }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            snapshot.publish({ByteArrayOutputStream()},{staged.inputStream()}) {
                throw kotlinx.coroutines.CancellationException("cancel")
            }
        }
        snapshot.release()
        snapshot.release()
        assertTrue(source.isFile)
    }

    @Test fun storageAdmissionRetainsReserveWithoutOverflow() {
        val reserve=32L*1024*1024
        assertTrue(ExportFileSnapshot.hasHeadroom(reserve+10,10))
        assertFalse(ExportFileSnapshot.hasHeadroom(reserve+9,10))
        assertFalse(ExportFileSnapshot.hasHeadroom(Long.MAX_VALUE,Long.MAX_VALUE))
        assertFalse(ExportFileSnapshot.hasHeadroom(reserve,-1))
    }

    @Test fun bytePayloadIsBoundToOriginalDigestBeforeExternalPicker()=fixture { source,staged ->
        val bytes=source.readBytes()
        val snapshot=ExportFileSnapshot.prepareBytes(bytes,staged) {}
        bytes.fill(9)
        val output=ByteArrayOutputStream()
        snapshot.publish({output},{output.toByteArray().inputStream()}) {}
        assertArrayEquals(byteArrayOf(1,2,3,4),output.toByteArray())
        staged.writeBytes(byteArrayOf(1,2,3,5))
        var opened=false
        assertThrows(IOException::class.java) {
            snapshot.publish({opened=true;ByteArrayOutputStream()},{staged.inputStream()}) {}
        }
        assertFalse(opened)
        snapshot.release()
    }
    @Test fun emptyOrCancelledByteStagingCannotBecomeAdmittedSnapshot()=fixture { _,staged ->
        assertThrows(IOException::class.java) {
            ExportFileSnapshot.prepareBytes(byteArrayOf(),staged) {}
        }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            ExportFileSnapshot.prepareBytes(byteArrayOf(1),staged) {
                throw kotlinx.coroutines.CancellationException("cancel")
            }
        }
    }

    @Test fun byteAdmissionFreezesBeforeCheckpointAndReleaseIsTerminal()=fixture { source,staged ->
        val bytes=source.readBytes()
        val snapshot=ExportFileSnapshot.prepareBytes(bytes,staged) { bytes.fill(9) }
        val out=ByteArrayOutputStream()
        snapshot.publish({out},{out.toByteArray().inputStream()}) {}
        assertArrayEquals(source.readBytes(),out.toByteArray())
        snapshot.release()
        staged.writeBytes(source.readBytes())
        var opened=false
        assertThrows(IOException::class.java) {
            snapshot.publish({opened=true;ByteArrayOutputStream()},{staged.inputStream()}) {}
        }
        assertFalse(opened)
    }
}

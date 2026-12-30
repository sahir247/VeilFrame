package com.veilframe.app.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class VerifiedMediaTransferTest {
    private val source=ByteArray(150_000) { (it%251).toByte() }
    private fun snapshot()=VerifiedMediaTransfer.snapshot(source.size.toLong(),{source.inputStream()},{})
    @Test fun exactReadbackAndMultiChunkTransfer() {
        val output=ByteArrayOutputStream()
        VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{source.inputStream()},
            {output},{output.toByteArray().inputStream()},{})
        assertArrayEquals(source,output.toByteArray())
    }

    @Test fun sameSizeMutationFailsBeforeReadbackAndCorruptReadbackFails() {
        val mutated=source.copyOf().apply { this[lastIndex]=(this[lastIndex].toInt() xor 1).toByte() }
        var reopened=false
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{mutated.inputStream()},
                {ByteArrayOutputStream()},{reopened=true;source.inputStream()},{})
        }
        assertFalse(reopened)
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{source.inputStream()},
                {ByteArrayOutputStream()},{mutated.inputStream()},{})
        }
    }

    @Test fun providerCloseFailureAndMissingOrShortReadbackCannotSucceed() {
        val failing=object: ByteArrayOutputStream() {
            override fun close() { throw IOException("close refused") }
        }
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{source.inputStream()},
                {failing},{source.inputStream()},{})
        }
        for(reopen in listOf<()->java.io.InputStream?>({null},{ByteArrayInputStream(byteArrayOf(1))})) {
            assertThrows(IOException::class.java) {
                VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{source.inputStream()},
                    {ByteArrayOutputStream()},reopen,{})
            }
        }
    }

    @Test fun cancellationDuringReadbackCloseCannotReturnSuccess() {
        var cancelled=false
        val input=object: ByteArrayInputStream(source) {
            override fun close() { cancelled=true }
        }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{source.inputStream()},
                {ByteArrayOutputStream()},{input},{
                    if(cancelled) throw kotlinx.coroutines.CancellationException("cancelled")
                })
        }
    }

    @Test fun frozenBytePayloadCannotReportSuccessWithNullOutputOrCorruptReadback() {
        val bytes=byteArrayOf(1,2,3,4)
        val admitted=VerifiedMediaTransfer.snapshot(bytes.size.toLong(),{bytes.inputStream()},{})
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(bytes.size.toLong(),admitted,{bytes.inputStream()},
                {null},{bytes.inputStream()},{})
        }
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(bytes.size.toLong(),admitted,{bytes.inputStream()},
                {ByteArrayOutputStream()},{byteArrayOf(1,2,3,0).inputStream()},{})
        }
    }

    @Test fun onlyExplicitEmptyTextContractCanPublishZeroBytes() {
        val bytes=byteArrayOf()
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedMediaTransfer.copyBytesAndVerify(bytes,false,{ByteArrayOutputStream()},{bytes.inputStream()},{})
        }
        val output=ByteArrayOutputStream()
        VerifiedMediaTransfer.copyBytesAndVerify(bytes,true,{output},{output.toByteArray().inputStream()},{})
        assertEquals(0,output.size())
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyBytesAndVerify(bytes,true,{ByteArrayOutputStream()},{byteArrayOf(1).inputStream()},{})
        }
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyBytesAndVerify(bytes,true,{null},{bytes.inputStream()},{})
        }
    }

    @Test fun changedSourceCannotOpenOrTruncateDestination() {
        val changed=source.copyOf().apply { this[0]=99 }
        var opened=false
        assertThrows(IOException::class.java) {
            VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),snapshot(),{changed.inputStream()},
                {opened=true;ByteArrayOutputStream()},{source.inputStream()},{})
        }
        assertFalse(opened)
    }
    @Test fun byteAndDigestAdmissionAreIsolatedFromCallerMutation() {
        val bytes=byteArrayOf(1,2,3)
        val out=ByteArrayOutputStream()
        VerifiedMediaTransfer.copyBytesAndVerify(bytes,false,{out},{out.toByteArray().inputStream()}) {
            bytes.fill(9)
        }
        assertArrayEquals(byteArrayOf(1,2,3),out.toByteArray())
        val digest=snapshot()
        val sink=ByteArrayOutputStream()
        VerifiedMediaTransfer.copyAndVerify(source.size.toLong(),digest,{source.inputStream()},
            {sink},{sink.toByteArray().inputStream()}) { digest.fill(0) }
        assertArrayEquals(source,sink.toByteArray())
    }
}

package com.veilframe.app.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfQuickImagePublishRollbackTest {
    @Test
    fun stageFailurePreventsAnyGalleryPublish() = runTest {
        val published = mutableListOf<String>()
        val rolledBack = mutableListOf<String>()
        val failure = runCatching {
            publishStagedImagesAtomically(
                expectedCount = 8,
                stageAll = { emit ->
                    for (i in 1..7) {
                        emit(File("page_$i.webp"))
                    }
                    throw OutOfMemoryError("simulated OOM on page 8")
                },
                publish = { f -> f.name.also { published += it } },
                rollback = { rolledBack += it },
            )
        }.exceptionOrNull()

        assertTrue("Expected OutOfMemoryError, got $failure", failure is OutOfMemoryError)
        assertTrue("No gallery entries may be published before all pages encode", published.isEmpty())
        assertTrue(rolledBack.isEmpty())
    }

    @Test
    fun publishFailureRollsBackAllAlreadyPublishedEntries() = runTest {
        val published = mutableListOf<String>()
        val rolledBack = mutableListOf<String>()
        val failure = runCatching {
            publishStagedImagesAtomically(
                expectedCount = 4,
                stageAll = { emit ->
                    for (i in 1..4) emit(File("page_$i.webp"))
                    4
                },
                publish = { f ->
                    if (f.name == "page_3.webp") throw IllegalStateException("MediaStore write failed")
                    "uri://${f.name}".also { published += it }
                },
                rollback = { rolledBack += it },
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(listOf("uri://page_1.webp", "uri://page_2.webp"), published)
        assertEquals(listOf("uri://page_2.webp", "uri://page_1.webp"), rolledBack)
    }

    @Test
    fun cancellationDuringPublishRollsBackAndPreservesCancellation() = runTest {
        val rolledBack = mutableListOf<String>()
        val failure = runCatching {
            publishStagedImagesAtomically(
                expectedCount = 3,
                stageAll = { emit ->
                    for (i in 1..3) emit(File("page_$i.png"))
                    3
                },
                publish = { f ->
                    if (f.name == "page_2.png") throw CancellationException("user cancelled")
                    "uri://${f.name}"
                },
                rollback = { rolledBack += it },
            )
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(listOf("uri://page_1.png"), rolledBack)
    }

    @Test
    fun rollbackErrorIsSuppressedWithoutMaskingPrimaryFailure() = runTest {
        val failure = runCatching {
            publishStagedImagesAtomically(
                expectedCount = 2,
                stageAll = { emit ->
                    emit(File("page_1.jpg"))
                    emit(File("page_2.jpg"))
                    2
                },
                publish = { f ->
                    if (f.name == "page_2.jpg") throw OutOfMemoryError("oom")
                    "uri://${f.name}"
                },
                rollback = { throw SecurityException("delete denied") },
            )
        }.exceptionOrNull()

        assertTrue(failure is OutOfMemoryError)
        assertEquals(1, failure?.suppressedExceptions?.size)
        assertTrue(failure?.suppressedExceptions?.first() is SecurityException)
    }
}

package com.veilframe.app
import org.junit.Assert.*
import org.junit.Test

class WorkspaceSavedSourcesTest {
    @Test fun rejectsWholeOversizedBatchRatherThanTruncating() {
        assertTrue(WorkspaceSavedSources.acceptList(List(128) { "content://test/$it" }))
        assertFalse(WorkspaceSavedSources.acceptList(List(129) { "content://test/$it" }))
        assertFalse(WorkspaceSavedSources.acceptList(List(20) { "x".repeat(1500) }))
        assertFalse(WorkspaceSavedSources.acceptList(listOf("content://test/1", "x".repeat(2049))))
    }
    @Test fun sourceIdentifiersAreBoundedAndNonempty() {
        assertTrue(WorkspaceSavedSources.acceptSingle("file:///cache/note.md"))
        assertFalse(WorkspaceSavedSources.acceptSingle(""))
        assertFalse(WorkspaceSavedSources.acceptSingle("content://test/\n"))
    }
}

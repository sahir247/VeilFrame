package com.veilframe.app.tools

import android.app.Application
import android.graphics.Color
import android.net.Uri
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.model.QrPresetFormatter
import com.veilframe.app.qr.ui.QrStudioViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CleanerRevisionAndQrSafetyTest {

    @Test
    fun `cleaner output becomes stale when any privacy option or format changes`() {
        val tmp = File.createTempFile("vf_rev_", ".mp4")
        try {
            val uri = Uri.parse("content://media/external/video/media/42")
            val state = ToolSessionState(
                selectedUri = uri,
                targetRevision = 1L,
                primaryOptionIndex = 0,
                formatOptionIndex = 0,
                switch1Checked = true,
                switch2Checked = false, // Audio retained
                switch3Checked = true,
                sliderValue = 23f,
                jobState = JobState.COMPLETE,
                lastGeneratedFile = tmp,
            )
            state.outputRevision = CleanerOutputRevision(
                runId = 1L,
                sourceUri = uri,
                targetRevision = 1L,
                options = state.snapshotOptions(ToolMode.VIDEO_CLEANER),
                outputFile = tmp,
                details = "1.0 MB",
            )
            assertFalse("Matching options must not be stale", state.isOutputStale(ToolMode.VIDEO_CLEANER))

            // Turning on "Strip audio track" after completion MUST invalidate transfer eligibility.
            state.switch2Checked = true
            assertTrue("Editing audio strip toggle must mark output stale", state.isOutputStale(ToolMode.VIDEO_CLEANER))

            // Reverting back to original snapshot matches again.
            state.switch2Checked = false
            assertFalse(state.isOutputStale(ToolMode.VIDEO_CLEANER))

            // Re-picking target URI (targetRevision bumped) must mark output stale.
            state.targetRevision = 2L
            assertTrue(state.isOutputStale(ToolMode.VIDEO_CLEANER))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `qr resetAppearance preserves content and wifi form while clearing style`() {
        val vm = QrStudioViewModel(Application())
        vm.updateWifiForm("HomeNet", "s3cr3t!", secPos = 0, hidden = true)
        vm.updateContent(QrPresetFormatter.formatWifi("HomeNet", "s3cr3t!", "WPA", true))
        vm.updateStyle(QrStyle.LINE)
        vm.updateForeground(Color.BLUE)
        val revBefore = vm.state.value.draftRevision

        vm.resetAppearance()
        val after = vm.state.value
        assertEquals(QrStyle.BASIC, after.style)
        assertEquals(Color.BLACK, after.foreground)
        assertEquals("HomeNet", after.wifiSsid)
        assertEquals("s3cr3t!", after.wifiPassword)
        assertTrue(after.content.contains("HomeNet"))
        assertNotEquals(revBefore, after.draftRevision)
    }

    @Test
    fun `open wifi payload excludes any retained password`() {
        val openPayload = QrPresetFormatter.formatWifi("GuestCafe", "oldSecret", "nopass", false)
        assertFalse("Open Wi-Fi QR must never encode P: segment", openPayload.contains("P:"))
        assertFalse("Open Wi-Fi QR must never leak old password", openPayload.contains("oldSecret"))
    }

    @Test
    fun `qr draftRevision stays decoupled from transient saveResult clear`() {
        val vm = QrStudioViewModel(Application())
        val initialRev = vm.state.value.draftRevision
        vm.updateContent("https://veilframe.app")
        val editedRev = vm.state.value.draftRevision
        assertTrue("Editing content must bump draftRevision", editedRev > initialRev)

        // Clearing transient toast must NOT change draftRevision.
        vm.clearSaveResult()
        assertEquals(editedRev, vm.state.value.draftRevision)
    }
}

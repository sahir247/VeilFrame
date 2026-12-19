package com.veilframe.app.media

import android.app.Activity
import android.content.DialogInterface
import android.net.Uri
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.veilframe.app.R
import com.veilframe.app.VeilFrameProcessingService
import com.veilframe.app.databinding.LayoutMotionLabBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.lang.reflect.Modifier
import java.util.UUID

/**
 * Unit tests verifying:
 * 1. Motion Lab uncapped limits (>30s warning threshold, 6h/500k cap) and dynamic rate planning.
 * 2. Suppression of duplicate notifications in MotionLabForegroundService when VeilFrameProcessingService is active.
 * 3. Mode switching rate independence, progress-above-Interpolate layout, Cancel confirmation, and single Result card.
 * 4. Long-video warning "Do not show again" checkbox + single OK button persistence.
 * 5. Prevention of re-entrant prompt loops in MainNavigationController.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MotionLabAndBackgroundNavigationTest {

    @Test
    fun `verify Motion Lab duration and frame limits`() {
        assertEquals(21_600, MotionLabController.MAX_DURATION_S)
        assertEquals(500_000, MotionLabController.MAX_FRAMES)
        assertEquals(30, MotionLabController.WARN_DURATION_S)
    }

    @Test
    fun `MotionLabCadencePlanner computes dynamic CFR targets and respects 120 fps ceiling`() {
        assertEquals(60.0, MotionLabCadencePlanner.chooseDynamicCfrTargetFps(24.0), 0.01)
        assertEquals(60.0, MotionLabCadencePlanner.chooseDynamicCfrTargetFps(30.0), 0.01)
        assertEquals(120.0, MotionLabCadencePlanner.chooseDynamicCfrTargetFps(60.0), 0.01)

        val state30 = MotionLabCadencePlanner.computeRateOptions(30.0, isVfr = false, isProcessing = false)
        assertEquals("60 fps (CFR)", state30.cfrChip.label)
        assertEquals("2× (~60 fps)", state30.x2Chip.label)
        assertEquals("4× (~120 fps)", state30.x4Chip.label)
        assertTrue(state30.x4Chip.enabled)

        val state60 = MotionLabCadencePlanner.computeRateOptions(60.0, isVfr = false, isProcessing = false)
        assertEquals("120 fps (CFR)", state60.cfrChip.label)
        assertEquals("2× (~120 fps)", state60.x2Chip.label)
        assertTrue(state60.x2Chip.enabled)
        assertEquals("4× (>120 fps cap)", state60.x4Chip.label)
        assertFalse(state60.x4Chip.enabled)

        val stateVfr = MotionLabCadencePlanner.computeRateOptions(28.4, isVfr = true, isProcessing = false)
        assertEquals("2× (VFR ~57 fps)", stateVfr.x2Chip.label)
        assertEquals("4× (VFR ~114 fps)", stateVfr.x4Chip.label)
        assertTrue(stateVfr.x4Chip.enabled)
    }

    @Test
    fun `layout places progress bar above run button without legacy cancel button`() {
        val context = RuntimeEnvironment.getApplication()
        context.setTheme(R.style.Theme_VeilFrame)
        val root = LayoutInflater.from(context).inflate(R.layout.layout_motion_lab, null)
        val progressContainer = root.findViewById<View>(R.id.containerMotionLabProgress)
        val runButton = root.findViewById<View>(R.id.btnMotionLabRun)
        val legacyCancel = root.findViewById<View?>(
            context.resources.getIdentifier("btnCancelMotionLab", "id", context.packageName)
        )
        assertNotNull(progressContainer)
        assertNotNull(runButton)
        assertEquals(null, legacyCancel)
        val parent = runButton.parent as ViewGroup
        assertTrue(
            "Progress container must sit strictly above btnMotionLabRun",
            parent.indexOfChild(progressContainer) < parent.indexOfChild(runButton)
        )
        val binding = LayoutMotionLabBinding.bind(root)
        assertEquals(context.getString(R.string.ui_save_video), binding.btnMotionLabSave.text.toString())
    }

    @Test
    fun `switching modes preserves target frame rate and dual button confirms cancel before hiding under result card`() {
        val activity = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_VeilFrame)
        val binding = LayoutMotionLabBinding.inflate(activity.layoutInflater)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = MotionLabController(
            activity = activity,
            binding = binding,
            scope = scope,
            onPickVideoRequest = {},
            onNavigateBack = {}
        )
        try {
            // Select 4x rate, then switch across DIS / Farneback / RIFE: rate selection must stick.
            binding.chipMotion4x.isChecked = true
            binding.chipMotion4x.performClick()
            assertTrue(binding.chipMotion4x.isChecked)

            binding.chipMotionFast.isChecked = true
            binding.chipMotionFast.performClick()
            assertTrue("Switching to Fast (DIS) must preserve 4x selection", binding.chipMotion4x.isChecked)

            binding.chipMotionQuality.isChecked = true
            binding.chipMotionQuality.performClick()
            assertTrue("Switching to Quality (Farneback) must preserve 4x selection", binding.chipMotion4x.isChecked)

            binding.chipMotionRife.isChecked = true
            binding.chipMotionRife.performClick()
            assertTrue("Switching back to RIFE must preserve 4x selection", binding.chipMotion4x.isChecked)

            // Simulate active RUNNING job: progress above Cancel button, pressing it asks confirmation.
            val exportDir = File(activity.filesDir, "exports").apply { mkdirs() }
            val dummyOut = File(exportDir, "test_motion_${UUID.randomUUID()}.mp4").apply {
                writeBytes(ByteArray(64) { 0x1A })
            }
            val jobId = UUID.randomUUID()
            VeilFrameProcessingService.activeJob = ProcessingJob(
                id = jobId,
                type = JobType.MOTION_LAB_RIFE,
                inputUri = Uri.fromFile(dummyOut),
                outputUri = Uri.fromFile(dummyOut),
                state = JobState.RUNNING,
                progressPercent = 42
            )
            controller.syncWithActiveService()
            assertEquals(View.VISIBLE, binding.containerMotionLabProgress.visibility)
            assertEquals(View.VISIBLE, binding.btnMotionLabRun.visibility)
            assertTrue(binding.btnMotionLabRun.isEnabled)
            assertEquals(activity.getString(R.string.ui_cancel), binding.btnMotionLabRun.text.toString())

            binding.btnMotionLabRun.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val confirmDialog = ShadowAlertDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
            assertNotNull("Clicking Cancel must show confirmation dialog", confirmDialog)
            confirmDialog!!.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Keep Running must keep job active", controller.isProcessing)

            // Simulate completion: btnMotionLabRun hides cleanly so only the Result card is shown, and 4x stays checked.
            VeilFrameProcessingService.activeJob = VeilFrameProcessingService.activeJob?.copy(
                state = JobState.COMPLETED,
                progressPercent = 100
            )
            controller.syncWithActiveService()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.GONE, binding.btnMotionLabRun.visibility)
            assertEquals(View.VISIBLE, binding.cardMotionLabResult.visibility)
            assertTrue("Target rate selection must remain preserved across processing transitions", binding.chipMotion4x.isChecked)
            dummyOut.delete()
        } finally {
            VeilFrameProcessingService.activeJob = null
        }
    }

    @Test
    fun `long video warning shows OK only and persists skip preference only when checked`() {
        val activity = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_VeilFrame)
        val prefs = activity.getSharedPreferences(MotionLabDialogs.PREFS_NAME, Activity.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val firstDialog = MotionLabDialogs.showLongVideoWarningDialog(activity, 75L)!!
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, firstDialog.getButton(DialogInterface.BUTTON_NEGATIVE).visibility)
        assertFalse(MotionLabDialogs.shouldSkipLongVideoWarning(activity))
        firstDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Leaving checkbox unticked must keep warning active", MotionLabDialogs.shouldSkipLongVideoWarning(activity))

        val secondDialog = MotionLabDialogs.showLongVideoWarningDialog(activity, 95L)!!
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val checkBox = secondDialog.findViewById<MaterialCheckBox>(R.id.cbDoNotShowAgain)!!
        checkBox.isChecked = true
        secondDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Checking Do not show again + OK must silence future popups", MotionLabDialogs.shouldSkipLongVideoWarning(activity))
    }

    @Test
    fun `verify MotionLabForegroundService suppresses duplicate notification when VeilFrameProcessingService is running`() {
        val dummyUri = Uri.parse("content://media/external/video/media/12345")
        try {
            // Simulate VeilFrameProcessingService running Motion Lab job
            VeilFrameProcessingService.activeJob = ProcessingJob(
                id = UUID.randomUUID(),
                type = JobType.MOTION_LAB_RIFE,
                inputUri = dummyUri,
                state = JobState.RUNNING,
                progressPercent = 50
            )

            assertTrue(
                "isVeilFrameServiceRunning must return true when VeilFrameProcessingService has active running MOTION_LAB_RIFE job",
                MotionLabForegroundService.isVeilFrameServiceRunning()
            )

            // Simulate completed job
            VeilFrameProcessingService.activeJob = ProcessingJob(
                id = UUID.randomUUID(),
                type = JobType.MOTION_LAB_RIFE,
                inputUri = dummyUri,
                state = JobState.COMPLETED,
                progressPercent = 100
            )

            assertFalse(
                "isVeilFrameServiceRunning must return false when VeilFrameProcessingService job is COMPLETED",
                MotionLabForegroundService.isVeilFrameServiceRunning()
            )

            // Simulate no active job
            VeilFrameProcessingService.activeJob = null

            assertFalse(
                "isVeilFrameServiceRunning must return false when activeJob is null",
                MotionLabForegroundService.isVeilFrameServiceRunning()
            )
        } finally {
            VeilFrameProcessingService.activeJob = null
        }
    }

    @Test
    fun `verify MainNavigationController contains re-entrant prompt guard`() {
        val navClass = com.veilframe.app.navigation.MainNavigationController::class.java
        val field = navClass.getDeclaredField("isHandlingWorkStatePrompt")
        field.isAccessible = true
        assertTrue(
            "isHandlingWorkStatePrompt must be volatile to ensure thread-safe re-entrancy prevention",
            Modifier.isVolatile(field.modifiers)
        )
    }

    @Test
    fun `verify popWorkspaceAndNavigate method exists in MainNavigationController`() {
        val navClass = com.veilframe.app.navigation.MainNavigationController::class.java
        val methods = navClass.declaredMethods
        val popMethod = methods.find { it.name == "popWorkspaceAndNavigate" }
        assertTrue(
            "popWorkspaceAndNavigate must exist to decouple back navigation from re-entrant prompts",
            popMethod != null
        )
    }

    @Test
    fun `verify RifeModelManager isModelReady returns false when model files are missing`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val manager = com.veilframe.app.media.rife.RifeModelManager(context)
        manager.paramFile.delete()
        manager.binFile.delete()
        assertFalse("isModelReady must be false when model files are missing", manager.isModelReady())
    }

    @Test
    fun `dismissing long video warning does not bypass upfront disk budget gate`() {
        val activity = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_VeilFrame)
        val prefs = activity.getSharedPreferences(MotionLabDialogs.PREFS_NAME, Activity.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val dialog = MotionLabDialogs.showLongVideoWarningDialog(activity, 3_600L)!!
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        dialog.findViewById<MaterialCheckBox>(R.id.cbDoNotShowAgain)!!.isChecked = true
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(MotionLabDialogs.shouldSkipLongVideoWarning(activity))

        // Even with the 30s warning silenced forever, an impossible multi-hour 4K/1080p120 job is still refused upfront.
        val exportDir = File(activity.filesDir, "exports").apply { mkdirs() }
        val tightWorkDir = object : File(activity.cacheDir.absolutePath) {
            override fun getUsableSpace(): Long = 512L * 1024L * 1024L
        }
        val massiveEstimate = com.veilframe.app.cv.motion.MotionLabDiskBudget.estimateJobWorkspaceBytes(
            width = 1920,
            height = 1080,
            outputFps = 120.0,
            durationMs = 21_600_000L, // 6 hours
            sourceFileBytes = 2L * 1024L * 1024L * 1024L,
            hasAudio = true,
            includesInputStage = true
        )
        var refused = false
        try {
            com.veilframe.app.cv.motion.MotionLabDiskBudget.requireUpfrontJobFit(
                workDirectory = tightWorkDir,
                destinationDirectory = exportDir,
                estimatedJobBytes = massiveEstimate
            )
        } catch (expected: IllegalStateException) {
            refused = expected.message?.contains("Insufficient storage for Motion Lab") == true
        }
        assertTrue("Upfront disk budget must still refuse jobs that cannot fit", refused)
    }
}

package com.veilframe.app.document

import android.app.Application
import android.graphics.Bitmap
import android.graphics.PointF
import com.veilframe.app.ui.views.InteractiveDocumentCropView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DocumentCropRotationTest {

    @Test
    fun rotatePageWrapsLeftAndRightAndBumpsEditVersion() {
        val ctx = RuntimeEnvironment.getApplication()
        val session = DocumentSession()
        val page = ScannedPage(id = "rot-1")
        session.addPage(page)

        session.rotatePage(0, -90, ctx)
        assertEquals(270, page.rotationDegrees)
        assertEquals(1L, page.editVersion)

        session.rotatePage(0, 90, ctx)
        assertEquals(0, page.rotationDegrees)
        assertEquals(2L, page.editVersion)

        session.rotatePage(0, 90, ctx)
        assertEquals(90, page.rotationDegrees)
        assertEquals(3L, page.editVersion)
    }

    @Test
    fun interactiveCropViewNudgesCornersInScreenSpaceAcrossRotations() {
        val ctx = RuntimeEnvironment.getApplication()
        val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val view = InteractiveDocumentCropView(ctx)
        val initial = listOf(
            PointF(50f, 50f),
            PointF(80f, 20f),
            PointF(80f, 80f),
            PointF(20f, 80f),
        )

        // 0°: moving right (+x on screen) increases source x.
        view.setSource(bmp, initial)
        view.setDisplayRotation(0)
        assertTrue(view.nudgeCorner(0, 0.1f, 0f))
        assertEquals(60f, view.getCornersInSource()[0].x, 0.01f)
        assertEquals(50f, view.getCornersInSource()[0].y, 0.01f)

        // 90° clockwise: moving right (+x on screen) decreases source y.
        view.setSource(bmp, initial)
        view.setDisplayRotation(90)
        assertTrue(view.nudgeCorner(0, 0.1f, 0f))
        assertEquals(50f, view.getCornersInSource()[0].x, 0.01f)
        assertEquals(40f, view.getCornersInSource()[0].y, 0.01f)

        // 180°: moving right (+x on screen) decreases source x.
        view.setSource(bmp, initial)
        view.setDisplayRotation(180)
        assertTrue(view.nudgeCorner(0, 0.1f, 0f))
        assertEquals(40f, view.getCornersInSource()[0].x, 0.01f)
        assertEquals(50f, view.getCornersInSource()[0].y, 0.01f)

        // 270° clockwise: moving right (+x on screen) increases source y.
        view.setSource(bmp, initial)
        view.setDisplayRotation(270)
        assertTrue(view.nudgeCorner(0, 0.1f, 0f))
        assertEquals(50f, view.getCornersInSource()[0].x, 0.01f)
        assertEquals(60f, view.getCornersInSource()[0].y, 0.01f)
    }
}

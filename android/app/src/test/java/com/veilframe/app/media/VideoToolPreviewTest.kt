package com.veilframe.app.media

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoToolPreviewTest {
    @Test fun bufferingMainPlayerCannotRestartBehindTrimOrOnDismiss() {
        val calls = mutableListOf<String>()
        fun player(name: String): ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { _, method, _ ->
            calls.add("$name.${method.name}")
            if (method.name == "getCurrentPosition") 42L else null
        } as ExoPlayer
        val scope = MainScope()
        val workspace = VideoPlayerController(RuntimeEnvironment.getApplication(), scope = scope)
        val trim: Player = player("trim")
        try {
            VideoPlayerController::class.java.getDeclaredField("exoPlayer").apply {
                isAccessible = true
                set(workspace, player("main"))
            }
            assertTrue(workspace.beginToolPreview(trim))
            assertEquals(listOf("main.pause"), calls)
            assertFalse(workspace.beginToolPreview(player("duplicate")))
            workspace.play()
            workspace.pause() // activity pause
            assertTrue("trim.pause" in calls)
            workspace.endToolPreview(trim)
            workspace.endToolPreview(trim)
            assertEquals(1, calls.count { it == "trim.release" })
            assertFalse("main.play" in calls)
            workspace.play()
            assertEquals("main.play", calls.last())
        } finally {
            workspace.release()
            scope.cancel()
        }
    }
}

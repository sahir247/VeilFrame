package com.veilframe.app.navigation

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MainActivityIntentSecurityTest {

    @Test
    fun `internal navigation token rejects missing or spoofed tokens and accepts authentic token`() {
        val spoofed = Intent().apply {
            putExtra("extra_navigate_destination", "MOTION_LAB")
            putExtra("extra_video_uri", "content://evil/provider/secret.mp4")
        }
        assertFalse(InternalNavigationToken.matches(spoofed))

        val wrongToken = Intent().apply {
            putExtra("extra_navigate_destination", "MOTION_LAB")
            putExtra(InternalNavigationToken.EXTRA_INTERNAL_NAV_TOKEN, "0000")
        }
        assertFalse(InternalNavigationToken.matches(wrongToken))

        val authentic = Intent().apply {
            putExtra("extra_navigate_destination", "MOTION_LAB")
            putExtra(InternalNavigationToken.EXTRA_INTERNAL_NAV_TOKEN, InternalNavigationToken.token)
        }
        assertTrue(InternalNavigationToken.matches(authentic))
    }
}

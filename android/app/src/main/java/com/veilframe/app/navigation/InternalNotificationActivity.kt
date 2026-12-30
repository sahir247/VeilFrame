package com.veilframe.app.navigation

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.veilframe.app.MainActivity
import java.security.SecureRandom

internal object InternalNavigationToken {
    const val EXTRA_INTERNAL_NAV_TOKEN = "com.veilframe.app.internal.EXTRA_NAV_TOKEN"

    val token: String by lazy {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }

    fun matches(intent: Intent?): Boolean {
        val supplied = intent?.getStringExtra(EXTRA_INTERNAL_NAV_TOKEN) ?: return false
        return java.security.MessageDigest.isEqual(
            supplied.toByteArray(Charsets.UTF_8),
            token.toByteArray(Charsets.UTF_8)
        )
    }
}

/**
 * Non-exported notification click trampoline. Only VeilFrame's own PendingIntents can
 * launch this activity, ensuring third-party callers cannot spoof internal navigation extras
 * or pre-populate arbitrary URIs on exported MainActivity.
 */
class InternalNotificationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val forward = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = intent?.data
            intent?.getStringExtra("extra_navigate_destination")?.let {
                putExtra("extra_navigate_destination", it)
            }
            intent?.getStringExtra("extra_video_uri")?.let {
                putExtra("extra_video_uri", it)
            }
            intent?.getStringExtra("extra_media_path")?.let {
                putExtra("extra_media_path", it)
            }
            putExtra(InternalNavigationToken.EXTRA_INTERNAL_NAV_TOKEN, InternalNavigationToken.token)
        }
        startActivity(forward)
        finish()
    }
}

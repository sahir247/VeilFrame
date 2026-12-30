package com.veilframe.app.navigation

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import com.veilframe.app.MainActivity
import java.util.Locale
import androidx.core.net.toUri

/**
 * Handles incoming launch and share intents (ACTION_SEND, ACTION_VIEW, extra destinations)
 * and dispatches them to the appropriate studio or workspace.
 */
object MainActivityIntentHandler {

    fun handle(activity: MainActivity, intent: Intent?) {
        if (intent == null) return
        val dest = intent.getStringExtra("extra_navigate_destination")
        if (!dest.isNullOrEmpty()) {
            if (!InternalNavigationToken.matches(intent)) {
                android.util.Log.w("VeilFrame.Intent", "Ignored untrusted extra_navigate_destination '$dest'")
                return
            }
            when (dest) {
                "IMAGE_UPSCALER" -> activity.navigationController.showImageUpscalerScreen()
                "MOTION_LAB" -> {
                    activity.navigationController.showMotionLabScreen()
                    activity.workspaceHost.getOrInflateMotionLab()
                    activity.syncMotionLabIfActive()
                    val motionUri = intent.data ?: intent.getStringExtra("extra_video_uri")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { it.toUri() }
                    if (motionUri != null && motionUri != Uri.EMPTY && isSafeExternalUri(activity, motionUri) && !activity.isMotionLabProcessing) {
                        activity.setMotionLabSource(motionUri)
                    }
                }
                "VIDEO_STUDIO" -> activity.navigationController.showVideoStudioScreen()
            }
            return
        }
        val action = intent.action
        val type = intent.type ?: ""
        val uri: Uri? = if (action == Intent.ACTION_SEND) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: intent.data
        } else if (action == Intent.ACTION_VIEW) {
            intent.data
        } else {
            null
        }

        if (uri != null && uri != Uri.EMPTY) {
            if (!isSafeExternalUri(activity, uri)) {
                android.util.Log.w("VeilFrame.Intent", "Rejected unsafe external URI scheme or private path")
                return
            }
            if (uri.scheme.equals("content", ignoreCase = true)) {
                activity.safStorageManager.persistReadPermission(uri)
            }
            val displayName = DocumentFile.fromSingleUri(activity, uri)?.name ?: uri.lastPathSegment ?: ""
            val nameLower = displayName.lowercase(Locale.ROOT)
            val isMarkdown = nameLower.endsWith(".md") ||
                    nameLower.endsWith(".markdown") ||
                    nameLower.endsWith(".mdown") ||
                    nameLower.endsWith(".mkdn") ||
                    type == "text/markdown" ||
                    (type == "text/plain" && (nameLower.endsWith(".md") || nameLower.endsWith(".markdown")))

            if (isMarkdown) {
                activity.openMarkdownViewer(uri, displayName)
            } else if (type.startsWith("video/") || nameLower.endsWith(".mp4") || nameLower.endsWith(".webm") || nameLower.endsWith(".mkv") || nameLower.endsWith(".mov") || nameLower.endsWith(".avi")) {
                activity.openVideoStudio()
                activity.videoStudioController.handleVideoSelected(uri)
            } else if (type.startsWith("image/") || nameLower.endsWith(".jpg") || nameLower.endsWith(".jpeg") || nameLower.endsWith(".png") || nameLower.endsWith(".webp") || nameLower.endsWith(".heic") || nameLower.endsWith(".heif") || nameLower.endsWith(".avif") || nameLower.endsWith(".bmp") || nameLower.endsWith(".tiff") || nameLower.endsWith(".tif") || nameLower.endsWith(".gif")) {
                activity.openImageStudio()
                activity.imageStudioController.handleImageSelected(uri)
            }
        }
    }

    private fun isSafeExternalUri(activity: MainActivity, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme == "content") return true
        if (scheme != "file") return false
        val rawPath = uri.path ?: return false
        return try {
            val target = java.io.File(rawPath).canonicalPath
            val privateRoots = listOfNotNull(
                activity.applicationInfo.dataDir,
                activity.filesDir?.canonicalPath,
                activity.cacheDir?.canonicalPath,
            ).map { java.io.File(it).canonicalPath + java.io.File.separator }
            privateRoots.none { root -> target.startsWith(root) || target + java.io.File.separator == root }
        } catch (_: Exception) {
            false
        }
    }
}

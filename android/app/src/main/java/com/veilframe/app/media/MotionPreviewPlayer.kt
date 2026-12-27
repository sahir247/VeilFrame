package com.veilframe.app.media

import android.app.Activity
import android.net.Uri
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners

/** Only the open dialog owns a decoder. Keep a result lease until the decoder is released. */
internal class MotionPreviewPlayer(private val activity: Activity) {
    private var closeCurrent: (() -> Unit)? = null

    fun dismiss() { closeCurrent?.invoke() }

    fun show(uri: Uri, releaseSource: () -> Unit = {}) {
        dismiss()
        if (activity.isDestroyed || activity.isFinishing) {
            releaseSource()
            return
        }
        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        var dialog: ComponentDialog? = null
        var player: ExoPlayer? = null
        var closed = false
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = dismiss()
        }
        fun close() {
            if (closed) return
            closed = true
            closeCurrent = null
            lifecycle?.removeObserver(observer)
            try {
                dialog?.dismiss()
            } finally {
                try { player?.release() } finally { releaseSource() }
            }
        }
        fun failed() {
            if (closed) return
            close()
            Toast.makeText(activity, R.string.vf_ml_playback_error, Toast.LENGTH_LONG).show()
        }
        try {
            val window = ComponentDialog(activity, android.R.style.Theme_Material_NoActionBar)
            dialog = window
            window.requestWindowFeature(Window.FEATURE_NO_TITLE)
            val playback = ExoPlayer.Builder(activity).build()
            player = playback
            closeCurrent = ::close
            lifecycle?.addObserver(observer)
            window.setOnDismissListener { close() }
            attachVeilFrameDialogOwners(window, activity)
            window.setContentView(ComposeView(activity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    VeilFrameExpressiveTheme(context = activity) {
                        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
                            TextButton(onClick = { close() }, modifier = Modifier.align(Alignment.End)) {
                                Text(stringResource(R.string.vf_common_close), color = Color.White)
                            }
                            AndroidView(
                                factory = { ctx -> PlayerView(ctx).apply {
                                    useController = true
                                    this.player = playback
                                } },
                                onRelease = { it.player = null },
                                modifier = Modifier.fillMaxWidth().weight(1f),
                            )
                        }
                    }
                }
            })
            playback.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = failed()
            })
            playback.setMediaItem(MediaItem.fromUri(uri))
            window.show()
            playback.prepare()
            playback.play()
        } catch (_: Exception) {
            failed()
        }
    }
}

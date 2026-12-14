package com.veilframe.app.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.arthenica.ffmpegkit.FFmpegKit
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.ui.dialogs.showWithTypography
import com.google.android.material.slider.Slider
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogVideoAspectBinding
import com.veilframe.app.databinding.DialogVideoAudioBinding
import com.veilframe.app.databinding.DialogVideoColorBinding
import com.veilframe.app.databinding.DialogVideoScaleBinding
import com.veilframe.app.databinding.DialogVideoSpeedBinding
import com.veilframe.app.databinding.DialogVideoTrimBinding
import com.veilframe.app.databinding.LayoutVideoStudioBinding
import com.veilframe.app.media.preview.VideoColorFilterHelper
import com.veilframe.app.ui.dock.FloatingActionState
import com.veilframe.app.ui.dock.FloatingDockStateController
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.ui.motion.MotionSpec
import com.veilframe.app.ui.motion.MorphDialogController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.PiiRedactionDialog
import com.veilframe.app.privacy.PiiRedactableItem
import com.veilframe.app.privacy.PiiRedactionStyle
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import java.io.File
import java.util.Locale


/**
 * Controller managing the Mobile Video Studio workspace.
 * Coordinates between UI controls, edit models, and the dedicated VideoPlayerController.
 */
data class StudioVideoItem(
    val uri: Uri,
    val file: File,
    val displayName: String,
    val originalBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    var thumbnailBitmap: Bitmap? = null,
    val editState: VideoEditState = VideoEditState(),
    var copyJob: Job? = null
)

class VideoStudioController(
    internal val activity: AppCompatActivity,
    internal val binding: LayoutVideoStudioBinding,
    val playerController: VideoPlayerController,
    internal val safManager: SafDestinationManager,
    internal val scope: CoroutineScope,
    internal val onPickVideoRequest: () -> Unit,
    internal val onAddMoreVideoRequest: () -> Unit = onPickVideoRequest,
    internal val onPickFolderRequest: () -> Unit,
    internal val onExportFileRequest: (File) -> Unit,
    internal val onShareFileRequest: (File, String) -> Unit,
    internal val onNavigateHome: () -> Unit
) : com.veilframe.app.navigation.ToolWorkStateContract {
    val editState = VideoEditState()
    val outputConfig = VideoOutputConfig()

    val selectedMediaList = mutableListOf<StudioVideoItem>()
    var currentMediaIndex: Int = 0
        private set
    val currentItem: StudioVideoItem? get() = selectedMediaList.getOrNull(currentMediaIndex)

    val selectedUri: Uri? get() = currentItem?.uri
    val originalFile: File? get() = currentItem?.file
    val originalBytes: Long get() = currentItem?.originalBytes ?: 0L
    internal var lastResultFile: File? = null
    internal val videoSessionRegistry = VideoSessionRegistry { id -> FFmpegKit.cancel(id) }

    internal var compressionJob: Job? = null
    internal var piiScanJob: Job? = null
    internal var reframeJob: Job? = null
    internal var isScrubbing: Boolean = false
    @Volatile internal var activeGeneration: Long = 0L
    internal val loadToken = java.util.concurrent.atomic.AtomicLong(0L)
    internal var loadJob: Job?=null
    @Volatile internal var released=false
    internal val ownedVideoFiles=linkedSetOf<File>()
    internal val videoFileLeases=ResourceLeases<File>(identity=false) { it.delete() }

    internal fun launchVideoRead(files: List<File>,block: suspend CoroutineScope.()->Unit): Job {
        val leases=mutableListOf<()->Unit>()
        try {
            for(file in files.distinct()) leases.add(videoFileLeases.acquire(file))
            return scope.launch(Dispatchers.IO,block=block).also { job ->
                job.invokeOnCompletion { leases.forEach { it() } }
            }
        } catch(failure: Throwable) {
            leases.forEach { it() }
            throw failure
        }
    }
    internal lateinit var floatingDockController: FloatingDockStateController

    internal val TAG = "VeilFrame.VideoStudio"
    internal var piiEngine: PiiNcnnEngine? = null
    internal val piiLock=Any()

    internal fun getOrInitPiiEngine(): PiiNcnnEngine? = synchronized(piiLock) {
        if(released) return@synchronized null
        if (piiEngine == null) {
            try {
                piiEngine = PiiNcnnEngine(activity)
            } catch (t: Throwable) {
                Log.w(TAG, "PiiNcnnEngine initialization failed: ${t.message}")
            }
        }
        piiEngine
    }

    internal var stabilizationJob: Job? = null
    internal var videoRedactionJob: Job? = null
    internal val isFloatingDockReady: Boolean get() = ::floatingDockController.isInitialized

    fun initWorkspace() = bindWorkspaceControls()

    fun onDestinationFolderSelected(uri: Uri) {
        safManager.takePersistablePermission(uri)
        safManager.videoDestinationUri = uri
        val name = safManager.getFolderDisplayName(uri)
        safManager.videoDestinationName = name
        binding.tvVidDestinationPath.text = name
    }

    internal var isUpdatingSlidersProgrammatically: Boolean = false

    internal fun updateRangeSliderSafely(
        slider: com.google.android.material.slider.RangeSlider,
        from: Float,
        to: Float,
        start: Float,
        end: Float
    ) {
        val safeFrom = from
        val safeTo = if (to <= safeFrom) safeFrom + 1f else to
        val safeStart = start.coerceIn(safeFrom, safeTo)
        val safeEnd = end.coerceIn(safeStart, safeTo)

        isUpdatingSlidersProgrammatically = true
        try {
            slider.stepSize = 0f
            slider.valueFrom = minOf(slider.valueFrom, safeFrom)
            slider.valueTo = maxOf(slider.valueTo, safeTo)
            slider.values = listOf(safeStart, safeEnd)
            slider.valueFrom = safeFrom
            slider.valueTo = safeTo
        } catch (e: Exception) {
            Log.w("VeilFrame.VideoStudio", "Error updating RangeSlider: ${e.message}")
        } finally {
            isUpdatingSlidersProgrammatically = false
        }
    }

    internal fun updateSliderSafely(
        slider: com.google.android.material.slider.Slider,
        from: Float,
        to: Float,
        value: Float
    ) {
        val safeFrom = from
        val safeTo = if (to <= safeFrom) safeFrom + 1f else to
        val safeVal = value.coerceIn(safeFrom, safeTo)

        isUpdatingSlidersProgrammatically = true
        try {
            slider.stepSize = 0f
            slider.valueFrom = minOf(slider.valueFrom, safeFrom)
            slider.valueTo = maxOf(slider.valueTo, safeTo)
            slider.value = safeVal
            slider.valueFrom = safeFrom
            slider.valueTo = safeTo
        } catch (e: Exception) {
            Log.w("VeilFrame.VideoStudio", "Error updating Slider: ${e.message}")
        } finally {
            isUpdatingSlidersProgrammatically = false
        }
    }

    fun handleVideoSelected(uri: Uri) {
        handleVideosSelected(listOf(uri))
    }

    fun handleVideosSelected(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        clear()
        loadVideos(uris, isAppend = false)
    }

    fun handleVideosAdded(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        loadVideos(uris, isAppend = true)
    }

    private fun loadVideos(uris: List<Uri>, isAppend: Boolean) {
        val currentToken = loadToken.incrementAndGet()
        binding.playerBufferingBar.visibility = View.VISIBLE

        loadJob?.cancel()
        loadJob=scope.launch(Dispatchers.IO) {
            val newItems=mutableListOf<StudioVideoItem>()
            var adopted=false
            val cc=kotlin.coroutines.coroutineContext
            try {
                for(uri in uris) {
                    cc.ensureActive()
                    if(released || currentToken!=loadToken.get()) break
                    var staged: File?=null
                    var thumbnail: Bitmap?=null
                    try {
                        val displayName=getDisplayName(uri)
                        val ext=displayName.substringAfterLast('.', "").lowercase(Locale.US)
                        val supported=setOf("mp4","mov","m4v","webm","mkv","avi","3gp","flv","ts","wmv")
                        val mime=activity.contentResolver.getType(uri).orEmpty()
                        if(ext !in supported && mime.isNotEmpty() && !mime.startsWith("video/") &&
                            !mime.contains("matroska") && mime!="application/octet-stream") continue
                        val file=VideoStudioIntake.stage(activity.cacheDir,displayName) {
                            activity.contentResolver.openInputStream(uri)
                        }
                        staged=file
                        val retriever=MediaMetadataRetriever()
                        try {
                            // Inspect and preview the same private bytes that will be encoded.
                            retriever.setDataSource(file.absolutePath)
                            val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                                ?.takeIf { it>0 } ?: error("Unreadable video duration")
                            var width=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                                ?.takeIf { it>0 } ?: error("Unreadable video width")
                            var height=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                                ?.takeIf { it>0 } ?: error("Unreadable video height")
                            val rotation=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                            if(rotation==90 || rotation==270) { val tmp=width;width=height;height=tmp }
                            val (tw,th)=VideoThumbnailPolicy.fitWithin(width,height)
                            thumbnail=runCatching { retriever.getScaledFrameAtTime(0L,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,tw,th) }.getOrNull()
                            if(thumbnail==null && width.toLong()*height<=2_100_000L)
                                thumbnail=runCatching { retriever.getFrameAtTime(0L,MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }.getOrNull()
                            cc.ensureActive()
                            val initial=VideoEditState().apply {
                                reset(duration);originalWidth=width;originalHeight=height
                            }
                            newItems.add(StudioVideoItem(uri,file,displayName,file.length(),duration,width,height,thumbnail,initial))
                            staged=null
                            thumbnail=null
                        } finally { retriever.release() }
                    } catch(cancelled: CancellationException) { throw cancelled }
                    catch(failure: Exception) { Log.w(TAG,"Video import failed",failure) }
                    finally { thumbnail?.recycle();staged?.delete() }
                }
                withContext(Dispatchers.Main) {
                    if(released || currentToken!=loadToken.get() || activity.isFinishing || activity.isDestroyed)
                        return@withContext
                    binding.playerBufferingBar.visibility=View.GONE
                if (newItems.isEmpty()) {
                    if (!isAppend && selectedMediaList.isEmpty()) {
                        MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.vf_video_read_failed)
                            .setMessage(R.string.vf_video_read_failed_message)
                            .setPositiveButton(android.R.string.ok, null)
                            .showWithTypography()
                    }
                    return@withContext
                }

                val previousSize = selectedMediaList.size
                selectedMediaList.addAll(newItems)
                ownedVideoFiles.addAll(newItems.map { it.file })
                adopted=true

                binding.layoutVidEmptyState.visibility = View.GONE
                binding.layoutVidSelectedState.visibility = View.VISIBLE
                binding.btnVidClearAll.isEnabled = true
                binding.toolVidTrim.isEnabled = true
                binding.toolVidTrim.alpha = 1.0f
                val isWhatsapp = outputConfig.targetPreset == "WhatsApp Status"
                binding.toolVidScale.isEnabled = !isWhatsapp
                binding.toolVidScale.alpha = if (isWhatsapp) 0.38f else 1.0f
                binding.toolVidColor.isEnabled = true
                binding.toolVidColor.alpha = 1.0f
                binding.toolVidSpeed.isEnabled = true
                binding.toolVidSpeed.alpha = 1.0f
                binding.toolVidAspect.isEnabled = true
                binding.toolVidAspect.alpha = 1.0f
                binding.btnVidAutoReframe.isEnabled = true
                binding.btnVidAutoReframe.alpha = 1.0f
                updateReframeButtonState()
                binding.btnVidStabilize.isEnabled = true
                binding.btnVidStabilize.alpha = 1.0f
                updateStabilizeButtonState()
                binding.btnVidPiiRedact.isEnabled = true
                binding.btnVidPiiRedact.alpha = 1.0f
                updatePiiButtonState()
                val isGif = outputConfig.outputMode == VideoOutputMode.GIF
                binding.toolVidAudio.isEnabled = !isGif
                binding.toolVidAudio.alpha = if (isGif) 0.38f else 1.0f
                binding.chipGroupVidAudio.isEnabled = !isGif
                binding.chipGroupVidAudio.alpha = if (isGif) 0.38f else 1.0f
                binding.chipVidAudioKeep.isEnabled = !isGif
                binding.chipVidAudioRemove.isEnabled = !isGif
                binding.btnVidExecute.isEnabled = true
                binding.btnVidExecute.alpha = 1.0f
                binding.btnFloatingExecute.isEnabled = true
                binding.btnFloatingExecute.alpha = 1.0f

                if (!isAppend || previousSize == 0) {
                    selectMediaIndexInternal(0,false)
                } else {
                    selectMediaIndex(previousSize)
                }
                binding.btnVidExecute.text = "Compress"
                }
            } finally {
                if(!adopted) newItems.forEach { it.thumbnailBitmap?.recycle();it.file.delete() }
            }
        }
    }

    fun selectMediaIndex(index: Int)=selectMediaIndexInternal(index,true)

    private fun selectMediaIndexInternal(index: Int,persistDraft: Boolean) {
        if(released || index !in selectedMediaList.indices) return
        activeGeneration++
        reframeJob?.cancel()
        reframeJob = null
        piiScanJob?.cancel()
        piiScanJob = null
        compressionJob?.cancel()
        videoSessionRegistry.cancel(compressionJob)
        compressionJob = null
        stabilizationJob?.cancel()
        videoSessionRegistry.cancel(stabilizationJob)
        stabilizationJob = null
        videoRedactionJob?.cancel()
        videoSessionRegistry.cancel(videoRedactionJob)
        videoRedactionJob = null
        lastResultFile = null

        VideoStudioIntake.persistDraft(currentItem?.editState,editState,persistDraft)

        currentMediaIndex = index
        val item = selectedMediaList[index]

        // Restore target item's edit state
        editState.copyFrom(item.editState)
        if (editState.durationMs == 0L && item.durationMs > 0L) {
            editState.reset(item.durationMs)
            editState.originalWidth = item.width
            editState.originalHeight = item.height
            item.editState.copyFrom(editState)
        }

        val durSec = (item.durationMs / 1000.0).toFloat().coerceAtLeast(1f)
        updateSliderSafely(binding.playerScrubber, 0f, durSec, 0f)

        binding.tvVidFileName.text = item.displayName
        binding.tvVidFileDetails.text = "${formatBytes(item.originalBytes)} • ${formatDuration(item.durationMs)} • ${item.width}x${item.height}"
        binding.tvVidTrimDurationLabel.text = "Trimmed: ${formatDuration(item.durationMs)}"
        binding.tvPlayerPosition.text = "00:00.0"
        binding.tvPlayerTotalDuration.text = formatDuration(item.durationMs)
        binding.tvPlayerSpeedBadge.text = "${editState.speed}×"
        binding.tvVidBeforeStats.text = "${formatBytes(item.originalBytes)} • ${formatDuration(item.durationMs)} • ${item.width}x${item.height}"

        val baseName = item.displayName.substringBeforeLast('.')
        binding.etVidOutputFilename.setText("compressed_${baseName}.${outputConfig.format.lowercase(Locale.US)}")

        binding.imgVidThumb.setImageBitmap(item.thumbnailBitmap)
        binding.imgVidPreview.setImageBitmap(item.thumbnailBitmap)
        binding.imgVidPreview.visibility=if(item.thumbnailBitmap!=null) View.VISIBLE else View.GONE

        binding.playerBufferingBar.visibility = View.VISIBLE
        playerController.onPreparedListener = { _, _, _ ->
            binding.playerBufferingBar.visibility = View.GONE
            binding.imgVidPreview.visibility = View.GONE
        }
        playerController.onErrorListener = { what, extra ->
            binding.playerBufferingBar.visibility = View.GONE
            Log.w("VeilFrame.VideoStudio", "MediaPlayer error: what=$what extra=$extra")
        }
        playerController.setDataSource(Uri.fromFile(item.file))

        applyAspectRatioPreview()
        applyColorProfile(editState.colorProfile)
        updateReframeButtonState()
        updateStabilizeButtonState()
        updatePiiButtonState()
        updateNavigationUi()
        refreshStats()
        updateEditSummary()
        syncFloatingDockState()
    }

    private fun updateNavigationUi() {
        val total = selectedMediaList.size
        if (total > 1) {
            binding.layoutVidNavRow.visibility = View.VISIBLE
            binding.scrollVidThumbnails.visibility = View.VISIBLE
            binding.tvVidPagination.text = "${currentMediaIndex + 1} / $total"
            binding.btnVidPrev.isEnabled = currentMediaIndex > 0
            binding.btnVidNext.isEnabled = currentMediaIndex < total - 1
            binding.tvVidSelectedCount.text = "$total videos selected"
            renderThumbnailStrip()
        } else {
            binding.layoutVidNavRow.visibility = View.GONE
            binding.scrollVidThumbnails.visibility = View.GONE
            if (total == 1) {
                binding.tvVidSelectedCount.text = "1 video selected"
            }
        }
    }

    private fun renderThumbnailStrip() {
        val strip = binding.layoutVidThumbStrip
        strip.removeAllViews()
        val density = activity.resources.displayMetrics.density
        val sizePx = (48 * density).toInt()
        val marginPx = (4 * density).toInt()

        for ((idx, item) in selectedMediaList.withIndex()) {
            val card = com.google.android.material.card.MaterialCardView(activity).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }
                radius = 6 * density
                strokeWidth = if (idx == currentMediaIndex) (2 * density).toInt() else 0
                strokeColor = activity.getColor(R.color.vf_primary)
                cardElevation = if (idx == currentMediaIndex) 4 * density else 0f
            }
            val iv = android.widget.ImageView(activity).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setImageBitmap(item.thumbnailBitmap)
            }
            card.addView(iv)
            card.setOnClickListener { selectMediaIndex(idx) }
            strip.addView(card)
        }
    }

    fun removeCurrentItem() {
        if (selectedMediaList.isEmpty()) return
        val item=selectedMediaList.removeAt(currentMediaIndex)
        binding.imgVidThumb.setImageDrawable(null)
        binding.imgVidPreview.setImageDrawable(null)
        binding.layoutVidThumbStrip.removeAllViews()
        if(selectedMediaList.isEmpty()) clear()
        else {
            currentMediaIndex=currentMediaIndex.coerceAtMost(selectedMediaList.lastIndex)
            selectMediaIndexInternal(currentMediaIndex,false)
        }
        item.thumbnailBitmap?.recycle()
        // Retain prior comparison sources until workspace retirement; native
        // readers hold their own lease even when a job reference is replaced.
    }

    fun applyAspectRatioPreview() {
        val viewport = binding.videoPlayerViewport
        val params = viewport.layoutParams as? FrameLayout.LayoutParams ?: return
        val container = binding.cardVidPlayerContainer

        container.post {
            val containerW = container.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
            val containerH = container.height.takeIf { it > 0 } ?: (240 * activity.resources.displayMetrics.density).toInt()
            val containerAspect = containerW.toFloat() / containerH.toFloat()

            if (editState.aspect == "Custom Crop") {
                val factor = 1.0f - (editState.customCropPercent / 100f).coerceIn(0f, 0.8f)
                val vidW = editState.originalWidth.takeIf { it > 0 } ?: currentItem?.width ?: 0
                val vidH = editState.originalHeight.takeIf { it > 0 } ?: currentItem?.height ?: 0
                if (vidW > 0 && vidH > 0) {
                    val videoAspect = vidW.toFloat() / vidH.toFloat()
                    val (baseW, baseH) = if (videoAspect > containerAspect) {
                        containerW to ((containerW / videoAspect).toInt().coerceAtMost(containerH))
                    } else {
                        ((containerH * videoAspect).toInt().coerceAtMost(containerW)) to containerH
                    }
                    params.width = (baseW * factor).toInt().coerceAtLeast(100)
                    params.height = (baseH * factor).toInt().coerceAtMost(containerH).coerceAtLeast(100)
                } else {
                    params.width = (containerW * factor).toInt().coerceAtLeast(100)
                    params.height = (containerH * factor).toInt().coerceAtLeast(100)
                }
            } else {
                val ratioSpec = AspectSpec.fromString(editState.aspect)
                if (ratioSpec is AspectSpec.Ratio) {
                    val targetRatio = ratioSpec.aspect
                    if (containerAspect > targetRatio) {
                        params.height = containerH
                        params.width = (containerH * targetRatio).toInt().coerceAtMost(containerW)
                    } else {
                        params.width = containerW
                        params.height = (containerW / targetRatio).toInt().coerceAtMost(containerH)
                    }
                } else {
                    val vidW = editState.originalWidth.takeIf { it > 0 } ?: currentItem?.width ?: 0
                    val vidH = editState.originalHeight.takeIf { it > 0 } ?: currentItem?.height ?: 0
                    if (vidW > 0 && vidH > 0) {
                        val videoAspect = vidW.toFloat() / vidH.toFloat()
                        if (videoAspect > containerAspect) {
                            params.width = containerW
                            params.height = (containerW / videoAspect).toInt().coerceAtMost(containerH)
                        } else {
                            params.height = containerH
                            params.width = (containerH * videoAspect).toInt().coerceAtMost(containerW)
                        }
                    } else {
                        params.width = FrameLayout.LayoutParams.MATCH_PARENT
                        params.height = FrameLayout.LayoutParams.MATCH_PARENT
                    }
                }
            }
            params.gravity = Gravity.CENTER
            viewport.layoutParams = params

            // Live preview rotation and mirror orientation
            binding.videoTextureView.rotation = editState.rotationAngle.toFloat()
            binding.videoTextureView.scaleX = if (editState.flipH) -1f else 1f
            binding.videoTextureView.scaleY = if (editState.flipV) -1f else 1f
        }
    }

    internal fun toggleMute() {
        val newMuted = !playerController.isMuted
        playerController.setMute(newMuted)
        editState.audioMode = if (newMuted) AudioMode.MUTE else AudioMode.KEEP
        binding.btnPlayerMute.setIconResource(if (newMuted) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume)
        if (newMuted) {
            binding.chipVidAudioRemove.isChecked = true
        } else {
            binding.chipVidAudioKeep.isChecked = true
        }
        refreshStats()
        updateEditSummary()
        Toast.makeText(activity, if (newMuted) "Player muted" else "Player unmuted", Toast.LENGTH_SHORT).show()
    }

    fun setEncodingControlsLockedForWhatsapp(locked: Boolean) {
        val alpha = if (locked) 0.38f else 1.0f
        val isInteractive = !locked

        // 1. Container format chips
        if (locked) {
            binding.chipVidMp4.isChecked = true
        }
        for (i in 0 until binding.chipGroupVidFormat.childCount) {
            binding.chipGroupVidFormat.getChildAt(i).isEnabled = isInteractive
        }
        binding.chipGroupVidFormat.alpha = alpha

        // 2. Encoder codec chips
        if (locked) {
            binding.chipVidCodecH264.isChecked = true
        }
        for (i in 0 until binding.chipGroupVidCodec.childCount) {
            binding.chipGroupVidCodec.getChildAt(i).isEnabled = isInteractive
        }
        binding.chipGroupVidCodec.alpha = alpha

        // 3. Encoder speed preset chips (Slow / Medium / Fast compression efficiency)
        for (i in 0 until binding.chipGroupVidSpeedPreset.childCount) {
            binding.chipGroupVidSpeedPreset.getChildAt(i).isEnabled = isInteractive
        }
        binding.chipGroupVidSpeedPreset.alpha = alpha

        // 3b. Pixel color format chips
        for (i in 0 until binding.chipGroupVidPixFmt.childCount) {
            binding.chipGroupVidPixFmt.getChildAt(i).isEnabled = isInteractive
        }
        binding.chipGroupVidPixFmt.alpha = alpha

        // 4. Quality slider & label
        binding.sliderVidQuality.isEnabled = isInteractive
        binding.sliderVidQuality.alpha = alpha
        binding.tvVidQualityValue.alpha = alpha

        // 5. Output resolution chips (WhatsApp Status uses dedicated Status Resolution selector)
        for (i in 0 until binding.chipGroupVidResolution.childCount) {
            binding.chipGroupVidResolution.getChildAt(i).isEnabled = isInteractive
        }
        binding.chipGroupVidResolution.alpha = alpha

        // 6. Scale tool button
        val hasMedia = selectedMediaList.isNotEmpty() && currentItem != null
        binding.toolVidScale.isEnabled = isInteractive && hasMedia
        binding.toolVidScale.alpha = if (isInteractive && hasMedia) 1.0f else 0.38f
    }

    fun updateUiForOutputMode() {
        val isGif = outputConfig.outputMode == VideoOutputMode.GIF
        val hasMedia = selectedMediaList.isNotEmpty() && currentItem != null

        if (isGif) {
            binding.chipGroupVidCodec.visibility = View.GONE
            binding.toolVidAudio.isEnabled = false
            binding.toolVidAudio.alpha = 0.38f
            binding.chipGroupVidAudio.visibility = View.GONE
            editState.audioMode = AudioMode.MUTE
        } else {
            binding.chipGroupVidCodec.visibility = View.VISIBLE
            binding.chipGroupVidAudio.visibility = View.VISIBLE
            binding.toolVidAudio.isEnabled = hasMedia
            binding.toolVidAudio.alpha = if (hasMedia) 1.0f else 0.38f
            binding.chipGroupVidAudio.isEnabled = hasMedia
            binding.chipGroupVidAudio.alpha = if (hasMedia) 1.0f else 0.38f
            for (i in 0 until binding.chipGroupVidAudio.childCount) {
                binding.chipGroupVidAudio.getChildAt(i).isEnabled = hasMedia
            }
        }
    }

    fun updateOutputFilenameExtension() {
        val currentName = binding.etVidOutputFilename.text.toString().trim()
        if (currentName.isNotEmpty()) {
            val base = currentName.substringBeforeLast('.')
            val ext = if (outputConfig.outputMode == VideoOutputMode.GIF) "gif" else outputConfig.format.lowercase()
            binding.etVidOutputFilename.setText("${base}.${ext}")
        }
    }

    fun refreshStats() = refreshStatsInternal()
    fun updateEditSummary() = updateEditSummaryInternal()
    fun resetEdits() = resetEditsInternal()
    fun applySmartAutoReframe(originView: View? = null) = applySmartAutoReframeInternal(originView)
    fun toggleStabilization(originView: View? = null) = toggleStabilizationInternal(originView)
    fun runVideoPiiRedaction() = runVideoPiiRedactionInternal()

    fun execute() {
        handleExecute()
    }

    fun release() {
        released=true
        activeGeneration++
        loadToken.incrementAndGet()
        loadJob?.cancel()
        reframeJob?.cancel()
        reframeJob = null
        stabilizationJob?.cancel()
        stabilizationJob = null
        videoRedactionJob?.cancel()
        videoRedactionJob = null
        piiScanJob?.cancel()
        piiScanJob = null
        compressionJob?.cancel()
        compressionJob = null
        videoSessionRegistry.cancelAll()
        val engine=synchronized(piiLock) { piiEngine.also { piiEngine=null } }
        if(engine!=null) CoroutineScope(Dispatchers.IO).launch { runCatching { engine.close() } }
        playerController.clearMedia()
        binding.imgVidThumb.setImageDrawable(null)
        binding.imgVidPreview.setImageDrawable(null)
        binding.layoutVidThumbStrip.removeAllViews()
        selectedMediaList.forEach { it.thumbnailBitmap?.recycle() }
        selectedMediaList.clear()
        ownedVideoFiles.forEach(videoFileLeases::retire)
        ownedVideoFiles.clear()
    }

    override fun hasPickedMedia(): Boolean = selectedMediaList.isNotEmpty()
    override fun hasUnsavedWork(): Boolean = selectedMediaList.isNotEmpty() || lastResultFile != null
    override val isProcessing: Boolean
        get() = compressionJob?.isActive == true || stabilizationJob?.isActive == true ||
            videoRedactionJob?.isActive == true
    override val supportsBackgroundExecution: Boolean
        get() = true

    override fun discardAndReleaseAllResources() {
        clear()
        VideoStudioForegroundService.stop(activity)
    }

    override fun moveToBackground() {
        if (isProcessing) {
            VideoStudioForegroundService.start(activity, "Video Studio compression in background")
        }
    }

    fun cancelProcessing() {
        activeGeneration++
        VideoStudioForegroundService.stop(activity)
        compressionJob?.cancel()
        videoSessionRegistry.cancel(compressionJob)
        compressionJob = null
        binding.layoutVidProgress.visibility = View.GONE
        binding.btnVidExecute.text = "Compress"
        syncFloatingDockState()
    }

    fun clear() {
        activeGeneration++
        loadToken.incrementAndGet()
        loadJob?.cancel()
        loadJob=null
        reframeJob?.cancel()
        reframeJob = null
        piiScanJob?.cancel()
        piiScanJob = null
        cancelProcessing()
        stabilizationJob?.cancel()
        videoSessionRegistry.cancel(stabilizationJob)
        stabilizationJob = null
        videoRedactionJob?.cancel()
        videoSessionRegistry.cancel(videoRedactionJob)
        videoRedactionJob = null
        videoSessionRegistry.cancelAll()
        binding.imgVidThumb.setImageDrawable(null)
        binding.imgVidPreview.setImageDrawable(null)
        binding.layoutVidThumbStrip.removeAllViews()
        selectedMediaList.forEach { it.thumbnailBitmap?.recycle() }
        selectedMediaList.clear()
        currentMediaIndex = 0
        lastResultFile = null

        playerController.clearMedia()
        binding.videoTextureView.visibility = View.GONE
        binding.videoTextureView.alpha = 0f
        binding.videoTextureView.rotation = 0f
        binding.videoTextureView.scaleX = 1f
        binding.videoTextureView.scaleY = 1f

        // Only retire files admitted by this controller. Cancelled native
        // readers release their own leases after completion, not on cancel().
        ownedVideoFiles.forEach(videoFileLeases::retire)
        ownedVideoFiles.clear()

        binding.layoutVidNavRow.visibility = View.GONE
        binding.scrollVidThumbnails.visibility = View.GONE
        binding.layoutVidThumbStrip.removeAllViews()

        binding.imgVidThumb.setImageDrawable(null)
        binding.imgVidPreview.setImageDrawable(null)
        binding.layoutVidEmptyState.visibility = View.VISIBLE
        binding.layoutVidSelectedState.visibility = View.GONE
        binding.btnVidClearAll.isEnabled = false

        binding.toolVidTrim.isEnabled = false
        binding.toolVidTrim.alpha = 0.38f
        binding.toolVidScale.isEnabled = false
        binding.toolVidScale.alpha = 0.38f
        binding.toolVidColor.isEnabled = false
        binding.toolVidColor.alpha = 0.38f
        binding.toolVidSpeed.isEnabled = false
        binding.toolVidSpeed.alpha = 0.38f
        binding.toolVidAspect.isEnabled = false
        binding.toolVidAspect.alpha = 0.38f
        binding.btnVidAutoReframe.isEnabled = false
        binding.btnVidAutoReframe.alpha = 0.38f
        binding.btnVidStabilize.isEnabled = false
        binding.btnVidStabilize.alpha = 0.38f
        binding.btnVidPiiRedact.isEnabled = false
        binding.btnVidPiiRedact.alpha = 0.38f
        binding.toolVidAudio.isEnabled = false
        binding.toolVidAudio.alpha = 0.38f

        // Audio chips
        binding.chipGroupVidAudio.isEnabled = false
        binding.chipGroupVidAudio.alpha = 0.38f
        binding.chipVidAudioKeep.isEnabled = false
        binding.chipVidAudioRemove.isEnabled = false

        applyColorProfile("Original")

        binding.tvVidBeforeStats.text = "No video selected"
        binding.tvVidAfterStats.text = "Select a video to calculate"
        binding.tvVidActualStats.visibility = View.GONE
        binding.layoutVidResultActions.visibility = View.GONE
        binding.btnVidExecute.text = "Select video"
        binding.btnVidExecute.isEnabled = false
        binding.btnVidExecute.alpha = 0.38f
        binding.btnFloatingExecute.isEnabled = true
        binding.btnFloatingExecute.alpha = 1.0f

        editState.reset()
        updateReframeButtonState()
        updateStabilizeButtonState()
        updatePiiButtonState()
        applyAspectRatioPreview()
        updateEditSummary()
        if (::floatingDockController.isInitialized) {
            floatingDockController.transitionTo(FloatingActionState.EMPTY)
        }
    }

    // Tool Dialogs
    internal fun queryFileSize(uri: Uri): Long {
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst() && sizeIndex != -1) cursor.getLong(sizeIndex) else 0L
            } ?: 0L
        } catch (_: Exception) { 0L }
    }

    internal fun getDisplayName(uri: Uri): String {
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex != -1) cursor.getString(nameIndex) else "video.mp4"
            } ?: "video.mp4"
        } catch (_: Exception) { "video.mp4" }
    }

    internal fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var size = bytes.toDouble()
        var unitIndex = 0
        while (size >= 1024.0 && unitIndex < units.size - 1) {
            size /= 1024.0
            unitIndex++
        }
        return String.format(Locale.US, "%.1f %s", size, units[unitIndex])
    }

    internal fun formatDuration(millis: Long): String {
        val totalSec = millis / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        val msTenth = (millis % 1000) / 100
        return String.format(Locale.US, "%02d:%02d.%d", min, sec, msTenth)
    }

    /**
     * Synchronizes the floating quick action dock with current media and execution state.
     */
    fun syncFloatingDockState() {
        if (!::floatingDockController.isInitialized) return
        val hasMedia = (selectedMediaList.isNotEmpty() && currentItem != null)
        val isBusy = (compressionJob?.isActive == true)
        val hasResult = (lastResultFile != null && lastResultFile?.exists() == true)

        if (!hasMedia) {
            floatingDockController.transitionTo(FloatingActionState.EMPTY)
            return
        }

        if (isBusy) {
            floatingDockController.transitionTo(FloatingActionState.PROCESSING)
            return
        }

        if (hasResult) {
            floatingDockController.transitionTo(
                FloatingActionState.COMPLETED,
                actionTitle = "Save Video",
                actionIcon = R.drawable.ic_action_save,
                secondaryTitle = "Share",
                secondaryIcon = R.drawable.ic_action_share
            )
        } else {
            floatingDockController.transitionTo(
                FloatingActionState.READY,
                actionTitle = "Compress Video",
                actionIcon = R.drawable.ic_compress
            )
        }
    }
}

package com.veilframe.app.ui.picker

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.setFragmentResult
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.veilframe.app.R
import com.veilframe.app.ui.compose.picker.SharedSourcePickerContent
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme

/**
 * Shared modal source picker offering Camera, Photos, and Files.
 * Uses Android's lifecycle-safe FragmentResult API to avoid retained callback leaks.
 * Unified across Image Studio, Video Studio, Document Scanner, Background Remover,
 * Image Quality, and Sanitizer workspaces.
 */
class SharedSourcePickerSheet : BottomSheetDialogFragment() {

    enum class SourceType {
        CAMERA,
        PHOTOS,
        FILES
    }

    enum class MediaType {
        IMAGE_ONLY,
        VIDEO_ONLY,
        IMAGE_AND_VIDEO,
        DOCUMENT_ONLY
    }

    enum class Mode {
        MEDIA,
        IMAGE,
        VIDEO,
        DOCUMENT_SCANNER
    }

    // Optional legacy callback for direct in-memory invocation
    private var onSourceSelected: ((SourceType) -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val args = arguments
        val requestKey = args?.getString(ARG_REQUEST_KEY) ?: DEFAULT_REQUEST_KEY
        val modeName = args?.getString(ARG_MODE) ?: Mode.MEDIA.name
        val mode = runCatching { Mode.valueOf(modeName) }.getOrDefault(Mode.MEDIA)
        val customTitle = args?.getString(ARG_TITLE)
        val isCameraEnabled = args?.getBoolean(ARG_CAMERA_ENABLED, true) ?: true
        val cameraDisabledReason = args?.getString(ARG_CAMERA_DISABLED_REASON)

        val ctx = requireContext()
        val (title, cameraLabel, photosLabel, filesLabel) = when (mode) {
            Mode.DOCUMENT_SCANNER -> PickerLabels(
                customTitle ?: ctx.getString(R.string.vf_picker_title_scan_doc),
                ctx.getString(R.string.vf_picker_take_photo),
                ctx.getString(R.string.vf_picker_choose_photos),
                ctx.getString(R.string.vf_picker_import_files),
            )
            Mode.IMAGE -> PickerLabels(
                customTitle ?: ctx.getString(R.string.vf_picker_title_select_image),
                ctx.getString(R.string.vf_picker_camera),
                ctx.getString(R.string.vf_picker_photos),
                ctx.getString(R.string.vf_picker_files),
            )
            Mode.VIDEO -> PickerLabels(
                customTitle ?: ctx.getString(R.string.vf_picker_title_select_video),
                ctx.getString(R.string.vf_picker_record),
                ctx.getString(R.string.vf_picker_videos),
                ctx.getString(R.string.vf_picker_files),
            )
            Mode.MEDIA -> PickerLabels(
                customTitle ?: ctx.getString(R.string.vf_picker_title_choose_media),
                ctx.getString(R.string.vf_picker_camera),
                ctx.getString(R.string.vf_picker_photos),
                ctx.getString(R.string.vf_picker_files),
            )
        }
        return ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = ctx) {
                    SharedSourcePickerContent(
                        title = title,
                        cameraLabel = cameraLabel,
                        photosLabel = photosLabel,
                        filesLabel = filesLabel,
                        isCameraEnabled = isCameraEnabled,
                        cameraDisabledReason = cameraDisabledReason,
                        onSelect = { source -> notifySelection(requestKey, source) },
                        onCancel = { dismiss() },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    private data class PickerLabels(
        val title: String,
        val camera: String,
        val photos: String,
        val files: String,
    )

    private fun notifySelection(requestKey: String, sourceType: SourceType) {
        setFragmentResult(
            requestKey,
            android.os.Bundle().apply {
                putString(EXTRA_SOURCE_TYPE, sourceType.name)
            },
        )
        onSourceSelected?.invoke(sourceType)
        dismiss()
    }

    companion object {
        const val TAG = "SharedSourcePickerSheet"
        const val DEFAULT_REQUEST_KEY = "request_shared_source_picker"
        const val EXTRA_SOURCE_TYPE = "extra_source_type"
        const val ARG_REQUEST_KEY = "arg_request_key"
        const val ARG_TITLE = "arg_title"
        const val ARG_MODE = "arg_mode"
        const val ARG_CAMERA_ENABLED = "arg_camera_enabled"
        const val ARG_CAMERA_DISABLED_REASON = "arg_camera_disabled_reason"

        /**
         * Lifecycle-safe factory accepting a requestKey for [setFragmentResult].
         */
        fun newInstance(
            requestKey: String = DEFAULT_REQUEST_KEY,
            title: String? = null,
            mode: Mode = Mode.MEDIA,
            isCameraEnabled: Boolean = true,
            cameraDisabledReason: String? = null
        ): SharedSourcePickerSheet {
            return SharedSourcePickerSheet().apply {
                arguments = android.os.Bundle().apply {
                    putString(ARG_REQUEST_KEY, requestKey)
                    putString(ARG_TITLE, title)
                    putString(ARG_MODE, mode.name)
                    putBoolean(ARG_CAMERA_ENABLED, isCameraEnabled)
                    putString(ARG_CAMERA_DISABLED_REASON, cameraDisabledReason)
                }
            }
        }

        /**
         * Convenience factory that also supports direct callback invocation.
         */
        fun newInstanceWithCallback(
            requestKey: String = DEFAULT_REQUEST_KEY,
            title: String? = null,
            mode: Mode = Mode.MEDIA,
            isCameraEnabled: Boolean = true,
            cameraDisabledReason: String? = null,
            onSelected: (SourceType) -> Unit
        ): SharedSourcePickerSheet {
            return newInstance(requestKey, title, mode, isCameraEnabled, cameraDisabledReason).apply {
                this.onSourceSelected = onSelected
            }
        }

        /**
         * Backwards-compatible factory accepting [MediaType] and direct lambda.
         */
        fun newInstance(
            title: String? = null,
            mediaType: MediaType = MediaType.IMAGE_AND_VIDEO,
            isCameraEnabled: Boolean = true,
            cameraDisabledReason: String? = null,
            onSelected: (SourceType) -> Unit
        ): SharedSourcePickerSheet {
            val mode = when (mediaType) {
                MediaType.IMAGE_ONLY -> Mode.IMAGE
                MediaType.VIDEO_ONLY -> Mode.VIDEO
                MediaType.DOCUMENT_ONLY -> Mode.DOCUMENT_SCANNER
                MediaType.IMAGE_AND_VIDEO -> Mode.MEDIA
            }
            return newInstanceWithCallback(
                requestKey = DEFAULT_REQUEST_KEY,
                title = title,
                mode = mode,
                isCameraEnabled = isCameraEnabled,
                cameraDisabledReason = cameraDisabledReason,
                onSelected = onSelected
            )
        }
    }
}

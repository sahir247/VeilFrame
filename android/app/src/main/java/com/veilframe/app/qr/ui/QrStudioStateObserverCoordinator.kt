package com.veilframe.app.qr.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutQrStudioBinding
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.qr.AnimatedMediaHelper
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.model.ErrorCorrectionChoice
import com.veilframe.app.qr.model.FinderStyle
import com.veilframe.app.qr.model.FunctionType
import com.veilframe.app.qr.model.GradientType
import com.veilframe.app.qr.model.ImageColorStrategy
import com.veilframe.app.qr.model.ImageScaleMode
import com.veilframe.app.qr.model.LineDirection
import com.veilframe.app.qr.model.LineVariant
import com.veilframe.app.qr.model.LogoShape
import com.veilframe.app.qr.model.ModuleShape
import com.veilframe.app.qr.model.QrFrame
import com.veilframe.app.qr.model.QrPresetFormatter
import com.veilframe.app.qr.renderer.RngMode
import com.veilframe.app.qr.model.VeilFunctionDataStyle
import com.veilframe.app.qr.model.VeilFunctionType
import com.veilframe.app.qr.scanner.PayloadParser
import com.veilframe.app.qr.scanner.QrAction
import com.veilframe.app.qr.scanner.QrScanner
import com.veilframe.app.qr.scanner.action.QrActionExecutor
import com.veilframe.app.ui.motion.VeilFrameInteraction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors

import com.veilframe.app.qr.ui.QrStudioController.CameraUiState
import com.veilframe.app.qr.ui.QrStudioController.Mode

// =========================================================================
// 7. VIEWMODEL OBSERVATION
// =========================================================================
internal fun QrStudioController.observeViewModel() {
    activity.lifecycleScope.launch {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.state.collect { state ->
                val view = binding.scrollQrGenerate

                val previewImage = view.findViewById<ImageView>(R.id.qr_preview_image)
                val previewEmptyState = view.findViewById<View>(R.id.qr_preview_empty_state)
                val previewProgress = view.findViewById<View>(R.id.qr_preview_progress)
                val previewAnimationBadge = view.findViewById<View>(R.id.qr_preview_animation_badge)
                val animFrames = state.previewAnimatedFrames
                val isScanValid = state.scanabilityReport?.isScanReady == true

                if (animFrames.isNotEmpty()) {
                    previewAnimationBadge?.visibility = View.VISIBLE
                    previewImage.visibility = View.VISIBLE
                    previewEmptyState?.visibility = View.GONE
                    previewImage.contentDescription = "Animated QR code preview with " + animFrames.size + " frames for content: " + state.content + ". " + (if (isScanValid) "Verified scannable" else "Needs adjustment")
                    if (activePreviewFrames !== animFrames || previewAnimJob?.isActive != true) {
                        activePreviewFrames = animFrames
                        previewAnimJob?.cancel()
                        previewAnimJob = activity.lifecycleScope.launch {
                            var idx = 0
                            while (isActive && animFrames.isNotEmpty()) {
                                val frame = animFrames[idx % animFrames.size]
                                if (!frame.bitmap.isRecycled) {
                                    previewImage.setImageBitmap(frame.bitmap)
                                }
                                kotlinx.coroutines.delay(frame.durationMs.toLong().coerceIn(25L, 2000L))
                                idx = (idx + 1) % animFrames.size
                            }
                        }
                    }
                } else {
                    activePreviewFrames = null
                    previewAnimJob?.cancel()
                    previewAnimJob = null
                    previewAnimationBadge?.visibility = View.GONE
                    val staticBmp = state.bitmap
                    if (staticBmp != null && !staticBmp.isRecycled) {
                        previewImage.setImageBitmap(staticBmp)
                        previewImage.visibility = View.VISIBLE
                        previewEmptyState?.visibility = View.GONE
                        previewImage.contentDescription = "QR code preview for: " + state.content + ", style " + state.style.name + ". " + (if (isScanValid) "Verified scannable" else "Needs adjustment")
                    } else {
                        previewImage.setImageBitmap(null)
                        previewImage.visibility = View.GONE
                        previewEmptyState?.visibility = View.VISIBLE
                        previewImage.contentDescription = "Empty QR code preview. Enter content to generate."
                    }
                }

                previewProgress?.visibility = if (state.isRenderingPreview) View.VISIBLE else View.GONE

                val hasContent = state.content.isNotBlank()
                val isValidating = state.scanabilityReport == null && hasContent && state.errorMessage == null
                val canExport = hasContent && !state.isRenderingPreview && !state.isExporting
                val styleDef = com.veilframe.app.qr.registry.QrStyleRegistry.get(state.style)
                val hasSupportedSourceAnim = styleDef.supportsAnimatedSource && state.animatedFrames.size > 1
                val hasSupportedLogoAnim = styleDef.supportsAnimatedLogo && state.logoAnimatedFrames.size > 1
                val hasAnimationSource = hasSupportedSourceAnim || hasSupportedLogoAnim

                val exportStatusBanner = view.findViewById<TextView>(R.id.qr_export_status_banner)
                val neutralBannerColor = MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant)
                if (!hasContent) {
                    exportStatusBanner?.visibility = View.GONE
                } else if (state.isExporting) {
                    exportStatusBanner?.visibility = View.VISIBLE
                    exportStatusBanner?.text = "Exporting file..."
                    exportStatusBanner?.setTextColor(neutralBannerColor)
                } else if (state.errorMessage != null) {
                    exportStatusBanner?.visibility = View.VISIBLE
                    exportStatusBanner?.text = "Render failed — " + state.errorMessage
                    exportStatusBanner?.setTextColor(0xFFDC2626.toInt())
                } else if (isValidating || state.isRenderingPreview) {
                    exportStatusBanner?.visibility = View.VISIBLE
                    exportStatusBanner?.text = "Validating… Checking scan reliability before export"
                    exportStatusBanner?.setTextColor(neutralBannerColor)
                } else if (isScanValid) {
                    exportStatusBanner?.visibility = View.VISIBLE
                    exportStatusBanner?.text = "Preview verified scannable (≤512px) · High-resolution export verified at render time"
                    exportStatusBanner?.setTextColor(0xFF16A34A.toInt())
                } else {
                    exportStatusBanner?.visibility = View.VISIBLE
                    exportStatusBanner?.text = "Needs adjustment — Preview unverified; adjust contrast or tap Auto-Repair before export"
                    exportStatusBanner?.setTextColor(0xFFD97706.toInt())
                }

                val resHint = view.findViewById<TextView>(R.id.qr_resolution_hint)
                resHint?.text = "Preview rendered at ≤512px for responsive editing · Final export generates at " + state.outputSize + "px with strict decoder verification"

                view.findViewById<MaterialButton>(R.id.qr_save_btn)?.isEnabled = canExport
                view.findViewById<MaterialButton>(R.id.qr_save_svg_btn)?.isEnabled = canExport
                view.findViewById<MaterialButton>(R.id.qr_save_jpeg_btn)?.isEnabled = canExport
                view.findViewById<MaterialButton>(R.id.qr_save_gif_btn)?.isEnabled = canExport && hasAnimationSource
                view.findViewById<MaterialButton>(R.id.qr_save_video_btn)?.isEnabled = canExport && hasAnimationSource
                view.findViewById<MaterialButton>(R.id.qr_save_animated_svg_btn)?.isEnabled = canExport && hasAnimationSource
                view.findViewById<MaterialButton>(R.id.qr_share_btn)?.isEnabled = canExport

                val containerAnimatedExport = view.findViewById<LinearLayout>(R.id.container_animated_export)
                val animatedExportLabel = view.findViewById<TextView>(R.id.qr_animated_export_label)
                val animationStatusBanner = view.findViewById<TextView>(R.id.qr_animation_status_banner)

                containerAnimatedExport?.visibility = if (hasAnimationSource) View.VISIBLE else View.GONE
                animatedExportLabel?.visibility = if (hasAnimationSource) View.VISIBLE else View.GONE
                view.findViewById<View>(R.id.qr_btn_clear_animation)?.visibility =
                    if (state.animatedFrames.size > 1 || state.logoAnimatedFrames.size > 1) View.VISIBLE else View.GONE
                view.findViewById<View>(R.id.qr_remove_logo_btn)?.visibility = if (state.logo != null || state.logoAnimatedFrames.isNotEmpty()) View.VISIBLE else View.GONE
                view.findViewById<View>(R.id.qr_remove_source_img_btn)?.visibility = if (state.sourceImage != null || state.animatedFrames.isNotEmpty()) View.VISIBLE else View.GONE
                view.findViewById<View>(R.id.qr_remove_bg_btn)?.visibility = if (state.backgroundImage != null) View.VISIBLE else View.GONE
                view.findViewById<View>(R.id.qr_backdrop_image_remove_btn)?.visibility = if (state.backdropImage != null) View.VISIBLE else View.GONE
                view.findViewById<View>(R.id.qr_resample_backdrop_img_remove_btn)?.visibility = if (state.resampleBackdropImage != null) View.VISIBLE else View.GONE

                if (hasAnimationSource) {
                    val frameCount = maxOf(
                        if (hasSupportedSourceAnim) state.animatedFrames.size else 0,
                        if (hasSupportedLogoAnim) state.logoAnimatedFrames.size else 0
                    )
                    val previewCount = state.previewAnimatedFrames.size
                    animatedExportLabel?.text = "Animation source: $frameCount frames loaded (max ${state.maxAnimationFrames})"
                    animationStatusBanner?.text = "Animation playing: $frameCount loaded frames ($previewCount frames in continuous loop)"
                    animationStatusBanner?.setTextColor(0xFF16A34A.toInt())
                } else if (!styleDef.supportsAnimatedSource && state.animatedFrames.size > 1) {
                    animationStatusBanner?.text = "${styleDef.displayName} does not support animated Source/Backdrop video. Switch to Image Backdrop, Image Fill, or Image Resample — or animate your center Logo instead."
                    animationStatusBanner?.setTextColor(0xFFD97706.toInt())
                } else if (!styleDef.supportsAnimatedSource) {
                    animationStatusBanner?.text = "${styleDef.displayName} only supports an animated center Logo (GIF/WebP/video). Choose Image Backdrop, Image Fill, or Image Resample for full-canvas video motion."
                    animationStatusBanner?.setTextColor(neutralBannerColor)
                } else {
                    animationStatusBanner?.text = "No animation loaded. Import a GIF, WebP, or video (up to ${state.maxAnimationFrames} frames) for continuous preview & animated export."
                    animationStatusBanner?.setTextColor(neutralBannerColor)
                }

                view.findViewById<LinearLayout>(R.id.container_advanced_settings_body)?.visibility = if (state.isAdvancedExpanded) View.VISIBLE else View.GONE
                view.findViewById<ImageView>(R.id.qr_icon_toggle_advanced)?.setImageResource(if (state.isAdvancedExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more)

                view.findViewById<LinearLayout>(R.id.container_scanability_tech_details)?.visibility = if (state.isScanDetailsExpanded) View.VISIBLE else View.GONE
                view.findViewById<MaterialButton>(R.id.qr_scanability_details_toggle)?.text = if (state.isScanDetailsExpanded) "Hide" else "Details"

                val isCustom = state.quietZoneChoice != null
                val eff = vm.resolveEffectiveQuietZone()
                val quietZoneLabel = view.findViewById<TextView>(R.id.qr_quiet_zone_label)
                val quietZoneSlider = view.findViewById<Slider>(R.id.qr_quiet_zone_slider)
                quietZoneLabel?.text = if (isCustom) "Quiet Zone Margin: " + state.quietZoneChoice + " modules (Custom)" else "Quiet Zone Margin: " + eff + " modules (Default)"
                if (!isCustom && quietZoneSlider?.value?.toInt() != eff) {
                    quietZoneSlider?.value = eff.toFloat().coerceIn(0.0f, 10.0f)
                }

                applyStyleCapabilities(view, state, styleDef)
                syncWidgetsFromState(view, state)

                // Scanability Card
                val scanabilityCard = view.findViewById<MaterialCardView>(R.id.qr_scanability_card)
                val scanabilityIcon = view.findViewById<ImageView>(R.id.qr_scanability_icon)
                val scanabilityStatus = view.findViewById<TextView>(R.id.qr_scanability_status)
                val scanabilityDetails = view.findViewById<TextView>(R.id.qr_scanability_details)
                val scanabilityTechText = view.findViewById<TextView>(R.id.qr_scanability_tech_text)
                val autoRepairBtn = view.findViewById<MaterialButton>(R.id.qr_auto_repair_btn)

                state.scanabilityReport?.let { report ->
                    if (report.isScanReady) {
                        scanabilityCard?.setCardBackgroundColor(0x1816A34A)
                        scanabilityCard?.strokeColor = 0x4016A34A
                        scanabilityIcon?.setImageResource(R.drawable.ic_check_circle)
                        scanabilityIcon?.setColorFilter(0xFF16A34A.toInt())
                        scanabilityStatus.text = "Scanability: Verified"
                        scanabilityStatus.setTextColor(0xFF16A34A.toInt())
                        scanabilityDetails.text = ""
                        scanabilityDetails.visibility = View.GONE
                        val id = report.decodeResult.decoderId
                        val engine = when {
                            id.contains("wechat", ignoreCase = true) -> "WeChatQR"
                            id.contains("ml kit", ignoreCase = true) || id.contains("mlkit", ignoreCase = true) -> "Google ML Kit"
                            id.isNotBlank() -> id
                            else -> "WeChatQR"
                        }
                        val qz = state.design?.quietZoneModules ?: if (state.style == QrStyle.IMAGE || state.style == QrStyle.IMAGE_RESAMPLE || state.style == QrStyle.IMAGE_FILL) 1 else 4
                        val qzSuffix = if (qz == 1) "" else "s"
                        scanabilityTechText?.text = "Engine: " + engine + " | Latency: " + report.decodeResult.latencyMs + "ms | Quiet zone: " + qz + " module" + qzSuffix
                        autoRepairBtn.visibility = View.GONE
                        if (lastAnnouncedScanReady != true) {
                            lastAnnouncedScanReady = true
                            view.announceForAccessibility("QR code passed on-device scanability validation. Ready for export.")
                        }
                    } else {
                        scanabilityCard?.setCardBackgroundColor(0x18D97706)
                        scanabilityCard?.strokeColor = 0x50D97706
                        scanabilityIcon?.setImageResource(R.drawable.ic_info_outline)
                        scanabilityIcon?.setColorFilter(0xFFD97706.toInt())
                        scanabilityStatus.text = "Scanability: Unverified"
                        scanabilityStatus.setTextColor(0xFFD97706.toInt())
                        scanabilityDetails.visibility = View.VISIBLE
                        scanabilityDetails.text = "Preview could not be verified on-device. Export requires strict verification; adjust contrast or try Auto-Repair."
                        val errorMsg = report.decodeResult.error ?: "Decoder could not resolve patterns"
                        val warningText = if (report.warnings.isNotEmpty()) " | Warnings: " + report.warnings.joinToString("; ") else ""
                        scanabilityTechText?.text = "Diagnostic: " + errorMsg + warningText
                        autoRepairBtn.visibility = if (report.repairSuggestions.isNotEmpty()) View.VISIBLE else View.GONE
                        if (lastAnnouncedScanReady != false) {
                            lastAnnouncedScanReady = false
                            val warn = report.warnings.firstOrNull() ?: "Contrast or patterns unverified"
                            view.announceForAccessibility("QR code needs adjustment: " + warn + ". Auto-Repair is available.")
                        }
                    }
                    val detailsText = if (scanabilityDetails.text.isNullOrBlank()) "" else " " + scanabilityDetails.text
                    scanabilityCard?.contentDescription = "Scanability status: " + scanabilityStatus.text + "." + detailsText
                } ?: run {
                    if (scanabilityCard != null) {
                        scanabilityCard.setCardBackgroundColor(
                            MaterialColors.getColor(scanabilityCard, com.google.android.material.R.attr.colorSurfaceContainer)
                        )
                        scanabilityCard.strokeColor = MaterialColors.getColor(
                            scanabilityCard,
                            com.google.android.material.R.attr.colorOutlineVariant
                        )
                    }
                    scanabilityIcon?.setImageResource(R.drawable.ic_info_outline)
                    scanabilityIcon?.setColorFilter(
                        MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                    if (hasContent) {
                        scanabilityStatus.text = "Validating..."
                        scanabilityDetails.visibility = View.VISIBLE
                        scanabilityDetails.text = "Running on-device barcode validator..."
                        scanabilityTechText?.text = "Validating barcode scanability on device..."
                    } else {
                        scanabilityStatus.text = "Ready to generate"
                        scanabilityDetails.visibility = View.GONE
                        scanabilityTechText?.text = "On-device scanability verification activates automatically once content is entered."
                    }
                    scanabilityStatus.setTextColor(
                        MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                    autoRepairBtn.visibility = View.GONE
                    scanabilityCard?.contentDescription = "Scanability status: " + scanabilityStatus.text
                }

                // Progress overlay
                binding.qrLoadingProgress.visibility = if (state.isExporting) View.VISIBLE else View.GONE

                state.repairNotice?.let { notice ->
                    Snackbar.make(binding.root, "Auto-Repair: " + notice, Snackbar.LENGTH_LONG)
                        .setAction("Undo") { vm.undoAutoRepair() }
                        .show()
                    vm.clearRepairNotice()
                }

                state.saveResult?.let { msg ->
                    val snackbar = Snackbar.make(binding.root, msg, Snackbar.LENGTH_LONG)
                    val uriToView = state.lastSavedUri
                    if (uriToView != null) {
                        snackbar.setAction("View") {
                            try {
                                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uriToView, activity.contentResolver.getType(uriToView) ?: "image/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                activity.startActivity(viewIntent)
                            } catch (_: Exception) {
                                Toast.makeText(activity, "No application found to view file", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    snackbar.show()
                    vm.clearSaveResult()
                }

                state.errorMessage?.let { msg ->
                    Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
                }
            }
        }
    }
}


internal fun QrStudioController.resetFormAndUiToCleanSession() {
    val view = binding.scrollQrGenerate
    val previewImage = view.findViewById<ImageView>(R.id.qr_preview_image)
    val previewEmptyState = view.findViewById<View>(R.id.qr_preview_empty_state)
    isProgrammaticUiUpdate = true
    try {
        val editTextIds = intArrayOf(
            R.id.qr_content_input,
            R.id.qr_wifi_ssid,
            R.id.qr_wifi_password,
            R.id.qr_vcard_first_name,
            R.id.qr_vcard_last_name,
            R.id.qr_vcard_phone,
            R.id.qr_vcard_email,
            R.id.qr_vcard_org,
            R.id.qr_vcard_url,
            R.id.qr_email_recipient,
            R.id.qr_email_subject,
            R.id.qr_email_body,
            R.id.qr_sms_phone,
            R.id.qr_sms_body,
            R.id.qr_upi_vpa,
            R.id.qr_upi_amount,
            R.id.qr_upi_payee_name,
            R.id.qr_upi_note
        )
        for (id in editTextIds) {
            view.findViewById<EditText>(id)?.setText("")
        }
        view.findViewById<EditText>(R.id.qr_random_seed_input)?.setText("42")
        view.findViewById<Spinner>(R.id.qr_wifi_security_spinner)?.setSelection(0)
        view.findViewById<CheckBox>(R.id.qr_wifi_hidden_check)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_timing_only_white_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_align_only_white_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_asymmetric_qz_switch)?.isChecked = false
        view.findViewById<View>(R.id.container_asymmetric_qz)?.visibility = View.GONE
        view.findViewById<Slider>(R.id.qr_quiet_zone_slider)?.isEnabled = true
        view.findViewById<MaterialSwitch>(R.id.qr_bubble_ambient_switch)?.isChecked = true
        view.findViewById<MaterialSwitch>(R.id.qr_line_accent_rings_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_line_circuit_bridges_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_resample_backdrop_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_image_allow_transparent_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_resample_rng_switch)?.isChecked = false
        view.findViewById<MaterialSwitch>(R.id.qr_resample_dither_switch)?.isChecked = true
        view.findViewById<Slider>(R.id.qr_resample_min_version_slider)?.value = 6f
        view.findViewById<TextView>(R.id.qr_resample_min_version_label)?.text = "V6 (41x41)"
        view.findViewById<Slider>(R.id.qr_upi_amount_slider)?.value = 0f

        view.findViewById<ChipGroup>(R.id.qr_preset_chip_group)?.check(R.id.chip_preset_text)
        (view.findViewById<View>(R.id.qr_preset_chip_group)?.parent as? android.widget.HorizontalScrollView)?.scrollTo(0, 0)
        (view.findViewById<View>(R.id.qr_style_chip_group)?.parent as? android.widget.HorizontalScrollView)?.scrollTo(0, 0)
        (view.findViewById<View>(R.id.qr_line_direction_group)?.parent as? android.widget.HorizontalScrollView)?.scrollTo(0, 0)
        binding.scrollQrGenerate.scrollTo(0, 0)
        view.findViewById<View>(R.id.container_preset_text)?.visibility = View.VISIBLE
        view.findViewById<View>(R.id.container_preset_wifi)?.visibility = View.GONE
        view.findViewById<View>(R.id.container_preset_vcard)?.visibility = View.GONE
        view.findViewById<View>(R.id.container_preset_email)?.visibility = View.GONE
        view.findViewById<View>(R.id.container_preset_sms)?.visibility = View.GONE
        view.findViewById<View>(R.id.container_preset_upi)?.visibility = View.GONE

        previewImage?.setImageBitmap(null)
        previewImage?.visibility = View.GONE
        previewEmptyState?.visibility = View.VISIBLE
        view.findViewById<View>(R.id.qr_preview_animation_badge)?.visibility = View.GONE
        view.scrollTo(0, 0)
        syncWidgetsFromState(view, vm.state.value)
    } finally {
        isProgrammaticUiUpdate = false
    }
    if (currentMode != Mode.GENERATE) {
        currentMode = Mode.GENERATE
        binding.scrollQrGenerate.visibility = View.VISIBLE
        binding.containerQrScan.visibility = View.GONE
        binding.toggleQrMode.check(R.id.btnModeGenerate)
    }
}

internal fun QrStudioController.applyStyleCapabilities(
    view: View,
    state: QrStudioViewModel.UiState,
    def: com.veilframe.app.qr.registry.QrStyleDefinition
) {
    val showD25 = (state.style == QrStyle.D25)
    val showLine = (state.style == QrStyle.LINE)
    val showDsj = (state.style == QrStyle.DSJ)
    val showRandomRect = (state.style == QrStyle.RANDOM_RECTANGLE)
    val showBubble = (state.style == QrStyle.BUBBLE)
    val showFunction = (state.style == QrStyle.FUNCTION)
    val showStyleFunction = (state.style == QrStyle.STYLE_FUNCTION)
    val showConnectedOrganic = (state.style == QrStyle.CONNECTED_ORGANIC)
    val showImageFill = (state.style == QrStyle.IMAGE_FILL)
    val showPhotoRequired = vm.isSourcePhotoRequired(state.style, state.sourceImage) ||
        (state.style == QrStyle.IMAGE_FILL && state.sourceImage == null && state.animatedFrames.isEmpty())

    view.findViewById<LinearLayout>(R.id.container_style_d25)?.visibility = if (showD25) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_line)?.visibility = if (showLine) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_dsj)?.visibility = if (showDsj) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_random_rect)?.visibility = if (showRandomRect) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_bubble)?.visibility = if (showBubble) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_function)?.visibility = if (showFunction) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_style_function)?.visibility = if (showStyleFunction) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_connected_organic)?.visibility = if (showConnectedOrganic) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_style_image_fill)?.visibility = if (showImageFill) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_image_backdrop_required)?.visibility = if (showPhotoRequired) View.VISIBLE else View.GONE

    val hasAnyStyleSetting = showD25 || showLine || showDsj || showRandomRect || showBubble || showFunction || showStyleFunction || showConnectedOrganic || showImageFill || showPhotoRequired
    view.findViewById<MaterialCardView>(R.id.card_style_settings)?.visibility = if (hasAnyStyleSetting) View.VISIBLE else View.GONE
    view.findViewById<TextView>(R.id.qr_style_settings_title)?.text = "${def.displayName} Parameters"

    // Hardened Section 4 Color & Media gating per active style
    view.findViewById<View>(R.id.qr_fg_color_btn)?.visibility = if (def.supportsForegroundColor) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.qr_bg_color_btn)?.visibility = if (def.supportsBackgroundColor) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_palette_colors_row)?.visibility =
        if (def.supportsForegroundColor || def.supportsBackgroundColor) View.VISIBLE else View.GONE

    val sourceImgBtn = view.findViewById<MaterialButton>(R.id.qr_source_image_btn)
    sourceImgBtn?.alpha = 1.0f
    sourceImgBtn?.text = "Source"
    view.findViewById<View>(R.id.container_media_tile_source)?.visibility = if (def.supportsSourceImage) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_media_tile_bg_photo)?.visibility = if (def.supportsBackgroundImage) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_media_tile_backdrop)?.visibility = if (def.supportsBackdropCard) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_media_grid_row2)?.visibility =
        if (def.supportsBackgroundImage || def.supportsBackdropCard) View.VISIBLE else View.GONE

    // Hardened Advanced Geometry gating per active style
    view.findViewById<View>(R.id.container_geom_data_shape)?.visibility = if (def.supportsDataShape) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_geom_data_scale)?.visibility = if (def.supportsDataScale) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_geom_finder)?.visibility = if (def.supportsFinderStyle) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_geom_finder_colors)?.visibility = if (def.supportsFinderColors) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_geom_timing)?.visibility = if (def.supportsTimingAndAlignment) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_geom_alignment)?.visibility = if (def.supportsTimingAndAlignment) View.VISIBLE else View.GONE

    // Hardened Advanced inspector sections per active style
    view.findViewById<View>(R.id.card_gradient_effects)?.visibility = if (def.supportsGradients) View.VISIBLE else View.GONE
    val showSourceCard = def.supportsSourceImage &&
        ((state.sourceImage != null) || (state.style == QrStyle.IMAGE) || (state.style == QrStyle.IMAGE_RESAMPLE))
    view.findViewById<View>(R.id.card_source_image_controls)?.visibility = if (showSourceCard) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_image_specific_controls)?.visibility =
        if (state.style == QrStyle.IMAGE) View.VISIBLE else View.GONE
    view.findViewById<LinearLayout>(R.id.container_resample_specific_controls)?.visibility =
        if (state.style == QrStyle.IMAGE_RESAMPLE) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.card_bg_image_controls)?.visibility =
        if (def.supportsBackgroundImage && state.backgroundImage != null) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.card_backdrop_controls)?.visibility =
        if (def.supportsBackdropCard) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.card_logo_controls)?.visibility =
        if (state.logo != null || state.logoAnimatedFrames.isNotEmpty()) View.VISIBLE else View.GONE

    // Motion capabilities gating
    view.findViewById<View>(R.id.qr_btn_pick_animated_watermark)?.visibility =
        if (def.supportsAnimatedSource) View.VISIBLE else View.GONE
}

internal fun QrStudioController.syncWidgetsFromState(view: View, state: QrStudioViewModel.UiState) {
    if (isProgrammaticUiUpdate) {
        applySpinnerAndChipSync(view, state)
        return
    }
    isProgrammaticUiUpdate = true
    try {
        applySpinnerAndChipSync(view, state)
    } finally {
        isProgrammaticUiUpdate = false
    }
}

internal fun QrStudioController.applySpinnerAndChipSync(view: View, state: QrStudioViewModel.UiState) {
    val styleChipId = when (state.style) {
        QrStyle.BASIC -> R.id.chip_style_basic
        QrStyle.BUBBLE -> R.id.chip_style_bubble
        QrStyle.D25 -> R.id.chip_style_d25
        QrStyle.DSJ -> R.id.chip_style_dsj
        QrStyle.LINE -> R.id.chip_style_line
        QrStyle.RANDOM_RECTANGLE -> R.id.chip_style_random_rect
        QrStyle.IMAGE -> R.id.chip_style_image
        QrStyle.IMAGE_FILL -> R.id.chip_style_image_fill
        QrStyle.IMAGE_RESAMPLE -> R.id.chip_style_image_resample
        QrStyle.FUNCTION -> R.id.chip_style_func
        QrStyle.STYLE_FUNCTION -> R.id.chip_style_style_func
        QrStyle.CONNECTED_ORGANIC -> R.id.chip_style_composite
    }
    view.findViewById<ChipGroup>(R.id.qr_style_chip_group)?.let { group ->
        if (group.checkedChipId != styleChipId) group.check(styleChipId)
    }

    val finderStyles = listOf(
        FinderStyle.CLASSIC, FinderStyle.ROUNDED, FinderStyle.CIRCLE,
        FinderStyle.SOFT, FinderStyle.FRAME, FinderStyle.PLANETS, FinderStyle.DSJ
    )
    view.findViewById<Spinner>(R.id.qr_finder_shape_spinner)?.let { sp ->
        val targetIdx = finderStyles.indexOf(state.finderStyle).coerceAtLeast(0)
        if (sp.selectedItemPosition != targetIdx) sp.setSelection(targetIdx, false)
    }

    val supportedShapes = listOf(
        ModuleShape.SQUARE, ModuleShape.ROUNDED, ModuleShape.CIRCLE, ModuleShape.DOT,
        ModuleShape.PILL, ModuleShape.DIAMOND, ModuleShape.HEX, ModuleShape.SQUIRCLE, ModuleShape.STAR
    )
    val dataShapeIdx = supportedShapes.indexOf(state.dataShape).coerceAtLeast(0)
    view.findViewById<Spinner>(R.id.qr_data_shape_spinner)?.let { sp ->
        if (sp.selectedItemPosition != dataShapeIdx) sp.setSelection(dataShapeIdx, false)
    }
    val timingShapeIdx = supportedShapes.indexOf(state.timingShape).coerceAtLeast(0)
    view.findViewById<Spinner>(R.id.qr_timing_shape_spinner)?.let { sp ->
        if (sp.selectedItemPosition != timingShapeIdx) sp.setSelection(timingShapeIdx, false)
    }
    val alignShapeIdx = supportedShapes.indexOf(state.alignShape).coerceAtLeast(0)
    view.findViewById<Spinner>(R.id.qr_align_shape_spinner)?.let { sp ->
        if (sp.selectedItemPosition != alignShapeIdx) sp.setSelection(alignShapeIdx, false)
    }

    val gradTypes = listOf(GradientType.NONE, GradientType.LINEAR, GradientType.RADIAL, GradientType.SWEEP)
    view.findViewById<Spinner>(R.id.qr_gradient_type_spinner)?.let { sp ->
        val idx = gradTypes.indexOf(state.gradientType).coerceAtLeast(0)
        if (sp.selectedItemPosition != idx) sp.setSelection(idx, false)
    }

    val resValues = intArrayOf(256, 512, 1024, 2048, 4096)
    view.findViewById<Spinner>(R.id.qr_resolution_spinner)?.let { sp ->
        val idx = resValues.indexOf(state.outputSize).coerceAtLeast(0)
        if (sp.selectedItemPosition != idx) sp.setSelection(idx, false)
    }

    val ecValues = listOf(
        ErrorCorrectionChoice.AUTO, ErrorCorrectionChoice.L,
        ErrorCorrectionChoice.M, ErrorCorrectionChoice.Q, ErrorCorrectionChoice.H
    )
    view.findViewById<Spinner>(R.id.qr_ec_spinner)?.let { sp ->
        val idx = ecValues.indexOf(state.ecChoice).coerceAtLeast(0)
        if (sp.selectedItemPosition != idx) sp.setSelection(idx, false)
    }

    val funcTypes = FunctionType.values()
    view.findViewById<Spinner>(R.id.qr_style_func_type_spinner)?.let { sp ->
        val idx = funcTypes.indexOf(state.paramFunctionType).coerceAtLeast(0)
        if (sp.selectedItemPosition != idx) sp.setSelection(idx, false)
    }

    val lineDirChip = when (state.lineDirection) {
        LineDirection.HORIZONTAL -> R.id.chip_line_dir_x
        LineDirection.VERTICAL -> R.id.chip_line_dir_y
        LineDirection.CROSS -> R.id.chip_line_dir_cross
        LineDirection.LOOPBACK, LineDirection.LOOP -> R.id.chip_line_dir_loopback
        LineDirection.TOP_LEFT_TO_BOTTOM_RIGHT, LineDirection.DIAGONAL_FORWARD -> R.id.chip_line_dir_tl_br
        LineDirection.TOP_RIGHT_TO_BOTTOM_LEFT, LineDirection.DIAGONAL_BACKWARD -> R.id.chip_line_dir_tr_bl
        LineDirection.X -> R.id.chip_line_dir_x_pattern
    }
    view.findViewById<ChipGroup>(R.id.qr_line_direction_group)?.let { grp ->
        if (grp.checkedChipId != lineDirChip) grp.check(lineDirChip)
    }
    val lineVariantChip = if (state.lineVariant == LineVariant.CIRCUIT) R.id.chip_line_variant_circuit else R.id.chip_line_variant_standard
    view.findViewById<ChipGroup>(R.id.qr_line_variant_group)?.let { grp ->
        if (grp.checkedChipId != lineVariantChip) grp.check(lineVariantChip)
    }
    val funcTypeChip = if (state.veilFunctionType == VeilFunctionType.CIRCLE) R.id.chip_func_circle else R.id.chip_func_fade
    view.findViewById<ChipGroup>(R.id.qr_function_type_group)?.let { grp ->
        if (grp.checkedChipId != funcTypeChip) grp.check(funcTypeChip)
    }
    val funcDataChip = if (state.veilFunctionDataStyle == VeilFunctionDataStyle.RECTANGLE) R.id.chip_func_data_rect else R.id.chip_func_data_round
    view.findViewById<ChipGroup>(R.id.qr_function_data_style_group)?.let { grp ->
        if (grp.checkedChipId != funcDataChip) grp.check(funcDataChip)
    }

    view.findViewById<Slider>(R.id.qr_d25_depth_slider)?.setSnappedValue(state.d25Depth)
    view.findViewById<TextView>(R.id.qr_d25_depth_label)?.text = String.format(Locale.US, "Body 3D Depth: %.2fx", state.d25Depth)
    view.findViewById<Slider>(R.id.qr_d25_pos_depth_slider)?.setSnappedValue(state.d25PositionDepth)
    view.findViewById<TextView>(R.id.qr_d25_pos_depth_label)?.text = String.format(Locale.US, "Finder 3D Depth: %.2fx", state.d25PositionDepth)
    view.findViewById<Slider>(R.id.qr_d25_angle_slider)?.setSnappedValue(state.d25Angle)
    view.findViewById<TextView>(R.id.qr_d25_angle_label)?.text = String.format(Locale.US, "Projection Angle: %.0f°", state.d25Angle)

    view.findViewById<Slider>(R.id.qr_line_thickness_slider)?.setSnappedValue(state.lineThickness)
    view.findViewById<TextView>(R.id.qr_line_thickness_label)?.text = String.format(Locale.US, "Line Thickness: %.2f", state.lineThickness)
    view.findViewById<MaterialSwitch>(R.id.qr_line_accent_rings_switch)?.let { sw ->
        if (sw.isChecked != state.lineAccentRings) sw.isChecked = state.lineAccentRings
    }
    view.findViewById<MaterialSwitch>(R.id.qr_line_circuit_bridges_switch)?.let { sw ->
        if (sw.isChecked != state.lineCircuitBridges) sw.isChecked = state.lineCircuitBridges
    }

    view.findViewById<Slider>(R.id.qr_data_scale_slider)?.setSnappedValue(state.dataScale)
    view.findViewById<TextView>(R.id.qr_data_scale_label)?.text = String.format(Locale.US, "Data Module Scale: %d%%", (state.dataScale * 100).toInt())

    view.findViewById<Slider>(R.id.qr_image_data_scale_slider)?.setSnappedValue(state.imageDataScale * 100f)
    view.findViewById<TextView>(R.id.qr_image_data_scale_label)?.text = String.format(Locale.US, "Data Module Scale: %d%%", (state.imageDataScale * 100).toInt())

    view.findViewById<Slider>(R.id.qr_anim_max_frames_slider)?.setSnappedValue(state.maxAnimationFrames.toFloat())
    view.findViewById<TextView>(R.id.qr_anim_max_frames_label)?.text = "${state.maxAnimationFrames} frames"

    view.findViewById<MaterialSwitch>(R.id.qr_resample_dither_switch)?.let { sw ->
        val checked = state.resampleDitherMode == com.veilframe.app.qr.model.ResampleDitherMode.FLOYD_STEINBERG
        if (sw.isChecked != checked) sw.isChecked = checked
    }
    val minVer = state.resampleMinVersion.coerceIn(1, 10)
    view.findViewById<Slider>(R.id.qr_resample_min_version_slider)?.setSnappedValue(minVer.toFloat())
    val minMods = minVer * 4 + 17
    view.findViewById<TextView>(R.id.qr_resample_min_version_label)?.text = "V$minVer (${minMods}x${minMods})"
}

internal fun QrStudioController.bindInfoButtons(view: View) {
    val topics = mapOf(
        R.id.qr_info_content to ("Payload Content" to "Choose the type of data encoded inside the QR code: URL/Text links, Wi-Fi auto-connect credentials, Contact vCard, Email, SMS, or UPI payment links."),
        R.id.qr_info_style to ("Visual Style" to "Each visual engine draws QR modules differently and automatically applies its matching default finder eye and geometry. Controls that a style does not support are hidden automatically."),
        R.id.qr_info_color_media to ("Palette & Artwork" to "Foreground/Background set base contrast colors (keep high contrast for reliable scanning). Optional Logo places an icon in the center; Image styles also accept Source/Backdrop artwork."),
        R.id.qr_info_fg_bg to ("Foreground & Background" to "Foreground colors the dark encoded blocks; Background fills the light canvas behind them. Avoid low-contrast pastel pairs unless testing with the live verifier."),
        R.id.qr_info_logo_source to ("Logo & Source Photo" to "Logo overlays a badge at the center using Error Correction recovery. Source Photo is the artwork blended into Image Backdrop, Image Fill, or Image Resample QR codes."),
        R.id.qr_info_bg_backdrop to ("BG Photo & Backdrop Frame" to "BG Photo draws an optional tinted background layer behind Basic or Image styles. Backdrop sets outer frame fill color, corner rounding, and backdrop artwork."),
        R.id.qr_info_geometry to ("Matrix & Geometry" to "Fine-tune individual QR structural parts: data dot shapes, finder eye corners, timing dashed tracks, alignment targets, quiet zone margin, and error correction tolerance."),
        R.id.qr_info_data_shape to ("Data Module Shape" to "Sets the geometry of each encoded data bit (Square, Rounded, Circle, Diamond, Hex, etc.). Keep shape crisp for dense QR payloads."),
        R.id.qr_info_data_scale to ("Data Scale" to "Shrinks or enlarges each data module inside its grid cell (10%–100%). Smaller values reveal more background artwork, while higher values improve camera scan reliability."),
        R.id.qr_info_finder to ("Finder Eyes" to "Finder patterns are the three large corner squares scanners use to lock orientation. Each style chooses its best default (Circle for Bubble, Planets for Line/Circuit, DSJ for DSJ Cross)."),
        R.id.qr_info_timing to ("Timing Track" to "Alternating dark/light pulses connecting the corner finders. Used by decoders to measure module grid spacing."),
        R.id.qr_info_alignment to ("Alignment Targets" to "Small anchor boxes inside larger QR versions that correct perspective skew on curved surfaces."),
        R.id.qr_info_quiet_zone to ("Quiet Zone Margin" to "Blank border padding around the QR matrix. Standard scanners need 2–4 modules on bright cards, or 1+ module in minimal artistic layouts."),
        R.id.qr_info_ec to ("Error Correction" to "Adds redundant recovery codes (Low 7% to High 30%). Higher correction allows bigger center logos and artistic overlays at the cost of a slightly denser grid."),
        R.id.qr_info_gradients to ("Module Gradients" to "Applies Linear, Radial, or Sweep color transitions across foreground modules in supported styles (Classic Vector and Style Function)."),
        R.id.qr_info_style_function_wave to ("Parametric Wave Type" to "Shapes how spatial modulation sweeps across modules: Wave, Radial, Ripple (concentric rings), Value Noise, Spiral, Checker, Organic blobs, or deterministic Random."),
        R.id.qr_info_style_function_amp to ("Wave Amplitude" to "Controls how strongly the parametric wave varies module size, corner rounding, and opacity between wave peaks and troughs."),
        R.id.qr_info_style_function_freq to ("Wave Frequency" to "Controls how many wave cycles or ripples fit across the QR matrix."),
        R.id.qr_info_source_media to ("Watermark Calibration" to "Adjusts how Source photos and videos blend with QR bits—scale mode, opacity, contrast, exposure, color strategy, and halftoning seed."),
        R.id.qr_info_source_opacity to ("Source Opacity" to "Controls how strongly the Source artwork blends into the QR composition."),
        R.id.qr_info_resample_dither to ("Floyd-Steinberg Halftone" to "Uses two-pass center-error-diffused Floyd-Steinberg dithering (like dithered-qr-codes) to smoothly shade faces and objects instead of grain noise."),
        R.id.qr_info_resample_density to ("Detail Grid (Min Version)" to "Expands even short text to a finer QR grid (V6 = 41x41 modules = 123x123 subpixels) with zero center alignment clutter so small subjects look sharp."),
        R.id.qr_info_d25_depth to ("2.5D Extrusion Depth" to "Controls how tall each 3D cube rises. Moderate heights (0.3–0.5) keep the 3D effect crisp while keeping corner finders scannable."),
        R.id.qr_info_line_thickness to ("Line Thickness" to "Adjusts the stroke thickness of connected horizontal, vertical, diagonal, and circuit traces."),
        R.id.qr_info_bg_image to ("Background Photo Opacity" to "Controls transparency of the optional background photo beneath foreground modules."),
        R.id.qr_info_backdrop to ("Backdrop Canvas Frame" to "Controls frame corner radius, background fill color, and image fit for styles that draw a canvas backdrop."),
        R.id.qr_info_logo to ("Logo Fine-Tuning" to "Adjusts center logo footprint, crop shape (Squircle/Circle/Square), opacity, and protective border halo."),
        R.id.qr_info_logo_size to ("Logo Size Ratio" to "Controls what fraction of the QR width your center logo covers (10%–33%). Larger logos need Higher Error Correction."),
        R.id.qr_info_motion to ("Motion & Dynamics" to "Import animated GIF, WebP, or MP4 clips. Full-canvas Source Motion works on Image Backdrop, Image Fill, and Image Resample styles; Animated Logo works on all styles."),
        R.id.qr_info_max_frames to ("Max Animation Frames" to "Sets how many frames to extract and render continuously (12–360 frames). Higher counts create smoother, longer loops; adjust anytime to re-extract your clip."),
        R.id.qr_info_anim_sources to ("Animated Backdrop vs Animated Logo" to "Animated Backdrop animates the entire photo/art background (Image styles only). Animated Logo animates just the center icon badge on any visual style."),
        R.id.qr_info_export to ("Export & Verification" to "Choose export pixel dimensions and save lossless PNG, scalable Vector SVG, JPEG, or animated GIF / MP4 / SVG when motion is active."),
        R.id.qr_info_resolution to ("Output Resolution" to "Live preview renders fast at up to 512px while editing. Exports render at full chosen resolution (256–4096px) with strict decoder validation.")
    )
    for ((id, info) in topics) {
        view.findViewById<View>(id)?.setOnClickListener {
            val (title, body) = info
            com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("Got it", null)
                .show()
        }
    }
    view.findViewById<View>(R.id.qr_info_style_params)?.setOnClickListener {
        val def = com.veilframe.app.qr.registry.QrStyleRegistry.get(vm.state.value.style)
        val detail = when (vm.state.value.style) {
            QrStyle.BUBBLE -> "Controls floating ambient dots, density, and bubble outline/fill/position palette. Uses circular finders by default."
            QrStyle.D25 -> "Extrudes QR blocks into 2.5D isometric pillars. Adjust body/finder height, camera projection angle, and top/left/right shading faces."
            QrStyle.DSJ -> "Connects adjacent modules into bold bars and X glyphs with signature stepped corner eyes."
            QrStyle.LINE -> "Draws continuous horizontal, vertical, diagonal, or PCB circuit traces linking neighboring modules. Defaults to Planet finders."
            QrStyle.RANDOM_RECTANGLE -> "Randomizes every module's scale, offset, and color tint using a deterministic seed."
            QrStyle.FUNCTION -> "Applies linear fade or concentric circular halftone shading across modules."
            QrStyle.STYLE_FUNCTION -> "Modulates module size, rounding, and gradient opacity using mathematical wave fields (Wave, Ripple, Spiral, Noise, Organic, etc.)."
            QrStyle.CONNECTED_ORGANIC -> "Builds smooth bezier ink bridges between orthogonal neighbor modules."
            QrStyle.IMAGE -> "Composites QR patterns directly over your Source image/video with adaptive contrast tuning."
            QrStyle.IMAGE_FILL -> "Masks your Source artwork inside dark QR modules over a tinted fill background."
            QrStyle.IMAGE_RESAMPLE -> "Halftones Source imagery into crisp subpixels while locking timing, alignment, and finder anchors."
            QrStyle.BASIC -> "Standard geometric vector modules with full support for custom shapes, gradients, and backdrop artwork."
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
            .setTitle("${def.displayName} Settings")
            .setMessage(detail)
            .setPositiveButton("Got it", null)
            .show()
    }
}


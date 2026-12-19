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
// 6. SCANNER UI SETUP (Preserves 100% of legacy scanner features)
// =========================================================================
internal fun QrStudioController.bindScannerUI() {
    val view = binding.containerQrScan

    val previewView = view.findViewById<PreviewView>(R.id.qr_camera_preview)
    val torchBtn = view.findViewById<FloatingActionButton>(R.id.qr_torch_btn)
    val btnZoom1x = view.findViewById<TextView>(R.id.btn_qr_zoom_1x)
    val btnZoom2x = view.findViewById<TextView>(R.id.btn_qr_zoom_2x)
    val btnZoom3x = view.findViewById<TextView>(R.id.btn_qr_zoom_3x)
    val togglePwdBtn = view.findViewById<MaterialButton>(R.id.qr_result_toggle_pwd_btn)
    val scanGalleryBtn = view.findViewById<Button>(R.id.qr_scan_gallery_btn)
    val allowCameraBtn = view.findViewById<Button>(R.id.qr_allow_camera_btn)
    val openSettingsBtn = view.findViewById<Button>(R.id.qr_open_settings_btn)
    val scanAnotherBtn = view.findViewById<Button>(R.id.qr_scan_another_btn)
    val resultActionBtn = view.findViewById<Button>(R.id.qr_result_action_btn)

    torchBtn?.setOnClickListener { toggleTorch() }
    btnZoom1x?.setOnClickListener { setCameraZoom(1.0f) }
    btnZoom2x?.setOnClickListener { setCameraZoom(2.0f) }
    btnZoom3x?.setOnClickListener { setCameraZoom(3.0f) }

    scaleGestureDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val cam = activeCamera ?: return false
            val zoomState = cam.cameraInfo.zoomState.value ?: return false
            val nextZoom = (zoomState.zoomRatio * detector.scaleFactor).coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
            cam.cameraControl.setZoomRatio(nextZoom)
            updateZoomButtonsUi(nextZoom)
            return true
        }
    })

    previewView?.setOnTouchListener { v, event ->
        scaleGestureDetector?.onTouchEvent(event)
        if (event.action == MotionEvent.ACTION_UP && scaleGestureDetector?.isInProgress != true) {
            v.performClick()
        }
        true
    }

    togglePwdBtn?.setOnClickListener {
        isPasswordMasked = !isPasswordMasked
        togglePwdBtn.text = if (isPasswordMasked) "Show" else "Hide"
        currentScannedAction?.let { action ->
            view.findViewById<TextView>(R.id.qr_result_text)?.text = QrStudioController.formatActionSummary(action, isPasswordMasked)
        }
    }

    scanGalleryBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrGalleryDecode()
    }
    view.findViewById<Button>(R.id.qr_permission_import_gallery_btn)?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrGalleryDecode()
    }
    view.findViewById<Button>(R.id.qr_error_import_gallery_btn)?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrGalleryDecode()
    }

    allowCameraBtn?.setOnClickListener {
        (activity as? MainActivity)?.launchers?.launchQrCameraPermission()
    }
    openSettingsBtn?.setOnClickListener {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", activity.packageName, null)
        }
        activity.startActivity(intent)
    }
    view.findViewById<Button>(R.id.qr_camera_retry_btn)?.setOnClickListener { checkPermissionState() }

    scanAnotherBtn?.setOnClickListener {
        isScanningPaused = false
        view.findViewById<TextView>(R.id.qr_scan_guidance_text)?.text = "Point camera at a QR code"
        activeQrScanner?.resumeAnalysis()
        updateCameraUiState(CameraUiState.READY)
    }

    resultActionBtn?.setOnClickListener {
        currentScannedAction?.let { action -> executeAction(action) }
    }
}

internal fun QrStudioController.updateCameraUiState(state: CameraUiState) {
    currentUiState = state
    val isCameraReady = (state == CameraUiState.READY)
    val isResult = (state == CameraUiState.RESULT_PRESENTED)
    val isPerm = (state == CameraUiState.PERMISSION_REQUIRED || state == CameraUiState.PERMISSION_DENIED)
    val isError = (state == CameraUiState.ERROR)

    val view = binding.containerQrScan
    view.findViewById<View>(R.id.qr_scan_overlay)?.visibility = if (isCameraReady) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.qr_scan_guidance_text)?.visibility = if (isCameraReady) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.qr_torch_btn)?.visibility = if (isCameraReady && activeCamera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_qr_zoom_controls)?.visibility = if (isCameraReady) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.qr_result_card)?.visibility = if (isResult) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_camera_permission_denied)?.visibility = if (isPerm) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.container_camera_error)?.visibility = if (isError) View.VISIBLE else View.GONE

    view.findViewById<View>(R.id.container_scan_bottom_controls)?.visibility = if (isCameraReady || isResult) View.VISIBLE else View.GONE
    view.findViewById<View>(R.id.qr_scan_gallery_btn)?.visibility = if (isCameraReady) View.VISIBLE else View.GONE

    if (!isCameraReady && isTorchOn) {
        setTorch(false)
    }
}

internal fun QrStudioController.toggleTorch() {
    val cam = activeCamera ?: return
    if (cam.cameraInfo.hasFlashUnit()) {
        setTorch(!isTorchOn)
    }
}

internal fun QrStudioController.setTorch(on: Boolean) {
    val cam = activeCamera ?: return
    if (cam.cameraInfo.hasFlashUnit()) {
        isTorchOn = on
        cam.cameraControl.enableTorch(on)
        val torchBtn = binding.containerQrScan.findViewById<FloatingActionButton>(R.id.qr_torch_btn)
        torchBtn?.setImageResource(if (on) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
    }
}

internal fun QrStudioController.setCameraZoom(ratio: Float) {
    val cam = activeCamera ?: return
    val zoomState = cam.cameraInfo.zoomState.value ?: return
    val target = ratio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
    cam.cameraControl.setZoomRatio(target)
    updateZoomButtonsUi(target)
}

internal fun QrStudioController.updateZoomButtonsUi(zoomRatio: Float) {
    val activeColor = 0xFFFFFFFF.toInt()
    val inactiveColor = 0xB3FFFFFF.toInt()
    val view = binding.containerQrScan
    view.findViewById<TextView>(R.id.btn_qr_zoom_1x)?.setTextColor(if (Math.abs(zoomRatio - 1.0f) < 0.35f) activeColor else inactiveColor)
    view.findViewById<TextView>(R.id.btn_qr_zoom_2x)?.setTextColor(if (Math.abs(zoomRatio - 2.0f) < 0.45f) activeColor else inactiveColor)
    view.findViewById<TextView>(R.id.btn_qr_zoom_3x)?.setTextColor(if (zoomRatio >= 2.65f) activeColor else inactiveColor)
}

internal fun QrStudioController.checkPermissionState() {
    if (destroyed || currentMode != Mode.SCAN) return
    val hasPerm = ContextCompat.checkSelfPermission(
        activity,
        Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    if (hasPerm) {
        updateCameraUiState(CameraUiState.INITIALIZING)
        startCamera()
    } else {
        stopCamera()
        val isPermanent = hasRequestedPermissionOnce &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)

        val view = binding.containerQrScan
        val permTitle = view.findViewById<TextView>(R.id.qr_camera_permission_title)
        val permDesc = view.findViewById<TextView>(R.id.qr_camera_permission_desc)
        val allowBtn = view.findViewById<Button>(R.id.qr_allow_camera_btn)
        val settingsBtn = view.findViewById<Button>(R.id.qr_open_settings_btn)

        if (isPermanent) {
            permTitle?.text = "Camera Permission Required"
            permDesc?.text = "Camera access was permanently denied. Please grant Camera permission in Settings to scan QR codes."
            allowBtn?.visibility = View.GONE
            settingsBtn?.visibility = View.VISIBLE
            updateCameraUiState(CameraUiState.PERMISSION_DENIED)
        } else {
            permTitle?.text = "Camera Permission Needed"
            permDesc?.text = "Allow camera access to aim at and scan QR codes in real time."
            allowBtn?.visibility = View.VISIBLE
            settingsBtn?.visibility = View.GONE
            updateCameraUiState(CameraUiState.PERMISSION_REQUIRED)
        }
    }
}

internal fun QrStudioController.startCamera() {
    if (destroyed || currentMode != Mode.SCAN) return
    stopCamera()
    val request = cameraRequests.begin()
    val future = ProcessCameraProvider.getInstance(activity)
    future.addListener({
        if (!acceptsCameraCallback(request)) return@addListener
        try {
            cameraProvider = future.get()
            bindCameraUseCases(request)
        } catch (e: Exception) {
            if (!acceptsCameraCallback(request)) return@addListener
            stopCamera()
            binding.containerQrScan.findViewById<TextView>(R.id.qr_camera_error_text)?.text = "Camera failed to initialize. Try retrying or picking from gallery."
            updateCameraUiState(CameraUiState.ERROR)
        }
    }, ContextCompat.getMainExecutor(activity))
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
internal fun QrStudioController.bindCameraUseCases(request: Long = cameraRequests.currentToken) {
    if (!acceptsCameraCallback(request)) return
    val provider = cameraProvider ?: return
    val previewView = binding.containerQrScan.findViewById<PreviewView>(R.id.qr_camera_preview)
    val preview = Preview.Builder().build().also {
        it.setSurfaceProvider(previewView?.surfaceProvider)
    }

    val scanner = QrScanner(
        onZoomSuggestion = { zoomMultiplier ->
            activity.runOnUiThread {
                if (!acceptsCameraCallback(request)) return@runOnUiThread
                binding.containerQrScan.findViewById<TextView>(R.id.qr_scan_guidance_text)?.text = "Move closer or zoom in"
                val cam = activeCamera ?: return@runOnUiThread
                val zoomState = cam.cameraInfo.zoomState.value ?: return@runOnUiThread
                val currentZoom = zoomState.zoomRatio
                val maxZoom = zoomState.maxZoomRatio.coerceAtMost(5.0f)
                val minZoom = zoomState.minZoomRatio
                val targetZoom = (currentZoom * zoomMultiplier).coerceIn(minZoom, maxZoom)
                if (targetZoom > currentZoom * 1.05f) {
                    cam.cameraControl.setZoomRatio(targetZoom)
                }
            }
        },
        onLowLightDetected = { isLow ->
            activity.runOnUiThread {
                if (!acceptsCameraCallback(request)) return@runOnUiThread
                if (isLow && !isTorchOn && !isScanningPaused) {
                    binding.containerQrScan.findViewById<TextView>(R.id.qr_scan_guidance_text)?.text = "Too dark? Turn on flash"
                } else if (!isScanningPaused && binding.containerQrScan.findViewById<TextView>(R.id.qr_scan_guidance_text)?.text == "Too dark? Turn on flash") {
                    binding.containerQrScan.findViewById<TextView>(R.id.qr_scan_guidance_text)?.text = "Point camera at a QR code"
                }
            }
        }
    ) { raw ->
        activity.runOnUiThread {
            if (acceptsCameraCallback(request) && !isScanningPaused) {
                handleScanResult(raw)
            }
        }
    }.also { activeQrScanner = it }

    val imageAnalysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
        .also { analysis ->
            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                scanner.analyze(imageProxy)
            }
        }

    val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

    try {
        boundPreview = preview
        boundAnalysis = imageAnalysis
        activeCamera = provider.bindToLifecycle(
            activity,
            cameraSelector,
            preview,
            imageAnalysis
        )
        updateCameraUiState(CameraUiState.READY)
    } catch (e: Exception) {
        stopCamera()
        binding.containerQrScan.findViewById<TextView>(R.id.qr_camera_error_text)?.text = "Camera failed to initialize. Try retrying or picking from gallery."
        updateCameraUiState(CameraUiState.ERROR)
    }
}

internal fun QrStudioController.stopCamera() {
    cameraRequests.retire()
    ++galleryGeneration
    galleryJob?.cancel()
    galleryJob = null
    setTorch(false)
    val preview = boundPreview
    val analysis = boundAnalysis
    boundPreview = null
    boundAnalysis = null
    try {
        analysis?.clearAnalyzer()
        val owned = listOfNotNull(preview, analysis)
        if (owned.isNotEmpty()) cameraProvider?.unbind(*owned.toTypedArray())
    } finally {
        activeCamera = null
        cameraProvider = null
        activeQrScanner?.pauseAnalysis()
        activeQrScanner?.close()
        activeQrScanner = null
        isTorchOn = false
        isScanningPaused = false
        currentScannedAction = null
        isPasswordMasked = true
        binding.containerQrScan.findViewById<TextView>(R.id.qr_result_text)?.text = ""
    }
}

internal fun QrStudioController.handleScanResult(raw: String) {
    if (destroyed || currentMode != Mode.SCAN || isScanningPaused) return
    isScanningPaused = true
    activeQrScanner?.pauseAnalysis()

    val action = PayloadParser.parse(raw)
    currentScannedAction = action
    isPasswordMasked = true

    val view = binding.containerQrScan
    val resultType = view.findViewById<TextView>(R.id.qr_result_type)
    val resultText = view.findViewById<TextView>(R.id.qr_result_text)
    val togglePwdBtn = view.findViewById<MaterialButton>(R.id.qr_result_toggle_pwd_btn)
    val resultActionBtn = view.findViewById<Button>(R.id.qr_result_action_btn)

    resultType?.text = action.javaClass.simpleName
    resultText?.text = QrStudioController.formatActionSummary(action, maskWifiPassword = true)
    togglePwdBtn?.visibility = if (action is QrAction.Wifi && action.password.isNotBlank()) View.VISIBLE else View.GONE
    togglePwdBtn?.text = "Show"
    resultActionBtn?.text = formatActionCta(action)

    updateCameraUiState(CameraUiState.RESULT_PRESENTED)
}

internal fun QrStudioController.formatActionCta(action: QrAction): String = when (action) {
    is QrAction.Url -> "Open URL"
    is QrAction.Wifi -> "Connect to Wi-Fi"
    is QrAction.Contact -> "Add Contact"
    is QrAction.UpiPayment -> "Pay with UPI"
    is QrAction.Phone -> "Dial Phone"
    is QrAction.Sms -> "Send SMS"
    is QrAction.Email -> "Compose Email"
    is QrAction.Geo -> "Open Map"
    is QrAction.CalendarEvent -> "Add Event"
    is QrAction.OtpAuth -> "Add to Authenticator"
    is QrAction.Raw -> "Copy Content"
}

internal fun QrStudioController.executeAction(action: QrAction) {
    try {
        QrActionExecutor.execute(activity, action)
    } catch (e: Exception) {
        Snackbar.make(binding.root, "Unable to execute action: " + e.message, Snackbar.LENGTH_SHORT).show()
    }
}


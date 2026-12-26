package com.veilframe.app.qr.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.ScaleGestureDetector
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Size
import java.util.concurrent.TimeUnit
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import com.google.android.material.snackbar.Snackbar
import com.veilframe.app.MainActivity
import com.veilframe.app.qr.scanner.PayloadParser
import com.veilframe.app.qr.scanner.QrAction
import com.veilframe.app.qr.scanner.QrScanner
import com.veilframe.app.qr.scanner.action.QrActionExecutor
import com.veilframe.app.qr.ui.QrStudioController.CameraUiState
import com.veilframe.app.qr.ui.QrStudioController.Mode
import com.veilframe.app.ui.compose.qr.QrScannerComposeScreen
import com.veilframe.app.ui.compose.qr.QrScannerScreenState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme

// =========================================================================
// 6. SCANNER UI SETUP (Compose M3 Expressive + CameraX PreviewView)
// =========================================================================
internal fun QrStudioController.initScaleGestureDetector() {
    scaleGestureDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val cam = activeCamera ?: return false
            val zoomState = cam.cameraInfo.zoomState.value ?: return false
            val nextZoom = (zoomState.zoomRatio * detector.scaleFactor).coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
            cam.cameraControl.setZoomRatio(nextZoom)
            scannerUiState = scannerUiState.copy(zoomRatio = nextZoom)
            return true
        }
    })
}

@Composable
internal fun QrStudioController.ScannerContent() {
    QrScannerComposeScreen(
        state = scannerUiState,
        onAttachPreviewView = { pv ->
            attachedPreviewView = pv
            if (currentMode == Mode.SCAN && activeCamera != null) {
                boundPreview?.setSurfaceProvider(pv.surfaceProvider)
            }
        },
        onDetachPreviewView = {
            attachedPreviewView = null
        },
        scaleGestureDetectorProvider = { scaleGestureDetector },
        onTapToFocus = { x, y ->
            val cam = activeCamera ?: return@QrScannerComposeScreen
            val pv = attachedPreviewView ?: return@QrScannerComposeScreen
            runCatching {
                val point = pv.meteringPointFactory.createPoint(x, y)
                val action = FocusMeteringAction.Builder(
                    point,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                cam.cameraControl.startFocusAndMetering(action)
            }
        },
        onToggleTorch = { toggleTorch() },
        onSelectZoom = { setCameraZoom(it) },
        onPickFromGallery = {
            val launchers = (activity as? MainActivity)?.launchers ?: return@QrScannerComposeScreen
            cameraRequests.beginGallery()
            galleryJob?.cancel()
            galleryJob = null
            activeQrScanner?.pauseAnalysis()
            try {
                launchers.launchQrGalleryDecode()
            } catch (_: android.content.ActivityNotFoundException) {
                handleGalleryDecode(null)
                Snackbar.make(composeView, "No image picker available", Snackbar.LENGTH_SHORT).show()
            }
        },
        onAllowCamera = { (activity as? MainActivity)?.launchers?.launchQrCameraPermission() },
        onOpenSettings = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", activity.packageName, null)
            }
            activity.startActivity(intent)
        },
        onRetryCamera = { checkPermissionState() },
        onTogglePasswordVisibility = {
            isPasswordMasked = !isPasswordMasked
            val action = currentScannedAction
            scannerUiState = scannerUiState.copy(
                isPasswordMasked = isPasswordMasked,
                resultSummary = action?.let { QrStudioController.formatActionSummary(it, isPasswordMasked) }.orEmpty(),
            )
        },
        onScanAnother = { dismissScanResult() },
        onExecuteResultAction = {
            currentScannedAction?.let { executeAction(it) }
        },
    )
}

internal fun QrStudioController.updateCameraUiState(state: CameraUiState) {
    currentUiState = state
    val screenState = when (state) {
        CameraUiState.INITIALIZING -> QrScannerScreenState.INITIALIZING
        CameraUiState.PERMISSION_REQUIRED -> QrScannerScreenState.PERMISSION_REQUIRED
        CameraUiState.PERMISSION_DENIED -> QrScannerScreenState.PERMISSION_DENIED
        CameraUiState.READY -> QrScannerScreenState.READY
        CameraUiState.ERROR -> QrScannerScreenState.ERROR
        CameraUiState.RESULT_PRESENTED -> QrScannerScreenState.RESULT_PRESENTED
    }
    scannerUiState = scannerUiState.copy(
        mode = screenState,
        hasFlash = activeCamera?.cameraInfo?.hasFlashUnit() == true,
    )
    if (state != CameraUiState.READY && isTorchOn) {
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
        scannerUiState = scannerUiState.copy(isTorchOn = on)
    }
}

internal fun QrStudioController.setCameraZoom(ratio: Float) {
    val cam = activeCamera ?: return
    val zoomState = cam.cameraInfo.zoomState.value ?: return
    val target = ratio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
    cam.cameraControl.setZoomRatio(target)
    scannerUiState = scannerUiState.copy(zoomRatio = target)
}

internal fun QrStudioController.checkPermissionState() {
    if (destroyed || currentMode != Mode.SCAN) return
    val hasPerm = ContextCompat.checkSelfPermission(
        activity,
        Manifest.permission.CAMERA,
    ) == PackageManager.PERMISSION_GRANTED

    if (hasPerm) {
        updateCameraUiState(CameraUiState.INITIALIZING)
        startCamera()
    } else {
        stopCamera()
        val isPermanent = hasRequestedPermissionOnce &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
        updateCameraUiState(if (isPermanent) CameraUiState.PERMISSION_DENIED else CameraUiState.PERMISSION_REQUIRED)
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
        } catch (_: Exception) {
            if (!acceptsCameraCallback(request)) return@addListener
            stopCamera()
            scannerUiState = scannerUiState.copy(
                errorText = "Camera failed to initialize. Try retrying or picking from gallery.",
            )
            updateCameraUiState(CameraUiState.ERROR)
        }
    }, ContextCompat.getMainExecutor(activity))
}

@androidx.annotation.OptIn(
    androidx.camera.core.ExperimentalGetImage::class,
    ExperimentalCamera2Interop::class,
)
internal fun QrStudioController.bindCameraUseCases(request: Long = cameraRequests.currentToken) {
    if (!acceptsCameraCallback(request)) return
    val provider = cameraProvider ?: return
    val previewBuilder = Preview.Builder()
    val previewExtender = Camera2Interop.Extender(previewBuilder)
        .setCaptureRequestOption(
            CaptureRequest.CONTROL_AF_MODE,
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
        )
        .setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_MODE,
            CaptureRequest.CONTROL_AE_MODE_ON,
        )

    // Target 1280x720 instead of CameraX default 640x480 so slightly blurred / distant QR
    // modules stay well above Nyquist sampling density without stalling frame throughput.
    val resolutionSelector = ResolutionSelector.Builder()
        .setResolutionStrategy(
            ResolutionStrategy(
                Size(1280, 720),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
            )
        )
        .build()
    val analysisBuilder = ImageAnalysis.Builder()
        .setResolutionSelector(resolutionSelector)
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
    val analysisExtender = Camera2Interop.Extender(analysisBuilder)
        .setCaptureRequestOption(
            CaptureRequest.CONTROL_AF_MODE,
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
        )
        .setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_MODE,
            CaptureRequest.CONTROL_AE_MODE_ON,
        )
    // Prefer optical/video stabilization when hardware reports support (reduces shaky-hand blur).
    runCatching {
        val backInfo = provider.availableCameraInfos.firstOrNull {
            CameraSelector.DEFAULT_BACK_CAMERA.filter(listOf(it)).isNotEmpty()
        }
        val c2 = backInfo?.let { Camera2CameraInfo.from(it) }
        val oisModes = c2?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        if (oisModes?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true) {
            previewExtender.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON,
            )
            analysisExtender.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON,
            )
        } else {
            val eisModes = c2?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            if (eisModes?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true) {
                previewExtender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON,
                )
                analysisExtender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON,
                )
            }
        }
    }

    val preview = previewBuilder.build().also { p ->
        attachedPreviewView?.surfaceProvider?.let { p.setSurfaceProvider(it) }
    }

    val scanner = QrScanner(
        onZoomSuggestion = { _ ->
            activity.runOnUiThread {
                if (!acceptsCameraCallback(request) || isScanningPaused) return@runOnUiThread
                // Do not hijack zoom automatically — jumping digital zoom mid-shake magnifies
                // hand tremor and ruins autofocus. Offer steady guidance instead.
                scannerUiState = scannerUiState.copy(guidanceText = "Move closer or tap 2×")
            }
        },
        onLowLightDetected = { isLow ->
            activity.runOnUiThread {
                if (!acceptsCameraCallback(request)) return@runOnUiThread
                if (isLow && !isTorchOn && !isScanningPaused) {
                    scannerUiState = scannerUiState.copy(guidanceText = "Too dark? Turn on flash")
                } else if (!isScanningPaused && scannerUiState.guidanceText == "Too dark? Turn on flash") {
                    scannerUiState = scannerUiState.copy(guidanceText = "Point camera at a QR code")
                }
            }
        },
    ) { raw ->
        activity.runOnUiThread {
            if (acceptsCameraCallback(request) && !isScanningPaused) {
                handleScanResult(raw)
            }
        }
    }.also { activeQrScanner = it }

    val imageAnalysis = analysisBuilder.build().also { analysis ->
        analysis.setAnalyzer(cameraExecutor) { imageProxy ->
            scanner.analyze(imageProxy)
        }
    }

    try {
        boundPreview = preview
        boundAnalysis = imageAnalysis
        activeCamera = provider.bindToLifecycle(
            activity,
            CameraSelector.DEFAULT_BACK_CAMERA,
            preview,
            imageAnalysis,
        )
        // Trigger an initial center AF/AE lock on bind so handheld scanning sharpens immediately.
        attachedPreviewView?.let { pv ->
            runCatching {
                val center = pv.meteringPointFactory.createPoint(
                    (pv.width.takeIf { it > 0 } ?: 1000) * 0.5f,
                    (pv.height.takeIf { it > 0 } ?: 1000) * 0.5f,
                )
                val afAction = FocusMeteringAction.Builder(
                    center,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                activeCamera?.cameraControl?.startFocusAndMetering(afAction)
            }
        }
        scannerUiState = scannerUiState.copy(
            guidanceText = "Point camera at a QR code",
            zoomRatio = activeCamera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1.0f,
            isTorchOn = false,
        )
        updateCameraUiState(CameraUiState.READY)
    } catch (_: Exception) {
        stopCamera()
        scannerUiState = scannerUiState.copy(
            errorText = "Camera failed to initialize. Try retrying or picking from gallery.",
        )
        updateCameraUiState(CameraUiState.ERROR)
    }
}

internal fun QrStudioController.stopCamera() {
    cameraRequests.retire()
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
        scannerUiState = scannerUiState.copy(
            isTorchOn = false,
            isPasswordMasked = true,
            resultSummary = "",
            hasMaskedWifiPassword = false,
        )
    }
}

internal fun QrStudioController.dismissScanResult() {
    if (currentUiState != CameraUiState.RESULT_PRESENTED) return
    currentScannedAction = null
    isScanningPaused = false
    isPasswordMasked = true
    scannerUiState = scannerUiState.copy(
        resultSummary = "",
        hasMaskedWifiPassword = false,
        isPasswordMasked = true,
        guidanceText = "Point camera at a QR code",
    )
    // Gallery scans are available from permission and camera-error screens too.
    if (activeCamera == null || activeQrScanner == null) {
        checkPermissionState()
    } else {
        activeQrScanner?.resumeAnalysis()
        updateCameraUiState(CameraUiState.READY)
    }
}

internal fun QrStudioController.handleScanResult(raw: String) {
    if (destroyed || currentMode != Mode.SCAN || isScanningPaused) return
    // Never present an empty/blank "RAW" card when a decoder returns whitespace or empty payload.
    if (raw.isBlank()) {
        Snackbar.make(composeView, "No readable QR content found", Snackbar.LENGTH_SHORT).show()
        return
    }
    isScanningPaused = true
    activeQrScanner?.pauseAnalysis()

    val action = PayloadParser.parse(raw)
    currentScannedAction = action
    isPasswordMasked = true

    val summary = QrStudioController.formatActionSummary(action, maskWifiPassword = true)
    if (summary.isBlank()) {
        isScanningPaused = false
        activeQrScanner?.resumeAnalysis()
        currentScannedAction = null
        Snackbar.make(composeView, "No readable QR content found", Snackbar.LENGTH_SHORT).show()
        return
    }

    scannerUiState = scannerUiState.copy(
        resultType = if (action is QrAction.Raw) "Text" else action.javaClass.simpleName,
        resultSummary = summary,
        resultActionLabel = formatActionCta(action),
        hasMaskedWifiPassword = action is QrAction.Wifi && action.password.isNotBlank(),
        isPasswordMasked = true,
    )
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
        Snackbar.make(composeView, "Unable to execute action: " + e.message, Snackbar.LENGTH_SHORT).show()
    }
}

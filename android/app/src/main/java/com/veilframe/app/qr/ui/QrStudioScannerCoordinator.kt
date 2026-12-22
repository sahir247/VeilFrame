package com.veilframe.app.qr.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.ScaleGestureDetector
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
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
internal fun QrStudioController.bindScannerUI() {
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

    binding.composeQrScan.apply {
        setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            VeilFrameExpressiveTheme(context = activity) {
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
                    onToggleTorch = { toggleTorch() },
                    onSelectZoom = { setCameraZoom(it) },
                    onPickFromGallery = { (activity as? MainActivity)?.launchers?.launchQrGalleryDecode() },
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
                    onScanAnother = {
                        isScanningPaused = false
                        activeQrScanner?.resumeAnalysis()
                        scannerUiState = scannerUiState.copy(guidanceText = "Point camera at a QR code")
                        updateCameraUiState(CameraUiState.READY)
                    },
                    onExecuteResultAction = {
                        currentScannedAction?.let { executeAction(it) }
                    },
                )
            }
        }
    }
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

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
internal fun QrStudioController.bindCameraUseCases(request: Long = cameraRequests.currentToken) {
    if (!acceptsCameraCallback(request)) return
    val provider = cameraProvider ?: return
    val preview = Preview.Builder().build().also { p ->
        attachedPreviewView?.surfaceProvider?.let { p.setSurfaceProvider(it) }
    }

    val scanner = QrScanner(
        onZoomSuggestion = { zoomMultiplier ->
            activity.runOnUiThread {
                if (!acceptsCameraCallback(request)) return@runOnUiThread
                scannerUiState = scannerUiState.copy(guidanceText = "Move closer or zoom in")
                val cam = activeCamera ?: return@runOnUiThread
                val zoomState = cam.cameraInfo.zoomState.value ?: return@runOnUiThread
                val targetZoom = (zoomState.zoomRatio * zoomMultiplier)
                    .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio.coerceAtMost(5.0f))
                if (targetZoom > zoomState.zoomRatio * 1.05f) {
                    cam.cameraControl.setZoomRatio(targetZoom)
                    scannerUiState = scannerUiState.copy(zoomRatio = targetZoom)
                }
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

    val imageAnalysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
        .also { analysis ->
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
        scannerUiState = scannerUiState.copy(
            isTorchOn = false,
            isPasswordMasked = true,
            resultSummary = "",
            hasMaskedWifiPassword = false,
        )
    }
}

internal fun QrStudioController.handleScanResult(raw: String) {
    if (destroyed || currentMode != Mode.SCAN || isScanningPaused) return
    isScanningPaused = true
    activeQrScanner?.pauseAnalysis()

    val action = PayloadParser.parse(raw)
    currentScannedAction = action
    isPasswordMasked = true

    scannerUiState = scannerUiState.copy(
        resultType = action.javaClass.simpleName,
        resultSummary = QrStudioController.formatActionSummary(action, maskWifiPassword = true),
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
        Snackbar.make(binding.root, "Unable to execute action: " + e.message, Snackbar.LENGTH_SHORT).show()
    }
}

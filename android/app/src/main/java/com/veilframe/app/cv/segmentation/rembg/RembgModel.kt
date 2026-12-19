package com.veilframe.app.cv.segmentation.rembg

import java.util.Locale

/**
 * Supported NCNN neural background removal models.
 * U^2-Net-P is bundled directly within the APK assets (2.28 MB) for instant zero-network operation.
 * MODNet (~13.5 MB) is downloadable on demand for high-definition portrait & hair matting.
 */
enum class RembgModel(
    val id: String,
    val displayName: String,
    val description: String,
    val fileName: String,
    val paramFileName: String,
    val downloadUrl: String = "",
    val paramDownloadUrl: String = "",
    val minBytes: Long = 0L,
    val estimatedSizeBytes: Long,
    val inputWidth: Int,
    val inputHeight: Int,
    val isBundled: Boolean = false,
    val isRecommended: Boolean = false,
    val needsSigmoidOutput: Boolean = false,
    val mean: FloatArray = floatArrayOf(0.485f, 0.456f, 0.406f),
    val std: FloatArray = floatArrayOf(0.229f, 0.224f, 0.225f),
    val sha256: String = "",
    val paramSha256: String = "",
    val fallbackDownloadUrl: String = "",
    val fallbackParamDownloadUrl: String = "",
) {
    U2NETP(
        id = "u2netp",
        displayName = "U^2-Net-P (Bundled)",
        description = "Instant offline portrait & object matting (Bundled in APK)",
        fileName = "u2netp.ncnn.bin",
        paramFileName = "u2netp.ncnn.param",
        estimatedSizeBytes = 2_350_000L,
        inputWidth = 320,
        inputHeight = 320,
        isBundled = true,
        isRecommended = true,
    ),
    MODNET(
        id = "modnet",
        displayName = "MODNet (HD Matting)",
        description = "High-definition human portrait & fine-hair matting (Downloadable)",
        fileName = "modnet.ncnn.bin",
        paramFileName = "modnet.ncnn.param",
        downloadUrl = "https://raw.githubusercontent.com/FeiGeChuanShu/ncnn_Android_matting/10481d0a0761525347ab03e62f5f02187740491c/android/app/src/main/assets/mobilenetv2.bin",
        paramDownloadUrl = "https://raw.githubusercontent.com/FeiGeChuanShu/ncnn_Android_matting/10481d0a0761525347ab03e62f5f02187740491c/android/app/src/main/assets/mobilenetv2.param",
        fallbackDownloadUrl = "https://github.com/sahir247/VeilFrame/releases/download/v2.3.1/modnet.ncnn.bin",
        fallbackParamDownloadUrl = "https://github.com/sahir247/VeilFrame/releases/download/v2.3.1/modnet.ncnn.param",
        minBytes = 12_000_000L,
        estimatedSizeBytes = 12_959_008L,
        inputWidth = 512,
        inputHeight = 512,
        isBundled = false,
        isRecommended = false,
        sha256 = "519656a49f07f535fb3132d95cd80d5651a19821c70c07db7b7364805e6a762b",
        paramSha256 = "6748834c44f53dce16a19f19bfcb55c21c823a49d0640e0ce0db5acf041c98d0",
    ),
    COLOROS_LIFT_SHIFT(
        id = "coloros_lift_shift",
        displayName = "Lift & Shift",
        description = "High-speed hardware-accelerated neural subject separation (LiteRT)",
        fileName = "image_matting_mobile.tflite",
        paramFileName = "",
        downloadUrl = "https://raw.githubusercontent.com/Sahir247/VeilFrame/796df9b553cf066370a8880b246f4dcea4d0f083/models/lift_shift/image_matting_mobile.tflite",
        fallbackDownloadUrl = "https://github.com/sahir247/VeilFrame/releases/download/v2.3.1/image_matting_mobile.tflite",
        minBytes = 8_000_000L,
        estimatedSizeBytes = 8_409_160L,
        inputWidth = 640,
        inputHeight = 640,
        isBundled = false,
        isRecommended = true,
        sha256 = "1bc680ab3774620253e2b7961a05d40ad5981d61922b376610963d0d77e4ea94",
    );

    val sizeMbFormatted: String
        get() = String.format(Locale.US, "%.1f MB", estimatedSizeBytes / (1024.0 * 1024.0))

    companion object {
        val DEFAULT = U2NETP

        // Compatibility aliases for legacy tests and references
        val BIREFNET_GENERAL_LITE = U2NETP
        val ISNET_GENERAL = MODNET
        val U2NET_HUMAN = U2NETP

        fun fromId(id: String): RembgModel =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

package com.veilframe.app.qr.model

/** Width of the solid QR center in a 24-unit module, then the tint of its surrounding glyphs. */
enum class AsciiProtection(val center: Int, val tint: Float) {
    AUTO(8, 0f),
    THIRD(8, 0f),
    HALF(12, 0f),
    HALF_TINT(12, .25f),
    TWO_THIRDS(16, 0f),
    TWO_THIRDS_TINT(16, .40f);

    internal val candidates: List<AsciiProtection>
        get() = if (this == AUTO) visualOrder else listOf(this)

    companion object {
        // Start with the most image detail. Half + tint retains 56.25% of the source
        // contribution, just above the 55.56% left by an untinted two-thirds center.
        private val visualOrder = listOf(THIRD, HALF, HALF_TINT, TWO_THIRDS, TWO_THIRDS_TINT)
    }
}

/** Manual selections and all other renderers take exactly one pass. */
internal inline fun <T> QrDesign.firstReadableAscii(
    attempt: (QrDesign) -> T,
    retry: (T) -> Boolean,
    release: (T) -> Unit = {},
): T {
    val mode = resampleStyle.asciiProtection
    if (style != com.veilframe.app.qr.QrStyle.IMAGE_RESAMPLE || mode != AsciiProtection.AUTO ||
        (imageSource.bitmap == null && imageSource.animatedFrames.isNullOrEmpty())
    ) return attempt(this)

    val candidates = mode.candidates
    for (setting in candidates) {
        val result = attempt(copy(resampleStyle = resampleStyle.copy(asciiProtection = setting)))
        // Keep the last failed report so the studio can explain why export is blocked.
        if (setting == candidates.last() || !retry(result)) return result
        release(result)
    }
    error("Missing ASCII protection levels")
}

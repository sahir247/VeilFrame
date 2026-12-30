package com.veilframe.app.media.whatsapp

/**
 * WhatsApp Status Rate Control.
 * Pure mathematical functions for base maxrate, duration-dependent buffer size,
 * and 16 MiB hard ceiling enforcement.
 *
 * CRITICAL RULE:
 * -maxrate = fixed base bitrate (1900k for HD, 3800k for FHD)
 * -bufsize = duration-derived bitrate value
 * The duration formula calculates bufsize ONLY, never maxrate!
 *
 * SIZE POLICY: WhatsApp Status has a hard 16 MiB limit.
 * effectiveMaxRate = min(resolution.baseMaxRate, sizeCeilingKbps)
 */
object WhatsappStatusRateControl {

    /** Hard ceiling for WhatsApp Status file size in bytes (16 MiB, Classic mode) */
    const val WHATSAPP_STATUS_SIZE_CEILING_BYTES = 16L * 1024L * 1024L

    /** Decimal ceiling below WhatsApp 2.26.49.97 X.Mpp limit (16,000,000 B decimal) */
    const val WHATSAPP_STATUS_PASSTHROUGH_CEILING_BYTES = 15_500_000L

    /** Safety target used for retry calculation (15.2 MiB leaves margin) */
    private const val WHATSAPP_STATUS_SAFE_TARGET_BYTES = 15.2 * 1024.0 * 1024.0

    /** Safety target used for Pass-Through retry calculation (14.8 MB decimal) */
    private const val WHATSAPP_STATUS_PASSTHROUGH_SAFE_TARGET_BYTES = 14_800_000.0

    /** Container overhead reservation in bits */
    private const val CONTAINER_RESERVE_BITS = 256L * 1024L * 8L

    /** Maximum retry attempts for size-constrained encoding */
    const val MAX_SIZE_RETRIES = 2

    fun sizeCeilingBytes(strictPassthrough: Boolean = false): Long {
        return if (strictPassthrough) WHATSAPP_STATUS_PASSTHROUGH_CEILING_BYTES else WHATSAPP_STATUS_SIZE_CEILING_BYTES
    }

    /**
     * Returns the base maxrate in kbps for the given Status resolution.
     * Pass-Through mode caps lower (1650k HD / 2400k FHD) for headroom under WhatsApp's
     * dynamic bitrate gate (`X.Mpm`) even with single-pass VBV bursts on short clips.
     */
    fun baseMaxRate(
        resolution: WhatsappStatusResolution,
        strictPassthrough: Boolean = false
    ): Int {
        if (!strictPassthrough) return resolution.baseMaxRateKbps
        return when (resolution) {
            WhatsappStatusResolution.HD_720P -> WhatsappStatusConstants.PASSTHROUGH_HD_MAXRATE_KBPS
            WhatsappStatusResolution.FHD_1080P -> WhatsappStatusConstants.PASSTHROUGH_FHD_MAXRATE_KBPS
        }
    }

    /**
     * Calculates the maximum video bitrate (kbps) that would keep the file under [ceilingBytes],
     * given the expected duration and audio bitrate.
     *
     * Formula:
     * sizeCeilingKbps = ((ceilingBytes * 8) - (audioKbps * 1000 * durationSec) - containerReserveBits) / (durationSec * 1000)
     */
    fun sizeCeilingKbps(
        durationSec: Double,
        audioKbps: Int = WhatsappStatusConstants.AUDIO_BITRATE_KBPS,
        ceilingBytes: Long = WHATSAPP_STATUS_SIZE_CEILING_BYTES
    ): Int {
        val safeDur = if (durationSec.isNaN() || durationSec <= 0.1) 10.0 else durationSec
        val totalBudgetBits = ceilingBytes * 8L
        val audioBits = (audioKbps.toDouble() * 1000.0 * safeDur).toLong()
        val availableVideoBits = totalBudgetBits - audioBits - CONTAINER_RESERVE_BITS
        return if (availableVideoBits > 0) {
            (availableVideoBits / (safeDur * 1000.0)).toInt().coerceAtLeast(100)
        } else {
            100 // Minimum fallback
        }
    }

    /**
     * Returns the effective max rate, clamped to both the resolution base rate
     * and the applicable size ceiling (16 MiB Classic / 15.5 MB decimal Pass-Through).
     */
    fun effectiveMaxRate(
        resolution: WhatsappStatusResolution,
        durationSec: Double,
        audioKbps: Int = WhatsappStatusConstants.AUDIO_BITRATE_KBPS,
        strictPassthrough: Boolean = false
    ): Int {
        val baseRate = baseMaxRate(resolution, strictPassthrough)
        val ceiling = sizeCeilingKbps(durationSec, audioKbps, sizeCeilingBytes(strictPassthrough))
        return minOf(baseRate, ceiling)
    }

    /**
     * Calculates a retry bitrate after an oversized output.
     * newRate = currentRate * (safeTarget / actualSize) * safetyFactor
     */
    fun retryRate(
        currentRateKbps: Int,
        actualSizeBytes: Long,
        safetyFactor: Double = 0.92,
        strictPassthrough: Boolean = false
    ): Int {
        if (actualSizeBytes <= 0) return currentRateKbps
        val safeTarget = if (strictPassthrough) {
            WHATSAPP_STATUS_PASSTHROUGH_SAFE_TARGET_BYTES
        } else {
            WHATSAPP_STATUS_SAFE_TARGET_BYTES
        }
        val ratio = safeTarget / actualSizeBytes.toDouble()
        return (currentRateKbps * ratio * safetyFactor).toInt().coerceAtLeast(100)
    }

    /**
     * Checks whether the given file size exceeds the applicable ceiling.
     */
    fun exceedsSizeCeiling(sizeBytes: Long, strictPassthrough: Boolean = false): Boolean {
        return sizeBytes > sizeCeilingBytes(strictPassthrough)
    }

    /**
     * Calculates the duration-dependent buffer size in kbps.
     *
     * Classic mode duration buckets:
     * duration < 6.0s          -> base / 2
     * 6.0s <= duration < 11.0s -> floor(base / 1.5)
     * 11.0s <= duration < 16.0s -> base
     * duration >= 16.0s        -> floor(base * 1.5)
     *
     * Pass-Through mode sets `bufsize = floor(maxrate * 1.5)` (`3600k` at `2400k` FHD):
     * keeps MB-tree + B-frames well-fed (+0.23..+4.37 VMAF vs `-bf 0 / no-mbtree`) while
     * preventing the `2x bufsize` overshoot seen on 3 s clips (`2550k/5100k` -> `3,031k` vs
     * `2400k/3600k` -> `2,619k–2,687k` across 3–8 s clips).
     */
    fun calculateBufSize(
        baseKbps: Int,
        durationSec: Double,
        strictPassthrough: Boolean = false
    ): Int {
        if (strictPassthrough) return (baseKbps * 1.5).toInt()
        val safeDur = if (durationSec.isNaN() || durationSec <= 0.0) 0.0 else durationSec
        return when {
            safeDur < 6.0 -> baseKbps / 2
            safeDur < 11.0 -> (baseKbps / 1.5).toInt()
            safeDur < 16.0 -> baseKbps
            else -> (baseKbps * 1.5).toInt()
        }
    }
}

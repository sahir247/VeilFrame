package com.veilframe.app.qr.ui

internal enum class QrMediaSlot { LOGO, SOURCE, BACKDROP, BACKGROUND, RESAMPLE_BACKDROP }

/** Main-thread identity of each independently replaceable media input. */
internal class QrMediaRequestGate {
    private var sequence = 0L
    private val pending = mutableMapOf<QrMediaSlot, Long>()
    val hasPending: Boolean get() = pending.isNotEmpty()

    fun begin(slot: QrMediaSlot): Long = (++sequence).also { pending[slot] = it }
    fun isCurrent(slot: QrMediaSlot, request: Long): Boolean = pending[slot] == request
    fun finish(slot: QrMediaSlot, request: Long) {
        if (isCurrent(slot, request)) pending.remove(slot)
    }
    fun retire(slot: QrMediaSlot) { pending.remove(slot) }
    fun retireAll() { pending.clear() }
}

/** Power-of-two decode factor respecting both requested dimensions, including panoramas. */
internal fun qrMediaSampleSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Int {
    require(width > 0 && height > 0 && maxWidth > 0 && maxHeight > 0)
    var sample = 1
    while ((width.toLong() + sample - 1) / sample > maxWidth ||
           (height.toLong() + sample - 1) / sample > maxHeight) {
        if (sample >= (1 shl 30)) return Int.MAX_VALUE
        sample *= 2
    }
    return sample
}

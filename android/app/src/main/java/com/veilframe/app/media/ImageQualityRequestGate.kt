package com.veilframe.app.media

/** Main-thread request identity, including repeated selection of the same source URI. */
internal class ImageQualityRequestGate {
    private var generation = 0L

    fun advance(): Long = ++generation
    fun isCurrent(request: Long): Boolean = request == generation
}

package com.veilframe.app.qr.ui

/** Main-thread identity for asynchronous camera-provider and scanner callbacks. */
internal class QrCameraRequestGate {
    var currentToken: Long = 0
        private set
    private var active = false

    private var galleryGeneration = 0L
    var pendingGallery: Long? = null
        private set

    // Reserve the result slot before leaving for the picker. Camera callbacks
    // may already be queued on the main thread when analysis is paused.
    fun beginGallery(): Long = (++galleryGeneration).also { pendingGallery = it }

    fun finishGallery(request: Long): Boolean {
        if (pendingGallery != request) return false
        pendingGallery = null
        return true
    }

    fun begin(): Long {
        pendingGallery = null
        active = true
        return ++currentToken
    }

    fun retire() {
        pendingGallery = null
        active = false
        ++currentToken
    }

    fun isCurrent(token: Long): Boolean = active && currentToken == token && pendingGallery == null
}

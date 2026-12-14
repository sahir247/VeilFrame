package com.veilframe.app.qr.ui

/** Main-thread identity for asynchronous camera-provider and scanner callbacks. */
internal class QrCameraRequestGate {
    var currentToken: Long = 0
        private set
    private var active = false

    fun begin(): Long {
        active = true
        return ++currentToken
    }

    fun retire() {
        active = false
        ++currentToken
    }

    fun isCurrent(token: Long): Boolean = active && currentToken == token
}

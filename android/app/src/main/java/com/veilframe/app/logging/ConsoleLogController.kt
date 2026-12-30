package com.veilframe.app.logging

import android.os.Handler
import android.os.Looper

/**
 * Pure bounded in-memory forensic telemetry buffer (64 KB cap).
 * Used by the System Diagnostics / Live Console dialogs and mirrored to Compose cleaner tools.
 */
class ConsoleLogController(
    private val onLogUpdated: ((String) -> Unit)? = null,
) {
    private val lock = Any()
    private val maxLogLength = 65536
    private val mainHandler = Handler(Looper.getMainLooper())
    private var buffer: String = ""

    fun log(message: String) {
        val updated = synchronized(lock) {
            val combined = if (buffer.isEmpty()) message else "$buffer\n$message"
            val bounded = if (combined.length > maxLogLength) {
                combined.takeLast(maxLogLength).substringAfter('\n', "")
            } else {
                combined
            }
            buffer = bounded
            bounded
        }
        dispatchUpdated(updated)
    }

    fun setLogs(logs: String) {
        val bounded = if (logs.length > maxLogLength) {
            logs.takeLast(maxLogLength).substringAfter('\n', "")
        } else {
            logs
        }
        synchronized(lock) {
            buffer = bounded
        }
    }

    fun getLogs(): String = synchronized(lock) { buffer }

    fun clear() {
        val cleared = "[SYS] Telemetry buffer cleared.\n[SYS] Ready."
        synchronized(lock) {
            buffer = cleared
        }
        dispatchUpdated(cleared)
    }

    private fun dispatchUpdated(value: String) {
        val cb = onLogUpdated ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb(value)
        } else {
            mainHandler.post { cb(value) }
        }
    }
}

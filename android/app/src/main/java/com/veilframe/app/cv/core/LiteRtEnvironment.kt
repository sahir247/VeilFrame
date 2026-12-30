package com.veilframe.app.cv.core

import android.content.Context
import android.os.Build
import com.google.ai.edge.litert.Environment
import java.util.Locale

/**
 * One process-wide LiteRT environment. Use the Application context so the runtime can
 * persist compiler cache entries between app launches without retaining an Activity.
 */
internal object LiteRtEnvironment {
    @Volatile
    private var cached: Environment? = null

    /**
     * LiteRT 2.3.2–2.5.0 `libLiteRtClGlAccelerator.so` SIGSEGVs with a null-pointer dereference
     * inside `CompiledModel.create(...)` on x86_64 emulators running ARM64 via `libndk_translation`.
     * Keep GPU enabled on all physical ARM64 devices and use CPU XNNPACK on translated emulators.
     */
    fun isGpuAcceleratorSafe(): Boolean {
        val hw = Build.HARDWARE.orEmpty().lowercase(Locale.ROOT)
        val fp = Build.FINGERPRINT.orEmpty().lowercase(Locale.ROOT)
        val isEmulator = hw.contains("ranchu") || hw.contains("goldfish") ||
            fp.contains("generic") || fp.contains("sdk_gphone") || fp.contains("emulator")
        val primaryAbiIsX86 = Build.SUPPORTED_ABIS.firstOrNull()?.startsWith("x86") == true
        return !(isEmulator && primaryAbiIsX86)
    }

    fun get(context: Context?): Environment {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: (if (context != null) {
                Environment.create(context.applicationContext, enableCompilerCache = true)
            } else {
                Environment.create()
            }).also { cached = it }
        }
    }
}

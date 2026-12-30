package com.veilframe.app.cv.motion

/** Freeze source display geometry before opening either native pipe. */
internal data class MotionLabSourceGeometry(
    val width: Int, val height: Int, val rotation: Int, val sarWidth: Int = 1, val sarHeight: Int = 1
) {
    init {
        require(width in 1..16384 && height in 1..16384 && rotation in setOf(0, 90, 180, 270)) {
            "Unsupported source video geometry or rotation"
        }
        require(sarWidth in 1..65535 && sarHeight in 1..65535) { "Invalid source pixel aspect ratio" }
    }

    companion object {
        /** Containers without an explicit `pasp` box (or reporting 0:0/0:1 SAR) use 1:1 square pixels. */
        fun normalizeSar(rawSarWidth: Int, rawSarHeight: Int): Pair<Int, Int> =
            if (rawSarWidth in 1..65535 && rawSarHeight in 1..65535) {
                rawSarWidth to rawSarHeight
            } else {
                1 to 1
            }
    }

    data class Plan(
        val geometry: MotionLabRawFramePipe.Geometry,
        val decodeFilter: String,
        val encodeFilter: String,
        val orientedWidth: Int = geometry.width,
        val orientedHeight: Int = geometry.height,
        val wasScaled: Boolean = false,
        val sarNum: Long = 1L,
        val sarDen: Long = 1L
    ) {
        val paddedWidth: Int get() = (geometry.width + 1) / 2 * 2
        val paddedHeight: Int get() = (geometry.height + 1) / 2 * 2
    }

    fun plan(rife: Boolean): Plan {
        val swap = rotation == 90 || rotation == 270
        val orientedWidth = if (swap) height else width
        val orientedHeight = if (swap) width else height
        // Both RIFE and Optical Flow share the 1920 long-edge cap to avoid 4K CPU gridlock.
        val (w, h) = MotionLabFrameSampling.fitWithinMaxEdge(orientedWidth, orientedHeight)
        val wasScaled = (w != orientedWidth || h != orientedHeight)
        val geometry = MotionLabRawFramePipe.Geometry(w, h)
        val rotationFilter = when (rotation) {
            90 -> "transpose=clock,"
            180 -> "hflip,vflip,"
            270 -> "transpose=cclock,"
            else -> ""
        }
        val paddedW = (w + 1) / 2 * 2
        val paddedH = (h + 1) / 2 * 2
        val sw = if (swap) sarHeight else sarWidth
        val sh = if (swap) sarWidth else sarHeight
        // Preserve display aspect including the explicit one-pixel codec pad.
        val n = orientedWidth.toLong() * sw * paddedH
        val d = orientedHeight.toLong() * sh * paddedW
        fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
        val divisor = gcd(n, d)
        val sarNum = n / divisor
        val sarDen = d / divisor
        return Plan(
            geometry = geometry,
            decodeFilter = "${rotationFilter}scale=$w:$h:flags=lanczos",
            encodeFilter = "pad=$paddedW:$paddedH,setsar=$sarNum/$sarDen:max=65535",
            orientedWidth = orientedWidth,
            orientedHeight = orientedHeight,
            wasScaled = wasScaled,
            sarNum = sarNum,
            sarDen = sarDen
        )
    }
}

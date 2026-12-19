package com.veilframe.app.cv.motion

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MotionLabCommandWitnessTest {
    @Test fun exportProductionCommandWitnesses() {
        val destination=System.getenv("VEILFRAME_AUDIT_OUTPUT_DIR")?.let { File(it,"motion-vfr") }
        val dir=destination ?: kotlin.io.path.createTempDirectory("motion-witness").toFile()
        try {
            MotionLabCommandWitness.write(dir)
            assertEquals(7,dir.listFiles()?.count { it.isDirectory })
            assertTrue(File(dir,"irregular-4/remux.args").readText().contains("-0.700000"))
            assertTrue(File(dir,"maximum-4/encode.args").length()>10_000)
        } finally { if(destination==null) dir.deleteRecursively() }
    }
}

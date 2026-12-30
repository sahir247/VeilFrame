package com.veilframe.app.document

import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.preprocess.DenoiseMethod
import com.veilframe.app.cv.preprocess.Preprocessor
import com.veilframe.app.ocr.OcrProcessingProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Scalar

class DocumentScannerFixesTest {

    @Test
    fun ocrProcessingProfilesEnableFaintSmallRecoveryForAccurateAndPrivacy() {
        assertTrue(OcrProcessingProfile.ACCURATE.enhancedFaintSmall)
        assertTrue(OcrProcessingProfile.PRIVACY.enhancedFaintSmall)
    }

    @Test
    fun denoiseHandlesFourChannelBgraAndReducesNoise() {
        org.junit.Assume.assumeTrue(
            "OpenCV native library is unavailable on JVM unit tests; verify on Android device",
            CvRuntime.isNativeAvailable,
        )
        val noisy = Mat(128, 128, CvType.CV_8UC4, Scalar(180.0, 180.0, 180.0, 210.0))
        val noise = Mat(128, 128, CvType.CV_8UC4)
        try {
            Core.randn(noise, 0.0, 18.0)
            Core.add(noisy, noise, noisy)
            // Keep alpha channel constant so we verify preservation across filtering.
            val ch = ArrayList<Mat>(4)
            Core.split(noisy, ch)
            ch[3].setTo(Scalar(210.0))
            Core.merge(ch, noisy)
            ch.forEach { it.release() }

            val fastOut = Preprocessor.denoise(noisy, strength = 5, method = DenoiseMethod.BILATERAL)
            val docOut = Preprocessor.denoiseDocument(noisy, level = 8.0)
            try {
                assertEquals(CvType.CV_8UC4, fastOut.type())
                assertEquals(CvType.CV_8UC4, docOut.type())
                assertEquals(210.0, docOut.get(64, 64)[3], 0.01)

                val meanSrc = MatOfDouble()
                val stdSrc = MatOfDouble()
                val meanDst = MatOfDouble()
                val stdDst = MatOfDouble()
                Core.meanStdDev(noisy, meanSrc, stdSrc)
                Core.meanStdDev(docOut, meanDst, stdDst)
                val srcStdB = stdSrc.toArray()[0]
                val dstStdB = stdDst.toArray()[0]
                assertTrue(
                    "Expected document denoise to lower noise stdDev (src=$srcStdB dst=$dstStdB)",
                    dstStdB < srcStdB,
                )
            } finally {
                fastOut.release()
                docOut.release()
            }
        } finally {
            noisy.release()
            noise.release()
        }
    }
}

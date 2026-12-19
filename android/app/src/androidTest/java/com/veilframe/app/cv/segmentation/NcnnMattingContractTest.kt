package com.veilframe.app.cv.segmentation

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.segmentation.ncnn.NcnnMattingNative
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NcnnMattingContractTest {
    @Test fun bundledModelCpuAndVulkanPreserveMaskGeometry() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val type = NcnnMattingNative.MODEL_TYPE_U2NETP
        val image = Bitmap.createBitmap(257, 113, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(image.width * image.height) { i ->
            val x = i % image.width
            val y = i / image.width
            if (x in 60..180 && y in 25..90) Color.rgb(210, 95, 40) else Color.rgb(25, 55, 100)
        }
        image.setPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        var cpu: Bitmap? = null
        var gpu: Bitmap? = null
        try {
            assertTrue(NcnnMattingNative.nativeInit(assets, "models/u2netp/u2netp.ncnn.param",
                "models/u2netp/u2netp.ncnn.bin", type, false, true))
            assertFalse(NcnnMattingNative.isModelGpu(type))
            val u2netContract = NcnnMattingNative.nativeInspectContract(type)
            assertNotNull("U2-Net-P contract inspection must return blob metadata", u2netContract)
            assertTrue("Expected in=in0 in $u2netContract", u2netContract!!.contains("in=in0"))
            assertTrue("Expected out=out0 in $u2netContract", u2netContract.contains("out=out0"))
            assertTrue("Expected single-channel 320x320 output in $u2netContract", u2netContract.contains("extract=0|") && u2netContract.contains("|c=1|w=320|h=320"))
            val cpuMask = requireNotNull(NcnnMattingNative.nativeProcess(image, type, false, true))
            cpu = cpuMask
            assertEquals(image.width, cpuMask.width)
            assertEquals(image.height, cpuMask.height)
            assertTrue(NcnnMattingNative.nativeInit(assets, "models/u2netp/u2netp.ncnn.param",
                "models/u2netp/u2netp.ncnn.bin", type, true, true))
            assumeTrue("Device did not load Vulkan matting", NcnnMattingNative.isModelGpu(type))
            val gpuMask = requireNotNull(NcnnMattingNative.nativeProcess(image, type, true, true))
            gpu = gpuMask
            assertEquals(cpuMask.width, gpuMask.width)
            assertEquals(cpuMask.height, gpuMask.height)
            var sum = 0L
            for (y in 0 until image.height) for (x in 0 until image.width) {
                sum += kotlin.math.abs(Color.alpha(cpuMask.getPixel(x, y)) - Color.alpha(gpuMask.getPixel(x, y)))
            }
            val mean = sum.toDouble() / (image.width * image.height)
            assertTrue("CPU/Vulkan alpha MAE: $mean", mean <= 12.0)
        } finally {
            cpu?.recycle()
            gpu?.recycle()
            image.recycle()
            NcnnMattingNative.nativeRelease()
        }
    }

    @Test fun modnetGraphUsesExpectedInputAndOutputBlobsAndSingleChannelMask() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val assets = context.assets
        val stagedBin = java.io.File("/data/local/tmp/bench/models/modnet.ncnn.bin")
        val stagedParam = java.io.File("/data/local/tmp/bench/models/modnet.ncnn.param")
        val repo = com.veilframe.app.cv.segmentation.rembg.RembgModelRepository(context)
        val (binFile, paramFile) = when {
            stagedBin.isFile && stagedParam.isFile -> stagedBin to stagedParam
            else -> {
                val mgr = com.veilframe.app.cv.segmentation.rembg.RembgModelDownloadManager(context, repo)
                kotlinx.coroutines.runBlocking {
                    mgr.downloadModel(com.veilframe.app.cv.segmentation.rembg.RembgModel.MODNET).getOrNull()
                }
                repo.getModelFile(com.veilframe.app.cv.segmentation.rembg.RembgModel.MODNET) to
                    repo.getParamFile(com.veilframe.app.cv.segmentation.rembg.RembgModel.MODNET)
            }
        }
        assumeTrue("MODNet artifacts not present or downloadable offline on test device", binFile.isFile && paramFile.isFile)
        val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.rgb(200, 120, 90))
        var mask: Bitmap? = null
        try {
            assertTrue(
                NcnnMattingNative.nativeInit(
                    assets,
                    paramFile.absolutePath,
                    binFile.absolutePath,
                    NcnnMattingNative.MODEL_TYPE_MODNET,
                    useGpu = false,
                    isAsset = false
                )
            )
            val contract = NcnnMattingNative.nativeInspectContract(NcnnMattingNative.MODEL_TYPE_MODNET)
            assertNotNull("MODNet contract inspection must succeed", contract)
            assertTrue("MODNet input blob must be 'input' (was $contract)", contract!!.contains("in=input"))
            assertTrue("MODNet output blob must be 'output' (was $contract)", contract.contains("out=output"))
            assertTrue(
                "MODNet must produce a single-channel 512x512 mask (was $contract)",
                contract.contains("extract=0|") && contract.contains("|c=1|w=512|h=512")
            )
            mask = requireNotNull(NcnnMattingNative.nativeProcess(image, NcnnMattingNative.MODEL_TYPE_MODNET, false, true))
            assertEquals(256, mask.width)
            assertEquals(256, mask.height)
        } finally {
            mask?.recycle()
            image.recycle()
            NcnnMattingNative.nativeRelease()
        }
    }
}

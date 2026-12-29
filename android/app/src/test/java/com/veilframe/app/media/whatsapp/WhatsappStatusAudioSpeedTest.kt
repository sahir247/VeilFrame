package com.veilframe.app.media.whatsapp

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsappStatusAudioSpeedTest {

    @Test
    fun appendAudioSpeedChain_keeps1xPassthrough() {
        val base = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.HD_720P,
            srcWidth = 720,
            srcHeight = 1280,
            speed = 1.0f,
        )
        val (graph, audioMap) = WhatsappStatusFilterGraphBuilder.appendAudioSpeedChain(
            videoFilterGraph = base,
            speed = 1.0f,
            includeAudioSpeed = true,
        )
        assertEquals(base, graph)
        assertNull(audioMap)
    }

    @Test
    fun appendAudioSpeedChain_appliesAtempoForHalfAndDoubleSpeed() {
        for (speed in listOf(0.5f, 2.0f)) {
            val base = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
                resolution = WhatsappStatusResolution.HD_720P,
                srcWidth = 720,
                srcHeight = 1280,
                speed = speed,
            )
            val (graph, audioMap) = WhatsappStatusFilterGraphBuilder.appendAudioSpeedChain(
                videoFilterGraph = base,
                speed = speed,
                includeAudioSpeed = true,
            )
            assertEquals("[aout]", audioMap)
            assertTrue(graph.contains("setpts="))
            assertTrue(graph.contains("[0:a:0]atempo="))
            assertTrue(graph.contains("[aout]"))

            val args = WhatsappStatusCommandBuilder.buildStage2Arguments(
                tempIntermediateFile = File("/tmp/in.mp4"),
                outFile = File("/tmp/out.mp4"),
                filterGraph = graph,
                baseMaxRateKbps = 1900,
                bufSizeKbps = 3800,
                isMuted = false,
                audioOutputMap = audioMap,
            )
            val mapIdx = args.indexOf("[aout]")
            assertTrue(mapIdx > 0 && args[mapIdx - 1] == "-map")
            assertFalse(args.contains("0:a?"))
        }
    }

    @Test
    fun appendAudioSpeedChain_skipsAudioWhenMuted() {
        val base = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.HD_720P,
            srcWidth = 720,
            srcHeight = 1280,
            speed = 2.0f,
        )
        val (graph, audioMap) = WhatsappStatusFilterGraphBuilder.appendAudioSpeedChain(
            videoFilterGraph = base,
            speed = 2.0f,
            includeAudioSpeed = false,
        )
        assertEquals(base, graph)
        assertNull(audioMap)
    }
}

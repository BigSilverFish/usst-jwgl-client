package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.subtitle.MediaCodecPcmDecoder
import cn.edu.usst.livemedia.subtitle.PcmVadSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class PcmVadSegmenterTest {

    @Test
    fun encodeWavProducesValidRiffHeaderAndPayload() {
        val pcm = shortArrayOf(100, -100, 2000, -2000)
        val wav = PcmVadSegmenter.encodeWavFromInt16(pcm, 16000)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(44 + 8, wav.size)
        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16000, bb.getInt(24))
        assertEquals(100.toShort(), bb.getShort(44))
    }

    @Test
    fun segmentOfflineDetectsVoicedSpansAndRejectsSilence() {
        val sampleRate = 16000
        val silent = ShortArray(sampleRate * 3)
        assertTrue(PcmVadSegmenter.segmentOfflinePcm16(silent, sampleRate).isEmpty())

        // 1s silence + 1.5s tone + 1.2s silence + 1.5s tone + 1s silence
        val totalSamples = (6.2 * sampleRate).toInt()
        val mixed = ShortArray(totalSamples)
        fun fillTone(startSec: Double, durSec: Double) {
            val s0 = (startSec * sampleRate).toInt()
            val len = (durSec * sampleRate).toInt()
            for (i in 0 until len) {
                mixed[s0 + i] = (sin(2.0 * PI * 440.0 * i / sampleRate) * 9000.0).toInt().toShort()
            }
        }
        fillTone(1.0, 1.5)
        fillTone(3.7, 1.5)

        val segs = PcmVadSegmenter.segmentOfflinePcm16(mixed, sampleRate)
        assertEquals(2, segs.size)
        assertTrue(segs[0].startMs in 700L..1100L)
        assertTrue(segs[1].startMs in 3300L..3800L)
    }

    @Test
    fun energyVadChunkerEmitsSpeechSegmentAfterHangover() {
        val vad = PcmVadSegmenter.EnergyVadChunker(
            sampleRate = 16000,
            minSpeechMs = 200L,
            silenceHangoverMs = 300L,
            maxChunkMs = 5000L
        )
        val voiced = ShortArray(1600) { if (it % 2 == 0) 6000 else -6000 } // 100ms
        val quiet = ShortArray(1600) { 10 } // 100ms
        var emittedCount = 0
        var t = 0L
        repeat(6) {
            t += 100L
            emittedCount += vad.push(voiced, t).size
        }
        repeat(5) {
            t += 100L
            emittedCount += vad.push(quiet, t).size
        }
        assertEquals(1, emittedCount)
    }

    @Test
    fun integerDecimation48kTo16kHasZeroDriftAcrossAacFrameBoundaries() {
        val resampler = MediaCodecPcmDecoder.LinearPcmResampler(48000, 16000)
        val frame = ShortArray(1024) { 1200 }
        val scratch = ShortArray(resampler.maxOutputSize(frame.size))
        var totalOut = 0
        repeat(100) {
            val written = resampler.pushMonoInto(frame, frame.size, scratch)
            for (i in 0 until written) {
                assertEquals(1200.toShort(), scratch[i])
            }
            totalOut += written
        }
        // 100 * 1024 = 102400 -> floor(102400 / 3) = 34133 with 1 remainder queued cleanly
        assertEquals(34133, totalOut)
    }

    @Test
    fun fractionalResampler44kTo16kMatchesExpectedRateAndZeroAlloc() {
        val resampler = MediaCodecPcmDecoder.LinearPcmResampler(44100, 16000)
        val inFrame = ShortArray(1024) { i ->
            (sin(2.0 * PI * 440.0 * i / 44100.0) * 5000.0).toInt().toShort()
        }
        val scratch = ShortArray(resampler.maxOutputSize(inFrame.size))
        var totalOut = 0
        repeat(44) {
            totalOut += resampler.pushMonoInto(inFrame, inFrame.size, scratch)
        }
        // 44 * 1024 / 44100 * 16000 ≈ 16346
        assertTrue("Expected ~16346 samples, got $totalOut", totalOut in 16300..16390)
    }

    @Test
    fun mixToMonoIntoAveragesStereoWithoutAllocation() {
        val interleaved = shortArrayOf(1000, 3000, -4000, -2000)
        val dst = ShortArray(2)
        val frames = MediaCodecPcmDecoder.mixToMonoInto(interleaved, interleaved.size, 2, dst)
        assertEquals(2, frames)
        assertEquals(2000.toShort(), dst[0])
        assertEquals((-3000).toShort(), dst[1])
    }

    @Test
    fun offlineVadRejectsBriefKnockAndMergesAdjacentShortSegments() {
        val sampleRate = 16000
        val pcm = ShortArray(10 * sampleRate) { 300 }
        // Brief 60ms impulse knock around 1.0s (< 5 strongly voiced frames -> rejected)
        for (i in sampleRate until sampleRate + 960) pcm[i] = 6000
        // Two short ~1.0s fragments separated by 900ms pause (splits on hangover, then merges)
        for (i in 3 * sampleRate until 4 * sampleRate) pcm[i] = 6500
        for (i in (4.9 * sampleRate).toInt() until (5.8 * sampleRate).toInt()) pcm[i] = 6500

        val segs = PcmVadSegmenter.segmentOfflinePcm16(pcm, sampleRate)
        assertEquals(1, segs.size)
        assertTrue(segs[0].startMs in 2700L..3050L)
        assertTrue(segs[0].endMs in 5800L..6200L)
    }
}

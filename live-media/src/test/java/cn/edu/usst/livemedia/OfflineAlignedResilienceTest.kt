package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.asr.AsrEngine
import cn.edu.usst.livemedia.asr.RealtimeAsrListener
import cn.edu.usst.livemedia.subtitle.OfflineAlignedTranscriber
import cn.edu.usst.livemedia.subtitle.PcmVadSegmenter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class OfflineAlignedResilienceTest {

    private fun fakeBounds(count: Int): List<PcmVadSegmenter.SegmentBounds> =
        (0 until count).map { i ->
            PcmVadSegmenter.SegmentBounds(
                index = i,
                startSample = i * 16000,
                endSample = (i + 1) * 16000,
                startMs = i * 1000L,
                endMs = (i + 1) * 1000L
            )
        }

    private fun fakeEngine(handler: (String, Int) -> String): AsrEngine = object : AsrEngine {
        private val counts = ConcurrentHashMap<String, AtomicInteger>()
        override val displayName: String = "FakeAsr"

        override suspend fun transcribeWav(wavBytes: ByteArray, fileName: String, prompt: String): String {
            val attempt = counts.computeIfAbsent(fileName) { AtomicInteger(0) }.incrementAndGet()
            return handler(fileName, attempt)
        }

        override suspend fun startRealtimeSession(listener: RealtimeAsrListener) {}
        override fun pushPcm16(pcm16: ShortArray) {}
        override suspend fun stopRealtimeSession() {}
        override suspend fun testConnection(): Result<String> = Result.success("ok")
    }

    @Test
    fun retriesTransientTimeoutAndSkipsIsolatedFailingSegment() = runTest {
        val engine = fakeEngine { fileName, attempt ->
            when {
                fileName == "seg_0.wav" && attempt <= 2 -> throw SocketTimeoutException("transient timeout")
                fileName == "seg_2.wav" -> throw SocketTimeoutException("persistent stall")
                else -> "句子-$fileName"
            }
        }

        val res = OfflineAlignedTranscriber.transcribeBoundedSegments(
            bounds = fakeBounds(4),
            concurrency = 2,
            asrEngine = engine,
            readSegmentWav = { ByteArray(100) },
            retryDelaysMs = longArrayOf(10L, 10L),
            maxConsecutiveFailures = 5,
            onProgress = {}
        )

        assertEquals(3, res.cues.size)
        assertEquals(1, res.skippedCount)
        assertNull(res.abortedReason)
        assertEquals(listOf("句子-seg_0.wav", "句子-seg_1.wav", "句子-seg_3.wav"), res.cues.map { it.text })
    }

    @Test
    fun preservesPartialCuesWhenConsecutiveTimeoutsAbortEarly() = runTest {
        val engine = fakeEngine { fileName, _ ->
            val idx = fileName.removePrefix("seg_").removeSuffix(".wav").toInt()
            if (idx < 2) "保留-$idx" else throw SocketTimeoutException("backend down")
        }

        val res = OfflineAlignedTranscriber.transcribeBoundedSegments(
            bounds = fakeBounds(12),
            concurrency = 1,
            asrEngine = engine,
            readSegmentWav = { ByteArray(100) },
            retryDelaysMs = longArrayOf(5L),
            maxConsecutiveFailures = 3,
            onProgress = {}
        )

        assertEquals(2, res.cues.size)
        assertEquals(listOf("保留-0", "保留-1"), res.cues.map { it.text })
        assertEquals(3, res.skippedCount)
        assertNotNull(res.abortedReason)
    }
}

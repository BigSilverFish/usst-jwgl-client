package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.subtitle.TranscriptPolisher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptPolisherTest {

    @Test
    fun normalizeEndpointHandlesHostsAndV1Paths() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            TranscriptPolisher.normalizeChatCompletionsEndpoint("https://api.deepseek.com/v1")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            TranscriptPolisher.normalizeChatCompletionsEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1/")
        )
        assertEquals(
            "http://127.0.0.1:8001/v1/chat/completions",
            TranscriptPolisher.normalizeChatCompletionsEndpoint("http://127.0.0.1:8001")
        )
    }

    @Test
    fun parsePolishedBatchStripsThinkHandlesDropAndFallbacks() {
        val batch = listOf(
            TranscriptCue("1", 0L, 2000L, "新型代数的基本运算"),
            TranscriptCue("2", 2500L, 3100L, "嗯。"),
            TranscriptCue("3", 4000L, 6500L, "云图速放处理"),
            TranscriptCue("4", 7000L, 9000L, "保持原文的一句")
        )
        val raw = """
            <think>thinking about corrections</think>
            ```
            [0] 线性代数的基本运算
            [1] [DROP]
            [2] 原图缩放处理
            ```
        """.trimIndent()

        val res = TranscriptPolisher.parsePolishedBatchResponse(raw, batch)
        assertEquals(1, res.droppedCount)
        assertEquals(2, res.modifiedCount)
        assertEquals(3, res.cues.size)
        assertEquals("线性代数的基本运算", res.cues[0].text)
        assertEquals("llm-polished", res.cues[0].source)
        assertEquals("原图缩放处理", res.cues[1].text)
        assertEquals("保持原文的一句", res.cues[2].text)
    }

    @Test
    fun polishCuesBatchesWithRollingContextAndDropsNoise() = runBlocking {
        val cues = (0 until 12).map { idx ->
            TranscriptCue(
                id = "c$idx",
                startMs = idx * 3000L,
                endMs = idx * 3000L + 2200L,
                text = if (idx == 0) "新型代数的云图" else "第${idx}句内容"
            )
        }

        val promptsSeen = mutableListOf<String>()
        val result = TranscriptPolisher.polishCuesInternal(
            cues = cues,
            settings = LlmSettings(endpoint = "http://127.0.0.1:8001", model = "qwen2.5"),
            courseTitle = "数字图像处理A",
            hotwords = "线性代数,原图",
            batchSize = 6,
            onProgress = {},
            callChatCompletion = { _, msgs ->
                promptsSeen.add(msgs[1].second)
                msgs[1].second.lines()
                    .filter { it.matches(Regex("""^\[\d+\]\s.*""")) }
                    .joinToString("\n") {
                        it.replace("新型代数", "线性代数").replace("云图", "原图")
                    }
            }
        )

        assertEquals(2, result.totalBatches)
        assertEquals(0, result.failedBatches)
        assertEquals(1, result.modifiedCount)
        assertEquals("线性代数的原图", result.cues[0].text)
        assertFalse(promptsSeen[0].contains("【前文上文"))
        assertTrue(promptsSeen[1].contains("【前文上文"))
    }
}

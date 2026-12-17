package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.subtitle.LectureNotesGenerator
import cn.edu.usst.livemedia.subtitle.LectureNotesMeta
import cn.edu.usst.livemedia.subtitle.SubtitleCacheStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LectureNotesGeneratorTest {

    @Rule
    @JvmField
    val tmpDir = TemporaryFolder()

    @Test
    fun assembleAgentReadyMarkdownBuildsYamlAndStripsThinking() {
        val raw = """
            <think>reasoning</think>
            ```markdown
            ---
            duplicate: header
            ---
            KEYWORDS: 平移变换, 缩放, 双线性内插
            ## 1. 本节主线速览
            本节讲解图像几何变换与缩放插值 [00:00]。
            ```
        """.trimIndent()

        val res = LectureNotesGenerator.assembleAgentReadyMarkdown(
            rawBody = raw,
            meta = LectureNotesMeta(
                courseTitle = "数字图像处理A",
                episode = "第12节",
                teacher = "张荣福",
                classroom = "一教213",
                duration = "50:02",
                model = "DeepSeek-V4-Flash",
                generatedAt = "2026-12-09 11:05",
                cueCount = 247
            )
        )

        assertEquals(listOf("平移变换", "缩放", "双线性内插"), res.keywords)
        assertTrue(res.markdown.startsWith("---\nschema: usst-lecture-notes/v1\ncourse: 数字图像处理A\n"))
        assertTrue(res.markdown.contains("keywords: [平移变换, 缩放, 双线性内插]"))
        assertTrue(res.markdown.contains("# 数字图像处理A · 第12节 课堂讲义"))
        assertFalse(res.markdown.contains("<think>"))
        assertFalse(res.markdown.contains("KEYWORDS:"))
        assertFalse(res.markdown.contains("duplicate: header"))
    }

    @Test
    fun parseSseAndGenerateNotesInternalWorkCleanly() = runBlocking {
        assertNull(LectureNotesGenerator.parseSseDeltaLine("data: [DONE]"))
        assertNull(LectureNotesGenerator.parseSseDeltaLine("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"x\"}}]}"))
        assertEquals(
            "你好",
            LectureNotesGenerator.parseSseDeltaLine("data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}")
        )

        val cues = listOf(
            TranscriptCue("1", 0L, 2500L, "今天讲图像平移变换"),
            TranscriptCue("2", 1539000L, 1545000L, "图像缩小就是池化过程")
        )
        val res = LectureNotesGenerator.generateNotesInternal(
            cues = cues,
            settings = LlmSettings(endpoint = "http://127.0.0.1:8001", model = "DeepSeek-V4-Flash"),
            meta = LectureNotesMeta(courseTitle = "数字图像处理A", generatedAt = "2026-12-09 11:05"),
            onProgress = {},
            executeStreamOrJson = { _, _, cb ->
                cb("KEYWORDS: 平移变换, 池化\n")
                "KEYWORDS: 平移变换, 池化\n## 1. 本节主线速览\n介绍平移变换 [00:00] 与池化 [25:39]。"
            }
        )
        assertEquals(listOf("平移变换", "池化"), res.keywords)
        assertTrue(res.markdown.contains("source_cues: 2"))
        assertTrue(res.markdown.contains("介绍平移变换 [00:00] 与池化 [25:39]"))
    }

    @Test
    fun subtitleCacheStoreSavesFindsAndDeletesLectureNotes() {
        val store = SubtitleCacheStore(tmpDir.newFolder("notes_cache"))
        val mediaKey = "https://livevod.usst.edu.cn/vod/1.mp4"
        store.saveCues(mediaKey, "数字图像处理A", listOf(TranscriptCue("1", 0L, 1000L, "你好")))
        store.saveLectureNotes(mediaKey, "---\nschema: usst-lecture-notes/v1\n---\n# 讲义")

        val found = store.findLectureNotes(mediaKey)
        assertNotNull(found)
        assertTrue(found!!.contains("# 讲义"))

        store.removeCues(mediaKey)
        assertNull(store.findLectureNotes(mediaKey))
    }
}

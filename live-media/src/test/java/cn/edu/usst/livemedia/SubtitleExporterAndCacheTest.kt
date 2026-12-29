package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.model.buildLiveExportFilename
import cn.edu.usst.livemedia.model.extractWeekSectionTag
import cn.edu.usst.livemedia.model.normalizeMediaKeyJvmSafe
import cn.edu.usst.livemedia.subtitle.SubtitleCacheStore
import cn.edu.usst.livemedia.subtitle.SubtitleExporter
import cn.edu.usst.livemedia.subtitle.TranscriptMeta
import cn.edu.usst.livemedia.subtitle.TranscriptSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubtitleExporterAndCacheTest {

    @Rule
    @JvmField
    val tmpDir = TemporaryFolder()

    @Test
    fun exportFormatsAndFindCueBinarySearch() {
        val cues = listOf(
            TranscriptCue("1", 1000L, 3500L, "同学们好"),
            TranscriptCue("2", 5000L, 8200L, "今天讲图像滤波")
        )
        val srt = SubtitleExporter.exportToSrt(cues)
        assertTrue(srt.contains("00:00:01,000 --> 00:00:03,500"))
        assertTrue(srt.contains("2\n00:00:05,000 --> 00:00:08,200"))

        val vtt = SubtitleExporter.exportToVtt(cues)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertEquals(2, SubtitleExporter.parseSubtitleText(vtt, "vtt").size)
        assertEquals(2, SubtitleExporter.parseSubtitleText(srt, "srt").size)

        val md = SubtitleExporter.exportToMarkdown(cues, TranscriptMeta(title = "数字图像处理"))
        assertTrue(md.contains("# 数字图像处理"))
        assertTrue(md.contains("- `00:05` 今天讲图像滤波"))

        assertNull(SubtitleExporter.findCueAtTime(cues, 500L))
        assertEquals("1", SubtitleExporter.findCueAtTime(cues, 2000L)?.id)
        assertNull(SubtitleExporter.findCueAtTime(cues, 4200L))
        assertEquals("2", SubtitleExporter.findCueAtTime(cues, 6000L)?.id)
    }

    @Test
    fun cacheStoreSupportsLruAndStrippedAuthTokens() {
        val store = SubtitleCacheStore(tmpDir.newFolder("sub_cache"))
        val url1 = "https://livevod.usst.edu.cn:40443/vod/abc/1.mp4?auth_key=111-0-0-aaa"
        val url2 = "https://livevod.usst.edu.cn:40443/vod/abc/1.mp4?auth_key=222-0-0-bbb"
        val key1 = normalizeMediaKeyJvmSafe(url1)
        val key2 = normalizeMediaKeyJvmSafe(url2)
        assertEquals(key1, key2)

        val cues = listOf(TranscriptCue("c1", 0L, 2000L, "缓存复用测试"))
        store.saveCues(key1, "人工智能A", cues)

        val hitByKey = store.findCues(key2, null)
        assertNotNull(hitByKey)
        assertEquals("缓存复用测试", hitByKey!![0].text)

        val hitByTitle = store.findCues(null, "人工智能A")
        assertNotNull(hitByTitle)
        assertEquals(1, hitByTitle!!.size)
    }

    @Test
    fun transcriptSanitizerFiltersHallucinationsFillersAndPlaceholderTitles() {
        assertEquals("", TranscriptSanitizer.cleanAsrText("砰！".repeat(120), 4000L))
        assertEquals("今天讲图像缩放", TranscriptSanitizer.cleanAsrText("今天讲图像缩放，砰！砰！砰！砰！", 3500L))
        assertEquals("", TranscriptSanitizer.cleanAsrText("嗯。", 800L))
        assertEquals("对。", TranscriptSanitizer.cleanAsrText("对。", 900L))
        assertEquals("这个像素值是10000。", TranscriptSanitizer.cleanAsrText("这个像素值是10000。", 2000L))

        assertEquals("", TranscriptSanitizer.cleanExportTitle("资源管理"))
        assertEquals("数字图像处理A", TranscriptSanitizer.cleanExportTitle("数字图像处理A"))
        assertEquals(
            "数字图像处理A，零行零列，原图，缩放",
            TranscriptSanitizer.buildAsrPrompt("数字图像处理A", "零行零列,原图，缩放")
        )
        assertEquals("", TranscriptSanitizer.cleanAsrText("课程：数字图像处理A。", 1200L, "数字图像处理A"))
        assertEquals("", TranscriptSanitizer.cleanAsrText("数字图像处理A。", 1500L, "数字图像处理A，缩放"))
        assertEquals("", TranscriptSanitizer.cleanAsrText("数字图像处理。", 5200L, "数字图像处理A，缩放"))
        assertEquals("", TranscriptSanitizer.cleanAsrText("啊，哎。", 3200L, "数字图像处理A"))
        assertEquals("", TranscriptSanitizer.cleanAsrText("嗯。", 4200L, "数字图像处理A"))
        assertEquals("对。", TranscriptSanitizer.cleanAsrText("对。", 900L, "数字图像处理A"))
        assertEquals(
            "虽然我们处在数字图像处理里面，但其实是线性代数。",
            TranscriptSanitizer.cleanAsrText("虽然我们处在数字图像处理里面，但其实是线性代数。", 4200L, "数字图像处理A")
        )
        val md = SubtitleExporter.exportToMarkdown(
            listOf(TranscriptCue("1", 0L, 1000L, "你好")),
            TranscriptMeta(title = "资源管理")
        )
        assertTrue(md.startsWith("# 课程逐字稿笔记"))
    }

    @Test
    fun extractWeekSectionAndBuildExportFilenames() {
        assertEquals(
            "第3周_第8节",
            extractWeekSectionTag("第3周-周一 第8节 2026-09-21 14:45 一教213")
        )
        assertEquals(
            "第12周_第8-9节",
            extractWeekSectionTag("第12周 周三 第8~9节")
        )
        assertEquals(
            "第8-9节",
            extractWeekSectionTag("周三 8-9节 一教201")
        )
        assertEquals("第5周", extractWeekSectionTag("第5周 补课"))
        assertEquals("第10节", extractWeekSectionTag("第10节"))
        assertEquals("", extractWeekSectionTag("2026-09-21 14:45 一教213"))

        val ep = "第3周-周一 第8节 2026-09-21 14:45 一教213"
        assertEquals(
            "数字图像处理A_第3周_第8节_字幕.srt",
            buildLiveExportFilename("数字图像处理A", "课程逐字稿", "字幕", "srt", ep)
        )
        assertEquals(
            "数字图像处理A_第3周_第8节_字幕.vtt",
            buildLiveExportFilename("数字图像处理A", "课程逐字稿", "字幕", "vtt", ep)
        )
        assertEquals(
            "数字图像处理A_第3周_第8节_字幕.txt",
            buildLiveExportFilename("数字图像处理A", "课程逐字稿", "字幕", "txt", ep)
        )
        assertEquals(
            "数字图像处理A_第3周_第8节_课堂笔记.md",
            buildLiveExportFilename("数字图像处理A", "课程逐字稿", "课堂笔记", "md", ep)
        )
        assertEquals(
            "数字图像处理A_第3周_第8节_课堂讲义.md",
            buildLiveExportFilename("数字图像处理A", "课程笔记", "课堂讲义", "md", ep)
        )
        // Deduplicates week & section when title already contains them
        assertEquals(
            "数字图像处理A 第3周 第8节_课堂讲义.md",
            buildLiveExportFilename("数字图像处理A 第3周 第8节", "课程笔记", "课堂讲义", "md", ep)
        )
        // Placeholder title falls back cleanly
        assertEquals(
            "课程逐字稿_第3周_第8节_字幕.srt",
            buildLiveExportFilename("资源管理", "课程逐字稿", "字幕", "srt", ep)
        )
        // Long title truncates stem but preserves extension
        val longTitle = "非常长的课程名称".repeat(15)
        val longName = buildLiveExportFilename(longTitle, "课程笔记", "课堂讲义", "md", ep)
        assertTrue(longName.endsWith(".md"))

        // Export headers include episode metadata
        val cues = listOf(TranscriptCue("1", 0L, 1000L, "同学们好"))
        val txt = SubtitleExporter.exportToTxt(cues, TranscriptMeta(title = "数字图像处理A", episode = ep))
        assertTrue(txt.contains("课节: $ep"))
        val md = SubtitleExporter.exportToMarkdown(cues, TranscriptMeta(title = "数字图像处理A", episode = ep))
        assertTrue(md.contains("**课节**: $ep"))
    }
}

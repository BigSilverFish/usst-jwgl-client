package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.model.MajorChangeType
import cn.edu.usst.jwgl.data.model.RankingDataSource
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.model.RankingMajorChangeClassifier
import cn.edu.usst.jwgl.data.model.RankingMetric
import cn.edu.usst.jwgl.data.model.RankingSnapshot
import cn.edu.usst.jwgl.data.model.StudentRankingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingHistoryParserTest {

    @Test
    fun parseRankingHistoryJson_sortsChronologicallyAndExcludesUnneededFields() {
        val rawJson = """
            {
              "totalResult": 3,
              "items": [
                {
                  "ID": "1-2026-12-2400000001",
                  "TJLX": "1",
                  "TJLXMC": "结果查询",
                  "XNMC": "2026-2027",
                  "XQMC": "2",
                  "CZSJ": "2026-10-12 16:35:21",
                  "JGMC": "光电信息与计算机工程学院",
                  "NJMC": "2024",
                  "ZYH_ID": "1208",
                  "ZYMC": "计算机科学与技术",
                  "BJ": "计算机24120801班",
                  "NJZYRS": 97,
                  "BJRS": "29",
                  "XYRS": 606,
                  "JQJD": 2.93,
                  "JQJD1": "2.93",
                  "JQJDPM": 82,
                  "JQJDPMBFB": "84.54%",
                  "JQJDPMBFB1": 84.54,
                  "BJJQJDPM": "29",
                  "XYJQJDPM": 430,
                  "JQCJ": 80.68,
                  "JQCJ1": "80.68",
                  "PM": 81,
                  "JQPMBFB": "83.51%",
                  "JQPMBFB1": 83.51,
                  "BJJQCJPM": "29",
                  "XYJQCJPM": 426,
                  "PJCJ": 81.72,
                  "PJJD": 3.04
                },
                {
                  "ID": "1-2024-12-2400000001",
                  "TJLX": "1",
                  "TJLXMC": "结果查询",
                  "XNMC": "2024-2025",
                  "XQMC": "2",
                  "CZSJ": "2025-01-25 09:05:35",
                  "JGMC": "基础学院",
                  "NJMC": "2024",
                  "ZYMC": "工科试验班(智能化制造类)",
                  "BJ": "工科智造类24350552班",
                  "NJZYRS": 1587,
                  "BJRS": "30",
                  "JQJD": 3.06,
                  "JQJD1": "3.06",
                  "JQJDPM": 749,
                  "JQJDPMBFB": "47.2%",
                  "JQJDPMBFB1": 47.2,
                  "BJJQJDPM": "15",
                  "JQCJ": 82.3,
                  "JQCJ1": "82.30",
                  "PM": 721,
                  "JQPMBFB": "45.43%",
                  "JQPMBFB1": 45.43,
                  "BJJQCJPM": "14"
                },
                {
                  "ID": "1-2025-3-2400000001",
                  "TJLX": "1",
                  "TJLXMC": "结果查询",
                  "XNMC": "2025-2026",
                  "XQMC": "1",
                  "CZSJ": "2025-07-11 09:28:21",
                  "JGMC": "光电信息与计算机工程学院",
                  "NJMC": "2024",
                  "ZYH_ID": "1208",
                  "ZYMC": "计算机科学与技术",
                  "BJ": "计算机24120801班",
                  "NJZYRS": 98,
                  "BJRS": "41",
                  "XYRS": 616,
                  "JQJD": 3.12,
                  "JQJD1": "3.12",
                  "JQJDPM": 68,
                  "JQJDPMBFB1": 69.39,
                  "BJJQJDPM": "32",
                  "XYJQJDPM": 358,
                  "JQCJ": 82.48,
                  "JQCJ1": "82.48",
                  "PM": 69,
                  "JQPMBFB1": 70.41,
                  "BJJQCJPM": "35",
                  "XYJQCJPM": 361
                }
              ]
            }
        """.trimIndent()

        val report = JwglClient.parseRankingHistoryJson(
            jsonBody = rawJson,
            source = RankingDataSource.OFFICIAL_API,
            fetchedAt = 123456L
        )

        assertEquals(3, report.snapshots.size)
        assertTrue(report.hasWeightedScoreData)
        assertEquals(RankingDataSource.OFFICIAL_API, report.source)

        // Oldest first (for chart & delta)
        val first = report.snapshots[0]
        assertEquals("2025-01-25", first.displayDate)
        assertEquals("25.01", first.shortDateLabel)
        assertEquals("工科试验班(智能化制造类)", first.major)
        assertEquals(0, first.collegeTotal)
        assertEquals(0, first.collegeRank(RankingMetric.GPA))
        assertEquals(0, first.collegeRank(RankingMetric.WEIGHTED_SCORE))
        assertEquals(1587, first.majorTotal)
        assertEquals(749, first.majorRank(RankingMetric.GPA))
        assertEquals(721, first.majorRank(RankingMetric.WEIGHTED_SCORE))

        // Split-major snapshot in the middle
        val second = report.snapshots[1]
        assertEquals("2025-07-11", second.displayDate)
        assertEquals(616, second.collegeTotal)
        assertEquals(358, second.collegeRank(RankingMetric.GPA))
        assertEquals(361, second.collegeRank(RankingMetric.WEIGHTED_SCORE))

        // Latest snapshot at the end
        val latest = report.latestSnapshot!!
        assertEquals("2026-10-12 16:35", latest.displayTime)
        assertEquals("1208", latest.majorCode)
        assertEquals(82, latest.majorRank(RankingMetric.GPA))
        assertEquals(81, latest.majorRank(RankingMetric.WEIGHTED_SCORE))
        assertEquals(84.54, latest.majorPct(RankingMetric.GPA)!!, 0.001)
        assertEquals(83.51, latest.majorPct(RankingMetric.WEIGHTED_SCORE)!!, 0.001)
        assertEquals("2.93", latest.scoreDisplayText(RankingMetric.GPA))
        assertEquals("80.68", latest.scoreDisplayText(RankingMetric.WEIGHTED_SCORE))
        assertEquals(430, latest.collegeRank(RankingMetric.GPA))
        assertEquals(426, latest.collegeRank(RankingMetric.WEIGHTED_SCORE))
        assertEquals(606, latest.collegeTotal)
    }

    @Test
    fun parseRankingHistoryJson_emptyAndDeduplicate() {
        val emptyReport = JwglClient.parseRankingHistoryJson("""{"items":[]}""")
        assertTrue(emptyReport.snapshots.isEmpty())
        assertNull(emptyReport.latestSnapshot)
        assertFalse(emptyReport.hasWeightedScoreData)

        val dupJson = """
            {
              "items": [
                {"ID":"dup-1","TJLX":"1","CZSJ":"2026-10-12 16:35:21","ZYMC":"CS","NJZYRS":100,"JQJDPM":20,"PM":19},
                {"ID":"dup-1","TJLX":"1","CZSJ":"2026-10-12 16:35:21","ZYMC":"CS","NJZYRS":100,"JQJDPM":20,"PM":19}
              ]
            }
        """.trimIndent()
        val deduped = JwglClient.parseRankingHistoryJson(dupJson)
        assertEquals(1, deduped.snapshots.size)
    }

    @Test
    fun fromPdfInfo_buildsSingleFallbackSnapshotWithoutWeightedScore() {
        val pdfInfo = StudentRankingInfo(
            major = "计算机科学与技术",
            grade = "2024",
            rank = 82,
            total = 97,
            percentile = 85
        )
        val report = RankingHistoryReport.fromPdfInfo(pdfInfo, fetchedAt = 1797698580000L)

        assertEquals(RankingDataSource.PDF_FALLBACK, report.source)
        assertEquals(1, report.snapshots.size)
        assertFalse(report.hasWeightedScoreData)
        val snap = report.latestSnapshot!!
        assertEquals(82, snap.majorRank(RankingMetric.GPA))
        assertEquals(97, snap.majorTotal)
        assertEquals(85.0, snap.majorPct(RankingMetric.GPA)!!, 0.001)
        assertEquals(0, snap.collegeRank(RankingMetric.GPA))
    }

    @Test
    fun classifyMajorChange_distinguishesStreamingTransferAndFormatNoise() {
        val freshmanBroad = RankingSnapshot(college = "基础学院", major = "工科试验班(智能化制造类)")
        val cs = RankingSnapshot(college = "光电信息与计算机工程学院", major = "计算机科学与技术")
        val csWithCode = RankingSnapshot(college = "光电信息与计算机工程学院", major = "计算机科学与技术(1208)")
        val se = RankingSnapshot(college = "光电信息与计算机工程学院", major = "软件工程")
        val otherBroad = RankingSnapshot(college = "基础学院", major = "工科试验班(电子信息类)")

        // 无前置快照 -> null
        assertNull(RankingMajorChangeClassifier.classify(null, cs))
        // 仅括号专业代码差异 -> null（不误标）
        assertNull(RankingMajorChangeClassifier.classify(cs, csWithCode))
        // 基础学院/试验班 -> 具体专业 => 分流
        assertEquals(MajorChangeType.STREAMING, RankingMajorChangeClassifier.classify(freshmanBroad, cs))
        // 具体专业 -> 具体专业 => 转专业
        assertEquals(MajorChangeType.TRANSFER, RankingMajorChangeClassifier.classify(cs, se))
        // 大类 -> 大类 => 转专业
        assertEquals(MajorChangeType.TRANSFER, RankingMajorChangeClassifier.classify(freshmanBroad, otherBroad))
    }
}

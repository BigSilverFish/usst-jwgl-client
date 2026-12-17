package cn.edu.usst.jwgl.ui.wakeup

import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.wakeup.CourseBean
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleWeekCardLayoutTest {

    @Test
    fun `two-node card fits five lines when height allows`() {
        // Typical 2-node card: cardHeight=360px, vPad=11px each side, lineHeight=42px -> (360-22)/42 = 8 lines
        val maxLines = ScheduleWeekFragment.computeCardMaxLines(
            cardHeight = 360,
            verticalPadding = 11,
            lineHeightPx = 42
        )
        assertEquals(8, maxLines)
        assertTrue(maxLines >= 5)
    }

    @Test
    fun `very short card enforces minimum of two lines`() {
        val maxLines = ScheduleWeekFragment.computeCardMaxLines(
            cardHeight = 40,
            verticalPadding = 8,
            lineHeightPx = 40
        )
        assertEquals(2, maxLines)
    }

    @Test
    fun `exam session height uses viewport division clamped within bounds`() {
        // viewport=1600, marTop=6, count=3 -> (1600 - 24) / 3 = 525, within [468, 612]
        val normal = ScheduleWeekFragment.computeExamSessionHeightPx(
            viewportHeightPx = 1600,
            itemHeightPx = 168,
            marTopPx = 6,
            minHeightPx = 468,
            maxHeightPx = 612,
            sessionCount = 3
        )
        assertEquals(525, normal)

        // Small viewport clamps to minHeightPx
        val clampedMin = ScheduleWeekFragment.computeExamSessionHeightPx(
            viewportHeightPx = 900,
            itemHeightPx = 168,
            marTopPx = 6,
            minHeightPx = 468,
            maxHeightPx = 612,
            sessionCount = 3
        )
        assertEquals(468, clampedMin)

        // Large tablet viewport clamps to maxHeightPx
        val clampedMax = ScheduleWeekFragment.computeExamSessionHeightPx(
            viewportHeightPx = 2400,
            itemHeightPx = 168,
            marTopPx = 6,
            minHeightPx = 468,
            maxHeightPx = 612,
            sessionCount = 3
        )
        assertEquals(612, clampedMax)
    }

    @Test
    fun `exam session height falls back to three-node formula when viewport unmeasured`() {
        // 168 * 3 + 6 * 2 = 516
        val fallback = ScheduleWeekFragment.computeExamSessionHeightPx(
            viewportHeightPx = 0,
            itemHeightPx = 168,
            marTopPx = 6,
            minHeightPx = 468,
            maxHeightPx = 612,
            sessionCount = 3
        )
        assertEquals(516, fallback)

        // Fallback still respects minHeightPx and maxHeightPx
        val fallbackMin = ScheduleWeekFragment.computeExamSessionHeightPx(
            viewportHeightPx = -10,
            itemHeightPx = 100,
            marTopPx = 6,
            minHeightPx = 468,
            maxHeightPx = 612,
            sessionCount = 3
        )
        assertEquals(468, fallbackMin)
    }

    @Test
    fun `exam color map reuses regular course colors and assigns distinct fallbacks`() {
        val firstPaletteHex = CourseUtils.getColorHex(0)
        val secondPaletteHex = CourseUtils.getColorHex(1)
        val courses = listOf(
            CourseBean(
                courseName = "软件工程",
                classCode = "CS101",
                color = firstPaletteHex
            ),
            CourseBean(
                courseName = "人工智能A",
                classCode = "",
                color = "#FF6F61"
            )
        )
        val exams = listOf(
            ExamItem(courseName = "软件工程(重修)", courseCode = "CS101"),
            ExamItem(courseName = "人工智能A", courseCode = "AI202"),
            ExamItem(courseName = "数字图像处理A", courseCode = "DIP301"),
            ExamItem(courseName = "项目管理与过程改进", courseCode = "PM401")
        )

        val colorMap = ScheduleWeekFragment.buildExamColorMap(exams, courses)

        assertEquals(firstPaletteHex.uppercase(), colorMap["CS101"])
        assertEquals("#FF6F61", colorMap["AI202"])
        // Unmatched exams should get distinct colors and not collide with matched ones
        val dipColor = colorMap["DIP301"]
        val pmColor = colorMap["PM401"]
        assertEquals(secondPaletteHex.uppercase(), dipColor)
        assertNotEquals(dipColor, pmColor)
        assertNotEquals(firstPaletteHex.uppercase(), dipColor)
        assertNotEquals("#FF6F61", dipColor)
        assertNotEquals(firstPaletteHex.uppercase(), pmColor)
        assertNotEquals("#FF6F61", pmColor)
    }

    @Test
    fun `exam card text omits time range and formats fallbacks`() {
        val exam = ExamItem(
            courseName = "软件工程",
            examTime = "2027-01-11 13:00-15:00",
            location = "综合楼D区109",
            seatNumber = "17"
        )
        val formatted = ScheduleWeekFragment.formatExamCardText(exam)
        assertEquals("软件工程\n@综合楼D区109\n座号:17", formatted)
        assertFalse(formatted.contains("13:00-15:00"))

        val pendingWithMethod = ExamItem(
            courseName = "操作系统",
            examTime = "2027-01-12 09:00-11:00",
            location = "",
            seatNumber = "",
            examMethod = "机考"
        )
        assertEquals("操作系统\n@考场待定\n机考", ScheduleWeekFragment.formatExamCardText(pendingWithMethod))

        val pendingDefault = ExamItem(
            courseName = "计算机网络",
            examTime = "2027-01-13 15:30-17:30",
            location = " ",
            seatNumber = " ",
            examMethod = ""
        )
        assertEquals("计算机网络\n@考场待定\n考试", ScheduleWeekFragment.formatExamCardText(pendingDefault))
    }
}

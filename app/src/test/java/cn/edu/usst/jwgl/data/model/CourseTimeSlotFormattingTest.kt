package cn.edu.usst.jwgl.data.model

import cn.edu.usst.jwgl.data.local.GsonSafeNormalizer
import cn.edu.usst.jwgl.data.network.LappClient
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseTimeSlotFormattingTest {

    @Test
    fun testNullAndBlankClassTimeFallbackTo13NodeIn2026_2027_2() {
        val rawNullItem = LappCourseItem(
            bjmc = "(2026-2027-2)-22000220-20",
            kcmc = "高等数学A(2)",
            zj = 1,
            jc = 1,
            jccd = 2,
            classTimeBegin = "null",
            classTimeEnd = "null",
            xn = "2026-2027",
            xq = "2"
        )
        assertEquals("08:00-09:25", rawNullItem.formattedTime)

        val merged = MergedSchoolCourse.fromLappItems(listOf(rawNullItem))
        assertEquals(1, merged.size)
        assertEquals("08:00-09:25", merged[0].slots[0].formattedTime)

        val normalized = GsonSafeNormalizer.normalizeLappCourseItem(rawNullItem)
        assertEquals("", normalized.classTimeBegin)
        assertEquals("", normalized.classTimeEnd)
        assertEquals("08:00-09:25", normalized.formattedTime)
    }

    @Test
    fun testNew13NodeSemesterUsesValidApiTimesAndFallsBackOnBlank() {
        val itemWithApiTimes = LappCourseItem(
            bjmc = "(2026-2027-1)-22000210-10",
            jc = 1,
            jccd = 2,
            classTimeBegin = "08:00:00",
            classTimeEnd = "09:25:00",
            xn = "2026-2027",
            xq = "1"
        )
        assertFalse(itemWithApiTimes.isLegacy12NodeSemester)
        assertEquals("08:00-09:25", itemWithApiTimes.formattedTime)

        val itemEvening = LappCourseItem(
            jc = 11,
            jccd = 3,
            classTimeBegin = "",
            classTimeEnd = "null",
            xn = "2026-2027",
            xq = "2"
        )
        assertEquals("18:00-20:10", itemEvening.formattedTime)
    }

    @Test
    fun testLegacy12NodeSemestersAlignWithOldTimetable() {
        val semesters = listOf(
            "2025-2026" to "2",
            "2025-2026" to "1",
            "2024-2025" to "2"
        )
        for ((xn, xq) in semesters) {
            assertTrue("Expected legacy 12-node for $xn-$xq", CourseUtils.isLegacy12NodeSemester(xn, xq))

            val nullSlot = LappCourseItem(
                jc = 1,
                jccd = 2,
                classTimeBegin = "null",
                classTimeEnd = "null",
                xn = xn,
                xq = xq
            )
            assertEquals("08:00-09:35", nullSlot.formattedTime)

            val mismatched13NodeApiTimes = LappCourseItem(
                jc = 3,
                jccd = 3,
                classTimeBegin = "09:45:00",
                classTimeEnd = "11:55:00",
                xn = xn,
                xq = xq
            )
            assertEquals("09:55-12:20", mismatched13NodeApiTimes.formattedTime)

            val afternoonSlot = LappCourseItem(
                jc = 8,
                jccd = 2,
                classTimeBegin = "",
                classTimeEnd = "",
                xn = xn,
                xq = xq
            )
            assertEquals("15:05-16:40", afternoonSlot.formattedTime)
        }

        // Fallback via bjmc when xn/xq are empty
        val fallbackLegacy = LappCourseItem(
            bjmc = "(2025-2026-2)-22000220-01",
            jc = 6,
            jccd = 2,
            classTimeBegin = "null",
            classTimeEnd = "null",
            xn = "",
            xq = ""
        )
        assertTrue(fallbackLegacy.isLegacy12NodeSemester)
        assertEquals("13:15-14:50", fallbackLegacy.formattedTime)
    }

    @Test
    fun testMergeConsecutiveSlotsWithNullTimesAndLegacyGraduateEvening() {
        val slots = listOf(
            LappCourseItem(
                bjdm = "grad-2025-2",
                bjmc = "14000107-25262-军工路1班",
                kcmc = "高级数值分析",
                zj = 2,
                jc = 10,
                jccd = 1,
                classTimeBegin = "null",
                classTimeEnd = "null",
                jsdd = "综合楼D区105",
                zc = "1,2,3",
                xn = "2025-2026",
                xq = "2"
            ),
            LappCourseItem(
                bjdm = "grad-2025-2",
                bjmc = "14000107-25262-军工路1班",
                kcmc = "高级数值分析",
                zj = 2,
                jc = 11,
                jccd = 1,
                classTimeBegin = "null",
                classTimeEnd = "null",
                jsdd = "综合楼D区105",
                zc = "1,2,3",
                xn = "2025-2026",
                xq = "2"
            ),
            LappCourseItem(
                bjdm = "grad-2025-2",
                bjmc = "14000107-25262-军工路1班",
                kcmc = "高级数值分析",
                zj = 2,
                jc = 12,
                jccd = 1,
                classTimeBegin = "null",
                classTimeEnd = "null",
                jsdd = "综合楼D区105",
                zc = "1,2,3",
                xn = "2025-2026",
                xq = "2"
            )
        )
        val merged = MergedSchoolCourse.fromLappItems(slots)
        assertEquals(1, merged.size)
        assertEquals(1, merged[0].slots.size)
        val mergedSlot = merged[0].slots[0]
        assertEquals("第10-12节", mergedSlot.formattedSections)
        assertEquals("18:00-20:25", mergedSlot.formattedTime)
    }

    @Test
    fun testSectionRangeAndMatchesSectionForLegacyVs13Node() {
        assertEquals(8..9, LappClient.getQuerySectionRange("8-9", isLegacy12Node = true))
        assertEquals(10..12, LappClient.getQuerySectionRange("10-12", isLegacy12Node = true))
        assertEquals(8..10, LappClient.getQuerySectionRange("8-9", isLegacy12Node = false))
        assertEquals(11..13, LappClient.getQuerySectionRange("10-12", isLegacy12Node = false))

        // Section 10 in 2025-2026-2 is evening (10-12), not afternoon (8-9)
        val legacySec10 = LappCourseItem(jc = 10, jccd = 2, xn = "2025-2026", xq = "2")
        assertFalse(LappClient.matchesSection(legacySec10, "8-9"))
        assertTrue(LappClient.matchesSection(legacySec10, "10-12"))

        // Section 10 in 2026-2027-2 is afternoon (8-10), not evening (11-13)
        val newSec10 = LappCourseItem(jc = 10, jccd = 1, xn = "2026-2027", xq = "2")
        assertTrue(LappClient.matchesSection(newSec10, "8-9"))
        assertFalse(LappClient.matchesSection(newSec10, "10-12"))
    }
}

package cn.edu.usst.jwgl.data.model

import cn.edu.usst.jwgl.data.wakeup.NextCourseResolver
import org.junit.Assert.*
import org.junit.Test

class ExamTimingTest {
    private fun exam(range: String) = ExamItem(examTime = "2027-01-18 ($range)")

    @Test fun countdownAndPortalUseSameEndBoundary() {
        val first = exam("09:00 - 10:30")
        val second = exam("13:00至16:00")
        val exams = listOf(second, first)
        val start = first.getExamStartTimeMillis()!!
        val end = start + 90 * 60_000L
        assertEquals("考试进行中", first.getCountdownString(start))
        assertEquals("考试进行中", first.getCountdownString(end - 1))
        assertEquals("已结束", first.getCountdownString(end))
        assertEquals(first, NextCourseResolver.nextExam(exams, end - 1)?.exam)
        assertEquals(second, NextCourseResolver.nextExam(exams, end)?.exam)
        val later = second.getExamStartTimeMillis()!! + 150 * 60_000L
        assertEquals("考试进行中", second.getCountdownString(later))
        assertNull(NextCourseResolver.nextExam(exams, later + 30 * 60_000L))
    }

    @Test fun parseDifferentFormatsAndFallbackOnlyOnInvalidEnd() {
        for (range in listOf("9:00~10:30", "09:00～10:30", "09:00:00–10:30:00")) {
            val item = exam(range)
            val start = item.getExamStartTimeMillis()!!
            assertEquals(start + 90 * 60_000L, item.getExamEndTimeMillis(start))
        }
        for (range in listOf("08:30", "09:00-08:50", "09:00-10:68", "09:00-25:00")) {
            val item = exam(range)
            val start = item.getExamStartTimeMillis()!!
            assertEquals(start + 120 * 60_000L, item.getExamEndTimeMillis(start))
        }
        assertEquals("", ExamItem().getCountdownString(0))
    }
}

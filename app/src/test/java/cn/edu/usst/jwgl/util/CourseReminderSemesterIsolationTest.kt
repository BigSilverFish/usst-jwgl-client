package cn.edu.usst.jwgl.util

import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import cn.edu.usst.jwgl.data.wakeup.TableBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class CourseReminderSemesterIsolationTest {

    private fun cal(dateStr: String): Calendar {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { isLenient = false }
        return Calendar.getInstance().apply {
            time = sdf.parse(dateStr)!!
        }
    }

    @Test
    fun countExactWeek_distinguishesPreSemesterFromWeek1() {
        val startDate = "2027-02-22"
        // Legacy UI helper clamps negative days to Week 1
        assertEquals(1, CourseUtils.countWeek(startDate, cal("2026-12-14")))
        // Exact scheduler helper must return <= 0 before semester starts
        assertEquals(0, CourseUtils.countExactWeek(startDate, cal("2026-12-14")))
        assertEquals(0, CourseUtils.countExactWeek(startDate, cal("2027-02-21")))
        assertEquals(1, CourseUtils.countExactWeek(startDate, cal("2027-02-22")))
        assertEquals(1, CourseUtils.countExactWeek(startDate, cal("2027-02-28")))
        assertEquals(2, CourseUtils.countExactWeek(startDate, cal("2027-03-01")))
        assertEquals(-1, CourseUtils.countExactWeek("", cal("2026-12-14")))
        assertEquals(-1, CourseUtils.countExactWeek("invalid-date", cal("2026-12-14")))
    }

    @Test
    fun findOngoingTableForDate_ignoresNextSemesterEvenWhenMarkedDefault() {
        val currentSemTable = TableBean(
            id = 1,
            tableName = "2026-2027学年 第1学期",
            startDate = "2026-09-07",
            maxWeek = 20,
            type = 0 // UI switched away from current semester
        )
        val nextSemTable = TableBean(
            id = 2,
            tableName = "2026-2027学年 第2学期",
            startDate = "2027-02-22",
            maxWeek = 20,
            type = 1 // User previewing next semester in UI
        )
        val tables = listOf(currentSemTable, nextSemTable)

        val dec14Target = CourseUtils.findOngoingTableForDate(tables, cal("2026-12-14"))
        assertNotNull(dec14Target)
        assertEquals(1, dec14Target!!.table.id)
        assertEquals(15, dec14Target.week)
    }

    @Test
    fun findOngoingTableForDate_returnsNullDuringVacationAndSwitchesOnStartDate() {
        val sem1 = TableBean(
            id = 1,
            tableName = "2026-2027学年 第1学期",
            startDate = "2026-09-07",
            maxWeek = 20,
            type = 0
        )
        val sem2 = TableBean(
            id = 2,
            tableName = "2026-2027学年 第2学期",
            startDate = "2027-02-22",
            maxWeek = 20,
            type = 1
        )
        val tables = listOf(sem1, sem2)

        // Winter vacation: 2027-02-05 and 2027-02-21 must not schedule next semester Week 1
        assertNull(CourseUtils.findOngoingTableForDate(tables, cal("2027-02-05")))
        assertNull(CourseUtils.findOngoingTableForDate(tables, cal("2027-02-21")))

        // Crossing into next semester inside rolling window on 2027-02-22
        val openingDay = CourseUtils.findOngoingTableForDate(tables, cal("2027-02-22"))
        assertNotNull(openingDay)
        assertEquals(2, openingDay!!.table.id)
        assertEquals(1, openingDay.week)
    }

    @Test
    fun findOngoingTableForDate_defendsAgainstCorruptedNextSemesterStartDate() {
        val sem1 = TableBean(
            id = 1,
            tableName = "2026-2027学年 第1学期",
            startDate = "2026-09-07",
            maxWeek = 20,
            type = 0
        )
        val corruptedNextSem = TableBean(
            id = 2,
            tableName = "2026-2027学年 第2学期",
            startDate = "2026-09-07", // Corrupted startDate inherited from current semester
            maxWeek = 20,
            type = 1
        )
        val tables = listOf(sem1, corruptedNextSem)

        val target = CourseUtils.findOngoingTableForDate(tables, cal("2026-12-14"))
        assertNotNull(target)
        assertEquals(1, target!!.table.id)
        assertEquals(15, target.week)
    }

    @Test
    fun findOngoingTableForDate_respectsCustomDefaultTableInSameOngoingPeriod() {
        val officialTable = TableBean(
            id = 1,
            tableName = "2026-2027学年 第1学期",
            startDate = "2026-09-07",
            maxWeek = 20,
            type = 0
        )
        val customTable = TableBean(
            id = 3,
            tableName = "自定义实验课表",
            startDate = "2026-09-07",
            maxWeek = 20,
            type = 1
        )
        val tables = listOf(officialTable, customTable)

        val target = CourseUtils.findOngoingTableForDate(tables, cal("2026-12-14"))
        assertNotNull(target)
        assertEquals(3, target!!.table.id)
        assertEquals(15, target.week)
    }
}

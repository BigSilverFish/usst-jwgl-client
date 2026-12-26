package cn.edu.usst.jwgl.util

import cn.edu.usst.jwgl.data.model.SandboxSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SelectionScheduleFormatterTest {

    @Test
    fun `real screenshot multi-day schedule strips br and folds to Mon-Fri`() {
        val raw = "星期一第1-4,6-9节{20周}<br/>星期二第1-4,6-9节{20周}<br/>星期三第1-4,6-9节{20周}<br/>星期四第1-4,6-9节{20周}<br/>星期五第1-4,6-9节{20周}"

        val sanitized = SelectionScheduleFormatter.sanitizeScheduleTime(raw)
        assertFalse(sanitized.contains("<br", ignoreCase = true))
        val parsedSlots = SandboxSlot.parseFromSelectionSchedule(sanitized)
        assertEquals(10, parsedSlots.size) // 5 days * 2 ranges (1-4, 6-9)
        assertEquals(listOf(1, 2, 3, 4, 5), parsedSlots.map { it.zj }.distinct().sorted())

        val display = SelectionScheduleFormatter.formatScheduleForDisplay(raw)
        assertEquals("周一~周五 第1-4,6-9节{20周}", display)
    }

    @Test
    fun `non-consecutive identical days fold with slashes`() {
        val raw = "星期一第1-2节{1-16周}<br/>星期三第1-2节{1-16周}<br/>星期五第1-2节{1-16周}"
        assertEquals("周一/三/五 第1-2节{1-16周}", SelectionScheduleFormatter.formatScheduleForDisplay(raw))
    }

    @Test
    fun `different schedules stay separated without br tags`() {
        val raw = "星期一第1-2节{1-16周}<BR />星期三第3-4节{1-16周}"
        assertEquals(
            "星期一第1-2节{1-16周}；星期三第3-4节{1-16周}",
            SelectionScheduleFormatter.formatScheduleForDisplay(raw)
        )
    }

    @Test
    fun `location sanitizes losslessly and deduplicates for display`() {
        val identical = "四教301<br/>四教301<br/>四教301"
        assertEquals("四教301", SelectionScheduleFormatter.sanitizeLocation(identical))
        assertEquals("四教301", SelectionScheduleFormatter.formatLocationForDisplay(identical))

        val mixed = "一教101<br/>一教101<br/>实验楼202"
        assertEquals("一教101; 一教101; 实验楼202", SelectionScheduleFormatter.sanitizeLocation(mixed))
        assertEquals("一教101 / 实验楼202", SelectionScheduleFormatter.formatLocationForDisplay(mixed))
    }

    @Test
    fun `nbsp and empty values are cleaned safely`() {
        assertEquals(
            "星期一第1-2节{1-8周}",
            SelectionScheduleFormatter.sanitizeScheduleTime("  星期一第1-2节{1-8周}&nbsp;<br/>  ")
        )
        assertEquals("时段待定", SelectionScheduleFormatter.formatScheduleForDisplay("<br/>&nbsp;"))
        assertEquals("待定", SelectionScheduleFormatter.formatLocationForDisplay("<br/>"))
    }
}

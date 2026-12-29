package cn.edu.usst.jwgl.ui.wakeup

import cn.edu.usst.jwgl.data.wakeup.TimeDetailBean
import cn.edu.usst.jwgl.util.ExamHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarTimeIndicatorResolverTest {

    private val sampleTimes = listOf(
        TimeDetailBean(1, "08:00", "08:40"),
        TimeDetailBean(2, "08:45", "09:25"),
        TimeDetailBean(3, "09:45", "10:25"),
        TimeDetailBean(4, "10:30", "11:10"),
        TimeDetailBean(5, "11:15", "11:55"),
        TimeDetailBean(6, "13:00", "13:40"),
        TimeDetailBean(7, "13:45", "14:25")
    )

    @Test
    fun `parseMinutes validates strict HH-mm bounds`() {
        assertEquals(8 * 60, SidebarTimeIndicatorResolver.parseMinutes("08:00"))
        assertEquals(16 * 60 + 20, SidebarTimeIndicatorResolver.parseMinutes(" 16:20 "))
        assertEquals(0, SidebarTimeIndicatorResolver.parseMinutes("00:00"))
        assertEquals(23 * 60 + 59, SidebarTimeIndicatorResolver.parseMinutes("23:59"))
        assertNull(SidebarTimeIndicatorResolver.parseMinutes("24:00"))
        assertNull(SidebarTimeIndicatorResolver.parseMinutes("12:60"))
        assertNull(SidebarTimeIndicatorResolver.parseMinutes("bad"))
        assertNull(SidebarTimeIndicatorResolver.parseMinutes(""))
    }

    @Test
    fun `resolve returns Hidden before first slot and after last slot`() {
        val slots = SidebarTimeIndicatorResolver.buildRegularSlots(sampleTimes, sampleTimes.size)
        assertEquals(SidebarTimeState.Hidden, SidebarTimeIndicatorResolver.resolve(slots, 7 * 60 + 59))
        assertEquals(SidebarTimeState.Hidden, SidebarTimeIndicatorResolver.resolve(slots, 14 * 60 + 26))
        assertEquals(SidebarTimeState.Hidden, SidebarTimeIndicatorResolver.resolve(emptyList(), 9 * 60))
    }

    @Test
    fun `resolve returns InSlot on slot boundaries and middle`() {
        val slots = SidebarTimeIndicatorResolver.buildRegularSlots(sampleTimes, sampleTimes.size)
        assertEquals(SidebarTimeState.InSlot(0), SidebarTimeIndicatorResolver.resolve(slots, 8 * 60))
        assertEquals(SidebarTimeState.InSlot(0), SidebarTimeIndicatorResolver.resolve(slots, 8 * 60 + 40))
        assertEquals(SidebarTimeState.InSlot(5), SidebarTimeIndicatorResolver.resolve(slots, 13 * 60 + 25))
        assertEquals(SidebarTimeState.InSlot(6), SidebarTimeIndicatorResolver.resolve(slots, 14 * 60 + 25))
    }

    @Test
    fun `resolve returns InBreak with formatted HH-mm label and seam fraction`() {
        val slots = SidebarTimeIndicatorResolver.buildRegularSlots(sampleTimes, sampleTimes.size)
        val noonState = SidebarTimeIndicatorResolver.resolve(slots, 12 * 60 + 25)
        assertTrue(noonState is SidebarTimeState.InBreak)
        noonState as SidebarTimeState.InBreak
        assertEquals(4, noonState.afterSlotIndex)
        assertEquals("12:25", noonState.timeLabel)
        assertEquals(30f / 65f, noonState.seamFraction, 0.001f)

        val shortBreak = SidebarTimeIndicatorResolver.resolve(slots, 9 * 60 + 35) as SidebarTimeState.InBreak
        assertEquals(1, shortBreak.afterSlotIndex)
        assertEquals("09:35", shortBreak.timeLabel)
        assertEquals(0.5f, shortBreak.seamFraction, 0.001f)
    }

    @Test
    fun `buildExamSlots maps ExamHelper sessions cleanly`() {
        val examSlots = SidebarTimeIndicatorResolver.buildExamSlots(ExamHelper.SESSIONS)
        assertEquals(3, examSlots.size)
        assertEquals(SidebarTimeState.InSlot(0), SidebarTimeIndicatorResolver.resolve(examSlots, 9 * 60 + 30))
        assertEquals(
            SidebarTimeState.InBreak(afterSlotIndex = 0, seamFraction = 0.5f, timeLabel = "12:00"),
            SidebarTimeIndicatorResolver.resolve(examSlots, 12 * 60)
        )
        assertEquals(SidebarTimeState.InSlot(2), SidebarTimeIndicatorResolver.resolve(examSlots, 16 * 60))
    }

    @Test
    fun `computeBreakCenterYPx lands precisely on seam between slots`() {
        // slotHeight=100, marTop=6 -> slot 4 spans [506..606] (Wait: 4 * 106 + 6 = 430, bottom = 530)
        val yStart = SidebarTimeIndicatorResolver.computeBreakCenterYPx(
            afterSlotIndex = 4,
            seamFraction = 0f,
            slotHeightPx = 100,
            marTopPx = 6
        )
        val yMid = SidebarTimeIndicatorResolver.computeBreakCenterYPx(
            afterSlotIndex = 4,
            seamFraction = 0.5f,
            slotHeightPx = 100,
            marTopPx = 6
        )
        val yEnd = SidebarTimeIndicatorResolver.computeBreakCenterYPx(
            afterSlotIndex = 4,
            seamFraction = 1f,
            slotHeightPx = 100,
            marTopPx = 6
        )
        assertEquals(530, yStart)
        assertEquals(533, yMid)
        assertEquals(536, yEnd)
    }
}

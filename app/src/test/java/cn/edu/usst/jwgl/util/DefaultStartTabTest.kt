package cn.edu.usst.jwgl.util

import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultStartTabTest {

    @Test
    fun `resolveEffectiveStartTab respects bottom bar mode and guest mode`() {
        assertEquals(
            TimetableSettingHelper.START_TAB_MORE,
            TimetableSettingHelper.resolveEffectiveStartTab(
                savedTabCode = TimetableSettingHelper.START_TAB_MORE,
                isPhoneBottomBarMode = true,
                isGuestMode = false
            )
        )
        assertEquals(
            TimetableSettingHelper.START_TAB_TIMETABLE,
            TimetableSettingHelper.resolveEffectiveStartTab(
                savedTabCode = TimetableSettingHelper.START_TAB_MORE,
                isPhoneBottomBarMode = false,
                isGuestMode = false
            )
        )
        assertEquals(
            TimetableSettingHelper.START_TAB_TIMETABLE,
            TimetableSettingHelper.resolveEffectiveStartTab(
                savedTabCode = TimetableSettingHelper.START_TAB_GRADES,
                isPhoneBottomBarMode = true,
                isGuestMode = true
            )
        )
        assertEquals(
            TimetableSettingHelper.START_TAB_TRONCLASS,
            TimetableSettingHelper.resolveEffectiveStartTab(
                savedTabCode = TimetableSettingHelper.START_TAB_TRONCLASS,
                isPhoneBottomBarMode = false,
                isGuestMode = false
            )
        )
        assertEquals(
            TimetableSettingHelper.START_TAB_TIMETABLE,
            TimetableSettingHelper.resolveEffectiveStartTab(
                savedTabCode = 999,
                isPhoneBottomBarMode = true,
                isGuestMode = false
            )
        )
    }

    @Test
    fun `getStartTabLabel returns expected Chinese copy`() {
        assertEquals("课程表", TimetableSettingHelper.getStartTabLabel(TimetableSettingHelper.START_TAB_TIMETABLE))
        assertEquals("成绩查询", TimetableSettingHelper.getStartTabLabel(TimetableSettingHelper.START_TAB_GRADES))
        assertEquals("课程门户", TimetableSettingHelper.getStartTabLabel(TimetableSettingHelper.START_TAB_TRONCLASS))
        assertEquals("更多功能", TimetableSettingHelper.getStartTabLabel(TimetableSettingHelper.START_TAB_MORE))
        assertEquals("个人设置", TimetableSettingHelper.getStartTabLabel(TimetableSettingHelper.START_TAB_PROFILE))
        assertEquals("课程表", TimetableSettingHelper.getStartTabLabel(-1))
    }
}

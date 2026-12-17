package cn.edu.usst.jwgl.widget

import cn.edu.usst.jwgl.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WidgetFeedItemBinderTest {

    @Test
    fun `todo remaining countdown style uses high-contrast colors in dark and light mode`() {
        val urgentDark = WidgetFeedItemBinder.resolveTodoRemainingStyle(urgent = true, isDark = true)
        val urgentLight = WidgetFeedItemBinder.resolveTodoRemainingStyle(urgent = true, isDark = false)
        assertEquals(R.drawable.bg_widget_urgent_badge_dark, urgentDark.bgResId)
        assertEquals(0xFFFECACA.toInt(), urgentDark.textColor)
        assertEquals(R.drawable.bg_widget_urgent_badge_light, urgentLight.bgResId)
        assertEquals(0xFFB91C1C.toInt(), urgentLight.textColor)
        assertNotEquals(urgentDark.bgResId, urgentLight.bgResId)

        val normalDark = WidgetFeedItemBinder.resolveTodoRemainingStyle(urgent = false, isDark = true)
        val normalLight = WidgetFeedItemBinder.resolveTodoRemainingStyle(urgent = false, isDark = false)
        assertEquals(R.drawable.bg_widget_pill_accent_dark, normalDark.bgResId)
        assertEquals(0xFFFFDAD8.toInt(), normalDark.textColor)
        assertEquals(R.drawable.bg_widget_pill_accent_light, normalLight.bgResId)
        assertEquals(0xFF8C1D27.toInt(), normalLight.textColor)
        assertNotEquals(normalDark.bgResId, normalLight.bgResId)
    }

    @Test
    fun `tab pill style contrasts cleanly in both dark and light mode`() {
        val selectedDark = WidgetFeedItemBinder.resolveTabPillStyle(selected = true, isDark = true)
        val unselectedDark = WidgetFeedItemBinder.resolveTabPillStyle(selected = false, isDark = true)
        assertEquals(R.drawable.bg_widget_tab_selected_dark, selectedDark.bgResId)
        assertEquals(0xFF561D22.toInt(), selectedDark.textColor)
        assertEquals(R.drawable.bg_widget_badge_dark, unselectedDark.bgResId)
        assertEquals(0xFFFFB4AB.toInt(), unselectedDark.textColor)

        val selectedLight = WidgetFeedItemBinder.resolveTabPillStyle(selected = true, isDark = false)
        val unselectedLight = WidgetFeedItemBinder.resolveTabPillStyle(selected = false, isDark = false)
        assertEquals(R.drawable.bg_widget_tab_selected_light, selectedLight.bgResId)
        assertEquals(0xFFFFFFFF.toInt(), selectedLight.textColor)
        assertEquals(R.drawable.bg_widget_badge_light, unselectedLight.bgResId)
        assertEquals(0xFF8C1D27.toInt(), unselectedLight.textColor)
    }

    @Test
    fun `accent pill and badge styles pair light and dark drawables properly`() {
        val accentDark = WidgetFeedItemBinder.resolveAccentPillStyle(isDark = true)
        val accentLight = WidgetFeedItemBinder.resolveAccentPillStyle(isDark = false)
        assertEquals(R.drawable.bg_widget_pill_accent_dark, accentDark.bgResId)
        assertEquals(0xFFFFDAD8.toInt(), accentDark.textColor)
        assertEquals(R.drawable.bg_widget_pill_accent_light, accentLight.bgResId)
        assertEquals(0xFF8C1D27.toInt(), accentLight.textColor)

        val badgeDark = WidgetFeedItemBinder.resolveBadgeStyle(isDark = true)
        val badgeLight = WidgetFeedItemBinder.resolveBadgeStyle(isDark = false)
        assertEquals(R.drawable.bg_widget_badge_dark, badgeDark.bgResId)
        assertEquals(0xFFFFB4AB.toInt(), badgeDark.textColor)
        assertEquals(R.drawable.bg_widget_badge_light, badgeLight.bgResId)
        assertEquals(0xFF8C1D27.toInt(), badgeLight.textColor)
    }
}

package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.ui.FontScaleConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class FontScaleConfigTest {

    @Test
    fun `clamped mode limits extreme system scales`() {
        assertEquals(0.85f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, 0.70f), 0.001f)
        assertEquals(1.00f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, 1.00f), 0.001f)
        assertEquals(1.15f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, 1.15f), 0.001f)
        assertEquals(1.20f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, 1.35f), 0.001f)
        assertEquals(1.20f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, 2.00f), 0.001f)
        assertEquals(1.00f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, 0.0f), 0.001f)
        assertEquals(1.00f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_CLAMPED, Float.NaN), 0.001f)
    }

    @Test
    fun `standard mode locks to 1_0f`() {
        assertEquals(1.0f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_STANDARD, 0.8f), 0.001f)
        assertEquals(1.0f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_STANDARD, 1.5f), 0.001f)
        assertEquals(1.0f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_STANDARD, 2.0f), 0.001f)
    }

    @Test
    fun `system mode follows system scale with safe lower bound`() {
        assertEquals(0.5f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_SYSTEM, 0.3f), 0.001f)
        assertEquals(1.5f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_SYSTEM, 1.5f), 0.001f)
        assertEquals(2.0f, FontScaleConfig.resolveTargetFontScale(FontScaleConfig.MODE_SYSTEM, 2.0f), 0.001f)
    }

    @Test
    fun `unknown mode falls back to clamped`() {
        assertEquals(1.20f, FontScaleConfig.resolveTargetFontScale(99, 1.8f), 0.001f)
    }

    @Test
    fun `mode labels match expected Chinese copy`() {
        assertEquals("均衡缩放", FontScaleConfig.getModeLabel(FontScaleConfig.MODE_CLAMPED))
        assertEquals("标准固定", FontScaleConfig.getModeLabel(FontScaleConfig.MODE_STANDARD))
        assertEquals("跟随系统", FontScaleConfig.getModeLabel(FontScaleConfig.MODE_SYSTEM))
        assertEquals("均衡缩放", FontScaleConfig.getModeLabel(-1))
    }
}

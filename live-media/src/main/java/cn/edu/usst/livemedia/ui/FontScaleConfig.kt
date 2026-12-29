package cn.edu.usst.livemedia.ui

import android.content.Context
import android.content.res.Configuration
import kotlin.math.abs

/**
 * 统一管理应用内界面字体缩放策略，避免系统超大字号（如 1.35x–2.0x）破坏高密度布局。
 * 仅修改 Configuration.fontScale，不触碰 uiMode，确保与 AppCompatDelegate 深浅色切换兼容。
 */
object FontScaleConfig {
    private const val PREF_NAME = "usst_display_pref"
    private const val KEY_FONT_SCALE_MODE = "font_scale_mode"

    /** 默认模式：响应系统字体缩放，但限制在 [0.85f, 1.20f] 区间 */
    const val MODE_CLAMPED = 0

    /** 标准固定：锁定为 1.0f，不随系统字体放大或缩小 */
    const val MODE_STANDARD = 1

    /** 完整跟随系统：不封顶（仅保底 >= 0.5f） */
    const val MODE_SYSTEM = 2

    const val MIN_CLAMPED_SCALE = 0.85f
    const val MAX_CLAMPED_SCALE = 1.20f

    fun resolveTargetFontScale(mode: Int, systemFontScale: Float): Float {
        val safeSystemScale = if (systemFontScale.isFinite() && systemFontScale > 0f) {
            systemFontScale
        } else {
            1.0f
        }
        return when (mode) {
            MODE_STANDARD -> 1.0f
            MODE_SYSTEM -> safeSystemScale.coerceAtLeast(0.5f)
            else -> safeSystemScale.coerceIn(MIN_CLAMPED_SCALE, MAX_CLAMPED_SCALE)
        }
    }

    fun getMode(context: Context): Int {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getInt(KEY_FONT_SCALE_MODE, MODE_CLAMPED)
        return when (raw) {
            MODE_STANDARD, MODE_SYSTEM -> raw
            else -> MODE_CLAMPED
        }
    }

    fun setMode(context: Context, mode: Int) {
        val normalized = when (mode) {
            MODE_STANDARD, MODE_SYSTEM -> mode
            else -> MODE_CLAMPED
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_FONT_SCALE_MODE, normalized)
            .apply()
    }

    fun getModeLabel(mode: Int): String {
        return when (mode) {
            MODE_STANDARD -> "标准固定"
            MODE_SYSTEM -> "跟随系统"
            else -> "均衡缩放"
        }
    }

    fun wrapContext(base: Context): Context {
        val currentScale = base.resources.configuration.fontScale
        val targetScale = resolveTargetFontScale(getMode(base), currentScale)
        if (abs(targetScale - currentScale) < 0.001f) {
            return base
        }
        val overrideConfig = Configuration(base.resources.configuration).apply {
            fontScale = targetScale
        }
        return base.createConfigurationContext(overrideConfig)
    }
}

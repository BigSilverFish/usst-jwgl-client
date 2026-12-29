package cn.edu.usst.jwgl.ui.tronclass

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.LearningPlatform

/**
 * 学习平台轻量微徽标统一渲染器 (自适应浅色与深色模式)
 */
object LearningPlatformBadgeHelper {

    /**
     * 绑定平台微徽标
     * @param badgeView 目标微徽标 TextView
     * @param platform 平台来源枚举 (TRONCLASS / CHAOXING)
     * @param isMultiPlatformMode 是否处于双轨聚合模式。
     *        若为 false (单平台流)，badgeView 自动 View.GONE，布局完全回退为原畅课纯净态；
     *        若为 true (双轨融合流)，badgeView 显现，呈现对应平台色彩。
     */
    fun applyBadge(
        badgeView: TextView?,
        platform: LearningPlatform?,
        isMultiPlatformMode: Boolean = true
    ) {
        if (badgeView == null) return
        if (!isMultiPlatformMode || platform == null) {
            badgeView.visibility = View.GONE
            return
        }

        badgeView.visibility = View.VISIBLE
        badgeView.text = platform.shortName // "畅课" 或 "学习通"

        val context = badgeView.context
        val isDarkMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        // 浅色 / 深色主题精调微徽标配色
        val (bgColor, textColor) = if (isDarkMode) {
            when (platform) {
                LearningPlatform.TRONCLASS -> Color.parseColor("#134E4A") to Color.parseColor("#5EEAD4") // 深色 Teal 900 / Teal 300
                LearningPlatform.CHAOXING -> Color.parseColor("#7C2D12") to Color.parseColor("#FDBA74")  // 深色 Orange 900 / Orange 300
                LearningPlatform.DUAL -> Color.parseColor("#4C1D95") to Color.parseColor("#DDD6FE")      // 深色 Purple 900 / Purple 200
            }
        } else {
            platform.getBadgeBgColor() to platform.getBadgeTextColor() // 浅色 Teal 50/700, Orange 100/700
        }

        val density = context.resources.displayMetrics.density
        val bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 4f * density // 4dp 微圆角
            setColor(bgColor)
        }

        badgeView.background = bgDrawable
        badgeView.setTextColor(textColor)
    }

    /**
     * 绑定平台双胶囊微徽标（单平台仅显示对应一枚，双平台融合并排显示「畅课」+「学习通」两枚）
     */
    fun applyPlatformPills(
        tcBadge: TextView?,
        cxBadge: TextView?,
        platform: LearningPlatform?,
        isMultiPlatformMode: Boolean = true
    ) {
        if (!isMultiPlatformMode || platform == null) {
            tcBadge?.visibility = View.GONE
            cxBadge?.visibility = View.GONE
            return
        }

        val showTc = platform == LearningPlatform.TRONCLASS || platform == LearningPlatform.DUAL
        val showCx = platform == LearningPlatform.CHAOXING || platform == LearningPlatform.DUAL

        if (tcBadge != null) {
            if (showTc) {
                styleSinglePill(tcBadge, LearningPlatform.TRONCLASS)
            } else {
                tcBadge.visibility = View.GONE
            }
        }
        if (cxBadge != null) {
            if (showCx) {
                styleSinglePill(cxBadge, LearningPlatform.CHAOXING)
            } else {
                cxBadge.visibility = View.GONE
            }
        }
    }

    private fun styleSinglePill(badgeView: TextView, platform: LearningPlatform) {
        val context = badgeView.context
        val isDarkMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val (bgColor, textColor) = if (isDarkMode) {
            when (platform) {
                LearningPlatform.TRONCLASS -> Color.parseColor("#134E4A") to Color.parseColor("#5EEAD4")
                LearningPlatform.CHAOXING -> Color.parseColor("#7C2D12") to Color.parseColor("#FDBA74")
                LearningPlatform.DUAL -> Color.parseColor("#4C1D95") to Color.parseColor("#DDD6FE")
            }
        } else {
            platform.getBadgeBgColor() to platform.getBadgeTextColor()
        }
        val density = context.resources.displayMetrics.density
        badgeView.visibility = View.VISIBLE
        badgeView.text = platform.shortName
        badgeView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 5f * density
            setColor(bgColor)
        }
        badgeView.setTextColor(textColor)
    }

    /**
     * 绑定卡片左侧平台细色条（双平台显示青绿→橙垂直渐变）
     */
    fun applyLeftAccentBar(
        barView: View?,
        platform: LearningPlatform?,
        isMultiPlatformMode: Boolean = true,
        showInSinglePlatform: Boolean = false
    ) {
        if (barView == null) return
        if (platform == null || (!isMultiPlatformMode && !showInSinglePlatform)) {
            barView.visibility = View.GONE
            return
        }

        val context = barView.context
        val isDarkMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val density = context.resources.displayMetrics.density
        val r = 4f * density
        val radii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)

        val tcBar = Color.parseColor(if (isDarkMode) "#2DD4BF" else "#0D9488")
        val cxBar = Color.parseColor(if (isDarkMode) "#FB923C" else "#EA580C")

        val drawable = if (!isMultiPlatformMode) {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = radii
                setColor(ContextCompat.getColor(context, R.color.primary))
            }
        } else {
            when (platform) {
                LearningPlatform.TRONCLASS -> GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadii = radii
                    setColor(tcBar)
                }
                LearningPlatform.CHAOXING -> GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadii = radii
                    setColor(cxBar)
                }
                LearningPlatform.DUAL -> GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(tcBar, cxBar)
                ).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadii = radii
                }
            }
        }

        barView.visibility = View.VISIBLE
        barView.background = drawable
    }
}

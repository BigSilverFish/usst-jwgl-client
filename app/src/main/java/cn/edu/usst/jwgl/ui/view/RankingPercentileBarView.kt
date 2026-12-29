package cn.edu.usst.jwgl.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import cn.edu.usst.jwgl.R

/**
 * 排位百分比进度条 + 保研参考线竖向刻度（原生 Canvas）：
 * - 建议高度 14dp，中间绘制 8dp 圆角轨道，2dp 竖线刻度上下各伸出 2dp 不被裁剪
 * - showRefZone = true 时额外在 [0%, refPct%] 区间铺一层淡绿色参考带（用于「保研参考」对标卡）
 */
class RankingPercentileBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var currentPct: Double? = null
    private var refPct: Double? = null
    private var showRefZone: Boolean = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_container)
        style = Paint.Style.FILL
    }

    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ranking_postgrad_zone)
        style = Paint.Style.FILL
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.primary)
        style = Paint.Style.FILL
    }

    private val tickHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_variant)
        style = Paint.Style.FILL
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ranking_postgrad_green)
        style = Paint.Style.FILL
    }

    private val trackRect = RectF()
    private val drawRect = RectF()
    private val clipPath = Path()

    fun setValues(
        currentPct: Double?,
        refPct: Double?,
        showRefZone: Boolean = false,
        haloColorRes: Int = R.color.surface_variant
    ) {
        this.currentPct = currentPct?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
        this.refPct = refPct?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
        this.showRefZone = showRefZone
        tickHaloPaint.color = ContextCompat.getColor(context, haloColorRes)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val trackH = dp(8f).coerceAtMost(h)
        val top = (h - trackH) / 2f
        val bottom = top + trackH
        val radius = trackH / 2f

        trackRect.set(0f, top, w, bottom)
        clipPath.reset()
        clipPath.addRoundRect(trackRect, radius, radius, Path.Direction.CW)

        // 1. Track + optional green zone + current fill clipped cleanly to rounded track
        val saveCount = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(trackRect, trackPaint)

        val ref = refPct
        if (showRefZone && ref != null && ref > 0.0) {
            val zoneRight = (w * (ref / 100.0)).toFloat().coerceIn(0f, w)
            drawRect.set(0f, top, zoneRight, bottom)
            canvas.drawRect(drawRect, zonePaint)
        }

        val cur = currentPct
        if (cur != null && cur > 0.0) {
            val fillRight = (w * (cur / 100.0)).toFloat().coerceIn(dp(4f).coerceAtMost(w), w)
            drawRect.set(0f, top, fillRight, bottom)
            canvas.drawRoundRect(drawRect, radius, radius, fillPaint)
        }
        canvas.restoreToCount(saveCount)

        // 2. Crisp vertical tick extending slightly above/below track with halo for legibility over fill
        if (ref != null && ref > 0.0) {
            val tickW = dp(2f)
            val haloPad = dp(1.25f)
            val cx = (w * (ref / 100.0)).toFloat().coerceIn(tickW, (w - tickW).coerceAtLeast(tickW))
            val tickTop = (top - dp(2.5f)).coerceAtLeast(0f)
            val tickBottom = (bottom + dp(2.5f)).coerceAtMost(h)

            drawRect.set(cx - tickW / 2f - haloPad, tickTop, cx + tickW / 2f + haloPad, tickBottom)
            canvas.drawRoundRect(drawRect, dp(2f), dp(2f), tickHaloPaint)

            drawRect.set(cx - tickW / 2f, tickTop + dp(0.3f), cx + tickW / 2f, tickBottom - dp(0.3f))
            canvas.drawRoundRect(drawRect, dp(1f), dp(1f), tickPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

package cn.edu.usst.jwgl.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.MajorChangeType
import cn.edu.usst.jwgl.data.model.RankingMajorChangeClassifier
import cn.edu.usst.jwgl.data.model.RankingMetric
import cn.edu.usst.jwgl.data.model.RankingSnapshot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 历年成绩排名趋势原生 Canvas 折线图
 * - 排位% 模式：纵轴倒置（百分比越小越靠上，代表排名越前），避免大类分流人数骤变压扁曲线
 * - 数值模式：纵轴正序（GPA / 加权平均分越高越靠上）
 * - 支持触摸点选节点联动外部卡片，并在专业变更处自动绘制「分流」虚线标注
 */
class RankingTrendChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class ChartMode { PERCENTILE, VALUE }

    private var snapshots: List<RankingSnapshot> = emptyList()
    private var metric: RankingMetric = RankingMetric.GPA
    private var chartMode: ChartMode = ChartMode.PERCENTILE
    private var selectedIndex: Int = -1
    private var onPointSelectedListener: ((Int) -> Unit)? = null

    private data class PlotPoint(
        val index: Int,
        val x: Float,
        val y: Float,
        val value: Double,
        val snapshot: RankingSnapshot
    )

    private var plotPoints: List<PlotPoint> = emptyList()

    private val primaryColor = ContextCompat.getColor(context, R.color.primary)
    private val surfaceColor = ContextCompat.getColor(context, R.color.surface)
    private val textPrimaryColor = ContextCompat.getColor(context, R.color.text_primary)
    private val textTertiaryColor = ContextCompat.getColor(context, R.color.text_tertiary)
    private val gridColor = ContextCompat.getColor(context, R.color.border)
    private val splitColor = ContextCompat.getColor(context, R.color.grade_orange_text)
    private val transferColor = ContextCompat.getColor(context, R.color.grade_blue_text)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gridColor
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(3.5f), dp(3.5f)), 0f)
    }

    private val splitLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(splitColor, 175)
        strokeWidth = dp(1.1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(2.5f)), 0f)
    }

    private val splitLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = splitColor
        textSize = chartSp(11f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryColor
        strokeWidth = dp(2.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(primaryColor, 46)
        style = Paint.Style.FILL
    }

    private val nodeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val nodeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryColor
        strokeWidth = dp(2.1f)
        style = Paint.Style.STROKE
    }

    private val yAxisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textTertiaryColor
        textSize = chartSp(11f)
        textAlign = Paint.Align.RIGHT
    }

    private val xAxisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = chartSp(11f)
        textAlign = Paint.Align.CENTER
    }

    private val valueLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryColor
        textSize = chartSp(11.5f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val emptyHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textTertiaryColor
        textSize = chartSp(12.5f)
        textAlign = Paint.Align.CENTER
    }

    private val linePath = Path()
    private val areaPath = Path()

    fun setOnPointSelectedListener(listener: (Int) -> Unit) {
        onPointSelectedListener = listener
    }

    fun setData(
        snapshots: List<RankingSnapshot>,
        metric: RankingMetric,
        chartMode: ChartMode,
        selectedIndex: Int
    ) {
        this.snapshots = snapshots
        this.metric = metric
        this.chartMode = chartMode
        this.selectedIndex = selectedIndex.coerceIn(0, (snapshots.size - 1).coerceAtLeast(0))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pointsData = snapshots.mapIndexedNotNull { idx, snap ->
            val v = when (chartMode) {
                ChartMode.PERCENTILE -> snap.majorPct(metric)
                ChartMode.VALUE -> snap.scoreValue(metric)
            }
            if (v != null && v.isFinite()) Triple(idx, v, snap) else null
        }

        if (pointsData.isEmpty()) {
            plotPoints = emptyList()
            val cy = h / 2f - (emptyHintPaint.descent() + emptyHintPaint.ascent()) / 2f
            canvas.drawText("当前口径暂无趋势数据", w / 2f, cy, emptyHintPaint)
            return
        }

        val sampleY = if (chartMode == ChartMode.PERCENTILE) {
            "100%"
        } else if (metric == RankingMetric.GPA) {
            "4.00"
        } else {
            "100.0"
        }
        val padLeft = (yAxisPaint.measureText(sampleY) + dp(10f)).coerceAtLeast(dp(40f))
        val padRight = dp(18f)
        val topLabelH = splitLabelPaint.fontMetrics.let { it.descent - it.ascent }
        val padTop = (topLabelH * 2.0f + dp(8f)).coerceAtLeast(dp(26f))
        val xFm = xAxisPaint.fontMetrics
        val padBottom = ((xFm.descent - xFm.ascent) + dp(12f)).coerceAtLeast(dp(26f))
        val plotW = (w - padLeft - padRight).coerceAtLeast(1f)
        val plotH = (h - padTop - padBottom).coerceAtLeast(1f)

        val values = pointsData.map { it.second }
        val rawMin = values.minOrNull() ?: 0.0
        val rawMax = values.maxOrNull() ?: 1.0

        val minV: Double
        val maxV: Double
        if (chartMode == ChartMode.PERCENTILE) {
            var lo = floor((rawMin - 10.0) / 10.0) * 10.0
            var hi = ceil((rawMax + 10.0) / 10.0) * 10.0
            lo = lo.coerceAtLeast(0.0)
            hi = hi.coerceAtMost(100.0)
            if (hi - lo < 24.0) {
                lo = (lo - 10.0).coerceAtLeast(0.0)
                hi = (hi + 10.0).coerceAtMost(100.0)
            }
            minV = lo
            maxV = hi.coerceAtLeast(lo + 10.0)
        } else {
            val span = rawMax - rawMin
            val pad = when {
                span < 0.01 -> if (metric == RankingMetric.GPA) 0.4 else 2.0
                span < 0.3 && metric == RankingMetric.GPA -> 0.22
                span < 1.5 && metric == RankingMetric.WEIGHTED_SCORE -> 1.5
                else -> span * 0.3
            }
            minV = (rawMin - pad).coerceAtLeast(0.0)
            maxV = (rawMax + pad).coerceAtLeast(minV + 0.1)
        }

        fun xFor(pos: Int): Float {
            return if (pointsData.size == 1) {
                padLeft + plotW / 2f
            } else {
                padLeft + plotW * pos / (pointsData.size - 1)
            }
        }

        fun yFor(v: Double): Float {
            val ratio = ((v - minV) / (maxV - minV)).toFloat().coerceIn(0f, 1f)
            return if (chartMode == ChartMode.PERCENTILE) {
                // 倒置：百分比越小（排名越前）越靠近顶部
                padTop + ratio * plotH
            } else {
                // 正序：数值越高越靠近顶部
                padTop + (1f - ratio) * plotH
            }
        }

        // 1. 绘制 3 条水平虚线网格及 Y 轴刻度
        val ticks = listOf(minV, (minV + maxV) / 2.0, maxV)
        val yTextOffset = (yAxisPaint.descent() + yAxisPaint.ascent()) / 2f
        for (tick in ticks) {
            val ty = yFor(tick)
            canvas.drawLine(padLeft, ty, w - padRight, ty, gridPaint)
            val tickLabel = if (chartMode == ChartMode.PERCENTILE) {
                "${Math.round(tick)}%"
            } else if (metric == RankingMetric.GPA) {
                String.format(Locale.US, "%.2f", tick)
            } else {
                String.format(Locale.US, "%.1f", tick)
            }
            canvas.drawText(tickLabel, padLeft - dp(6f), ty - yTextOffset, yAxisPaint)
        }

        // 2. 构建点集
        val pts = pointsData.mapIndexed { pos, (origIdx, value, snap) ->
            PlotPoint(origIdx, xFor(pos), yFor(value), value, snap)
        }
        plotPoints = pts

        // 3. 在专业变更（大类分流 / 转专业）处绘制虚线分割与标注
        var lastMarkerLabelRight = Float.NEGATIVE_INFINITY
        for (i in 1 until pts.size) {
            val changeType = RankingMajorChangeClassifier.classify(pts[i - 1].snapshot, pts[i].snapshot)
                ?: continue
            val sx = (pts[i - 1].x + pts[i].x) / 2f
            val markerColor = when (changeType) {
                MajorChangeType.STREAMING -> splitColor
                MajorChangeType.TRANSFER -> transferColor
            }
            splitLinePaint.color = ColorUtils.setAlphaComponent(markerColor, 180)
            splitLabelPaint.color = markerColor
            canvas.drawLine(sx, padTop - dp(4f), sx, padTop + plotH, splitLinePaint)

            val labelText = changeType.chartLabel
            val halfW = splitLabelPaint.measureText(labelText) / 2f
            val clampedX = sx.coerceIn(padLeft + halfW, w - padRight - halfW)
            // 相邻两次专业变更距离过近时，交错上移一行避免文字重叠
            val labelY = if (clampedX - halfW < lastMarkerLabelRight + dp(4f)) {
                padTop - dp(19f)
            } else {
                padTop - dp(8f)
            }
            canvas.drawText(labelText, clampedX, labelY.coerceAtLeast(chartSp(11f)), splitLabelPaint)
            lastMarkerLabelRight = clampedX + halfW
        }

        // 4. 绘制渐变填充区域与主折线
        if (pts.size >= 2) {
            linePath.reset()
            areaPath.reset()
            linePath.moveTo(pts.first().x, pts.first().y)
            areaPath.moveTo(pts.first().x, pts.first().y)
            for (i in 1 until pts.size) {
                linePath.lineTo(pts[i].x, pts[i].y)
                areaPath.lineTo(pts[i].x, pts[i].y)
            }
            val bottomY = padTop + plotH
            areaPath.lineTo(pts.last().x, bottomY)
            areaPath.lineTo(pts.first().x, bottomY)
            areaPath.close()

            areaPaint.shader = LinearGradient(
                0f,
                padTop,
                0f,
                bottomY,
                ColorUtils.setAlphaComponent(primaryColor, 44),
                ColorUtils.setAlphaComponent(primaryColor, 3),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(areaPath, areaPaint)
            canvas.drawPath(linePath, linePaint)
        }

        // 5. 绘制节点与 X 轴标签
        val maxXLabelW = pts.maxOfOrNull { xAxisPaint.measureText(it.snapshot.shortDateLabel) } ?: dp(36f)
        val xLabelStep = computeXLabelStep(
            pointCount = pts.size,
            plotWidthPx = plotW,
            maxLabelWidthPx = maxXLabelW,
            minGapPx = dp(8f)
        )
        val xBaseline = h - xFm.descent - dp(4f)
        for ((pos, p) in pts.withIndex()) {
            val isSelected = p.index == selectedIndex
            if (isSelected) {
                canvas.drawCircle(p.x, p.y, dp(10.5f), haloPaint)
                nodeFillPaint.color = primaryColor
                canvas.drawCircle(p.x, p.y, dp(5.2f), nodeFillPaint)
                nodeStrokePaint.color = primaryColor
                canvas.drawCircle(p.x, p.y, dp(5.2f), nodeStrokePaint)

                val valText = if (chartMode == ChartMode.PERCENTILE) {
                    String.format(Locale.US, "%.1f%%", p.value)
                } else {
                    p.snapshot.scoreDisplayText(metric)
                }
                val halfLabelW = valueLabelPaint.measureText(valText) / 2f
                val clampedX = p.x.coerceIn(padLeft + halfLabelW, w - padRight - halfLabelW)
                val labelY = if (p.y - dp(12f) < chartSp(13f)) p.y + dp(20f) else p.y - dp(11f)
                canvas.drawText(valText, clampedX, labelY, valueLabelPaint)
            } else {
                nodeFillPaint.color = surfaceColor
                canvas.drawCircle(p.x, p.y, dp(3.8f), nodeFillPaint)
                nodeStrokePaint.color = primaryColor
                canvas.drawCircle(p.x, p.y, dp(3.8f), nodeStrokePaint)
            }

            if (pos % xLabelStep == 0 || pos == pts.lastIndex || isSelected) {
                xAxisPaint.color = if (isSelected) textPrimaryColor else textTertiaryColor
                xAxisPaint.isFakeBoldText = isSelected
                canvas.drawText(p.snapshot.shortDateLabel, p.x, xBaseline, xAxisPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (plotPoints.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val nearest = plotPoints.minByOrNull { abs(it.x - event.x) }
                if (nearest != null && abs(nearest.x - event.x) <= dp(42f)) {
                    if (selectedIndex != nearest.index) {
                        selectedIndex = nearest.index
                        invalidate()
                        onPointSelectedListener?.invoke(nearest.index)
                    }
                    performClick()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun chartSp(v: Float): Float =
        dp(v * resources.configuration.fontScale.coerceIn(0.85f, 1.25f))

    companion object {
        internal fun computeXLabelStep(
            pointCount: Int,
            plotWidthPx: Float,
            maxLabelWidthPx: Float,
            minGapPx: Float
        ): Int {
            if (pointCount <= 1 || plotWidthPx <= 0f) return 1
            val requiredTotal = (maxLabelWidthPx + minGapPx) * (pointCount - 1)
            return ceil(requiredTotal / plotWidthPx).toInt().coerceAtLeast(1)
        }
    }
}

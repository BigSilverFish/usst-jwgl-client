package cn.edu.usst.jwgl.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.ui.adapter.CourseGradeProgressHelper
import kotlin.math.roundToInt

/**
 * Single continuous rounded pill progress bar for regular/final weighted contribution (Scheme B1).
 * The regular segment renders at softer alpha when both segments are present, joined seamlessly.
 */
class GradeProgressBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.grade_progress_track)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val trackRect = RectF()
    private val fillRect = RectF()
    private val clipPath = Path()
    private val fillPath = Path()
    private val rightCapRadii = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)

    private var firstWeight: Float = 0f
    private var firstPercent: Float = 0f
    @ColorInt
    private var firstColor: Int = ContextCompat.getColor(context, R.color.grade_green_bar)

    private var secondWeight: Float = 0f
    private var secondPercent: Float = 0f
    @ColorInt
    private var secondColor: Int = ContextCompat.getColor(context, R.color.grade_blue_bar)

    init {
        if (isInEditMode) {
            firstWeight = 0.3f
            firstPercent = 93f
            secondWeight = 0.7f
            secondPercent = 92f
        }
    }

    fun setTrackColor(@ColorInt color: Int) {
        if (trackPaint.color != color) {
            trackPaint.color = color
            invalidate()
        }
    }

    fun setSegments(
        firstWeight: Float,
        firstPercent: Float,
        @ColorInt firstColor: Int,
        secondWeight: Float,
        secondPercent: Float,
        @ColorInt secondColor: Int
    ) {
        this.firstWeight = firstWeight.coerceAtLeast(0f)
        this.firstPercent = firstPercent.coerceIn(0f, 100f)
        this.firstColor = firstColor
        this.secondWeight = secondWeight.coerceAtLeast(0f)
        this.secondPercent = secondPercent.coerceIn(0f, 100f)
        this.secondColor = secondColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availLeft = paddingLeft.toFloat()
        val availTop = paddingTop.toFloat()
        val availWidth = (width - paddingLeft - paddingRight).toFloat()
        val availHeight = (height - paddingTop - paddingBottom).toFloat()
        if (availWidth <= 0f || availHeight <= 0f) return

        val availRight = availLeft + availWidth
        val availBottom = availTop + availHeight
        val radius = availHeight / 2f

        trackRect.set(availLeft, availTop, availRight, availBottom)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        val stacked = CourseGradeProgressHelper.computeStackedBarFractions(
            firstWeight = firstWeight,
            firstPercent = firstPercent,
            secondWeight = secondWeight,
            secondPercent = secondPercent
        )
        val totalFraction = (stacked.firstFraction + stacked.secondFraction).coerceIn(0f, 1f)
        if (totalFraction <= 0f) return

        val saveCount = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(trackRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        rightCapRadii[2] = radius
        rightCapRadii[3] = radius
        rightCapRadii[4] = radius
        rightCapRadii[5] = radius

        val hasFirstFill = stacked.firstFraction > 0f
        val hasSecondFill = stacked.secondFraction > 0f
        val totalEnd = (availLeft + availWidth * totalFraction).coerceIn(availLeft, availRight)
        val splitX = when {
            hasFirstFill && hasSecondFill ->
                (availLeft + availWidth * stacked.firstFraction).roundToInt().toFloat()
                    .coerceIn(availLeft, totalEnd)
            hasFirstFill -> totalEnd
            else -> availLeft
        }

        if (hasFirstFill && splitX > availLeft) {
            val firstAlpha = if (stacked.softenFirst) {
                (255f * CourseGradeProgressHelper.REGULAR_SOFT_ALPHA).roundToInt()
            } else {
                255
            }
            fillPaint.color = ColorUtils.setAlphaComponent(firstColor, firstAlpha)
            if (hasSecondFill) {
                canvas.drawRect(availLeft, availTop, splitX, availBottom, fillPaint)
            } else {
                fillRect.set(availLeft, availTop, splitX, availBottom)
                fillPath.reset()
                fillPath.addRoundRect(fillRect, rightCapRadii, Path.Direction.CW)
                canvas.drawPath(fillPath, fillPaint)
            }
        }

        if (hasSecondFill && totalEnd > splitX) {
            fillPaint.color = ColorUtils.setAlphaComponent(secondColor, 255)
            fillRect.set(splitX, availTop, totalEnd, availBottom)
            fillPath.reset()
            fillPath.addRoundRect(fillRect, rightCapRadii, Path.Direction.CW)
            canvas.drawPath(fillPath, fillPaint)
        }

        canvas.restoreToCount(saveCount)
    }
}

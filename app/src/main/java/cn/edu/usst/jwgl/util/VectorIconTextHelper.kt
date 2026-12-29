package cn.edu.usst.jwgl.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import kotlin.math.roundToInt

class CenteredImageSpan(drawable: Drawable) : ImageSpan(drawable, ALIGN_BOTTOM) {

    override fun getSize(
        paint: Paint,
        text: CharSequence?,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        val rect = drawable.bounds
        if (fm != null) {
            val fontFm = paint.fontMetricsInt
            val lineHeight = fontFm.descent - fontFm.ascent
            val drawableHeight = rect.height()
            if (drawableHeight > lineHeight) {
                val centerY = fontFm.ascent + lineHeight / 2
                fm.ascent = centerY - drawableHeight / 2
                fm.descent = fm.ascent + drawableHeight
                fm.top = fm.ascent
                fm.bottom = fm.descent
            } else {
                fm.ascent = fontFm.ascent
                fm.descent = fontFm.descent
                fm.top = fontFm.top
                fm.bottom = fontFm.bottom
            }
        }
        return rect.right
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence?,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        val b = drawable
        canvas.save()
        val transY = top + (bottom - top) / 2 - b.bounds.height() / 2
        canvas.translate(x, transY.toFloat())
        b.draw(canvas)
        canvas.restore()
    }
}

fun TextView.setStartVectorIcon(
    @DrawableRes resId: Int?,
    sizeDp: Float = 14f,
    paddingDp: Float = 4f,
    @ColorInt tintColor: Int? = null
) {
    if (resId == null) {
        setCompoundDrawablesRelative(null, null, null, null)
        return
    }
    val drawable = AppCompatResources.getDrawable(context, resId)?.mutate() ?: run {
        setCompoundDrawablesRelative(null, null, null, null)
        return
    }
    val density = context.resources.displayMetrics.density
    val sizePx = (sizeDp * density).roundToInt().coerceAtLeast(1)
    drawable.setBounds(0, 0, sizePx, sizePx)
    DrawableCompat.setTint(drawable, tintColor ?: currentTextColor)
    compoundDrawablePadding = (paddingDp * density).roundToInt()
    setCompoundDrawablesRelative(drawable, null, null, null)
}

fun buildIconText(
    context: Context,
    @DrawableRes iconRes: Int,
    text: CharSequence,
    iconSizeDp: Float = 15f,
    @ColorInt tintColor: Int,
    gapSpaces: String = " "
): SpannableStringBuilder {
    val sb = SpannableStringBuilder()
    val drawable = AppCompatResources.getDrawable(context, iconRes)?.mutate()
    if (drawable != null) {
        val sizePx = (iconSizeDp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        drawable.setBounds(0, 0, sizePx, sizePx)
        DrawableCompat.setTint(drawable, tintColor)
        sb.append(" ")
        sb.setSpan(CenteredImageSpan(drawable), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(gapSpaces)
    }
    sb.append(text)
    return sb
}

fun buildIconLines(
    context: Context,
    lines: List<Pair<Int?, CharSequence>>,
    iconSizeDp: Float = 14f,
    @ColorInt defaultTint: Int
): SpannableStringBuilder {
    val sb = SpannableStringBuilder()
    val sizePx = (iconSizeDp * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    lines.forEachIndexed { idx, (iconRes, lineText) ->
        if (idx > 0) sb.append("\n")
        if (iconRes != null) {
            val drawable = AppCompatResources.getDrawable(context, iconRes)?.mutate()
            if (drawable != null) {
                drawable.setBounds(0, 0, sizePx, sizePx)
                DrawableCompat.setTint(drawable, defaultTint)
                val start = sb.length
                sb.append(" ")
                sb.setSpan(CenteredImageSpan(drawable), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(" ")
            }
        }
        sb.append(lineText)
    }
    return sb
}

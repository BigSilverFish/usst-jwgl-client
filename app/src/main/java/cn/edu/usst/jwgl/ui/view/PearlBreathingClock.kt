package cn.edu.usst.jwgl.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.provider.Settings
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

data class BreathingPhase(
    val easedPhase: Float,
    val cyclePhase: Float
)

/**
 * Shared 3.6s phase clock so all visible 4.5 full-GPA cards breathe in lockstep
 * with a single animator and automatically freeze when system animations are disabled.
 */
object PearlBreathingClock {

    const val PERIOD_MS = 3600L
    const val STATIC_EASED_PHASE = 0.25f
    const val STATIC_CYCLE_PHASE = 0.15f

    interface Listener {
        fun onBreathingTick(phase: BreathingPhase)
    }

    private val clockListeners = LinkedHashSet<Listener>()
    private var animator: ValueAnimator? = null
    private var lastPhase = BreathingPhase(STATIC_EASED_PHASE, STATIC_CYCLE_PHASE)

    fun computePhases(uptimeMs: Long): BreathingPhase {
        val mod = ((uptimeMs % PERIOD_MS) + PERIOD_MS) % PERIOD_MS
        val raw = mod.toFloat() / PERIOD_MS.toFloat()
        val eased = (0.5 - 0.5 * cos(2.0 * PI * raw)).toFloat().coerceIn(0f, 1f)
        return BreathingPhase(easedPhase = eased, cyclePhase = raw)
    }

    fun interpolateCyclicColor(colors: IntArray, phase: Float): Int {
        if (colors.isEmpty()) return 0
        if (colors.size == 1) return colors[0]
        val wrapped = ((phase % 1f) + 1f) % 1f
        val scaled = wrapped * colors.size
        val index = scaled.toInt() % colors.size
        val nextIndex = (index + 1) % colors.size
        val fraction = scaled - scaled.toInt()

        val c0 = colors[index]
        val c1 = colors[nextIndex]
        val a = lerpChannel((c0 ushr 24) and 0xFF, (c1 ushr 24) and 0xFF, fraction)
        val r = lerpChannel((c0 ushr 16) and 0xFF, (c1 ushr 16) and 0xFF, fraction)
        val g = lerpChannel((c0 ushr 8) and 0xFF, (c1 ushr 8) and 0xFF, fraction)
        val b = lerpChannel(c0 and 0xFF, c1 and 0xFF, fraction)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun isAnimationEnabled(context: Context): Boolean {
        return try {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            scale > 0f
        } catch (_: Exception) {
            true
        }
    }

    fun currentPhase(context: Context): BreathingPhase {
        return if (isAnimationEnabled(context)) {
            computePhases(SystemClock.uptimeMillis())
        } else {
            BreathingPhase(STATIC_EASED_PHASE, STATIC_CYCLE_PHASE)
        }
    }

    fun register(context: Context, listener: Listener) {
        clockListeners.add(listener)
        val enabled = isAnimationEnabled(context)
        val phase = if (enabled) computePhases(SystemClock.uptimeMillis()) else BreathingPhase(STATIC_EASED_PHASE, STATIC_CYCLE_PHASE)
        lastPhase = phase
        listener.onBreathingTick(phase)
        if (enabled) {
            ensureAnimatorRunning()
        } else {
            stopAnimator()
        }
    }

    fun unregister(listener: Listener) {
        clockListeners.remove(listener)
        if (clockListeners.isEmpty()) {
            stopAnimator()
        }
    }

    private fun ensureAnimatorRunning() {
        if (animator?.isRunning == true) return
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PERIOD_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (clockListeners.isEmpty()) {
                    stopAnimator()
                    return@addUpdateListener
                }
                val phase = computePhases(SystemClock.uptimeMillis())
                lastPhase = phase
                val snapshot = clockListeners.toList()
                for (i in snapshot.indices) {
                    snapshot[i].onBreathingTick(phase)
                }
            }
        }
        animator = anim
        anim.start()
    }

    private fun stopAnimator() {
        animator?.cancel()
        animator = null
    }

    private fun lerpChannel(start: Int, end: Int, t: Float): Int {
        return (start + (end - start) * t).roundToInt().coerceIn(0, 255)
    }
}

object PearlBreathingPalette {
    val badgeFillLight = intArrayOf(
        0xFFEEF2FF.toInt(),
        0xFFE0F2FE.toInt(),
        0xFFDCFCE7.toInt(),
        0xFFFEF9C3.toInt(),
        0xFFF3E8FF.toInt(),
        0xFFEEF2FF.toInt()
    )
    val badgeFillDark = intArrayOf(
        0xFF1E2547.toInt(),
        0xFF133144.toInt(),
        0xFF12362B.toInt(),
        0xFF372D12.toInt(),
        0xFF2E1F45.toInt(),
        0xFF1E2547.toInt()
    )

    val badgeBorderLight = intArrayOf(
        0x616366F1,
        0x700EA5E9,
        0x70EAB308
    )
    val badgeBorderDark = intArrayOf(
        0x85818CF8.toInt(),
        0x8A34D399.toInt(),
        0x85FACC15.toInt()
    )

    val cardStrokeLight = intArrayOf(
        0x706366F1,
        0x7510B981,
        0x78EAB308
    )
    val cardStrokeDark = intArrayOf(
        0x85818CF8.toInt(),
        0x8534D399.toInt(),
        0x80FACC15.toInt()
    )

    val cardShadowLight = intArrayOf(
        0xB36366F1.toInt(),
        0xB30EA5E9.toInt(),
        0xB3EAB308.toInt()
    )
    val cardShadowDark = intArrayOf(
        0xCC818CF8.toInt(),
        0xCC38BDF8.toInt(),
        0xCCFACC15.toInt()
    )
}

/**
 * Rounded pill badge drawable rendering the subtle flowing iridescent pearl sheen
 * and breathing 1dp border with zero per-frame allocations.
 */
class PearlBadgeDrawable(
    density: Float,
    private val isNightMode: Boolean
) : Drawable() {

    private val cornerRadiusPx = 12f * density
    private val borderWidthPx = 1f * density

    private val fillStops = if (isNightMode) PearlBreathingPalette.badgeFillDark else PearlBreathingPalette.badgeFillLight
    private val borderStops = if (isNightMode) PearlBreathingPalette.badgeBorderDark else PearlBreathingPalette.badgeBorderLight

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx
        color = borderStops[0]
    }
    private val fillRect = RectF()
    private val borderRect = RectF()
    private val shaderMatrix = Matrix()
    private var gradient: LinearGradient? = null
    private var travelX = 0f
    private var travelY = 0f
    private var currentEased = PearlBreathingClock.STATIC_EASED_PHASE
    private var currentCycle = PearlBreathingClock.STATIC_CYCLE_PHASE

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        fillRect.set(bounds)
        val halfStroke = borderWidthPx / 2f
        borderRect.set(
            bounds.left + halfStroke,
            bounds.top + halfStroke,
            bounds.right - halfStroke,
            bounds.bottom - halfStroke
        )
        if (w <= 0f || h <= 0f) {
            gradient = null
            fillPaint.shader = null
            return
        }
        val spanX = w * 3.2f
        val spanY = h * 1.4f
        travelX = spanX - w
        travelY = (spanY - h) * 0.6f
        val grad = LinearGradient(
            0f,
            0f,
            spanX,
            spanY,
            fillStops,
            null,
            Shader.TileMode.MIRROR
        )
        gradient = grad
        fillPaint.shader = grad
        applyMatrix()
    }

    fun updatePhase(easedPhase: Float, cyclePhase: Float) {
        currentEased = easedPhase
        currentCycle = cyclePhase
        applyMatrix()
        borderPaint.color = PearlBreathingClock.interpolateCyclicColor(borderStops, cyclePhase)
        invalidateSelf()
    }

    private fun applyMatrix() {
        val grad = gradient ?: return
        shaderMatrix.setTranslate(
            bounds.left - travelX * currentEased,
            bounds.top - travelY * currentEased
        )
        grad.setLocalMatrix(shaderMatrix)
    }

    override fun draw(canvas: Canvas) {
        if (fillRect.width() <= 0f || fillRect.height() <= 0f) return
        canvas.drawRoundRect(fillRect, cornerRadiusPx, cornerRadiusPx, fillPaint)
        canvas.drawRoundRect(borderRect, cornerRadiusPx, cornerRadiusPx, borderPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        borderPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

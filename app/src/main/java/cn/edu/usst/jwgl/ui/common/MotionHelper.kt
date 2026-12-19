package cn.edu.usst.jwgl.ui.common

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.core.view.animation.PathInterpolatorCompat
import androidx.viewpager2.widget.ViewPager2
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Material 3 风格页面切换与微交互动效工具类。
 * 遵循：
 * 1. 自动尊重系统“减少动画 / 动画缩放 = 0”设置；
 * 2. 每次新过渡均使用递增 token 守护，避免快速连点时旧回调隐藏新页面；
 * 3. 对含 BlurView 的主容器仅执行 alpha / translationX / translationY 变换，避免缩放失真与闪烁。
 */
object MotionHelper {

    enum class TransitionStyle {
        NONE,
        FADE_THROUGH,
        SLIDE_FORWARD,
        SLIDE_BACK
    }

    val EMPHASIZED_DECELERATE = PathInterpolatorCompat.create(0.05f, 0.7f, 0.1f, 1.0f)
    val EMPHASIZED_ACCELERATE = PathInterpolatorCompat.create(0.3f, 0.0f, 0.8f, 0.15f)
    private val NAV_ICON_OVERSHOOT = OvershootInterpolator(1.6f)

    private const val TAB_FADE_OUT_MS = 100L
    private const val TAB_FADE_IN_MS = 200L
    private const val TAB_FADE_IN_DELAY_MS = 45L
    private const val SLIDE_ENTER_MS = 260L
    private const val SLIDE_EXIT_MS = 220L
    private const val SLIDE_BACK_ENTER_MS = 240L
    private const val SLIDE_BACK_EXIT_MS = 210L
    private const val BOTTOM_BAR_SHOW_MS = 220L
    private const val BOTTOM_BAR_HIDE_MS = 180L
    private const val NAV_BG_ALPHA_MS = 180L
    private const val NAV_ICON_BOUNCE_MS = 220L
    private const val CONTENT_SWAP_MS = 180L

    private val viewTokens = WeakHashMap<View, Int>()
    private val bgAnimators = WeakHashMap<View, ValueAnimator>()

    private fun nextToken(view: View): Int {
        val next = (viewTokens[view] ?: 0) + 1
        viewTokens[view] = next
        return next
    }

    private fun isTokenValid(view: View, token: Int): Boolean = viewTokens[view] == token

    fun areAnimationsEnabled(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ValueAnimator.areAnimatorsEnabled()
        } else {
            try {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) > 0f
            } catch (_: Exception) {
                true
            }
        }
    }

    fun resetViewTransform(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationZ = 0f
    }

    fun resetAndHide(view: View) {
        nextToken(view)
        resetViewTransform(view)
        if (view.visibility != View.GONE) {
            view.visibility = View.GONE
        }
    }

    fun resetAndShow(view: View) {
        nextToken(view)
        resetViewTransform(view)
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
        }
    }

    /**
     * 在两个同级或主次容器之间执行过渡动画。
     * 注意：调用前需确保 [incoming] 已经装载好内容（若需要在装载前先隐藏首帧，可先设 alpha = 0f）。
     */
    fun transitionContainers(
        outgoing: View?,
        incoming: View,
        style: TransitionStyle,
        onEnd: (() -> Unit)? = null
    ) {
        val activeOutgoing = outgoing?.takeIf { it !== incoming && it.visibility == View.VISIBLE }
        val shouldAnimate = style != TransitionStyle.NONE &&
            activeOutgoing != null &&
            areAnimationsEnabled(incoming.context)

        if (!shouldAnimate) {
            activeOutgoing?.let { resetAndHide(it) }
            resetAndShow(incoming)
            onEnd?.invoke()
            return
        }

        val density = incoming.resources.displayMetrics.density
        val parentWidth = (incoming.parent as? View)?.width ?: 0
        val width = incoming.width.takeIf { it > 0 }
            ?: parentWidth.takeIf { it > 0 }
            ?: incoming.resources.displayMetrics.widthPixels

        val outToken = nextToken(activeOutgoing)
        val inToken = nextToken(incoming)

        activeOutgoing.animate().cancel()
        incoming.animate().cancel()

        when (style) {
            TransitionStyle.FADE_THROUGH -> {
                val liftPx = 8f * density

                activeOutgoing.translationZ = 0f
                activeOutgoing.animate()
                    .alpha(0f)
                    .setDuration(TAB_FADE_OUT_MS)
                    .setInterpolator(EMPHASIZED_ACCELERATE)
                    .withEndAction {
                        if (isTokenValid(activeOutgoing, outToken)) {
                            resetViewTransform(activeOutgoing)
                            activeOutgoing.visibility = View.GONE
                        }
                    }
                    .start()

                incoming.visibility = View.VISIBLE
                incoming.alpha = 0f
                incoming.translationX = 0f
                incoming.translationY = liftPx
                incoming.translationZ = 1f * density
                incoming.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(TAB_FADE_IN_DELAY_MS)
                    .setDuration(TAB_FADE_IN_MS)
                    .setInterpolator(EMPHASIZED_DECELERATE)
                    .withEndAction {
                        if (isTokenValid(incoming, inToken)) {
                            resetViewTransform(incoming)
                            onEnd?.invoke()
                        }
                    }
                    .start()
            }

            TransitionStyle.SLIDE_FORWARD -> {
                val enterOffsetPx = width * 0.14f
                val exitOffsetPx = -width * 0.06f

                activeOutgoing.alpha = 1f
                activeOutgoing.translationY = 0f
                activeOutgoing.translationZ = 0f
                activeOutgoing.animate()
                    .translationX(exitOffsetPx)
                    .setDuration(SLIDE_ENTER_MS)
                    .setInterpolator(EMPHASIZED_DECELERATE)
                    .withEndAction {
                        if (isTokenValid(activeOutgoing, outToken)) {
                            resetViewTransform(activeOutgoing)
                            activeOutgoing.visibility = View.GONE
                        }
                    }
                    .start()

                incoming.visibility = View.VISIBLE
                incoming.alpha = 0f
                incoming.translationX = enterOffsetPx
                incoming.translationY = 0f
                incoming.translationZ = 4f * density
                incoming.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setStartDelay(0L)
                    .setDuration(SLIDE_ENTER_MS)
                    .setInterpolator(EMPHASIZED_DECELERATE)
                    .withEndAction {
                        if (isTokenValid(incoming, inToken)) {
                            resetViewTransform(incoming)
                            onEnd?.invoke()
                        }
                    }
                    .start()
            }

            TransitionStyle.SLIDE_BACK -> {
                val enterOffsetPx = -width * 0.06f
                val exitOffsetPx = width * 0.14f

                activeOutgoing.translationY = 0f
                activeOutgoing.translationZ = 4f * density
                activeOutgoing.animate()
                    .alpha(0f)
                    .translationX(exitOffsetPx)
                    .setDuration(SLIDE_BACK_EXIT_MS)
                    .setInterpolator(EMPHASIZED_ACCELERATE)
                    .withEndAction {
                        if (isTokenValid(activeOutgoing, outToken)) {
                            resetViewTransform(activeOutgoing)
                            activeOutgoing.visibility = View.GONE
                        }
                    }
                    .start()

                incoming.visibility = View.VISIBLE
                incoming.alpha = 1f
                incoming.translationX = enterOffsetPx
                incoming.translationY = 0f
                incoming.translationZ = 0f
                incoming.animate()
                    .translationX(0f)
                    .setStartDelay(0L)
                    .setDuration(SLIDE_BACK_ENTER_MS)
                    .setInterpolator(EMPHASIZED_DECELERATE)
                    .withEndAction {
                        if (isTokenValid(incoming, inToken)) {
                            resetViewTransform(incoming)
                            onEnd?.invoke()
                        }
                    }
                    .start()
            }

            TransitionStyle.NONE -> {
                resetAndHide(activeOutgoing)
                resetAndShow(incoming)
                onEnd?.invoke()
            }
        }
    }

    /**
     * 用于单容器切换适配器/数据后的轻量内容淡入。
     */
    fun animateContentSwap(view: View) {
        if (!areAnimationsEnabled(view.context)) {
            resetViewTransform(view)
            return
        }
        val token = nextToken(view)
        val liftPx = 6f * view.resources.displayMetrics.density
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = liftPx
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(CONTENT_SWAP_MS)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .withEndAction {
                if (isTokenValid(view, token)) {
                    resetViewTransform(view)
                }
            }
            .start()
    }

    /**
     * 底部导航栏滑入/滑出显隐动画（用于进出全屏沙盒页）。
     */
    fun animateBottomBarVisibility(
        view: View,
        show: Boolean,
        onBeforeShow: (() -> Unit)? = null
    ) {
        val targetVis = if (show) View.VISIBLE else View.GONE
        if (!areAnimationsEnabled(view.context)) {
            nextToken(view)
            resetViewTransform(view)
            view.visibility = targetVis
            if (show) onBeforeShow?.invoke()
            return
        }

        val token = nextToken(view)
        val fallbackHeight = 76f * view.resources.displayMetrics.density
        val slideDistance = (view.height.takeIf { it > 0 }
            ?: view.measuredHeight.takeIf { it > 0 }
            ?: fallbackHeight.toInt()).toFloat()

        view.animate().cancel()
        if (show) {
            val wasHidden = view.visibility != View.VISIBLE
            view.visibility = View.VISIBLE
            onBeforeShow?.invoke()
            if (wasHidden) {
                view.alpha = 0f
                view.translationY = slideDistance
            }
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(BOTTOM_BAR_SHOW_MS)
                .setInterpolator(EMPHASIZED_DECELERATE)
                .withEndAction {
                    if (isTokenValid(view, token)) {
                        view.alpha = 1f
                        view.translationY = 0f
                    }
                }
                .start()
        } else {
            if (view.visibility == View.GONE) return
            view.animate()
                .alpha(0f)
                .translationY(slideDistance)
                .setDuration(BOTTOM_BAR_HIDE_MS)
                .setInterpolator(EMPHASIZED_ACCELERATE)
                .withEndAction {
                    if (isTokenValid(view, token)) {
                        view.visibility = View.GONE
                        view.alpha = 1f
                        view.translationY = 0f
                    }
                }
                .start()
        }
    }

    /**
     * 底栏选中项胶囊背景淡入 + 图标微弹反馈（不缩放胶囊本身，避免拉伸子图标）。
     */
    fun animateBottomNavSelection(pill: View, icon: View, isActive: Boolean) {
        cancelBackgroundFade(pill)
        icon.animate().cancel()
        if (!isActive || !areAnimationsEnabled(pill.context)) {
            pill.background?.mutate()?.alpha = 255
            icon.scaleX = 1f
            icon.scaleY = 1f
            return
        }
        startBackgroundFadeIn(pill, NAV_BG_ALPHA_MS)
        icon.scaleX = 0.84f
        icon.scaleY = 0.84f
        icon.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(NAV_ICON_BOUNCE_MS)
            .setInterpolator(NAV_ICON_OVERSHOOT)
            .start()
    }

    /**
     * 侧栏导航项选中背景淡入 + 图标轻微回弹。
     */
    fun animateDrawerSelection(layout: View, icon: View, isActive: Boolean) {
        cancelBackgroundFade(layout)
        icon.animate().cancel()
        if (!isActive || !areAnimationsEnabled(layout.context)) {
            layout.background?.mutate()?.alpha = 255
            icon.scaleX = 1f
            icon.scaleY = 1f
            return
        }
        startBackgroundFadeIn(layout, 160L)
        icon.scaleX = 0.90f
        icon.scaleY = 0.90f
        icon.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(EMPHASIZED_DECELERATE)
            .start()
    }

    private fun cancelBackgroundFade(view: View) {
        bgAnimators.remove(view)?.cancel()
    }

    private fun startBackgroundFadeIn(view: View, durationMs: Long) {
        val drawable = view.background?.mutate() ?: return
        drawable.alpha = 0
        val animator = ValueAnimator.ofInt(0, 255).apply {
            duration = durationMs
            interpolator = EMPHASIZED_DECELERATE
            addUpdateListener { anim ->
                drawable.alpha = anim.animatedValue as Int
            }
        }
        bgAnimators[view] = animator
        animator.start()
    }

    /**
     * 课表周页 ViewPager2 轻量视差缩放与淡入过渡（停靠位置严格为 1.0，无对齐偏移）。
     */
    fun createSubtlePagerTransformer(): ViewPager2.PageTransformer {
        return ViewPager2.PageTransformer { page, position ->
            val absPos = abs(position)
            if (absPos >= 1f) {
                page.alpha = 0.85f
                page.scaleX = 0.985f
                page.scaleY = 0.985f
            } else {
                val factor = 1f - absPos
                page.alpha = 0.85f + 0.15f * factor
                val scale = 0.985f + 0.015f * factor
                page.scaleX = scale
                page.scaleY = scale
            }
        }
    }
}

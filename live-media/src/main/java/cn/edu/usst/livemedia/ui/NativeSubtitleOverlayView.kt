package cn.edu.usst.livemedia.ui

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import cn.edu.usst.livemedia.model.OverlayStyle
import cn.edu.usst.livemedia.player.LivePlaybackSessionHub
import cn.edu.usst.livemedia.player.ScrollingSubtitleFloatView
import cn.edu.usst.livemedia.player.SubtitleOverlayState

class NativeSubtitleOverlayView(context: Context) : FrameLayout(context) {

    private val scrollingFloat = ScrollingSubtitleFloatView(context).apply {
        setGlobalControlsEnabled(false)
        setCompactMode(false)
    }

    private var attachedRoot: FrameLayout? = null
    private var isOverlayEnabled = false

    var onCloseRequested: (() -> Unit)? = null
    var onSeekSecondsRequested: ((Double) -> Unit)? = null

    init {
        visibility = View.GONE
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        addView(scrollingFloat, lp)

        scrollingFloat.onCloseClick = {
            onCloseRequested?.invoke()
        }
        scrollingFloat.onCueClick = { cue ->
            onSeekSecondsRequested?.invoke(cue.startMs / 1000.0)
        }
        scrollingFloat.onDragDelta = { _, dy ->
            val rootLp = layoutParams as? LayoutParams
            if (rootLp != null) {
                val maxMargin = ((attachedRoot?.height ?: 1000) * 0.72f).toInt().coerceAtLeast(120)
                rootLp.bottomMargin = (rootLp.bottomMargin - dy).coerceIn(24, maxMargin)
                layoutParams = rootLp
            }
        }
    }

    fun attachTo(root: FrameLayout) {
        if (attachedRoot === root && parent === root) return
        (parent as? FrameLayout)?.removeView(this)
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dpToPx(56)
            marginStart = dpToPx(12)
            marginEnd = dpToPx(12)
        }
        root.addView(this, lp)
        attachedRoot = root
    }

    fun detach() {
        (parent as? FrameLayout)?.removeView(this)
        attachedRoot = null
    }

    fun onFullscreenChanged(isFullscreen: Boolean) {
        val lp = (layoutParams as? LayoutParams) ?: return
        lp.bottomMargin = dpToPx(if (isFullscreen) 24 else 56)
        layoutParams = lp
        bringToFront()
        requestLayout()
    }

    fun applyStyle(style: OverlayStyle) {
        isOverlayEnabled = style.visible
        scrollingFloat.setFontSizeSp(style.fontSizeSp)
        scrollingFloat.setWindowBackgroundAlpha(style.bgAlpha)
        updateVisibility()
    }

    fun updateScrollingState(state: SubtitleOverlayState) {
        isOverlayEnabled = state.visible
        scrollingFloat.updateState(state)
        updateVisibility()
    }

    fun updateCaption(text: String, badge: String, forceVisible: Boolean? = null) {
        if (forceVisible != null) isOverlayEnabled = forceVisible
        val cur = LivePlaybackSessionHub.overlayState.value
        val next = cur.copy(
            badge = badge.ifBlank { cur.badge },
            interimText = if (cur.cues.isEmpty()) text else cur.interimText,
            visible = isOverlayEnabled
        )
        scrollingFloat.updateState(next)
        updateVisibility()
    }

    private fun updateVisibility() {
        visibility = if (isOverlayEnabled) {
            bringToFront()
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun dpToPx(dp: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics).toInt()
}

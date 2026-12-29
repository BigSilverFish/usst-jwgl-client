package cn.edu.usst.jwgl.ui.view

import android.content.Context
import android.util.AttributeSet
import android.view.View
import com.google.android.material.card.MaterialCardView

/**
 * Lifecycle-aware MaterialCardView that subscribes to [PearlBreathingClock]
 * strictly while attached and visible on screen.
 */
class GradeCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialCardViewStyle
) : MaterialCardView(context, attrs, defStyleAttr) {

    private var breathingEnabled = false
    private var isRegistered = false
    private var tickCallback: ((easedPhase: Float, cyclePhase: Float) -> Unit)? = null

    private val clockListener = object : PearlBreathingClock.Listener {
        override fun onBreathingTick(phase: BreathingPhase) {
            tickCallback?.invoke(phase.easedPhase, phase.cyclePhase)
        }
    }

    fun setBreathingEnabled(
        enabled: Boolean,
        onTick: ((easedPhase: Float, cyclePhase: Float) -> Unit)?
    ) {
        breathingEnabled = enabled
        tickCallback = if (enabled) onTick else null
        syncRegistration()
        if (enabled) {
            val phase = PearlBreathingClock.currentPhase(context)
            onTick?.invoke(phase.easedPhase, phase.cyclePhase)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncRegistration()
    }

    override fun onDetachedFromWindow() {
        unregisterClock()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncRegistration()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncRegistration()
    }

    private fun syncRegistration() {
        val shouldListen = breathingEnabled &&
            isAttachedToWindow &&
            windowVisibility == View.VISIBLE &&
            isShown
        if (shouldListen && !isRegistered) {
            isRegistered = true
            PearlBreathingClock.register(context, clockListener)
        } else if (!shouldListen && isRegistered) {
            unregisterClock()
        }
    }

    private fun unregisterClock() {
        if (isRegistered) {
            isRegistered = false
            PearlBreathingClock.unregister(clockListener)
        }
    }
}

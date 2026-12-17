package cn.edu.usst.livemedia.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.livemedia.R
import cn.edu.usst.livemedia.databinding.LiveMediaItemScrollCueBinding
import cn.edu.usst.livemedia.databinding.LiveMediaScrollingFloatBinding
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.subtitle.SubtitleExporter
import kotlin.math.abs

class ScrollingSubtitleFloatView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val binding = LiveMediaScrollingFloatBinding.inflate(LayoutInflater.from(context), this, true)
    private val layoutManager = LinearLayoutManager(context)
    private val cueAdapter = ScrollCueAdapter { cue -> onCueClick?.invoke(cue) }

    var onCueClick: ((TranscriptCue) -> Unit)? = null
    var onCloseClick: (() -> Unit)? = null
    var onPlayPauseClick: (() -> Unit)? = null
    var onDragDelta: ((dx: Int, dy: Int) -> Unit)? = null
    var onFontSizeChanged: ((Float) -> Unit)? = null

    private var isCompactMode = false
    private var fontSizeSp = 15f
    private var lastUserScrollAtMs = 0L
    private var lastScrolledIndex = -1
    private var lastCueCount = 0

    init {
        binding.rvScrollCues.layoutManager = layoutManager
        binding.rvScrollCues.adapter = cueAdapter
        binding.rvScrollCues.itemAnimator = null
        binding.rvScrollCues.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    lastUserScrollAtMs = SystemClock.elapsedRealtime()
                }
            }
        })

        binding.btnFloatModeToggle.setOnClickListener {
            setCompactMode(!isCompactMode)
        }
        binding.btnFloatFontMinus.setOnClickListener {
            setFontSizeSp((fontSizeSp - 1.5f).coerceIn(12f, 24f))
            onFontSizeChanged?.invoke(fontSizeSp)
        }
        binding.btnFloatFontPlus.setOnClickListener {
            setFontSizeSp((fontSizeSp + 1.5f).coerceIn(12f, 24f))
            onFontSizeChanged?.invoke(fontSizeSp)
        }
        binding.btnFloatPlayPause.setOnClickListener {
            onPlayPauseClick?.invoke()
        }
        binding.btnFloatClose.setOnClickListener {
            onCloseClick?.invoke()
        }

        setupHeaderDrag()
        applyModeUi()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHeaderDrag() {
        var lastRawX = 0f
        var lastRawY = 0f
        binding.floatHeaderBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - lastRawX).toInt()
                    val dy = (event.rawY - lastRawY).toInt()
                    if (abs(dx) > 1 || abs(dy) > 1) {
                        onDragDelta?.invoke(dx, dy)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                    true
                }

                else -> true
            }
        }
    }

    fun setGlobalControlsEnabled(enabled: Boolean) {
        binding.btnFloatPlayPause.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    fun setCompactMode(compact: Boolean) {
        isCompactMode = compact
        applyModeUi()
    }

    fun setFontSizeSp(sp: Float) {
        fontSizeSp = sp.coerceIn(12f, 24f)
        cueAdapter.fontSizeSp = fontSizeSp
        binding.tvCompactLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
        binding.tvInterimLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, (fontSizeSp - 1.5f).coerceAtLeast(11f))
    }

    fun setWindowBackgroundAlpha(alpha: Float) {
        binding.floatRootCard.background?.alpha = (alpha.coerceIn(0.25f, 1.0f) * 255).toInt()
    }

    fun updateState(state: SubtitleOverlayState) {
        binding.tvFloatBadge.text = state.badge.ifBlank { "ASR" }
        val badgeColor = if (state.badge == "SRT") Color.parseColor("#16A34A") else Color.parseColor("#8C1D27")
        binding.tvFloatBadge.setBackgroundColor(badgeColor)
        binding.tvFloatTitle.text = state.title.ifBlank { "实时滚动字幕（可拖动）" }

        binding.btnFloatPlayPause.setImageResource(
            if (state.isPlaying) R.drawable.live_media_ic_pause else R.drawable.live_media_ic_play_arrow
        )

        cueAdapter.activeIndex = state.activeCueIndex
        val listChanged = state.cues !== cueAdapter.currentList
        cueAdapter.submitList(state.cues) {
            maybeAutoScroll(state.cues.size, state.activeCueIndex, state.badge, listChanged)
        }

        val activeText = when {
            state.activeCueIndex in state.cues.indices -> state.cues[state.activeCueIndex].text
            state.interimText.isNotBlank() -> state.interimText
            state.badge == "LIVE" -> state.cues.lastOrNull()?.text.orEmpty()
            else -> ""
        }
        binding.tvCompactLine.text = activeText.ifBlank {
            if (state.cues.isEmpty()) "等待字幕..." else "等待同步当前画面进度..."
        }

        val interim = state.interimText.trim()
        if (interim.isNotEmpty()) {
            binding.tvInterimLine.visibility = View.VISIBLE
            binding.tvInterimLine.text = interim
        } else if (state.cues.isEmpty()) {
            binding.tvInterimLine.visibility = View.VISIBLE
            binding.tvInterimLine.text = "暂无字幕，点击「对齐字幕」或「实时字幕」生成"
        } else {
            binding.tvInterimLine.visibility = View.GONE
        }

        if (!listChanged) {
            maybeAutoScroll(state.cues.size, state.activeCueIndex, state.badge, false)
        }
    }

    private fun maybeAutoScroll(count: Int, activeIdx: Int, badge: String, listChanged: Boolean) {
        if (isCompactMode || count == 0) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastUserScrollAtMs < 4000L) return

        val targetIdx = when {
            activeIdx in 0 until count -> activeIdx
            badge == "LIVE" && (listChanged || count != lastCueCount) -> count - 1
            else -> -1
        }
        lastCueCount = count
        if (targetIdx < 0 || (targetIdx == lastScrolledIndex && !listChanged)) return
        lastScrolledIndex = targetIdx

        val scroller = object : LinearSmoothScroller(context) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                boxStart: Int,
                boxEnd: Int,
                snapPreference: Int
            ): Int = (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)
        }
        scroller.targetPosition = targetIdx
        layoutManager.startSmoothScroll(scroller)
    }

    private fun applyModeUi() {
        binding.btnFloatModeToggle.text = if (isCompactMode) "滚动" else "精简"
        binding.tvCompactLine.visibility = if (isCompactMode) View.VISIBLE else View.GONE
        binding.rvScrollCues.visibility = if (isCompactMode) View.GONE else View.VISIBLE
    }

    private class ScrollCueAdapter(
        private val onClick: (TranscriptCue) -> Unit
    ) : ListAdapter<TranscriptCue, ScrollCueAdapter.VH>(DiffCallback) {

        var activeIndex: Int = -1
            set(value) {
                if (field == value) return
                val prev = field
                field = value
                if (prev in 0 until itemCount) notifyItemChanged(prev)
                if (value in 0 until itemCount) notifyItemChanged(value)
            }

        var fontSizeSp: Float = 15f
            set(value) {
                if (field == value) return
                field = value
                notifyDataSetChanged()
            }

        object DiffCallback : DiffUtil.ItemCallback<TranscriptCue>() {
            override fun areItemsTheSame(oldItem: TranscriptCue, newItem: TranscriptCue): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: TranscriptCue, newItem: TranscriptCue): Boolean =
                oldItem == newItem
        }

        inner class VH(private val itemBinding: LiveMediaItemScrollCueBinding) :
            RecyclerView.ViewHolder(itemBinding.root) {
            fun bind(item: TranscriptCue, isActive: Boolean) {
                itemBinding.tvScrollCueTime.text = SubtitleExporter.formatClockTime(item.startMs)
                itemBinding.tvScrollCueText.text = item.text
                itemBinding.tvScrollCueText.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
                if (isActive) {
                    itemBinding.root.setBackgroundColor(Color.parseColor("#33FF8A95"))
                    itemBinding.tvScrollCueTime.setTextColor(Color.parseColor("#FFFFB4AB"))
                    itemBinding.tvScrollCueText.setTextColor(Color.WHITE)
                    itemBinding.tvScrollCueText.setTypeface(null, Typeface.BOLD)
                } else {
                    itemBinding.root.setBackgroundColor(Color.TRANSPARENT)
                    itemBinding.tvScrollCueTime.setTextColor(Color.parseColor("#8894A3B8"))
                    itemBinding.tvScrollCueText.setTextColor(Color.parseColor("#AAFFFFFF"))
                    itemBinding.tvScrollCueText.setTypeface(null, Typeface.NORMAL)
                }
                itemBinding.root.setOnClickListener { onClick(item) }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = LiveMediaItemScrollCueBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(getItem(position), position == activeIndex)
        }
    }
}

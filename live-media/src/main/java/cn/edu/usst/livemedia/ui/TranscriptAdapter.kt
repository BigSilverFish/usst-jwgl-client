package cn.edu.usst.livemedia.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.livemedia.R
import cn.edu.usst.livemedia.databinding.LiveMediaItemCueBinding
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.subtitle.SubtitleExporter

class TranscriptAdapter(
    private val onCueClick: (TranscriptCue) -> Unit
) : ListAdapter<TranscriptCue, TranscriptAdapter.VH>(DiffCallback) {

    var highlightedCueId: String? = null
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

    inner class VH(private val binding: LiveMediaItemCueBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: TranscriptCue) {
            binding.tvCueTime.text = SubtitleExporter.formatClockTime(item.startMs)
            binding.tvCueText.text = item.text
            val isActive = item.id == highlightedCueId
            binding.root.setBackgroundColor(
                if (isActive) ContextCompat.getColor(binding.root.context, R.color.live_media_cue_highlight)
                else Color.TRANSPARENT
            )
            binding.root.setOnClickListener { onCueClick(item) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = LiveMediaItemCueBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }
}

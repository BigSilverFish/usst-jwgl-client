package cn.edu.usst.livemedia.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.livemedia.databinding.LiveMediaItemStreamBinding
import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream

class StreamListAdapter(
    private val onPrimaryExportClick: (MediaStream) -> Unit,
    private val onAudioOnlyClick: (MediaStream) -> Unit,
    private val onAlignSubtitleClick: (MediaStream) -> Unit
) : ListAdapter<MediaStream, StreamListAdapter.VH>(DiffCallback) {

    object DiffCallback : DiffUtil.ItemCallback<MediaStream>() {
        override fun areItemsTheSame(oldItem: MediaStream, newItem: MediaStream): Boolean =
            oldItem.normalizedKey == newItem.normalizedKey

        override fun areContentsTheSame(oldItem: MediaStream, newItem: MediaStream): Boolean =
            oldItem == newItem
    }

    inner class VH(private val binding: LiveMediaItemStreamBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: MediaStream) {
            binding.tvStreamTitle.text = item.viewName
            binding.tvStreamTag.text = item.kind.name
            binding.tvStreamHint.text = if (item.likelySilent) {
                "提示：PPT/采集卡机位通常无音频，做字幕或抽音频建议选教师视角"
            } else {
                "来源: ${item.source} · ${item.fullUrl.substringBefore('?')}"
            }

            when (item.kind) {
                MediaKind.FLV -> {
                    binding.btnActionPrimary.text = "录制 FLV"
                    binding.btnActionAudio.visibility = View.GONE
                    binding.btnActionAlignSub.text = "实时字幕"
                }

                MediaKind.HLS -> {
                    binding.btnActionPrimary.text = "合并 HLS"
                    binding.btnActionAudio.visibility = View.GONE
                    binding.btnActionAlignSub.visibility = View.GONE
                }

                else -> {
                    binding.btnActionPrimary.text = "导出 MP4"
                    binding.btnActionAudio.visibility = View.VISIBLE
                    binding.btnActionAudio.text = "仅导音频"
                    binding.btnActionAlignSub.visibility = View.VISIBLE
                    binding.btnActionAlignSub.text = "对齐字幕"
                }
            }

            binding.btnActionPrimary.setOnClickListener { onPrimaryExportClick(item) }
            binding.btnActionAudio.setOnClickListener { onAudioOnlyClick(item) }
            binding.btnActionAlignSub.setOnClickListener { onAlignSubtitleClick(item) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = LiveMediaItemStreamBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }
}

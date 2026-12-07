package cn.edu.usst.livemedia.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.livemedia.R
import cn.edu.usst.livemedia.databinding.LiveMediaItemEpisodeBinding
import cn.edu.usst.livemedia.model.CourseEpisode

class EpisodeAdapter(
    private val onEpisodeClick: (CourseEpisode) -> Unit
) : ListAdapter<CourseEpisode, EpisodeAdapter.VH>(DiffCallback) {

    object DiffCallback : DiffUtil.ItemCallback<CourseEpisode>() {
        override fun areItemsTheSame(oldItem: CourseEpisode, newItem: CourseEpisode): Boolean =
            oldItem.index == newItem.index

        override fun areContentsTheSame(oldItem: CourseEpisode, newItem: CourseEpisode): Boolean =
            oldItem == newItem
    }

    inner class VH(private val binding: LiveMediaItemEpisodeBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: CourseEpisode) {
            val ctx = binding.root.context
            binding.tvEpisodeIndex.text = "${item.index + 1}"
            binding.tvEpisodeTitle.text = item.title
            binding.tvEpisodeActiveBadge.visibility = if (item.isActive) View.VISIBLE else View.GONE

            binding.cardEpisode.setCardBackgroundColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.isActive) R.color.live_media_primary_container else R.color.live_media_surface_variant
                )
            )
            binding.cardEpisode.strokeColor = ContextCompat.getColor(
                ctx,
                if (item.isActive) R.color.live_media_primary else R.color.live_media_divider
            )
            binding.tvEpisodeTitle.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.isActive) R.color.live_media_on_primary_container else R.color.live_media_text_primary
                )
            )
            binding.root.setOnClickListener { onEpisodeClick(item) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = LiveMediaItemEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }
}

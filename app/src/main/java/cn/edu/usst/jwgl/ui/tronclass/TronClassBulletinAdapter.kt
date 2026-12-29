package cn.edu.usst.jwgl.ui.tronclass

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.databinding.ItemTronclassBulletinBinding
import com.google.android.material.card.MaterialCardView

class TronClassBulletinAdapter(
    private val onTronClassClick: ((TronClassBulletin) -> Unit)? = null
) : RecyclerView.Adapter<TronClassBulletinAdapter.BulletinViewHolder>() {

    private val differ = HomeAdapterDiffer<UnifiedBulletin>(this) { it.unifiedId }
    var isMultiPlatformMode: Boolean = false
    var onChaoXingClickListener: ((UnifiedBulletin) -> Unit)? = null
    var onUnifiedClickListener: ((UnifiedBulletin) -> Unit)? = null

    fun updateData(newItems: List<TronClassBulletin>) {
        this.isMultiPlatformMode = false
        differ.submit(newItems.map { UnifiedBulletin.fromTronClass(it) }, multiPlatform = false)
    }

    fun updateUnifiedData(newItems: List<UnifiedBulletin>, multiPlatform: Boolean = false) {
        this.isMultiPlatformMode = multiPlatform
        differ.submit(newItems, multiPlatform = multiPlatform)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BulletinViewHolder {
        val binding = ItemTronclassBulletinBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return BulletinViewHolder(binding)
    }

    override fun onBindViewHolder(holder: BulletinViewHolder, position: Int) {
        val row = differ.getItem(position)
        holder.bind(row.item, row.multiPlatform)
    }

    override fun getItemCount(): Int = differ.itemCount

    inner class BulletinViewHolder(private val binding: ItemTronclassBulletinBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(b: UnifiedBulletin, multiPlatform: Boolean) {
            val context = binding.root.context

            // 1. 方案一：左侧平台细色条 + 顶部独立 meta 行（胶囊徽标 + 课程名外标签）
            LearningPlatformBadgeHelper.applyLeftAccentBar(
                barView = binding.viewBulletinPlatformBar,
                platform = b.platform,
                isMultiPlatformMode = multiPlatform,
                showInSinglePlatform = false
            )
            LearningPlatformBadgeHelper.applyPlatformPills(
                tcBadge = binding.tvBulletinPlatformTc,
                cxBadge = binding.tvBulletinPlatformCx,
                platform = b.platform,
                isMultiPlatformMode = multiPlatform
            )

            val cName = b.courseName.trim()
            val hasCourseTag = cName.isNotBlank() && cName != "全校通知"
            if (hasCourseTag) {
                binding.layoutBulletinCourseTag.visibility = View.VISIBLE
                binding.tvBulletinCourseName.text = cName
            } else {
                binding.layoutBulletinCourseTag.visibility = View.GONE
            }
            binding.layoutBulletinMetaRow.visibility = if (multiPlatform || hasCourseTag) View.VISIBLE else View.GONE

            // 2. 纯净标题（不再拼接【畅课】/【学习通】文字括号）
            binding.tvBulletinTitle.text = b.title.ifBlank { "课程通知" }

            binding.tvBulletinDate.text = b.publishTimeText ?: ""

            // 3. 正文摘要纯文本
            binding.tvBulletinContent.text = b.cleanContent.ifBlank { "（包含图片或表格内容，点击查看详情）" }

            // 4. 附图与缩略图预览
            val imageUrls = b.imageUrls
            if (imageUrls.isEmpty()) {
                TronClassImageLoader.cancel(binding.ivSingleImage)
                binding.layoutImagesPreview.visibility = View.GONE
            } else if (imageUrls.size == 1) {
                binding.layoutImagesPreview.visibility = View.VISIBLE
                binding.cardSingleImage.visibility = View.VISIBLE
                binding.layoutMultiImages.visibility = View.GONE

                TronClassImageLoader.load(
                    binding.ivSingleImage,
                    imageUrls[0],
                    context,
                    targetWidth = 720,
                    targetHeight = 360
                )

                binding.cardSingleImage.setOnClickListener {
                    TronClassImageHelper.showFullScreenPreview(
                        context,
                        imageUrls[0],
                        title = b.title,
                        courseName = b.courseName
                    )
                }

                binding.cardSingleImage.setOnLongClickListener { v ->
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    TronClassImageHelper.showImageOptionsDialog(
                        context,
                        imageUrls[0],
                        title = b.title,
                        courseName = b.courseName
                    ) {
                        TronClassImageHelper.showFullScreenPreview(
                            context,
                            imageUrls[0],
                            title = b.title,
                            courseName = b.courseName
                        )
                    }
                    true
                }
            } else {
                TronClassImageLoader.cancel(binding.ivSingleImage)
                binding.layoutImagesPreview.visibility = View.VISIBLE
                binding.cardSingleImage.visibility = View.GONE
                binding.layoutMultiImages.visibility = View.VISIBLE
                binding.tvImageCountBadge.text = "共 ${imageUrls.size} 张附图 · 点击查看全部"

                binding.llThumbnailsContainer.removeAllViews()
                val density = context.resources.displayMetrics.density
                val thumbSizePx = (84 * density).toInt()
                val marginEndPx = (8 * density).toInt()
                val cornerRadiusPx = 8 * density

                for (url in imageUrls.take(6)) {
                    val card = MaterialCardView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(thumbSizePx, thumbSizePx).apply {
                            setMargins(0, 0, marginEndPx, 0)
                        }
                        radius = cornerRadiusPx
                        cardElevation = 0f
                        strokeWidth = (1 * density).toInt()
                        strokeColor = context.getColor(R.color.card_stroke)
                        setCardBackgroundColor(0xFF1E293B.toInt())
                    }

                    val iv = ImageView(context).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    card.addView(iv)

                    card.setOnClickListener {
                        TronClassImageHelper.showFullScreenPreview(
                            context,
                            url,
                            title = b.title,
                            courseName = b.courseName
                        )
                    }

                    card.setOnLongClickListener { v ->
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        TronClassImageHelper.showImageOptionsDialog(
                            context,
                            url,
                            title = b.title,
                            courseName = b.courseName
                        ) {
                            TronClassImageHelper.showFullScreenPreview(
                                context,
                                url,
                                title = b.title,
                                courseName = b.courseName
                            )
                        }
                        true
                    }

                    binding.llThumbnailsContainer.addView(card)

                    TronClassImageLoader.load(
                        iv,
                        url,
                        context,
                        targetWidth = thumbSizePx * 2,
                        targetHeight = thumbSizePx * 2
                    )
                }
            }

            // 5. 双轨点击分发
            binding.root.setOnClickListener {
                if (onUnifiedClickListener != null) {
                    onUnifiedClickListener?.invoke(b)
                } else {
                    when (b.platform) {
                        LearningPlatform.TRONCLASS -> {
                            val raw = b.rawTronClassBulletin ?: TronClassBulletin(
                                id = b.originalBulletinId.toLongOrNull() ?: 0L,
                                courseId = b.originalCourseId.toLongOrNull() ?: 0L,
                                title = b.title,
                                content = b.content,
                                courseName = b.courseName,
                                createdAt = b.publishTimeText
                            )
                            onTronClassClick?.invoke(raw)
                        }
                        LearningPlatform.CHAOXING -> {
                            onChaoXingClickListener?.invoke(b)
                        }
                        LearningPlatform.DUAL -> {
                            if (b.rawTronClassBulletin != null) {
                                onTronClassClick?.invoke(b.rawTronClassBulletin)
                            } else {
                                onChaoXingClickListener?.invoke(b)
                            }
                        }
                    }
                }
            }
        }
    }
}

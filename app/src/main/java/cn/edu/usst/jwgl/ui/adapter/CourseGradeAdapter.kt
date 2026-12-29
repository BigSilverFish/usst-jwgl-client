package cn.edu.usst.jwgl.ui.adapter

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.CourseGrade
import cn.edu.usst.jwgl.databinding.ItemCourseGradeBinding

class CourseGradeAdapter : ListAdapter<CourseGrade, CourseGradeAdapter.ViewHolder>(DIFF_CALLBACK) {

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<CourseGrade>() {
            override fun areItemsTheSame(oldItem: CourseGrade, newItem: CourseGrade): Boolean {
                return oldItem.courseId == newItem.courseId &&
                    oldItem.semesterTitle == newItem.semesterTitle &&
                    oldItem.courseName == newItem.courseName
            }

            override fun areContentsTheSame(oldItem: CourseGrade, newItem: CourseGrade): Boolean {
                return oldItem == newItem
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemCourseGradeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(private val binding: ItemCourseGradeBinding) : RecyclerView.ViewHolder(binding.root) {
        private data class TierPalette(
            val bgColor: Int,
            val textColor: Int,
            val barColor: Int
        )

        private val context = binding.root.context
        private val badgeDrawable = GradientDrawable().apply {
            cornerRadius = 12f * context.resources.displayMetrics.density
        }
        private val regularDotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        private val finalDotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }

        private val tierRed = TierPalette(
            bgColor = ContextCompat.getColor(context, R.color.grade_red_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_red_text),
            barColor = ContextCompat.getColor(context, R.color.grade_red_bar)
        )
        private val tierOrange = TierPalette(
            bgColor = ContextCompat.getColor(context, R.color.grade_orange_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_orange_text),
            barColor = ContextCompat.getColor(context, R.color.grade_orange_bar)
        )
        private val tierPurple = TierPalette(
            bgColor = ContextCompat.getColor(context, R.color.grade_purple_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_purple_text),
            barColor = ContextCompat.getColor(context, R.color.grade_purple_bar)
        )
        private val tierBlue = TierPalette(
            bgColor = ContextCompat.getColor(context, R.color.grade_blue_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_blue_text),
            barColor = ContextCompat.getColor(context, R.color.grade_blue_bar)
        )
        private val tierGreen = TierPalette(
            bgColor = ContextCompat.getColor(context, R.color.grade_green_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_green_text),
            barColor = ContextCompat.getColor(context, R.color.grade_green_bar)
        )
        private val tierDefault = TierPalette(
            bgColor = ContextCompat.getColor(context, R.color.surface_variant),
            textColor = ContextCompat.getColor(context, R.color.text_primary),
            barColor = ContextCompat.getColor(context, R.color.text_tertiary)
        )
        private val colorTextTertiary = ContextCompat.getColor(context, R.color.text_tertiary)

        init {
            binding.layoutScoreBadge.background = badgeDrawable
            binding.viewRegularDot.background = regularDotDrawable
            binding.viewFinalDot.background = finalDotDrawable
            binding.gradeProgressBar.setTrackColor(
                ContextCompat.getColor(context, R.color.grade_progress_track)
            )
        }

        fun bind(item: CourseGrade) {
            binding.tvCourseName.text = item.courseName.ifEmpty { "未命名课程" }
            binding.tvCourseCode.text = if (item.courseId.isNotEmpty()) item.courseId else "未知代码"
            val examTypeText = when {
                item.ksxz.isNotEmpty() && item.ksxz != "正常考试" -> "${item.ksxz} · ${item.examType.ifEmpty { "考试" }}"
                else -> item.examType.ifEmpty { "考试" }
            }
            binding.tvExamType.text = examTypeText
            binding.tvCourseCredit.text = "${item.credit} 学分"
            binding.tvSemesterTitle.text = item.semesterTitle.ifEmpty { "其他学期" }

            val overallPalette = paletteForTier(CourseGradeProgressHelper.resolveTier(item.overallScore))
            binding.tvOverallScore.text = CourseGradeProgressHelper.formatScoreText(item.overallScore)
            binding.tvOverallScore.setTextColor(overallPalette.textColor)

            binding.tvGpa.text = String.format("GPA %.2f", item.gpa)
            binding.tvGpa.setTextColor(overallPalette.textColor)

            badgeDrawable.setColor(overallPalette.bgColor)

            val section = CourseGradeProgressHelper.buildSubScoreSection(item)
            if (!section.visible) {
                binding.llSubScoreSection.visibility = View.GONE
                return
            }

            binding.llSubScoreSection.visibility = View.VISIBLE

            val hasBothSegments = section.regular.segmentWeight > 0f && section.finalExam.segmentWeight > 0f

            val regPalette = paletteForTier(section.regular.tier)
            binding.llRegularLabelGroup.visibility = if (section.regular.visible) View.VISIBLE else View.GONE
            binding.viewRegularDot.visibility = if (section.regular.showDot) View.VISIBLE else View.GONE
            binding.viewRegularDot.alpha = if (hasBothSegments) CourseGradeProgressHelper.REGULAR_SOFT_ALPHA else 1f
            regularDotDrawable.setColor(regPalette.barColor)
            binding.tvRegularLabel.text = section.regular.labelText
            binding.tvRegularScore.text = section.regular.scoreText
            binding.tvRegularScore.setTextColor(
                if (section.regular.hasScore) regPalette.textColor else colorTextTertiary
            )

            val finPalette = paletteForTier(section.finalExam.tier)
            binding.llFinalLabelGroup.visibility = if (section.finalExam.visible) View.VISIBLE else View.GONE
            binding.viewFinalDot.visibility = if (section.finalExam.showDot) View.VISIBLE else View.GONE
            binding.viewFinalDot.alpha = 1f
            finalDotDrawable.setColor(finPalette.barColor)
            binding.tvFinalLabel.text = section.finalExam.labelText
            binding.tvFinalScore.text = section.finalExam.scoreText
            binding.tvFinalScore.setTextColor(
                if (section.finalExam.hasScore) finPalette.textColor else colorTextTertiary
            )

            binding.gradeProgressBar.setSegments(
                firstWeight = section.regular.segmentWeight,
                firstPercent = section.regular.progressPercent,
                firstColor = regPalette.barColor,
                secondWeight = section.finalExam.segmentWeight,
                secondPercent = section.finalExam.progressPercent,
                secondColor = finPalette.barColor
            )
        }

        private fun paletteForTier(tier: GradeScoreTier): TierPalette = when (tier) {
            GradeScoreTier.RED -> tierRed
            GradeScoreTier.ORANGE -> tierOrange
            GradeScoreTier.PURPLE -> tierPurple
            GradeScoreTier.BLUE -> tierBlue
            GradeScoreTier.GREEN -> tierGreen
            GradeScoreTier.DEFAULT -> tierDefault
        }
    }
}

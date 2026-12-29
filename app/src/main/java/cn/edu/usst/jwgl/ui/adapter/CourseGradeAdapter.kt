package cn.edu.usst.jwgl.ui.adapter

import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import cn.edu.usst.jwgl.ui.view.PearlBadgeDrawable
import cn.edu.usst.jwgl.ui.view.PearlBreathingClock
import cn.edu.usst.jwgl.ui.view.PearlBreathingPalette
import kotlin.math.roundToInt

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
        private data class BadgeColors(
            val bgColor: Int,
            val textColor: Int
        )

        private data class SubScorePalette(
            val textColor: Int,
            val barColor: Int
        )

        private val context = binding.root.context
        private val density = context.resources.displayMetrics.density
        private val isNightMode =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        private val badgeDrawable = GradientDrawable().apply {
            cornerRadius = 12f * density
        }
        private val pearlBadgeDrawable = PearlBadgeDrawable(density, isNightMode)
        private val regularDotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        private val finalDotDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }

        private val defaultCardBorderColor = ContextCompat.getColor(context, R.color.border)
        private val defaultStrokeWidthPx = (1f * density).roundToInt().coerceAtLeast(1)
        private val haloStrokeWidthPx = (1.25f * density).roundToInt().coerceAtLeast(2)
        private val haloElevationPx = 3.5f * density
        private val pearlTextColor = ContextCompat.getColor(context, R.color.grade_pearl_text)
        private val cardStrokeStops = if (isNightMode) PearlBreathingPalette.cardStrokeDark else PearlBreathingPalette.cardStrokeLight
        private val cardShadowStops = if (isNightMode) PearlBreathingPalette.cardShadowDark else PearlBreathingPalette.cardShadowLight

        // Overall 9-tier GPA badge colors (Scheme C static lower 8 tiers, 2.5 = Indigo)
        private val gpa40Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_green_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_green_text)
        )
        private val gpa35Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_teal_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_teal_text)
        )
        private val gpa30Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_sky_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_sky_text)
        )
        private val gpa25Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_indigo_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_indigo_text)
        )
        private val gpa20Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_purple_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_purple_text)
        )
        private val gpa15Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_orange_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_orange_text)
        )
        private val gpa10Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_deep_orange_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_deep_orange_text)
        )
        private val gpa00Colors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.grade_red_bg),
            textColor = ContextCompat.getColor(context, R.color.grade_red_text)
        )
        private val gpaDefaultColors = BadgeColors(
            bgColor = ContextCompat.getColor(context, R.color.surface_variant),
            textColor = ContextCompat.getColor(context, R.color.text_primary)
        )

        // Sub-score 5-tier static colors: 翡翠 - 晴空 - 紫罗 - 琥珀 - 警示
        private val subGreen = SubScorePalette(
            textColor = ContextCompat.getColor(context, R.color.grade_green_text),
            barColor = ContextCompat.getColor(context, R.color.grade_green_bar)
        )
        private val subSky = SubScorePalette(
            textColor = ContextCompat.getColor(context, R.color.grade_sky_text),
            barColor = ContextCompat.getColor(context, R.color.grade_sky_bar)
        )
        private val subPurple = SubScorePalette(
            textColor = ContextCompat.getColor(context, R.color.grade_purple_text),
            barColor = ContextCompat.getColor(context, R.color.grade_purple_bar)
        )
        private val subAmber = SubScorePalette(
            textColor = ContextCompat.getColor(context, R.color.grade_orange_text),
            barColor = ContextCompat.getColor(context, R.color.grade_orange_bar)
        )
        private val subRed = SubScorePalette(
            textColor = ContextCompat.getColor(context, R.color.grade_red_text),
            barColor = ContextCompat.getColor(context, R.color.grade_red_bar)
        )
        private val subDefault = SubScorePalette(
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

            binding.tvOverallScore.text = CourseGradeProgressHelper.formatScoreText(item.overallScore)
            binding.tvGpa.text = String.format("GPA %.2f", item.gpa)

            val gpaTier = CourseGradeProgressHelper.resolveOverallGpaTier(item.gpa, item.overallScore)
            if (gpaTier == OverallGpaTier.GPA_4_5) {
                binding.layoutScoreBadge.background = pearlBadgeDrawable
                binding.tvOverallScore.setTextColor(pearlTextColor)
                binding.tvGpa.setTextColor(pearlTextColor)

                binding.root.strokeWidth = haloStrokeWidthPx
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    binding.root.cardElevation = haloElevationPx
                }
                binding.root.setBreathingEnabled(true) { eased, cycle ->
                    pearlBadgeDrawable.updatePhase(eased, cycle)
                    binding.root.strokeColor = PearlBreathingClock.interpolateCyclicColor(cardStrokeStops, cycle)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val shadowColor = PearlBreathingClock.interpolateCyclicColor(cardShadowStops, cycle)
                        binding.root.outlineSpotShadowColor = shadowColor
                        binding.root.outlineAmbientShadowColor = shadowColor
                    }
                }
            } else {
                binding.root.setBreathingEnabled(false, null)
                binding.root.strokeWidth = defaultStrokeWidthPx
                binding.root.strokeColor = defaultCardBorderColor
                binding.root.cardElevation = 0f

                val colors = badgeColorsForTier(gpaTier)
                binding.layoutScoreBadge.background = badgeDrawable
                badgeDrawable.setColor(colors.bgColor)
                binding.tvOverallScore.setTextColor(colors.textColor)
                binding.tvGpa.setTextColor(colors.textColor)
            }

            val section = CourseGradeProgressHelper.buildSubScoreSection(item)
            if (!section.visible) {
                binding.llSubScoreSection.visibility = View.GONE
                return
            }

            binding.llSubScoreSection.visibility = View.VISIBLE

            val hasBothSegments = section.regular.segmentWeight > 0f && section.finalExam.segmentWeight > 0f

            val regPalette = subScorePaletteForTier(section.regular.tier)
            binding.llRegularLabelGroup.visibility = if (section.regular.visible) View.VISIBLE else View.GONE
            binding.viewRegularDot.visibility = if (section.regular.showDot) View.VISIBLE else View.GONE
            binding.viewRegularDot.alpha = if (hasBothSegments) CourseGradeProgressHelper.REGULAR_SOFT_ALPHA else 1f
            regularDotDrawable.setColor(regPalette.barColor)
            binding.tvRegularLabel.text = section.regular.labelText
            binding.tvRegularScore.text = section.regular.scoreText
            binding.tvRegularScore.setTextColor(
                if (section.regular.hasScore) regPalette.textColor else colorTextTertiary
            )

            val finPalette = subScorePaletteForTier(section.finalExam.tier)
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

        private fun badgeColorsForTier(tier: OverallGpaTier): BadgeColors = when (tier) {
            OverallGpaTier.GPA_4_5 -> gpa40Colors
            OverallGpaTier.GPA_4_0 -> gpa40Colors
            OverallGpaTier.GPA_3_5 -> gpa35Colors
            OverallGpaTier.GPA_3_0 -> gpa30Colors
            OverallGpaTier.GPA_2_5 -> gpa25Colors
            OverallGpaTier.GPA_2_0 -> gpa20Colors
            OverallGpaTier.GPA_1_5 -> gpa15Colors
            OverallGpaTier.GPA_1_0 -> gpa10Colors
            OverallGpaTier.GPA_0_0 -> gpa00Colors
            OverallGpaTier.DEFAULT -> gpaDefaultColors
        }

        private fun subScorePaletteForTier(tier: GradeScoreTier): SubScorePalette = when (tier) {
            GradeScoreTier.RED -> subRed
            GradeScoreTier.ORANGE -> subAmber
            GradeScoreTier.PURPLE -> subPurple
            GradeScoreTier.BLUE -> subSky
            GradeScoreTier.GREEN -> subGreen
            GradeScoreTier.DEFAULT -> subDefault
        }
    }
}

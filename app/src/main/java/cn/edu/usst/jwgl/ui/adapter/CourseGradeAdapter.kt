package cn.edu.usst.jwgl.ui.adapter

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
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
        private val context = binding.root.context
        private val badgeDrawable = GradientDrawable().apply {
            cornerRadius = 8f * context.resources.displayMetrics.density
        }
        private val tierRed = ContextCompat.getColor(context, R.color.grade_red_bg) to ContextCompat.getColor(context, R.color.grade_red_text)
        private val tierOrange = ContextCompat.getColor(context, R.color.grade_orange_bg) to ContextCompat.getColor(context, R.color.grade_orange_text)
        private val tierPurple = ContextCompat.getColor(context, R.color.grade_purple_bg) to ContextCompat.getColor(context, R.color.grade_purple_text)
        private val tierBlue = ContextCompat.getColor(context, R.color.grade_blue_bg) to ContextCompat.getColor(context, R.color.grade_blue_text)
        private val tierGreen = ContextCompat.getColor(context, R.color.grade_green_bg) to ContextCompat.getColor(context, R.color.grade_green_text)
        private val tierDefault = ContextCompat.getColor(context, R.color.surface_variant) to ContextCompat.getColor(context, R.color.text_primary)

        init {
            binding.layoutScoreBadge.background = badgeDrawable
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

            val (bgColor, textColor) = getScoreTierColors(item.overallScore)
            val scoreText = if (item.overallScore.isNotEmpty()) {
                if (item.overallScore.toDoubleOrNull() != null) "${item.overallScore}分" else item.overallScore
            } else "--"
            binding.tvOverallScore.text = scoreText
            binding.tvOverallScore.setTextColor(textColor)

            binding.tvGpa.text = String.format("GPA %.2f", item.gpa)
            binding.tvGpa.setTextColor(textColor)

            badgeDrawable.setColor(bgColor)

            val psRatioStr = if (item.regularRatio.isNotEmpty() && item.regularRatio != "0") " (${item.regularRatio}%)" else ""
            val psScoreStr = if (item.regularScore.isNotEmpty()) "${item.regularScore}分" else "--"
            binding.tvRegularScore.text = "平时: $psScoreStr$psRatioStr"

            val qmRatioStr = if (item.finalRatio.isNotEmpty() && item.finalRatio != "0") " (${item.finalRatio}%)" else ""
            val qmScoreStr = if (item.finalScore.isNotEmpty()) "${item.finalScore}分" else "--"
            binding.tvFinalScore.text = "期末: $qmScoreStr$qmRatioStr"
        }

        private fun getScoreTierColors(scoreStr: String): Pair<Int, Int> {
            val score = scoreStr.toDoubleOrNull()
            return when {
                score != null -> when {
                    score < 60.0 -> tierRed
                    score < 70.0 -> tierOrange
                    score < 80.0 -> tierPurple
                    score < 90.0 -> tierBlue
                    else -> tierGreen
                }
                scoreStr.contains("不及格") || scoreStr.contains("不合格") -> tierRed
                scoreStr.contains("及格") || scoreStr.contains("合格") -> tierOrange
                scoreStr.contains("中等") -> tierPurple
                scoreStr.contains("良好") -> tierBlue
                scoreStr.contains("优秀") -> tierGreen
                else -> tierDefault
            }
        }
    }
}

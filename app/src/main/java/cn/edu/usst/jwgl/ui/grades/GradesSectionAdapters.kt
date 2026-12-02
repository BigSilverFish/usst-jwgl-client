package cn.edu.usst.jwgl.ui.grades

import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.data.model.CourseGrade
import cn.edu.usst.jwgl.databinding.ItemCourseGradeBinding
import cn.edu.usst.jwgl.databinding.ItemGradesOverviewCardBinding
import cn.edu.usst.jwgl.ui.adapter.CourseGradeAdapter

internal data class GradesOverviewState(
    val creditsTitle: String = "累计修读学分",
    val creditsValue: String = "--",
    val avgScoreTitle: String = "加权平均分",
    val avgScoreValue: String = "--",
    val gpaTitle: String = "平均学分绩点",
    val gpaValue: String = "--"
)

internal class PortraitGradesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed interface Row
    private data class OverviewRow(val state: GradesOverviewState) : Row
    private data class CourseRow(val grade: CourseGrade) : Row
    private object WatermarkRow : Row

    companion object {
        private const val VIEW_TYPE_OVERVIEW = 0
        internal const val VIEW_TYPE_COURSE = 1
        private const val VIEW_TYPE_WATERMARK = 2

        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean {
                return when {
                    oldItem is OverviewRow && newItem is OverviewRow -> true
                    oldItem is WatermarkRow && newItem is WatermarkRow -> true
                    oldItem is CourseRow && newItem is CourseRow ->
                        oldItem.grade.courseId == newItem.grade.courseId &&
                            oldItem.grade.semesterTitle == newItem.grade.semesterTitle &&
                            oldItem.grade.courseName == newItem.grade.courseName
                    else -> false
                }
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
        }
    }

    private val differ = AsyncListDiffer(this, DIFF_CALLBACK)
    private var overviewState = GradesOverviewState()
    private var courses: List<CourseGrade> = emptyList()

    fun submit(
        newState: GradesOverviewState,
        newCourses: List<CourseGrade>,
        onCommitted: (() -> Unit)? = null
    ) {
        overviewState = newState
        courses = newCourses
        dispatchSnapshot(onCommitted)
    }

    fun showPlaceholderIfEmpty() {
        if (differ.currentList.isEmpty()) {
            dispatchSnapshot(null)
        }
    }

    fun submitOverview(newState: GradesOverviewState) {
        if (overviewState == newState) return
        overviewState = newState
        dispatchSnapshot(null)
    }

    fun submitCourses(newCourses: List<CourseGrade>, onCommitted: (() -> Unit)? = null) {
        courses = newCourses
        dispatchSnapshot(onCommitted)
    }

    private fun dispatchSnapshot(onCommitted: (() -> Unit)?) {
        val rows = ArrayList<Row>(courses.size + 2)
        rows.add(OverviewRow(overviewState))
        for (course in courses) {
            rows.add(CourseRow(course))
        }
        rows.add(WatermarkRow)
        if (onCommitted != null) {
            differ.submitList(rows, Runnable(onCommitted))
        } else {
            differ.submitList(rows)
        }
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int {
        return when (differ.currentList[position]) {
            is OverviewRow -> VIEW_TYPE_OVERVIEW
            is CourseRow -> VIEW_TYPE_COURSE
            WatermarkRow -> VIEW_TYPE_WATERMARK
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_OVERVIEW -> {
                val binding = ItemGradesOverviewCardBinding.inflate(inflater, parent, false)
                OverviewViewHolder(binding)
            }
            VIEW_TYPE_COURSE -> {
                val binding = ItemCourseGradeBinding.inflate(inflater, parent, false)
                CourseGradeAdapter.ViewHolder(binding)
            }
            else -> {
                val density = parent.resources.displayMetrics.density
                val tv = TextView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (-4 * density).toInt()
                    }
                    gravity = Gravity.CENTER
                    text = "GitHub@BigSilverFish"
                    setTextColor(Color.parseColor("#C0C0C0"))
                    textSize = 11f
                    setPadding(0, (2 * density).toInt(), 0, (4 * density).toInt())
                }
                WatermarkViewHolder(tv)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = differ.currentList[position]) {
            is OverviewRow -> (holder as OverviewViewHolder).bind(row.state)
            is CourseRow -> (holder as CourseGradeAdapter.ViewHolder).bind(row.grade)
            WatermarkRow -> Unit
        }
    }

    class OverviewViewHolder(private val binding: ItemGradesOverviewCardBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(state: GradesOverviewState) {
            binding.tvCreditsTitle.text = state.creditsTitle
            binding.tvCumulativeCredits.text = state.creditsValue
            binding.tvAvgScoreTitle.text = state.avgScoreTitle
            binding.tvCumulativeAvgScore.text = state.avgScoreValue
            binding.tvGpaTitle.text = state.gpaTitle
            binding.tvCumulativeGpa.text = state.gpaValue
        }
    }

    class WatermarkViewHolder(view: TextView) : RecyclerView.ViewHolder(view)
}

internal object GradesLayoutPerfHelper {

    fun shouldRebuildLayoutManager(
        appliedSpanCount: Int,
        targetSpanCount: Int,
        appliedConcatHeader: Boolean?,
        targetConcatHeader: Boolean,
        hasLayoutManager: Boolean
    ): Boolean {
        return !hasLayoutManager ||
            appliedSpanCount != targetSpanCount ||
            appliedConcatHeader != targetConcatHeader
    }

    fun spanSizeForPosition(
        position: Int,
        totalCount: Int,
        spanCount: Int,
        hasHeaderAndFooter: Boolean
    ): Int {
        if (!hasHeaderAndFooter || spanCount <= 1) return 1
        return if (position == 0 || position == totalCount - 1) spanCount else 1
    }

    fun gridColumnForPosition(
        position: Int,
        totalCount: Int,
        spanCount: Int,
        hasHeaderAndFooter: Boolean
    ): Int {
        if (spanCount <= 1) return -1
        return if (hasHeaderAndFooter) {
            if (position <= 0 || position >= totalCount - 1) -1 else (position - 1) % spanCount
        } else {
            position % spanCount
        }
    }
}

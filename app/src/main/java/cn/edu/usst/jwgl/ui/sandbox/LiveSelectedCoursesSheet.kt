package cn.edu.usst.jwgl.ui.sandbox

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.util.SelectionScheduleFormatter
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class LiveSelectedCoursesSheet : BottomSheetDialogFragment() {

    private var courses: List<SelectedCourseItem> = emptyList()
    private var onDropCourse: ((SelectedCourseItem, () -> Unit) -> Unit)? = null
    private var onRefreshRequested: ((() -> Unit) -> Unit)? = null

    private var tvSummary: TextView? = null
    private var pbLoading: ProgressBar? = null
    private var rvCourses: RecyclerView? = null
    private var llEmpty: LinearLayout? = null
    private var adapter: SelectedAdapter? = null

    companion object {
        const val TAG = "LiveSelectedCoursesSheet"

        fun newInstance(
            courses: List<SelectedCourseItem>,
            onDropCourse: (SelectedCourseItem, () -> Unit) -> Unit,
            onRefreshRequested: ((() -> Unit) -> Unit)? = null
        ): LiveSelectedCoursesSheet {
            return LiveSelectedCoursesSheet().apply {
                this.courses = courses
                this.onDropCourse = onDropCourse
                this.onRefreshRequested = onRefreshRequested
            }
        }
    }

    fun updateCourses(newCourses: List<SelectedCourseItem>) {
        this.courses = newCourses
        if (view != null) renderList()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.bottom_sheet_live_selected, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        tvSummary = view.findViewById(R.id.tvLiveSelectedSummary)
        pbLoading = view.findViewById(R.id.pbLiveSelectedLoading)
        rvCourses = view.findViewById(R.id.rvLiveSelectedCourses)
        llEmpty = view.findViewById(R.id.llLiveSelectedEmpty)

        val btnRefresh = view.findViewById<ImageView>(R.id.btnRefreshLiveSelected)
        val btnClose = view.findViewById<ImageView>(R.id.btnCloseLiveSelected)

        adapter = SelectedAdapter { item -> confirmDrop(item) }
        rvCourses?.layoutManager = LinearLayoutManager(requireContext())
        rvCourses?.adapter = adapter

        btnClose.setOnClickListener { dismiss() }
        btnRefresh.setOnClickListener {
            val cb = onRefreshRequested ?: return@setOnClickListener
            pbLoading?.visibility = View.VISIBLE
            cb.invoke { pbLoading?.visibility = View.GONE }
        }

        renderList()
    }

    private fun renderList() {
        val totalCredits = courses.sumOf { it.credit }
        tvSummary?.text = "已选 ${courses.size} 门课程 · 共 ${"%.1f".format(totalCredits)} 学分"
        if (courses.isEmpty()) {
            rvCourses?.visibility = View.GONE
            llEmpty?.visibility = View.VISIBLE
        } else {
            llEmpty?.visibility = View.GONE
            rvCourses?.visibility = View.VISIBLE
            adapter?.submitList(courses.toList())
        }
    }

    private fun confirmDrop(item: SelectedCourseItem) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("确认实时退选")
            .setMessage("确定向教务系统发送退选请求，退掉【${item.courseName}】(${item.className.ifBlank { item.courseId }}) 吗？\n退选后名额将立即释放。")
            .setPositiveButton("确定退选") { _, _ ->
                pbLoading?.visibility = View.VISIBLE
                onDropCourse?.invoke(item) {
                    if (view != null) pbLoading?.visibility = View.GONE
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private class SelectedAdapter(
        private val onDropClick: (SelectedCourseItem) -> Unit
    ) : ListAdapter<SelectedCourseItem, SelectedAdapter.VH>(DIFF) {

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<SelectedCourseItem>() {
                override fun areItemsTheSame(a: SelectedCourseItem, b: SelectedCourseItem): Boolean =
                    a.jxbId == b.jxbId || (a.courseId == b.courseId && a.doJxbId == b.doJxbId)

                override fun areContentsTheSame(a: SelectedCourseItem, b: SelectedCourseItem): Boolean =
                    a == b
            }
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvSelectedCourseName)
            val tvCredit: TextView = view.findViewById(R.id.tvSelectedCourseCredit)
            val tvDetail: TextView = view.findViewById(R.id.tvSelectedCourseDetail)
            val tvSchedule: TextView = view.findViewById(R.id.tvSelectedCourseSchedule)
            val btnDrop: MaterialButton = view.findViewById(R.id.btnDropSelectedCourse)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_live_selected_course, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = getItem(position)
            holder.tvName.text = item.courseName
            holder.tvCredit.text = "${"%.1f".format(item.credit)}分"
            val shortCls = item.className.substringAfter(")-", item.className).ifBlank { item.courseId }
            holder.tvDetail.text = "$shortCls · ${item.teacherInfo.ifBlank { "教师待定" }}"
            val loc = SelectionScheduleFormatter.formatLocationForDisplay(item.location, "地点待定")
            val sched = SelectionScheduleFormatter.formatScheduleForDisplay(item.scheduleTime, "时间待定")
            holder.tvSchedule.text = "$sched @$loc"
            holder.btnDrop.setOnClickListener { onDropClick(item) }
        }
    }
}

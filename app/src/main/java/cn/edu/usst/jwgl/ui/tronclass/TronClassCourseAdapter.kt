package cn.edu.usst.jwgl.ui.tronclass

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.databinding.ItemTronclassCourseBinding

class TronClassCourseAdapter(
    private val onTronClassClick: ((TronClassCourse) -> Unit)? = null
) : RecyclerView.Adapter<TronClassCourseAdapter.CourseViewHolder>() {

    private val differ = HomeAdapterDiffer<UnifiedCourse>(this) { it.unifiedId }
    var isMultiPlatformMode: Boolean = false
    private var activeRollcallCourseIds: Set<String> = emptySet()
    var onChaoXingClickListener: ((UnifiedCourse) -> Unit)? = null
    var onUnifiedClickListener: ((UnifiedCourse) -> Unit)? = null
    var onCourseLongClickListener: ((UnifiedCourse) -> Boolean)? = null

    fun updateData(newItems: List<TronClassCourse>) {
        this.isMultiPlatformMode = false
        this.activeRollcallCourseIds = emptySet()
        differ.submit(newItems.map { UnifiedCourse.fromTronClass(it) }, multiPlatform = false)
    }

    fun updateUnifiedData(
        newItems: List<UnifiedCourse>,
        multiPlatform: Boolean = false,
        activeRollcallCourseIds: Set<String> = emptySet()
    ) {
        this.isMultiPlatformMode = multiPlatform
        this.activeRollcallCourseIds = activeRollcallCourseIds
        val rollcallSignature = activeRollcallCourseIds.sorted().joinToString("|").hashCode().toLong()
        differ.submit(newItems, multiPlatform = multiPlatform, presentationBucket = rollcallSignature)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CourseViewHolder {
        val binding = ItemTronclassCourseBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CourseViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CourseViewHolder, position: Int) {
        val row = differ.getItem(position)
        holder.bind(row.item, row.multiPlatform)
    }

    override fun getItemCount(): Int = differ.itemCount

    inner class CourseViewHolder(private val binding: ItemTronclassCourseBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(course: UnifiedCourse, multiPlatform: Boolean) {
            val context = binding.root.context
            val density = context.resources.displayMetrics.density

            // 1. 课程名永远顶格左对齐，不再拼接【畅课】/【学习通】文字括号
            binding.tvCourseTitle.text = course.cleanName

            // 2. 方案一：左侧平台细色条 + 第二行双平台并排胶囊徽标
            LearningPlatformBadgeHelper.applyLeftAccentBar(
                barView = binding.viewPlatformBar,
                platform = course.platform,
                isMultiPlatformMode = multiPlatform,
                showInSinglePlatform = true
            )
            LearningPlatformBadgeHelper.applyPlatformPills(
                tcBadge = binding.tvPlatformBadgeTc,
                cxBadge = binding.tvPlatformBadgeCx,
                platform = course.platform,
                isMultiPlatformMode = multiPlatform
            )

            // 3. 精简副标题（教师存在时省略泛化的“上海理工大学”）
            val teacher = course.teacherName.trim()
            val dept = course.department?.trim().orEmpty().let {
                if (it == "上海理工大学" && teacher.isNotBlank()) "" else it
            }
            val code = course.courseCode?.trim() ?: ""

            val sub = when {
                teacher.isNotBlank() && dept.isNotBlank() -> "$teacher · $dept"
                teacher.isNotBlank() -> teacher
                dept.isNotBlank() && code.isNotBlank() -> "$code · $dept"
                dept.isNotBlank() -> dept
                code.isNotBlank() -> code
                else -> "课程代码未标明"
            }
            binding.tvCourseSub.text = sub

            // 4. 右侧状态胶囊（签到中 > N 待办 > 留空）
            val isRolling = course.unifiedId in activeRollcallCourseIds
            val todoCount = course.uncompletedTodoCount
            when {
                isRolling -> {
                    val bg = ContextCompat.getColor(context, R.color.grade_blue_bg)
                    val fg = ContextCompat.getColor(context, R.color.grade_blue_text)
                    binding.llCourseStatusBadge.visibility = View.VISIBLE
                    binding.llCourseStatusBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 100f * density
                        setColor(bg)
                    }
                    binding.viewCourseStatusDot.visibility = View.VISIBLE
                    binding.viewCourseStatusDot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(fg)
                    }
                    binding.tvCourseStatusText.text = "签到中"
                    binding.tvCourseStatusText.setTextColor(fg)
                }
                todoCount > 0 -> {
                    val bg = ContextCompat.getColor(context, R.color.grade_red_bg)
                    val fg = ContextCompat.getColor(context, R.color.grade_red_text)
                    binding.llCourseStatusBadge.visibility = View.VISIBLE
                    binding.llCourseStatusBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 100f * density
                        setColor(bg)
                    }
                    binding.viewCourseStatusDot.visibility = View.GONE
                    binding.tvCourseStatusText.text = "$todoCount 待办"
                    binding.tvCourseStatusText.setTextColor(fg)
                }
                else -> {
                    binding.llCourseStatusBadge.visibility = View.GONE
                }
            }

            // 5. 双轨点击分发
            binding.root.setOnClickListener {
                if (onUnifiedClickListener != null) {
                    onUnifiedClickListener?.invoke(course)
                } else {
                    when (course.platform) {
                        LearningPlatform.TRONCLASS -> {
                            val raw = course.rawTronClassCourse ?: TronClassCourse(
                                id = course.originalCourseId.toLongOrNull() ?: 0L,
                                name = course.name,
                                courseCode = course.courseCode,
                                cover = course.coverUrl,
                                instructors = if (course.teacherName.isNotBlank()) listOf(course.teacherName) else emptyList()
                            )
                            onTronClassClick?.invoke(raw)
                        }
                        LearningPlatform.CHAOXING -> {
                            if (onChaoXingClickListener != null) {
                                onChaoXingClickListener?.invoke(course)
                            } else {
                                onUnifiedClickListener?.invoke(course)
                            }
                        }
                        LearningPlatform.DUAL -> {
                            if (onUnifiedClickListener != null) {
                                onUnifiedClickListener?.invoke(course)
                            } else if (course.rawTronClassCourse != null) {
                                onTronClassClick?.invoke(course.rawTronClassCourse)
                            }
                        }
                    }
                }
            }

            // 6. 长按事件 (支持纯超星课程手动设置学期等管理操作)
            binding.root.setOnLongClickListener {
                onCourseLongClickListener?.invoke(course) ?: false
            }
        }
    }
}

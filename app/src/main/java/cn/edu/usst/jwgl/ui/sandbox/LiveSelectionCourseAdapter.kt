package cn.edu.usst.jwgl.ui.sandbox

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.SelectionFilterCriteria
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import cn.edu.usst.jwgl.data.sandbox.LiveClassSmartActionType
import cn.edu.usst.jwgl.data.sandbox.LiveClassVisualStatus
import cn.edu.usst.jwgl.data.sandbox.LiveCourseVisualStatus
import cn.edu.usst.jwgl.data.sandbox.LiveSelectionStatusResolver
import cn.edu.usst.jwgl.util.SelectionScheduleFormatter
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

class LiveSelectionCourseAdapter(
    private val onFetchClasses: (SelectionCourse, forceRefresh: Boolean, (List<TeachingClass>?, String?) -> Unit) -> Unit,
    private val onSelectClass: (SelectionCourse, TeachingClass) -> Unit,
    private val onDropClass: (SelectionCourse, TeachingClass, SelectedCourseItem) -> Unit,
    private val onSwitchClass: (SelectionCourse, TeachingClass, SelectedCourseItem) -> Unit,
    private val onAddToSandbox: (SelectionCourse, TeachingClass) -> Unit = { _, _ -> }
) : ListAdapter<SelectionCourse, LiveSelectionCourseAdapter.ViewHolder>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<SelectionCourse>() {
            override fun areItemsTheSame(a: SelectionCourse, b: SelectionCourse): Boolean =
                a.courseUniqueId == b.courseUniqueId

            override fun areContentsTheSame(a: SelectionCourse, b: SelectionCourse): Boolean =
                a == b
        }
    }

    private var rawCourses: List<SelectionCourse> = emptyList()
    private var selectedCourses: List<SelectedCourseItem> = emptyList()
    private var filterCriteria: SelectionFilterCriteria = SelectionFilterCriteria()
    private var keyword: String = ""
    private var channelState: SelectionChannelState = SelectionChannelState.PREVIEW_ONLY
    private var isOfflineSnapshot: Boolean = false
    private var sandboxEntries: List<SandboxEntry> = emptyList()
    private val expandedIds = mutableSetOf<String>()
    private val loadingIds = mutableSetOf<String>()
    private val localClassesMap = mutableMapOf<String, List<TeachingClass>>()

    var onVisibleCountChanged: ((Int) -> Unit)? = null

    fun submitState(
        courses: List<SelectionCourse>,
        selected: List<SelectedCourseItem>,
        criteria: SelectionFilterCriteria,
        keyword: String,
        channelState: SelectionChannelState = SelectionChannelState.PREVIEW_ONLY,
        isOfflineSnapshot: Boolean = false,
        sandboxEntries: List<SandboxEntry> = emptyList()
    ) {
        this.rawCourses = courses
        this.selectedCourses = selected
        this.filterCriteria = criteria
        this.keyword = keyword
        this.channelState = channelState
        this.isOfflineSnapshot = isOfflineSnapshot
        this.sandboxEntries = sandboxEntries
        applyLocalFilter()
    }

    fun updateSandboxEntries(entries: List<SandboxEntry>) {
        this.sandboxEntries = entries
        notifyDataSetChanged()
    }

    fun updateSelected(selected: List<SelectedCourseItem>) {
        this.selectedCourses = selected
        notifyDataSetChanged()
    }

    fun refreshCourseClasses(courseUniqueId: String, freshClasses: List<TeachingClass>) {
        localClassesMap[courseUniqueId] = freshClasses
        loadingIds.remove(courseUniqueId)
        applyLocalFilter()
    }

    fun invalidateAndCollapseAll() {
        expandedIds.clear()
        loadingIds.clear()
        localClassesMap.clear()
    }

    private fun applyLocalFilter() {
        val kw = keyword.trim()
        val filtered = rawCourses.filter { c ->
            val cached = localClassesMap[c.courseUniqueId]
                ?: CourseSelectionService.getCachedClasses(c.courseUniqueId)
            if (!filterCriteria.matchesCourse(c, cached)) return@filter false

            val kwMatch = kw.isEmpty() ||
                c.courseName.contains(kw, ignoreCase = true) ||
                c.courseId.contains(kw, ignoreCase = true)
            if (!kwMatch) return@filter false

            if (filterCriteria.isClassLevelActive()) {
                if (cached == null) return@filter true // 尚未拉取前保留展示以免列表清空，点击即拉
                cached.any { filterCriteria.matchesClass(it) }
            } else {
                true
            }
        }
        submitList(filtered) {
            onVisibleCountChanged?.invoke(filtered.size)
        }
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cardCourse: MaterialCardView = view.findViewById(R.id.cardLiveCourse)
        val llHeader: LinearLayout = view.findViewById(R.id.llLiveCourseHeader)
        val tvName: TextView = view.findViewById(R.id.tvLiveCourseName)
        val tvStatusPill: TextView = view.findViewById(R.id.tvLiveCourseStatusPill)
        val tvMeta: TextView = view.findViewById(R.id.tvLiveCourseMeta)
        val ivArrow: ImageView = view.findViewById(R.id.ivLiveExpandArrow)
        val llClassesSection: LinearLayout = view.findViewById(R.id.llLiveClassesSection)
        val pbLoading: ProgressBar = view.findViewById(R.id.pbLiveClassesLoading)
        val tvEmpty: TextView = view.findViewById(R.id.tvLiveClassesEmpty)
        val llClassesContainer: LinearLayout = view.findViewById(R.id.llLiveClassesContainer)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_live_selection_course, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val course = getItem(position)
        val ctx = holder.itemView.context

        holder.tvName.text = course.courseName
        val nature = course.courseTypeName.ifBlank { "课程" }
        val attrPart = course.attribution.trim()
            .takeIf { it.isNotEmpty() && !it.equals(nature, ignoreCase = true) }
            ?.let { " · $it" }
            .orEmpty()
        val collegePart = course.collegeName.trim()
            .takeIf { it.isNotEmpty() }
            ?.let { " · $it" }
            .orEmpty()
        val retakeTag = if (course.isRetake) " · 重修" else ""
        holder.tvMeta.text = "${course.courseId} · ${"%.1f".format(course.credit)}学分 · $nature$attrPart$collegePart$retakeTag · 已选${course.selectedCount}人"

        val selectedForCourse = selectedCourses.firstOrNull {
            it.courseId == course.courseId || it.courseUniqueId == course.courseUniqueId
        }
        val courseStatus = LiveSelectionStatusResolver.resolveCourseStatus(
            course = course,
            selectedCourses = selectedCourses,
            sandboxEntries = sandboxEntries
        )
        val density = ctx.resources.displayMetrics.density
        val strokeDefaultPx = (1f * density).toInt().coerceAtLeast(1)
        val strokeActivePx = (1.25f * density).toInt().coerceAtLeast(1)

        when (courseStatus) {
            LiveCourseVisualStatus.PRESWITCH -> {
                holder.cardCourse.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preswitch_bg))
                holder.cardCourse.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preswitch_stroke)
                holder.cardCourse.strokeWidth = strokeActivePx
                holder.tvStatusPill.visibility = View.VISIBLE
                holder.tvStatusPill.text = "⇄ 已预换选"
                holder.tvStatusPill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_orange_bg))
                holder.tvStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))
            }
            LiveCourseVisualStatus.SELECTED -> {
                holder.cardCourse.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_selected_bg))
                holder.cardCourse.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_selected_stroke)
                holder.cardCourse.strokeWidth = strokeActivePx
                holder.tvStatusPill.visibility = View.VISIBLE
                holder.tvStatusPill.text = "✓ 已选"
                holder.tvStatusPill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                holder.tvStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
            }
            LiveCourseVisualStatus.PRESELECTED -> {
                holder.cardCourse.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preselected_bg))
                holder.cardCourse.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preselected_stroke)
                holder.cardCourse.strokeWidth = strokeActivePx
                holder.tvStatusPill.visibility = View.VISIBLE
                holder.tvStatusPill.text = "已预选"
                holder.tvStatusPill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_blue_bg))
                holder.tvStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.grade_blue_text))
            }
            LiveCourseVisualStatus.NONE -> {
                holder.cardCourse.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.surface))
                holder.cardCourse.strokeColor = ContextCompat.getColor(ctx, R.color.border)
                holder.cardCourse.strokeWidth = strokeDefaultPx
                holder.tvStatusPill.visibility = View.GONE
            }
        }

        val isExpanded = course.courseUniqueId in expandedIds
        holder.ivArrow.rotation = if (isExpanded) 180f else 0f
        holder.llClassesSection.visibility = if (isExpanded) View.VISIBLE else View.GONE

        holder.llHeader.setOnClickListener {
            if (isExpanded) {
                expandedIds.remove(course.courseUniqueId)
                notifyItemChanged(holder.bindingAdapterPosition)
            } else {
                expandedIds.add(course.courseUniqueId)
                loadingIds.add(course.courseUniqueId)
                notifyItemChanged(holder.bindingAdapterPosition)
                onFetchClasses(course, true) { classes, _ ->
                    loadingIds.remove(course.courseUniqueId)
                    if (classes != null) {
                        localClassesMap[course.courseUniqueId] = classes
                    }
                    val idx = currentList.indexOfFirst { it.courseUniqueId == course.courseUniqueId }
                    if (idx >= 0) notifyItemChanged(idx)
                }
            }
        }

        if (!isExpanded) return

        val isLoading = course.courseUniqueId in loadingIds
        holder.pbLoading.visibility = if (isLoading) View.VISIBLE else View.GONE

        val rawClasses = localClassesMap[course.courseUniqueId]
            ?: CourseSelectionService.getCachedClasses(course.courseUniqueId)
        val visibleClasses = if (filterCriteria.isClassLevelActive()) {
            rawClasses?.filter { filterCriteria.matchesClass(it) }
        } else {
            rawClasses
        }

        holder.llClassesContainer.removeAllViews()
        if (visibleClasses == null) {
            holder.tvEmpty.visibility = View.GONE
            return
        }
        if (visibleClasses.isEmpty()) {
            holder.tvEmpty.visibility = View.VISIBLE
            holder.tvEmpty.text = if (filterCriteria.isClassLevelActive()) {
                "暂无满足当前余量/时段条件的教学班"
            } else {
                "该课程下暂无当前账号可选教学班"
            }
            return
        }

        holder.tvEmpty.visibility = View.GONE
        val inflater = LayoutInflater.from(ctx)
        for ((idx, tc) in visibleClasses.withIndex()) {
            val row = inflater.inflate(R.layout.item_live_teaching_class, holder.llClassesContainer, false)
            val cardTc = row.findViewById<MaterialCardView>(R.id.cardLiveTc)
            val tvTitle = row.findViewById<TextView>(R.id.tvLiveTcTitle)
            val tvSeats = row.findViewById<TextView>(R.id.tvLiveTcSeats)
            val tvSchedule = row.findViewById<TextView>(R.id.tvLiveTcSchedule)
            val btnAction = row.findViewById<MaterialButton>(R.id.btnLiveTcAction)

            val clsCode = tc.getFormattedClassCode(fallbackIndex = idx)
            tvTitle.text = "$clsCode · ${formatTeacherDisplay(tc.teacherInfo)}"

            when {
                !tc.hasSeatData -> {
                    tvSeats.text = if (tc.teachingMode == "全校课表补充") "全校参考" else "余量未知"
                    tvSeats.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_variant))
                    tvSeats.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
                tc.remainingCapacity > 0 -> {
                    tvSeats.text = "余 ${tc.remainingCapacity}/${tc.capacity}"
                    tvSeats.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                    tvSeats.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
                }
                else -> {
                    tvSeats.text = "满员 (${tc.selectedCount}/${tc.capacity})"
                    tvSeats.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_red_bg))
                    tvSeats.setTextColor(ContextCompat.getColor(ctx, R.color.grade_red_text))
                }
            }

            val campusStr = if (tc.campus.isNotBlank()) " · ${tc.campus}" else ""
            val schedText = SelectionScheduleFormatter.formatScheduleForDisplay(tc.scheduleTime, "时段待定")
            val locText = SelectionScheduleFormatter.formatLocationForDisplay(tc.location, "待定")
            tvSchedule.text = "$schedText @$locText$campusStr"

            val classStatus = LiveSelectionStatusResolver.resolveClassStatus(
                tc = tc,
                course = course,
                selectedCourses = selectedCourses,
                sandboxEntries = sandboxEntries
            )
            when (classStatus) {
                LiveClassVisualStatus.SELECTED -> {
                    cardTc.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_selected_bg))
                    cardTc.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_selected_stroke)
                    cardTc.strokeWidth = strokeDefaultPx
                }
                LiveClassVisualStatus.PRESWITCH -> {
                    cardTc.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preswitch_bg))
                    cardTc.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preswitch_stroke)
                    cardTc.strokeWidth = strokeDefaultPx
                }
                LiveClassVisualStatus.PRESELECTED -> {
                    cardTc.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preselected_bg))
                    cardTc.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preselected_stroke)
                    cardTc.strokeWidth = strokeDefaultPx
                }
                LiveClassVisualStatus.NONE -> {
                    cardTc.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.surface_container))
                    cardTc.strokeWidth = 0
                }
            }

            val exactSelected = selectedCourses.firstOrNull {
                (tc.jxbId.isNotBlank() && it.jxbId == tc.jxbId) ||
                    (tc.className.isNotBlank() && it.className == tc.className)
            }

            val smartAction = LiveSelectionStatusResolver.resolveClassSmartAction(
                course = course,
                tc = tc,
                channelState = channelState,
                isOfflineSnapshot = isOfflineSnapshot,
                exactSelected = exactSelected,
                selectedForCourse = selectedForCourse,
                classStatus = classStatus
            )
            btnAction.text = smartAction.label
            btnAction.strokeWidth = 0

            when (smartAction.type) {
                LiveClassSmartActionType.DROP -> {
                    btnAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_red_bg))
                    btnAction.setTextColor(ContextCompat.getColor(ctx, R.color.grade_red_text))
                    btnAction.setOnClickListener {
                        if (exactSelected != null) onDropClass(course, tc, exactSelected)
                    }
                }
                LiveClassSmartActionType.SANDBOX_PRESWITCH -> {
                    val checked = classStatus == LiveClassVisualStatus.PRESWITCH
                    btnAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_orange_bg))
                    btnAction.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))
                    if (checked) {
                        btnAction.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.live_card_preswitch_stroke))
                        btnAction.strokeWidth = strokeDefaultPx
                    }
                    btnAction.setOnClickListener { onAddToSandbox(course, tc) }
                }
                LiveClassSmartActionType.SANDBOX_PRESELECT -> {
                    val checked = classStatus == LiveClassVisualStatus.PRESELECTED
                    btnAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_blue_bg))
                    btnAction.setTextColor(ContextCompat.getColor(ctx, R.color.grade_blue_text))
                    if (checked) {
                        btnAction.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.live_card_preselected_stroke))
                        btnAction.strokeWidth = strokeDefaultPx
                    }
                    btnAction.setOnClickListener { onAddToSandbox(course, tc) }
                }
                LiveClassSmartActionType.LIVE_SWITCH -> {
                    btnAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_orange_bg))
                    btnAction.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))
                    btnAction.setOnClickListener {
                        if (selectedForCourse != null) onSwitchClass(course, tc, selectedForCourse)
                    }
                }
                LiveClassSmartActionType.LIVE_TRY_SELECT -> {
                    btnAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface))
                    btnAction.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    btnAction.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.border))
                    btnAction.strokeWidth = strokeDefaultPx
                    btnAction.setOnClickListener { onSelectClass(course, tc) }
                }
                LiveClassSmartActionType.LIVE_SELECT -> {
                    btnAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                    btnAction.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
                    btnAction.setOnClickListener { onSelectClass(course, tc) }
                }
            }

            holder.llClassesContainer.addView(row)
        }
    }

    private fun formatTeacherDisplay(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "教师待定"
        val entries = trimmed.split(Regex("[;；,，]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { token ->
                val parts = token.split("/").map { it.trim() }
                when {
                    parts.size >= 3 -> {
                        val name = parts[1].ifBlank { parts[0] }
                        val title = parts[2]
                        if (title.isNotEmpty() && title != "无") "$name($title)" else name
                    }
                    parts.size == 2 -> {
                        val firstIsId = parts[0].isNotEmpty() && parts[0].all(Char::isDigit)
                        if (firstIsId) {
                            parts[1].ifBlank { parts[0] }
                        } else {
                            val name = parts[0]
                            val title = parts[1]
                            if (title.isNotEmpty() && title != "无") "$name($title)" else name
                        }
                    }
                    else -> token
                }
            }
        return if (entries.isNotEmpty()) entries.joinToString("、") else "教师待定"
    }
}

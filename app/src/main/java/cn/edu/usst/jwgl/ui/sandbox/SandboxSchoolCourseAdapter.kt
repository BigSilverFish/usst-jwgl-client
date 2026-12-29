package cn.edu.usst.jwgl.ui.sandbox

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CandidatePlanRelation
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxAuditReport
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.WarningLevel
import cn.edu.usst.jwgl.data.sandbox.AcademicPlanClassificationIndex
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import cn.edu.usst.jwgl.util.buildIconLines
import cn.edu.usst.jwgl.util.setStartVectorIcon
import com.google.android.material.button.MaterialButton

class SandboxSchoolCourseAdapter(
    private val onAddClicked: (MergedSchoolCourse, SandboxAuditReport) -> Unit,
    private val onLoadMore: () -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_COURSE = 0
        private const val TYPE_LOAD_MORE = 1
    }

    private var courses: List<MergedSchoolCourse> = emptyList()
    private var totalAvailableCount: Int = 0
    private var currentPlan: SandboxPlan = SandboxPlan(name = "", semesterCode = "")
    private var studentProfile: StudentProfile? = null
    private var studentMajorCode: String = ""
    private var effectiveCampus: String = ""
    private var studyTerm: Int = 0
    private var rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    private var academicCourses: List<AcademicCourse> = emptyList()
    private var authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    private var planClassificationIndex: AcademicPlanClassificationIndex =
        SandboxRuleEngine.buildPlanClassificationIndex(emptyList())
    private var switchingPresetEntry: SandboxEntry? = null

    fun submitState(
        courses: List<MergedSchoolCourse>,
        plan: SandboxPlan,
        profile: StudentProfile?,
        studentMajorCode: String,
        effectiveCampus: String,
        studyTerm: Int,
        rules: SandboxRulesConfig,
        academicCourses: List<AcademicCourse>,
        switchingPresetEntry: SandboxEntry?,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null,
        totalAvailableCount: Int = courses.size
    ) {
        this.courses = courses
        this.totalAvailableCount = maxOf(totalAvailableCount, courses.size)
        this.currentPlan = plan
        this.studentProfile = profile
        this.studentMajorCode = studentMajorCode
        this.effectiveCampus = effectiveCampus
        this.studyTerm = studyTerm
        this.rules = rules
        this.academicCourses = academicCourses
        this.authoritativeCatalog = authoritativeCatalog
        this.planClassificationIndex = SandboxRuleEngine.buildPlanClassificationIndex(academicCourses)
        this.switchingPresetEntry = switchingPresetEntry
        notifyDataSetChanged()
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvCourseName: TextView = view.findViewById(R.id.tvCourseName)
        val tvCategoryBadge: TextView = view.findViewById(R.id.tvCategoryBadge)
        val tvCreditBadge: TextView = view.findViewById(R.id.tvCreditBadge)
        val tvTeacherCollege: TextView = view.findViewById(R.id.tvTeacherCollege)
        val llSlotsContainer: LinearLayout = view.findViewById(R.id.llSlotsContainer)
        val tvAuditBanner: TextView = view.findViewById(R.id.tvAuditBanner)
        val tvCampusTag: TextView = view.findViewById(R.id.tvCampusTag)
        val btnAddToSandbox: MaterialButton = view.findViewById(R.id.btnAddToSandbox)
    }

    class LoadMoreViewHolder(val label: TextView) : RecyclerView.ViewHolder(label)

    private fun hasLoadMoreFooter(): Boolean = totalAvailableCount > courses.size

    override fun getItemViewType(position: Int): Int =
        if (hasLoadMoreFooter() && position == courses.size) TYPE_LOAD_MORE else TYPE_COURSE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        if (viewType == TYPE_LOAD_MORE) {
            val density = ctx.resources.displayMetrics.density
            val tv = TextView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins((6 * density).toInt(), (8 * density).toInt(), (6 * density).toInt(), (10 * density).toInt())
                }
                gravity = Gravity.CENTER
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_badge_rounded)
                backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_container))
                setTextColor(ContextCompat.getColor(ctx, R.color.primary))
                setPadding((12 * density).toInt(), (11 * density).toInt(), (12 * density).toInt(), (11 * density).toInt())
            }
            return LoadMoreViewHolder(tv)
        }
        val v = LayoutInflater.from(ctx)
            .inflate(R.layout.item_sandbox_school_course, parent, false)
        return ViewHolder(v)
    }

    override fun getItemCount(): Int = courses.size + if (hasLoadMoreFooter()) 1 else 0

    override fun onBindViewHolder(rawHolder: RecyclerView.ViewHolder, position: Int) {
        if (rawHolder is LoadMoreViewHolder) {
            val remaining = (totalAvailableCount - courses.size).coerceAtLeast(0)
            rawHolder.label.text = "已展示 ${courses.size} / $totalAvailableCount 个教学班 · 点击加载更多 (余 $remaining)"
            rawHolder.label.setOnClickListener { onLoadMore() }
            return
        }
        val holder = rawHolder as ViewHolder
        val item = courses[position]
        val context = holder.itemView.context
        val density = context.resources.displayMetrics.density

        holder.tvCourseName.text = item.kcmc.ifBlank { "未命名课程" }
        holder.tvCreditBadge.text = if (item.xf.isNotBlank()) "${item.xf}分" else item.category.ifBlank { "选修" }

        val classification = SandboxRuleEngine.classifySchoolCourse(
            item, studentProfile, planClassificationIndex, rules, authoritativeCatalog
        )
        holder.tvCategoryBadge.text = classification.badgeLabel
        val (catBgRes, catFgRes) = when (classification.category) {
            SandboxCourseCategory.MAJOR_FOUNDATION -> R.color.grade_blue_bg to R.color.grade_blue_text
            SandboxCourseCategory.GENERAL_EDUCATION -> R.color.primary_container to R.color.on_primary_container
            SandboxCourseCategory.PHYSICAL_EDUCATION -> R.color.grade_green_bg to R.color.grade_green_text
            SandboxCourseCategory.RETAKE_STANDALONE -> R.color.grade_orange_bg to R.color.grade_orange_text
            else -> R.color.surface_container to R.color.text_secondary
        }
        holder.tvCategoryBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, catBgRes))
        holder.tvCategoryBadge.setTextColor(ContextCompat.getColor(context, catFgRes))

        val fullCode = item.bjmc.ifBlank { item.bjdm }
        val shortSection = formatShortSectionLabel(fullCode, item.kcdm, SandboxRuleEngine.isRetakeClass(item, rules))
        val titleSuffix = if (item.lszc.isNotBlank() && item.lszc != "无") "(${item.lszc})" else ""
        val teacherText = "${item.lsmc.ifBlank { "教师待定" }}$titleSuffix"
        val rawCollege = item.xy.trim()
        val collegeLabel = when {
            rawCollege.isBlank() -> "全校"
            rawCollege == "马克思主义" -> "马克思主义学院"
            else -> rawCollege
        }
        holder.tvTeacherCollege.text = "$shortSection · $teacherText · $collegeLabel"

        holder.llSlotsContainer.removeAllViews()
        if (item.slots.isEmpty()) {
            holder.llSlotsContainer.addView(TextView(context).apply {
                text = "暂无具体排课时段"
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            })
        } else {
            for (slot in item.slots) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (1.5f * density).toInt(), 0, (1.5f * density).toInt())
                }
                row.addView(TextView(context).apply {
                    text = "${slot.formattedDayOfWeek} ${slot.formattedSections}"
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.primary))
                    setBackgroundResource(R.drawable.badge_bg)
                    setPadding((6 * density).toInt(), (1.5f * density).toInt(), (6 * density).toInt(), (1.5f * density).toInt())
                })
                row.addView(TextView(context).apply {
                    val roomStr = slot.jsdd.ifBlank { "地点待定" }
                    text = " @$roomStr · ${slot.formattedWeeks}"
                    textSize = 11.5f
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                holder.llSlotsContainer.addView(row)
            }
        }

        val audit = SandboxRuleEngine.auditCandidateCourse(
            candidate = item,
            plan = currentPlan,
            studentProfile = studentProfile,
            effectiveCampus = effectiveCampus,
            studyTerm = studyTerm,
            rules = rules,
            academicCourses = academicCourses,
            switchingPresetEntry = switchingPresetEntry,
            studentMajorCode = studentMajorCode
        )

        val campusLabel = audit.inferredCampus.ifBlank { "校区待定" }
        when {
            audit.isCrossCampus -> {
                val fg = ContextCompat.getColor(context, R.color.grade_orange_text)
                holder.tvCampusTag.text = "$campusLabel · 跨校区"
                holder.tvCampusTag.setTextColor(fg)
                holder.tvCampusTag.setStartVectorIcon(R.drawable.ic_warning, 13f, 4f, fg)
            }
            audit.relation == CandidatePlanRelation.EXACT_ACTIVE -> {
                val fg = ContextCompat.getColor(context, R.color.grade_green_text)
                holder.tvCampusTag.text = "已在当前方案 · $campusLabel"
                holder.tvCampusTag.setTextColor(fg)
                holder.tvCampusTag.setStartVectorIcon(R.drawable.ic_check_circle, 13f, 4f, fg)
            }
            audit.relation == CandidatePlanRelation.PRESET_EXACT_KEEP -> {
                val fg = ContextCompat.getColor(context, R.color.grade_blue_text)
                holder.tvCampusTag.text = "官方预置原班 · $campusLabel"
                holder.tvCampusTag.setTextColor(fg)
                holder.tvCampusTag.setStartVectorIcon(R.drawable.ic_school, 13f, 4f, fg)
            }
            else -> {
                val fg = ContextCompat.getColor(context, R.color.text_secondary)
                holder.tvCampusTag.text = campusLabel
                holder.tvCampusTag.setTextColor(fg)
                holder.tvCampusTag.setStartVectorIcon(R.drawable.ic_location, 13f, 4f, fg)
            }
        }

        val bannerItems = mutableListOf<Pair<Int?, CharSequence>>()
        audit.conflicts.forEach { bannerItems.add(R.drawable.ic_warning to it.formatSummary()) }
        audit.warnings.forEach { w ->
            val iconRes = if (w.level == WarningLevel.WARN) R.drawable.ic_warning else R.drawable.ic_ai_lightbulb
            bannerItems.add(iconRes to w.message)
        }
        if (bannerItems.isNotEmpty()) {
            holder.tvAuditBanner.visibility = View.VISIBLE
            val isBlocking = audit.hasBlockingConflict
            val hasWarn = audit.conflicts.isNotEmpty() || audit.warnings.any { it.level == WarningLevel.WARN }
            val (bgRes, fgRes) = when {
                isBlocking -> R.color.grade_red_bg to R.color.grade_red_text
                hasWarn -> R.color.grade_orange_bg to R.color.grade_orange_text
                else -> R.color.surface_container to R.color.text_secondary
            }
            val fgColor = ContextCompat.getColor(context, fgRes)
            holder.tvAuditBanner.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, bgRes))
            holder.tvAuditBanner.setTextColor(fgColor)
            holder.tvAuditBanner.text = buildIconLines(context, bannerItems, iconSizeDp = 13f, defaultTint = fgColor)
        } else {
            holder.tvAuditBanner.visibility = View.GONE
        }

        when (audit.relation) {
            CandidatePlanRelation.EXACT_ACTIVE -> {
                val fgColor = ContextCompat.getColor(context, R.color.grade_green_text)
                holder.btnAddToSandbox.isEnabled = true
                holder.btnAddToSandbox.text = "已在方案"
                holder.btnAddToSandbox.setIconResource(R.drawable.ic_check_circle)
                holder.btnAddToSandbox.iconTint = ColorStateList.valueOf(fgColor)
                holder.btnAddToSandbox.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.grade_green_bg))
                holder.btnAddToSandbox.setTextColor(fgColor)
                holder.btnAddToSandbox.setOnClickListener { onAddClicked(item, audit) }
            }
            CandidatePlanRelation.PRESET_EXACT_KEEP -> {
                holder.btnAddToSandbox.isEnabled = false
                holder.btnAddToSandbox.text = "当前预置"
                holder.btnAddToSandbox.icon = null
                holder.btnAddToSandbox.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.grade_blue_bg))
                holder.btnAddToSandbox.setTextColor(ContextCompat.getColor(context, R.color.grade_blue_text))
                holder.btnAddToSandbox.setOnClickListener(null)
            }
            CandidatePlanRelation.PRESET_REPLACED_OUT -> {
                holder.btnAddToSandbox.isEnabled = true
                holder.btnAddToSandbox.text = "恢复原班"
                holder.btnAddToSandbox.icon = null
                holder.btnAddToSandbox.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.grade_orange_bg))
                holder.btnAddToSandbox.setTextColor(ContextCompat.getColor(context, R.color.grade_orange_text))
                holder.btnAddToSandbox.setOnClickListener { onAddClicked(item, audit) }
            }
            CandidatePlanRelation.PRESET_OTHER_SECTION -> {
                val fgColor = ContextCompat.getColor(context, R.color.grade_orange_text)
                holder.btnAddToSandbox.isEnabled = true
                holder.btnAddToSandbox.text = "换选此班"
                holder.btnAddToSandbox.setIconResource(R.drawable.ic_ai_swap)
                holder.btnAddToSandbox.iconTint = ColorStateList.valueOf(fgColor)
                holder.btnAddToSandbox.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.grade_orange_bg))
                holder.btnAddToSandbox.setTextColor(fgColor)
                holder.btnAddToSandbox.setOnClickListener { onAddClicked(item, audit) }
            }
            else -> {
                holder.btnAddToSandbox.isEnabled = true
                holder.btnAddToSandbox.text = if (audit.isFuzzyPeCandidate) "+ 意向占位" else "+ 加入"
                holder.btnAddToSandbox.icon = null
                holder.btnAddToSandbox.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.primary_container))
                holder.btnAddToSandbox.setTextColor(ContextCompat.getColor(context, R.color.on_primary_container))
                holder.btnAddToSandbox.setOnClickListener { onAddClicked(item, audit) }
            }
        }
    }

    private fun formatShortSectionLabel(fullClassCode: String, kcdm: String, isRetakeClass: Boolean): String {
        val trimmed = fullClassCode.trim()
        if (trimmed.isEmpty()) return kcdm.ifBlank { "--" }
        // 例如 "(2026-2027-2)-12004511-01" -> "12004511-01"，"单开重修班(2026-2027-1)-12101000-04" -> "单开重修·12101000-04"
        val afterTerm = trimmed.substringAfter(")-", trimmed)
        val core = if (afterTerm.isNotBlank()) afterTerm else kcdm.ifBlank { trimmed }
        return if (isRetakeClass) "单开重修·$core" else core
    }
}

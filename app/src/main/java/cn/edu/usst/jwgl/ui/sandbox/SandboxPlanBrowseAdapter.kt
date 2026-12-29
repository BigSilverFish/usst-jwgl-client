package cn.edu.usst.jwgl.ui.sandbox

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.CategorizedPlanCourses
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.model.PlanCourseViewItem
import cn.edu.usst.jwgl.util.setStartVectorIcon
import com.google.android.material.button.MaterialButton

sealed class PlanBrowseRow {
    data class SectionHeader(val title: String, val subtitle: String = "") : PlanBrowseRow()
    object GapLegendRow : PlanBrowseRow()
    data class GapCardRow(val gap: ModuleGapProgress) : PlanBrowseRow()
    data class GapExpandToggle(val expanded: Boolean, val hiddenCount: Int) : PlanBrowseRow()
    data class CourseItemRow(val item: PlanCourseViewItem) : PlanBrowseRow()
    data class DeferredToggle(val expanded: Boolean, val count: Int) : PlanBrowseRow()
    data class InfoFooter(val text: String) : PlanBrowseRow()
}

class SandboxPlanBrowseAdapter(
    private val onPickSections: (PlanCourseViewItem) -> Unit,
    private val onGapModuleClick: (CreditCategory) -> Unit,
    private val onToggleDeferred: () -> Unit,
    private val onToggleGaps: () -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_GAP_LEGEND = 1
        private const val TYPE_GAP_CARD = 2
        private const val TYPE_GAP_TOGGLE = 3
        private const val TYPE_COURSE = 4
        private const val TYPE_TOGGLE = 5
        private const val TYPE_FOOTER = 6
        private const val DEFAULT_VISIBLE_GAPS = 4
    }

    private val rows = mutableListOf<PlanBrowseRow>()
    private var lastCategorized: CategorizedPlanCourses = CategorizedPlanCourses()
    private var lastGapProgress: List<ModuleGapProgress> = emptyList()
    private var showDeferred = false
    private var showAllGaps = false

    fun submitCategorized(
        data: CategorizedPlanCourses,
        deferredExpanded: Boolean,
        gapProgress: List<ModuleGapProgress> = emptyList(),
        gapsExpanded: Boolean = false
    ) {
        this.lastCategorized = data
        this.lastGapProgress = gapProgress
        this.showDeferred = deferredExpanded
        this.showAllGaps = gapsExpanded
        rebuildRows()
    }

    private fun rebuildRows() {
        rows.clear()
        val useSelectionPool = lastCategorized.isBackedBySelectionCatalog
        if (lastCategorized.plannedForTerm.isNotEmpty()) {
            rows.add(
                if (useSelectionPool) {
                    PlanBrowseRow.SectionHeader(
                        "本轮选课池应修推荐（已对齐选课系统）",
                        "仅展示本轮本人可见课程 · 点击直达选课预览挑班"
                    )
                } else {
                    PlanBrowseRow.SectionHeader("本学期计划应修（P0-P3智能校准）", "公共课已按云端规则与英语分级覆盖校正")
                }
            )
            lastCategorized.plannedForTerm.forEach { rows.add(PlanBrowseRow.CourseItemRow(it)) }
        }
        if (lastCategorized.retakeOrMissed.isNotEmpty()) {
            rows.add(
                if (useSelectionPool) {
                    PlanBrowseRow.SectionHeader("挂科重修与往期未修（本轮可选）", "本轮选课池已开放，建议优先补选")
                } else {
                    PlanBrowseRow.SectionHeader("挂科重修与往期未修", "下学期全校课表有开课时建议优先补选")
                }
            )
            lastCategorized.retakeOrMissed.forEach { rows.add(PlanBrowseRow.CourseItemRow(it)) }
        }

        val displayGaps = if (lastGapProgress.isNotEmpty()) {
            lastGapProgress
        } else {
            lastCategorized.gapModules.map { cat ->
                ModuleGapProgress(
                    category = cat,
                    sandboxAddedCredits = 0.0,
                    remainingGapCredits = cat.missing,
                    excessCredits = 0.0
                )
            }
        }
        if (displayGaps.isNotEmpty()) {
            rows.add(
                if (useSelectionPool) {
                    PlanBrowseRow.SectionHeader(
                        "学分缺口模块（点击直达选课预览）",
                        "已计入本学期在修与沙盘拟选 · 点击查看本轮真实开班"
                    )
                } else {
                    PlanBrowseRow.SectionHeader(
                        "学分缺口模块（点击跳转全校筛选）",
                        "已计入本学期在修与沙盘拟选 · 优先展示可选修模块"
                    )
                }
            )
            rows.add(PlanBrowseRow.GapLegendRow)
            val visibleGaps = if (showAllGaps) displayGaps else displayGaps.take(DEFAULT_VISIBLE_GAPS)
            visibleGaps.forEach { rows.add(PlanBrowseRow.GapCardRow(it)) }
            if (displayGaps.size > DEFAULT_VISIBLE_GAPS) {
                rows.add(PlanBrowseRow.GapExpandToggle(showAllGaps, displayGaps.size - DEFAULT_VISIBLE_GAPS))
            }
        }

        if (lastCategorized.deferredOrOther.isNotEmpty()) {
            rows.add(PlanBrowseRow.DeferredToggle(showDeferred, lastCategorized.deferredOrOther.size))
            if (showDeferred) {
                lastCategorized.deferredOrOther.forEach { rows.add(PlanBrowseRow.CourseItemRow(it)) }
            }
        }
        if (lastCategorized.filteredOutCount > 0) {
            rows.add(PlanBrowseRow.InfoFooter("已根据修读状态自动隐藏 ${lastCategorized.filteredOutCount} 门已修 / 在修 / 替代课程"))
        }
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is PlanBrowseRow.SectionHeader -> TYPE_HEADER
        is PlanBrowseRow.GapLegendRow -> TYPE_GAP_LEGEND
        is PlanBrowseRow.GapCardRow -> TYPE_GAP_CARD
        is PlanBrowseRow.GapExpandToggle -> TYPE_GAP_TOGGLE
        is PlanBrowseRow.CourseItemRow -> TYPE_COURSE
        is PlanBrowseRow.DeferredToggle -> TYPE_TOGGLE
        is PlanBrowseRow.InfoFooter -> TYPE_FOOTER
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        return when (viewType) {
            TYPE_HEADER -> {
                val ll = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    setPadding((6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
                }
                val titleTv = TextView(ctx).apply {
                    id = android.R.id.text1
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                }
                val subTv = TextView(ctx).apply {
                    id = android.R.id.text2
                    textSize = 11.5f
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
                ll.addView(titleTv)
                ll.addView(subTv)
                object : RecyclerView.ViewHolder(ll) {}
            }
            TYPE_GAP_LEGEND -> {
                val legend = SandboxGapCardViewHelper.createLegendRow(ctx).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                object : RecyclerView.ViewHolder(legend) {}
            }
            TYPE_GAP_CARD -> {
                val box = FrameLayout(ctx).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                object : RecyclerView.ViewHolder(box) {}
            }
            TYPE_COURSE -> {
                val v = LayoutInflater.from(ctx).inflate(R.layout.item_sandbox_plan_course, parent, false)
                CourseViewHolder(v)
            }
            TYPE_GAP_TOGGLE, TYPE_TOGGLE, TYPE_FOOTER -> {
                val tv = TextView(ctx).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    setPadding((10 * density).toInt(), (10 * density).toInt(), (10 * density).toInt(), (10 * density).toInt())
                    textSize = 12.5f
                    gravity = android.view.Gravity.CENTER
                }
                object : RecyclerView.ViewHolder(tv) {}
            }
            else -> throw IllegalArgumentException("Unknown viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        val ctx = holder.itemView.context
        when (row) {
            is PlanBrowseRow.SectionHeader -> {
                holder.itemView.findViewById<TextView>(android.R.id.text1).text = row.title
                val sub = holder.itemView.findViewById<TextView>(android.R.id.text2)
                sub.text = row.subtitle
                sub.visibility = if (row.subtitle.isNotBlank()) View.VISIBLE else View.GONE
            }
            is PlanBrowseRow.GapLegendRow -> Unit
            is PlanBrowseRow.GapCardRow -> {
                val container = holder.itemView as FrameLayout
                container.removeAllViews()
                val card = SandboxGapCardViewHelper.createGapCardView(
                    ctx = ctx,
                    gap = row.gap,
                    cardBgColorRes = R.color.surface,
                    onClick = { onGapModuleClick(row.gap.category) }
                )
                container.addView(card)
            }
            is PlanBrowseRow.GapExpandToggle -> {
                val tv = holder.itemView as TextView
                tv.text = if (row.expanded) "▲ 收起部分缺口模块" else "▼ 展开其余 ${row.hiddenCount} 个缺口模块"
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.primary))
                tv.setTypeface(null, Typeface.BOLD)
                tv.setOnClickListener { onToggleGaps() }
            }
            is PlanBrowseRow.CourseItemRow -> (holder as CourseViewHolder).bind(row.item)
            is PlanBrowseRow.DeferredToggle -> {
                val tv = holder.itemView as TextView
                tv.text = if (row.expanded) "▲ 收起暂未开放 / 非本学期课程 (${row.count} 门)" else "▼ 展开暂未开放 / 非本学期课程 (${row.count} 门 · 可执意选班)"
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.primary))
                tv.setTypeface(null, Typeface.BOLD)
                tv.setOnClickListener { onToggleDeferred() }
            }
            is PlanBrowseRow.InfoFooter -> {
                val tv = holder.itemView as TextView
                tv.text = row.text
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
                tv.setOnClickListener(null)
            }
        }
    }

    inner class CourseViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvName: TextView = view.findViewById(R.id.tvPlanCourseName)
        private val tvMeta: TextView = view.findViewById(R.id.tvPlanCourseMeta)
        private val tvRuleBadge: TextView = view.findViewById(R.id.tvPlanRuleBadge)
        private val tvSectionCount: TextView = view.findViewById(R.id.tvPlanSectionCount)
        private val tvSoftHint: TextView = view.findViewById(R.id.tvPlanSoftHint)
        private val btnPick: MaterialButton = view.findViewById(R.id.btnPickPlanSections)

        fun bind(item: PlanCourseViewItem) {
            val ctx = itemView.context
            val ac = item.course
            tvName.text = ac.name
            val nature = ac.courseNature.ifBlank { ac.categoryName.ifBlank { "课程" } }
            tvMeta.text = "${ac.code.ifBlank { "--" }} · ${"%.1f".format(ac.credits)}学分 · $nature"
            tvRuleBadge.text = item.ruleBadge.ifBlank { "计划应修" }

            if (lastCategorized.isBackedBySelectionCatalog) {
                when {
                    item.ruleBadge == "本轮选课池未开" -> {
                        tvSectionCount.text = "本轮选课池未开"
                        tvSectionCount.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_container))
                        tvSectionCount.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    }
                    item.matchedSections.isNotEmpty() -> {
                        tvSectionCount.text = "本轮开 ${item.matchedSections.size} 个班"
                        tvSectionCount.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                        tvSectionCount.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
                    }
                    item.availableSectionCount > 0 -> {
                        tvSectionCount.text = "本轮选课池已开"
                        tvSectionCount.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                        tvSectionCount.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
                    }
                    else -> {
                        tvSectionCount.text = "本轮未开班"
                        tvSectionCount.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_container))
                        tvSectionCount.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    }
                }
            } else if (item.availableSectionCount > 0) {
                tvSectionCount.text = "下学期开 ${item.availableSectionCount} 个班"
                tvSectionCount.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                tvSectionCount.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
            } else {
                tvSectionCount.text = "下学期暂未开班"
                tvSectionCount.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_container))
                tvSectionCount.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }

            when {
                item.isPresetInTimetable -> {
                    tvSoftHint.text = "已预置在底图（可换班）"
                    tvSoftHint.setStartVectorIcon(null)
                }
                item.isAlreadyInSandbox -> {
                    tvSoftHint.text = "已在沙盘"
                    tvSoftHint.setStartVectorIcon(R.drawable.ic_check_circle, 12f, 3f)
                }
                item.softWarning.isNotBlank() -> {
                    tvSoftHint.text = item.softWarning
                    tvSoftHint.setStartVectorIcon(R.drawable.ic_warning, 12f, 3f)
                }
                else -> {
                    tvSoftHint.text = ""
                    tvSoftHint.setStartVectorIcon(null)
                }
            }

            btnPick.text = when {
                item.isPresetInTimetable -> "模拟换班"
                item.isAlreadyInSandbox -> "查看开班"
                else -> "选教学班"
            }
            btnPick.isEnabled = item.availableSectionCount > 0 || ac.code.isNotBlank()
            btnPick.setOnClickListener { onPickSections(item) }
        }
    }
}

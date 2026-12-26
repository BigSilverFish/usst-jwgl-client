package cn.edu.usst.jwgl.ui.sandbox

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import cn.edu.usst.jwgl.util.SelectionScheduleFormatter
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

sealed class SandboxListRow {
    data class SectionHeader(val title: String) : SandboxListRow()
    data class SelectedRow(
        val item: SelectedCourseItem,
        val isPendingSwitchOut: Boolean,
        val linkedSwitchEntry: SandboxEntry?
    ) : SandboxListRow()
    data class EntryRow(val entry: SandboxEntry, val priorityOrder: Int) : SandboxListRow()
}

class SandboxEntryAdapter(
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onSwitchPreset: (SandboxEntry) -> Unit = {},
    private val onRevertSwitch: (SandboxEntry) -> Unit,
    private val onRemoveEntry: (SandboxEntry) -> Unit,
    private val onResetEntryStatus: (SandboxEntry) -> Unit = {},
    private val onDropSelected: (SelectedCourseItem) -> Unit = {},
    private val onSwitchSelected: (SelectedCourseItem) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_SELECTED = 1
        private const val TYPE_ENTRY = 2
    }

    private val rows = mutableListOf<SandboxListRow>()
    private var currentPlan: SandboxPlan = SandboxPlan(name = "", semesterCode = "")
    private var liveSelectedCourses: List<SelectedCourseItem> = emptyList()
    private var canLiveDrop: Boolean = false

    fun submitPlan(plan: SandboxPlan) {
        submitData(plan, emptyList(), canLiveDrop = false)
    }

    fun submitData(
        plan: SandboxPlan,
        liveSelected: List<SelectedCourseItem>,
        canLiveDrop: Boolean
    ) {
        this.currentPlan = plan
        this.liveSelectedCourses = liveSelected
        this.canLiveDrop = canLiveDrop
        rebuildRows()
    }

    fun hasVisibleRows(): Boolean = rows.any { it !is SandboxListRow.SectionHeader }

    private fun rebuildRows() {
        rows.clear()
        val actionEntries = currentPlan.entries
            .filter {
                it.actionType != EntryActionType.PRESET_KEEP &&
                    it.status != EntryStatus.DROPPED &&
                    it.status != EntryStatus.REPLACED_OUT
            }
            .sortedBy { it.priority }

        val pendingSwitches = actionEntries.filter {
            it.actionType == EntryActionType.SWITCH && it.status != EntryStatus.SUCCESS
        }

        val effectiveSelected: List<SelectedCourseItem> = if (liveSelectedCourses.isNotEmpty()) {
            liveSelectedCourses
        } else {
            currentPlan.entries
                .filter { it.actionType == EntryActionType.PRESET_KEEP && it.status != EntryStatus.DROPPED }
                .map { preset ->
                    SelectedCourseItem(
                        courseId = preset.kcdm,
                        courseUniqueId = preset.kchId.ifBlank { preset.kcdm },
                        courseName = preset.kcmc,
                        jxbId = preset.jxbId,
                        doJxbId = preset.doJxbId,
                        className = preset.bjdm,
                        teacherInfo = preset.lsmc,
                        scheduleTime = preset.scheduleTimeText,
                        location = preset.location,
                        credit = preset.xf,
                        xkxnm = "",
                        xkxqm = ""
                    )
                }
        }

        // 分组 ①（上方）：教务已选课程
        if (effectiveSelected.isNotEmpty()) {
            val totalSelectedCredits = effectiveSelected.sumOf { it.credit }
            rows.add(
                SandboxListRow.SectionHeader(
                    "教务已选课程（${effectiveSelected.size} 门 · ${"%.1f".format(totalSelectedCredits)} 分）"
                )
            )
            for (sel in effectiveSelected) {
                val linkedSwitch = pendingSwitches.firstOrNull { sw ->
                    (sw.replaceTargetJxbId.isNotBlank() && sw.replaceTargetJxbId == sel.jxbId) ||
                        (sw.replaceTargetBjdm.isNotBlank() && sel.className.equals(sw.replaceTargetBjdm, ignoreCase = true)) ||
                        (sw.kcdm.isNotBlank() && sel.courseId.equals(sw.kcdm, ignoreCase = true))
                }
                rows.add(
                    SandboxListRow.SelectedRow(
                        item = sel,
                        isPendingSwitchOut = linkedSwitch != null,
                        linkedSwitchEntry = linkedSwitch
                    )
                )
            }
        }

        // 分组 ②（下方）：预选与预换队列（支持拖拽调序）
        if (actionEntries.isNotEmpty()) {
            rows.add(
                SandboxListRow.SectionHeader(
                    "预选与预换队列（${actionEntries.size} 门 · 拖拽 ≡ 调抢课顺序）"
                )
            )
            actionEntries.forEachIndexed { idx, entry ->
                rows.add(SandboxListRow.EntryRow(entry, idx + 1))
            }
        }

        notifyDataSetChanged()
    }

    fun getActionEntryRange(): Pair<Int, Int>? {
        val indices = rows.withIndex().mapNotNull { (idx, r) ->
            if (r is SandboxListRow.EntryRow && r.entry.actionType != EntryActionType.PRESET_KEEP) idx else null
        }
        if (indices.isEmpty()) return null
        return indices.first() to indices.last()
    }

    fun onItemMove(fromPos: Int, toPos: Int): Boolean {
        val fromRow = rows.getOrNull(fromPos) as? SandboxListRow.EntryRow ?: return false
        val toRow = rows.getOrNull(toPos) as? SandboxListRow.EntryRow ?: return false
        if (fromRow.entry.actionType == EntryActionType.PRESET_KEEP ||
            toRow.entry.actionType == EntryActionType.PRESET_KEEP
        ) return false

        val moved = rows.removeAt(fromPos)
        rows.add(toPos, moved)
        notifyItemMoved(fromPos, toPos)
        return true
    }

    fun commitPriorityOrder() {
        var order = 1
        for (row in rows) {
            if (row is SandboxListRow.EntryRow && row.entry.actionType != EntryActionType.PRESET_KEEP) {
                row.entry.priority = order++
            }
        }
        rebuildRows()
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is SandboxListRow.SectionHeader -> TYPE_HEADER
        is SandboxListRow.SelectedRow -> TYPE_SELECTED
        is SandboxListRow.EntryRow -> TYPE_ENTRY
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        return if (viewType == TYPE_HEADER) {
            val tv = TextView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding((6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
            object : RecyclerView.ViewHolder(tv) {}
        } else {
            val v = LayoutInflater.from(ctx).inflate(R.layout.item_sandbox_entry, parent, false)
            EntryViewHolder(v)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is SandboxListRow.SectionHeader -> (holder.itemView as TextView).text = row.title
            is SandboxListRow.SelectedRow -> (holder as EntryViewHolder).bindSelected(row)
            is SandboxListRow.EntryRow -> (holder as EntryViewHolder).bindEntry(row.entry, row.priorityOrder)
        }
    }

    inner class EntryViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val card: MaterialCardView = view.findViewById(R.id.cardSandboxEntry)
        private val ivDrag: ImageView = view.findViewById(R.id.ivDragHandle)
        private val tvBadge: TextView = view.findViewById(R.id.tvEntryBadge)
        private val tvName: TextView = view.findViewById(R.id.tvEntryName)
        private val tvCredit: TextView = view.findViewById(R.id.tvEntryCredit)
        private val tvTeacherLoc: TextView = view.findViewById(R.id.tvEntryTeacherLoc)
        private val tvTime: TextView = view.findViewById(R.id.tvEntryTime)
        private val tvHint: TextView = view.findViewById(R.id.tvEntryStatusHint)
        private val btnAction: MaterialButton = view.findViewById(R.id.btnEntryAction)
        private val btnRemove: MaterialButton = view.findViewById(R.id.btnEntryRemove)

        fun bindSelected(row: SandboxListRow.SelectedRow) {
            val ctx = itemView.context
            val density = ctx.resources.displayMetrics.density
            val strokePx = (1.2f * density).toInt().coerceAtLeast(1)
            val item = row.item

            ivDrag.visibility = View.GONE
            tvName.text = item.courseName
            tvCredit.text = "${"%.1f".format(item.credit)}分"
            val loc = SelectionScheduleFormatter.formatLocationForDisplay(item.location, "地点待定")
            val clsShort = item.className.substringAfter(")-", item.className).ifBlank { item.courseId }
            val teacherClean = formatTeacher(item.teacherInfo)
            tvTeacherLoc.text = "$teacherClean · @$loc · $clsShort"
            tvTime.text = SelectionScheduleFormatter.formatScheduleForDisplay(item.scheduleTime, "上课时段待定")

            if (row.isPendingSwitchOut) {
                card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preswitch_bg))
                card.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preswitch_stroke)
                card.strokeWidth = strokePx
                tvBadge.text = "⇄ 拟换出"
                tvBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_orange_bg))
                tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))
                tvHint.visibility = View.VISIBLE
                val targetName = row.linkedSwitchEntry?.let {
                    "${it.lsmc.ifBlank { "目标新班" }} · ${SelectionScheduleFormatter.formatScheduleForDisplay(it.scheduleTimeText, it.bjdm)}"
                }.orEmpty()
                tvHint.text = if (targetName.isNotBlank()) "已预约换班至【$targetName】，待提交生效" else "已有待提交换班任务指向此课程"
                tvHint.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))

                btnAction.visibility = View.VISIBLE
                btnAction.text = "撤销换班"
                btnAction.setOnClickListener {
                    row.linkedSwitchEntry?.let { sw -> onRevertSwitch(sw) }
                }
            } else {
                card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_selected_bg))
                card.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_selected_stroke)
                card.strokeWidth = strokePx
                tvBadge.text = "✓ 已选"
                tvBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.grade_green_bg))
                tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.grade_green_text))
                tvHint.visibility = View.GONE

                btnAction.visibility = View.VISIBLE
                btnAction.text = "去换班"
                btnAction.setOnClickListener { onSwitchSelected(item) }
            }

            if (canLiveDrop && item.jxbId.isNotBlank()) {
                btnRemove.visibility = View.VISIBLE
                btnRemove.text = "退选"
                btnRemove.setOnClickListener { onDropSelected(item) }
            } else {
                btnRemove.visibility = View.GONE
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        fun bindEntry(entry: SandboxEntry, order: Int) {
            val ctx = itemView.context
            val density = ctx.resources.displayMetrics.density
            val strokePx = (1.2f * density).toInt().coerceAtLeast(1)

            tvName.text = entry.kcmc
            tvCredit.text = "${"%.1f".format(entry.xf)}分"
            val loc = SelectionScheduleFormatter.formatLocationForDisplay(entry.location, "地点待定")
            val code = entry.bjdm.substringAfter(")-", entry.bjdm).ifBlank { entry.kcdm }
            tvTeacherLoc.text = "${entry.lsmc.ifBlank { "教师待定" }} · @$loc · $code"
            tvTime.text = SelectionScheduleFormatter.formatScheduleForDisplay(entry.scheduleTimeText, "上课时段待定")

            when {
                entry.status == EntryStatus.SUCCESS -> {
                    card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_selected_bg))
                    card.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_selected_stroke)
                    card.strokeWidth = strokePx
                }
                entry.actionType == EntryActionType.SWITCH -> {
                    card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preswitch_bg))
                    card.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preswitch_stroke)
                    card.strokeWidth = strokePx
                }
                else -> {
                    card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.live_card_preselected_bg))
                    card.strokeColor = ContextCompat.getColor(ctx, R.color.live_card_preselected_stroke)
                    card.strokeWidth = strokePx
                }
            }

            val conflicts = SandboxRuleEngine.findSandboxConflicts(
                candidateSlots = entry.slots,
                excludeEntryIds = setOf(entry.id),
                planEntries = currentPlan.entries,
                candidateIsShortSemester = SandboxRuleEngine.isShortSemesterEntry(entry)
            )

            if (entry.actionType == EntryActionType.SWITCH) {
                ivDrag.visibility = if (entry.status == EntryStatus.SUCCESS) View.GONE else View.VISIBLE
                val (label, bgCol, fgCol) = resolveTaskBadgeStyle(order, entry)
                tvBadge.text = label
                tvBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bgCol))
                tvBadge.setTextColor(ContextCompat.getColor(ctx, fgCol))
                if (entry.status in setOf(EntryStatus.FAILED, EntryStatus.MISMATCH, EntryStatus.CONFLICT, EntryStatus.ROLLED_BACK)) {
                    btnAction.visibility = View.VISIBLE
                    btnAction.text = "重置待提"
                    btnAction.setOnClickListener { onResetEntryStatus(entry) }
                } else {
                    btnAction.visibility = View.GONE
                }
                btnRemove.visibility = View.VISIBLE
                btnRemove.text = if (entry.status == EntryStatus.SUCCESS) "移出记录" else "取消换班"
                btnRemove.setOnClickListener {
                    if (entry.status == EntryStatus.SUCCESS) onRemoveEntry(entry) else onRevertSwitch(entry)
                }
            } else {
                ivDrag.visibility = if (entry.status == EntryStatus.SUCCESS) View.GONE else View.VISIBLE
                val (label, bgCol, fgCol) = resolveTaskBadgeStyle(order, entry)
                tvBadge.text = label
                tvBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bgCol))
                tvBadge.setTextColor(ContextCompat.getColor(ctx, fgCol))
                if (entry.status in setOf(EntryStatus.FAILED, EntryStatus.MISMATCH, EntryStatus.CONFLICT)) {
                    btnAction.visibility = View.VISIBLE
                    btnAction.text = "重置待提"
                    btnAction.setOnClickListener { onResetEntryStatus(entry) }
                } else {
                    btnAction.visibility = View.GONE
                }
                btnRemove.visibility = View.VISIBLE
                btnRemove.text = "取消预选"
                btnRemove.setOnClickListener { onRemoveEntry(entry) }
            }

            ivDrag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    onStartDrag(this)
                }
                false
            }

            val hintLines = mutableListOf<String>()
            if (!entry.submitResult.isNullOrBlank() && entry.status != EntryStatus.PENDING) {
                hintLines.add("提交回执：${entry.submitResult}")
            }
            if (entry.actionType == EntryActionType.SWITCH && entry.replaceTargetBjdm.isNotBlank() && entry.status != EntryStatus.SUCCESS) {
                hintLines.add("将退掉原班【${entry.replaceTargetBjdm}】并抢选此班（高风险护栏）")
            }
            if (entry.isFuzzyIntent && entry.status != EntryStatus.SUCCESS) {
                hintLines.add("体育意向占位：开放时将按【${entry.lsmc} + 时段】自动匹配本性别合法班")
            }
            if (entry.status != EntryStatus.SUCCESS) {
                conflicts.forEach { hintLines.add("⚠️ ${it.formatSummary()}") }
            }

            if (hintLines.isNotEmpty()) {
                tvHint.visibility = View.VISIBLE
                tvHint.text = hintLines.joinToString("\n")
                val hintColor = when {
                    entry.status == EntryStatus.SUCCESS -> R.color.grade_green_text
                    entry.status == EntryStatus.FAILED || conflicts.any { !it.isConditionalRelease } -> R.color.grade_red_text
                    else -> R.color.grade_orange_text
                }
                tvHint.setTextColor(ContextCompat.getColor(ctx, hintColor))
            } else {
                tvHint.visibility = View.GONE
            }
        }

        private fun formatTeacher(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "教师待定"
            val parts = trimmed.split("/").map { it.trim() }
            return if (parts.size >= 2) parts[1].ifBlank { parts[0] } else trimmed
        }

        private fun resolveTaskBadgeStyle(order: Int, entry: SandboxEntry): Triple<String, Int, Int> {
            val actPrefix = when {
                entry.actionType == EntryActionType.SWITCH -> "#$order 预换"
                entry.isFuzzyIntent -> "#$order 意向"
                else -> "#$order 预选"
            }
            return when (entry.status) {
                EntryStatus.SUCCESS -> Triple("✓ 已成功 · $actPrefix", R.color.grade_green_bg, R.color.grade_green_text)
                EntryStatus.ROLLED_BACK -> Triple("⚠️ 已回滚保底", R.color.grade_orange_bg, R.color.grade_orange_text)
                EntryStatus.MISMATCH -> Triple("⚠️ 未匹配 · $actPrefix", R.color.grade_orange_bg, R.color.grade_orange_text)
                EntryStatus.CONFLICT -> Triple("⏭️ 冲突跳过", R.color.surface_container, R.color.text_secondary)
                EntryStatus.FAILED -> Triple("✕ 失败 · $actPrefix", R.color.grade_red_bg, R.color.grade_red_text)
                else -> Triple(
                    actPrefix,
                    if (entry.actionType == EntryActionType.SWITCH) R.color.grade_orange_bg else R.color.grade_blue_bg,
                    if (entry.actionType == EntryActionType.SWITCH) R.color.grade_orange_text else R.color.grade_blue_text
                )
            }
        }
    }
}

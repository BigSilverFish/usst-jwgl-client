package cn.edu.usst.jwgl.ui.sandbox

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.CourseItem
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.remote.RemoteConfigManager
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import cn.edu.usst.jwgl.data.wakeup.AppDatabase
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import cn.edu.usst.jwgl.data.wakeup.TableBean
import cn.edu.usst.jwgl.data.wakeup.TimeDetailBean
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.ui.view.DayColumnLayout
import cn.edu.usst.jwgl.ui.view.MultiColCardInfo
import cn.edu.usst.jwgl.ui.view.computeOverlapColumns
import cn.edu.usst.jwgl.ui.wakeup.ScheduleWeekFragment
import cn.edu.usst.jwgl.util.SelectionScheduleFormatter
import cn.edu.usst.jwgl.util.ThemeManager
import cn.edu.usst.jwgl.util.TimetableSettingHelper
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SandboxPreviewFragment : Fragment() {

    private var btnWeekSelector: TextView? = null
    private var tvMonthHeader: TextView? = null
    private var llDayHeaderContainer: LinearLayout? = null
    private var svScheduleContent: NestedScrollView? = null
    private var flScheduleContent: FrameLayout? = null
    private var llSidebarNodes: LinearLayout? = null
    private var llWeekColumnsContainer: LinearLayout? = null

    private var selectedWeek = 0 // 0 = 全学期总览

    private val isNightMode: Boolean
        get() {
            val ctx = context ?: return false
            val isSysDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            return isSysDark || ThemeManager.getThemeMode(ctx) == ThemeManager.MODE_DARK
        }

    private data class PreviewCardSpec(
        val item: CourseItem,
        val entry: SandboxEntry,
        val hasHardConflict: Boolean
    )

    private data class PreviewCardStyle(
        val bg: Int,
        val text: Int,
        val stroke: Int,
        val strokeWidthDp: Int = 1,
        val dashed: Boolean = false,
        val alpha: Float = 1f,
        val prefixTag: String = ""
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox_preview, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        btnWeekSelector = view.findViewById(R.id.btnPreviewWeekSelector)
        tvMonthHeader = view.findViewById(R.id.tvMonthHeader)
        llDayHeaderContainer = view.findViewById(R.id.llDayHeaderContainer)
        svScheduleContent = view.findViewById(R.id.svScheduleContent)
        flScheduleContent = view.findViewById(R.id.flScheduleContent)
        llSidebarNodes = view.findViewById(R.id.llSidebarNodes)
        llWeekColumnsContainer = view.findViewById(R.id.llWeekColumnsContainer)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            flScheduleContent?.isForceDarkAllowed = false
        }
        svScheduleContent?.setPadding(0, 0, 0, dpToPx(16f))

        btnWeekSelector?.setOnClickListener { showWeekPicker() }
        refreshFromHost()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        view?.post {
            if (isAdded) {
                refreshFromHost()
            }
        }
    }

    private fun showWeekPicker() {
        val options = mutableListOf("全学期总览 (汇总全部周次)")
        for (w in 1..20) options.add("第 $w 周")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择预览周次")
            .setItems(options.toTypedArray()) { _, which ->
                selectedWeek = which
                btnWeekSelector?.text = if (selectedWeek == 0) "全学期总览" else "第 $selectedWeek 周"
                refreshFromHost()
            }
            .show()
    }

    fun refreshFromHost() {
        if (!isAdded || view == null) return
        val ctx = context ?: return
        val host = parentFragment as? SandboxFragment ?: return
        val plan = host.activePlan
        val sidebar = llSidebarNodes ?: return
        val columnsContainer = llWeekColumnsContainer ?: return

        val (table, times) = resolveMainTimetableStyle(ctx)
        val totalNodes = table.nodes.coerceAtLeast(13)
        val textScale = timetableTextScale()
        val cellScale = textScale.coerceAtLeast(1.0f)
        val itemHeightPx = dpToPx(table.itemHeight * cellScale).coerceAtLeast(dpToPx(36f))
        val marTopPx = dpToPx(2f)
        val showDayParts = TimetableSettingHelper.isDayPartDividersEnabled(ctx)
        val morningEndNode = 5
        val afternoonEndNode = if (totalNodes <= 12) 9 else 10
        val eveningStartNode = afternoonEndNode + 1

        // 1. Collect displayable course cards from active plan
        val displaySpecs = mutableListOf<PreviewCardSpec>()
        val activeEntries = plan.activeDisplayEntries()
        for ((idx, entry) in activeEntries.withIndex()) {
            val conflicts = SandboxRuleEngine.findSandboxConflicts(
                candidateSlots = entry.slots,
                excludeEntryIds = setOf(entry.id),
                planEntries = plan.entries,
                candidateIsShortSemester = SandboxRuleEngine.isShortSemesterEntry(entry)
            )
            val hasHardConflict = entry.status != EntryStatus.REPLACED_OUT &&
                conflicts.any { !it.isConditionalRelease }
            val items = entry.toCourseItems(idx % 14)
            for (ci in items) {
                if (selectedWeek <= 0 || ci.isInWeek(selectedWeek)) {
                    displaySpecs.add(PreviewCardSpec(ci, entry, hasHardConflict))
                }
            }
        }

        val hasWeekend = displaySpecs.any { it.item.dayOfWeek == 6 || it.item.dayOfWeek == 7 }
        val maxDay = if (hasWeekend) 7 else 5

        // 2. Render shared week header
        val matchedSem = RemoteConfigManager.getSemesters().firstOrNull {
            it.semesterId == host.targetSemesterCode
        }
        renderWeekHeader(
            ctx = ctx,
            startDate = matchedSem?.startDate,
            weekNum = if (selectedWeek <= 0) 1 else selectedWeek,
            maxDay = maxDay
        )

        // 3. Render sidebar nodes matching main timetable settings
        sidebar.removeAllViews()
        for (node in 1..totalNodes) {
            val nodeLayout = LinearLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    itemHeightPx
                ).apply {
                    topMargin = marTopPx
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }

            if (showDayParts && (node == 1 || node == 6 || node == eveningStartNode)) {
                val tagText = when (node) {
                    1 -> "上午"
                    6 -> "下午"
                    else -> "晚上"
                }
                val tvTag = TextView(ctx).apply {
                    text = tagText
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8f * textScale)
                    maxLines = 1
                    includeFontPadding = false
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ContextCompat.getColor(ctx, R.color.primary))
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, dpToPx(1f))
                }
                nodeLayout.addView(tvTag)
            }

            val tvNode = TextView(ctx).apply {
                text = node.toString()
                val baseNodeSize = if (showDayParts && (node == 1 || node == 6 || node == eveningStartNode)) 11f else 11.5f
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, baseNodeSize * textScale)
                maxLines = 1
                includeFontPadding = false
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                gravity = Gravity.CENTER
            }
            nodeLayout.addView(tvNode)

            if (table.showTime && node <= times.size) {
                val timeItem = times[node - 1]
                val tvTime = TextView(ctx).apply {
                    text = "${timeItem.startTime}\n${timeItem.endTime}"
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8.5f * textScale)
                    maxLines = 2
                    includeFontPadding = false
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 0.95f)
                }
                nodeLayout.addView(tvTime)
            }

            sidebar.addView(nodeLayout)
        }

        // 4. Render adaptive day columns with shared overlap algorithm
        columnsContainer.removeAllViews()
        val containerWidth = columnsContainer.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels - dpToPx(40f))
        val estimatedColWidth = ((containerWidth / maxDay) - dpToPx(2f)).coerceAtLeast(1)
        val gapPx = dpToPx(1.5f).coerceAtLeast(1)
        val night = isNightMode

        for (day in 1..maxDay) {
            val dayColumn = DayColumnLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = dpToPx(1f)
                    marginEnd = dpToPx(1f)
                }
            }

            val daySpecs = displaySpecs.filter { it.item.dayOfWeek == day }
            val placements = computeOverlapColumns(
                items = daySpecs,
                startNodeOf = { it.item.startSection },
                stepOf = { it.item.step },
                tieBreakerOf = { it.item.id }
            )

            for (placement in placements) {
                val spec = placement.item
                val ci = spec.item
                val colIndex = placement.colIndex
                val totalCols = placement.totalCols
                val isNarrow = totalCols > 1

                val safeStart = ci.startSection.coerceIn(1, totalNodes)
                val safeStep = ci.step.coerceAtLeast(1).coerceAtMost(totalNodes - safeStart + 1)
                val cardHeight = itemHeightPx * safeStep + marTopPx * (safeStep - 1)
                val cardTopMargin = (safeStart - 1) * (itemHeightPx + marTopPx) + marTopPx

                val initialWidth = if (!isNarrow) {
                    ViewGroup.LayoutParams.MATCH_PARENT
                } else {
                    val startX = colIndex * estimatedColWidth / totalCols
                    val endX = (colIndex + 1) * estimatedColWidth / totalCols -
                        (if (colIndex < totalCols - 1) gapPx else 0)
                    (endX - startX).coerceAtLeast(1)
                }
                val initialLeftMargin = if (!isNarrow) {
                    0
                } else {
                    colIndex * estimatedColWidth / totalCols
                }

                val style = resolveCardStyle(spec, night)
                val courseCard = TextView(ctx).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        isForceDarkAllowed = false
                    }
                    layoutParams = FrameLayout.LayoutParams(initialWidth, cardHeight).apply {
                        topMargin = cardTopMargin
                        leftMargin = initialLeftMargin
                    }
                    val baseCardTextSize = if (isNarrow) 9.5f else table.itemTextSize.toFloat().coerceIn(9.5f, 14f)
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, baseCardTextSize * textScale)
                    typeface = Typeface.DEFAULT_BOLD
                    val hPad = if (isNarrow) dpToPx(1.5f) else dpToPx(4f)
                    val vPad = if (isNarrow) dpToPx(2.5f) else dpToPx(4f)
                    setPadding(hPad, vPad, hPad, vPad)
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.0f)
                    includeFontPadding = false
                    ellipsize = TextUtils.TruncateAt.END
                    val singleLineHeight = lineHeight.coerceAtLeast(paint.getFontMetricsInt(null))
                    maxLines = ScheduleWeekFragment.computeCardMaxLines(cardHeight, vPad, singleLineHeight)

                    val bgDrawable = (ContextCompat.getDrawable(ctx, R.drawable.course_item_bg)!!.mutate()) as GradientDrawable
                    bgDrawable.setColor(style.bg)
                    if (style.dashed) {
                        bgDrawable.setStroke(
                            dpToPx(style.strokeWidthDp.toFloat()).coerceAtLeast(1),
                            style.stroke,
                            dpToPx(4f).toFloat(),
                            dpToPx(3f).toFloat()
                        )
                    } else {
                        bgDrawable.setStroke(
                            dpToPx(style.strokeWidthDp.toFloat()).coerceAtLeast(1),
                            style.stroke
                        )
                    }
                    if (isNarrow) {
                        bgDrawable.cornerRadius = dpToPx(6f).toFloat()
                    }
                    background = bgDrawable
                    setTextColor(style.text)
                    alpha = style.alpha

                    text = buildCardText(ci, style.prefixTag)

                    setOnClickListener {
                        showCourseActionDialog(spec.entry, spec.hasHardConflict)
                    }
                    setOnLongClickListener {
                        showCourseActionDialog(spec.entry, spec.hasHardConflict)
                        true
                    }
                }

                if (isNarrow) {
                    dayColumn.multiColCards.add(MultiColCardInfo(courseCard, colIndex, totalCols))
                }
                dayColumn.addView(courseCard)
            }

            columnsContainer.addView(dayColumn)
        }

        // 5. Full-width day-part divider lines matching main timetable
        renderDayPartDividers(
            ctx = ctx,
            showDayParts = showDayParts,
            morningEndNode = morningEndNode,
            afternoonEndNode = afternoonEndNode,
            itemHeightPx = itemHeightPx,
            marTopPx = marTopPx,
            isDark = night
        )
    }

    private fun resolveMainTimetableStyle(ctx: android.content.Context): Pair<TableBean, List<TimeDetailBean>> {
        val mainAct = activity as? MainActivity
        val db = mainAct?.getDatabaseInstance() ?: AppDatabase.getDatabase(ctx)
        val table = try {
            mainAct?.currentTable ?: db.tableDao.getDefaultTable()
        } catch (_: Exception) {
            TableBean(tableName = "默认课表")
        }
        val times = try {
            db.timeDetailDao.getTimeDetails(table.timeTable)
        } catch (_: Exception) {
            emptyList()
        }
        return table to times
    }

    private fun renderWeekHeader(
        ctx: android.content.Context,
        startDate: String?,
        weekNum: Int,
        maxDay: Int
    ) {
        val headerContainer = llDayHeaderContainer ?: return
        val dayLabels = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val dateStrings = if (!startDate.isNullOrBlank()) {
            CourseUtils.getDateStringFromWeek(startDate, weekNum, sundayFirst = false)
        } else {
            emptyList()
        }

        val headerScale = timetableTextScale()
        tvMonthHeader?.apply {
            text = if (dateStrings.isNotEmpty()) {
                "${dateStrings[0]}\n月"
            } else {
                if (selectedWeek <= 0) "总览" else "第${weekNum}周"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f * headerScale)
            maxLines = 2
            includeFontPadding = false
        }

        val night = isNightMode
        val dayNameColor = if (night) Color.parseColor("#CBD5E1") else ContextCompat.getColor(ctx, R.color.text_primary)
        val dayDateColor = if (night) Color.parseColor("#64748B") else ContextCompat.getColor(ctx, R.color.text_secondary)
        val targetNameMaxDp = kotlin.math.round(12f * headerScale).toInt().coerceAtLeast(9)
        val targetDateMaxDp = kotlin.math.round(10.5f * headerScale).toInt().coerceAtLeast(9)

        headerContainer.removeAllViews()
        for (i in 0 until maxDay) {
            val dayView = LinearLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val tvDayName = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                text = dayLabels[i]
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, targetNameMaxDp.toFloat())
                typeface = Typeface.DEFAULT
                setTextColor(dayNameColor)
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
                ellipsize = TextUtils.TruncateAt.END
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, 8, targetNameMaxDp, 1, TypedValue.COMPLEX_UNIT_DIP
                )
            }
            dayView.addView(tvDayName)

            val dateStr = if (i + 1 < dateStrings.size) dateStrings[i + 1] else ""
            if (dateStr.isNotBlank()) {
                val tvDayDate = TextView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    text = "$dateStr 日"
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, targetDateMaxDp.toFloat())
                    setTextColor(dayDateColor)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    includeFontPadding = false
                    ellipsize = TextUtils.TruncateAt.END
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        this, 8, targetDateMaxDp, 1, TypedValue.COMPLEX_UNIT_DIP
                    )
                }
                dayView.addView(tvDayDate)
            }

            headerContainer.addView(dayView)
        }
    }

    private fun renderDayPartDividers(
        ctx: android.content.Context,
        showDayParts: Boolean,
        morningEndNode: Int,
        afternoonEndNode: Int,
        itemHeightPx: Int,
        marTopPx: Int,
        isDark: Boolean
    ) {
        val contentFrame = flScheduleContent ?: return
        for (idx in contentFrame.childCount - 1 downTo 0) {
            val child = contentFrame.getChildAt(idx)
            if (child.tag == "day_part_divider") {
                contentFrame.removeViewAt(idx)
            }
        }
        if (!showDayParts) return

        val dividerColor = if (isDark) Color.parseColor("#262933") else Color.parseColor("#1A000000")
        val dividerHeightPx = dpToPx(1f).coerceAtLeast(1)

        val noonY = morningEndNode * (itemHeightPx + marTopPx) + (marTopPx - dividerHeightPx) / 2
        val noonLine = View(ctx).apply {
            tag = "day_part_divider"
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dividerHeightPx
            ).apply {
                topMargin = noonY
            }
            setBackgroundColor(dividerColor)
        }
        contentFrame.addView(noonLine)

        val eveningY = afternoonEndNode * (itemHeightPx + marTopPx) + (marTopPx - dividerHeightPx) / 2
        val eveningLine = View(ctx).apply {
            tag = "day_part_divider"
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dividerHeightPx
            ).apply {
                topMargin = eveningY
            }
            setBackgroundColor(dividerColor)
        }
        contentFrame.addView(eveningLine)
    }

    private fun buildCardText(item: CourseItem, prefixTag: String): String {
        val sb = StringBuilder("$prefixTag${item.name}")
        val room = item.classroom.trim()
        if (room.isNotBlank()) {
            sb.append("\n@$room")
        }
        val teacher = item.teacher.trim()
        if (teacher.isNotBlank()) {
            sb.append("\n$teacher")
        }
        return sb.toString()
    }

    private fun resolveCardStyle(spec: PreviewCardSpec, night: Boolean): PreviewCardStyle {
        val entry = spec.entry
        if (entry.status == EntryStatus.REPLACED_OUT) {
            return PreviewCardStyle(
                bg = if (night) Color.parseColor("#24262C") else Color.parseColor("#F1F5F9"),
                text = if (night) Color.parseColor("#94A3B8") else Color.parseColor("#64748B"),
                stroke = if (night) Color.parseColor("#64748B") else Color.parseColor("#94A3B8"),
                strokeWidthDp = 1,
                dashed = true,
                alpha = 0.58f,
                prefixTag = "[拟换出] "
            )
        }

        if (spec.hasHardConflict) {
            return PreviewCardStyle(
                bg = if (night) Color.parseColor("#421619") else Color.parseColor("#FEE2E2"),
                text = if (night) Color.parseColor("#FCA5A5") else Color.parseColor("#991B1B"),
                stroke = Color.parseColor("#DC2626"),
                strokeWidthDp = 2,
                dashed = false,
                alpha = 1f,
                prefixTag = "[冲突] "
            )
        }

        if (entry.actionType == EntryActionType.PRESET_KEEP || entry.status == EntryStatus.SUCCESS) {
            return PreviewCardStyle(
                bg = if (night) Color.parseColor("#143823") else Color.parseColor("#DCFCE7"),
                text = if (night) Color.parseColor("#86EFAC") else Color.parseColor("#14532D"),
                stroke = if (night) Color.parseColor("#22C55E") else Color.parseColor("#86EFAC"),
                strokeWidthDp = 1,
                prefixTag = "[已选] "
            )
        }

        if (entry.actionType == EntryActionType.SWITCH) {
            return PreviewCardStyle(
                bg = if (night) Color.parseColor("#3D2708") else Color.parseColor("#FEF3C7"),
                text = if (night) Color.parseColor("#FDE047") else Color.parseColor("#92400E"),
                stroke = if (night) Color.parseColor("#D97706") else Color.parseColor("#F59E0B"),
                strokeWidthDp = 1,
                prefixTag = "[预换] "
            )
        }

        val tag = if (entry.isFuzzyIntent) "[意向] " else "[预选] "
        return PreviewCardStyle(
            bg = if (night) Color.parseColor("#1E3050") else Color.parseColor("#DBEAFE"),
            text = if (night) Color.parseColor("#93C5FD") else Color.parseColor("#1E40AF"),
            stroke = if (night) Color.parseColor("#3B82F6") else Color.parseColor("#93C5FD"),
            strokeWidthDp = 1,
            prefixTag = tag
        )
    }

    private fun showCourseActionDialog(entry: SandboxEntry, hasConflict: Boolean) {
        val host = parentFragment as? SandboxFragment ?: return
        val conflicts = SandboxRuleEngine.findSandboxConflicts(
            candidateSlots = entry.slots,
            excludeEntryIds = setOf(entry.id),
            planEntries = host.activePlan.entries,
            candidateIsShortSemester = SandboxRuleEngine.isShortSemesterEntry(entry)
        )

        val message = buildString {
            append("课程代码：${entry.kcdm.ifBlank { "--" }}\n")
            append("教学班：${entry.bjdm.ifBlank { "意向占位" }}\n")
            append("任课教师：${entry.lsmc.ifBlank { "待定" }}\n")
            append("上课时间：${SelectionScheduleFormatter.formatScheduleForDisplay(entry.scheduleTimeText, "--")}\n")
            append("学分：${"%.1f".format(entry.xf)}")
            if (entry.actionType == EntryActionType.SWITCH && entry.replaceTargetBjdm.isNotBlank()) {
                append("\n拟替换原班：${entry.replaceTargetBjdm}")
            }
            if (hasConflict || conflicts.isNotEmpty()) {
                append("\n\n冲突提醒：\n")
                conflicts.forEach { append("• ${it.formatSummary()}\n") }
            }
        }

        val builder = MaterialAlertDialogBuilder(requireContext())
            .setTitle(entry.kcmc)
            .setMessage(message)
            .setNegativeButton("关闭", null)

        when {
            entry.actionType == EntryActionType.PRESET_KEEP && entry.status == EntryStatus.REPLACED_OUT -> {
                builder.setPositiveButton("撤销换班（恢复原班）") { _, _ ->
                    SandboxRuleEngine.revertPresetSwitch(host.activePlan, entry)
                    host.onPlanMutated()
                    Toast.makeText(requireContext(), "已恢复原预置班《${entry.kcmc}》", Toast.LENGTH_SHORT).show()
                }
            }
            entry.actionType == EntryActionType.PRESET_KEEP -> {
                builder.setPositiveButton("去选课页换班") { _, _ ->
                    host.jumpToSwitchOrSearchInLive(entry.kcdm, entry.kcmc)
                }
            }
            entry.actionType == EntryActionType.SWITCH -> {
                builder.setPositiveButton("撤销换班（恢复原班）") { _, _ ->
                    SandboxRuleEngine.revertPresetSwitch(host.activePlan, entry)
                    host.onPlanMutated()
                    Toast.makeText(requireContext(), "已撤销《${entry.kcmc}》换班", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                builder.setPositiveButton("移出沙盘") { _, _ ->
                    host.activePlan.entries.removeAll { it.id == entry.id }
                    host.onPlanMutated()
                    Toast.makeText(requireContext(), "已移出《${entry.kcmc}》", Toast.LENGTH_SHORT).show()
                }
            }
        }
        builder.show()
    }

    private fun timetableTextScale(): Float =
        resources.configuration.fontScale.coerceIn(0.85f, 1.15f)

    private fun dpToPx(dp: Float): Int {
        val metrics = resources.displayMetrics
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, metrics).toInt()
    }
}

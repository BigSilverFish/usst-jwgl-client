package cn.edu.usst.jwgl.ui.wakeup

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import java.util.Calendar
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.wakeup.AppDatabase
import cn.edu.usst.jwgl.data.wakeup.CourseAdjustmentResolver
import cn.edu.usst.jwgl.data.wakeup.CourseBean
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import cn.edu.usst.jwgl.data.wakeup.ResolvedDaySchedule
import cn.edu.usst.jwgl.data.wakeup.TableBean
import cn.edu.usst.jwgl.data.wakeup.TimeDetailBean
import cn.edu.usst.jwgl.ui.view.DayColumnLayout
import cn.edu.usst.jwgl.ui.view.MultiColCardInfo
import cn.edu.usst.jwgl.ui.view.computeOverlapColumns
import cn.edu.usst.jwgl.util.ExamHelper
import cn.edu.usst.jwgl.util.TimetableSettingHelper
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class ScheduleWeekFragment : Fragment() {

    private var week: Int = 1
    private var tableId: Int = -1

    private lateinit var svScheduleContent: androidx.core.widget.NestedScrollView
    private lateinit var llSidebarNodes: LinearLayout
    private lateinit var llWeekColumnsContainer: LinearLayout
    private lateinit var flScheduleContent: FrameLayout

    private var hasRendered = false
    private var lastExamSessionHeightPx: Int = -1

    private data class SidebarNodeHolder(
        val slotIndex: Int,
        val container: LinearLayout,
        val tvTag: TextView?,
        val tvNode: TextView,
        val tvTime: TextView?,
        val normalTagColor: Int,
        val normalNodeColor: Int,
        val normalTimeColor: Int
    )

    private val sidebarNodeHolders = mutableListOf<SidebarNodeHolder>()
    private var breakTimePill: TextView? = null
    private var indicatorSlots: List<TimeSlotRange> = emptyList()
    private var indicatorIsCurrentWeek: Boolean = false
    private var indicatorSlotHeightPx: Int = 0
    private var indicatorMarTopPx: Int = 0
    private var indicatorIsDark: Boolean = false
    private var activeHighlightedSlotIndex: Int = -1

    private val timeTickHandler = Handler(Looper.getMainLooper())
    private val timeTickRunnable = object : Runnable {
        override fun run() {
            if (!isAdded || !isResumed) return
            updateCurrentTimeIndicator()
            scheduleNextMinuteTick()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            week = it.getInt(ARG_WEEK, 1)
            tableId = it.getInt(ARG_TABLE_ID, -1)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_schedule_week, container, false)
        svScheduleContent = view.findViewById(R.id.svScheduleContent)
        llSidebarNodes = view.findViewById(R.id.llSidebarNodes)
        llWeekColumnsContainer = view.findViewById(R.id.llWeekColumnsContainer)
        flScheduleContent = view.findViewById(R.id.flScheduleContent)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            flScheduleContent.isForceDarkAllowed = false
        }
        setupEmptySpaceDoubleTap()
        applyContentPadding()
        return view
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupEmptySpaceDoubleTap() {
        val ctx = context ?: return
        val detector = android.view.GestureDetector(
            ctx,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: android.view.MotionEvent): Boolean {
                    return true
                }

                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    val act = activity as? cn.edu.usst.jwgl.ui.MainActivity ?: return false
                    return act.onTimetableEmptySpaceDoubleTapped()
                }
            }
        )
        flScheduleContent.isClickable = true
        flScheduleContent.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            false
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyContentPadding()
        renderSchedule()
        hasRendered = true
    }

    override fun onResume() {
        super.onResume()
        if (!hasRendered) {
            applyContentPadding()
            renderSchedule()
            hasRendered = true
        } else {
            updateCurrentTimeIndicator()
        }
        scheduleNextMinuteTick()
    }

    override fun onPause() {
        stopMinuteTick()
        super.onPause()
    }

    override fun onDestroyView() {
        stopMinuteTick()
        sidebarNodeHolders.clear()
        breakTimePill = null
        activeHighlightedSlotIndex = -1
        super.onDestroyView()
    }

    private fun scheduleNextMinuteTick() {
        stopMinuteTick()
        if (!indicatorIsCurrentWeek || indicatorSlots.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        val delayMs = (60_000L - (nowMs % 60_000L) + 50L).coerceIn(1_000L, 60_050L)
        timeTickHandler.postDelayed(timeTickRunnable, delayMs)
    }

    private fun stopMinuteTick() {
        timeTickHandler.removeCallbacks(timeTickRunnable)
    }

    fun refresh() {
        if (isAdded) {
            applyContentPadding()
            view?.post {
                if (isAdded) {
                    renderSchedule()
                }
            }
            hasRendered = true
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyContentPadding()
        view?.post {
            if (isAdded) {
                renderSchedule()
            }
        }
    }

    fun applyContentPadding() {
        if (!::svScheduleContent.isInitialized) return
        val topPad = cn.edu.usst.jwgl.ui.MainActivity.topBarHeightPx.takeIf { it > 0 } ?: dpToPx(120f)
        val bottomPad = (cn.edu.usst.jwgl.ui.MainActivity.bottomBarHeightPx.takeIf { it > 0 } ?: dpToPx(72f)) + 24
        if (svScheduleContent.paddingTop != topPad || svScheduleContent.paddingBottom != bottomPad) {
            svScheduleContent.setPadding(0, topPad, 0, bottomPad)
        }
    }

    fun scrollToBottom() {
        val sv = view?.findViewById<androidx.core.widget.NestedScrollView>(R.id.svScheduleContent)
        sv?.post {
            sv.fullScroll(View.FOCUS_DOWN)
        }
    }

    internal fun renderSchedule() {
        val context = context ?: return
        val act = activity as? cn.edu.usst.jwgl.ui.MainActivity
        val db = act?.getDatabaseInstance() ?: AppDatabase.getDatabase(context)
        val actTable = act?.currentTable
        val table = if (actTable != null && (tableId <= 0 || actTable.id == tableId)) {
            actTable
        } else if (tableId > 0) {
            db.tableDao.getTableById(tableId) ?: db.tableDao.getDefaultTable()
        } else {
            db.tableDao.getDefaultTable()
        }
        val times = db.timeDetailDao.getTimeDetails(table.timeTable)
        val allCourses = act?.getTableCoursesCached(table.id) ?: db.courseBaseDao.getCourseOfTable(table.id)

        val curWeek = CourseUtils.countWeek(table.startDate)
        val dateStrings = CourseUtils.getDateStringFromWeek(table.startDate, week, table.sundayFirst)
        val todayWeekday = CourseUtils.getTodayWeekdayInt() // 1..7 (1=Mon..7=Sun)

        val isExamWeek = ExamHelper.isExamWeek(table.tableName, week)
        val cachedExams = if (isExamWeek) {
            DataCacheManager(context).getAllCachedExams()
        } else {
            emptyList()
        }

        val textScale = timetableTextScale()
        val cellScale = textScale.coerceAtLeast(1.0f)
        val itemHeightPx = dpToPx(table.itemHeight * cellScale)
        val marTopPx = dpToPx(2f)

        applyContentPadding()

        val viewportHeightPx = svScheduleContent.height - svScheduleContent.paddingTop - svScheduleContent.paddingBottom
        val examSessionHeightPx = computeExamSessionHeightPx(
            viewportHeightPx = viewportHeightPx,
            itemHeightPx = itemHeightPx,
            marTopPx = marTopPx,
            minHeightPx = dpToPx(156f),
            maxHeightPx = dpToPx(204f),
            sessionCount = ExamHelper.SESSIONS.size
        )

        if (isExamWeek) {
            lastExamSessionHeightPx = examSessionHeightPx
            if (svScheduleContent.height <= 0) {
                svScheduleContent.post {
                    if (!isAdded || svScheduleContent.height <= 0) return@post
                    val updatedViewportHeightPx =
                        svScheduleContent.height - svScheduleContent.paddingTop - svScheduleContent.paddingBottom
                    val updatedExamHeightPx = computeExamSessionHeightPx(
                        viewportHeightPx = updatedViewportHeightPx,
                        itemHeightPx = itemHeightPx,
                        marTopPx = marTopPx,
                        minHeightPx = dpToPx(156f),
                        maxHeightPx = dpToPx(204f),
                        sessionCount = ExamHelper.SESSIONS.size
                    )
                    if (updatedExamHeightPx != lastExamSessionHeightPx) {
                        renderSchedule()
                    }
                }
            }
        }

        val showDayParts = !isExamWeek && TimetableSettingHelper.isDayPartDividersEnabled(context)
        val morningEndNode = 5
        val afternoonEndNode = if (table.nodes <= 12) 9 else 10
        val eveningStartNode = afternoonEndNode + 1

        val isSysDark = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val isDark = isSysDark || cn.edu.usst.jwgl.util.ThemeManager.getThemeMode(context) == cn.edu.usst.jwgl.util.ThemeManager.MODE_DARK
        val sideInsetPx = dpToPx(2f)

        // 3. Sidebar Nodes
        llSidebarNodes.removeAllViews()
        sidebarNodeHolders.clear()
        activeHighlightedSlotIndex = -1
        if (isExamWeek) {
            // 考试周时刻表：三场制 (09:00-11:00, 13:00-15:00, 15:30-17:30)
            val normalNodeColor = ContextCompat.getColor(context, R.color.primary)
            val normalTimeColor = ContextCompat.getColor(context, R.color.text_secondary)
            ExamHelper.SESSIONS.forEachIndexed { idx, session ->
                val nodeLayout = LinearLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        examSessionHeightPx
                    ).apply {
                        topMargin = marTopPx
                        leftMargin = sideInsetPx
                        rightMargin = sideInsetPx
                    }
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                }

                val tvNode = TextView(context).apply {
                    text = "场次${session.index}"
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f * textScale)
                    maxLines = 1
                    includeFontPadding = false
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(normalNodeColor)
                    gravity = Gravity.CENTER
                }
                nodeLayout.addView(tvNode)

                val tvTime = TextView(context).apply {
                    text = "${session.startTime}\n${session.endTime}"
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f * textScale)
                    maxLines = 2
                    includeFontPadding = false
                    setTextColor(normalTimeColor)
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.1f)
                }
                nodeLayout.addView(tvTime)

                llSidebarNodes.addView(nodeLayout)
                sidebarNodeHolders.add(
                    SidebarNodeHolder(
                        slotIndex = idx,
                        container = nodeLayout,
                        tvTag = null,
                        tvNode = tvNode,
                        tvTime = tvTime,
                        normalTagColor = normalNodeColor,
                        normalNodeColor = normalNodeColor,
                        normalTimeColor = normalTimeColor
                    )
                )
            }
        } else {
            val normalTagColor = ContextCompat.getColor(context, R.color.primary)
            val normalNodeColor = ContextCompat.getColor(context, R.color.text_secondary)
            val normalTimeColor = ContextCompat.getColor(context, R.color.text_tertiary)
            for (node in 1..table.nodes) {
                val nodeLayout = LinearLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        itemHeightPx
                    ).apply {
                        topMargin = marTopPx
                        leftMargin = sideInsetPx
                        rightMargin = sideInsetPx
                    }
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                }

                var tvTagView: TextView? = null
                if (showDayParts && (node == 1 || node == 6 || node == eveningStartNode)) {
                    val tagText = when (node) {
                        1 -> "上午"
                        6 -> "下午"
                        else -> "晚上"
                    }
                    tvTagView = TextView(context).apply {
                        text = tagText
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8f * textScale)
                        maxLines = 1
                        includeFontPadding = false
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(normalTagColor)
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dpToPx(1f))
                    }
                    nodeLayout.addView(tvTagView)
                }

                val tvNode = TextView(context).apply {
                    text = node.toString()
                    val baseNodeSize = if (showDayParts && (node == 1 || node == 6 || node == eveningStartNode)) 11f else 11.5f
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, baseNodeSize * textScale)
                    maxLines = 1
                    includeFontPadding = false
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(normalNodeColor)
                    gravity = Gravity.CENTER
                }
                nodeLayout.addView(tvNode)

                var tvTimeView: TextView? = null
                if (table.showTime && node <= times.size) {
                    val timeItem = times[node - 1]
                    tvTimeView = TextView(context).apply {
                        text = "${timeItem.startTime}\n${timeItem.endTime}"
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8.5f * textScale)
                        maxLines = 2
                        includeFontPadding = false
                        setTextColor(normalTimeColor)
                        gravity = Gravity.CENTER
                        setLineSpacing(0f, 0.95f)
                    }
                    nodeLayout.addView(tvTimeView)
                }

                llSidebarNodes.addView(nodeLayout)
                sidebarNodeHolders.add(
                    SidebarNodeHolder(
                        slotIndex = node - 1,
                        container = nodeLayout,
                        tvTag = tvTagView,
                        tvNode = tvNode,
                        tvTime = tvTimeView,
                        normalTagColor = normalTagColor,
                        normalNodeColor = normalNodeColor,
                        normalTimeColor = normalTimeColor
                    )
                )
            }
        }

        // 4. Week Columns and Course Cards
        llWeekColumnsContainer.removeAllViews()

        val examColorMap = if (isExamWeek) {
            buildExamColorMap(cachedExams, allCourses)
        } else {
            emptyMap()
        }
        val examAlphaHex = String.format("%02X", (255 * (table.itemAlpha.coerceIn(0, 100) / 100f)).toInt())

        val totalDays = 7
        val visibleDaysCount = run {
            var count = 0
            for (i in 0 until totalDays) {
                val dayNumber = if (table.sundayFirst) (if (i == 0) 7 else i) else (i + 1)
                val fullDateStr = CourseUtils.getFullDateForWeekDay(table.startDate, week, i, table.sundayFirst)
                val resolved = CourseAdjustmentResolver.resolve(db, table.id, fullDateStr, week, dayNumber, allCourses)
                val dayExams = if (isExamWeek) cachedExams.filter { it.getDateString() == fullDateStr } else emptyList()
                val hasContent = resolved.isSwapped || resolved.courses.isNotEmpty() || dayExams.isNotEmpty()
                if (!table.showSat && dayNumber == 6 && !hasContent) continue
                if (!table.showSun && dayNumber == 7 && !hasContent) continue
                count++
            }
            count.coerceAtLeast(1)
        }
        val containerWidth = llWeekColumnsContainer.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels - dpToPx(40f))
        val estimatedColWidth = ((containerWidth / visibleDaysCount) - dpToPx(2f)).coerceAtLeast(1)

        for (i in 0 until totalDays) {
            val dayNumber = if (table.sundayFirst) (if (i == 0) 7 else i) else (i + 1)
            val fullDateStr = CourseUtils.getFullDateForWeekDay(table.startDate, week, i, table.sundayFirst)
            val resolved = CourseAdjustmentResolver.resolve(db, table.id, fullDateStr, week, dayNumber, allCourses)

            val dayExams = if (isExamWeek) {
                cachedExams.filter { it.getDateString() == fullDateStr }
            } else {
                emptyList()
            }

            val hasContent = resolved.isSwapped || resolved.courses.isNotEmpty() || dayExams.isNotEmpty()
            if (!table.showSat && dayNumber == 6 && !hasContent) continue
            if (!table.showSun && dayNumber == 7 && !hasContent) continue

            val dayColumn = DayColumnLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = dpToPx(1f)
                    marginEnd = dpToPx(1f)
                }
            }

            if (resolved.isHolidayOff) {
                val tvHoliday = TextView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dpToPx(90f)
                    }
                    text = "${resolved.holidayName}\n放假停课"
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f * textScale)
                    gravity = Gravity.CENTER
                    setTextColor(0xFF888888.toInt())
                    setLineSpacing(0f, 1.2f)
                }
                dayColumn.addView(tvHoliday)
                llWeekColumnsContainer.addView(dayColumn)
                continue
            }

            if (isExamWeek) {
                for (exam in dayExams) {
                    val sessionIdx = exam.getSessionIndex().coerceIn(1, 3)
                    val cardTopMargin = (sessionIdx - 1) * (examSessionHeightPx + marTopPx) + marTopPx

                    val examCard = TextView(context).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            isForceDarkAllowed = false
                        }
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            examSessionHeightPx
                        ).apply {
                            topMargin = cardTopMargin
                        }
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, table.itemTextSize.toFloat() * textScale)
                        typeface = Typeface.DEFAULT_BOLD
                        val hPad = dpToPx(4f)
                        val vPad = dpToPx(4f)
                        setPadding(hPad, vPad, hPad, vPad)
                        gravity = Gravity.CENTER
                        setLineSpacing(0f, 1.05f)
                        includeFontPadding = false
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        val singleLineHeight = lineHeight.coerceAtLeast(paint.getFontMetricsInt(null))
                        maxLines = computeCardMaxLines(examSessionHeightPx, vPad, singleLineHeight)

                        val bgDrawable = (ContextCompat.getDrawable(context, R.drawable.course_item_bg)!!.mutate()) as GradientDrawable
                        bgDrawable.setStroke(0, Color.TRANSPARENT)
                        val rawHex = examColorMap[examColorKey(exam)] ?: CourseUtils.getColorHex(0)
                        val baseHex = rawHex.removePrefix("#").takeLast(6)
                        try {
                            bgDrawable.setColor(Color.parseColor("#$examAlphaHex$baseHex"))
                        } catch (e: Exception) {
                            bgDrawable.setColor(Color.parseColor(rawHex))
                        }
                        background = bgDrawable
                        setTextColor(Color.WHITE)

                        text = formatExamCardText(exam)

                        setOnClickListener {
                            showExamDetailDialog(exam)
                        }
                    }
                    dayColumn.addView(examCard)
                }
                llWeekColumnsContainer.addView(dayColumn)
                continue
            }


            val dayCourses = resolved.courses

            // Partition into active courses and inactive courses
            val activeCourses = if (resolved.isSwapped) {
                dayCourses
            } else {
                dayCourses.filter { course ->
                    (week >= course.startWeek && week <= course.endWeek) &&
                    (course.type == 0 || (course.type == 1 && week % 2 != 0) || (course.type == 2 && week % 2 == 0))
                }
            }

            val displayList = mutableListOf<Pair<CourseBean, Boolean>>()
            val occupiedNodes = mutableSetOf<Int>()

            // 1. Add all active courses first (they take highest priority for this week)
            for (c in activeCourses) {
                displayList.add(Pair(c, true))
                for (n in c.startNode until (c.startNode + c.step)) {
                    occupiedNodes.add(n)
                }
            }

            // 2. Add non-current week courses without overlapping, prioritizing the course closest in time
            // 需求：显示非本周课程应当只显示未开始的课程，彻底去掉已结束课程（endWeek < week）的显示
            if (table.showOtherWeekCourse && !resolved.isSwapped) {
                val inactiveCourses = dayCourses.filter { c ->
                    !activeCourses.contains(c) && (c.endWeek >= week)
                }

                // Lower score means closer in time to the current displayed week
                fun getDistanceScore(c: CourseBean): Double {
                    return when {
                        // Alternate week (单双周) within valid range
                        week in c.startWeek..c.endWeek -> 0.5
                        // Upcoming in future weeks
                        else -> (c.startWeek - week).toDouble()
                    }
                }

                // Sort candidates: closest distance first, then earlier startWeek, then longer step, then id
                val sortedCandidates = inactiveCourses.sortedWith(
                    compareBy(
                        { getDistanceScore(it) },
                        { it.startWeek },
                        { -it.step },
                        { it.id }
                    )
                )

                for (c in sortedCandidates) {
                    val courseNodes = c.startNode until (c.startNode + c.step)
                    // Only add if none of this course's section nodes are already occupied
                    val hasOverlap = courseNodes.any { it in occupiedNodes }
                    if (!hasOverlap) {
                        displayList.add(Pair(c, false))
                        occupiedNodes.addAll(courseNodes)
                    }
                }
            }

            val placements = computeCardPlacements(displayList)
            val gapPx = dpToPx(1.5f).coerceAtLeast(1)

            for (placement in placements) {
                val course = placement.course
                val isWeekActive = placement.isWeekActive
                val colIndex = placement.colIndex
                val totalCols = placement.totalCols

                val cardHeight = itemHeightPx * course.step + marTopPx * (course.step - 1)
                val cardTopMargin = (course.startNode - 1) * (itemHeightPx + marTopPx) + marTopPx
                val isNarrow = totalCols > 1

                val initialWidth = if (!isNarrow) {
                    ViewGroup.LayoutParams.MATCH_PARENT
                } else {
                    val startX = colIndex * estimatedColWidth / totalCols
                    val endX = (colIndex + 1) * estimatedColWidth / totalCols - (if (colIndex < totalCols - 1) gapPx else 0)
                    (endX - startX).coerceAtLeast(1)
                }
                val initialLeftMargin = if (!isNarrow) {
                    0
                } else {
                    colIndex * estimatedColWidth / totalCols
                }

                val courseCard = TextView(context).apply {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        isForceDarkAllowed = false
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        initialWidth,
                        cardHeight
                    ).apply {
                        topMargin = cardTopMargin
                        leftMargin = initialLeftMargin
                    }
                    val baseCardTextSize = if (isNarrow) 9.5f else table.itemTextSize.toFloat()
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, baseCardTextSize * textScale)
                    typeface = Typeface.DEFAULT_BOLD
                    val hPad = if (isNarrow) dpToPx(1.5f) else dpToPx(4f)
                    val vPad = if (isNarrow) dpToPx(2.5f) else dpToPx(4f)
                    setPadding(hPad, vPad, hPad, vPad)
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.0f)
                    includeFontPadding = false
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    val singleLineHeight = lineHeight.coerceAtLeast(paint.getFontMetricsInt(null))
                    maxLines = computeCardMaxLines(cardHeight, vPad, singleLineHeight)

                    val bgDrawable = (ContextCompat.getDrawable(context, R.drawable.course_item_bg)!!.mutate()) as GradientDrawable
                    bgDrawable.setStroke(dpToPx(1.5f), table.strokeColor)
                    if (isNarrow) {
                        bgDrawable.cornerRadius = dpToPx(6f).toFloat()
                    }

                    val alphaHex = String.format("%02X", (255 * (table.itemAlpha.coerceIn(0, 100) / 100f)).toInt())
                    val isSysDark = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
                    val isDark = isSysDark || cn.edu.usst.jwgl.util.ThemeManager.getThemeMode(context) == cn.edu.usst.jwgl.util.ThemeManager.MODE_DARK

                    if (isWeekActive) {
                        // 深色模式下文字强制纯白高亮；即使在浅色环境下，无论卡片底色深浅，统一采用高对比纯白，彻底杜绝黑底黑字
                        setTextColor(Color.WHITE)
                        bgDrawable.setStroke(dpToPx(1.5f), table.strokeColor)

                        try {
                            val baseHex = course.color.removePrefix("#")
                            val colorWithAlpha = Color.parseColor("#$alphaHex$baseHex")
                            bgDrawable.setColor(colorWithAlpha)
                        } catch (e: Exception) {
                            bgDrawable.setColor(Color.parseColor(course.color))
                        }
                    } else {
                        // Non-current week
                        if (isDark) {
                            setTextColor(0xFF94A3B8.toInt())
                            bgDrawable.setColor(Color.parseColor("#$alphaHex" + "242730"))
                            bgDrawable.setStroke(dpToPx(1f), 0x1AFFFFFF)
                        } else {
                            setTextColor(0xFF555555.toInt())
                            bgDrawable.setColor(Color.parseColor("#$alphaHex" + "CCCCCC"))
                            bgDrawable.setStroke(dpToPx(1.5f), table.strokeColor)
                        }
                        alpha = 0.65f
                    }
                    background = bgDrawable

                    val lockPrefix = if (course.isLocked) "[锁定] " else ""
                    val textBuilder = StringBuilder("$lockPrefix${course.courseName}")
                    val teacher = course.teacher?.trim()
                    if (!teacher.isNullOrBlank()) {
                        textBuilder.append("\n$teacher")
                    }
                    val room = course.room?.trim()
                    if (!room.isNullOrBlank()) {
                        textBuilder.append("\n@$room")
                    }

                    if (resolved.isSwapped) {
                        textBuilder.append("\n[${resolved.swapRemark ?: "调休"}]")
                    } else if (!isWeekActive) {
                        when (course.type) {
                            1 -> textBuilder.append("\n单周[非本周]")
                            2 -> textBuilder.append("\n双周[非本周]")
                            else -> textBuilder.append("\n[非本周]")
                        }
                    }

                    text = textBuilder.toString()

                    setOnClickListener {
                        val dialog = CourseDetailDialog.newInstance(
                            course,
                            targetDate = fullDateStr,
                            targetWeek = week,
                            isCurrentWeek = isWeekActive
                        )
                        dialog.setOnCourseChangedListener {
                            val mainAct = activity as? cn.edu.usst.jwgl.ui.MainActivity
                            if (mainAct != null) {
                                mainAct.reloadTimetableFromDb()
                            } else {
                                refresh()
                            }
                        }
                        dialog.show(parentFragmentManager, "CourseDetailDialog")
                    }
                }

                if (isNarrow) {
                    dayColumn.multiColCards.add(MultiColCardInfo(courseCard, colIndex, totalCols))
                }

                dayColumn.addView(courseCard)
            }

            llWeekColumnsContainer.addView(dayColumn)
        }

        // 5. Full-width Day-part Divider Lines (Morning/Afternoon and Afternoon/Evening)
        // Remove existing dividers and break pill from flScheduleContent first
        for (idx in flScheduleContent.childCount - 1 downTo 0) {
            val child = flScheduleContent.getChildAt(idx)
            if (child.id == R.id.flScheduleContent || child == view?.findViewById(R.id.llContentContainer)) {
                continue
            }
            if (child.tag == "day_part_divider" || child.tag == "sidebar_break_pill") {
                flScheduleContent.removeViewAt(idx)
            }
        }
        breakTimePill = null

        if (showDayParts) {
            val dividerColor = if (isDark) {
                // 深色模式下：使用内敛柔和的深灰分界线，消除突兀刺眼的红线
                Color.parseColor("#262933")
            } else {
                // 浅色模式下：使用细腻半透明灰线，消除突兀刺眼的红线
                Color.parseColor("#1A000000")
            }
            val dividerHeightPx = dpToPx(1f).coerceAtLeast(1)

            // Noon Divider (between morning and afternoon)
            val noonY = morningEndNode * (itemHeightPx + marTopPx) + (marTopPx - dividerHeightPx) / 2
            val noonLine = View(context).apply {
                tag = "day_part_divider"
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dividerHeightPx
                ).apply {
                    topMargin = noonY
                }
                setBackgroundColor(dividerColor)
            }
            flScheduleContent.addView(noonLine)

            // Evening Divider (between afternoon and evening)
            val eveningY = afternoonEndNode * (itemHeightPx + marTopPx) + (marTopPx - dividerHeightPx) / 2
            val eveningLine = View(context).apply {
                tag = "day_part_divider"
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dividerHeightPx
                ).apply {
                    topMargin = eveningY
                }
                setBackgroundColor(dividerColor)
            }
            flScheduleContent.addView(eveningLine)
        }

        // 6. Mode A sidebar current-time indicator (node capsule highlight + seam break HH:mm pill, no horizontal line)
        indicatorIsCurrentWeek = (week == curWeek)
        indicatorIsDark = isDark
        indicatorMarTopPx = marTopPx
        indicatorSlotHeightPx = if (isExamWeek) examSessionHeightPx else itemHeightPx
        indicatorSlots = if (isExamWeek) {
            SidebarTimeIndicatorResolver.buildExamSlots(ExamHelper.SESSIONS)
        } else {
            SidebarTimeIndicatorResolver.buildRegularSlots(times, table.nodes)
        }

        if (indicatorIsCurrentWeek && indicatorSlots.isNotEmpty()) {
            val pillHeightPx = dpToPx(16f)
            val pillWidthPx = dpToPx(36f)
            val pillBg = GradientDrawable().apply {
                cornerRadius = pillHeightPx / 2f
                if (isDark) {
                    setColor(Color.parseColor("#661D24"))
                    setStroke(dpToPx(1f).coerceAtLeast(1), Color.parseColor("#8C2B35"))
                } else {
                    setColor(Color.parseColor("#FFDAD8"))
                    setStroke(dpToPx(1f).coerceAtLeast(1), ContextCompat.getColor(context, R.color.primary))
                }
            }
            val pill = TextView(context).apply {
                tag = "sidebar_break_pill"
                layoutParams = FrameLayout.LayoutParams(pillWidthPx, pillHeightPx).apply {
                    leftMargin = sideInsetPx
                }
                background = pillBg
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
                typeface = Typeface.MONOSPACE
                paint.isFakeBoldText = true
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8.5f * textScale.coerceAtMost(1.05f))
                setTextColor(if (isDark) Color.WHITE else ContextCompat.getColor(context, R.color.primary))
                elevation = dpToPx(2f).toFloat()
                isClickable = false
                isFocusable = false
                visibility = View.GONE
            }
            flScheduleContent.addView(pill)
            breakTimePill = pill
        }

        updateCurrentTimeIndicator()
        if (isResumed) {
            scheduleNextMinuteTick()
        }
    }

    private fun updateCurrentTimeIndicator() {
        val ctx = context ?: return
        if (!indicatorIsCurrentWeek || indicatorSlots.isEmpty()) {
            clearSidebarHighlight()
            breakTimePill?.visibility = View.GONE
            return
        }

        val cal = Calendar.getInstance()
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        when (val state = SidebarTimeIndicatorResolver.resolve(indicatorSlots, nowMinutes)) {
            is SidebarTimeState.Hidden -> {
                clearSidebarHighlight()
                breakTimePill?.visibility = View.GONE
            }
            is SidebarTimeState.InSlot -> {
                breakTimePill?.visibility = View.GONE
                applySidebarHighlight(ctx, state.slotIndex)
            }
            is SidebarTimeState.InBreak -> {
                clearSidebarHighlight()
                val pill = breakTimePill ?: return
                val lp = pill.layoutParams as? FrameLayout.LayoutParams ?: return
                val centerY = SidebarTimeIndicatorResolver.computeBreakCenterYPx(
                    afterSlotIndex = state.afterSlotIndex,
                    seamFraction = state.seamFraction,
                    slotHeightPx = indicatorSlotHeightPx,
                    marTopPx = indicatorMarTopPx
                )
                val pillH = lp.height.coerceAtLeast(dpToPx(16f))
                val maxTop = (sidebarNodeHolders.size * (indicatorSlotHeightPx + indicatorMarTopPx) - pillH).coerceAtLeast(0)
                lp.topMargin = (centerY - pillH / 2).coerceIn(0, maxTop)
                pill.layoutParams = lp
                pill.text = state.timeLabel
                pill.visibility = View.VISIBLE
            }
        }
    }

    private fun applySidebarHighlight(context: android.content.Context, slotIndex: Int) {
        if (activeHighlightedSlotIndex == slotIndex) return
        clearSidebarHighlight()
        val holder = sidebarNodeHolders.firstOrNull { it.slotIndex == slotIndex } ?: return
        val density = context.resources.displayMetrics.density
        val shape = GradientDrawable().apply {
            if (indicatorIsDark) {
                setColor(Color.parseColor("#661D24"))
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.parseColor("#8C2B35"))
            } else {
                setColor(Color.parseColor("#FFDAD8"))
            }
            cornerRadius = 10f * density
        }
        holder.container.background = shape
        val primaryColor = ContextCompat.getColor(context, R.color.primary)
        val activeTagColor = if (indicatorIsDark) Color.parseColor("#FFD8D6") else primaryColor
        val activeNodeColor = if (indicatorIsDark) Color.WHITE else primaryColor
        val activeTimeColor = if (indicatorIsDark) Color.parseColor("#FFD8D6") else primaryColor
        holder.tvTag?.setTextColor(activeTagColor)
        holder.tvNode.setTextColor(activeNodeColor)
        holder.tvTime?.setTextColor(activeTimeColor)
        activeHighlightedSlotIndex = slotIndex
    }

    private fun clearSidebarHighlight() {
        if (activeHighlightedSlotIndex == -1) return
        val holder = sidebarNodeHolders.firstOrNull { it.slotIndex == activeHighlightedSlotIndex }
        if (holder != null) {
            holder.container.background = null
            holder.tvTag?.setTextColor(holder.normalTagColor)
            holder.tvNode.setTextColor(holder.normalNodeColor)
            holder.tvTime?.setTextColor(holder.normalTimeColor)
        }
        activeHighlightedSlotIndex = -1
    }

    private fun showExamDetailDialog(exam: ExamItem) {
        val context = context ?: return
        val sb = StringBuilder()
        sb.append("考试时间：").append(exam.examTime).append("\n\n")
        sb.append("考场地点：").append(exam.location.ifBlank { "待定" })
        if (exam.building.isNotBlank() && !exam.location.contains(exam.building)) {
            sb.append(" (").append(exam.building).append(")")
        }
        sb.append("\n\n")
        sb.append("考试座号：").append(exam.seatNumber.ifBlank { "未指定" }).append("\n\n")
        if (exam.examName.isNotBlank()) {
            sb.append("考试类别：").append(exam.examName).append("\n\n")
        }
        sb.append("考核方式：").append(exam.examMethod.ifBlank { "笔试(闭卷)" })
        if (exam.examNature.isNotBlank()) {
            sb.append(" · ").append(exam.examNature)
        }
        sb.append("\n\n")
        sb.append("课程学分：").append(exam.credit).append(" 学分")
        if (exam.remarks.isNotBlank()) {
            sb.append("\n\n备注：").append(exam.remarks)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(exam.courseName)
            .setMessage(sb.toString())
            .setPositiveButton("我知道了", null)
            .show()
    }

    private data class CardPlacement(
        val course: CourseBean,
        val isWeekActive: Boolean,
        val colIndex: Int,
        val totalCols: Int
    )

    private fun computeCardPlacements(items: List<Pair<CourseBean, Boolean>>): List<CardPlacement> {
        return computeOverlapColumns(
            items = items,
            startNodeOf = { it.first.startNode },
            stepOf = { it.first.step },
            tieBreakerOf = { it.first.id.toString() }
        ).map { placement ->
            CardPlacement(
                course = placement.item.first,
                isWeekActive = placement.item.second,
                colIndex = placement.colIndex,
                totalCols = placement.totalCols
            )
        }
    }

    private fun timetableTextScale(): Float =
        resources.configuration.fontScale.coerceIn(0.85f, 1.15f)

    private fun dpToPx(dp: Float): Int {
        val metrics = resources.displayMetrics
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, metrics).toInt()
    }

    companion object {
        const val ARG_WEEK = "arg_week"
        const val ARG_TABLE_ID = "arg_table_id"

        /**
         * Compute maximum lines fitting inside a course card based on its height,
         * vertical padding, and single-line text height so multi-line locations aren't
         * prematurely ellipsized while vertical space remains.
         */
        fun computeCardMaxLines(cardHeight: Int, verticalPadding: Int, lineHeightPx: Int): Int {
            val availableHeight = (cardHeight - verticalPadding * 2).coerceAtLeast(1)
            val safeLineHeight = lineHeightPx.coerceAtLeast(1)
            return (availableHeight / safeLineHeight).coerceAtLeast(2)
        }

        fun computeExamSessionHeightPx(
            viewportHeightPx: Int,
            itemHeightPx: Int,
            marTopPx: Int,
            minHeightPx: Int,
            maxHeightPx: Int,
            sessionCount: Int = ExamHelper.SESSIONS.size
        ): Int {
            val safeMin = minHeightPx.coerceAtLeast(1)
            val safeMax = maxHeightPx.coerceAtLeast(safeMin)
            val count = sessionCount.coerceAtLeast(1)
            val rawHeight = if (viewportHeightPx > 0) {
                (viewportHeightPx - marTopPx * (count + 1)) / count
            } else {
                itemHeightPx * 3 + marTopPx * 2
            }
            return rawHeight.coerceIn(safeMin, safeMax)
        }

        fun examColorKey(exam: ExamItem): String {
            val code = exam.courseCode.trim()
            return if (code.isNotEmpty()) {
                code.uppercase(java.util.Locale.ROOT)
            } else {
                exam.courseName.trim().lowercase(java.util.Locale.ROOT)
            }
        }

        private fun normalizeHexColor(rawColor: String): String? {
            val cleaned = rawColor.trim().removePrefix("#")
            return when (cleaned.length) {
                6 -> "#${cleaned.uppercase(java.util.Locale.ROOT)}"
                8 -> "#${cleaned.substring(2).uppercase(java.util.Locale.ROOT)}"
                else -> null
            }
        }

        fun buildExamColorMap(exams: List<ExamItem>, allCourses: List<CourseBean>): Map<String, String> {
            val colorByCode = mutableMapOf<String, String>()
            val colorByName = mutableMapOf<String, String>()
            for (course in allCourses) {
                val normalizedColor = normalizeHexColor(course.color) ?: continue
                val code = course.classCode.trim().uppercase(java.util.Locale.ROOT)
                if (code.isNotEmpty() && !colorByCode.containsKey(code)) {
                    colorByCode[code] = normalizedColor
                }
                val name = course.courseName.trim().lowercase(java.util.Locale.ROOT)
                if (name.isNotEmpty() && !colorByName.containsKey(name)) {
                    colorByName[name] = normalizedColor
                }
            }

            val distinctExams = linkedMapOf<String, ExamItem>()
            for (exam in exams) {
                val key = examColorKey(exam)
                if (key.isNotEmpty() && !distinctExams.containsKey(key)) {
                    distinctExams[key] = exam
                }
            }

            val result = linkedMapOf<String, String>()
            val usedColors = mutableSetOf<String>()

            // Pass 1: reuse matching regular-week course colors
            for ((key, exam) in distinctExams) {
                val code = exam.courseCode.trim().uppercase(java.util.Locale.ROOT)
                val name = exam.courseName.trim().lowercase(java.util.Locale.ROOT)
                val matchedColor = (if (code.isNotEmpty()) colorByCode[code] else null)
                    ?: (if (name.isNotEmpty()) colorByName[name] else null)
                if (matchedColor != null) {
                    result[key] = matchedColor
                    usedColors.add(matchedColor)
                }
            }

            // Pass 2: assign distinct fallback palette colors avoiding already-used colors
            val paletteSize = CourseUtils.CUSTOMIZED_COLORS.size
            var fallbackIdx = 0
            for (key in distinctExams.keys) {
                if (result.containsKey(key)) continue
                var pickedColor: String? = null
                for (offset in 0 until paletteSize) {
                    val candidate = normalizeHexColor(CourseUtils.getColorHex(offset)) ?: continue
                    if (!usedColors.contains(candidate)) {
                        pickedColor = candidate
                        break
                    }
                }
                if (pickedColor == null) {
                    pickedColor = normalizeHexColor(CourseUtils.getColorHex(fallbackIdx++)) ?: "#4A90E2"
                }
                result[key] = pickedColor
                usedColors.add(pickedColor)
            }

            return result
        }

        fun formatExamCardText(exam: ExamItem): String {
            val loc = if (exam.location.isNotBlank()) "@${exam.location}" else "@考场待定"
            val seat = if (exam.seatNumber.isNotBlank()) "座号:${exam.seatNumber}" else exam.examMethod.ifBlank { "考试" }
            return "${exam.courseName}\n$loc\n$seat"
        }

        fun newInstance(week: Int, tableId: Int = -1): ScheduleWeekFragment {
            return ScheduleWeekFragment().apply {
                arguments = Bundle().apply {
                    putInt(ARG_WEEK, week)
                    putInt(ARG_TABLE_ID, tableId)
                }
            }
        }
    }
}

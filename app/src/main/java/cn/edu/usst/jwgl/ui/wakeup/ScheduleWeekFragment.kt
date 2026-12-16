package cn.edu.usst.jwgl.ui.wakeup

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.util.TypedValue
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
        }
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

        val itemHeightPx = dpToPx(table.itemHeight.toFloat())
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

        // 3. Sidebar Nodes
        llSidebarNodes.removeAllViews()
        if (isExamWeek) {
            // 考试周时刻表：三场制 (09:00-11:00, 13:00-15:00, 15:30-17:30)
            for (session in ExamHelper.SESSIONS) {
                val nodeLayout = LinearLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        examSessionHeightPx
                    ).apply {
                        topMargin = marTopPx
                    }
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                }

                val tvNode = TextView(context).apply {
                    text = "场次${session.index}"
                    textSize = 10.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ContextCompat.getColor(context, R.color.primary))
                    gravity = Gravity.CENTER
                }
                nodeLayout.addView(tvNode)

                val tvTime = TextView(context).apply {
                    text = "${session.startTime}\n${session.endTime}"
                    textSize = 9.5f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.1f)
                }
                nodeLayout.addView(tvTime)

                llSidebarNodes.addView(nodeLayout)
            }
        } else {
            for (node in 1..table.nodes) {
                val nodeLayout = LinearLayout(context).apply {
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
                    val tvTag = TextView(context).apply {
                        text = tagText
                        textSize = 8f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(ContextCompat.getColor(context, R.color.primary))
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dpToPx(1f))
                    }
                    nodeLayout.addView(tvTag)
                }

                val tvNode = TextView(context).apply {
                    text = node.toString()
                    textSize = if (showDayParts && (node == 1 || node == 6 || node == eveningStartNode)) 11f else 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    gravity = Gravity.CENTER
                }
                nodeLayout.addView(tvNode)

                if (table.showTime && node <= times.size) {
                    val timeItem = times[node - 1]
                    val tvTime = TextView(context).apply {
                        text = "${timeItem.startTime}\n${timeItem.endTime}"
                        textSize = 8.5f
                        setTextColor(ContextCompat.getColor(context, R.color.text_tertiary))
                        gravity = Gravity.CENTER
                        setLineSpacing(0f, 0.95f)
                    }
                    nodeLayout.addView(tvTime)
                }

                llSidebarNodes.addView(nodeLayout)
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
                    textSize = 11.5f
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
                        textSize = table.itemTextSize.toFloat()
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
                    textSize = if (isNarrow) 9.5f else table.itemTextSize.toFloat()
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
        // Remove existing dividers from flScheduleContent first
        for (idx in flScheduleContent.childCount - 1 downTo 0) {
            val child = flScheduleContent.getChildAt(idx)
            if (child.id == R.id.flScheduleContent || child == view?.findViewById(R.id.llContentContainer)) {
                continue
            }
            if (child.tag == "day_part_divider") {
                flScheduleContent.removeViewAt(idx)
            }
        }

        if (showDayParts) {
            val isSysDark = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
            val isDark = isSysDark || cn.edu.usst.jwgl.util.ThemeManager.getThemeMode(context) == cn.edu.usst.jwgl.util.ThemeManager.MODE_DARK
            val dividerColor = if (isDark) {
                // 深色模式下：使用内敛柔和的深灰分界线，消除突兀刺眼的红线
                Color.parseColor("#262933")
            } else {
                // 浅色模式下：使用细腻半透明灰线，消除突兀刺眼的红线
                Color.parseColor("#1A000000")
            }
            val dividerHeightPx = if (isDark) dpToPx(1f).coerceAtLeast(1) else dpToPx(1f).coerceAtLeast(1)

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

    private data class MultiColCardInfo(
        val cardView: View,
        val colIndex: Int,
        val totalCols: Int
    )

    private class DayColumnLayout(context: android.content.Context) : FrameLayout(context) {
        internal val multiColCards = mutableListOf<MultiColCardInfo>()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
            if (availableWidth > 0 && multiColCards.isNotEmpty()) {
                val gapPx = (context.resources.displayMetrics.density * 1.5f).toInt().coerceAtLeast(1)
                for (info in multiColCards) {
                    val startX = info.colIndex * availableWidth / info.totalCols
                    val endX = (info.colIndex + 1) * availableWidth / info.totalCols - (if (info.colIndex < info.totalCols - 1) gapPx else 0)
                    val targetWidth = (endX - startX).coerceAtLeast(1)
                    val lp = info.cardView.layoutParams as? FrameLayout.LayoutParams ?: continue
                    lp.width = targetWidth
                    lp.leftMargin = startX
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun computeCardPlacements(items: List<Pair<CourseBean, Boolean>>): List<CardPlacement> {
        if (items.isEmpty()) return emptyList()

        val sortedItems = items.sortedWith(
            compareBy(
                { it.first.startNode },
                { -it.first.step },
                { it.first.id }
            )
        )

        val clusters = mutableListOf<MutableList<Pair<CourseBean, Boolean>>>()
        var currentCluster = mutableListOf<Pair<CourseBean, Boolean>>()
        var currentClusterEnd = -1

        for (item in sortedItems) {
            val course = item.first
            val courseEnd = course.startNode + course.step - 1

            if (currentCluster.isEmpty()) {
                currentCluster.add(item)
                currentClusterEnd = courseEnd
            } else {
                if (course.startNode <= currentClusterEnd) {
                    currentCluster.add(item)
                    if (courseEnd > currentClusterEnd) {
                        currentClusterEnd = courseEnd
                    }
                } else {
                    clusters.add(currentCluster)
                    currentCluster = mutableListOf(item)
                    currentClusterEnd = courseEnd
                }
            }
        }
        if (currentCluster.isNotEmpty()) {
            clusters.add(currentCluster)
        }

        val result = mutableListOf<CardPlacement>()

        for (cluster in clusters) {
            if (cluster.size == 1) {
                val single = cluster[0]
                result.add(CardPlacement(single.first, single.second, colIndex = 0, totalCols = 1))
                continue
            }

            val colEndNodes = mutableListOf<Int>()
            val assignments = mutableListOf<Triple<CourseBean, Boolean, Int>>()

            for (item in cluster) {
                val c = item.first
                val cEnd = c.startNode + c.step - 1
                var assignedCol = -1
                for (col in 0 until colEndNodes.size) {
                    if (colEndNodes[col] < c.startNode) {
                        assignedCol = col
                        colEndNodes[col] = cEnd
                        break
                    }
                }
                if (assignedCol == -1) {
                    assignedCol = colEndNodes.size
                    colEndNodes.add(cEnd)
                }
                assignments.add(Triple(c, item.second, assignedCol))
            }

            val totalCols = colEndNodes.size.coerceAtLeast(1)
            for ((c, isWeekActive, colIndex) in assignments) {
                result.add(CardPlacement(c, isWeekActive, colIndex, totalCols))
            }
        }

        return result
    }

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

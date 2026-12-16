package cn.edu.usst.jwgl.widget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import cn.edu.usst.jwgl.data.wakeup.AppDatabase
import cn.edu.usst.jwgl.data.wakeup.CourseAdjustmentResolver
import cn.edu.usst.jwgl.data.wakeup.CourseBean
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.util.CourseReminderManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

internal data class WidgetBadgePalette(
    val bgResId: Int,
    val textColor: Int
)

/**
 * Shared loader, binder, and light/dark palette resolver for desktop widget list items
 * and header badges, used by both [MultiFeedWidgetRenderer] (API 31+ RemoteCollectionItems)
 * and [TodayScheduleWidgetService] (RemoteViewsService fallback).
 */
internal object WidgetFeedItemBinder {

    private const val COLOR_URGENT_DARK_TEXT = 0xFFFECACA.toInt()
    private const val COLOR_URGENT_LIGHT_TEXT = 0xFFB91C1C.toInt()
    private const val COLOR_ACCENT_DARK_TEXT = 0xFFFFDAD8.toInt()
    private const val COLOR_ACCENT_LIGHT_TEXT = 0xFF8C1D27.toInt()
    private const val COLOR_DARK_ON_PRIMARY = 0xFF561D22.toInt()
    private const val COLOR_DARK_PRIMARY = 0xFFFFB4AB.toInt()
    private const val COLOR_WHITE = 0xFFFFFFFF.toInt()

    private const val COLOR_PRIMARY_TEXT_DARK = 0xFFF3F4F6.toInt()
    private const val COLOR_PRIMARY_TEXT_LIGHT = 0xFF1D2939.toInt()
    private const val COLOR_SECONDARY_TEXT_DARK = 0xFFCBD5E1.toInt()
    private const val COLOR_SECONDARY_TEXT_LIGHT = 0xFF667085.toInt()
    private const val COLOR_TERTIARY_TEXT_DARK = 0xFF9CA3AF.toInt()
    private const val COLOR_TERTIARY_TEXT_LIGHT = 0xFF98A2B3.toInt()

    private const val COLOR_STRIP_URGENT = 0xFFEF4444.toInt()
    private const val COLOR_STRIP_TRONCLASS = 0xFF2563EB.toInt()
    private const val COLOR_STRIP_CHAOXING = 0xFFEA580C.toInt()
    private const val COLOR_FALLBACK_COURSE = 0xFF8C1D27.toInt()

    sealed class FeedItem {
        data class Course(
            val name: String,
            val timeStr: String,
            val room: String,
            val teacher: String,
            val colorHex: String,
            val isPassed: Boolean = false,
            val hasTodo: Boolean = false
        ) : FeedItem()

        data class Todo(val todo: UnifiedTodo) : FeedItem()

        data class Notice(val bulletin: UnifiedBulletin) : FeedItem()
    }

    fun resolveTodoRemainingStyle(urgent: Boolean, isDark: Boolean): WidgetBadgePalette {
        return when {
            urgent && isDark -> WidgetBadgePalette(R.drawable.bg_widget_urgent_badge_dark, COLOR_URGENT_DARK_TEXT)
            urgent && !isDark -> WidgetBadgePalette(R.drawable.bg_widget_urgent_badge_light, COLOR_URGENT_LIGHT_TEXT)
            !urgent && isDark -> WidgetBadgePalette(R.drawable.bg_widget_pill_accent_dark, COLOR_ACCENT_DARK_TEXT)
            else -> WidgetBadgePalette(R.drawable.bg_widget_pill_accent_light, COLOR_ACCENT_LIGHT_TEXT)
        }
    }

    fun resolveTabPillStyle(selected: Boolean, isDark: Boolean): WidgetBadgePalette {
        return when {
            selected && isDark -> WidgetBadgePalette(R.drawable.bg_widget_tab_selected_dark, COLOR_DARK_ON_PRIMARY)
            selected && !isDark -> WidgetBadgePalette(R.drawable.bg_widget_tab_selected_light, COLOR_WHITE)
            !selected && isDark -> WidgetBadgePalette(R.drawable.bg_widget_badge_dark, COLOR_DARK_PRIMARY)
            else -> WidgetBadgePalette(R.drawable.bg_widget_badge_light, COLOR_ACCENT_LIGHT_TEXT)
        }
    }

    fun resolveAccentPillStyle(isDark: Boolean): WidgetBadgePalette {
        return if (isDark) {
            WidgetBadgePalette(R.drawable.bg_widget_pill_accent_dark, COLOR_ACCENT_DARK_TEXT)
        } else {
            WidgetBadgePalette(R.drawable.bg_widget_pill_accent_light, COLOR_ACCENT_LIGHT_TEXT)
        }
    }

    fun resolveBadgeStyle(isDark: Boolean): WidgetBadgePalette {
        return if (isDark) {
            WidgetBadgePalette(R.drawable.bg_widget_badge_dark, COLOR_DARK_PRIMARY)
        } else {
            WidgetBadgePalette(R.drawable.bg_widget_badge_light, COLOR_ACCENT_LIGHT_TEXT)
        }
    }

    fun loadItems(
        context: Context,
        activeTab: Int,
        dayOffset: Int,
        config: WidgetConfig,
        maxItems: Int = Int.MAX_VALUE
    ): List<FeedItem> {
        return when (activeTab) {
            WidgetConfig.TAB_TODOS -> {
                WidgetFeedRepository.loadTodosWithin(context, config.feedDaysWindow)
                    .take(maxItems)
                    .map { FeedItem.Todo(it) }
            }
            WidgetConfig.TAB_NOTICES -> {
                WidgetFeedRepository.loadNoticesWithin(context, config.feedDaysWindow)
                    .take(maxItems)
                    .map { FeedItem.Notice(it) }
            }
            else -> loadCourses(context, dayOffset, config).take(maxItems)
        }
    }

    private fun loadCourses(
        context: Context,
        dayOffset: Int,
        config: WidgetConfig
    ): List<FeedItem.Course> {
        val result = mutableListOf<FeedItem.Course>()
        try {
            val db = AppDatabase.getDatabase(context)
            val targetCal = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
            }
            val ongoingTarget = CourseUtils.findOngoingTableForDate(db.tableDao.getAllTables(), targetCal)
                ?: return emptyList()
            val activeTable = ongoingTarget.table
            val weekNum = ongoingTarget.week
            val dayOfWeek = targetCal.get(Calendar.DAY_OF_WEEK)
            val dayNumber = if (dayOfWeek == Calendar.SUNDAY) 7 else (dayOfWeek - 1)
            val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(targetCal.time)

            val allCourses = db.courseBaseDao.getCourseOfTable(activeTable.id)
            val resolved = CourseAdjustmentResolver.resolve(
                db,
                activeTable.id,
                dateStr,
                weekNum,
                dayNumber,
                allCourses
            )

            val dayCourses: List<CourseBean> = if (resolved.isHolidayOff) {
                emptyList()
            } else if (resolved.isSwapped) {
                resolved.courses.sortedBy { it.startNode }
            } else {
                val weekType = if (weekNum % 2 != 0) 1 else 2
                db.courseBaseDao.getCourseByDayAndWeekOfTable(
                    dayNumber,
                    weekNum,
                    weekType,
                    activeTable.id
                ).sortedBy { it.startNode }
            }

            val timeDetails = db.timeDetailDao.getTimeDetails(activeTable.timeTable)
            val nowCal = Calendar.getInstance()
            val currentTimeVal = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)

            val activeTodos = if (config.showPortalTodos) {
                WidgetFeedRepository.loadActiveTodos(context)
            } else {
                emptyList()
            }

            for (c in dayCourses) {
                val startNode = c.startNode
                val endNode = c.startNode + c.step - 1
                val startTime = timeDetails.find { it.node == startNode }?.startTime
                    ?: CourseReminderManager.SECTION_START_TIMES[startNode]?.let {
                        "%02d:%02d".format(it.first, it.second)
                    }
                    ?: ""
                val endTime = timeDetails.find { it.node == endNode }?.endTime ?: ""

                val sectionStr = if (c.step > 1) "${startNode}-${endNode}节" else "${startNode}节"
                val timeStr = if (config.showTimeRange && startTime.isNotEmpty() && endTime.isNotEmpty()) {
                    "$sectionStr $startTime-$endTime"
                } else if (config.showTimeRange && startTime.isNotEmpty()) {
                    "$sectionStr $startTime"
                } else {
                    sectionStr
                }

                var isPassed = false
                if (dayOffset == 0 && endTime.isNotEmpty()) {
                    try {
                        val parts = endTime.split(":")
                        if (parts.size == 2) {
                            val endVal = parts[0].trim().toInt() * 60 + parts[1].trim().toInt()
                            if (currentTimeVal > endVal) {
                                isPassed = true
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                if (dayOffset == 0 && config.hidePastCourses && isPassed) {
                    continue
                }

                val room = c.room?.ifEmpty { "未指定地点" } ?: "未指定地点"
                val teacher = c.teacher?.ifEmpty { "--" } ?: "--"
                val colorHex = if (!c.color.isNullOrEmpty() && c.color.startsWith("#")) c.color else "#4A90E2"

                val hasTodo = if (config.showPortalTodos) {
                    activeTodos.any {
                        WidgetConfig.matchesCourseName(it.cleanCourseName, c.courseName) ||
                            WidgetConfig.matchesCourseName(it.courseName, c.courseName)
                    }
                } else {
                    false
                }

                result.add(
                    FeedItem.Course(
                        name = c.courseName,
                        timeStr = timeStr,
                        room = room,
                        teacher = teacher,
                        colorHex = colorHex,
                        isPassed = isPassed,
                        hasTodo = hasTodo
                    )
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return result
    }

    fun bindItemView(
        context: Context,
        item: FeedItem,
        config: WidgetConfig,
        isDark: Boolean
    ): RemoteViews {
        return when (item) {
            is FeedItem.Course -> bindCourseView(context, item, config, isDark)
            is FeedItem.Todo -> bindTodoView(context, item.todo, isDark)
            is FeedItem.Notice -> bindNoticeView(context, item.bulletin, isDark)
        }
    }

    private fun bindCourseView(
        context: Context,
        item: FeedItem.Course,
        config: WidgetConfig,
        isDark: Boolean
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_item_course)
        val itemBgRes = if (isDark) R.drawable.bg_widget_item_dark else R.drawable.bg_widget_item_light
        views.setInt(R.id.llCourseItemRoot, "setBackgroundResource", itemBgRes)

        views.setTextViewText(R.id.tvCourseName, item.name)
        views.setTextViewText(R.id.tvCourseTime, item.timeStr)
        views.setTextViewText(R.id.tvCourseRoom, item.room)
        views.setTextViewText(R.id.tvCourseTeacher, item.teacher)

        views.setViewVisibility(R.id.tvCourseTeacher, if (config.showTeacher) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.tvCourseRoom, if (config.showRoom) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.tvCourseTodoBadge, if (config.showPortalTodos && item.hasTodo) View.VISIBLE else View.GONE)

        val primaryTextColor = if (isDark) COLOR_PRIMARY_TEXT_DARK else COLOR_PRIMARY_TEXT_LIGHT
        val secondaryTextColor = if (isDark) COLOR_SECONDARY_TEXT_DARK else COLOR_SECONDARY_TEXT_LIGHT
        val tertiaryTextColor = if (isDark) COLOR_TERTIARY_TEXT_DARK else COLOR_TERTIARY_TEXT_LIGHT

        views.setTextColor(R.id.tvCourseName, primaryTextColor)
        views.setTextColor(R.id.tvCourseRoom, secondaryTextColor)
        views.setTextColor(R.id.tvCourseTeacher, tertiaryTextColor)

        val timeStyle = resolveAccentPillStyle(isDark)
        views.setInt(R.id.tvCourseTime, "setBackgroundResource", timeStyle.bgResId)
        views.setTextColor(R.id.tvCourseTime, timeStyle.textColor)

        val todoBadgeStyle = resolveTodoRemainingStyle(urgent = true, isDark = isDark)
        views.setInt(R.id.tvCourseTodoBadge, "setBackgroundResource", todoBadgeStyle.bgResId)
        views.setTextColor(R.id.tvCourseTodoBadge, todoBadgeStyle.textColor)

        val colorInt = try {
            Color.parseColor(item.colorHex)
        } catch (_: Exception) {
            COLOR_FALLBACK_COURSE
        }
        views.setInt(R.id.viewCourseColor, "setBackgroundColor", colorInt)

        val fillInIntent = Intent().apply {
            putExtra(TodayScheduleWidgetService.EXTRA_WIDGET_CLICK_TYPE, TodayScheduleWidgetService.CLICK_TYPE_SCHEDULE)
            putExtra(MainActivity.EXTRA_TAB, 1)
        }
        views.setOnClickFillInIntent(R.id.llCourseItemRoot, fillInIntent)
        return views
    }

    private fun bindTodoView(
        context: Context,
        todo: UnifiedTodo,
        isDark: Boolean
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_item_todo)
        val itemBgRes = if (isDark) R.drawable.bg_widget_item_dark else R.drawable.bg_widget_item_light
        views.setInt(R.id.llTodoItemRoot, "setBackgroundResource", itemBgRes)

        val primaryTextColor = if (isDark) COLOR_PRIMARY_TEXT_DARK else COLOR_PRIMARY_TEXT_LIGHT
        val secondaryTextColor = if (isDark) COLOR_SECONDARY_TEXT_DARK else COLOR_SECONDARY_TEXT_LIGHT
        val tertiaryTextColor = if (isDark) COLOR_TERTIARY_TEXT_DARK else COLOR_TERTIARY_TEXT_LIGHT

        views.setTextViewText(R.id.tvTodoTitle, todo.cleanTitle)
        views.setTextViewText(R.id.tvTodoCourse, todo.cleanCourseName)
        views.setTextViewText(
            R.id.tvTodoPlatform,
            if (todo.platform == LearningPlatform.TRONCLASS) "畅课" else "学习通"
        )
        views.setTextViewText(R.id.tvTodoRemaining, todo.getRemainingTimeText())
        views.setTextViewText(R.id.tvTodoDeadline, todo.getFormattedDeadline())

        views.setTextColor(R.id.tvTodoTitle, primaryTextColor)
        views.setTextColor(R.id.tvTodoCourse, secondaryTextColor)
        views.setTextColor(R.id.tvTodoDeadline, tertiaryTextColor)

        val platformStyle = resolveBadgeStyle(isDark)
        views.setInt(R.id.tvTodoPlatform, "setBackgroundResource", platformStyle.bgResId)
        views.setTextColor(R.id.tvTodoPlatform, platformStyle.textColor)

        val urgent = todo.isUrgent()
        val stripColor = when {
            urgent -> COLOR_STRIP_URGENT
            todo.platform == LearningPlatform.TRONCLASS -> COLOR_STRIP_TRONCLASS
            else -> COLOR_STRIP_CHAOXING
        }
        views.setInt(R.id.viewTodoColor, "setBackgroundColor", stripColor)

        val remainingStyle = resolveTodoRemainingStyle(urgent = urgent, isDark = isDark)
        views.setInt(R.id.tvTodoRemaining, "setBackgroundResource", remainingStyle.bgResId)
        views.setTextColor(R.id.tvTodoRemaining, remainingStyle.textColor)

        val fillInIntent = Intent().apply {
            putExtra(TodayScheduleWidgetService.EXTRA_WIDGET_CLICK_TYPE, TodayScheduleWidgetService.CLICK_TYPE_TODO)
            putExtra(TodayScheduleWidgetService.EXTRA_PLATFORM, todo.platform.name)
            putExtra(TodayScheduleWidgetService.EXTRA_TODO_ID, todo.originalTodoId)
            putExtra(TodayScheduleWidgetService.EXTRA_COURSE_ID, todo.originalCourseId)
            putExtra(TodayScheduleWidgetService.EXTRA_CLASS_ID, todo.originalClassId ?: "")
            putExtra(TodayScheduleWidgetService.EXTRA_TITLE, todo.cleanTitle)
            putExtra(TodayScheduleWidgetService.EXTRA_COURSE_NAME, todo.cleanCourseName)
            putExtra(TodayScheduleWidgetService.EXTRA_DETAIL_URL, todo.detailUrl ?: "")
        }
        views.setOnClickFillInIntent(R.id.llTodoItemRoot, fillInIntent)
        return views
    }

    private fun bindNoticeView(
        context: Context,
        bulletin: UnifiedBulletin,
        isDark: Boolean
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_item_notice)
        val itemBgRes = if (isDark) R.drawable.bg_widget_item_dark else R.drawable.bg_widget_item_light
        views.setInt(R.id.llNoticeItemRoot, "setBackgroundResource", itemBgRes)

        val primaryTextColor = if (isDark) COLOR_PRIMARY_TEXT_DARK else COLOR_PRIMARY_TEXT_LIGHT
        val secondaryTextColor = if (isDark) COLOR_SECONDARY_TEXT_DARK else COLOR_SECONDARY_TEXT_LIGHT
        val tertiaryTextColor = if (isDark) COLOR_TERTIARY_TEXT_DARK else COLOR_TERTIARY_TEXT_LIGHT

        views.setTextViewText(R.id.tvNoticeTitle, bulletin.title)
        views.setTextViewText(R.id.tvNoticeCourse, bulletin.courseName)
        views.setTextViewText(
            R.id.tvNoticePlatform,
            if (bulletin.platform == LearningPlatform.TRONCLASS) "畅课" else "学习通"
        )
        val timeDisplay = bulletin.publishTimeText
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it.length >= 16) it.substring(5, 16) else it }
            ?: ""
        views.setTextViewText(R.id.tvNoticeTime, timeDisplay)
        views.setTextViewText(R.id.tvNoticeSummary, bulletin.cleanContent.take(180))

        views.setTextColor(R.id.tvNoticeTitle, primaryTextColor)
        views.setTextColor(R.id.tvNoticeCourse, secondaryTextColor)
        views.setTextColor(R.id.tvNoticeTime, tertiaryTextColor)
        views.setTextColor(R.id.tvNoticeSummary, tertiaryTextColor)

        val platformStyle = resolveBadgeStyle(isDark)
        views.setInt(R.id.tvNoticePlatform, "setBackgroundResource", platformStyle.bgResId)
        views.setTextColor(R.id.tvNoticePlatform, platformStyle.textColor)

        val stripColor = if (bulletin.platform == LearningPlatform.TRONCLASS) {
            COLOR_STRIP_TRONCLASS
        } else {
            COLOR_STRIP_CHAOXING
        }
        views.setInt(R.id.viewNoticeColor, "setBackgroundColor", stripColor)

        val fillInIntent = Intent().apply {
            putExtra(TodayScheduleWidgetService.EXTRA_WIDGET_CLICK_TYPE, TodayScheduleWidgetService.CLICK_TYPE_NOTICE)
            putExtra(TodayScheduleWidgetService.EXTRA_BULLETIN_ID, bulletin.unifiedId)
            putExtra(TodayScheduleWidgetService.EXTRA_PLATFORM, bulletin.platform.name)
            putExtra(MainActivity.EXTRA_TAB, 8)
        }
        views.setOnClickFillInIntent(R.id.llNoticeItemRoot, fillInIntent)
        return views
    }
}

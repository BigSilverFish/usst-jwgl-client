package cn.edu.usst.jwgl.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import cn.edu.usst.jwgl.R

class TodayScheduleWidgetService : RemoteViewsService() {

    companion object {
        const val EXTRA_ACTIVE_TAB = "extra_active_tab"
        const val EXTRA_IS_MULTI_FEED = "extra_is_multi_feed"
        const val EXTRA_SHOW_SCHEDULE_TAB = "extra_show_schedule_tab"
        const val EXTRA_WIDGET_CLICK_TYPE = "extra_widget_click_type"
        const val CLICK_TYPE_SCHEDULE = "schedule"
        const val CLICK_TYPE_TODO = "todo"
        const val CLICK_TYPE_NOTICE = "notice"

        const val EXTRA_PLATFORM = "extra_widget_platform"
        const val EXTRA_TODO_ID = "extra_widget_todo_id"
        const val EXTRA_COURSE_ID = "extra_widget_course_id"
        const val EXTRA_CLASS_ID = "extra_widget_class_id"
        const val EXTRA_TITLE = "extra_widget_title"
        const val EXTRA_COURSE_NAME = "extra_widget_course_name"
        const val EXTRA_DETAIL_URL = "extra_widget_detail_url"
        const val EXTRA_BULLETIN_ID = "extra_widget_bulletin_id"
    }

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        val defaultDayOffset = intent.getIntExtra(TodayScheduleWidgetProvider.EXTRA_DAY_OFFSET, 0)
        val defaultActiveTab = intent.getIntExtra(EXTRA_ACTIVE_TAB, WidgetConfig.TAB_SCHEDULE)
        val isMultiFeed = intent.getBooleanExtra(EXTRA_IS_MULTI_FEED, false)
        val showScheduleTab = intent.getBooleanExtra(EXTRA_SHOW_SCHEDULE_TAB, true)
        return TodayScheduleRemoteViewsFactory(
            applicationContext,
            appWidgetId,
            defaultDayOffset,
            defaultActiveTab,
            isMultiFeed,
            showScheduleTab
        )
    }
}

private class TodayScheduleRemoteViewsFactory(
    private val context: Context,
    private val appWidgetId: Int,
    private val defaultDayOffset: Int,
    private val defaultActiveTab: Int,
    private val isMultiFeed: Boolean,
    private val showScheduleTab: Boolean
) : RemoteViewsService.RemoteViewsFactory {

    private val items = mutableListOf<WidgetFeedItemBinder.FeedItem>()
    private var widgetConfig = WidgetConfig()

    override fun onCreate() {
        // Initial setup
    }

    override fun onDataSetChanged() {
        items.clear()
        widgetConfig = WidgetConfigManager.getConfig(context, appWidgetId)
        val currentDayOffset = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            WidgetConfigManager.getDayOffset(context, appWidgetId)
        } else {
            defaultDayOffset
        }
        val currentTab = if (isMultiFeed && appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val savedTab = WidgetConfigManager.getActiveTab(context, appWidgetId, defaultActiveTab)
            if (!showScheduleTab && savedTab == WidgetConfig.TAB_SCHEDULE) {
                WidgetConfig.TAB_TODOS
            } else {
                savedTab
            }
        } else {
            defaultActiveTab
        }

        items.addAll(
            WidgetFeedItemBinder.loadItems(
                context = context,
                activeTab = currentTab,
                dayOffset = currentDayOffset,
                config = widgetConfig
            )
        )
    }

    override fun onDestroy() {
        items.clear()
    }

    override fun getCount(): Int = items.size

    private fun isDarkTheme(): Boolean {
        val isSystemNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return when (widgetConfig.themeMode) {
            WidgetConfig.THEME_DARK -> true
            WidgetConfig.THEME_LIGHT -> false
            WidgetConfig.THEME_TRANSPARENT -> false
            else -> isSystemNight
        }
    }

    override fun getViewAt(position: Int): RemoteViews {
        if (position !in items.indices) {
            return RemoteViews(context.packageName, R.layout.widget_item_course)
        }
        return WidgetFeedItemBinder.bindItemView(
            context = context,
            item = items[position],
            config = widgetConfig,
            isDark = isDarkTheme()
        )
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 3

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}

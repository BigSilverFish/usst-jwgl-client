package cn.edu.usst.jwgl.util

import android.content.Context

object TimetableSettingHelper {
    private const val PREF_NAME = "usst_timetable_pref"
    private const val KEY_DAY_PART_DIVIDERS = "day_part_dividers_enabled"
    private const val KEY_NAV_MODE = "phone_nav_mode" // 0 = 侧栏模式, 1 = 底栏模式 (默认)
    private const val KEY_FOLD_GRADES_INTO_MORE = "fold_grades_into_more"
    private const val KEY_DOUBLE_TAP_DRAWER = "double_tap_timetable_open_drawer"
    private const val KEY_DRAWER_PROFILE_HEADER = "drawer_profile_header_enabled"
    private const val KEY_DEFAULT_START_TAB = "default_start_tab"
    private const val KEY_LAST_ACTIVE_TABLE_ID = "last_active_table_id"
    private const val KEY_LAST_ACTIVE_TABLE_NAME = "last_active_table_name"
    private const val KEY_LAST_ACTIVE_MAX_WEEK = "last_active_max_week"
    private const val KEY_LAST_ACTIVE_START_DATE = "last_active_start_date"
    private const val KEY_HAS_MIGRATED_LEGACY = "has_migrated_legacy_timetables"

    const val NAV_MODE_DRAWER = 0
    const val NAV_MODE_BOTTOM = 1

    const val START_TAB_PROFILE = 0
    const val START_TAB_TIMETABLE = 1
    const val START_TAB_GRADES = 2
    const val START_TAB_MORE = 7
    const val START_TAB_TRONCLASS = 8

    private fun getAccountPrefix(context: Context, studentId: String? = null): String {
        val sid = if (!studentId.isNullOrBlank()) studentId else {
            try {
                cn.edu.usst.jwgl.data.local.AuthPreferences.currentStudentId(context)
            } catch (_: Exception) {
                ""
            }
        }
        return if (sid.isNotBlank()) "${sid}_" else ""
    }

    fun saveLastActiveTableInfo(context: Context, tableId: Int, tableName: String, maxWeek: Int, startDate: String, studentId: String? = null) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        sp.edit()
            .putInt(prefix + KEY_LAST_ACTIVE_TABLE_ID, tableId)
            .putString(prefix + KEY_LAST_ACTIVE_TABLE_NAME, tableName)
            .putInt(prefix + KEY_LAST_ACTIVE_MAX_WEEK, maxWeek)
            .putString(prefix + KEY_LAST_ACTIVE_START_DATE, startDate)
            .apply()
    }

    fun getLastActiveTableId(context: Context, studentId: String? = null): Int {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        if (sp.contains(prefix + KEY_LAST_ACTIVE_TABLE_ID)) {
            return sp.getInt(prefix + KEY_LAST_ACTIVE_TABLE_ID, -1)
        }
        return if (prefix.isEmpty()) sp.getInt(KEY_LAST_ACTIVE_TABLE_ID, -1) else -1
    }

    fun getLastActiveTableName(context: Context, studentId: String? = null): String {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        if (sp.contains(prefix + KEY_LAST_ACTIVE_TABLE_NAME)) {
            return sp.getString(prefix + KEY_LAST_ACTIVE_TABLE_NAME, "") ?: ""
        }
        return if (prefix.isEmpty()) sp.getString(KEY_LAST_ACTIVE_TABLE_NAME, "") ?: "" else ""
    }

    fun getLastActiveMaxWeek(context: Context, studentId: String? = null): Int {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        if (sp.contains(prefix + KEY_LAST_ACTIVE_MAX_WEEK)) {
            return sp.getInt(prefix + KEY_LAST_ACTIVE_MAX_WEEK, 25)
        }
        return if (prefix.isEmpty()) sp.getInt(KEY_LAST_ACTIVE_MAX_WEEK, 25) else 20
    }

    fun getLastActiveStartDate(context: Context, studentId: String? = null): String {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        if (sp.contains(prefix + KEY_LAST_ACTIVE_START_DATE)) {
            return sp.getString(prefix + KEY_LAST_ACTIVE_START_DATE, "") ?: ""
        }
        return if (prefix.isEmpty()) sp.getString(KEY_LAST_ACTIVE_START_DATE, "") ?: "" else ""
    }

    fun hasMigratedLegacyTimetables(context: Context, studentId: String? = null): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        if (sp.contains(prefix + KEY_HAS_MIGRATED_LEGACY)) {
            return sp.getBoolean(prefix + KEY_HAS_MIGRATED_LEGACY, false)
        }
        return if (prefix.isEmpty()) sp.getBoolean(KEY_HAS_MIGRATED_LEGACY, false) else false
    }

    fun setHasMigratedLegacyTimetables(context: Context, migrated: Boolean, studentId: String? = null) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = getAccountPrefix(context, studentId)
        sp.edit().putBoolean(prefix + KEY_HAS_MIGRATED_LEGACY, migrated).apply()
    }

    fun isDrawerProfileHeaderEnabled(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_DRAWER_PROFILE_HEADER, true)
    }

    fun setDrawerProfileHeaderEnabled(context: Context, enabled: Boolean) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_DRAWER_PROFILE_HEADER, enabled).apply()
    }

    fun isDayPartDividersEnabled(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_DAY_PART_DIVIDERS, true)
    }

    fun setDayPartDividersEnabled(context: Context, enabled: Boolean) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_DAY_PART_DIVIDERS, enabled).apply()
    }

    fun getPhoneNavMode(context: Context): Int {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return sp.getInt(KEY_NAV_MODE, NAV_MODE_BOTTOM)
    }

    fun setPhoneNavMode(context: Context, mode: Int) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putInt(KEY_NAV_MODE, mode).apply()
    }

    fun getPhoneNavModeName(mode: Int): String {
        return if (mode == NAV_MODE_BOTTOM) "底栏模式 (底部常驻导航栏)" else "侧栏模式 (左侧抽屉导航)"
    }

    fun isGradesFoldedIntoMoreEnabled(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_FOLD_GRADES_INTO_MORE, false)
    }

    fun setGradesFoldedIntoMoreEnabled(context: Context, enabled: Boolean) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_FOLD_GRADES_INTO_MORE, enabled).apply()
    }

    fun isDoubleTapOpenDrawerEnabled(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_DOUBLE_TAP_DRAWER, true)
    }

    fun setDoubleTapOpenDrawerEnabled(context: Context, enabled: Boolean) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_DOUBLE_TAP_DRAWER, enabled).apply()
    }

    fun getDefaultStartTab(context: Context): Int {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = sp.getInt(KEY_DEFAULT_START_TAB, START_TAB_TIMETABLE)
        return when (raw) {
            START_TAB_PROFILE,
            START_TAB_TIMETABLE,
            START_TAB_GRADES,
            START_TAB_MORE,
            START_TAB_TRONCLASS -> raw
            else -> START_TAB_TIMETABLE
        }
    }

    fun setDefaultStartTab(context: Context, tabCode: Int) {
        val normalized = when (tabCode) {
            START_TAB_PROFILE,
            START_TAB_TIMETABLE,
            START_TAB_GRADES,
            START_TAB_MORE,
            START_TAB_TRONCLASS -> tabCode
            else -> START_TAB_TIMETABLE
        }
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putInt(KEY_DEFAULT_START_TAB, normalized).apply()
    }

    fun resolveEffectiveStartTab(
        savedTabCode: Int,
        isPhoneBottomBarMode: Boolean,
        isGuestMode: Boolean
    ): Int {
        if (isGuestMode) return START_TAB_TIMETABLE
        return when (savedTabCode) {
            START_TAB_PROFILE,
            START_TAB_TIMETABLE,
            START_TAB_GRADES,
            START_TAB_TRONCLASS -> savedTabCode
            START_TAB_MORE -> if (isPhoneBottomBarMode) START_TAB_MORE else START_TAB_TIMETABLE
            else -> START_TAB_TIMETABLE
        }
    }

    fun getStartTabLabel(tabCode: Int): String {
        return when (tabCode) {
            START_TAB_PROFILE -> "个人设置"
            START_TAB_GRADES -> "成绩查询"
            START_TAB_MORE -> "更多功能"
            START_TAB_TRONCLASS -> "课程门户"
            else -> "课程表"
        }
    }
}
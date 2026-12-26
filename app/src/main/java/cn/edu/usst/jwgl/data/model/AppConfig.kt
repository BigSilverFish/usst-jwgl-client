package cn.edu.usst.jwgl.data.model

import com.google.gson.annotations.SerializedName

data class AppConfig(
    @SerializedName("app_version")
    val appVersion: AppVersionInfo = AppVersionInfo(),
    @SerializedName("semester_config")
    val semesterConfig: SemesterRemoteConfig = SemesterRemoteConfig(),
    @SerializedName("semesters")
    val semesters: List<SemesterConfigItem> = emptyList(),
    @SerializedName("adjustments")
    val adjustments: List<ScheduleAdjustment> = emptyList(),
    @SerializedName("announcement")
    val announcement: AnnouncementInfo? = null,
    @SerializedName("sandbox_rules")
    val sandboxRules: SandboxRulesConfig? = null,
    @SerializedName("selection_windows")
    val selectionWindows: List<SelectionWindowConfig>? = emptyList()
)

data class SemesterConfigItem(
    @SerializedName("semester_id")
    val semesterId: String = "",
    @SerializedName("semester_title")
    val semesterTitle: String = "",
    @SerializedName("start_date")
    val startDate: String = "",
    @SerializedName("max_week")
    val maxWeek: Int = 20
)

data class ScheduleAdjustment(
    @SerializedName("id")
    val id: String = "",
    @SerializedName("semester_id")
    val semesterId: String = "",
    @SerializedName("name")
    val name: String = "",
    @SerializedName("type")
    val type: String = "HOLIDAY_OFF", // "HOLIDAY_OFF" or "SWAP_WEEKDAY"
    @SerializedName("dates")
    val dates: List<String> = emptyList(),
    @SerializedName("date_range")
    val dateRange: DateRange? = null,
    @SerializedName("date")
    val date: String? = null,
    @SerializedName("target_weekday")
    val targetWeekday: Int? = null,
    @SerializedName("target_week")
    val targetWeek: Int? = null,
    @SerializedName("remark")
    val remark: String = ""
)

data class DateRange(
    @SerializedName("start")
    val start: String = "",
    @SerializedName("end")
    val end: String = ""
)

data class AppVersionInfo(
    @SerializedName("version_code")
    val versionCode: Int = 1,
    @SerializedName(value = "min_version_code", alternate = ["minVersionCode"])
    val minVersionCode: Int? = null,
    @SerializedName("version_name")
    val versionName: String = "1.0.0",
    @SerializedName("release_date")
    val releaseDate: String = "2026-09-06",
    @SerializedName("release_notes")
    val releaseNotes: String = "",
    @SerializedName("download_url")
    val downloadUrl: String = "",
    @SerializedName("apk_url")
    val apkUrl: String = "",
    @SerializedName("sha256")
    val sha256: String = "",
    @SerializedName("force_update")
    val forceUpdate: Boolean = false
) {
    /**
     * 判断当前版本是否必须强制升级：
     * 1. 已是最新或更高版本 -> 永不强更（防止配置误填 min_version_code > version_code 导致死循环）
     * 2. 配置了有效的 min_version_code (> 0) -> 以 min_version_code 为准（优先生效）
     * 3. 未配置 min_version_code -> 回退兼容旧的 force_update 开关
     */
    fun isForceUpdateRequired(currentVersionCode: Int): Boolean {
        if (versionCode <= currentVersionCode) return false
        val minCode = minVersionCode
        return if (minCode != null && minCode > 0) {
            currentVersionCode < minCode
        } else {
            forceUpdate
        }
    }
    /**
     * Returns direct APK download URL with ghproxy acceleration (recommended for mainland China networks)
     */
    fun getDirectApkUrl(): String {
        if (apkUrl.isNotBlank()) return apkUrl.trim()
        val effectiveTag = resolveReleaseTag(versionName, downloadUrl)
        return "https://gh-proxy.com/https://github.com/BigSilverFish/usst-jwgl-client/releases/download/$effectiveTag/app-release.apk"
    }

    /**
     * Returns official direct GitHub download URL
     */
    fun getGithubDirectApkUrl(): String {
        val effectiveTag = resolveReleaseTag(versionName, downloadUrl)
        return "https://github.com/BigSilverFish/usst-jwgl-client/releases/download/$effectiveTag/app-release.apk"
    }
}

private fun resolveReleaseTag(versionName: String, downloadUrl: String): String {
    val tag = if (versionName.startsWith("v")) versionName else "v$versionName"
    return if (downloadUrl.contains("/releases/tag/")) {
        downloadUrl.substringAfterLast("/releases/tag/").trim()
    } else {
        tag
    }
}

data class SemesterRemoteConfig(
    @SerializedName("current_semester")
    val currentSemester: String = "2026-2027-1",
    @SerializedName("week1_monday")
    val week1Monday: String = "2026-09-07",
    @SerializedName("total_weeks")
    val totalWeeks: Int = 20
)

data class AnnouncementInfo(
    @SerializedName("id")
    val id: Long = 0,
    @SerializedName("title")
    val title: String = "",
    @SerializedName("content")
    val content: String = "",
    @SerializedName("show_dialog")
    val showDialog: Boolean = false
)

data class SandboxRulesConfig(
    @SerializedName("schema_version")
    val schemaVersion: Int? = null,
    @SerializedName("target_semester")
    val targetSemester: TargetSemesterRuleConfig? = null,
    @SerializedName("credit_limit")
    val creditLimit: CreditLimitConfig? = null,
    @SerializedName("campus_choices")
    val campusChoices: List<String>? = null,
    @SerializedName("category_rules")
    val categoryRules: CategoryRulesConfig? = null,
    @SerializedName("public_term_overrides")
    val publicTermOverrides: PublicTermOverridesConfig? = null,
    @SerializedName("english_tracks")
    val englishTracks: EnglishTracksConfig? = null,
    @SerializedName("drop_only_daily_window")
    val dropOnlyDailyWindow: DropOnlyDailyWindowConfig? = null,
    @SerializedName("selection_windows")
    val selectionWindows: List<SelectionWindowConfig>? = null
) {
    companion object {
        fun empty(): SandboxRulesConfig = SandboxRulesConfig()
    }
}

data class DropOnlyDailyWindowConfig(
    @SerializedName("enabled")
    val enabled: Boolean? = null,
    @SerializedName("start_time")
    val startTime: String? = null,
    @SerializedName("end_time")
    val endTime: String? = null,
    @SerializedName("note")
    val note: String? = null
)

data class TargetSemesterRuleConfig(
    @SerializedName("current_semester_max_week")
    val currentSemesterMaxWeek: Int? = null,
    @SerializedName("allow_manual_switch")
    val allowManualSwitch: Boolean? = null
)

data class CreditLimitConfig(
    @SerializedName("default_max_credits")
    val defaultMaxCredits: Double? = null,
    @SerializedName("special_major_rules")
    val specialMajorRules: List<SpecialMajorCreditRule>? = null
)

data class SpecialMajorCreditRule(
    @SerializedName("major_codes")
    val majorCodes: List<String>? = null,
    @SerializedName("major_names")
    val majorNames: List<String>? = null,
    @SerializedName("max_credits")
    val maxCredits: Double? = null,
    @SerializedName("note")
    val note: String? = null
)

data class GeneralSubModulePreset(
    @SerializedName("label")
    val label: String = "",
    @SerializedName("filter")
    val filter: String? = null
)

data class MergedGeneralModuleAlias(
    @SerializedName("target_leaf_keyword")
    val targetLeafKeyword: String = "",
    @SerializedName("parent_keywords")
    val parentKeywords: List<String> = emptyList(),
    @SerializedName("source_modules")
    val sourceModules: List<String> = emptyList(),
    @SerializedName("min_grade")
    val minGrade: Int = 0
)

data class SpecialInProgressCourseMapping(
    @SerializedName("course_codes")
    val courseCodes: List<String> = emptyList(),
    @SerializedName("name_keywords")
    val nameKeywords: List<String> = emptyList(),
    @SerializedName("target_affiliation")
    val targetAffiliation: String = "",
    @SerializedName("default_credits")
    val defaultCredits: Double = 0.0
)

data class CategoryRulesConfig(
    @SerializedName("retake_class_keywords")
    val retakeClassKeywords: List<String>? = null,
    @SerializedName("retake_course_name_keywords")
    val retakeCourseNameKeywords: List<String>? = null,
    @SerializedName("pe_visible_max_study_term")
    val peVisibleMaxStudyTerm: Int? = null,
    @SerializedName("pe_code_prefixes")
    val peCodePrefixes: List<String>? = null,
    @SerializedName("pe_college_keywords")
    val peCollegeKeywords: List<String>? = null,
    @SerializedName("pe_name_keywords")
    val peNameKeywords: List<String>? = null,
    @SerializedName("general_code_prefixes")
    val generalCodePrefixes: List<String>? = null,
    @SerializedName("general_college_keywords")
    val generalCollegeKeywords: List<String>? = null,
    @SerializedName("general_name_keywords")
    val generalNameKeywords: List<String>? = null,
    @SerializedName("major_plan_keywords")
    val majorPlanKeywords: List<String>? = null,
    @SerializedName("general_plan_keywords")
    val generalPlanKeywords: List<String>? = null,
    @SerializedName("general_submodule_presets")
    val generalSubmodulePresets: List<GeneralSubModulePreset>? = null,
    @SerializedName("non_selectable_keywords")
    val nonSelectableKeywords: List<String>? = null,
    @SerializedName("general_submodule_short_labels")
    val generalSubmoduleShortLabels: Map<String, String>? = null,
    @SerializedName("merged_general_module_aliases")
    val mergedGeneralModuleAliases: List<MergedGeneralModuleAlias>? = null,
    @SerializedName("special_in_progress_course_mappings")
    val specialInProgressCourseMappings: List<SpecialInProgressCourseMapping>? = null
)

data class PublicTermOverridesConfig(
    @SerializedName("override_plan_term")
    val overridePlanTerm: Boolean? = null,
    @SerializedName("rules")
    val rules: List<PublicTermRule>? = null
)

data class PublicTermRule(
    @SerializedName("courses")
    val courses: List<String> = emptyList(),
    @SerializedName("min_study_term")
    val minStudyTerm: Int = 1,
    @SerializedName("note")
    val note: String = ""
)

data class EnglishTracksConfig(
    @SerializedName("override_plan_term")
    val overridePlanTerm: Boolean? = null,
    @SerializedName("by_category")
    val byCategory: Map<String, Map<String, List<String>>>? = null
)

data class SelectionWindowConfig(
    @SerializedName("semester_id")
    val semesterId: String = "",
    @SerializedName("round_name")
    val roundName: String = "",
    @SerializedName("start_time")
    val startTime: String = "",
    @SerializedName("end_time")
    val endTime: String = "",
    @SerializedName("grade_start_times")
    val gradeStartTimes: Map<String, String> = emptyMap()
)

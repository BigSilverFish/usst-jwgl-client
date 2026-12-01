package cn.edu.usst.jwgl.data.remote

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import cn.edu.usst.jwgl.data.model.AppConfig
import cn.edu.usst.jwgl.data.model.AppVersionInfo
import cn.edu.usst.jwgl.data.model.DevpackConfig
import cn.edu.usst.jwgl.data.model.DevpackVersionInfo
import cn.edu.usst.jwgl.data.model.SemesterRemoteConfig
import cn.edu.usst.jwgl.devapi.DevApiConstants
import cn.edu.usst.jwgl.util.SemesterHelper
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Calendar
import java.util.concurrent.TimeUnit

object RemoteConfigManager {
    private const val TAG = "RemoteConfigManager"
    private const val PREF_NAME = "usst_remote_config"
    private const val KEY_CACHED_JSON = "cached_config_json"
    private const val KEY_CACHED_DEVPACK_JSON = "cached_devpack_config_json"
    private const val KEY_LAST_SYNC_TIME = "last_sync_time"
    private const val KEY_LAST_DAILY_SYNC_DATE = "last_daily_sync_date"

    // Primary & backup config URLs (hosted on BigSilverFish/usst-jwgl-client GitHub repository)
    private val CONFIG_URLS = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/app_config.json",
        "https://ghproxy.net/https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/app_config.json",
        "https://fastly.jsdelivr.net/gh/BigSilverFish/usst-jwgl-client@main/app_config.json",
        "https://cdn.jsdelivr.net/gh/BigSilverFish/usst-jwgl-client@main/app_config.json",
        "https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/app_config.json"
    )

    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private var cachedConfig: AppConfig = AppConfig()
    private var cachedDevpackConfig: DevpackConfig = DevpackConfig()
    private var isInitialized = false

    fun init(context: Context) {
        if (isInitialized) return
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = prefs.getString(KEY_CACHED_JSON, null)
        if (!json.isNullOrEmpty()) {
            try {
                cachedConfig = gson.fromJson(json, AppConfig::class.java)
                Log.d(TAG, "Loaded config from local cache: week1Monday=${cachedConfig.semesterConfig.week1Monday}, latestVersion=${cachedConfig.appVersion.versionName}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse cached config, using default", e)
                cachedConfig = AppConfig()
            }
        } else {
            cachedConfig = AppConfig()
        }
        val devpackJson = prefs.getString(KEY_CACHED_DEVPACK_JSON, null)
        if (!devpackJson.isNullOrEmpty()) {
            try {
                cachedDevpackConfig = gson.fromJson(devpackJson, DevpackConfig::class.java) ?: DevpackConfig()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse cached devpack config, using default", e)
                cachedDevpackConfig = DevpackConfig()
            }
        } else {
            cachedDevpackConfig = DevpackConfig()
        }
        isInitialized = true
    }

    suspend fun fetchConfig(context: Context): Result<AppConfig> = withContext(Dispatchers.IO) {
        init(context)
        val fetchResult = fetchFromMirrors(CONFIG_URLS) { bodyStr ->
            val newConfig = gson.fromJson(bodyStr, AppConfig::class.java)
            if (newConfig != null && newConfig.semesters.isNotEmpty()) {
                cachedConfig = newConfig
                saveToCache(context, bodyStr)
                newConfig
            } else {
                null
            }
        }
        fetchResult ?: Result.success(cachedConfig)
    }

    suspend fun fetchDevpackConfig(
        context: Context,
        configUrls: List<String>
    ): Result<DevpackConfig> = withContext(Dispatchers.IO) {
        init(context)
        if (configUrls.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("当前扩展包未声明更新配置地址"))
        }
        val fetchResult = fetchFromMirrors(configUrls) { bodyStr ->
            val newConfig = gson.fromJson(bodyStr, DevpackConfig::class.java)
            if (newConfig != null &&
                newConfig.devpackVersion.versionCode > 0 &&
                newConfig.devpackVersion.versionName.isNotBlank()
            ) {
                cachedDevpackConfig = newConfig
                saveDevpackToCache(context, bodyStr)
                newConfig
            } else {
                null
            }
        }
        fetchResult ?: Result.failure(IllegalStateException("无法获取有效的扩展包更新配置"))
    }

    private fun <T> fetchFromMirrors(
        urls: List<String>,
        parseAndCache: (String) -> T?
    ): Result<T>? {
        var lastError: Exception? = null
        val timestamp = System.currentTimeMillis()

        for (baseUrl in urls) {
            val urlWithNoCache = if (baseUrl.contains("?")) "$baseUrl&_t=$timestamp" else "$baseUrl?_t=$timestamp"
            try {
                val request = Request.Builder()
                    .url(urlWithNoCache)
                    .header("User-Agent", "USST-JWGL-Android")
                    .header("Cache-Control", "no-cache, no-store, must-revalidate")
                    .header("Pragma", "no-cache")
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val bodyStr = response.body?.string()
                        if (!bodyStr.isNullOrEmpty()) {
                            try {
                                val parsed = parseAndCache(bodyStr)
                                if (parsed != null) {
                                    Log.d(TAG, "Successfully fetched and cached remote config from $baseUrl")
                                    return Result.success(parsed)
                                }
                            } catch (parseEx: Exception) {
                                Log.e(TAG, "JSON Syntax error in remote config from $baseUrl: ${parseEx.message}", parseEx)
                                lastError = parseEx
                            }
                        }
                    } else {
                        Log.w(TAG, "HTTP ${response.code} from $baseUrl")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch remote config from $baseUrl: ${e.message}")
                lastError = e
            }
        }
        if (lastError != null) {
            Log.e(TAG, "All remote config sources failed. Last error: ${lastError.message}")
            return Result.failure(lastError)
        }
        return null
    }

    private fun saveToCache(context: Context, json: String) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CACHED_JSON, json)
            .putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis())
            .apply()
    }

    private fun saveDevpackToCache(context: Context, json: String) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CACHED_DEVPACK_JSON, json)
            .apply()
    }

    fun getConfig(): AppConfig = cachedConfig

    fun getSemesterConfig(): SemesterRemoteConfig = cachedConfig.semesterConfig

    fun getLatestVersion(): AppVersionInfo = cachedConfig.appVersion

    fun isUpdateAvailable(currentVersionCode: Int): Boolean {
        return cachedConfig.appVersion.versionCode > currentVersionCode
    }

    fun getLatestDevpackVersion(): DevpackVersionInfo = cachedDevpackConfig.devpackVersion

    fun isDevpackCompatible(
        versionInfo: DevpackVersionInfo = cachedDevpackConfig.devpackVersion,
        hostVersionCode: Int,
        hostApiVersion: Int = DevApiConstants.DEV_API_VERSION
    ): Boolean {
        if (versionInfo.versionCode <= 0 || versionInfo.versionName.isBlank()) return false
        if (versionInfo.devApiVersion != hostApiVersion) return false
        if (versionInfo.minHostVersionCode > 0 && hostVersionCode < versionInfo.minHostVersionCode) return false
        return true
    }

    fun isDevpackUpdateAvailable(
        installedVersionCode: Long,
        hostVersionCode: Int,
        isInstalled: Boolean = true,
        hostApiVersion: Int = DevApiConstants.DEV_API_VERSION
    ): Boolean {
        if (!isInstalled) return false
        val latest = cachedDevpackConfig.devpackVersion
        if (!isDevpackCompatible(latest, hostVersionCode, hostApiVersion)) return false
        return latest.versionCode.toLong() > installedVersionCode
    }

    fun getCurrentWeek(cal: Calendar = SemesterHelper.getToday()): Int {
        val semConfig = cachedConfig.semesterConfig
        return SemesterHelper.calculateCurrentWeek(
            week1MondayStr = semConfig.week1Monday,
            totalWeeks = semConfig.totalWeeks,
            now = cal
        )
    }

    fun getLastSyncTime(context: Context): Long {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_SYNC_TIME, 0L)
    }

    /**
     * Checks whether today's first-launch sync has already been performed.
     * Returns true if today has NOT performed the sync yet.
     */
    fun shouldPerformDailySync(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val lastDate = prefs.getString(KEY_LAST_DAILY_SYNC_DATE, null)
        val today = getTodayDateString()
        return lastDate != today
    }

    /**
     * Marks today's daily sync as completed.
     */
    fun markDailySyncCompleted(context: Context) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_LAST_DAILY_SYNC_DATE, getTodayDateString())
            .apply()
    }

    /**
     * Returns the date string of the last daily sync (e.g. "2026-09-10"), or null if never synced.
     */
    fun getLastDailySyncDate(context: Context): String? {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LAST_DAILY_SYNC_DATE, null)
    }

    fun getTodayDateString(): String {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
        return sdf.format(java.util.Date())
    }

    /**
     * Returns schedule adjustments active for the specified date string (YYYY-MM-DD)
     */
    fun getAdjustmentsForDate(dateStr: String): List<cn.edu.usst.jwgl.data.model.ScheduleAdjustment> {
        if (dateStr.isBlank()) return emptyList()
        return cachedConfig.adjustments.filter { adj ->
            when (adj.type) {
                "HOLIDAY_OFF" -> {
                    adj.dates.contains(dateStr) ||
                    (adj.dateRange != null && dateStr >= adj.dateRange.start && dateStr <= adj.dateRange.end)
                }
                "SWAP_WEEKDAY" -> {
                    adj.date == dateStr
                }
                else -> false
            }
        }
    }

    fun getAdjustments(): List<cn.edu.usst.jwgl.data.model.ScheduleAdjustment> = cachedConfig.adjustments

    fun getSemesters(): List<cn.edu.usst.jwgl.data.model.SemesterConfigItem> = cachedConfig.semesters

    /**
     * Resolves the accurate startDate for a given TimetableData using cached remote semesters,
     * falling back to academic-year estimation so past semesters never inherit current semester's startDate.
     */
    fun resolveStartDateForTimetable(data: cn.edu.usst.jwgl.data.model.TimetableData): String {
        val acadYear = (data.academicYear as String?)?.trim() ?: ""
        val sem = (data.semester as String?)?.trim() ?: ""
        val semTitle = (data.semesterTitle as String?)?.trim() ?: ""
        val startYearStr = acadYear.split("-").firstOrNull()?.trim()

        val matched = cachedConfig.semesters.find { item ->
            val semId = item.semesterId.trim()
            val itemTitle = item.semesterTitle.trim()
            (semTitle.isNotBlank() && itemTitle.isNotBlank() && (semTitle == itemTitle || semTitle.contains(itemTitle) || itemTitle.contains(semTitle))) ||
                (acadYear.isNotBlank() && sem.isNotBlank() && semId == "$acadYear-$sem") ||
                (startYearStr != null && sem.isNotBlank() && semId.startsWith("$startYearStr-") && semId.endsWith("-$sem"))
        }
        if (matched != null && matched.startDate.isNotBlank()) {
            return matched.startDate
        }

        val startYear = startYearStr?.toIntOrNull()
        if (startYear != null) {
            return if (sem == "2") "${startYear + 1}-03-01" else "$startYear-09-07"
        }

        return cachedConfig.semesterConfig.week1Monday.ifBlank { "2026-09-07" }
    }

    /**
     * Calibrates all local tables' startDate and maxWeek according to remote semesters list
     * Returns true if any table was updated
     */
    fun calibrateTablesAndSync(
        context: Context,
        config: AppConfig,
        targetDb: cn.edu.usst.jwgl.data.wakeup.AppDatabase = cn.edu.usst.jwgl.data.wakeup.AppDatabase.getDatabase(context)
    ): Boolean {
        var anyChanged = false
        val localTables = targetDb.tableDao.getAllTables()

        for (remoteSem in config.semesters) {
            val semId = remoteSem.semesterId.trim()
            val semTitle = remoteSem.semesterTitle.trim()
            val parts = semId.split("-")
            val acadYear = if (parts.size >= 2) "${parts[0]}-${parts[1]}" else parts.getOrNull(0) ?: ""
            val semNum = if (parts.size >= 3) parts[2] else ""

            for (table in localTables) {
                val matches = (semId.isNotBlank() && table.tableName.contains(semId)) ||
                              (semTitle.isNotBlank() && table.tableName.contains(semTitle)) ||
                              (acadYear.isNotBlank() && semNum.isNotBlank() && table.tableName.contains(acadYear) && table.tableName.contains("第${semNum}学期"))

                if (matches) {
                    var tableChanged = false
                    if (remoteSem.startDate.isNotBlank() && table.startDate != remoteSem.startDate) {
                        Log.i(TAG, "Calibrating ${table.tableName} startDate from ${table.startDate} to ${remoteSem.startDate}")
                        table.startDate = remoteSem.startDate
                        tableChanged = true
                    }
                    if (remoteSem.maxWeek > 0 && table.maxWeek != remoteSem.maxWeek) {
                        Log.i(TAG, "Calibrating ${table.tableName} maxWeek from ${table.maxWeek} to ${remoteSem.maxWeek}")
                        table.maxWeek = remoteSem.maxWeek
                        tableChanged = true
                    }
                    if (tableChanged) {
                        targetDb.tableDao.updateTable(table)
                        anyChanged = true
                    }
                }
            }
        }
        return anyChanged
    }

    /**
     * For manual or debug override of config
     */
    fun updateConfigManually(context: Context, newConfig: AppConfig) {
        cachedConfig = newConfig
        saveToCache(context, gson.toJson(newConfig))
    }
}

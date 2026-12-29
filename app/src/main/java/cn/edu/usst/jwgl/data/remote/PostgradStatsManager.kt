package cn.edu.usst.jwgl.data.remote

import android.content.Context
import android.util.Log
import cn.edu.usst.jwgl.data.model.PostgradExemptStats
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 历届推免（保研率）统计数据管理器：
 * 1. 启动/首开时同步读取 APK 内置基线 assets/postgrad_exempt_stats.json（源自仓库根目录）
 * 2. 支持从 GitHub 多镜像云端静默热更新（带 24h 节流与 data_version 防倒挂保护）
 */
object PostgradStatsManager {
    private const val TAG = "PostgradStatsManager"
    private const val ASSET_FILE_NAME = "postgrad_exempt_stats.json"
    private const val PREF_NAME = "usst_postgrad_stats_remote"
    private const val KEY_REMOTE_JSON = "remote_stats_json"
    private const val KEY_LAST_SYNC_TIME = "last_sync_time"
    private const val SYNC_INTERVAL_MS = 24L * 60 * 60 * 1000

    private val STATS_URLS = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/postgrad_exempt_stats.json",
        "https://ghproxy.net/https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/postgrad_exempt_stats.json",
        "https://fastly.jsdelivr.net/gh/BigSilverFish/usst-jwgl-client@main/postgrad_exempt_stats.json",
        "https://cdn.jsdelivr.net/gh/BigSilverFish/usst-jwgl-client@main/postgrad_exempt_stats.json",
        "https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/postgrad_exempt_stats.json"
    )

    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var baselineStats: PostgradExemptStats = PostgradExemptStats.empty()

    @Volatile
    private var effectiveStats: PostgradExemptStats = PostgradExemptStats.empty()

    @Volatile
    private var isInitialized = false

    fun init(context: Context) {
        if (isInitialized) return
        val appCtx = context.applicationContext
        val baseJson = try {
            appCtx.assets.open(ASSET_FILE_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read bundled $ASSET_FILE_NAME from assets", e)
            ""
        }

        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val cachedRemoteJson = prefs.getString(KEY_REMOTE_JSON, null)

        synchronized(this) {
            if (isInitialized) return
            val base = parse(baseJson) ?: PostgradExemptStats.empty()
            val remote = parse(cachedRemoteJson)
            baselineStats = base
            effectiveStats = pickEffective(base, remote)
            isInitialized = true
        }
    }

    fun parse(json: String?): PostgradExemptStats? {
        if (json.isNullOrBlank()) return null
        return try {
            gson.fromJson(json.trim().removePrefix("\uFEFF"), PostgradExemptStats::class.java)
                ?.takeIf { it.majors.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse postgrad stats JSON: ${e.message}")
            null
        }
    }

    /**
     * 版本防倒挂：仅当云端数据非空且 dataVersion 严格大于 APK 内置基线版本时才采用云端版本。
     */
    fun pickEffective(
        baseline: PostgradExemptStats,
        remote: PostgradExemptStats?
    ): PostgradExemptStats {
        if (remote == null || remote.majors.isEmpty()) return baseline
        return if (remote.dataVersion > baseline.dataVersion) remote else baseline
    }

    fun getStats(context: Context? = null): PostgradExemptStats {
        if (!isInitialized && context != null) {
            init(context)
        }
        return effectiveStats
    }

    /**
     * 若距上次同步超过 24 小时（或 force=true），则静默拉取云端版本。
     * @return 是否实际更新了内存中的有效数据版本
     */
    suspend fun fetchStatsIfStale(
        context: Context,
        force: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        init(appCtx)

        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val lastSync = prefs.getLong(KEY_LAST_SYNC_TIME, 0L)
        if (!force && lastSync > 0L && (System.currentTimeMillis() - lastSync) in 0 until SYNC_INTERVAL_MS) {
            return@withContext false
        }

        val timestamp = System.currentTimeMillis()
        for (baseUrl in STATS_URLS) {
            val noCacheUrl = if (baseUrl.contains("?")) "$baseUrl&_t=$timestamp" else "$baseUrl?_t=$timestamp"
            try {
                val request = Request.Builder()
                    .url(noCacheUrl)
                    .header("User-Agent", "USST-JWGL-Android")
                    .header("Cache-Control", "no-cache, no-store, must-revalidate")
                    .header("Pragma", "no-cache")
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val bodyStr = response.body?.string()?.trim().orEmpty()
                        val parsed = parse(bodyStr)
                        if (parsed != null) {
                            prefs.edit()
                                .putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis())
                                .apply()
                            val prevVersion = effectiveStats.dataVersion
                            val chosen = pickEffective(baselineStats, parsed)
                            if (parsed.dataVersion > baselineStats.dataVersion) {
                                prefs.edit().putString(KEY_REMOTE_JSON, bodyStr).apply()
                            }
                            effectiveStats = chosen
                            val updated = chosen.dataVersion > prevVersion
                            Log.i(TAG, "Synced postgrad stats v${parsed.dataVersion} from $baseUrl (updated=$updated)")
                            return@withContext updated
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch postgrad stats from $baseUrl: ${e.message}")
            }
        }
        false
    }
}

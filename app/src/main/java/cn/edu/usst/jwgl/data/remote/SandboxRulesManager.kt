package cn.edu.usst.jwgl.data.remote

import android.content.Context
import android.util.Log
import cn.edu.usst.jwgl.data.local.GsonSafeNormalizer
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 选课沙盘规则配置管理器：
 * 1. 启动时同步读取 APK 内置基线 assets/sandbox_rules.json（源自仓库根目录 sandbox_rules.json）
 * 2. 支持从云端独立文件 sandbox_rules.json 按字段局部热覆盖（仅覆盖云端显式下发的非空字段，其余继承基线）
 */
object SandboxRulesManager {
    private const val TAG = "SandboxRulesManager"
    private const val ASSET_FILE_NAME = "sandbox_rules.json"
    private const val PREF_NAME = "usst_sandbox_rules_remote"
    private const val KEY_REMOTE_JSON = "remote_rules_json"
    private const val KEY_LAST_SYNC_TIME = "last_sync_time"

    private val RULE_URLS = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/sandbox_rules.json",
        "https://ghproxy.net/https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/sandbox_rules.json",
        "https://fastly.jsdelivr.net/gh/BigSilverFish/usst-jwgl-client@main/sandbox_rules.json",
        "https://cdn.jsdelivr.net/gh/BigSilverFish/usst-jwgl-client@main/sandbox_rules.json",
        "https://raw.githubusercontent.com/BigSilverFish/usst-jwgl-client/main/sandbox_rules.json"
    )

    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var baselineRules: SandboxRulesConfig = SandboxRulesConfig.empty()

    @Volatile
    private var effectiveRules: SandboxRulesConfig = SandboxRulesConfig.empty()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var remoteOverrideActive = false

    fun isRemoteOverrideActive(): Boolean = remoteOverrideActive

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
            baselineRules = parseAndMerge(baseJson, null)
            effectiveRules = parseAndMerge(baseJson, cachedRemoteJson)
            remoteOverrideActive = !cachedRemoteJson.isNullOrBlank()
            isInitialized = true
        }
    }

    /**
     * 纯 Kotlin 解析与字段级覆盖合并：
     * - baseJson 提供完整基线（来自 assets/sandbox_rules.json 或单元测试读取根目录文件）
     * - overrideJson 可为完整 JSON 或仅包含局部字段的云端覆盖 JSON
     */
    fun parseAndMerge(baseJson: String?, overrideJson: String?): SandboxRulesConfig {
        val parsedBase = if (!baseJson.isNullOrBlank()) {
            try {
                gson.fromJson(baseJson.trim().removePrefix("\uFEFF"), SandboxRulesConfig::class.java)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse base sandbox rules JSON: ${e.message}")
                null
            }
        } else {
            null
        }
        val safeBase = GsonSafeNormalizer.normalizeSandboxRules(parsedBase, SandboxRulesConfig.empty())

        if (overrideJson.isNullOrBlank()) return safeBase

        val parsedOverride = try {
            gson.fromJson(overrideJson.trim().removePrefix("\uFEFF"), SandboxRulesConfig::class.java)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse override sandbox rules JSON: ${e.message}")
            null
        }
        return GsonSafeNormalizer.normalizeSandboxRules(parsedOverride, safeBase)
    }

    suspend fun fetchRules(context: Context): Result<SandboxRulesConfig> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        init(appCtx)

        val timestamp = System.currentTimeMillis()
        var lastError: Exception? = null
        for (baseUrl in RULE_URLS) {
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
                        if (bodyStr.startsWith("{")) {
                            val parsed = gson.fromJson(bodyStr, SandboxRulesConfig::class.java)
                            if (parsed != null) {
                                val merged = GsonSafeNormalizer.normalizeSandboxRules(parsed, baselineRules)
                                appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                                    .putString(KEY_REMOTE_JSON, bodyStr)
                                    .putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis())
                                    .apply()
                                effectiveRules = merged
                                remoteOverrideActive = true
                                Log.i(TAG, "Synced sandbox_rules.json from $baseUrl")
                                return@withContext Result.success(merged)
                            }
                        }
                    } else {
                        Log.d(TAG, "HTTP ${response.code} from $baseUrl")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch sandbox_rules.json from $baseUrl: ${e.message}")
                lastError = e
            }
        }
        if (lastError != null) {
            Log.w(TAG, "Using cached/bundled sandbox rules (${lastError.message})")
        }
        Result.success(effectiveRules)
    }

    fun getRules(context: Context? = null): SandboxRulesConfig {
        if (!isInitialized && context != null) {
            init(context)
        }
        return effectiveRules
    }
}

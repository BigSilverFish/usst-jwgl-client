package cn.edu.usst.livemedia.asr

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import cn.edu.usst.livemedia.model.AsrMode
import cn.edu.usst.livemedia.model.AsrSettings
import cn.edu.usst.livemedia.model.LlmProfile
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.OverlayStyle
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class LlmPreset(
    val id: String,
    val label: String,
    val endpoint: String,
    val model: String
)

data class AsrPreset(
    val id: String,
    val label: String,
    val mode: AsrMode,
    val endpoint: String,
    val model: String,
    val language: String = "zh-CN"
)

class AsrSettingsStore(context: Context) {
    companion object {
        private const val PREF_NAME = "usst_live_media_asr_prefs"
        private const val KEY_MODE = "asr_mode"
        private const val KEY_PRESET = "asr_preset"
        private const val KEY_ENDPOINT = "asr_endpoint"
        private const val KEY_MODEL = "asr_model"
        private const val KEY_API_KEY = "asr_api_key"
        private const val KEY_LANG = "asr_language"
        private const val KEY_CONCURRENCY = "asr_concurrency"
        private const val KEY_OVERLAY_VISIBLE = "overlay_visible"
        private const val KEY_OVERLAY_FONT_SP = "overlay_font_sp"
        private const val KEY_OVERLAY_BG_ALPHA = "overlay_bg_alpha"
        private const val KEY_WATERMARK_REMOVAL = "watermark_removal"
        private const val KEY_AUTO_NATIVE_PLAYER = "auto_native_player"
        private const val KEY_HOTWORDS = "asr_hotwords"
        private const val KEY_LLM_PRESET = "llm_preset"
        private const val KEY_LLM_ENDPOINT = "llm_endpoint"
        private const val KEY_LLM_MODEL = "llm_model"
        private const val KEY_LLM_API_KEY = "llm_api_key"
        private const val KEY_LLM_EXTRA_PROMPT = "llm_extra_prompt"
        private const val KEY_LLM_PROFILES_JSON = "llm_profiles_json"
        private const val KEY_LLM_ACTIVE_PROFILE_ID = "llm_active_profile_id"

        @Volatile
        private var cachedPrefs: SharedPreferences? = null

        @Suppress("DEPRECATION")
        private fun getSharedPrefs(context: Context): SharedPreferences {
            cachedPrefs?.let { return it }
            return synchronized(this) {
                cachedPrefs?.let { return it }
                val appCtx = context.applicationContext
                val created = try {
                    val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                    EncryptedSharedPreferences.create(
                        PREF_NAME,
                        masterKey,
                        appCtx,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                    )
                } catch (_: Throwable) {
                    appCtx.getSharedPreferences("${PREF_NAME}_plain", Context.MODE_PRIVATE)
                }
                cachedPrefs = created
                created
            }
        }

        val PRESETS = listOf(
            AsrPreset(
                id = "lan-vllm-qwen3-1.7b",
                label = "电脑局域网 vLLM · Qwen3-ASR-1.7B (http://192.168.x.x:8000)",
                mode = AsrMode.OPENAI_COMPATIBLE,
                endpoint = "http://192.168.1.100:8000/v1/audio/transcriptions",
                model = "Qwen/Qwen3-ASR-1.7B"
            ),
            AsrPreset(
                id = "adb-vllm-qwen3-1.7b",
                label = "USB 调试本机 vLLM · Qwen3-ASR-1.7B (127.0.0.1:8000)",
                mode = AsrMode.OPENAI_COMPATIBLE,
                endpoint = "http://127.0.0.1:8000/v1/audio/transcriptions",
                model = "Qwen/Qwen3-ASR-1.7B"
            ),
            AsrPreset(
                id = "dashscope-qwen-cn",
                label = "阿里云百炼实时流式 (国内 · qwen3-asr-flash-realtime)",
                mode = AsrMode.DASHSCOPE_REALTIME,
                endpoint = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen3-asr-flash-realtime",
                model = "qwen3-asr-flash-realtime"
            ),
            AsrPreset(
                id = "dashscope-qwen-intl",
                label = "阿里云百炼实时流式 (国际站 · qwen3-asr-flash-realtime)",
                mode = AsrMode.DASHSCOPE_REALTIME,
                endpoint = "wss://dashscope-intl.aliyuncs.com/api-ws/v1/realtime?model=qwen3-asr-flash-realtime",
                model = "qwen3-asr-flash-realtime"
            ),
            AsrPreset(
                id = "siliconflow",
                label = "硅基流动 SiliconFlow · SenseVoiceSmall",
                mode = AsrMode.OPENAI_COMPATIBLE,
                endpoint = "https://api.siliconflow.cn/v1/audio/transcriptions",
                model = "FunAudioLLM/SenseVoiceSmall"
            ),
            AsrPreset(
                id = "groq",
                label = "Groq Whisper Large v3 Turbo",
                mode = AsrMode.OPENAI_COMPATIBLE,
                endpoint = "https://api.groq.com/openai/v1/audio/transcriptions",
                model = "whisper-large-v3-turbo"
            ),
            AsrPreset(
                id = "openai",
                label = "OpenAI Audio Transcriptions",
                mode = AsrMode.OPENAI_COMPATIBLE,
                endpoint = "https://api.openai.com/v1/audio/transcriptions",
                model = "gpt-4o-mini-transcribe"
            )
        )

        val LLM_PRESETS = listOf(
            LlmPreset(
                id = "usst-ai-webui",
                label = "上理免费大模型平台 (ai.usst.edu.cn · 1M 上下文)",
                endpoint = "https://ai.usst.edu.cn/api/chat/completions",
                model = "DeepSeek-V4-Pro"
            ),
            LlmPreset(
                id = "usst-aiapi",
                label = "上理开发者 API 网关 (aiapi.usst.edu.cn · 100万额度)",
                endpoint = "https://aiapi.usst.edu.cn/v1/chat/completions",
                model = "DeepSeek-V4-Pro"
            ),
            LlmPreset(
                id = "deepseek",
                label = "DeepSeek 官方 API (api.deepseek.com)",
                endpoint = "https://api.deepseek.com/v1/chat/completions",
                model = "deepseek-chat"
            ),
            LlmPreset(
                id = "custom-relay",
                label = "中转站 / 自定义 OpenAI 兼容渠道",
                endpoint = "https://",
                model = "gpt-4o"
            ),
            LlmPreset(
                id = "dashscope-qwen",
                label = "阿里云百炼 Qwen-Plus (OpenAI 兼容)",
                endpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                model = "qwen-plus"
            ),
            LlmPreset(
                id = "siliconflow-qwen",
                label = "硅基流动 SiliconFlow · Qwen2.5-7B",
                endpoint = "https://api.siliconflow.cn/v1/chat/completions",
                model = "Qwen/Qwen2.5-7B-Instruct"
            ),
            LlmPreset(
                id = "openai",
                label = "OpenAI GPT-4o mini",
                endpoint = "https://api.openai.com/v1/chat/completions",
                model = "gpt-4o-mini"
            ),
            LlmPreset(
                id = "local-ollama",
                label = "本机 Ollama (127.0.0.1:11434 · 离线免费)",
                endpoint = "http://127.0.0.1:11434/v1/chat/completions",
                model = "qwen2.5:7b"
            ),
            LlmPreset(
                id = "local-vllm",
                label = "本机/USB 调试 OpenAI 服务 (127.0.0.1:8001)",
                endpoint = "http://127.0.0.1:8001/v1/chat/completions",
                model = "Qwen/Qwen2.5-7B-Instruct"
            )
        )

        fun defaultProfileName(presetId: String, endpoint: String): String {
            val ep = endpoint.trim().lowercase(Locale.ROOT)
            return when {
                presetId == "usst-ai-webui" || ep.contains("ai.usst.edu.cn") -> "上理免费渠道"
                presetId == "usst-aiapi" || ep.contains("aiapi.usst.edu.cn") -> "上理 API 网关"
                presetId == "deepseek" || ep.contains("api.deepseek.com") -> "DeepSeek 官方"
                presetId == "dashscope-qwen" || ep.contains("dashscope.aliyuncs.com") -> "阿里云百炼"
                presetId == "siliconflow-qwen" || ep.contains("siliconflow.cn") -> "硅基流动"
                presetId == "openai" || ep.contains("api.openai.com") -> "OpenAI"
                presetId == "local-ollama" || ep.contains(":11434") -> "本机 Ollama"
                presetId == "local-vllm" || ep.contains(":8001") -> "本机 vLLM"
                else -> "中转站渠道"
            }
        }

        fun serializeLlmProfiles(profiles: List<LlmProfile>): String {
            val arr = JSONArray()
            for (p in profiles) {
                val cachedArr = JSONArray()
                p.cachedModels.forEach { m ->
                    val clean = m.trim()
                    if (clean.isNotEmpty()) cachedArr.put(clean)
                }
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("presetId", p.presetId)
                        .put("endpoint", p.endpoint.trim())
                        .put("model", p.model.trim())
                        .put("apiKey", p.apiKey.trim())
                        .put("extraPrompt", p.extraPrompt.trim())
                        .put("cachedModels", cachedArr)
                )
            }
            return arr.toString()
        }

        fun parseLlmProfiles(rawJson: String?): List<LlmProfile> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                val out = ArrayList<LlmProfile>(arr.length())
                val seenIds = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    if (id.isEmpty() || !seenIds.add(id)) continue
                    val presetId = obj.optString("presetId").ifBlank { "custom-relay" }
                    val endpoint = obj.optString("endpoint").ifBlank { "https://ai.usst.edu.cn/api/chat/completions" }
                    val model = obj.optString("model").ifBlank { cn.edu.usst.livemedia.llm.LlmChatClient.USST_DEFAULT_MODEL_ID }
                    val cachedArr = obj.optJSONArray("cachedModels")
                    val cached = ArrayList<String>(cachedArr?.length() ?: 0)
                    if (cachedArr != null) {
                        for (j in 0 until cachedArr.length()) {
                            val m = cachedArr.optString(j).trim()
                            if (m.isNotEmpty()) cached.add(m)
                        }
                    }
                    out.add(
                        LlmProfile(
                            id = id,
                            name = obj.optString("name").ifBlank { defaultProfileName(presetId, endpoint) },
                            presetId = presetId,
                            endpoint = endpoint,
                            model = model,
                            apiKey = obj.optString("apiKey"),
                            extraPrompt = obj.optString("extraPrompt"),
                            cachedModels = cached
                        )
                    )
                }
                out
            }.getOrDefault(emptyList())
        }
    }

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = getSharedPrefs(appContext)

    fun loadAsrSettings(): AsrSettings {
        val default = AsrSettings()
        return AsrSettings(
            mode = AsrMode.fromWire(prefs.getString(KEY_MODE, default.mode.wireValue)),
            presetId = prefs.getString(KEY_PRESET, default.presetId) ?: default.presetId,
            endpoint = prefs.getString(KEY_ENDPOINT, default.endpoint) ?: default.endpoint,
            model = prefs.getString(KEY_MODEL, default.model) ?: default.model,
            apiKey = prefs.getString(KEY_API_KEY, default.apiKey) ?: default.apiKey,
            language = prefs.getString(KEY_LANG, default.language) ?: default.language,
            concurrency = prefs.getInt(KEY_CONCURRENCY, default.concurrency).coerceIn(1, 6),
            hotwords = prefs.getString(KEY_HOTWORDS, default.hotwords) ?: default.hotwords
        )
    }

    fun saveAsrSettings(settings: AsrSettings) {
        prefs.edit()
            .putString(KEY_MODE, settings.mode.wireValue)
            .putString(KEY_PRESET, settings.presetId)
            .putString(KEY_ENDPOINT, settings.endpoint.trim())
            .putString(KEY_MODEL, settings.model.trim())
            .putString(KEY_API_KEY, settings.apiKey.trim())
            .putString(KEY_LANG, settings.language.trim())
            .putInt(KEY_CONCURRENCY, settings.concurrency.coerceIn(1, 6))
            .putString(KEY_HOTWORDS, settings.hotwords.trim())
            .commit()
    }

    fun loadOverlayStyle(): OverlayStyle = OverlayStyle(
        visible = prefs.getBoolean(KEY_OVERLAY_VISIBLE, false),
        fontSizeSp = prefs.getFloat(KEY_OVERLAY_FONT_SP, 16f).coerceIn(12f, 28f),
        bgAlpha = prefs.getFloat(KEY_OVERLAY_BG_ALPHA, 0.72f).coerceIn(0.2f, 0.95f)
    )

    fun saveOverlayStyle(style: OverlayStyle) {
        prefs.edit()
            .putBoolean(KEY_OVERLAY_VISIBLE, style.visible)
            .putFloat(KEY_OVERLAY_FONT_SP, style.fontSizeSp.coerceIn(12f, 28f))
            .putFloat(KEY_OVERLAY_BG_ALPHA, style.bgAlpha.coerceIn(0.2f, 0.95f))
            .apply()
    }

    fun isWatermarkRemovalEnabled(): Boolean = prefs.getBoolean(KEY_WATERMARK_REMOVAL, true)

    fun setWatermarkRemovalEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WATERMARK_REMOVAL, enabled).commit()
    }

    fun isAutoNativePlayerEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_NATIVE_PLAYER, true)

    fun setAutoNativePlayerEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_NATIVE_PLAYER, enabled).commit()
    }

    private fun readLegacyLlmSettings(): LlmSettings {
        val default = LlmSettings()
        return LlmSettings(
            presetId = prefs.getString(KEY_LLM_PRESET, default.presetId) ?: default.presetId,
            endpoint = prefs.getString(KEY_LLM_ENDPOINT, default.endpoint) ?: default.endpoint,
            model = prefs.getString(KEY_LLM_MODEL, default.model) ?: default.model,
            apiKey = prefs.getString(KEY_LLM_API_KEY, default.apiKey) ?: default.apiKey,
            extraPrompt = prefs.getString(KEY_LLM_EXTRA_PROMPT, default.extraPrompt) ?: default.extraPrompt
        )
    }

    private fun mirrorLegacyLlmSettings(settings: LlmSettings) {
        prefs.edit()
            .putString(KEY_LLM_PRESET, settings.presetId)
            .putString(KEY_LLM_ENDPOINT, settings.endpoint.trim())
            .putString(KEY_LLM_MODEL, settings.model.trim())
            .putString(KEY_LLM_API_KEY, settings.apiKey.trim())
            .putString(KEY_LLM_EXTRA_PROMPT, settings.extraPrompt.trim())
            .commit()
    }

    fun loadLlmProfiles(): List<LlmProfile> {
        val raw = prefs.getString(KEY_LLM_PROFILES_JSON, null)
        val parsed = parseLlmProfiles(raw)
        if (parsed.isNotEmpty()) return parsed

        val legacy = readLegacyLlmSettings()
        val migrated = LlmProfile(
            id = "profile_default",
            name = defaultProfileName(legacy.presetId, legacy.endpoint),
            presetId = legacy.presetId,
            endpoint = legacy.endpoint,
            model = legacy.model,
            apiKey = legacy.apiKey,
            extraPrompt = legacy.extraPrompt
        )
        val list = listOf(migrated)
        prefs.edit()
            .putString(KEY_LLM_PROFILES_JSON, serializeLlmProfiles(list))
            .putString(KEY_LLM_ACTIVE_PROFILE_ID, migrated.id)
            .commit()
        return list
    }

    fun getActiveLlmProfile(): LlmProfile {
        val profiles = loadLlmProfiles()
        val activeId = prefs.getString(KEY_LLM_ACTIVE_PROFILE_ID, null)
        return profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    fun setActiveLlmProfile(profileId: String): LlmProfile? {
        val target = loadLlmProfiles().firstOrNull { it.id == profileId } ?: return null
        prefs.edit().putString(KEY_LLM_ACTIVE_PROFILE_ID, target.id).commit()
        mirrorLegacyLlmSettings(target.toLlmSettings())
        return target
    }

    fun saveLlmProfile(profile: LlmProfile, activate: Boolean = true): LlmProfile {
        val cleaned = profile.copy(
            id = profile.id.ifBlank { "profile_${System.currentTimeMillis()}" },
            name = profile.name.trim().ifBlank { defaultProfileName(profile.presetId, profile.endpoint) },
            endpoint = profile.endpoint.trim(),
            model = profile.model.trim().ifBlank { cn.edu.usst.livemedia.llm.LlmChatClient.USST_DEFAULT_MODEL_ID },
            apiKey = profile.apiKey.trim(),
            extraPrompt = profile.extraPrompt.trim(),
            cachedModels = profile.cachedModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        )
        val list = loadLlmProfiles().toMutableList()
        val idx = list.indexOfFirst { it.id == cleaned.id }
        if (idx >= 0) {
            list[idx] = cleaned
        } else {
            list.add(cleaned)
        }
        val activeId = if (activate) cleaned.id else getActiveLlmProfile().id
        prefs.edit()
            .putString(KEY_LLM_PROFILES_JSON, serializeLlmProfiles(list))
            .putString(KEY_LLM_ACTIVE_PROFILE_ID, activeId)
            .commit()
        if (activeId == cleaned.id) {
            mirrorLegacyLlmSettings(cleaned.toLlmSettings())
        }
        return cleaned
    }

    fun deleteLlmProfile(profileId: String): Boolean {
        val list = loadLlmProfiles().toMutableList()
        if (list.size <= 1) return false
        val removed = list.removeAll { it.id == profileId }
        if (!removed) return false
        val curActive = prefs.getString(KEY_LLM_ACTIVE_PROFILE_ID, null)
        val nextActive = list.firstOrNull { it.id == curActive } ?: list.first()
        prefs.edit()
            .putString(KEY_LLM_PROFILES_JSON, serializeLlmProfiles(list))
            .putString(KEY_LLM_ACTIVE_PROFILE_ID, nextActive.id)
            .commit()
        mirrorLegacyLlmSettings(nextActive.toLlmSettings())
        return true
    }

    fun saveUsstSyncedProfile(
        apiKey: String,
        model: String,
        fetchedModels: List<String> = emptyList()
    ): LlmProfile {
        val existing = loadLlmProfiles()
        val usstProfile = existing.firstOrNull {
            it.presetId == "usst-ai-webui" || it.endpoint.contains("ai.usst.edu.cn", ignoreCase = true)
        }
        val merged = (usstProfile ?: LlmProfile(
            id = "profile_usst_free",
            name = "上理免费渠道",
            presetId = "usst-ai-webui",
            endpoint = "https://ai.usst.edu.cn/api/chat/completions",
            extraPrompt = getActiveLlmProfile().extraPrompt
        )).copy(
            presetId = "usst-ai-webui",
            endpoint = "https://ai.usst.edu.cn/api/chat/completions",
            model = model.trim().ifBlank { cn.edu.usst.livemedia.llm.LlmChatClient.USST_DEFAULT_MODEL_ID },
            apiKey = apiKey.trim(),
            cachedModels = if (fetchedModels.isNotEmpty()) fetchedModels else (usstProfile?.cachedModels ?: emptyList())
        )
        return saveLlmProfile(merged, activate = true)
    }

    fun loadLlmSettings(): LlmSettings {
        if (prefs.contains(KEY_LLM_PROFILES_JSON)) {
            return getActiveLlmProfile().toLlmSettings()
        }
        return readLegacyLlmSettings()
    }

    fun saveLlmSettings(settings: LlmSettings) {
        val active = getActiveLlmProfile()
        val endpointChanged = !active.endpoint.equals(settings.endpoint.trim(), ignoreCase = true)
        val updatedName = if (
            active.name.isBlank() ||
            active.name == defaultProfileName(active.presetId, active.endpoint)
        ) {
            defaultProfileName(settings.presetId, settings.endpoint)
        } else {
            active.name
        }
        val updated = active.copy(
            name = updatedName,
            presetId = settings.presetId,
            endpoint = settings.endpoint.trim(),
            model = settings.model.trim(),
            apiKey = settings.apiKey.trim(),
            extraPrompt = settings.extraPrompt.trim(),
            cachedModels = if (endpointChanged) emptyList() else active.cachedModels
        )
        saveLlmProfile(updated, activate = true)
    }

    fun hasUsableLlmConfig(): Boolean {
        val cur = loadLlmSettings()
        val normalized = cn.edu.usst.livemedia.subtitle.TranscriptPolisher.normalizeChatCompletionsEndpoint(cur.endpoint)
        val check = EndpointSecurityValidator.validate(normalized)
        return check.isValid && (check.isPrivateOrLoopback || cur.apiKey.isNotBlank())
    }
}

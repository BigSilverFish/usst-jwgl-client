package cn.edu.usst.livemedia.llm

import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.subtitle.NonRetryableLlmException
import cn.edu.usst.livemedia.subtitle.TranscriptPolisher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class LlmMessage(
    val role: String,
    val text: String,
    val imageDataUrls: List<String> = emptyList()
)

object LlmChatClient {

    const val USST_DEFAULT_MODEL_ID = "DeepSeek-V4-Pro"

    val RECOMMENDED_USST_MODELS = listOf(
        "DeepSeek-V4-Flash",
        "DeepSeek-V4-Pro",
        "glm-4.6"
    )

    val VISION_USST_MODELS = listOf(
        "DeepSeek-V4-Pro",
        "DeepSeek-V4-Flash",
        "glm-4.6"
    )

    private val VISION_MODEL_MARKERS = listOf(
        "deepseek-v4", "glm-4.6", "-vl", "_vl", "vl-", "vision", "gpt-4o", "gpt-4.1",
        "gemini", "claude-3", "claude-4", "glm-4v", "glm-4.5v",
        "qwen-vl", "internvl", "minicpm-v"
    )

    fun isUsstEndpoint(endpoint: String?): Boolean {
        val ep = endpoint.orEmpty().trim().lowercase(Locale.ROOT)
        return ep.contains("ai.usst.edu.cn") || ep.contains("aiapi.usst.edu.cn")
    }

    fun displayModelName(modelId: String?): String = modelId?.trim().orEmpty()

    fun modelChipParts(modelId: String?): Pair<String, String?> =
        displayModelName(modelId) to null

    fun createModelChoiceAdapter(
        context: android.content.Context,
        items: Array<String>
    ): android.widget.ArrayAdapter<String> = object : android.widget.ArrayAdapter<String>(
        context,
        android.R.layout.select_dialog_singlechoice,
        items
    ) {
        override fun getView(
            position: Int,
            convertView: android.view.View?,
            parent: android.view.ViewGroup
        ): android.view.View {
            val view = super.getView(position, convertView, parent)
            view.findViewById<android.widget.TextView>(android.R.id.text1)?.apply {
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            return view
        }
    }

    fun filterSelectableModels(
        rawIds: List<String>,
        endpoint: String?,
        includeHiddenUsstModels: Boolean = false
    ): List<String> {
        val prioritized = prioritizeModels(rawIds)
        if (!isUsstEndpoint(endpoint)) {
            return prioritized
        }
        if (includeHiddenUsstModels) {
            return if (prioritized.isNotEmpty()) prioritized else RECOMMENDED_USST_MODELS
        }
        if (prioritized.isEmpty()) {
            return RECOMMENDED_USST_MODELS
        }
        val recommendedSet = RECOMMENDED_USST_MODELS.map { it.lowercase(Locale.ROOT) }.toSet()
        val matchingRecommended = prioritized.filter { it.lowercase(Locale.ROOT) in recommendedSet }
        return if (matchingRecommended.isNotEmpty()) matchingRecommended else RECOMMENDED_USST_MODELS
    }

    fun countHiddenUsstModels(rawIds: List<String>, endpoint: String?): Int {
        if (!isUsstEndpoint(endpoint)) return 0
        val recommendedSet = RECOMMENDED_USST_MODELS.map { it.lowercase(Locale.ROOT) }.toSet()
        return rawIds.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .count { it.lowercase(Locale.ROOT) !in recommendedSet }
    }

    fun defaultModelsForEndpoint(
        endpoint: String?,
        currentModel: String,
        cachedModels: List<String> = emptyList(),
        includeHiddenUsstModels: Boolean = false
    ): List<String> {
        val cleanCur = currentModel.trim()
        if (isUsstEndpoint(endpoint)) {
            val base = filterSelectableModels(cachedModels, endpoint, includeHiddenUsstModels).toMutableList()
            if (cleanCur.isNotEmpty() && base.none { it.equals(cleanCur, ignoreCase = true) }) {
                val isHiddenOther = !includeHiddenUsstModels &&
                    cachedModels.any { it.equals(cleanCur, ignoreCase = true) }
                if (!isHiddenOther) {
                    base.add(cleanCur)
                }
            }
            return base
        }
        val out = prioritizeModels(cachedModels).toMutableList()
        val ep = endpoint.orEmpty().trim().lowercase(Locale.ROOT)
        if (ep.contains("api.deepseek.com")) {
            for (ds in listOf("deepseek-chat", "deepseek-reasoner")) {
                if (out.none { it.equals(ds, ignoreCase = true) }) out.add(ds)
            }
        }
        if (cleanCur.isNotEmpty() && out.none { it.equals(cleanCur, ignoreCase = true) }) {
            out.add(0, cleanCur)
        }
        return out.ifEmpty { listOf(USST_DEFAULT_MODEL_ID) }
    }

    private val THINK_BLOCK_RE = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val THINK_OPEN_TAIL_RE = Regex("""<think>[\s\S]*$""", RegexOption.IGNORE_CASE)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(240, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun maskApiKey(rawKey: String?): String {
        val clean = rawKey?.trim().orEmpty()
        if (clean.length <= 10) return if (clean.isEmpty()) "未填写" else "****"
        return "${clean.take(6)}...${clean.takeLast(4)}"
    }

    fun deriveModelsEndpoint(rawChatEndpoint: String?): String {
        val normalized = TranscriptPolisher.normalizeChatCompletionsEndpoint(rawChatEndpoint)
        if (normalized.isEmpty()) return ""
        val chatSuffixRe = Regex("""/chat/completions(?=$|\?)""", RegexOption.IGNORE_CASE)
        if (chatSuffixRe.containsMatchIn(normalized)) {
            return normalized.replaceFirst(chatSuffixRe, "/models")
        }
        return "${normalized.trimEnd('/')}/models"
    }

    fun prioritizeModels(rawIds: List<String>): List<String> {
        val unique = LinkedHashSet<String>()
        for (raw in rawIds) {
            val clean = raw.trim()
            if (clean.isNotEmpty()) unique.add(clean)
        }
        val priority = RECOMMENDED_USST_MODELS.withIndex().associate { it.value to it.index }
        return unique.sortedWith(compareBy<String>(
            { priority[it] ?: Int.MAX_VALUE },
            { it.lowercase(Locale.ROOT) }
        ))
    }

    fun parseModelsResponse(rawJson: String): List<String> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val data = root.optJSONArray("data") ?: return@runCatching emptyList()
            val out = ArrayList<String>(data.length())
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                if (id.isNotEmpty()) out.add(id)
            }
            prioritizeModels(out)
        }.getOrDefault(emptyList())
    }

    suspend fun fetchAvailableModels(settings: LlmSettings): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val modelsUrl = deriveModelsEndpoint(settings.endpoint)
            val check = EndpointSecurityValidator.validate(modelsUrl)
            if (!check.isValid) {
                throw NonRetryableLlmException(check.errorMessage ?: "LLM 服务地址无效")
            }
            if (!check.isPrivateOrLoopback && settings.apiKey.isBlank()) {
                throw NonRetryableLlmException("公网接口需要填写 API Key（可点击「登录上理 AI 自动获取」）")
            }

            val reqBuilder = Request.Builder().url(check.normalizedUrl).get()
            if (settings.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("拉取模型列表失败 (HTTP ${resp.code}): ${extractError(raw)}")
                }
                parseModelsResponse(raw)
            }
        }
    }

    fun stripThinking(rawContent: String): String {
        var visible = rawContent
            .replace(THINK_BLOCK_RE, "")
            .replace(THINK_OPEN_TAIL_RE, "")
            .trimStart()
        if (visible.startsWith("```") && visible.contains('\n')) {
            visible = visible.replaceFirst(Regex("""^```[^\r\n]*\r?\n?"""), "")
                .replaceFirst(Regex("""\r?\n?```\s*$"""), "")
        }
        return visible
    }

    fun isVisionModel(modelName: String): Boolean {
        val lower = modelName.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        return VISION_MODEL_MARKERS.any { lower.contains(it) }
    }

    fun pickVisionModel(preferredModel: String, endpoint: String): String {
        val clean = preferredModel.trim()
        if (isVisionModel(clean)) return clean
        if (isUsstEndpoint(endpoint)) {
            return VISION_USST_MODELS.first()
        }
        return clean.ifEmpty { USST_DEFAULT_MODEL_ID }
    }

    fun buildMessagesJson(messages: List<LlmMessage>): JSONArray {
        val msgArray = JSONArray()
        for (msg in messages) {
            if (msg.imageDataUrls.isEmpty()) {
                msgArray.put(JSONObject().put("role", msg.role).put("content", msg.text))
            } else {
                val parts = JSONArray()
                parts.put(JSONObject().put("type", "text").put("text", msg.text))
                for (dataUrl in msg.imageDataUrls) {
                    val cleanUrl = dataUrl.trim()
                    if (cleanUrl.isNotEmpty()) {
                        parts.put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", cleanUrl))
                        )
                    }
                }
                msgArray.put(JSONObject().put("role", msg.role).put("content", parts))
            }
        }
        return msgArray
    }

    private fun logInfo(msg: String) {
        runCatching { android.util.Log.i("LlmChatClient", msg) }
    }

    suspend fun streamChatCompletion(
        settings: LlmSettings,
        messages: List<Pair<String, String>>,
        temperature: Double = 0.25,
        onProgress: (visibleText: String, isThinking: Boolean) -> Unit
    ): String = streamChatCompletionMultimodal(
        settings = settings,
        messages = messages.map { (role, content) -> LlmMessage(role = role, text = content) },
        temperature = temperature,
        onProgress = onProgress
    )

    suspend fun streamChatCompletionMultimodal(
        settings: LlmSettings,
        messages: List<LlmMessage>,
        temperature: Double = 0.25,
        onThinkingProgress: ((thinkingChars: Int) -> Unit)? = null,
        onProgress: (visibleText: String, isThinking: Boolean) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val normalizedEndpoint = TranscriptPolisher.normalizeChatCompletionsEndpoint(settings.endpoint)
        val check = EndpointSecurityValidator.validate(normalizedEndpoint)
        if (!check.isValid) {
            throw NonRetryableLlmException(check.errorMessage ?: "LLM 服务地址无效")
        }
        if (!check.isPrivateOrLoopback && settings.apiKey.isBlank()) {
            throw NonRetryableLlmException("尚未配置 API Key，请先登录上理免费大模型或手动填写")
        }

        val model = settings.model.ifBlank { "DeepSeek-V4-Flash" }.trim()
        val imageCount = messages.sumOf { it.imageDataUrls.size }
        logInfo("POST model=$model images=$imageCount")
        val msgArray = buildMessagesJson(messages)
        val payload = JSONObject()
            .put("model", model)
            .put("messages", msgArray)
            .put("temperature", temperature)
            .put("stream", true)

        val reqBuilder = Request.Builder()
            .url(check.normalizedUrl)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream, application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (settings.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
        }

        val call = httpClient.newCall(reqBuilder.build())
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    val msg = "LLM HTTP ${resp.code}: ${extractError(errBody)}"
                    if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) {
                        throw NonRetryableLlmException(msg)
                    }
                    throw IOException(msg)
                }

                val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                logInfo("HTTP ${resp.code} ct=$ct")
                val body = resp.body ?: throw IOException("LLM 响应为空")
                if (ct.contains("text/event-stream")) {
                    val rawAcc = StringBuilder()
                    val reasoningAcc = StringBuilder()
                    var lastEmitMs = 0L
                    var lastLogMs = 0L
                    var chunkCount = 0
                    var firstLogged = false
                    body.charStream().buffered().use { reader ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (!trimmed.startsWith("data:")) continue
                            val dataPart = trimmed.removePrefix("data:").trim()
                            if (dataPart.isEmpty() || dataPart == "[DONE]") continue
                            chunkCount++
                            if (!firstLogged) {
                                firstLogged = true
                                logInfo("SSE first=$model ${dataPart.take(200)}")
                            }
                            val chunkJson = runCatching { JSONObject(dataPart) }.getOrNull() ?: continue
                            if (chunkJson.has("error") && !chunkJson.isNull("error")) {
                                throw IOException("LLM 流式错误: ${extractError(dataPart)}")
                            }
                            val delta = chunkJson.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                                ?: continue
                            val contentDelta = if (delta.has("content") && !delta.isNull("content")) {
                                delta.optString("content")
                            } else ""
                            val reasoningDelta = when {
                                delta.has("reasoning_content") && !delta.isNull("reasoning_content") ->
                                    delta.optString("reasoning_content")
                                delta.has("reasoning") && !delta.isNull("reasoning") ->
                                    delta.optString("reasoning")
                                else -> ""
                            }

                            if (contentDelta.isNotEmpty()) {
                                rawAcc.append(contentDelta)
                            }
                            if (reasoningDelta.isNotEmpty()) {
                                reasoningAcc.append(reasoningDelta)
                            }
                            val now = System.currentTimeMillis()
                            val rawStr = rawAcc.toString()
                            val visible = stripThinking(rawStr)
                            val inThinkTag = rawStr.contains("<think>", ignoreCase = true) && visible.isEmpty()
                            val thinking = (reasoningAcc.isNotEmpty() && visible.isEmpty()) || inThinkTag
                            if (now - lastLogMs >= 4000L) {
                                lastLogMs = now
                                logInfo("SSE progress model=$model chunks=$chunkCount reasoningLen=${reasoningAcc.length} rawLen=${rawAcc.length} visibleLen=${visible.length}")
                            }
                            if (now - lastEmitMs >= 120L || (contentDelta.isNotEmpty() && rawAcc.length < 40)) {
                                if (thinking) {
                                    val thinkingChars = reasoningAcc.length + (if (inThinkTag) rawStr.length else 0)
                                    onThinkingProgress?.invoke(thinkingChars)
                                }
                                if (thinking || visible.isNotEmpty()) {
                                    lastEmitMs = now
                                    onProgress(visible, thinking)
                                }
                            }
                        }
                    }
                    logInfo("SSE done model=$model chunks=$chunkCount reasoningLen=${reasoningAcc.length} rawLen=${rawAcc.length}")
                    val finalVisible = stripThinking(rawAcc.toString()).trim()
                    if (finalVisible.isNotEmpty()) {
                        finalVisible
                    } else if (reasoningAcc.isNotBlank()) {
                        reasoningAcc.toString().trim()
                    } else {
                        throw IOException("LLM 未返回有效正文内容")
                    }
                } else {
                    val rawJson = body.string()
                    val json = JSONObject(rawJson)
                    val content = json.optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        .orEmpty()
                    val finalVisible = stripThinking(content).trim()
                    if (finalVisible.isEmpty()) {
                        throw IOException("LLM 返回内容为空")
                    }
                    onProgress(finalVisible, false)
                    finalVisible
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    private fun extractError(raw: String): String = try {
        val obj = JSONObject(raw)
        obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj.optString("message").takeIf { it.isNotBlank() }
            ?: raw.take(160)
    } catch (_: Throwable) {
        raw.take(160).ifBlank { "未知错误" }
    }
}

package cn.edu.usst.livemedia.subtitle

import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.TranscriptCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

class NonRetryableLlmException(message: String) : IOException(message)

object TranscriptPolisher {

    data class BatchParseResult(
        val cues: List<TranscriptCue>,
        val modifiedCount: Int,
        val droppedCount: Int,
        val matchedLines: Int
    )

    data class PolishResult(
        val cues: List<TranscriptCue>,
        val totalBatches: Int,
        val failedBatches: Int,
        val modifiedCount: Int,
        val droppedCount: Int
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val LINE_INDEX_RE = Regex("""^\s*\[(\d+)\]\s*(.*)$""")
    private val DROP_MARKER_RE = Regex("""^\[?(?:DROP|DELETE|REMOVE)\]?$|^（删除）$""", RegexOption.IGNORE_CASE)
    private val THINK_BLOCK_RE = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)

    fun normalizeChatCompletionsEndpoint(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme ?: return appendFallbackPath(trimmed)
            val authority = uri.rawAuthority ?: return appendFallbackPath(trimmed)
            val cleanPath = (uri.rawPath ?: "").trimEnd('/')
            val finalPath = when {
                cleanPath.endsWith("/chat/completions", ignoreCase = true) -> cleanPath
                cleanPath.endsWith("/v1", ignoreCase = true) -> "$cleanPath/chat/completions"
                cleanPath.isEmpty() -> "/v1/chat/completions"
                else -> "$cleanPath/chat/completions"
            }
            val queryPart = uri.rawQuery?.let { "?$it" }.orEmpty()
            "$scheme://$authority$finalPath$queryPart"
        } catch (_: Throwable) {
            appendFallbackPath(trimmed)
        }
    }

    private fun appendFallbackPath(trimmed: String): String {
        val noSlash = trimmed.trimEnd('/')
        return when {
            noSlash.endsWith("/chat/completions", ignoreCase = true) -> noSlash
            noSlash.endsWith("/v1", ignoreCase = true) -> "$noSlash/chat/completions"
            else -> "$noSlash/v1/chat/completions"
        }
    }

    fun buildPolishMessages(
        batchCues: List<TranscriptCue>,
        prevContextLines: List<String> = emptyList(),
        courseTitle: String = "",
        hotwords: String = "",
        extraPrompt: String = ""
    ): List<Pair<String, String>> {
        val cleanTitle = TranscriptSanitizer.cleanExportTitle(courseTitle)
        val hw = hotwords.trim()
        val extra = extraPrompt.trim()

        val contextParts = mutableListOf<String>()
        if (cleanTitle.isNotEmpty()) contextParts.add("课程名称：$cleanTitle")
        if (hw.isNotEmpty()) contextParts.add("参考专业术语：$hw")
        if (extra.isNotEmpty()) contextParts.add("用户补充要求：$extra")

        val systemPrompt = buildList {
            add("你是一位严谨的高校课堂录音逐字稿校对与润色助手。")
            add("请根据课程领域语境与上下文，修正语音识别结果中的同音错字、专业术语误识与明显断句标点问题，并适当顺滑口吃重复（保持教师原意，不要擅自扩写或编造内容）。")
            if (contextParts.isNotEmpty()) add(contextParts.joinToString("；"))
            add("严格遵守输出格式：")
            add("1. 输入每一行格式为 `[编号] 原文`。你必须按相同 `[编号]` 逐条输出，不要合并或拆行，不要输出任何开场白、解释或 Markdown 代码块。")
            add("2. 仅当某一行完全属于无意义杂音、单独语气词（如纯“嗯/啊/哎”）或提示词回声幻觉时，输出 `[编号] [DROP]`。")
        }.joinToString("\n")

        val userSb = StringBuilder()
        if (prevContextLines.isNotEmpty()) {
            userSb.append("【前文上文（仅供参考语境，请勿输出）】\n")
            prevContextLines.takeLast(2).forEach { ctx ->
                userSb.append(ctx).append('\n')
            }
            userSb.append('\n')
        }
        userSb.append("【待校对逐字稿（逐条按 [编号] 输出）】\n")
        batchCues.forEachIndexed { idx, cue ->
            val line = cue.text.replace(Regex("""\s+"""), " ").trim()
            userSb.append("[").append(idx).append("] ").append(line).append('\n')
        }

        return listOf(
            "system" to systemPrompt,
            "user" to userSb.toString().trimEnd()
        )
    }

    fun parsePolishedBatchResponse(rawContent: String, batchCues: List<TranscriptCue>): BatchParseResult {
        var content = rawContent.replace(THINK_BLOCK_RE, "").trim()
        if (content.startsWith("```")) {
            content = content
                .replaceFirst(Regex("""^```[^\r\n]*\r?\n?"""), "")
                .replaceFirst(Regex("""\r?\n?```\s*$"""), "")
                .trim()
        }

        val parsedMap = HashMap<Int, String>(batchCues.size)
        for (rawLine in content.split(Regex("""\r?\n"""))) {
            val match = LINE_INDEX_RE.find(rawLine) ?: continue
            val idx = match.groupValues[1].toIntOrNull() ?: continue
            val value = match.groupValues[2].trim()
            if (!parsedMap.containsKey(idx)) {
                parsedMap[idx] = value
            }
        }

        val out = ArrayList<TranscriptCue>(batchCues.size)
        var modifiedCount = 0
        var droppedCount = 0

        batchCues.forEachIndexed { idx, orig ->
            val origText = orig.text.trim()
            val candidate = parsedMap[idx]
            if (candidate == null) {
                out.add(orig)
                return@forEachIndexed
            }
            if (DROP_MARKER_RE.matches(candidate)) {
                droppedCount++
                return@forEachIndexed
            }
            val maxAllowed = maxOf(80, (origText.length * 3.5).roundToInt() + 40)
            if (candidate.isEmpty() || candidate.length > maxAllowed) {
                out.add(orig)
                return@forEachIndexed
            }
            if (candidate != origText) {
                modifiedCount++
            }
            out.add(orig.copy(text = candidate, source = "llm-polished"))
        }

        return BatchParseResult(
            cues = out,
            modifiedCount = modifiedCount,
            droppedCount = droppedCount,
            matchedLines = parsedMap.size
        )
    }

    suspend fun testConnection(settings: LlmSettings): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val reply = executeChatCompletion(
                settings = settings,
                messages = listOf("user" to "请只回复 OK"),
                maxTokens = 16
            )
            "连接成功：${reply.trim().take(60)}"
        }
    }

    suspend fun polishCues(
        cues: List<TranscriptCue>,
        settings: LlmSettings,
        courseTitle: String = "",
        hotwords: String = "",
        batchSize: Int = 25,
        onPartialCues: ((List<TranscriptCue>) -> Unit)? = null,
        onProgress: (OfflineAlignedTranscriber.ProgressUpdate) -> Unit
    ): PolishResult = polishCuesInternal(
        cues = cues,
        settings = settings,
        courseTitle = courseTitle,
        hotwords = hotwords,
        batchSize = batchSize,
        onPartialCues = onPartialCues,
        onProgress = onProgress,
        callChatCompletion = { cfg, msgs -> executeChatCompletion(cfg, msgs, null) }
    )

    internal suspend fun polishCuesInternal(
        cues: List<TranscriptCue>,
        settings: LlmSettings,
        courseTitle: String = "",
        hotwords: String = "",
        batchSize: Int = 25,
        onPartialCues: ((List<TranscriptCue>) -> Unit)? = null,
        onProgress: (OfflineAlignedTranscriber.ProgressUpdate) -> Unit,
        callChatCompletion: suspend (LlmSettings, List<Pair<String, String>>) -> String
    ): PolishResult = withContext(Dispatchers.Default) {
        if (cues.isEmpty()) {
            return@withContext PolishResult(emptyList(), 0, 0, 0, 0)
        }

        val safeBatchSize = batchSize.coerceIn(5, 40)
        val totalBatches = (cues.size + safeBatchSize - 1) / safeBatchSize
        val accumulated = ArrayList<TranscriptCue>(cues.size)
        var prevContext = emptyList<String>()
        var failedBatches = 0
        var modifiedCount = 0
        var droppedCount = 0

        for (b in 0 until totalBatches) {
            coroutineContext.ensureActive()
            val start = b * safeBatchSize
            val end = minOf(cues.size, start + safeBatchSize)
            val batch = cues.subList(start, end)
            val pct = ((b * 100.0) / totalBatches).toInt().coerceIn(0, 99)
            onProgress(
                OfflineAlignedTranscriber.ProgressUpdate(
                    pct,
                    "✨ AI 润色校对第 ${b + 1}/$totalBatches 批 ($pct%)..."
                )
            )

            val messages = buildPolishMessages(
                batchCues = batch,
                prevContextLines = prevContext,
                courseTitle = courseTitle,
                hotwords = hotwords,
                extraPrompt = settings.extraPrompt
            )

            var parsedBatch: BatchParseResult? = null
            var fatalErr: Throwable? = null
            for (attempt in 0 until 2) {
                coroutineContext.ensureActive()
                try {
                    val raw = callChatCompletion(settings, messages)
                    parsedBatch = parsePolishedBatchResponse(raw, batch)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NonRetryableLlmException) {
                    fatalErr = e
                    break
                } catch (t: Throwable) {
                    if (attempt == 0) {
                        delay(400L)
                    } else {
                        fatalErr = t
                    }
                }
            }

            if (parsedBatch != null) {
                accumulated.addAll(parsedBatch.cues)
                modifiedCount += parsedBatch.modifiedCount
                droppedCount += parsedBatch.droppedCount
                prevContext = parsedBatch.cues.takeLast(2).map { it.text }
            } else {
                if (fatalErr is NonRetryableLlmException && b == 0) {
                    throw fatalErr
                }
                failedBatches++
                accumulated.addAll(batch)
                prevContext = batch.takeLast(2).map { it.text }
            }

            if (onPartialCues != null) {
                val preview = ArrayList<TranscriptCue>(accumulated.size + (cues.size - end))
                preview.addAll(accumulated)
                if (end < cues.size) preview.addAll(cues.subList(end, cues.size))
                onPartialCues.invoke(preview)
            }
        }

        val summary = buildString {
            append("AI 润色完成（修正 ")
            append(modifiedCount)
            append(" 条 · 清理 ")
            append(droppedCount)
            append(" 条杂音")
            if (failedBatches > 0) append(" · $failedBatches 批保留原文")
            append("）")
        }
        onProgress(OfflineAlignedTranscriber.ProgressUpdate(100, summary))
        PolishResult(
            cues = accumulated,
            totalBatches = totalBatches,
            failedBatches = failedBatches,
            modifiedCount = modifiedCount,
            droppedCount = droppedCount
        )
    }

    private fun executeChatCompletion(
        settings: LlmSettings,
        messages: List<Pair<String, String>>,
        maxTokens: Int?
    ): String {
        val normalizedEndpoint = normalizeChatCompletionsEndpoint(settings.endpoint)
        val check = EndpointSecurityValidator.validate(normalizedEndpoint)
        if (!check.isValid) {
            throw NonRetryableLlmException(check.errorMessage ?: "LLM 服务地址无效")
        }
        if (!check.isPrivateOrLoopback && settings.apiKey.isBlank()) {
            throw NonRetryableLlmException("公网 LLM 接口需要填写 API Key（本机 Ollama/vLLM 可留空）")
        }

        val msgArray = JSONArray()
        for ((role, content) in messages) {
            msgArray.put(JSONObject().put("role", role).put("content", content))
        }
        val payload = JSONObject()
            .put("model", settings.model.ifBlank { "deepseek-chat" }.trim())
            .put("messages", msgArray)
            .put("temperature", 0.1)
            .put("stream", false)
        if (maxTokens != null) {
            payload.put("max_tokens", maxTokens)
        }

        val reqBuilder = Request.Builder()
            .url(check.normalizedUrl)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (settings.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = extractError(bodyStr)
                val full = "LLM HTTP ${resp.code}: $msg"
                if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) {
                    throw NonRetryableLlmException(full)
                }
                throw IOException(full)
            }
            val json = JSONObject(bodyStr)
            val choices = json.optJSONArray("choices")
            val content = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content")?.trim().orEmpty()
            if (content.isEmpty()) {
                throw IOException("LLM 返回内容为空")
            }
            return content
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

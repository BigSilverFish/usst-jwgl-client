package cn.edu.usst.livemedia.subtitle

import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.TranscriptCue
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class LectureNotesMeta(
    val courseTitle: String = "",
    val episode: String = "",
    val teacher: String = "",
    val classroom: String = "",
    val duration: String = "",
    val model: String = "",
    val generatedAt: String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date()),
    val cueCount: Int = 0
)

data class LectureNotesResult(
    val markdown: String,
    val keywords: List<String>,
    val charCount: Int
)

object LectureNotesGenerator {

    private val THINK_BLOCK_RE = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val THINK_OPEN_TAIL_RE = Regex("""<think>[\s\S]*$""", RegexOption.IGNORE_CASE)
    private val KEYWORDS_LINE_RE = Regex("""^(?:KEYWORDS|关键词)\s*[：:]\s*(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private val FRONTMATTER_BLOCK_RE = Regex("""^---\r?\n[\s\S]*?\r?\n---\r?\n*""")

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(240, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun formatTranscriptForNotes(cues: List<TranscriptCue>): String {
        if (cues.isEmpty()) return ""
        return cues.mapNotNull { cue ->
            val ts = SubtitleExporter.formatClockTime(cue.startMs.coerceAtLeast(0L))
            val text = cue.text.replace(Regex("""\s+"""), " ").trim()
            if (text.isEmpty()) null else "[$ts] $text"
        }.joinToString("\n")
    }

    fun buildLectureNotesMessages(
        cues: List<TranscriptCue>,
        meta: LectureNotesMeta = LectureNotesMeta(),
        hotwords: String = "",
        extraPrompt: String = ""
    ): List<Pair<String, String>> {
        val cleanCourse = TranscriptSanitizer.cleanExportTitle(meta.courseTitle).ifBlank { "课堂讲义" }
        val episode = meta.episode.trim()
        val teacher = meta.teacher.trim()
        val classroom = meta.classroom.trim()
        val duration = meta.duration.trim()
        val hw = hotwords.trim()
        val extra = extraPrompt.trim()

        val metaHints = listOfNotNull(
            "课程：$cleanCourse",
            episode.takeIf { it.isNotEmpty() }?.let { "课节：$it" },
            teacher.takeIf { it.isNotEmpty() }?.let { "主讲教师：$it" },
            classroom.takeIf { it.isNotEmpty() }?.let { "教室：$it" },
            duration.takeIf { it.isNotEmpty() }?.let { "时长：$it" },
            hw.takeIf { it.isNotEmpty() }?.let { "参考术语：$it" },
            extra.takeIf { it.isNotEmpty() }?.let { "补充要求：$it" }
        ).joinToString(" · ")

        val systemPrompt = listOf(
            "你是一位严谨的高校理工/专业课教研助手，负责把带时间轴的课堂语音转写稿提炼为一份「既便于学生复习、又便于后续知识库/大模型智能体对齐教材与PPT」的高质量结构化 Markdown 课堂讲义。",
            metaHints,
            "",
            "请严格遵守以下输出规范：",
            "1. 第一行必须仅输出：KEYWORDS: 关键词1, 关键词2, 关键词3, 关键词4, 关键词5（5~10个核心概念，英文逗号分隔，不加解释）。",
            "2. 从下一行开始，严格按以下 5 个二级标题依次组织正文（不要输出 YAML frontmatter，不要用 ```markdown 代码块包裹整篇内容）：",
            "   ## 1. 本节主线速览",
            "   （用 3~5 句话高度概括本节核心脉络与教学目标）",
            "   ## 2. 核心知识点与数学公式",
            "   （分层整理定义、原理、推导与物理/几何意义；将口述公式准确还原为标准 LaTeX 行内 `\$...\$` 或块级 `\$\$...\$\$`；每条核心知识点/公式末尾必须标注原文时间锚点 `[MM:SS]`）",
            "   ## 3. 课堂例题与推导细节",
            "   （保留教师课上所讲的具体算例数字、矩阵维数、坐标点与分步演算过程，避免泛泛而谈；附 `[MM:SS]`）",
            "   ## 4. 教师强调与期末考点雷达",
            "   （专项提炼教师随口提及的往年考题、易错点、作业/实验提醒或重点强调，并附 `[MM:SS]`；若原文未提及考试提示则如实说明“本节未直接提及明确考核提示”并总结容易混淆的概念，绝不编造）",
            "   ## 5. 本节符号与术语约定",
            "   （使用 Markdown 表格 `| 符号/术语 | 课堂含义 | 备注 |` 列出教师在本节使用的变量符号与专业术语，便于下游对齐电子教材与 PPT）",
            "3. 请结合语境自动顺手修正逐字稿中残留的同音错字，去除闲聊与口头语，但绝不臆造逐字稿之外的内容或虚构时间点。"
        ).joinToString("\n")

        val transcript = formatTranscriptForNotes(cues)
        val userPrompt = "请根据以下课堂逐字稿提炼结构化课堂讲义（共 ${cues.size} 条记录）：\n\n$transcript"
        return listOf(
            "system" to systemPrompt,
            "user" to userPrompt
        )
    }

    private fun escapeYamlScalar(value: String): String {
        val s = value.trim()
        if (s.isEmpty()) return "\"\""
        val needsQuotes = s.any { it in listOf(':', '#', '[', ']', '{', '}', '&', '*', '!', '|', '>', '\'', '"', ',', '@', '`', '\n') } ||
            s.first().isWhitespace() || s.last().isWhitespace()
        return if (needsQuotes) JSONObject.quote(s) else s
    }

    fun assembleAgentReadyMarkdown(
        rawBody: String,
        meta: LectureNotesMeta = LectureNotesMeta()
    ): LectureNotesResult {
        var body = rawBody.replace(THINK_BLOCK_RE, "").trim()
        if (body.startsWith("```")) {
            body = body
                .replaceFirst(Regex("""^```[^\r\n]*\r?\n?"""), "")
                .replaceFirst(Regex("""\r?\n?```\s*$"""), "")
                .trim()
        }
        body = body.replace(FRONTMATTER_BLOCK_RE, "").trim()

        val keywords = mutableListOf<String>()
        val kwSeen = linkedSetOf<String>()
        val kwMatch = KEYWORDS_LINE_RE.find(body)
        if (kwMatch != null) {
            kwMatch.groupValues[1]
                .split(Regex("""[，,、；;]+"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { kw ->
                    if (kwSeen.add(kw)) keywords.add(kw)
                }
            body = body.replaceFirst(KEYWORDS_LINE_RE, "").trim()
        }

        val course = TranscriptSanitizer.cleanExportTitle(meta.courseTitle).ifBlank { "课堂讲义" }
        val episode = meta.episode.trim()
        val teacher = meta.teacher.trim()
        val classroom = meta.classroom.trim()
        val duration = meta.duration.trim()
        val model = meta.model.trim()
        val generatedAt = meta.generatedAt.trim().ifEmpty {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        }

        val yamlLines = buildList {
            add("---")
            add("schema: usst-lecture-notes/v1")
            add("course: ${escapeYamlScalar(course)}")
            if (episode.isNotEmpty()) add("episode: ${escapeYamlScalar(episode)}")
            if (teacher.isNotEmpty()) add("teacher: ${escapeYamlScalar(teacher)}")
            if (classroom.isNotEmpty()) add("classroom: ${escapeYamlScalar(classroom)}")
            if (duration.isNotEmpty()) add("duration: ${escapeYamlScalar(duration)}")
            if (meta.cueCount > 0) add("source_cues: ${meta.cueCount}")
            if (model.isNotEmpty()) add("model: ${escapeYamlScalar(model)}")
            add("generated_at: ${escapeYamlScalar(generatedAt)}")
            val kwYaml = keywords.joinToString(", ") { escapeYamlScalar(it) }
            add("keywords: [$kwYaml]")
            add("---")
            add("")
        }

        val hasH1 = Regex("""^#\s+""").containsMatchIn(body)
        val heading = if (hasH1) "" else buildString {
            append("# ").append(course)
            if (episode.isNotEmpty()) append(" · ").append(episode)
            append(" 课堂讲义\n\n")
        }
        val markdown = yamlLines.joinToString("\n") + heading + body + "\n"
        val charCount = body.replace(Regex("""\s+"""), "").length
        return LectureNotesResult(
            markdown = markdown,
            keywords = keywords,
            charCount = charCount
        )
    }

    fun parseSseDeltaLine(rawLine: String?): String? {
        val trimmed = rawLine?.trim().orEmpty()
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        return try {
            val obj = JSONObject(payload)
            val delta = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
            if (delta != null && delta.has("content") && !delta.isNull("content")) {
                delta.optString("content").takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun visibleCharCount(rawContent: String): Int =
        rawContent
            .replace(THINK_BLOCK_RE, "")
            .replace(THINK_OPEN_TAIL_RE, "")
            .replace(Regex("""\s+"""), "")
            .length

    suspend fun generateNotes(
        cues: List<TranscriptCue>,
        settings: LlmSettings,
        meta: LectureNotesMeta = LectureNotesMeta(),
        hotwords: String = "",
        onChunk: ((String) -> Unit)? = null,
        onProgress: (OfflineAlignedTranscriber.ProgressUpdate) -> Unit
    ): LectureNotesResult = generateNotesInternal(
        cues = cues,
        settings = settings,
        meta = meta,
        hotwords = hotwords,
        onChunk = onChunk,
        onProgress = onProgress,
        executeStreamOrJson = { cfg, msgs, streamCallback ->
            executeChatStreamOrJson(cfg, msgs, streamCallback)
        }
    )

    internal suspend fun generateNotesInternal(
        cues: List<TranscriptCue>,
        settings: LlmSettings,
        meta: LectureNotesMeta = LectureNotesMeta(),
        hotwords: String = "",
        onChunk: ((String) -> Unit)? = null,
        onProgress: (OfflineAlignedTranscriber.ProgressUpdate) -> Unit,
        executeStreamOrJson: suspend (LlmSettings, List<Pair<String, String>>, (String) -> Unit) -> String
    ): LectureNotesResult = withContext(Dispatchers.Default) {
        if (cues.isEmpty()) {
            throw IOException("当前没有可用于生成讲义的逐字稿")
        }
        val model = settings.model.ifBlank { "deepseek-chat" }.trim()
        val messages = buildLectureNotesMessages(
            cues = cues,
            meta = meta,
            hotwords = hotwords,
            extraPrompt = settings.extraPrompt
        )
        onProgress(OfflineAlignedTranscriber.ProgressUpdate(null, "📝 正在调用 $model 提炼课堂讲义..."))

        var lastProgressEmitAt = 0L
        val rawContent = executeStreamOrJson(settings, messages) { accumulated ->
            onChunk?.invoke(accumulated)
            val now = System.currentTimeMillis()
            if (now - lastProgressEmitAt >= 200L) {
                lastProgressEmitAt = now
                val chars = visibleCharCount(accumulated)
                onProgress(
                    OfflineAlignedTranscriber.ProgressUpdate(
                        null,
                        "📝 正在流式生成课堂讲义 ($chars 字)..."
                    )
                )
            }
        }
        if (rawContent.isBlank()) {
            throw IOException("LLM 未返回有效讲义内容")
        }
        val assembled = assembleAgentReadyMarkdown(
            rawBody = rawContent,
            meta = meta.copy(model = model, cueCount = cues.size)
        )
        onProgress(
            OfflineAlignedTranscriber.ProgressUpdate(
                100,
                "AI 课堂讲义已就绪 (${assembled.charCount} 字)"
            )
        )
        assembled
    }

    private suspend fun executeChatStreamOrJson(
        settings: LlmSettings,
        messages: List<Pair<String, String>>,
        onAccumulated: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val normalizedEndpoint = TranscriptPolisher.normalizeChatCompletionsEndpoint(settings.endpoint)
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
            .put("temperature", 0.2)
            .put("stream", true)

        val reqBuilder = Request.Builder()
            .url(check.normalizedUrl)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream, application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (settings.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
        }

        val call = client.newCall(reqBuilder.build())
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    val msg = extractError(errBody)
                    val full = "LLM HTTP ${resp.code}: $msg"
                    if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) {
                        throw NonRetryableLlmException(full)
                    }
                    throw IOException(full)
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                val body = resp.body ?: throw IOException("LLM 响应体为空")
                if (contentType.contains("text/event-stream")) {
                    val sb = StringBuilder()
                    body.charStream().buffered().use { reader ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val line = reader.readLine() ?: break
                            val delta = parseSseDeltaLine(line)
                            if (delta != null) {
                                sb.append(delta)
                                onAccumulated(sb.toString())
                            }
                        }
                    }
                    sb.toString()
                } else {
                    val raw = body.string()
                    val json = JSONObject(raw)
                    json.optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        ?.trim()
                        .orEmpty()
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

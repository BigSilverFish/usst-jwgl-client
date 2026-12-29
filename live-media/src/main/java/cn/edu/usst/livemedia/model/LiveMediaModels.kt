package cn.edu.usst.livemedia.model

import android.net.Uri
import android.os.SystemClock
import cn.edu.usst.livemedia.subtitle.TranscriptSanitizer
import java.util.Locale

enum class MediaKind {
    MP4,
    FLV,
    HLS,
    VTT,
    SRT,
    AUDIO,
    UNKNOWN;

    companion object {
        fun fromString(raw: String?): MediaKind = when (raw?.lowercase(Locale.ROOT)?.trim()) {
            "mp4" -> MP4
            "flv" -> FLV
            "hls", "m3u8" -> HLS
            "vtt" -> VTT
            "srt" -> SRT
            "audio", "m4a", "mp3", "aac" -> AUDIO
            else -> UNKNOWN
        }

        fun classifyUrl(url: String?, contentType: String? = null): MediaKind {
            val u = (url ?: "").lowercase(Locale.ROOT)
            val ct = (contentType ?: "").lowercase(Locale.ROOT)
            val pathPart = u.substringBefore('#').substringBefore('?')
            return when {
                pathPart.endsWith(".vtt") || ct.contains("text/vtt") -> VTT
                pathPart.endsWith(".srt") || ct.contains("subrip") -> SRT
                pathPart.endsWith(".m3u8") || ct.contains("mpegurl") -> HLS
                pathPart.endsWith(".flv") || ct.contains("x-flv") || u.contains(".flv?") -> FLV
                pathPart.endsWith(".mp4") || pathPart.endsWith(".m4s") || ct.contains("video/mp4") -> MP4
                pathPart.endsWith(".m4a") || pathPart.endsWith(".aac") || pathPart.endsWith(".mp3") || pathPart.endsWith(".wav") -> AUDIO
                else -> UNKNOWN
            }
        }
    }
}

data class MediaStream(
    val id: String,
    val viewNum: Int = 0,
    val viewName: String,
    val fullUrl: String,
    val normalizedKey: String = normalizeMediaKey(fullUrl),
    val kind: MediaKind = MediaKind.classifyUrl(fullUrl),
    val source: String = "unknown",
    val likelySilent: Boolean = isLikelySilentView(viewNum, viewName)
)

data class CourseEpisode(
    val index: Int,
    val title: String,
    val isActive: Boolean = false
)

data class PlatformCaptionItem(
    val url: String,
    val kind: String,
    val rawText: String
)

data class PlaybackClock(
    val currentTimeMs: Long,
    val durationMs: Long,
    val paused: Boolean,
    val playbackRate: Float = 1.0f,
    val source: String = "video",
    val updatedAtElapsedMs: Long = SystemClock.elapsedRealtime()
) {
    fun extrapolatedTimeMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        if (paused || playbackRate <= 0f) return currentTimeMs.coerceAtLeast(0L)
        val delta = ((nowElapsedMs - updatedAtElapsedMs).coerceIn(0L, 2500L) * playbackRate).toLong()
        val raw = currentTimeMs + delta
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }
}

data class TranscriptCue(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val source: String = "asr"
)

enum class ExportKind { MP4, M4A, FLV, HLS }

enum class ExportStatus { IDLE, RUNNING, COMPLETED, FAILED, CANCELLED }

data class ExportTaskState(
    val taskId: String = "",
    val title: String = "",
    val kind: ExportKind = ExportKind.MP4,
    val status: ExportStatus = ExportStatus.IDLE,
    val progressPercent: Int? = null,
    val bytesProcessed: Long = 0L,
    val totalBytes: Long = 0L,
    val detailMessage: String = "",
    val outputUriString: String? = null
)

enum class SubtitleJobMode {
    IDLE,
    OFFLINE_GENERATING,
    LLM_POLISHING,
    NOTES_GENERATING,
    TIMED_REPLAY,
    LIVE_STREAMING,
    ERROR
}

data class SubtitleJobState(
    val mode: SubtitleJobMode = SubtitleJobMode.IDLE,
    val progressPercent: Int? = null,
    val statusText: String = "就绪",
    val interimText: String = "",
    val cachedAvailable: Boolean = false,
    val activeMediaKey: String? = null
)

enum class AsrMode(val wireValue: String, val displayName: String) {
    DASHSCOPE_REALTIME("dashscope-qwen-realtime", "阿里云百炼 Qwen3-ASR 实时流式 (推荐实时)"),
    OPENAI_COMPATIBLE("openai-compatible", "OpenAI 兼容接口 (电脑 vLLM / SiliconFlow / Groq)"),
    LOCAL_PROVIDER("local-provider", "端侧离线插件引擎 (需安装可选插件)")
    ;

    companion object {
        fun fromWire(value: String?): AsrMode =
            entries.firstOrNull { it.wireValue == value } ?: OPENAI_COMPATIBLE
    }
}

data class AsrSettings(
    val mode: AsrMode = AsrMode.OPENAI_COMPATIBLE,
    val presetId: String = "lan-vllm-qwen3-1.7b",
    val endpoint: String = "http://192.168.1.100:8000/v1/audio/transcriptions",
    val model: String = "Qwen/Qwen3-ASR-1.7B",
    val apiKey: String = "",
    val language: String = "zh-CN",
    val concurrency: Int = 2,
    val hotwords: String = ""
)

data class LlmSettings(
    val presetId: String = "usst-ai-webui",
    val endpoint: String = "https://ai.usst.edu.cn/api/chat/completions",
    val model: String = "DeepSeek-V4-Pro",
    val apiKey: String = "",
    val extraPrompt: String = ""
)

data class LlmProfile(
    val id: String,
    val name: String,
    val presetId: String = "usst-ai-webui",
    val endpoint: String = "https://ai.usst.edu.cn/api/chat/completions",
    val model: String = "DeepSeek-V4-Pro",
    val apiKey: String = "",
    val extraPrompt: String = "",
    val cachedModels: List<String> = emptyList()
) {
    fun toLlmSettings(): LlmSettings = LlmSettings(
        presetId = presetId,
        endpoint = endpoint,
        model = model,
        apiKey = apiKey,
        extraPrompt = extraPrompt
    )
}

data class OverlayStyle(
    val visible: Boolean = false,
    val fontSizeSp: Float = 16f,
    val bgAlpha: Float = 0.72f
)

private val STRIPPED_AUTH_PARAMS = setOf(
    "auth_key", "account_token", "token", "jwt_token", "Jwt-Token", "access_token", "expires"
)

fun normalizeMediaKey(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return try {
        val uri = Uri.parse(trimmed)
        val scheme = uri.scheme ?: "https"
        val host = uri.host ?: ""
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = uri.encodedPath ?: ""
        val keptParams = uri.queryParameterNames
            .filterNot { it in STRIPPED_AUTH_PARAMS }
            .sorted()
            .mapNotNull { key ->
                uri.getQueryParameter(key)?.let { value -> "${Uri.encode(key)}=${Uri.encode(value)}" }
            }
        val query = if (keptParams.isEmpty()) "" else "?" + keptParams.joinToString("&")
        if (host.isEmpty()) trimmed.substringBefore('#').substringBefore('?')
        else "$scheme://$host$port$path$query"
    } catch (_: Throwable) {
        trimmed.substringBefore('#').substringBefore('?')
    }
}

fun normalizeMediaKeyJvmSafe(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    val withoutHash = trimmed.substringBefore('#')
    val qIdx = withoutHash.indexOf('?')
    if (qIdx < 0) return withoutHash
    val base = withoutHash.substring(0, qIdx)
    val rawQuery = withoutHash.substring(qIdx + 1)
    val kept = rawQuery.split('&')
        .mapNotNull { part ->
            if (part.isBlank()) return@mapNotNull null
            val key = part.substringBefore('=')
            if (key in STRIPPED_AUTH_PARAMS) null else part
        }
        .sorted()
    return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
}

fun isLikelySilentView(viewNum: Int, viewName: String): Boolean {
    if (viewNum == 5 || viewNum == 6) return true
    if (viewNum in 1..4 || viewNum == 7) return false
    val lower = viewName.lowercase(Locale.ROOT)
    return lower.contains("采集卡") || lower.contains("ppt") || lower.contains("白板") || lower.contains("大屏")
}

private val GENERIC_CAMERA_LABEL_RE = Regex("""^(机位\s*\d+|网络嗅探|资源记录|媒体流|页面播放器)""")
private val TRAILING_KIND_SUFFIX_RE = Regex("""\s*\((?:MP4|FLV|HLS|M3U8|AUDIO|VTT|SRT|MEDIA|UNKNOWN)\)\s*$""", RegexOption.IGNORE_CASE)
private val IVS_CHANNEL_ID_RE = Regex("""/ivs/\d+/(\d+)""", RegexOption.IGNORE_CASE)

fun isGenericCameraLabel(label: String?): Boolean {
    val clean = label?.trim().orEmpty()
    if (clean.isEmpty()) return true
    return GENERIC_CAMERA_LABEL_RE.containsMatchIn(clean)
}

fun normalizeExplicitCameraName(raw: String?): String {
    val stripped = raw?.trim().orEmpty().replace(TRAILING_KIND_SUFFIX_RE, "").trim()
    return when (stripped.uppercase(Locale.ROOT)) {
        "教师1", "教师全景" -> "教师全景"
        "教师2", "教师特写" -> "教师特写"
        "学生1", "学生全景" -> "学生全景"
        "学生2", "学生特写" -> "学生特写"
        "PPT", "PPT大屏", "PPT大屏采集卡", "大屏采集卡", "课件", "电脑屏幕" -> "PPT大屏"
        "电子白板", "电子白板/黑板", "白板" -> "电子白板/黑板"
        "合成通道", "合成画面" -> "合成画面"
        else -> stripped
    }
}

fun inferCameraLabel(url: String, explicitLabel: String?, kind: MediaKind, viewNum: Int = 0): String {
    if (viewNum > 0) {
        cameraNameForViewNum(viewNum)?.let { return "$it (${kind.name})" }
    }
    val clean = explicitLabel?.trim().orEmpty()
    if (!isGenericCameraLabel(clean)) {
        return "${normalizeExplicitCameraName(clean)} (${kind.name})"
    }
    val ipcMatch = Regex("""CloudIPC-\d+-\d+-(\d+)""", RegexOption.IGNORE_CASE).find(url)
    if (ipcMatch != null) {
        val sub = ipcMatch.groupValues[1].toIntOrNull() ?: 0
        val cam = cameraNameForViewNum(sub)
        return if (cam != null) "$cam (${kind.name})" else "机位 ${ipcMatch.groupValues[1]} (${kind.name})"
    }
    val ivsMatch = IVS_CHANNEL_ID_RE.find(url)
    if (ivsMatch != null) {
        return "机位 ${ivsMatch.groupValues[1]} (${kind.name})"
    }
    return if (clean.isNotEmpty()) clean else "媒体流 (${kind.name})"
}

fun cameraNameForViewNum(viewNum: Int): String? = when (viewNum) {
    1 -> "教师全景"
    2 -> "教师特写"
    3 -> "学生全景"
    4 -> "学生特写"
    5 -> "PPT大屏"
    6 -> "电子白板/黑板"
    7 -> "合成画面"
    else -> null
}

fun cameraDescriptionForStream(stream: MediaStream): String {
    val ivsId = IVS_CHANNEL_ID_RE.find(stream.fullUrl)?.groupValues?.getOrNull(1)
    val base = when (stream.viewNum) {
        1 -> "教师全景 · 讲台/黑板视角（含课堂音频）"
        2 -> "教师特写 · 讲台近景视角（含课堂音频）"
        3 -> "学生全景 · 教室后排视角"
        4 -> "学生特写 · 课堂互动视角"
        5 -> "PPT/电脑大屏采集卡 · 通常无音频，做字幕或抽音频建议选教师机位"
        6 -> "电子白板/黑板机位 · 通常无音频，做字幕或抽音频建议选教师机位"
        7 -> "多机位导播合成画面"
        else -> {
            val lower = stream.viewName.lowercase(Locale.ROOT)
            when {
                lower.contains("ppt") || lower.contains("采集卡") || lower.contains("大屏") ->
                    "PPT/电脑大屏采集卡 · 通常无音频，做字幕或抽音频建议选教师机位"
                lower.contains("白板") || lower.contains("黑板") || lower.contains("板书") ->
                    "电子白板/黑板机位 · 通常无音频，做字幕或抽音频建议选教师机位"
                lower.contains("教师") || lower.contains("老师") ->
                    "教师机位 · 讲台视角（含课堂音频）"
                lower.contains("学生") ->
                    "学生机位 · 教室学生视角"
                else -> null
            }
        }
    }
    return if (base != null) {
        if (ivsId != null) "$base · 通道 #$ivsId" else base
    } else {
        "来源: ${stream.source} · ${stream.fullUrl.substringBefore('?')}"
    }
}

private val WEEK_TAG_RE = Regex("""第\s*(\d+(?:\s*[-~～至到]\s*\d+)?|[一二三四五六七八九十百]+)\s*周""")
private val SECTION_TAG_RE = Regex("""第\s*(\d+(?:\s*[-~～至到]\s*\d+)?|[一二三四五六七八九十百]+)\s*节""")
private val BARE_SECTION_RANGE_RE = Regex("""(?<!\d)(\d+\s*[-~～至到]\s*\d+)\s*节""")

private fun normalizeRangeToken(raw: String): String =
    raw.replace(Regex("""[\s~～至到]+"""), "-").trim()

fun extractWeekSectionParts(vararg sources: String?): Pair<String, String> {
    var week = ""
    var section = ""
    for (src in sources) {
        val text = src?.trim().orEmpty()
        if (text.isEmpty()) continue
        if (week.isEmpty()) {
            WEEK_TAG_RE.find(text)?.let { m ->
                week = "第${normalizeRangeToken(m.groupValues[1])}周"
            }
        }
        if (section.isEmpty()) {
            val secMatch = SECTION_TAG_RE.find(text) ?: BARE_SECTION_RANGE_RE.find(text)
            if (secMatch != null) {
                section = "第${normalizeRangeToken(secMatch.groupValues[1])}节"
            }
        }
        if (week.isNotEmpty() && section.isNotEmpty()) break
    }
    return week to section
}

fun extractWeekSectionTag(vararg sources: String?): String {
    val (week, section) = extractWeekSectionParts(*sources)
    return listOf(week, section).filter { it.isNotEmpty() }.joinToString("_")
}

fun buildLiveExportBaseName(
    courseTitle: String?,
    fallbackTitle: String,
    vararg episodeHints: String?
): String {
    val cleanTitle = TranscriptSanitizer.cleanExportTitle(courseTitle).ifBlank { fallbackTitle }
    val (week, section) = extractWeekSectionParts(*episodeHints)
    val parts = mutableListOf(cleanTitle)
    if (week.isNotEmpty() && !cleanTitle.contains(week)) {
        parts.add(week)
    }
    if (section.isNotEmpty() && !cleanTitle.contains(section)) {
        parts.add(section)
    }
    return sanitizeFilename(parts.joinToString("_"), maxLen = 68)
}

fun buildLiveExportFilename(
    courseTitle: String?,
    fallbackTitle: String,
    suffix: String,
    extension: String,
    vararg episodeHints: String?
): String {
    val base = buildLiveExportBaseName(courseTitle, fallbackTitle, *episodeHints)
    val cleanSuffix = suffix.trim().trimStart('_')
    val cleanExt = extension.trim().trimStart('.').lowercase(Locale.ROOT)
    val stem = if (cleanSuffix.isNotEmpty()) "${base}_${cleanSuffix}" else base
    val safeStem = sanitizeFilename(stem, maxLen = 88)
    return if (cleanExt.isNotEmpty()) "$safeStem.$cleanExt" else safeStem
}

fun sanitizeFilename(raw: String, maxLen: Int = 80): String {
    val cleaned = raw
        .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .ifEmpty { "usst_live_course" }
    return if (cleaned.length > maxLen) cleaned.substring(0, maxLen).trim() else cleaned
}

fun isPlaybackRoute(rawUrl: String?): Boolean {
    val u = rawUrl?.lowercase(Locale.ROOT).orEmpty()
    if (!u.contains("live.usst.edu.cn")) return false
    if (u.contains("/videolist") || u.contains("/livelist")) return false
    return u.contains("/play-video") || u.contains("/play-live") || u.contains("/play-center")
}

fun isLiveAuthOrBootstrapUrl(rawUrl: String?): Boolean {
    val u = rawUrl?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (u.isEmpty() || u == "about:blank") return true
    return u.contains("/authserver/") ||
        u.contains("login") ||
        u.contains("ticket=") ||
        (u.contains("cas") && u.contains("service=")) ||
        u.contains("/oauth2/authorize") ||
        u.contains("type=cas")
}

fun resolveLiveResourceHomeUrl(rawUrl: String?): String {
    val u = rawUrl?.lowercase(Locale.ROOT).orEmpty()
    return if (u.contains("jy-mobile-resourcemanage-ui")) {
        "https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/liveList"
    } else {
        "https://live.usst.edu.cn/jy-application-resourcemanage-ui/"
    }
}

fun computeStepsBackToLiveResourceHome(historyUrls: List<String>, currentIndex: Int): Int {
    if (currentIndex !in 1 until historyUrls.size) return 0
    for (i in currentIndex - 1 downTo 0) {
        val url = historyUrls[i]
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.contains("live.usst.edu.cn")) continue
        if (isLiveAuthOrBootstrapUrl(url)) continue
        if (isPlaybackRoute(url)) continue
        return i - currentIndex
    }
    return 0
}

fun normalizeRouteKey(rawUrl: String?): String = rawUrl?.trim().orEmpty()

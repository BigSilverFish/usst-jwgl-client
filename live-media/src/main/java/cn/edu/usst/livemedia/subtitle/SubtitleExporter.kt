package cn.edu.usst.livemedia.subtitle

import cn.edu.usst.livemedia.model.TranscriptCue
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max

data class TranscriptMeta(
    val title: String = "",
    val episode: String = "",
    val teacher: String = "",
    val classroom: String = "",
    val exportedAt: String = ""
)

object SubtitleExporter {

    private fun splitMs(ms: Long): IntArray {
        val safe = max(0L, ms)
        val hours = (safe / 3_600_000L).toInt()
        val mins = ((safe % 3_600_000L) / 60_000L).toInt()
        val secs = ((safe % 60_000L) / 1000L).toInt()
        val millis = (safe % 1000L).toInt()
        return intArrayOf(hours, mins, secs, millis)
    }

    fun formatSrtTimestamp(ms: Long): String {
        val (h, m, s, mil) = splitMs(ms)
        return "%02d:%02d:%02d,%03d".format(h, m, s, mil)
    }

    fun formatVttTimestamp(ms: Long): String {
        val (h, m, s, mil) = splitMs(ms)
        return "%02d:%02d:%02d.%03d".format(h, m, s, mil)
    }

    fun formatClockTime(ms: Long): String {
        val (h, m, s, _) = splitMs(ms)
        return if (h > 0) "%02d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun parseClockStringToMs(raw: String?): Long? {
        val parts = raw?.trim()?.split(':')?.mapNotNull { it.toLongOrNull() } ?: return null
        return when (parts.size) {
            2 -> {
                val (m, s) = parts
                if (m < 0 || s !in 0..59) null else (m * 60L + s) * 1000L
            }
            3 -> {
                val (h, m, s) = parts
                if (h < 0 || m !in 0..59 || s !in 0..59) null else (h * 3600L + m * 60L + s) * 1000L
            }
            else -> null
        }
    }

    fun exportToSrt(cues: List<TranscriptCue>): String {
        if (cues.isEmpty()) return ""
        return cues.mapIndexed { idx, cue ->
            val start = formatSrtTimestamp(cue.startMs)
            val end = formatSrtTimestamp(max(cue.endMs, cue.startMs + 500L))
            "${idx + 1}\n$start --> $end\n${cue.text.trim()}"
        }.joinToString("\n\n") + "\n"
    }

    fun exportToVtt(cues: List<TranscriptCue>): String {
        if (cues.isEmpty()) return "WEBVTT\n\n"
        val body = cues.map { cue ->
            val start = formatVttTimestamp(cue.startMs)
            val end = formatVttTimestamp(max(cue.endMs, cue.startMs + 500L))
            "$start --> $end\n${cue.text.trim()}"
        }.joinToString("\n\n")
        return "WEBVTT\n\n$body\n"
    }

    fun exportToTxt(cues: List<TranscriptCue>, meta: TranscriptMeta = TranscriptMeta()): String {
        val lines = mutableListOf<String>()
        val safeTitle = TranscriptSanitizer.cleanExportTitle(meta.title)
        if (safeTitle.isNotBlank()) lines.add("课程: $safeTitle")
        if (meta.episode.isNotBlank()) lines.add("课节: ${meta.episode.trim()}")
        if (meta.teacher.isNotBlank()) lines.add("教师: ${meta.teacher}")
        if (meta.exportedAt.isNotBlank()) lines.add("导出时间: ${meta.exportedAt}")
        if (lines.isNotEmpty()) lines.add("")
        for (cue in cues) {
            val txt = cue.text.trim()
            if (txt.isNotEmpty()) lines.add("[${formatClockTime(cue.startMs)}] $txt")
        }
        return if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"
    }

    fun exportToMarkdown(cues: List<TranscriptCue>, meta: TranscriptMeta = TranscriptMeta()): String {
        val safeTitle = TranscriptSanitizer.cleanExportTitle(meta.title).ifBlank { "课程逐字稿笔记" }
        val lines = mutableListOf("# $safeTitle")
        val metaParts = mutableListOf<String>()
        if (meta.episode.isNotBlank()) metaParts.add("**课节**: ${meta.episode.trim()}")
        if (meta.teacher.isNotBlank()) metaParts.add("**授课教师**: ${meta.teacher}")
        if (meta.classroom.isNotBlank()) metaParts.add("**教室**: ${meta.classroom}")
        if (meta.exportedAt.isNotBlank()) metaParts.add("**导出时间**: ${meta.exportedAt}")
        if (metaParts.isNotEmpty()) {
            lines.add("")
            lines.add(metaParts.joinToString(" · "))
        }
        lines.add("")
        lines.add("## 课堂实录")
        lines.add("")
        for (cue in cues) {
            val txt = cue.text.trim()
            if (txt.isNotEmpty()) lines.add("- `${formatClockTime(cue.startMs)}` $txt")
        }
        return lines.joinToString("\n") + "\n"
    }

    /**
     * Binary search for the active cue at [timeMs]. Assumes cues are ordered by startMs.
     */
    fun findCueAtTime(cues: List<TranscriptCue>, timeMs: Long): TranscriptCue? {
        if (cues.isEmpty() || timeMs < 0L) return null
        var lo = 0
        var hi = cues.lastIndex
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= timeMs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate < 0) return null
        val cue = cues[candidate]
        val effectiveEnd = max(cue.endMs, cue.startMs + 800L)
        return if (timeMs <= effectiveEnd + 150L) cue else null
    }

    fun parseFlexibleMs(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return 0L
        s.toDoubleOrNull()?.let { num ->
            return if (s.contains('.') || num < 100_000.0) (num * 1000.0).toLong() else num.toLong()
        }
        val norm = s.replace(',', '.')
        val m = Regex("""^(?:(\d+):)?(\d{1,2}):(\d{1,2})(?:\.(\d{1,3}))?$""").find(norm) ?: return 0L
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLongOrNull() ?: 0L
        val sec = m.groupValues[3].toLongOrNull() ?: 0L
        val msStr = m.groupValues[4].padEnd(3, '0')
        val ms = msStr.toLongOrNull() ?: 0L
        return ((h * 3600L) + (min * 60L) + sec) * 1000L + ms
    }

    fun parseSubtitleText(rawText: String, formatHint: String = ""): List<TranscriptCue> {
        val clean = rawText.removePrefix("\uFEFF").trim()
        if (clean.isEmpty()) return emptyList()

        if (formatHint == "json" || clean.startsWith("[") || clean.startsWith("{")) {
            runCatching {
                val arr: JSONArray? = if (clean.startsWith("[")) {
                    JSONArray(clean)
                } else {
                    val obj = JSONObject(clean)
                    obj.optJSONArray("cues")
                        ?: obj.optJSONArray("list")
                        ?: obj.optJSONObject("data")?.optJSONArray("list")
                        ?: obj.optJSONObject("data")?.optJSONArray("records")
                }
                if (arr != null) {
                    val out = mutableListOf<TranscriptCue>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val text = (item.optString("text").ifBlank {
                            item.optString("content").ifBlank {
                                item.optString("asrText").ifBlank { item.optString("sentence") }
                            }
                        }).trim()
                        if (text.isEmpty()) continue
                        val startRaw = item.opt("startTime")?.toString()
                            ?: item.opt("beginTime")?.toString()
                            ?: item.opt("startMs")?.toString()
                            ?: item.opt("bg")?.toString()
                        val endRaw = item.opt("endTime")?.toString()
                            ?: item.opt("endMs")?.toString()
                            ?: item.opt("ed")?.toString()
                        val startMs = parseFlexibleMs(startRaw)
                        val endMs = max(startMs + 500L, parseFlexibleMs(endRaw))
                        out.add(TranscriptCue(UUID.randomUUID().toString(), startMs, endMs, text, "platform"))
                    }
                    return out.sortedBy { it.startMs }
                }
            }
        }

        val normalized = clean.replace("\r\n", "\n").replace("\r", "\n")
        val blocks = normalized.split(Regex("""\n{2,}"""))
        val cues = mutableListOf<TranscriptCue>()
        for (block in blocks) {
            val lines = block.split('\n').map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            if (lines[0].startsWith("WEBVTT") || lines[0].startsWith("NOTE") || lines[0].startsWith("STYLE")) continue
            val timeIdx = lines.indexOfFirst { it.contains("-->") }
            if (timeIdx < 0) continue
            val parts = lines[timeIdx].split("-->")
            if (parts.size < 2) continue
            val startMs = parseFlexibleMs(parts[0])
            val endRaw = parts[1].trim().split(Regex("""\s+"""))[0]
            val endMs = max(startMs, parseFlexibleMs(endRaw))
            val text = lines.drop(timeIdx + 1).joinToString("\n")
                .replace(Regex("""<[^>]+>"""), "")
                .trim()
            if (text.isNotEmpty()) {
                cues.add(TranscriptCue(UUID.randomUUID().toString(), startMs, max(endMs, startMs + 500L), text, "platform"))
            }
        }
        return cues.sortedBy { it.startMs }
    }
}

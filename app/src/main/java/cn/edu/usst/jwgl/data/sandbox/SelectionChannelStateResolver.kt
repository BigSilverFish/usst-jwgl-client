package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.model.SelectionContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 选课通道四态与时间区间解析工具（纯函数，无后台调度或自动提交逻辑）。
 */
object SelectionChannelStateResolver {

    private val SHANGHAI_TZ: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")
    private val DATE_TIME_REGEX = Regex("""(\d{4}[-/]\d{1,2}[-/]\d{1,2}\s+\d{1,2}:\d{2}(?::\d{2})?)""")
    private val LOCAL_DATE_PATTERNS = listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm"
    )

    fun parseFlexibleDateTimeMillis(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) return null
        for (pattern in LOCAL_DATE_PATTERNS) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = SHANGHAI_TZ
                    isLenient = false
                }
                val parsed = sdf.parse(text)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun formatShortDateTime(millis: Long): String {
        if (millis <= 0L) return ""
        val sdf = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = SHANGHAI_TZ
        }
        return sdf.format(Date(millis))
    }

    /**
     * 判定选课通道四态（CLOSED / PREVIEW_ONLY / DROP_ONLY / OPEN_SELECTABLE）。
     */
    fun resolveChannelState(
        selCtx: SelectionContext?,
        serverNowMs: Long = System.currentTimeMillis(),
        rules: SandboxRulesConfig? = null
    ): SelectionChannelState {
        if (selCtx == null || selCtx.categories.isEmpty()) {
            return SelectionChannelState.CLOSED
        }
        val firstDisplay = selCtx.categories.firstOrNull()?.displayParams.orEmpty()
        val xszxzt = selCtx.indexParams["xszxzt"]?.trim()?.takeIf { it.isNotBlank() }
            ?: firstDisplay["xszxzt"]?.trim().orEmpty()
        val sfkxk = selCtx.indexParams["sfkxk"]?.trim()?.takeIf { it.isNotBlank() }
            ?: firstDisplay["sfkxk"]?.trim().orEmpty()
        val iskxk = selCtx.indexParams["iskxk"]?.trim()?.takeIf { it.isNotBlank() }
            ?: firstDisplay["iskxk"]?.trim().orEmpty()
        val sfktk = selCtx.indexParams["sfktk"]?.trim()?.takeIf { it.isNotBlank() }
            ?: firstDisplay["sfktk"]?.trim().orEmpty()
        val round = selCtx.roundName.trim()

        if (round.contains("只退不选") ||
            round.contains("仅退选") ||
            round.contains("退选期") ||
            round.contains("中期退") ||
            ((sfkxk == "0" || iskxk == "0") && sfktk == "1")
        ) {
            return SelectionChannelState.DROP_ONLY
        }

        if (xszxzt == "0" || sfkxk == "0" ||
            round.contains("预览") || round.contains("不可选") || round.contains("未开始")
        ) {
            return SelectionChannelState.PREVIEW_ONLY
        }

        val effectiveNowMs = parseFlexibleDateTimeMillis(selCtx.indexParams["currentsj"]) ?: serverNowMs
        val startMs = parseSelectionTimeRange(selCtx.timeRange).first
            ?: parseFlexibleDateTimeMillis(
                selCtx.indexParams["kssj"]?.takeIf { it.isNotBlank() }
                    ?: selCtx.indexParams["xkkssj"]?.takeIf { it.isNotBlank() }
                    ?: firstDisplay["xkkssj"]?.takeIf { it.isNotBlank() }
                    ?: firstDisplay["kssj"]
            )
        if (startMs != null && effectiveNowMs < startMs) {
            return SelectionChannelState.PREVIEW_ONLY
        }

        val dropWindow = rules?.dropOnlyDailyWindow
        if (dropWindow?.enabled == true) {
            val startStr = dropWindow.startTime.orEmpty().ifBlank { "23:00" }
            val endStr = dropWindow.endTime.orEmpty().ifBlank { "06:00" }
            if (isWithinDailyWindow(effectiveNowMs, startStr, endStr)) {
                return SelectionChannelState.DROP_ONLY
            }
        }
        return SelectionChannelState.OPEN_SELECTABLE
    }

    /**
     * 判断给定时间戳在目标时区下是否落在每日时间段 [startHHmm, endHHmm) 内（支持跨午夜如 23:00 -> 06:00）。
     */
    fun isWithinDailyWindow(
        timeMs: Long,
        startHHmm: String,
        endHHmm: String,
        timeZoneId: String = "Asia/Shanghai"
    ): Boolean {
        val startMin = parseHHmmMinutes(startHHmm) ?: return false
        val endMin = parseHHmmMinutes(endHHmm) ?: return false
        if (startMin == endMin) return false
        val cal = Calendar.getInstance(TimeZone.getTimeZone(timeZoneId)).apply {
            timeInMillis = timeMs
        }
        val curMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return if (startMin < endMin) {
            curMin in startMin until endMin
        } else {
            curMin >= startMin || curMin < endMin
        }
    }

    private fun parseHHmmMinutes(raw: String): Int? {
        val parts = raw.trim().split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /**
     * 解析教务页面下发的个人选课时段字符串，返回 (开始时间, 结束时间)
     */
    fun parseSelectionTimeRange(timeRange: String?): Pair<Long?, Long?> {
        val text = timeRange.orEmpty().trim()
        if (text.isBlank()) return null to null
        val matches = DATE_TIME_REGEX.findAll(text).map { it.groupValues[1] }.toList()
        if (matches.isEmpty()) return null to null
        val startMs = parseFlexibleDateTimeMillis(matches.firstOrNull())
        val endMs = if (matches.size >= 2) parseFlexibleDateTimeMillis(matches[1]) else null
        return startMs to endMs
    }
}

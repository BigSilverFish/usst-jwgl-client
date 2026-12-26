package cn.edu.usst.jwgl.util

/**
 * 正方教务多时段课程时间（sksj）与地点（jxdd）清洗与紧凑化格式化工具（纯 Kotlin，无 Android 依赖）。
 *
 * - 入口清洗：去除 `<br/>` / HTML 标签与 `&nbsp;` 等实体，时间以 `; ` 分隔，地点全相同时去重，
 *   不同地点保留位置顺序以兼容 [cn.edu.usst.jwgl.data.model.SandboxSlot.parseFromSelectionSchedule]。
 * - 展示格式化：自动折叠多天完全相同的节次/周次（如 周一~周五 第1-4,6-9节{20周}），地点去重用 ` / ` 拼接。
 */
object SelectionScheduleFormatter {

    private val BR_REGEX = Regex("""<\s*br\s*/?\s*>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val SEGMENT_SPLIT_REGEX = Regex("""[;；\r\n]+""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t\u00A0]+""")
    private val DAY_PREFIX_REGEX = Regex("""^(?:星期|周)([一二三四五六日天])\s*(.+)$""")

    private val DAY_CHAR_TO_NUM = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )

    private fun dayChar(dayNum: Int): String = when (dayNum) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        7 -> "日"
        else -> ""
    }

    private fun stripHtmlAndSplit(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val replaced = BR_REGEX.replace(raw, ";")
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
        val stripped = HTML_TAG_REGEX.replace(replaced, "")
        return stripped.split(SEGMENT_SPLIT_REGEX)
            .map { MULTI_SPACE_REGEX.replace(it.trim(), " ") }
            .filter { it.isNotEmpty() }
    }

    fun sanitizeScheduleTime(raw: String): String {
        val parts = stripHtmlAndSplit(raw)
        return parts.joinToString("; ")
    }

    fun sanitizeLocation(raw: String): String {
        val parts = stripHtmlAndSplit(raw)
        if (parts.isEmpty()) return ""
        return if (parts.distinct().size == 1) {
            parts.first()
        } else {
            parts.joinToString("; ")
        }
    }

    fun formatLocationForDisplay(raw: String, fallback: String = "待定"): String {
        val distinct = stripHtmlAndSplit(raw).distinct()
        return if (distinct.isEmpty()) fallback else distinct.joinToString(" / ")
    }

    fun formatScheduleForDisplay(raw: String, fallback: String = "时段待定"): String {
        val segments = stripHtmlAndSplit(raw).distinct()
        if (segments.isEmpty()) return fallback
        if (segments.size == 1) return segments.first()

        // LinkedHashMap 保持首次出现顺序；key = 去掉星期前缀后的节次周次尾巴
        val tailGroups = linkedMapOf<String, Pair<MutableList<Int>, MutableList<String>>>()
        val orderedItems = mutableListOf<Any>() // String(原样保留) 或 Pair<String, Unit>(占位键)
        val seenTailKeys = mutableSetOf<String>()

        for (seg in segments) {
            val match = DAY_PREFIX_REGEX.find(seg)
            if (match != null) {
                val dayNum = DAY_CHAR_TO_NUM[match.groupValues[1]]
                val tail = match.groupValues[2].trim()
                if (dayNum != null && tail.isNotEmpty()) {
                    val group = tailGroups.getOrPut(tail) { mutableListOf<Int>() to mutableListOf<String>() }
                    if (dayNum !in group.first) {
                        group.first.add(dayNum)
                        group.second.add(seg)
                    }
                    if (seenTailKeys.add(tail)) {
                        orderedItems.add(tail to Unit)
                    }
                    continue
                }
            }
            orderedItems.add(seg)
        }

        val rendered = orderedItems.map { item ->
            if (item is String) {
                item
            } else {
                @Suppress("UNCHECKED_CAST")
                val tail = (item as Pair<String, Unit>).first
                val (rawDays, originals) = tailGroups.getValue(tail)
                if (rawDays.size == 1) {
                    originals.first()
                } else {
                    val sortedDays = rawDays.sorted()
                    val isConsecutive = sortedDays.size >= 3 &&
                        sortedDays.last() - sortedDays.first() + 1 == sortedDays.size
                    if (isConsecutive) {
                        "周${dayChar(sortedDays.first())}~周${dayChar(sortedDays.last())} $tail"
                    } else {
                        "周${sortedDays.joinToString("/") { dayChar(it) }} $tail"
                    }
                }
            }
        }
        return rendered.joinToString("；")
    }
}

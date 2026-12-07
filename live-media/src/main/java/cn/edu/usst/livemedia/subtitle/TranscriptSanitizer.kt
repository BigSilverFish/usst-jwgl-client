package cn.edu.usst.livemedia.subtitle

object TranscriptSanitizer {

    private val PLACEHOLDER_TITLE_RE = Regex(
        """^(智慧教学|资源管理|课程直播列表.*|课程点播列表.*|课程点播|直播|点播|usst_course)$""",
        RegexOption.IGNORE_CASE
    )

    // Non-digit unit repeated >= 4 consecutive times (catches "砰！砰！砰！..." without breaking "10000")
    private val REPETITION_LOOP_RE = Regex("""([^\d\r\n]{1,14}?)\1{3,}""")

    private val PURE_PUNCT_RE = Regex("""[\s，,。.！!？?、；;：:~—\-…·"'“”‘’()（）\[\]【】]+""")

    private val LEGACY_META_ECHO_RE = Regex("""^(?:课程|术语)[：:].{1,80}$""")

    private val LEGACY_META_PREFIX_RE = Regex("""^(?:课程|术语)[：:][^，,。.！!？?\s]+[，,。.！!？?\s]+""")

    private val FILLER_NOISE_RE = Regex(
        """^[嗯啊哦喔哎呃额唔哼哈砰啪咔咚叮喂嘶呼嘘咳]{1,4}$"""
    )

    fun cleanExportTitle(rawTitle: String?): String {
        val clean = rawTitle?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        if (PLACEHOLDER_TITLE_RE.matches(clean) || clean.endsWith(" - 资源管理")) return ""
        return clean
    }

    fun buildAsrPrompt(courseTitle: String?, hotwords: String?): String {
        val parts = mutableListOf<String>()
        val seen = linkedSetOf<String>()
        val cleanTitle = cleanExportTitle(courseTitle)
        if (cleanTitle.isNotEmpty() && seen.add(cleanTitle)) {
            parts.add(cleanTitle)
        }
        hotwords.orEmpty()
            .split(Regex("""[，,\n、]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { word ->
                if (seen.add(word)) parts.add(word)
            }
        val combined = parts.joinToString("，")
        return if (combined.length > 300) combined.substring(0, 300) else combined
    }

    fun cleanAsrText(rawText: String?, durationMs: Long = 0L, prompt: String = ""): String {
        var text = rawText.orEmpty().replace(Regex("""\s+"""), " ").trim()
        if (text.isEmpty()) return ""

        // 0. Drop legacy metadata echoes ("课程：数字图像处理A。") and strip leaked prompt prefix before real speech
        if (LEGACY_META_ECHO_RE.matches(text)) {
            return ""
        }
        val legacyPrefix = LEGACY_META_PREFIX_RE.find(text)
        if (legacyPrefix != null) {
            val rest = text.substring(legacyPrefix.range.last + 1).trim()
            if (rest.replace(PURE_PUNCT_RE, "").length >= 4) {
                text = rest
            }
        }

        val promptStr = prompt.trim()
        val promptCompact = promptStr.replace(PURE_PUNCT_RE, "")
        if (promptStr.isNotEmpty() && promptCompact.length >= 3) {
            val exactPrefixRe = Regex("""^${Regex.escape(promptStr)}[，,。.！!？?;；：:\s]+""")
            val prefixMatch = exactPrefixRe.find(text)
            if (prefixMatch != null) {
                val rest = text.substring(prefixMatch.range.last + 1).trim()
                if (rest.replace(PURE_PUNCT_RE, "").length >= 4) {
                    text = rest
                }
            }
        }

        // 1. Repetition loop guard
        val match = REPETITION_LOOP_RE.find(text)
        if (match != null) {
            val matchedLen = match.value.length
            val prefix = text.substring(0, match.range.first).trim()
            val totalNonSpace = text.count { !it.isWhitespace() }.coerceAtLeast(1)
            val loopNonSpace = match.value.count { !it.isWhitespace() }
            val prefixCompactLen = prefix.replace(PURE_PUNCT_RE, "").length
            if (matchedLen >= 6 && (loopNonSpace * 100 >= totalNonSpace * 65 || prefixCompactLen < 4)) {
                return ""
            }
            if (prefix.isNotEmpty()) {
                text = prefix.replace(Regex("""[，,、；;：:\s]+$"""), "").trim()
            }
        }

        // 2. Prompt echo guard on silent/low-SNR segments
        val compact = text.replace(PURE_PUNCT_RE, "")
        if (compact.isEmpty()) return ""

        if (promptCompact.length >= 3) {
            if (compact == promptCompact) {
                return ""
            }
            val rawTokens = promptStr.split(Regex("""[，,、；;：:\s]+"""))
                .map { it.replace(PURE_PUNCT_RE, "").trim() }
                .filter { it.length >= 2 }
            val stemSet = linkedSetOf<String>()
            for (token in rawTokens) {
                stemSet.add(token)
                val stem = token.replace(Regex("""[A-Za-z0-9ⅠⅡⅢ]+$"""), "").trim()
                if (stem.length >= 3) stemSet.add(stem)
            }
            val promptTokens = stemSet.sortedByDescending { it.length }
            if (promptTokens.isNotEmpty()) {
                var remainder = compact
                var matchedToken = false
                for (token in promptTokens) {
                    if (remainder.contains(token)) {
                        matchedToken = true
                        remainder = remainder.replace(token, "")
                    }
                }
                if (matchedToken && remainder.length <= 1) {
                    return ""
                }
            }
        }

        // 3. Duration-based density / low-diversity hallucination guard
        if (durationMs > 0L) {
            val maxChars = maxOf(45L, ((durationMs / 1000.0) * 14.0).toLong())
            if (compact.length > maxChars) {
                val uniqueCount = compact.toSet().size
                if (uniqueCount.toDouble() / compact.length.toDouble() < 0.22) {
                    return ""
                }
            }
        }

        // 4. Standalone filler / impact-noise guard ("嗯。", "啊，哎。", "砰！")
        if (FILLER_NOISE_RE.matches(compact)) {
            return ""
        }

        return text
    }
}

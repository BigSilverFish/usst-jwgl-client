package cn.edu.usst.jwgl.ui.ai

import cn.edu.usst.jwgl.data.model.ChaoXingCourseAttachment
import cn.edu.usst.jwgl.data.model.ChaoXingQuestionItem
import cn.edu.usst.jwgl.data.model.TronClassSubject
import cn.edu.usst.jwgl.data.model.TronClassUpload
import java.io.Serializable
import java.util.Locale

enum class AiTutorMode(val displayName: String) {
    GUIDED_HINT("思路启发"),
    FULL_EXPLANATION("完整解析")
}

enum class AiAttachmentSource {
    TRONCLASS,
    CHAOXING
}

data class AiAttachmentRef(
    val id: String,
    val name: String,
    val extension: String,
    val sizeBytes: Long = 0L,
    val source: AiAttachmentSource,
    val tronClassUploadId: Long = 0L,
    val chaoXingObjectId: String = ""
) : Serializable {
    val normalizedExt: String
        get() = extension.trim().trimStart('.').lowercase(Locale.ROOT)
            .ifBlank {
                name.substringBefore('?').substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
            }

    val isPdf: Boolean
        get() = normalizedExt == "pdf"

    val isSupported: Boolean
        get() = normalizedExt in QuestionPromptBuilder.SUPPORTED_ATTACHMENT_EXTENSIONS ||
            (source == AiAttachmentSource.CHAOXING && normalizedExt in setOf("doc", "ppt"))
}

data class AiQuestionPayload(
    val cacheKey: String,
    val courseName: String = "",
    val questionLabel: String = "",
    val typeName: String = "",
    val stemText: String,
    val optionsText: List<String> = emptyList(),
    val myAnswerText: String = "",
    val correctAnswerText: String = "",
    val isReviewMode: Boolean = false,
    val imageUrls: List<String> = emptyList(),
    val attachments: List<AiAttachmentRef> = emptyList()
) : Serializable

object QuestionPromptBuilder {

    val SUPPORTED_ATTACHMENT_EXTENSIONS = setOf(
        "pdf", "docx", "doc", "pptx",
        "txt", "md", "markdown", "csv", "json", "xml", "yaml", "yml",
        "py", "c", "h", "cpp", "hpp", "java", "kt", "js", "ts", "html", "css", "sql", "m", "sh",
        "png", "jpg", "jpeg", "webp", "bmp"
    )

    fun fromTronClassUploads(uploads: List<TronClassUpload>): List<AiAttachmentRef> =
        uploads.mapNotNull { u ->
            val ext = u.getExtension()
            if (u.type.equals("video", ignoreCase = true) || ext in setOf("mp4", "mkv", "avi", "mov", "flv", "mp3", "wav", "m4a")) {
                null
            } else {
                AiAttachmentRef(
                    id = "tc_u_${u.id}",
                    name = u.name?.takeIf { it.isNotBlank() } ?: "附件_${u.id}",
                    extension = ext,
                    sizeBytes = u.size,
                    source = AiAttachmentSource.TRONCLASS,
                    tronClassUploadId = u.id
                )
            }
        }

    fun fromChaoXingAttachments(list: List<ChaoXingCourseAttachment>): List<AiAttachmentRef> =
        list.filter { !it.isVideo }.map { att ->
            val ext = att.resolveExtension()
            AiAttachmentRef(
                id = "cx_a_${att.objectId}",
                name = att.name.ifBlank { "附件_${att.objectId}" },
                extension = ext,
                sizeBytes = att.size,
                source = AiAttachmentSource.CHAOXING,
                chaoXingObjectId = att.objectId
            )
        }

    const val FOLLOWUP_EXAMPLE = "请结合这道题再举一个通俗易懂的具体例子帮助理解。"
    const val FOLLOWUP_DERIVATION = "请把关键公式、判断依据或分步推导过程展开写清楚。"
    const val FOLLOWUP_DISTRACTORS = "请逐一说明其他干扰项为什么不对，以及常见的易错陷阱。"

    private val HTML_BR_P_RE = Regex("""<\s*(?:br\s*/?|/p|/div|/li)\s*>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_RE = Regex("""<[^>]+>""")
    private val HTML_IMG_TAG_RE = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_ATTR_SRC_RE = Regex("""(?:src|data-src|data-original)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    fun extractImageUrls(vararg rawHtmls: String?): List<String> {
        val urls = LinkedHashSet<String>()
        for (html in rawHtmls) {
            if (html.isNullOrBlank()) continue
            for (imgMatch in HTML_IMG_TAG_RE.findAll(html)) {
                val tag = imgMatch.value
                val srcMatch = HTML_ATTR_SRC_RE.find(tag) ?: continue
                val raw = srcMatch.groupValues[1].trim()
                if (raw.isEmpty() || raw.startsWith("javascript:", ignoreCase = true)) continue
                val resolved = when {
                    raw.startsWith("data:image/", ignoreCase = true) -> raw
                    raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> raw
                    raw.startsWith("//") -> "https:$raw"
                    raw.startsWith("/") -> "https://1906.usst.edu.cn$raw"
                    else -> raw
                }
                val lower = resolved.lowercase()
                if (lower.endsWith(".svg") && (lower.contains("icon") || lower.contains("emoji"))) continue
                if (lower.contains("spacer.") || lower.contains("blank.gif") || lower.contains("/assets/icon")) continue
                urls.add(resolved)
            }
        }
        return urls.toList()
    }

    fun stripHtml(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(HTML_BR_P_RE, "\n")
            .replace(HTML_TAG_RE, "")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    fun fromTronClassSubject(
        courseName: String,
        subject: TronClassSubject,
        indexZeroBased: Int,
        userAnswerRaw: Any?,
        correctAnswerRaw: Any?,
        isReviewMode: Boolean
    ): AiQuestionPayload {
        val optionLetters = listOf("A", "B", "C", "D", "E", "F", "G", "H")
        val optionLines = subject.options.mapIndexed { idx, opt ->
            val label = optionLetters.getOrElse(idx) { "${idx + 1}" }
            "$label. ${stripHtml(opt.getCleanContent())}"
        }
        val imgUrls = extractImageUrls(
            subject.description,
            *subject.options.map { it.content }.toTypedArray()
        )
        return AiQuestionPayload(
            cacheKey = "tc_${subject.id}",
            courseName = courseName.trim(),
            questionLabel = "第 ${indexZeroBased + 1} 题",
            typeName = subject.getTypeName(),
            stemText = stripHtml(subject.getCleanTitle()),
            optionsText = optionLines,
            myAnswerText = formatTronClassAnswer(userAnswerRaw, subject),
            correctAnswerText = formatTronClassAnswer(correctAnswerRaw, subject),
            isReviewMode = isReviewMode,
            imageUrls = imgUrls
        )
    }

    private fun formatTronClassAnswer(raw: Any?, subject: TronClassSubject): String {
        if (raw == null) return ""
        val optionLetters = listOf("A", "B", "C", "D", "E", "F", "G", "H")
        val optIdToLabel = subject.options.mapIndexed { idx, opt ->
            opt.id.toString() to optionLetters.getOrElse(idx) { opt.id.toString() }
        }.toMap()

        return when (raw) {
            is Collection<*> -> raw.mapNotNull { item ->
                val s = item?.toString()?.trim().orEmpty()
                if (s.isEmpty()) null else optIdToLabel[s] ?: stripHtml(s)
            }.joinToString(", ")
            is Number -> {
                val idStr = raw.toLong().toString()
                optIdToLabel[idStr] ?: idStr
            }
            else -> {
                val s = raw.toString().trim()
                optIdToLabel[s] ?: stripHtml(s)
            }
        }
    }

    fun fromChaoXingQuestion(
        courseName: String,
        q: ChaoXingQuestionItem
    ): AiQuestionPayload {
        val stem = stripHtml(q.stemHtml).ifBlank { stripHtml(q.cleanStem) }
        val options = q.safeOptions().map { opt ->
            "${opt.letter}. ${stripHtml(opt.content)}"
        }
        val myAns = stripHtml(q.cleanMyAnswer).ifBlank {
            q.safeOptions().filter { it.isSelected }.joinToString(", ") { it.letter }
        }
        val correctAns = stripHtml(q.correctAnswer).ifBlank {
            q.safeOptions().filter { it.isCorrect }.joinToString(", ") { it.letter }
        }
        val isReview = q.correctAnswer.isNotBlank() || q.safeOptions().any { it.isCorrect } || q.explanation.isNotBlank()
        val imgUrls = extractImageUrls(
            q.stemHtml,
            *q.safeOptions().map { it.content }.toTypedArray()
        )
        val stableId = q.id.ifBlank { "${q.index}_${stem.hashCode()}" }
        return AiQuestionPayload(
            cacheKey = "cx_$stableId",
            courseName = courseName.trim(),
            questionLabel = "第 ${q.index} 题",
            typeName = q.typeName.ifBlank { "题目" },
            stemText = stem,
            optionsText = options,
            myAnswerText = myAns,
            correctAnswerText = correctAns,
            isReviewMode = isReview,
            imageUrls = imgUrls,
            attachments = fromChaoXingAttachments(q.teacherAttachments)
        )
    }

    fun fromHomeworkRequirement(
        courseName: String,
        homeworkId: String,
        homeworkTitle: String,
        requirementText: String,
        imageUrls: List<String> = emptyList(),
        attachments: List<AiAttachmentRef> = emptyList()
    ): AiQuestionPayload {
        val mergedImages = if (imageUrls.isNotEmpty()) {
            imageUrls.distinct()
        } else {
            extractImageUrls(requirementText)
        }
        return AiQuestionPayload(
            cacheKey = "hw_$homeworkId",
            courseName = courseName.trim(),
            questionLabel = homeworkTitle.trim().ifBlank { "作业题目" },
            typeName = "作业要求",
            stemText = stripHtml(requirementText),
            optionsText = emptyList(),
            isReviewMode = false,
            imageUrls = mergedImages,
            attachments = attachments
        )
    }

    fun buildInitialMessages(
        payload: AiQuestionPayload,
        mode: AiTutorMode,
        extraPrompt: String = "",
        attachmentTexts: List<Pair<String, String>> = emptyList(),
        totalAttachedImages: Int = payload.imageUrls.size
    ): List<Pair<String, String>> {
        val systemLines = mutableListOf(
            "你是一位耐心、严谨的高校课程学习辅导助教。请使用清晰、有条理的中文解答学生遇到的课堂作业或日常练习问题。",
            "请遵守以下规则：",
            "1. 请使用规范的 Markdown（标题、加粗、列表、表格）与标准 LaTeX 数学公式排版：行内公式使用 \$...\$，独立公式与矩阵使用 \$\$...\$\$（矩阵可用 \\begin{bmatrix}...\\end{bmatrix} 或 Markdown 表格对齐展示）。",
            "2. 严谨推导，不编造不存在的数据或题目条件。"
        )
        when (mode) {
            AiTutorMode.GUIDED_HINT -> {
                systemLines += "3. 当前为【轻量思路启发模式】：按「【核心考点】」「【解题切入点】」「【分步思考引导】」三段输出；重点引导思考路径与关键方法，不要直接生硬甩出孤立答案，让学生真正理解怎么做。"
            }
            AiTutorMode.FULL_EXPLANATION -> {
                systemLines += "3. 当前为【完整详细解析模式】：按「【核心考点】」「【逐步详细解析】」「【参考结论】」三段输出；给出完整推理过程、选项辨析（如为选择题）和最终参考结论。"
            }
        }
        if (payload.isReviewMode && (payload.myAnswerText.isNotBlank() || payload.correctAnswerText.isNotBlank())) {
            systemLines += "4. 本题已交卷，请额外诊断我的作答思路（如有偏差，指出错在哪里及如何避免）。"
        }
        if (totalAttachedImages > 0) {
            systemLines += "5. 本题附带了 $totalAttachedImages 张图片（题图或 PDF/文档页面）。请务必仔细识读图片中的文字、矩阵/表格数值、公式、红圈/箭头等视觉标记及图形结构，直接基于图内数据推理解答。"
        }
        if (attachmentTexts.isNotEmpty()) {
            systemLines += "6. 题目同时附带了解析后的附件文本/代码内容，请结合【附带附件文本内容】一并作答。"
        }
        if (extraPrompt.isNotBlank()) {
            systemLines += "用户补充要求：${extraPrompt.trim()}"
        }

        val userSb = StringBuilder()
        if (payload.courseName.isNotBlank()) {
            userSb.append("课程：").append(payload.courseName).append('\n')
        }
        if (payload.questionLabel.isNotBlank() || payload.typeName.isNotBlank()) {
            userSb.append("题号与题型：")
                .append(listOf(payload.questionLabel, payload.typeName).filter { it.isNotBlank() }.joinToString(" · "))
                .append('\n')
        }
        val effectiveStem = if ((payload.stemText.isBlank() || payload.stemText == "教师未提供文字说明") &&
            (totalAttachedImages > 0 || attachmentTexts.isNotEmpty())
        ) {
            "（题目内容见附带图片或附件，请先仔细读取附件内容再解答）"
        } else {
            payload.stemText
        }
        userSb.append("\n【题目内容】\n").append(effectiveStem).append('\n')
        if (payload.optionsText.isNotEmpty()) {
            userSb.append("\n【选项】\n")
            payload.optionsText.forEach { userSb.append(it).append('\n') }
        }
        if (attachmentTexts.isNotEmpty()) {
            userSb.append("\n【附带附件文本内容】\n")
            var remainingBudget = 28_000
            for ((attName, rawContent) in attachmentTexts) {
                val cleanText = rawContent.trim()
                if (cleanText.isEmpty() || remainingBudget <= 0) continue
                val takeCount = minOf(cleanText.length, 16_000, remainingBudget)
                val slice = if (takeCount < cleanText.length) {
                    cleanText.substring(0, takeCount) + "\n...(内容过长已截断)"
                } else {
                    cleanText
                }
                userSb.append("--- 附件：").append(attName).append(" ---\n")
                    .append(slice).append("\n\n")
                remainingBudget -= takeCount
            }
        }
        if (payload.isReviewMode) {
            if (payload.myAnswerText.isNotBlank()) {
                userSb.append("\n【我的作答】").append(payload.myAnswerText)
            }
            if (payload.correctAnswerText.isNotBlank()) {
                userSb.append("\n【参考/标准答案】").append(payload.correctAnswerText)
            }
        }

        return listOf(
            "system" to systemLines.joinToString("\n"),
            "user" to userSb.toString().trim()
        )
    }
}

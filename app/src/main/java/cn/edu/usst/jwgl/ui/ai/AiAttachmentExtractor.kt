package cn.edu.usst.jwgl.ui.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import cn.edu.usst.jwgl.data.local.TronClassCacheManager
import cn.edu.usst.jwgl.data.network.ChaoXingCourseDetailClient
import cn.edu.usst.jwgl.data.network.TronClassClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.min
import kotlin.math.roundToInt

data class ExtractedAttachment(
    val ref: AiAttachmentRef,
    val summary: String,
    val textContent: String = "",
    val imageDataUrls: List<String> = emptyList(),
    val totalPdfPages: Int = 0,
    val selectedPdfPages: List<Int> = emptyList(),
    val errorMessage: String? = null
)

object AiAttachmentExtractor {

    private const val TAG = "AiAttachmentExtractor"
    private const val AUTO_ATTACH_MAX_BYTES = 5L * 1024 * 1024
    private const val HARD_DOWNLOAD_LIMIT_BYTES = 25L * 1024 * 1024
    private const val ZIP_READ_LIMIT_BYTES = 20L * 1024 * 1024
    private const val DEFAULT_PDF_PAGE_LIMIT = 4
    private const val MAX_PDF_PAGE_SELECTION = 6

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "csv", "json", "xml", "yaml", "yml",
        "py", "c", "h", "cpp", "hpp", "java", "kt", "js", "ts", "html", "css", "sql", "m", "sh"
    )
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "bmp")

    private val AUTO_ATTACH_EXT_PRIORITY = mapOf(
        "pdf" to 0,
        "docx" to 1,
        "doc" to 2,
        "pptx" to 3,
        "md" to 4,
        "markdown" to 4,
        "txt" to 5
    )

    internal fun shouldAutoAttach(payload: AiQuestionPayload): AiAttachmentRef? {
        if (payload.attachments.isEmpty()) return null
        if (payload.imageUrls.isNotEmpty()) return null
        val stem = payload.stemText.trim()
        val stemNeedsAttachment = stem.isEmpty() ||
            stem == "教师未提供文字说明" ||
            stem.length <= 80 ||
            stem.contains("附件")
        if (!stemNeedsAttachment) return null
        return payload.attachments
            .filter { att -> att.isSupported && (att.sizeBytes <= 0L || att.sizeBytes <= AUTO_ATTACH_MAX_BYTES) }
            .minByOrNull { att -> AUTO_ATTACH_EXT_PRIORITY[att.normalizedExt] ?: 20 }
    }

    internal fun parsePageRange(raw: String, totalPages: Int, maxPages: Int = MAX_PDF_PAGE_SELECTION): List<Int> {
        if (totalPages <= 0) return emptyList()
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) {
            return (1..minOf(DEFAULT_PDF_PAGE_LIMIT, totalPages)).toList()
        }
        val picked = LinkedHashSet<Int>()
        val tokens = cleaned.split(',', '，', ';', '；', ' ')
        for (tok in tokens) {
            val part = tok.trim()
            if (part.isEmpty()) continue
            if (part.contains('-')) {
                val bounds = part.split('-', limit = 2)
                val start = bounds[0].trim().toIntOrNull()
                val end = bounds.getOrNull(1)?.trim()?.toIntOrNull()
                if (start != null && end != null) {
                    val lo = minOf(start, end).coerceIn(1, totalPages)
                    val hi = maxOf(start, end).coerceIn(1, totalPages)
                    for (p in lo..hi) {
                        picked.add(p)
                        if (picked.size >= maxPages) return picked.toList()
                    }
                }
            } else {
                val single = part.toIntOrNull()
                if (single != null) {
                    picked.add(single.coerceIn(1, totalPages))
                    if (picked.size >= maxPages) return picked.toList()
                }
            }
        }
        return if (picked.isEmpty()) {
            (1..minOf(DEFAULT_PDF_PAGE_LIMIT, totalPages)).toList()
        } else {
            picked.toList()
        }
    }

    internal fun extractPlainText(bytes: ByteArray, maxChars: Int = 16_000): String {
        if (bytes.isEmpty()) return ""
        val decoded = try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Throwable) {
            runCatching {
                String(bytes, Charset.forName("GBK"))
            }.getOrElse {
                String(bytes, StandardCharsets.UTF_8)
            }
        }
        val clean = decoded.replace("\uFEFF", "").replace("\r\n", "\n").trim()
        return if (clean.length > maxChars) {
            clean.substring(0, maxChars) + "\n...(内容过长已截断)"
        } else {
            clean
        }
    }

    internal fun extractDocxFromStream(
        input: InputStream,
        maxChars: Int = 16_000,
        maxMediaImages: Int = 3
    ): Pair<String, List<ByteArray>> {
        var documentXml: String? = null
        val mediaImages = ArrayList<ByteArray>()
        var totalRead = 0L

        ZipInputStream(input.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val name = entry.name
                    when {
                        name == "word/document.xml" -> {
                            val entryBytes = readZipEntryBounded(zis, 4L * 1024 * 1024)
                            totalRead += entryBytes.size
                            documentXml = String(entryBytes, StandardCharsets.UTF_8)
                        }
                        name.startsWith("word/media/", ignoreCase = true) &&
                            mediaImages.size < maxMediaImages &&
                            isMediaImageEntry(name) -> {
                            val imgBytes = readZipEntryBounded(zis, 4L * 1024 * 1024)
                            totalRead += imgBytes.size
                            if (imgBytes.isNotEmpty() && totalRead <= ZIP_READ_LIMIT_BYTES) {
                                mediaImages.add(imgBytes)
                            }
                        }
                    }
                }
                zis.closeEntry()
                if (totalRead > ZIP_READ_LIMIT_BYTES) break
            }
        }

        val xml = documentXml ?: return "" to mediaImages
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val sb = StringBuilder()
        val body = doc.selectFirst("w|body, body") ?: doc
        for (child in body.children()) {
            when (child.tagName().substringAfter(':').lowercase(Locale.ROOT)) {
                "p" -> {
                    val line = extractWordParagraphText(child)
                    if (line.isNotBlank()) {
                        sb.append(line).append('\n')
                    }
                }
                "tbl" -> {
                    val tableMd = extractWordTableMarkdown(child)
                    if (tableMd.isNotBlank()) {
                        sb.append('\n').append(tableMd).append('\n')
                    }
                }
                else -> {
                    val fallback = extractWordParagraphText(child)
                    if (fallback.isNotBlank()) {
                        sb.append(fallback).append('\n')
                    }
                }
            }
            if (sb.length >= maxChars) break
        }
        val text = sb.toString().replace(Regex("""\n{3,}"""), "\n\n").trim()
        val capped = if (text.length > maxChars) {
            text.substring(0, maxChars) + "\n...(内容过长已截断)"
        } else {
            text
        }
        return capped to mediaImages
    }

    internal fun extractPptxFromStream(input: InputStream, maxChars: Int = 16_000): String {
        val slides = ArrayList<Pair<Int, String>>()
        val slidePattern = Regex("""^ppt/slides/slide(\d+)\.xml$""", RegexOption.IGNORE_CASE)
        var totalRead = 0L

        ZipInputStream(input.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val match = slidePattern.matchEntire(entry.name)
                if (!entry.isDirectory && match != null) {
                    val slideNum = match.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
                    val entryBytes = readZipEntryBounded(zis, 2L * 1024 * 1024)
                    totalRead += entryBytes.size
                    val xml = String(entryBytes, StandardCharsets.UTF_8)
                    val doc = Jsoup.parse(xml, "", Parser.xmlParser())
                    val textPieces = doc.select("a|t, t").map { it.text().trim() }.filter { it.isNotEmpty() }
                    if (textPieces.isNotEmpty()) {
                        slides.add(slideNum to textPieces.joinToString("\n"))
                    }
                }
                zis.closeEntry()
                if (totalRead > ZIP_READ_LIMIT_BYTES) break
            }
        }

        if (slides.isEmpty()) return ""
        val sb = StringBuilder()
        for ((num, body) in slides.sortedBy { it.first }) {
            sb.append("--- 第 ").append(num).append(" 页 ---\n").append(body).append("\n\n")
            if (sb.length >= maxChars) break
        }
        val text = sb.toString().trim()
        return if (text.length > maxChars) {
            text.substring(0, maxChars) + "\n...(内容过长已截断)"
        } else {
            text
        }
    }

    private fun extractWordParagraphText(element: Element): String {
        val sb = StringBuilder()
        for (node in element.allElements) {
            val tag = node.tagName().substringAfter(':').lowercase(Locale.ROOT)
            when (tag) {
                "t", "deltext" -> sb.append(node.text())
                "tab" -> sb.append('\t')
                "br", "cr" -> sb.append('\n')
            }
        }
        return sb.toString().trim()
    }

    private fun extractWordTableMarkdown(tableEl: Element): String {
        val rows = tableEl.children().filter { it.tagName().substringAfter(':').lowercase(Locale.ROOT) == "tr" }
        if (rows.isEmpty()) return ""
        val rowCells = rows.map { rowEl ->
            rowEl.children()
                .filter { it.tagName().substringAfter(':').lowercase(Locale.ROOT) == "tc" }
                .map { cellEl ->
                    cellEl.select("w|p, p")
                        .map { extractWordParagraphText(it) }
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                        .replace("|", "\\|")
                }
        }.filter { it.isNotEmpty() }
        if (rowCells.isEmpty()) return ""

        val cols = rowCells.maxOf { it.size }.coerceAtLeast(1)
        val sb = StringBuilder()
        for ((idx, cells) in rowCells.withIndex()) {
            val padded = (0 until cols).map { c -> cells.getOrElse(c) { "" } }
            sb.append("| ").append(padded.joinToString(" | ")).append(" |\n")
            if (idx == 0) {
                sb.append("| ").append((0 until cols).joinToString(" | ") { "---" }).append(" |\n")
            }
        }
        return sb.toString().trim()
    }

    private fun isMediaImageEntry(entryName: String): Boolean {
        val ext = entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in IMAGE_EXTENSIONS
    }

    private fun readZipEntryBounded(zis: ZipInputStream, maxEntryBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var readTotal = 0L
        while (true) {
            val r = zis.read(buf)
            if (r <= 0) break
            val allow = minOf(r.toLong(), maxEntryBytes - readTotal).toInt()
            if (allow > 0) {
                out.write(buf, 0, allow)
                readTotal += allow
            }
            if (readTotal >= maxEntryBytes) break
        }
        return out.toByteArray()
    }

    suspend fun extract(
        context: Context,
        ref: AiAttachmentRef,
        pdfPages: List<Int>? = null
    ): ExtractedAttachment = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (ref.sizeBytes > HARD_DOWNLOAD_LIMIT_BYTES) {
            return@withContext ExtractedAttachment(
                ref = ref,
                summary = "文件过大",
                errorMessage = "附件超过 25MB，建议先本地打开后截取关键页"
            )
        }

        val resolved = resolveLocalFile(appCtx, ref)
        if (resolved.isFailure) {
            val err = resolved.exceptionOrNull()?.message ?: "下载附件失败"
            return@withContext ExtractedAttachment(ref = ref, summary = "加载失败", errorMessage = err)
        }
        val (file, resolvedExt) = resolved.getOrThrow()
        if (!file.exists() || file.length() <= 0L) {
            return@withContext ExtractedAttachment(ref = ref, summary = "空文件", errorMessage = "附件文件为空")
        }
        if (file.length() > HARD_DOWNLOAD_LIMIT_BYTES) {
            return@withContext ExtractedAttachment(
                ref = ref,
                summary = "文件过大",
                errorMessage = "附件超过 25MB，暂不支持直接发送"
            )
        }

        val ext = resolvedExt.ifBlank { ref.normalizedExt }
        runCatching { Log.i(TAG, "Extracting ext=$ext size=${file.length()}B") }

        when {
            ext == "pdf" -> extractPdf(file, ref, pdfPages)
            ext == "docx" -> {
                val (txt, mediaList) = runCatching {
                    file.inputStream().use { extractDocxFromStream(it) }
                }.getOrElse { e ->
                    return@withContext ExtractedAttachment(
                        ref = ref,
                        summary = "解析失败",
                        errorMessage = "DOCX 解析异常：${e.message}"
                    )
                }
                val encodedImages = mediaList.mapNotNull { bytes ->
                    AiQuestionImageEncoder.encodeBytesAsDataUrl(bytes, maxEdgePx = 1024)
                }
                val summaryParts = buildList {
                    if (txt.isNotBlank()) add("${txt.length}字")
                    if (encodedImages.isNotEmpty()) add("${encodedImages.size}图")
                }
                ExtractedAttachment(
                    ref = ref,
                    summary = summaryParts.joinToString("·").ifEmpty { "空文档" },
                    textContent = txt,
                    imageDataUrls = encodedImages
                )
            }
            ext == "doc" -> {
                val res = LegacyDocExtractor.extract(file.readBytes())
                runCatching { Log.i(TAG, "LegacyDoc format=${res.format} chars=${res.text.length} media=${res.mediaImages.size} err=${res.errorMessage}") }
                if (res.errorMessage != null) {
                    return@withContext ExtractedAttachment(
                        ref = ref,
                        summary = "DOC失败",
                        errorMessage = res.errorMessage
                    )
                }
                val encodedImages = res.mediaImages.mapNotNull { imgBytes ->
                    AiQuestionImageEncoder.encodeBytesAsDataUrl(imgBytes, maxEdgePx = 1024)
                }
                val summaryParts = buildList {
                    if (res.text.isNotBlank()) add("${res.text.length}字")
                    if (encodedImages.isNotEmpty()) add("${encodedImages.size}图")
                }
                ExtractedAttachment(
                    ref = ref,
                    summary = summaryParts.joinToString("·").ifEmpty { "空文档" },
                    textContent = res.text,
                    imageDataUrls = encodedImages
                )
            }
            ext == "pptx" -> {
                val txt = runCatching {
                    file.inputStream().use { extractPptxFromStream(it) }
                }.getOrElse { e ->
                    return@withContext ExtractedAttachment(
                        ref = ref,
                        summary = "解析失败",
                        errorMessage = "PPTX 解析异常：${e.message}"
                    )
                }
                ExtractedAttachment(
                    ref = ref,
                    summary = if (txt.isNotBlank()) "${txt.length}字" else "空演示文稿",
                    textContent = txt
                )
            }
            ext in TEXT_EXTENSIONS -> {
                val txt = extractPlainText(file.readBytes())
                ExtractedAttachment(
                    ref = ref,
                    summary = if (txt.isNotBlank()) "${txt.length}字" else "空文本",
                    textContent = "```$ext\n$txt\n```"
                )
            }
            ext in IMAGE_EXTENSIONS -> {
                val dataUrl = AiQuestionImageEncoder.encodeBytesAsDataUrl(file.readBytes(), maxEdgePx = 1280)
                if (dataUrl != null) {
                    ExtractedAttachment(ref = ref, summary = "1图", imageDataUrls = listOf(dataUrl))
                } else {
                    ExtractedAttachment(ref = ref, summary = "解码失败", errorMessage = "图片附件解码失败")
                }
            }
            else -> ExtractedAttachment(
                ref = ref,
                summary = "不支持",
                errorMessage = "暂不支持 .${ext.ifBlank { "unknown" }} 格式直接解析，请先预览或另存为 PDF/DOCX"
            )
        }
    }

    private fun extractPdf(file: File, ref: AiAttachmentRef, pdfPages: List<Int>?): ExtractedAttachment {
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        return try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val total = renderer.pageCount
            if (total <= 0) {
                return ExtractedAttachment(ref = ref, summary = "空PDF", errorMessage = "PDF 无有效页面")
            }
            val targetPages = if (!pdfPages.isNullOrEmpty()) {
                pdfPages.map { it.coerceIn(1, total) }.distinct().take(MAX_PDF_PAGE_SELECTION)
            } else {
                (1..minOf(DEFAULT_PDF_PAGE_LIMIT, total)).toList()
            }

            val pageDataUrls = ArrayList<String>(targetPages.size)
            for (pageNum in targetPages) {
                val page = renderer.openPage(pageNum - 1)
                try {
                    val baseW = page.width.coerceAtLeast(1)
                    val baseH = page.height.coerceAtLeast(1)
                    val maxEdge = 1280f
                    val targetScale = min(2.0f, maxEdge / maxOf(baseW, baseH).toFloat()).coerceAtLeast(1.0f)
                    val bmpW = (baseW * targetScale).roundToInt().coerceAtLeast(1)
                    val bmpH = (baseH * targetScale).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(bmp).drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val encoded = AiQuestionImageEncoder.encodeBitmapAsDataUrl(bmp, 1280)
                        if (encoded != null) {
                            pageDataUrls.add(encoded)
                        }
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                } finally {
                    page.close()
                }
            }

            if (pageDataUrls.isEmpty()) {
                ExtractedAttachment(
                    ref = ref,
                    summary = "${total}页",
                    totalPdfPages = total,
                    errorMessage = "PDF 页面渲染失败"
                )
            } else {
                val pageDesc = if (targetPages.size == total) {
                    "${total}页"
                } else {
                    "第${targetPages.first()}-${targetPages.last()}/${total}页"
                }
                val pageListText = "已按图片附上 PDF「${ref.name}」（共 $total 页，当前附第 ${targetPages.joinToString(",")} 页），请直接识读 PDF 页面中的文字、公式与图表内容。"
                ExtractedAttachment(
                    ref = ref,
                    summary = pageDesc,
                    textContent = pageListText,
                    imageDataUrls = pageDataUrls,
                    totalPdfPages = total,
                    selectedPdfPages = targetPages
                )
            }
        } catch (t: Throwable) {
            ExtractedAttachment(
                ref = ref,
                summary = "PDF失败",
                errorMessage = "PDF 解析失败：${t.message}"
            )
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    private suspend fun resolveLocalFile(appCtx: Context, ref: AiAttachmentRef): Result<Pair<File, String>> {
        val aiCacheDir = File(appCtx.cacheDir, "ai_attachments").apply { mkdirs() }
        val safeBase = ref.name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "att" }
        val extHint = ref.normalizedExt

        if (ref.source == AiAttachmentSource.TRONCLASS && ref.tronClassUploadId > 0L) {
            val cacheManager = TronClassCacheManager(appCtx)
            val existing = cacheManager.getExistingFile(ref.tronClassUploadId, ref.name)
            if (existing != null && existing.exists() && existing.length() > 0L) {
                return Result.success(existing to extHint)
            }
            val dest = File(aiCacheDir, "${ref.id}_$safeBase")
            if (dest.exists() && dest.length() > 0L) {
                return Result.success(dest to extHint)
            }
            val dl = TronClassClient(appCtx).downloadAttachment(ref.tronClassUploadId, dest)
            return if (dl.isSuccess) {
                Result.success(dest to extHint)
            } else {
                runCatching { dest.delete() }
                Result.failure(dl.exceptionOrNull() ?: Exception("畅课附件下载失败"))
            }
        }

        if (ref.source == AiAttachmentSource.CHAOXING && ref.chaoXingObjectId.isNotBlank()) {
            val existingPdf = File(aiCacheDir, "${ref.id}.pdf")
            if (existingPdf.exists() && existingPdf.length() > 0L && (extHint == "pdf" || extHint == "doc" || extHint == "ppt")) {
                return Result.success(existingPdf to "pdf")
            }
            val existingOrig = File(aiCacheDir, "${ref.id}_$safeBase")
            if (existingOrig.exists() && existingOrig.length() > 0L) {
                val actualExt = existingOrig.extension.lowercase(Locale.ROOT).ifBlank { extHint }
                return Result.success(existingOrig to actualExt)
            }

            val cxClient = ChaoXingCourseDetailClient(appCtx)
            val yunRes = cxClient.fetchYunFile(ref.chaoXingObjectId)
            val yun = yunRes.getOrNull()
                ?: return Result.failure(yunRes.exceptionOrNull() ?: Exception("解析超星附件信息失败"))

            val preferPdf = (extHint == "pdf" || extHint == "doc" || extHint == "ppt") && yun.pdfUrl.isNotBlank()
            val targetUrl = if (preferPdf) yun.pdfUrl else yun.downloadUrl.ifBlank { yun.pdfUrl }
            if (targetUrl.isBlank()) {
                return Result.failure(Exception("超星附件暂无可下载链接"))
            }
            val preferredName = if (preferPdf && !ref.name.endsWith(".pdf", ignoreCase = true)) {
                "${ref.name.substringBeforeLast('.')}.pdf"
            } else {
                yun.resolveBestFileName(ref.name, extHint)
            }
            val dlRes = cxClient.downloadYunFile(targetUrl, preferredName, aiCacheDir)
            val dl = dlRes.getOrNull()
                ?: return Result.failure(dlRes.exceptionOrNull() ?: Exception("下载超星附件失败"))
            val resolvedExt = dl.resolvedFileName.substringAfterLast('.', extHint).lowercase(Locale.ROOT)
            val targetFile = if (resolvedExt == "pdf") existingPdf else File(aiCacheDir, "${ref.id}_${dl.resolvedFileName.replace(Regex("""[\\/:*?"<>|]"""), "_")}")
            if (dl.tempFile.absolutePath != targetFile.absolutePath) {
                runCatching { targetFile.delete() }
                if (!dl.tempFile.renameTo(targetFile)) {
                    dl.tempFile.copyTo(targetFile, overwrite = true)
                    runCatching { dl.tempFile.delete() }
                }
            }
            return Result.success(targetFile to resolvedExt)
        }

        return Result.failure(Exception("未知附件来源"))
    }
}

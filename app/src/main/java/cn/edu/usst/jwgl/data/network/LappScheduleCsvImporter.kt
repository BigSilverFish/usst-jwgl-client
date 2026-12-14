package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.local.GsonSafeNormalizer
import cn.edu.usst.jwgl.data.model.LappCourseItem
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class CsvScheduleTermGroup(
    val xn: String,
    val xq: String,
    val items: List<LappCourseItem>,
    val teachingClassCount: Int
)

data class CsvScheduleImportPreview(
    val fileName: String,
    val totalRows: Int,
    val validItems: Int,
    val skippedRows: Int,
    val encoding: String,
    val termGroups: List<CsvScheduleTermGroup>
)

/**
 * Parses scraped full-school schedule CSV files (UTF-8 / UTF-8 BOM / GB18030)
 * into [LappCourseItem] records grouped by semester.
 */
object LappScheduleCsvImporter {

    const val MAX_CSV_BYTES = 30 * 1024 * 1024

    private val requiredColumns = listOf("kcmc", "zj", "jc")
    private val classCodeTermRegex = Regex("""(\d{4}-\d{4})-(\d)""")
    private val fileNameTermRegex = Regex("""(\d{4})[_-](\d{4})[_-](\d)""")

    fun parseBytes(
        bytes: ByteArray,
        fileName: String = "",
        fallbackXn: String = "",
        fallbackXq: String = ""
    ): Result<CsvScheduleImportPreview> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("所选 CSV 文件为空"))
        }
        if (bytes.size > MAX_CSV_BYTES) {
            return Result.failure(IllegalArgumentException("文件过大，请确认选择的是全校课表 CSV 文件"))
        }

        val hasUtf8Bom = bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()

        val (decoded, encoding) = if (hasUtf8Bom) {
            String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8 (BOM)"
        } else {
            try {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(bytes)).toString() to "UTF-8"
            } catch (_: CharacterCodingException) {
                String(bytes, Charset.forName("GB18030")) to "GB18030"
            }
        }

        return parseText(
            text = decoded,
            fileName = fileName,
            fallbackXn = fallbackXn,
            fallbackXq = fallbackXq,
            encoding = encoding
        )
    }

    fun parseText(
        text: String,
        fileName: String = "",
        fallbackXn: String = "",
        fallbackXq: String = "",
        encoding: String = "UTF-8"
    ): Result<CsvScheduleImportPreview> {
        val records = parseCsvRecords(text)
        val headerIdxInRecords = records.indexOfFirst { row -> row.any { it.isNotBlank() } }
        if (headerIdxInRecords < 0) {
            return Result.failure(IllegalArgumentException("所选 CSV 文件为空"))
        }

        val rawHeaders = records[headerIdxInRecords].toMutableList()
        if (rawHeaders.isNotEmpty()) {
            rawHeaders[0] = rawHeaders[0].removePrefix("\uFEFF")
        }
        val headerIndex = LinkedHashMap<String, Int>(rawHeaders.size)
        for ((idx, col) in rawHeaders.withIndex()) {
            val normalizedKey = col.trim().lowercase()
            if (normalizedKey.isNotEmpty() && !headerIndex.containsKey(normalizedKey)) {
                headerIndex[normalizedKey] = idx
            }
        }

        if (requiredColumns.any { it !in headerIndex }) {
            return Result.failure(
                IllegalArgumentException("CSV 表头缺少必要列（需包含 kcmc、zj、jc，请确认是全校课表抓取导出的 CSV）")
            )
        }

        val fileTerm = extractTermFromFileName(fileName)
        val cleanFallbackXn = fallbackXn.trim()
        val cleanFallbackXq = fallbackXq.trim()

        var totalRows = 0
        var skippedRows = 0
        val groupedRaw = linkedMapOf<Pair<String, String>, MutableList<LappCourseItem>>()

        for (i in (headerIdxInRecords + 1) until records.size) {
            val row = records[i]
            if (row.all { it.isBlank() }) continue
            totalRows++

            fun cell(key: String): String {
                val idx = headerIndex[key] ?: return ""
                val raw = row.getOrNull(idx) ?: return ""
                return GsonSafeNormalizer.safeNonNullLiteral(raw).trim()
            }

            val kcdm = cell("kcdm")
            val kcmc = cell("kcmc")
            if (kcmc.isBlank() && kcdm.isBlank()) {
                skippedRows++
                continue
            }

            val bjdm = cell("bjdm")
            val bjmc = cell("bjmc")
            val rowXn = cell("xn")
            val rowXq = cell("xq")

            val (resolvedXn, resolvedXq) = resolveTerm(
                rowXn = rowXn,
                rowXq = rowXq,
                bjmc = bjmc,
                bjdm = bjdm,
                fileTerm = fileTerm,
                fallbackXn = cleanFallbackXn,
                fallbackXq = cleanFallbackXq
            )
            if (resolvedXn.isBlank() || resolvedXq.isBlank()) {
                skippedRows++
                continue
            }

            val item = GsonSafeNormalizer.normalizeLappCourseItem(
                LappCourseItem(
                    id = cell("id"),
                    bjdm = bjdm,
                    bjmc = bjmc,
                    kcdm = kcdm,
                    kcmc = kcmc,
                    kclx = cell("kclx"),
                    xf = cell("xf"),
                    xs = cell("xs"),
                    xy = cell("xy"),
                    lsmc = cell("lsmc"),
                    lsgh = cell("lsgh"),
                    lszc = cell("lszc"),
                    zj = cell("zj").toIntOrNull() ?: 1,
                    jc = cell("jc").toIntOrNull() ?: 1,
                    jccd = cell("jccd").toIntOrNull() ?: 2,
                    classTimeBegin = cell("classtimebegin"),
                    classTimeEnd = cell("classtimeend"),
                    jsdd = cell("jsdd"),
                    jsbh = cell("jsbh"),
                    qsz = cell("qsz").toIntOrNull() ?: 1,
                    jsz = cell("jsz").toIntOrNull() ?: 18,
                    zc = cell("zc"),
                    xn = resolvedXn,
                    xq = resolvedXq
                )
            )
            groupedRaw.getOrPut(resolvedXn to resolvedXq) { mutableListOf() }.add(item)
        }

        val termGroups = groupedRaw.entries.map { (termKey, items) ->
            val deduped = deduplicateItems(items)
            val classCount = deduped.map {
                if (it.bjdm.isNotBlank()) it.bjdm else "${it.kcdm}_${it.kcmc}_${it.lsmc}_${it.bjmc}"
            }.toSet().size
            CsvScheduleTermGroup(
                xn = termKey.first,
                xq = termKey.second,
                items = deduped,
                teachingClassCount = classCount
            )
        }.sortedByDescending { it.items.size }

        val validCount = termGroups.sumOf { it.items.size }
        if (validCount == 0) {
            return Result.failure(IllegalArgumentException("CSV 中未解析到有效的课程记录"))
        }

        return Result.success(
            CsvScheduleImportPreview(
                fileName = fileName,
                totalRows = totalRows,
                validItems = validCount,
                skippedRows = skippedRows,
                encoding = encoding,
                termGroups = termGroups
            )
        )
    }

    private fun resolveTerm(
        rowXn: String,
        rowXq: String,
        bjmc: String,
        bjdm: String,
        fileTerm: Pair<String, String>?,
        fallbackXn: String,
        fallbackXq: String
    ): Pair<String, String> {
        if (rowXn.isNotBlank() && rowXq.isNotBlank()) {
            return rowXn to rowXq
        }
        val bjMatch = classCodeTermRegex.find(bjmc) ?: classCodeTermRegex.find(bjdm)
        if (bjMatch != null) {
            return bjMatch.groupValues[1] to bjMatch.groupValues[2]
        }
        if (fileTerm != null) {
            return fileTerm
        }
        return fallbackXn to fallbackXq
    }

    private fun extractTermFromFileName(fileName: String): Pair<String, String>? {
        val m = fileNameTermRegex.find(fileName) ?: return null
        return "${m.groupValues[1]}-${m.groupValues[2]}" to m.groupValues[3]
    }

    private fun deduplicateItems(items: List<LappCourseItem>): List<LappCourseItem> {
        val seen = LinkedHashSet<String>(items.size)
        val result = ArrayList<LappCourseItem>(items.size)
        for (item in items) {
            val key = item.id.takeIf { it.isNotBlank() }
                ?: "${item.bjdm}|${item.kcdm}|${item.kcmc}|${item.lsmc}|${item.zj}|${item.jc}|${item.jccd}|${item.jsdd}|${item.zc}"
            if (seen.add(key)) {
                result.add(item)
            }
        }
        return result
    }

    /**
     * Parses RFC 4180 CSV content handling quoted commas, escaped quotes (`""`),
     * embedded newlines inside quotes, and both CRLF and LF line endings.
     */
    internal fun parseCsvRecords(content: String): List<List<String>> {
        val records = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = content.length

        while (i < len) {
            val ch = content[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && content[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> {
                        if (i + 1 < len && content[i + 1] == '\n') {
                            i++
                        }
                        currentRow.add(field.toString())
                        field.setLength(0)
                        records.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        records.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }

        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            records.add(currentRow)
        }
        return records
    }
}

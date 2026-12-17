package cn.edu.usst.jwgl.ui.ai

import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.min

data class LegacyDocResult(
    val format: String,
    val text: String = "",
    val mediaImages: List<ByteArray> = emptyList(),
    val errorMessage: String? = null
)

/**
 * Zero-dependency `.doc` text/media extractor supporting:
 * 1) Disguised DOCX/ZIP (`PK\x03\x04`),
 * 2) Genuine MS-CFB OLE2 Word 97–2003 binaries (`D0 CF 11 E0 ...`) via FIB + Piece Table,
 * 3) RTF (`{\rtf...}`),
 * 4) HTML / WordML / MHTML saved with `.doc` extension.
 */
object LegacyDocExtractor {

    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
    )

    private const val END_OF_CHAIN = -2
    private const val FREE_SECT = -1

    fun extract(bytes: ByteArray, maxChars: Int = 16_000): LegacyDocResult {
        if (bytes.isEmpty()) {
            return LegacyDocResult(format = "empty", errorMessage = "附件文件为空")
        }

        // 1. Disguised OOXML (.docx saved as .doc)
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2] == 3.toByte() && bytes[3] == 4.toByte()
        ) {
            val (txt, media) = runCatching {
                AiAttachmentExtractor.extractDocxFromStream(ByteArrayInputStream(bytes), maxChars)
            }.getOrElse { e ->
                return LegacyDocResult("docx-in-doc", errorMessage = "压缩 Word 文档解析失败：${e.message}")
            }
            return LegacyDocResult(format = "docx-in-doc", text = txt, mediaImages = media)
        }

        // 2. Genuine OLE2 Compound Binary (.doc)
        if (bytes.size >= 512 && OLE2_MAGIC.indices.all { bytes[it] == OLE2_MAGIC[it] }) {
            return extractOle2Word(bytes, maxChars)
        }

        // Probe leading non-whitespace ASCII prefix
        val headText = AiAttachmentExtractor.extractPlainText(
            bytes.copyOf(min(bytes.size, 4096)),
            maxChars = 4096
        ).trimStart()
        val headLower = headText.take(256).lowercase(Locale.ROOT)

        // 3. RTF
        if (headLower.startsWith("{\\rtf")) {
            val txt = extractRtf(bytes, maxChars)
            return if (txt.isNotBlank()) {
                LegacyDocResult(format = "rtf-in-doc", text = txt)
            } else {
                LegacyDocResult(format = "rtf-in-doc", errorMessage = "RTF 文档内未提取到有效文本")
            }
        }

        // 4. HTML / XML / MHTML saved with .doc extension
        if (headLower.startsWith("<html") || headLower.startsWith("<!doctype") ||
            headLower.startsWith("<?xml") || headLower.contains("mime-version:") ||
            headLower.contains("<w:worddocument") || headLower.contains("<body")
        ) {
            val fullText = AiAttachmentExtractor.extractPlainText(bytes, maxChars * 4)
            val parsed = runCatching {
                val doc = Jsoup.parse(fullText)
                doc.select("style, script").remove()
                doc.select("br").append("\\n")
                doc.select("p, tr, h1, h2, h3, h4, li").prepend("\\n")
                doc.text().replace("\\n", "\n")
            }.getOrElse { fullText }
            val cleaned = capAndNormalize(parsed, maxChars)
            return if (cleaned.isNotBlank()) {
                LegacyDocResult(format = "html-xml-in-doc", text = cleaned)
            } else {
                LegacyDocResult(format = "html-xml-in-doc", errorMessage = "文档内未提取到正文")
            }
        }

        return LegacyDocResult(
            format = "unknown",
            errorMessage = "无法识别该 .doc 文件内部格式，建议先预览或另存为 DOCX/PDF"
        )
    }

    private fun extractOle2Word(bytes: ByteArray, maxChars: Int): LegacyDocResult {
        return try {
            val ole = parseOle2Directory(bytes)
            val wordBytes = ole.readStream("WordDocument")
                ?: return LegacyDocResult("ole2-unknown", errorMessage = "未在 OLE2 文档中找到 WordDocument 正文流")

            if (wordBytes.size < 64) {
                return LegacyDocResult("ole2-word", errorMessage = "WordDocument 流过短")
            }
            val wIdent = u16le(wordBytes, 0)
            if (wIdent != 0xA5EC && wIdent != 0xA5DC) {
                return LegacyDocResult("ole2-nonword", errorMessage = "非标准 Word 二进制文档标识 (0x${wIdent.toString(16)})")
            }
            val flags = u16le(wordBytes, 10)
            val fEncrypted = (flags and 0x0100) != 0
            if (fEncrypted) {
                return LegacyDocResult("ole2-encrypted", errorMessage = "该 .doc 文件已加密，无法直接提取文字")
            }
            val tableName = if ((flags and 0x0200) != 0) "1Table" else "0Table"
            val tableBytes = ole.readStream(tableName)
                ?: ole.readStream(if (tableName == "1Table") "0Table" else "1Table")

            val clxText = if (tableBytes != null) {
                extractViaPieceTable(wordBytes, tableBytes)
            } else {
                ""
            }
            val rawExtracted = clxText.ifBlank {
                extractUtf16RunsFallback(wordBytes)
            }
            val cleaned = capAndNormalize(cleanWordControlChars(rawExtracted), maxChars)
            if (cleaned.isNotBlank()) {
                LegacyDocResult(format = "ole2-word", text = cleaned)
            } else {
                LegacyDocResult(format = "ole2-word", errorMessage = "未能从 .doc 二进制流中提取到有效正文")
            }
        } catch (t: Throwable) {
            LegacyDocResult("ole2-error", errorMessage = "OLE2 解析失败：${t.message}")
        }
    }

    private fun extractViaPieceTable(wordBytes: ByteArray, tableBytes: ByteArray): String {
        val nFib = u16le(wordBytes, 2)
        val (ccpText, fcClx, lcbClx) = if (nFib < 0x00C0) {
            // Legacy Word 6.0 / Word 95 FIB layout
            if (wordBytes.size < 0x0190) return ""
            Triple(
                i32le(wordBytes, 0x4C),
                u32le(wordBytes, 0x0188).toInt(),
                u32le(wordBytes, 0x018C).toInt()
            )
        } else {
            val cswOff = 32
            if (wordBytes.size < cswOff + 4) return ""
            val csw = u16le(wordBytes, cswOff)
            val cslwOff = cswOff + 2 + csw * 2
            if (wordBytes.size < cslwOff + 4) return ""
            val cslw = u16le(wordBytes, cslwOff)
            val rgLwOff = cslwOff + 2
            val ccp = if (cslw >= 4 && rgLwOff + 16 <= wordBytes.size) i32le(wordBytes, rgLwOff + 12) else 0

            val cbRgFcOff = rgLwOff + cslw * 4
            if (wordBytes.size < cbRgFcOff + 2) return ""
            val cbRgFc = u16le(wordBytes, cbRgFcOff)
            val rgFcOff = cbRgFcOff + 2
            // FibRgFcLcb97 index 33 -> fcClx, lcbClx (offset 0x01A2 when csw=14, cslw=22)
            val clxPairOff = rgFcOff + 33 * 8
            if (cbRgFc <= 33 || clxPairOff + 8 > wordBytes.size) return ""
            Triple(ccp, u32le(wordBytes, clxPairOff).toInt(), u32le(wordBytes, clxPairOff + 4).toInt())
        }

        if (fcClx < 0 || lcbClx <= 4 || fcClx + lcbClx > tableBytes.size) return ""

        var pos = fcClx
        val clxEnd = fcClx + lcbClx
        while (pos < clxEnd && tableBytes[pos] == 0x01.toByte()) {
            if (pos + 3 > clxEnd) return ""
            val grpLen = u16le(tableBytes, pos + 1)
            pos += 3 + grpLen
        }
        if (pos + 5 > clxEnd || tableBytes[pos] != 0x02.toByte()) return ""
        val pcdtLen = u32le(tableBytes, pos + 1).toInt()
        val pcdStart = pos + 5
        if (pcdtLen < 16 || pcdStart + pcdtLen > clxEnd) return ""

        val nPieces = (pcdtLen - 4) / 12
        if (nPieces <= 0) return ""

        val sb = StringBuilder()
        val bodyLimit = if (ccpText > 0) ccpText else Int.MAX_VALUE
        val cp1252 = runCatching { Charset.forName("windows-1252") }.getOrElse { StandardCharsets.ISO_8859_1 }

        for (i in 0 until nPieces) {
            val cpStart = i32le(tableBytes, pcdStart + i * 4)
            val cpEnd = i32le(tableBytes, pcdStart + (i + 1) * 4)
            if (cpStart >= bodyLimit) break
            val pieceChars = minOf(cpEnd, bodyLimit) - cpStart
            if (pieceChars <= 0) continue

            val pcdEntryOff = pcdStart + (nPieces + 1) * 4 + i * 8
            if (pcdEntryOff + 8 > pcdStart + pcdtLen) break
            val fcRaw = u32le(tableBytes, pcdEntryOff + 2)
            val isCompressed = (fcRaw and 0x40000000L) != 0L
            val fcBase = (fcRaw and 0x3FFFFFFFL)

            if (isCompressed) {
                val byteOffset = (fcBase ushr 1).toInt()
                if (byteOffset < 0 || byteOffset >= wordBytes.size) continue
                val avail = min(pieceChars, wordBytes.size - byteOffset)
                sb.append(String(wordBytes, byteOffset, avail, cp1252))
            } else {
                val byteOffset = fcBase.toInt()
                if (byteOffset < 0 || byteOffset >= wordBytes.size) continue
                val availBytes = min(pieceChars * 2, wordBytes.size - byteOffset) and 0x7FFFFFFE
                if (availBytes > 0) {
                    sb.append(String(wordBytes, byteOffset, availBytes, StandardCharsets.UTF_16LE))
                }
            }
        }
        return sb.toString()
    }

    private fun extractUtf16RunsFallback(wordBytes: ByteArray): String {
        val sb = StringBuilder()
        var i = 512
        val current = StringBuilder()
        while (i + 1 < wordBytes.size) {
            val ch = ((wordBytes[i].toInt() and 0xFF) or ((wordBytes[i + 1].toInt() and 0xFF) shl 8)).toChar()
            val valid = ch == '\r' || ch == '\n' || ch == '\t' ||
                ch in '\u0020'..'\u007E' || ch in '\u4E00'..'\u9FFF' ||
                ch in '\u3000'..'\u303F' || ch in '\uFF00'..'\uFFEF'
            if (valid) {
                current.append(ch)
            } else {
                if (current.length >= 6 && current.any { it.code >= 0x4E00 || it.isLetter() }) {
                    sb.append(current).append('\n')
                }
                current.setLength(0)
            }
            i += 2
        }
        if (current.length >= 6) sb.append(current)
        return sb.toString()
    }

    internal fun cleanWordControlChars(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        var fieldDepth = 0
        var suppressFieldCode = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when (c) {
                '\u0013' -> {
                    fieldDepth++
                    suppressFieldCode = true
                }
                '\u0014' -> {
                    suppressFieldCode = false
                }
                '\u0015' -> {
                    if (fieldDepth > 0) fieldDepth--
                    suppressFieldCode = false
                }
                else -> {
                    if (!suppressFieldCode) {
                        when (c) {
                            '\r', '\u000B' -> sb.append('\n')
                            '\u000C' -> sb.append("\n\n")
                            '\u0007' -> {
                                if (i + 1 < raw.length && raw[i + 1] == '\u0007') {
                                    sb.append('\n')
                                    i++
                                } else {
                                    sb.append(" | ")
                                }
                            }
                            '\u0001', '\u0002', '\u0005', '\u0008' -> Unit
                            else -> {
                                if (c == '\t' || c == '\n' || c.code >= 0x20) {
                                    sb.append(c)
                                }
                            }
                        }
                    }
                }
            }
            i++
        }
        return sb.toString()
    }

    internal fun extractRtf(bytes: ByteArray, maxChars: Int = 16_000): String {
        val src = String(bytes, StandardCharsets.ISO_8859_1)
        val gbk = runCatching { Charset.forName("GBK") }.getOrElse { StandardCharsets.ISO_8859_1 }
        val skipDestinations = setOf(
            "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
            "fldinst", "header", "footer", "headerl", "headerr", "headerf",
            "footerl", "footerr", "footerf", "footnote", "listtable", "listoverridetable"
        )
        val groupUcStack = ArrayDeque<Int>().apply { addLast(1) }
        val groupSkipStack = ArrayDeque<Boolean>().apply { addLast(false) }
        val hexBuf = ByteArrayOutputStream()
        val out = StringBuilder()

        fun flushHex() {
            if (hexBuf.size() > 0) {
                out.append(String(hexBuf.toByteArray(), gbk))
                hexBuf.reset()
            }
        }

        var i = 0
        while (i < src.length && out.length < maxChars * 2) {
            val c = src[i]
            when (c) {
                '{' -> {
                    flushHex()
                    groupUcStack.addLast(groupUcStack.lastOrNull() ?: 1)
                    groupSkipStack.addLast(groupSkipStack.lastOrNull() ?: false)
                    i++
                }
                '}' -> {
                    flushHex()
                    if (groupUcStack.size > 1) groupUcStack.removeLast()
                    if (groupSkipStack.size > 1) groupSkipStack.removeLast()
                    i++
                }
                '\r', '\n' -> i++
                '\\' -> {
                    if (i + 1 >= src.length) break
                    val next = src[i + 1]
                    val skipping = groupSkipStack.lastOrNull() == true
                    when {
                        next == '\\' || next == '{' || next == '}' -> {
                            flushHex()
                            if (!skipping) out.append(next)
                            i += 2
                        }
                        next == '*' -> {
                            flushHex()
                            groupSkipStack[groupSkipStack.lastIndex] = true
                            i += 2
                        }
                        next == '~' -> {
                            flushHex()
                            if (!skipping) out.append(' ')
                            i += 2
                        }
                        next == '\'' && i + 3 < src.length -> {
                            val hex = src.substring(i + 2, i + 4)
                            val bVal = hex.toIntOrNull(16)
                            if (bVal != null) {
                                if (!skipping) hexBuf.write(bVal)
                                i += 4
                            } else {
                                i += 2
                            }
                        }
                        next.isLetter() -> {
                            flushHex()
                            var j = i + 1
                            while (j < src.length && src[j].isLetter()) j++
                            val word = src.substring(i + 1, j)
                            var k = j
                            if (k < src.length && (src[k] == '-' || src[k].isDigit())) {
                                if (src[k] == '-') k++
                                while (k < src.length && src[k].isDigit()) k++
                            }
                            val paramStr = if (k > j) src.substring(j, k) else ""
                            if (k < src.length && src[k] == ' ') k++

                            if (word == "uc" && paramStr.isNotEmpty()) {
                                groupUcStack[groupUcStack.lastIndex] = paramStr.toIntOrNull() ?: 1
                            } else if (word in skipDestinations) {
                                groupSkipStack[groupSkipStack.lastIndex] = true
                            } else if (!skipping) {
                                when (word) {
                                    "par", "line" -> out.append('\n')
                                    "tab" -> out.append('\t')
                                    "u" -> {
                                        val codeSigned = paramStr.toIntOrNull()
                                        if (codeSigned != null) {
                                            val code = if (codeSigned < 0) codeSigned + 65536 else codeSigned
                                            out.append(code.toChar())
                                            val skipCount = groupUcStack.lastOrNull() ?: 1
                                            var skipped = 0
                                            while (skipped < skipCount && k < src.length) {
                                                if (src[k] == '\\' && k + 3 < src.length && src[k + 1] == '\'') {
                                                    k += 4
                                                } else if (src[k] != '{' && src[k] != '}') {
                                                    k++
                                                } else {
                                                    break
                                                }
                                                skipped++
                                            }
                                        }
                                    }
                                }
                            }
                            i = k
                        }
                        else -> {
                            flushHex()
                            i += 2
                        }
                    }
                }
                else -> {
                    if (groupSkipStack.lastOrNull() != true) {
                        if (c.code >= 0x80) {
                            hexBuf.write(c.code)
                        } else {
                            flushHex()
                            out.append(c)
                        }
                    }
                    i++
                }
            }
        }
        flushHex()
        return capAndNormalize(out.toString(), maxChars)
    }

    private fun capAndNormalize(raw: String, maxChars: Int): String {
        val cleaned = raw.replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return if (cleaned.length > maxChars) {
            cleaned.substring(0, maxChars) + "\n...(内容过长已截断)"
        } else {
            cleaned
        }
    }

    // ---- Minimal OLE2 / MS-CFB Reader ----

    private class Ole2DirEntry(
        val name: String,
        val objectType: Int,
        val startSector: Int,
        val size: Long
    )

    private class Ole2Archive(
        private val raw: ByteArray,
        private val sectorSize: Int,
        private val miniSectorSize: Int,
        private val miniStreamCutoff: Long,
        private val fat: IntArray,
        private val miniFat: IntArray,
        private val miniStream: ByteArray,
        private val entries: Map<String, Ole2DirEntry>
    ) {
        fun readStream(name: String): ByteArray? {
            val entry = entries[name] ?: entries.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
                ?: return null
            if (entry.size <= 0L) return ByteArray(0)
            return if (entry.size < miniStreamCutoff && entry.objectType != 5) {
                readChain(miniStream, miniFat, entry.startSector, miniSectorSize, entry.size, isFile = false)
            } else {
                readChain(raw, fat, entry.startSector, sectorSize, entry.size, isFile = true)
            }
        }
    }

    private fun parseOle2Directory(bytes: ByteArray): Ole2Archive {
        val sectorShift = u16le(bytes, 0x1E).coerceIn(9, 12)
        val miniSectorShift = u16le(bytes, 0x20).coerceIn(5, sectorShift)
        val sectorSize = 1 shl sectorShift
        val miniSectorSize = 1 shl miniSectorShift
        val firstDirSector = i32le(bytes, 0x30)
        val miniStreamCutoff = u32le(bytes, 0x38).coerceAtLeast(1024L)
        val firstMiniFatSector = i32le(bytes, 0x3C)
        val firstDifatSector = i32le(bytes, 0x44)
        val numDifatSectors = u32le(bytes, 0x48).toInt().coerceIn(0, 256)

        val fatSectorIds = ArrayList<Int>()
        for (i in 0 until 109) {
            val s = i32le(bytes, 0x4C + i * 4)
            if (s >= 0) fatSectorIds.add(s)
        }
        var difatSec = firstDifatSector
        var difatGuard = 0
        while (difatSec >= 0 && difatGuard < numDifatSectors + 4) {
            val off = (difatSec + 1) * sectorSize
            if (off < 0 || off + sectorSize > bytes.size) break
            val intsPerSec = sectorSize / 4
            for (i in 0 until intsPerSec - 1) {
                val s = i32le(bytes, off + i * 4)
                if (s >= 0) fatSectorIds.add(s)
            }
            difatSec = i32le(bytes, off + (intsPerSec - 1) * 4)
            difatGuard++
        }

        val intsPerFat = sectorSize / 4
        val fat = IntArray(fatSectorIds.size * intsPerFat) { FREE_SECT }
        for ((idx, sec) in fatSectorIds.withIndex()) {
            val off = (sec + 1) * sectorSize
            if (off < 0 || off + sectorSize > bytes.size) continue
            for (k in 0 until intsPerFat) {
                fat[idx * intsPerFat + k] = i32le(bytes, off + k * 4)
            }
        }

        val dirBytes = readChain(bytes, fat, firstDirSector, sectorSize, -1L, isFile = true)
        val entries = LinkedHashMap<String, Ole2DirEntry>()
        var rootEntry: Ole2DirEntry? = null
        var off = 0
        while (off + 128 <= dirBytes.size) {
            val objType = dirBytes[off + 66].toInt() and 0xFF
            if (objType != 0) {
                val nameLenBytes = u16le(dirBytes, off + 64).coerceIn(0, 64)
                val charByteLen = if (nameLenBytes >= 2) nameLenBytes - 2 else 0
                val name = if (charByteLen > 0) {
                    String(dirBytes, off, charByteLen, StandardCharsets.UTF_16LE)
                } else ""
                val startSec = i32le(dirBytes, off + 116)
                val sizeLow = u32le(dirBytes, off + 120)
                val entry = Ole2DirEntry(name, objType, startSec, sizeLow)
                if (objType == 5 && rootEntry == null) {
                    rootEntry = entry
                } else if (name.isNotEmpty()) {
                    entries[name] = entry
                }
            }
            off += 128
        }

        val miniFatBytes = if (firstMiniFatSector >= 0) {
            readChain(bytes, fat, firstMiniFatSector, sectorSize, -1L, isFile = true)
        } else ByteArray(0)
        val miniFat = IntArray(miniFatBytes.size / 4) { FREE_SECT }
        for (i in miniFat.indices) {
            miniFat[i] = i32le(miniFatBytes, i * 4)
        }
        val miniStream = if (rootEntry != null && rootEntry.startSector >= 0 && rootEntry.size > 0) {
            readChain(bytes, fat, rootEntry.startSector, sectorSize, rootEntry.size, isFile = true)
        } else ByteArray(0)

        return Ole2Archive(bytes, sectorSize, miniSectorSize, miniStreamCutoff, fat, miniFat, miniStream, entries)
    }

    private fun readChain(
        source: ByteArray,
        table: IntArray,
        startSector: Int,
        chunkSize: Int,
        expectedSize: Long,
        isFile: Boolean
    ): ByteArray {
        val out = ByteArrayOutputStream()
        var sec = startSector
        var visited = 0
        val maxHops = (source.size / chunkSize) + 16
        val limit = if (expectedSize > 0) expectedSize else Long.MAX_VALUE
        while (sec >= 0 && sec != END_OF_CHAIN && visited < maxHops && out.size() < limit) {
            val offset = if (isFile) (sec + 1) * chunkSize else sec * chunkSize
            if (offset < 0 || offset >= source.size) break
            val remaining = (limit - out.size().toLong()).coerceAtMost(chunkSize.toLong()).toInt()
            val avail = min(remaining, source.size - offset)
            if (avail > 0) out.write(source, offset, avail)
            sec = if (sec < table.size) table[sec] else END_OF_CHAIN
            visited++
        }
        return out.toByteArray()
    }

    private fun u16le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun i32le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun u32le(b: ByteArray, off: Int): Long = i32le(b, off).toLong() and 0xFFFFFFFFL
}

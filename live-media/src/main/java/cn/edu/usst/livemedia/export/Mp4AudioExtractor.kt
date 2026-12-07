package cn.edu.usst.livemedia.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin ISO BMFF (MP4) audio track demuxer & .m4a remuxer.
 * Supports head/tail moov, 32-bit stco & 64-bit co64, RFC 9110 Multi-Range, and streaming video-strip fallback.
 */
object Mp4AudioExtractor {
    private const val MAX_MOOV_BYTES = 32L * 1024 * 1024
    private const val PROBE_CHUNK_BYTES = 65536

    data class BoxHeader(
        val type: String,
        val offset: Long,
        val relOffset: Int,
        val size: Long?,
        val headerSize: Int
    )

    data class ChildBox(
        val type: String,
        val start: Int,
        val end: Int,
        val headerSize: Int,
        val size: Int
    )

    data class AudioChunk(
        val chunkIndex: Int,
        val offset: Long,
        val size: Int,
        var packedOffset: Int = 0
    )

    data class ParsedAudioTrack(
        val mvhdBytes: ByteArray,
        val audioTrakBytes: ByteArray,
        val chunks: List<AudioChunk>,
        val totalAudioBytes: Int,
        val durationSec: Double?
    )

    data class ChunkSpan(
        val start: Long,
        val end: Long,
        val chunks: List<AudioChunk>
    )

    data class MultipartRangePart(
        val start: Long,
        val end: Long,
        val total: Long,
        val bytes: ByteArray
    )

    data class MultiRangeBatch(
        val spans: List<ChunkSpan>,
        val rangeHeader: String
    )

    data class ExtractionProgress(
        val percent: Int?,
        val loadedBytes: Long,
        val totalBytes: Long,
        val message: String
    )

    data class ExtractionResult(
        val strategy: String,
        val audioBytes: Long,
        val sourceBytes: Long,
        val downloadedBytes: Long,
        val durationSec: Double?
    )

    private fun readUInt32(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
    }

    private fun readUInt64(bytes: ByteArray, offset: Int): Long {
        val hi = readUInt32(bytes, offset)
        val lo = readUInt32(bytes, offset + 4)
        return (hi shl 32) or lo
    }

    private fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = ((value ushr 24) and 0xFFL).toByte()
        bytes[offset + 1] = ((value ushr 16) and 0xFFL).toByte()
        bytes[offset + 2] = ((value ushr 8) and 0xFFL).toByte()
        bytes[offset + 3] = (value and 0xFFL).toByte()
    }

    private fun writeUInt64(bytes: ByteArray, offset: Int, value: Long) {
        writeUInt32(bytes, offset, value ushr 32)
        writeUInt32(bytes, offset + 4, value and 0xFFFFFFFFL)
    }

    private fun readTag(bytes: ByteArray, offset: Int): String = String(
        charArrayOf(
            (bytes[offset].toInt() and 0xFF).toChar(),
            (bytes[offset + 1].toInt() and 0xFF).toChar(),
            (bytes[offset + 2].toInt() and 0xFF).toChar(),
            (bytes[offset + 3].toInt() and 0xFF).toChar()
        )
    )

    private fun writeTag(bytes: ByteArray, offset: Int, tag: String) {
        for (i in 0 until 4) {
            bytes[offset + i] = (tag[i].code and 0xFF).toByte()
        }
    }

    fun readBoxHeader(bytes: ByteArray, relOffset: Int, absBaseOffset: Long = 0L): BoxHeader? {
        if (relOffset + 8 > bytes.size) return null
        val size32 = readUInt32(bytes, relOffset)
        val type = readTag(bytes, relOffset + 4)
        return when {
            size32 == 1L -> {
                if (relOffset + 16 > bytes.size) return null
                val size64 = readUInt64(bytes, relOffset + 8)
                if (size64 < 16L) null else BoxHeader(type, absBaseOffset + relOffset, relOffset, size64, 16)
            }
            size32 == 0L -> BoxHeader(type, absBaseOffset + relOffset, relOffset, null, 8)
            size32 < 8L -> null
            else -> BoxHeader(type, absBaseOffset + relOffset, relOffset, size32, 8)
        }
    }

    fun readTopLevelBoxes(bytes: ByteArray, baseOffset: Long = 0L): List<BoxHeader> {
        val boxes = mutableListOf<BoxHeader>()
        var cursor = 0
        while (cursor + 8 <= bytes.size) {
            val hdr = readBoxHeader(bytes, cursor, baseOffset) ?: break
            boxes.add(hdr)
            val sz = hdr.size ?: break
            if (sz <= 0L || cursor + sz > Int.MAX_VALUE) break
            cursor += sz.toInt()
        }
        return boxes
    }

    private fun iterChildBoxes(bytes: ByteArray, start: Int, end: Int): List<ChildBox> {
        val children = mutableListOf<ChildBox>()
        var cursor = start
        while (cursor + 8 <= end) {
            val hdr = readBoxHeader(bytes, cursor, 0L) ?: break
            val boxSizeLong = hdr.size ?: (end - cursor).toLong()
            if (boxSizeLong < hdr.headerSize || cursor + boxSizeLong > end || boxSizeLong > Int.MAX_VALUE) break
            val boxSize = boxSizeLong.toInt()
            children.add(ChildBox(hdr.type, cursor, cursor + boxSize, hdr.headerSize, boxSize))
            cursor += boxSize
        }
        return children
    }

    private fun findChildBox(bytes: ByteArray, start: Int, end: Int, targetType: String): ChildBox? =
        iterChildBoxes(bytes, start, end).firstOrNull { it.type == targetType }

    private fun parseMvhdDurationSec(moovBytes: ByteArray, mvhdBox: ChildBox): Double? {
        val body = mvhdBox.start + mvhdBox.headerSize
        if (body + 4 > mvhdBox.end) return null
        val version = moovBytes[body].toInt() and 0xFF
        if (version == 0 && body + 20 <= mvhdBox.end) {
            val timescale = readUInt32(moovBytes, body + 12)
            val duration = readUInt32(moovBytes, body + 16)
            return if (timescale > 0L) duration.toDouble() / timescale.toDouble() else null
        }
        if (version == 1 && body + 32 <= mvhdBox.end) {
            val timescale = readUInt32(moovBytes, body + 20)
            val duration = readUInt64(moovBytes, body + 24)
            return if (timescale > 0L) duration.toDouble() / timescale.toDouble() else null
        }
        return null
    }

    private fun parseAudioStbl(moovBytes: ByteArray, stblBox: ChildBox): Pair<List<AudioChunk>, Int>? {
        val children = iterChildBoxes(moovBytes, stblBox.start + stblBox.headerSize, stblBox.end)
        val stszBox = children.firstOrNull { it.type == "stsz" } ?: return null
        val stscBox = children.firstOrNull { it.type == "stsc" } ?: return null
        val stcoBox = children.firstOrNull { it.type == "stco" }
        val co64Box = children.firstOrNull { it.type == "co64" }
        val chunkBox = stcoBox ?: co64Box ?: return null

        val stszBody = stszBox.start + stszBox.headerSize
        if (stszBody + 12 > stszBox.end) return null
        val constantSampleSize = readUInt32(moovBytes, stszBody + 4).toInt()
        val sampleCount = readUInt32(moovBytes, stszBody + 8).toInt()
        if (sampleCount < 0) return null
        val sampleSizes = if (constantSampleSize == 0) {
            if (stszBody + 12L + sampleCount.toLong() * 4L > stszBox.end) return null
            IntArray(sampleCount) { i -> readUInt32(moovBytes, stszBody + 12 + i * 4).toInt() }
        } else null

        val stscBody = stscBox.start + stscBox.headerSize
        if (stscBody + 8 > stscBox.end) return null
        val stscCount = readUInt32(moovBytes, stscBody + 4).toInt()
        if (stscCount <= 0 || stscBody + 8L + stscCount.toLong() * 12L > stscBox.end) return null
        val firstChunks = IntArray(stscCount)
        val samplesPerChunkArr = IntArray(stscCount)
        for (i in 0 until stscCount) {
            firstChunks[i] = readUInt32(moovBytes, stscBody + 8 + i * 12).toInt()
            samplesPerChunkArr[i] = readUInt32(moovBytes, stscBody + 12 + i * 12).toInt()
        }

        val chunkBody = chunkBox.start + chunkBox.headerSize
        if (chunkBody + 8 > chunkBox.end) return null
        val chunkCount = readUInt32(moovBytes, chunkBody + 4).toInt()
        if (chunkCount <= 0) return null

        val is64 = chunkBox.type == "co64"
        val stride = if (is64) 8L else 4L
        if (chunkBody + 8L + chunkCount.toLong() * stride > chunkBox.end) return null
        val rawOffsets = LongArray(chunkCount) { i ->
            if (is64) readUInt64(moovBytes, chunkBody + 8 + i * 8) else readUInt32(moovBytes, chunkBody + 8 + i * 4)
        }

        val chunks = ArrayList<AudioChunk>(chunkCount)
        var sampleCursor = 0
        var stscIdx = 0
        for (c in 1..chunkCount) {
            while (stscIdx + 1 < stscCount && firstChunks[stscIdx + 1] <= c) {
                stscIdx++
            }
            val samplesInChunk = samplesPerChunkArr[stscIdx]
            var chunkSize = 0L
            if (constantSampleSize > 0) {
                val remaining = max(0, sampleCount - sampleCursor)
                val count = min(samplesInChunk, remaining)
                chunkSize = count.toLong() * constantSampleSize.toLong()
                sampleCursor += count
            } else if (sampleSizes != null) {
                var s = 0
                while (s < samplesInChunk && sampleCursor < sampleCount) {
                    chunkSize += sampleSizes[sampleCursor++].toLong() and 0xFFFFFFFFL
                    s++
                }
            }
            if (chunkSize > Int.MAX_VALUE) return null
            chunks.add(AudioChunk(chunkIndex = c - 1, offset = rawOffsets[c - 1], size = chunkSize.toInt()))
        }

        chunks.sortBy { it.offset }
        var packed = 0L
        for (ch in chunks) {
            if (packed + ch.size > Int.MAX_VALUE) return null
            ch.packedOffset = packed.toInt()
            packed += ch.size
        }
        if (packed <= 0L) return null
        return chunks to packed.toInt()
    }

    fun parseMp4AudioTrackFromMoov(moovBytes: ByteArray): ParsedAudioTrack? {
        if (moovBytes.size < 16) return null
        val hdr = readBoxHeader(moovBytes, 0, 0L) ?: return null
        if (hdr.type != "moov") return null

        val moovEnd = min(moovBytes.size.toLong(), hdr.size ?: moovBytes.size.toLong()).toInt()
        val children = iterChildBoxes(moovBytes, hdr.headerSize, moovEnd)
        if (children.any { it.type == "mvex" }) return null

        val mvhdBox = children.firstOrNull { it.type == "mvhd" } ?: return null
        val mvhdBytes = moovBytes.copyOfRange(mvhdBox.start, mvhdBox.end)
        val durationSec = parseMvhdDurationSec(moovBytes, mvhdBox)

        for (box in children) {
            if (box.type != "trak") continue
            val mdia = findChildBox(moovBytes, box.start + box.headerSize, box.end, "mdia") ?: continue
            val hdlr = findChildBox(moovBytes, mdia.start + mdia.headerSize, mdia.end, "hdlr") ?: continue
            val hdlrBody = hdlr.start + hdlr.headerSize
            if (hdlrBody + 12 > hdlr.end) continue
            if (readTag(moovBytes, hdlrBody + 8) != "soun") continue

            val minf = findChildBox(moovBytes, mdia.start + mdia.headerSize, mdia.end, "minf") ?: continue
            val stbl = findChildBox(moovBytes, minf.start + minf.headerSize, minf.end, "stbl") ?: continue
            val parsedStbl = parseAudioStbl(moovBytes, stbl) ?: continue

            return ParsedAudioTrack(
                mvhdBytes = mvhdBytes,
                audioTrakBytes = moovBytes.copyOfRange(box.start, box.end),
                chunks = parsedStbl.first,
                totalAudioBytes = parsedStbl.second,
                durationSec = durationSec
            )
        }
        return null
    }

    private fun createFtypM4aBytes(): ByteArray {
        val bytes = ByteArray(24)
        writeUInt32(bytes, 0, 24L)
        writeTag(bytes, 4, "ftyp")
        writeTag(bytes, 8, "M4A ")
        writeUInt32(bytes, 12, 0L)
        writeTag(bytes, 16, "M4A ")
        writeTag(bytes, 20, "isom")
        return bytes
    }

    private fun updateBoxSizeAt(bytes: ByteArray, boxStart: Int, headerSize: Int, newSize: Long) {
        if (headerSize == 16) {
            writeUInt32(bytes, boxStart, 1L)
            writeUInt64(bytes, boxStart + 8, newSize)
        } else {
            writeUInt32(bytes, boxStart, newSize)
        }
    }

    fun buildAudioOnlyM4a(parsed: ParsedAudioTrack, audioData: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(parsed.mvhdBytes.size + parsed.audioTrakBytes.size + audioData.size + 128)
        writeAudioOnlyM4aToStream(parsed, audioData, baos)
        return baos.toByteArray()
    }

    fun writeAudioOnlyM4aToStream(parsed: ParsedAudioTrack, audioData: ByteArray, output: OutputStream) {
        val ftypBytes = createFtypM4aBytes()
        val trakBytes = parsed.audioTrakBytes
        val trakHdr = readBoxHeader(trakBytes, 0, 0L)
            ?: throw IllegalArgumentException("无效的音频 trak")
        val trakEnd = min(trakBytes.size.toLong(), trakHdr.size ?: trakBytes.size.toLong()).toInt()
        val mdia = findChildBox(trakBytes, trakHdr.headerSize, trakEnd, "mdia")
            ?: throw IllegalArgumentException("trak 缺少 mdia")
        val minf = findChildBox(trakBytes, mdia.start + mdia.headerSize, mdia.end, "minf")
            ?: throw IllegalArgumentException("mdia 缺少 minf")
        val stbl = findChildBox(trakBytes, minf.start + minf.headerSize, minf.end, "stbl")
            ?: throw IllegalArgumentException("minf 缺少 stbl")
        val oldChunkBox = iterChildBoxes(trakBytes, stbl.start + stbl.headerSize, stbl.end)
            .firstOrNull { it.type == "stco" || it.type == "co64" }
            ?: throw IllegalArgumentException("音频 trak 缺少 stco/co64 偏移表")

        val chunkCount = parsed.chunks.size
        val mdatPayloadSize = audioData.size.toLong()
        val mdatHeaderSize = if (mdatPayloadSize + 8L > 0xFFFFFFFFL) 16 else 8
        val oldSize = oldChunkBox.end - oldChunkBox.start

        val sizeStco32 = 16 + chunkCount * 4
        val sizeCo64 = 16 + chunkCount * 8
        val estTrak32 = trakBytes.size + (sizeStco32 - oldSize)
        val estMoov32 = 8L + parsed.mvhdBytes.size + estTrak32
        val estMdatDataStart32 = ftypBytes.size + estMoov32 + mdatHeaderSize
        val useCo64 = estMdatDataStart32 + mdatPayloadSize > 0xFFFFFFFFL

        val newChunkBoxSize = if (useCo64) sizeCo64 else sizeStco32
        val delta = newChunkBoxSize - oldSize
        val newTrakSize = trakBytes.size + delta
        val newMoovSize = 8L + parsed.mvhdBytes.size + newTrakSize
        val mdatDataStart = ftypBytes.size + newMoovSize + mdatHeaderSize

        val newChunkBox = ByteArray(newChunkBoxSize)
        writeUInt32(newChunkBox, 0, newChunkBoxSize.toLong())
        writeTag(newChunkBox, 4, if (useCo64) "co64" else "stco")
        writeUInt32(newChunkBox, 8, 0L)
        writeUInt32(newChunkBox, 12, chunkCount.toLong())

        for (ch in parsed.chunks) {
            val targetOffset = mdatDataStart + ch.packedOffset.toLong()
            val slot = ch.chunkIndex
            if (useCo64) {
                writeUInt64(newChunkBox, 16 + slot * 8, targetOffset)
            } else {
                writeUInt32(newChunkBox, 16 + slot * 4, targetOffset)
            }
        }

        val newTrakBytes = ByteArray(newTrakSize)
        System.arraycopy(trakBytes, 0, newTrakBytes, 0, oldChunkBox.start)
        System.arraycopy(newChunkBox, 0, newTrakBytes, oldChunkBox.start, newChunkBoxSize)
        System.arraycopy(
            trakBytes,
            oldChunkBox.end,
            newTrakBytes,
            oldChunkBox.start + newChunkBoxSize,
            trakBytes.size - oldChunkBox.end
        )

        updateBoxSizeAt(newTrakBytes, 0, trakHdr.headerSize, newTrakSize.toLong())
        updateBoxSizeAt(newTrakBytes, mdia.start, mdia.headerSize, (mdia.size + delta).toLong())
        updateBoxSizeAt(newTrakBytes, minf.start, minf.headerSize, (minf.size + delta).toLong())
        updateBoxSizeAt(newTrakBytes, stbl.start, stbl.headerSize, (stbl.size + delta).toLong())

        output.write(ftypBytes)
        val moovHdr = ByteArray(8)
        writeUInt32(moovHdr, 0, newMoovSize)
        writeTag(moovHdr, 4, "moov")
        output.write(moovHdr)
        output.write(parsed.mvhdBytes)
        output.write(newTrakBytes)

        val mdatHdr = ByteArray(mdatHeaderSize)
        if (mdatHeaderSize == 16) {
            writeUInt32(mdatHdr, 0, 1L)
            writeTag(mdatHdr, 4, "mdat")
            writeUInt64(mdatHdr, 8, mdatPayloadSize + 16L)
        } else {
            writeUInt32(mdatHdr, 0, mdatPayloadSize + 8L)
            writeTag(mdatHdr, 4, "mdat")
        }
        output.write(mdatHdr)
        output.write(audioData)
        output.flush()
    }

    class StreamAudioChunkCollector(
        chunks: List<AudioChunk>,
        totalAudioBytes: Int
    ) {
        private val sortedChunks = chunks.sortedBy { it.offset }
        private val audioData = ByteArray(totalAudioBytes)
        private var chunkIdx = 0

        fun push(netChunkBytes: ByteArray, length: Int, streamOffset: Long) {
            if (length <= 0 || chunkIdx >= sortedChunks.size) return
            val netEnd = streamOffset + length
            while (chunkIdx < sortedChunks.size) {
                val ch = sortedChunks[chunkIdx]
                val chEnd = ch.offset + ch.size
                if (chEnd <= streamOffset) {
                    chunkIdx++
                    continue
                }
                if (ch.offset >= netEnd) break

                val overlapStart = max(streamOffset, ch.offset)
                val overlapEnd = min(netEnd, chEnd)
                if (overlapEnd > overlapStart) {
                    val srcStart = (overlapStart - streamOffset).toInt()
                    val copyLen = (overlapEnd - overlapStart).toInt()
                    val dstStart = ch.packedOffset + (overlapStart - ch.offset).toInt()
                    System.arraycopy(netChunkBytes, srcStart, audioData, dstStart, copyLen)
                }
                if (overlapEnd >= chEnd) chunkIdx++ else break
            }
        }

        fun isDone(): Boolean = chunkIdx >= sortedChunks.size

        fun getAudioData(): ByteArray = audioData
    }

    fun coalesceChunkSpans(sortedChunks: List<AudioChunk>, maxGapBytes: Long): Pair<List<ChunkSpan>, Long> {
        if (sortedChunks.isEmpty()) return emptyList<ChunkSpan>() to 0L
        val spans = mutableListOf<ChunkSpan>()
        var curStart = sortedChunks[0].offset
        var curEnd = curStart + sortedChunks[0].size
        var curList = mutableListOf(sortedChunks[0])

        for (i in 1 until sortedChunks.size) {
            val ch = sortedChunks[i]
            if (ch.size <= 0) continue
            val chEnd = ch.offset + ch.size
            if (ch.offset - curEnd <= maxGapBytes) {
                curEnd = max(curEnd, chEnd)
                curList.add(ch)
            } else {
                spans.add(ChunkSpan(curStart, curEnd, curList))
                curStart = ch.offset
                curEnd = chEnd
                curList = mutableListOf(ch)
            }
        }
        spans.add(ChunkSpan(curStart, curEnd, curList))
        val totalSpanBytes = spans.sumOf { it.end - it.start }
        return spans to totalSpanBytes
    }

    private fun parseContentRangeHeader(header: String?): Triple<Long, Long, Long>? {
        if (header.isNullOrBlank()) return null
        val m = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE).find(header) ?: return null
        val start = m.groupValues[1].toLongOrNull() ?: return null
        val end = m.groupValues[2].toLongOrNull() ?: return null
        val total = if (m.groupValues[3] == "*") 0L else m.groupValues[3].toLongOrNull() ?: 0L
        return Triple(start, end, total)
    }

    fun extractMultipartBoundary(contentType: String?): String? {
        val ct = contentType ?: return null
        if (!ct.contains("multipart/byteranges", ignoreCase = true)) return null
        val m = Regex(""";\s*boundary=(?:"([^"]+)"|([^;\s]+))""", RegexOption.IGNORE_CASE).find(ct) ?: return null
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim().ifEmpty { null }
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, startOffset: Int): Int {
        val nLen = needle.size
        val limit = haystack.size - nLen
        if (nLen == 0 || startOffset < 0 || startOffset > limit) return -1
        val first = needle[0]
        for (i in startOffset..limit) {
            if (haystack[i] != first) continue
            var matched = true
            for (j in 1 until nLen) {
                if (haystack[i + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
        }
        return -1
    }

    fun parseMultipartByteRanges(bodyBytes: ByteArray, boundary: String?): List<MultipartRangePart> {
        if (bodyBytes.isEmpty() || boundary.isNullOrBlank()) return emptyList()
        val delim = "--$boundary".toByteArray(StandardCharsets.US_ASCII)
        val crlf2 = byteArrayOf(13, 10, 13, 10)
        val lf2 = byteArrayOf(10, 10)
        val parts = mutableListOf<MultipartRangePart>()

        var cursor = indexOfBytes(bodyBytes, delim, 0)
        while (cursor != -1) {
            var pos = cursor + delim.size
            if (pos + 1 < bodyBytes.size && bodyBytes[pos] == 45.toByte() && bodyBytes[pos + 1] == 45.toByte()) {
                break
            }
            if (pos + 1 < bodyBytes.size && bodyBytes[pos] == 13.toByte() && bodyBytes[pos + 1] == 10.toByte()) {
                pos += 2
            } else if (pos < bodyBytes.size && bodyBytes[pos] == 10.toByte()) {
                pos += 1
            }

            var hdrDelimLen = 4
            var hdrEnd = indexOfBytes(bodyBytes, crlf2, pos)
            val lfEnd = indexOfBytes(bodyBytes, lf2, pos)
            if (hdrEnd == -1 || (lfEnd != -1 && lfEnd < hdrEnd)) {
                hdrEnd = lfEnd
                hdrDelimLen = 2
            }
            if (hdrEnd == -1) break

            val headerText = String(bodyBytes, pos, hdrEnd - pos, StandardCharsets.US_ASCII)
            val crLine = Regex("""content-range:\s*([^\r\n]+)""", RegexOption.IGNORE_CASE)
                .find(headerText)?.groupValues?.get(1)
            val rangeInfo = parseContentRangeHeader(crLine) ?: break
            val dataStart = hdrEnd + hdrDelimLen
            val expectedLenLong = rangeInfo.second - rangeInfo.first + 1L
            if (expectedLenLong < 0L || expectedLenLong > Int.MAX_VALUE) break
            val dataEnd = dataStart + expectedLenLong.toInt()
            if (dataEnd > bodyBytes.size) break

            parts.add(
                MultipartRangePart(
                    start = rangeInfo.first,
                    end = rangeInfo.second,
                    total = rangeInfo.third,
                    bytes = bodyBytes.copyOfRange(dataStart, dataEnd)
                )
            )
            cursor = indexOfBytes(bodyBytes, delim, dataEnd)
        }
        return parts
    }

    fun buildMultiRangeBatches(
        spans: List<ChunkSpan>,
        maxRanges: Int = 50,
        maxHeaderChars: Int = 1600
    ): List<MultiRangeBatch> {
        if (spans.isEmpty()) return emptyList()
        val batches = mutableListOf<MultiRangeBatch>()
        var curSpans = mutableListOf<ChunkSpan>()
        var curParts = mutableListOf<String>()
        var curLen = 6

        for (span in spans) {
            val partStr = "${span.start}-${span.end - 1}"
            val addLen = (if (curParts.isNotEmpty()) 1 else 0) + partStr.length
            if (curSpans.isNotEmpty() && (curSpans.size >= maxRanges || curLen + addLen > maxHeaderChars)) {
                batches.add(MultiRangeBatch(curSpans, "bytes=${curParts.joinToString(",")}"))
                curSpans = mutableListOf()
                curParts = mutableListOf()
                curLen = 6
            }
            curSpans.add(span)
            curParts.add(partStr)
            curLen += (if (curParts.size > 1) 1 else 0) + partStr.length
        }
        if (curSpans.isNotEmpty()) {
            batches.add(MultiRangeBatch(curSpans, "bytes=${curParts.joinToString(",")}"))
        }
        return batches
    }

    private fun buildRequest(url: String, headers: Map<String, String>, range: String? = null): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (v.isNotBlank()) builder.header(k, v) }
        if (!range.isNullOrBlank()) builder.header("Range", range)
        return builder.build()
    }

    private fun fetchHttpRange(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        start: Long,
        endInclusive: Long
    ): Pair<ByteArray, Long>? {
        val req = buildRequest(url, headers, "bytes=$start-$endInclusive")
        var lastError: IOException? = null
        for (attempt in 0 until 3) {
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.code != 206) return null
                    val total = parseContentRangeHeader(resp.header("Content-Range"))?.third ?: 0L
                    val bytes = resp.body?.bytes() ?: return null
                    return bytes to total
                }
            } catch (e: IOException) {
                lastError = e
                if (attempt < 2) {
                    runCatching { Thread.sleep(500L * (attempt + 1)) }
                }
            }
        }
        throw lastError ?: IOException("读取 MP4 Range 分片失败")
    }

    private fun probeMultiRangeSupport(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        totalSize: Long
    ): Boolean {
        if (totalSize < 32L) return false
        return try {
            val req = buildRequest(url, headers, "bytes=0-3, 8-11")
            client.newCall(req).execute().use { resp ->
                if (resp.code != 206) return false
                val boundary = extractMultipartBoundary(resp.header("Content-Type")) ?: return false
                val body = resp.body?.bytes() ?: return false
                val parts = parseMultipartByteRanges(body, boundary)
                parts.size == 2 &&
                    parts[0].start == 0L && parts[0].end == 3L &&
                    parts[1].start == 8L && parts[1].end == 11L
            }
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun extractAudioM4aToStream(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
        output: OutputStream,
        onProgress: ((ExtractionProgress) -> Unit)? = null
    ): ExtractionResult = withContext(Dispatchers.IO) {
        onProgress?.invoke(ExtractionProgress(null, 0L, 0L, "正在探测 MP4 音轨索引 (moov)..."))
        val initialProbe = fetchHttpRange(client, url, headers, 0L, (PROBE_CHUNK_BYTES - 1).toLong())
            ?: throw IOException("服务器不支持 Range 或无法读取 MP4 文件头")
        val (probeBytes, totalSize) = initialProbe
        if (probeBytes.size < 16 || totalSize <= 0L) {
            throw IOException("无效的 MP4 头部信息")
        }

        val topBoxes = readTopLevelBoxes(probeBytes, 0L)
        if (topBoxes.isEmpty() || topBoxes[0].type != "ftyp") {
            throw IOException("非标准 MP4 容器（缺少 ftyp）")
        }

        var moovBytes: ByteArray? = null
        val headMoov = topBoxes.firstOrNull { it.type == "moov" }
        if (headMoov != null) {
            val sz = headMoov.size ?: (totalSize - headMoov.offset)
            if (sz > MAX_MOOV_BYTES) throw IOException("moov 索引过大")
            moovBytes = if (headMoov.offset + sz <= probeBytes.size) {
                probeBytes.copyOfRange(headMoov.offset.toInt(), (headMoov.offset + sz).toInt())
            } else {
                fetchHttpRange(client, url, headers, headMoov.offset, headMoov.offset + sz - 1)?.first
            }
        } else {
            val lastKnown = topBoxes.last()
            val lastSz = lastKnown.size
            if (lastSz != null && lastSz > 0L) {
                var cursor = lastKnown.offset + lastSz
                var hops = 0
                while (cursor + 8L <= totalSize && hops < 16) {
                    coroutineContext.ensureActive()
                    hops++
                    val stepEnd = min(totalSize - 1L, cursor + PROBE_CHUNK_BYTES - 1L)
                    val step = fetchHttpRange(client, url, headers, cursor, stepEnd) ?: break
                    if (step.first.size < 8) break
                    val hdr = readBoxHeader(step.first, 0, cursor) ?: break
                    val boxSize = hdr.size ?: (totalSize - cursor)
                    if (boxSize < hdr.headerSize) break
                    if (hdr.type == "moov") {
                        if (boxSize > MAX_MOOV_BYTES) throw IOException("moov 索引过大")
                        moovBytes = if (boxSize <= step.first.size) {
                            step.first.copyOfRange(0, boxSize.toInt())
                        } else {
                            fetchHttpRange(client, url, headers, cursor, cursor + boxSize - 1L)?.first
                        }
                        break
                    }
                    cursor += boxSize
                }
            }
        }

        val finalMoov = moovBytes ?: throw IOException("未能定位 MP4 音轨索引 (moov)")
        val parsed = parseMp4AudioTrackFromMoov(finalMoov)
            ?: throw IOException("该 MP4 未包含可用音频轨（可能为无声 PPT/采集卡机位）")

        val (spans, totalSpanBytes) = coalesceChunkSpans(parsed.chunks, 256L * 1024L)
        var strategy = ""
        var downloadedBytes = 0L
        lateinit var audioData: ByteArray

        if (spans.size <= 120 && totalSpanBytes <= totalSize * 0.65) {
            strategy = "range-sparse"
            audioData = ByteArray(parsed.totalAudioBytes)
            val nextIdx = AtomicInteger(0)
            val doneBytes = AtomicLong(0L)
            val workerCount = min(4, spans.size)
            coroutineScope {
                (0 until workerCount).map {
                    async(Dispatchers.IO) {
                        while (true) {
                            ensureActive()
                            val idx = nextIdx.getAndIncrement()
                            if (idx >= spans.size) break
                            val span = spans[idx]
                            val rangeRes = fetchHttpRange(client, url, headers, span.start, span.end - 1L)
                                ?: throw IOException("服务器未返回 Range 分片")
                            for (ch in span.chunks) {
                                val localStart = (ch.offset - span.start).toInt()
                                System.arraycopy(rangeRes.first, localStart, audioData, ch.packedOffset, ch.size)
                            }
                            val dl = doneBytes.addAndGet(span.end - span.start)
                            val pct = ((dl * 100L) / max(1L, totalSpanBytes)).toInt().coerceIn(0, 99)
                            onProgress?.invoke(
                                ExtractionProgress(pct, dl, totalSpanBytes, "按需拉取纯音轨 ($pct% · 跳过视频画面)...")
                            )
                        }
                    }
                }.awaitAll()
            }
            downloadedBytes = doneBytes.get()
        } else {
            var multiSucceeded = false
            onProgress?.invoke(ExtractionProgress(null, 0L, totalSize, "探测服务器 Multi-Range 支持..."))
            if (probeMultiRangeSupport(client, url, headers, totalSize)) {
                val (tightSpans, tightBytes) = coalesceChunkSpans(parsed.chunks, 2048L)
                if (tightBytes <= totalSize * 0.85) {
                    val batches = buildMultiRangeBatches(tightSpans)
                    val tempAudio = ByteArray(parsed.totalAudioBytes)
                    val targetBytes = max(1L, tightBytes)
                    val nextBatch = AtomicInteger(0)
                    val doneBytes = AtomicLong(0L)
                    val fallback = AtomicBoolean(false)
                    val workers = min(4, batches.size)

                    coroutineScope {
                        (0 until workers).map {
                            async(Dispatchers.IO) {
                                while (!fallback.get()) {
                                    ensureActive()
                                    val bIdx = nextBatch.getAndIncrement()
                                    if (bIdx >= batches.size) break
                                    val batch = batches[bIdx]
                                    val req = buildRequest(url, headers, batch.rangeHeader)
                                    client.newCall(req).execute().use { resp ->
                                        if (resp.code != 206) {
                                            fallback.set(true)
                                            return@use
                                        }
                                        val boundary = extractMultipartBoundary(resp.header("Content-Type"))
                                        val bodyBytes = resp.body?.bytes()
                                        if (bodyBytes == null) {
                                            fallback.set(true)
                                            return@use
                                        }
                                        if (boundary != null) {
                                            val parts = parseMultipartByteRanges(bodyBytes, boundary)
                                            if (parts.size != batch.spans.size) {
                                                fallback.set(true)
                                                return@use
                                            }
                                            val byStart = parts.associateBy { it.start }
                                            for (span in batch.spans) {
                                                val part = byStart[span.start]
                                                if (part == null || part.end != span.end - 1L) {
                                                    fallback.set(true)
                                                    return@use
                                                }
                                                for (ch in span.chunks) {
                                                    val localStart = (ch.offset - span.start).toInt()
                                                    System.arraycopy(part.bytes, localStart, tempAudio, ch.packedOffset, ch.size)
                                                }
                                            }
                                            val dl = doneBytes.addAndGet(bodyBytes.size.toLong())
                                            val pct = ((dl * 100L) / targetBytes).toInt().coerceIn(0, 99)
                                            val dlMb = String.format("%.1f", dl / (1024.0 * 1024.0))
                                            val totMb = String.format("%.1f", targetBytes / (1024.0 * 1024.0))
                                            onProgress?.invoke(
                                                ExtractionProgress(pct, dl, targetBytes, "Multi-Range 仅拉音轨 ($pct% · $dlMb/$totMb MB)...")
                                            )
                                        } else if (batch.spans.size == 1 && bodyBytes.size >= (batch.spans[0].end - batch.spans[0].start)) {
                                            val span = batch.spans[0]
                                            for (ch in span.chunks) {
                                                val localStart = (ch.offset - span.start).toInt()
                                                System.arraycopy(bodyBytes, localStart, tempAudio, ch.packedOffset, ch.size)
                                            }
                                            doneBytes.addAndGet(bodyBytes.size.toLong())
                                        } else {
                                            fallback.set(true)
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }

                    if (!fallback.get()) {
                        audioData = tempAudio
                        downloadedBytes = doneBytes.get()
                        strategy = "range-multi"
                        multiSucceeded = true
                    }
                }
            }

            if (!multiSucceeded) {
                strategy = "streaming-strip"
                val collector = StreamAudioChunkCollector(parsed.chunks, parsed.totalAudioBytes)
                val req = buildRequest(url, headers)
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("流式分离失败 (HTTP ${resp.code})")
                    val stream = resp.body?.byteStream() ?: throw IOException("响应体为空")
                    val buf = ByteArray(64 * 1024)
                    var offset = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = stream.read(buf)
                        if (read == -1) break
                        if (read > 0) {
                            collector.push(buf, read, offset)
                            offset += read
                            downloadedBytes = offset
                            val pct = if (totalSize > 0L) ((offset * 100L) / totalSize).toInt().coerceIn(0, 99) else null
                            val audioMb = String.format("%.1f", parsed.totalAudioBytes / (1024.0 * 1024.0))
                            onProgress?.invoke(
                                ExtractionProgress(
                                    pct,
                                    offset,
                                    totalSize,
                                    if (pct != null) "流式剥离视频帧 ($pct% · 仅保留 $audioMb MB 音轨)..." else "流式剥离视频帧..."
                                )
                            )
                            if (collector.isDone()) break
                        }
                    }
                }
                audioData = collector.getAudioData()
            }
        }

        coroutineContext.ensureActive()
        onProgress?.invoke(ExtractionProgress(99, downloadedBytes, totalSize, "正在封装 .m4a..."))
        writeAudioOnlyM4aToStream(parsed, audioData, output)

        ExtractionResult(
            strategy = strategy,
            audioBytes = parsed.totalAudioBytes.toLong(),
            sourceBytes = totalSize,
            downloadedBytes = downloadedBytes,
            durationSec = parsed.durationSec
        )
    }
}

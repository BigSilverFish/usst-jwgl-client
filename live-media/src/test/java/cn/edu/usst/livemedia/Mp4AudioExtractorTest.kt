package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.export.Mp4AudioExtractor
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Mp4AudioExtractorTest {

    private fun u32(v: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()).array()

    private fun u64(v: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

    private fun ascii(s: String): ByteArray = s.toByteArray(Charsets.US_ASCII)

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    private fun box(type: String, payload: ByteArray): ByteArray =
        concat(u32(8L + payload.size), ascii(type), payload)

    private fun fullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray {
        val vf = byteArrayOf(
            (version and 0xFF).toByte(),
            ((flags ushr 16) and 0xFF).toByte(),
            ((flags ushr 8) and 0xFF).toByte(),
            (flags and 0xFF).toByte()
        )
        return box(type, concat(vf, payload))
    }

    private fun buildTrackBox(
        handlerType: String,
        sampleSizes: IntArray,
        stscEntries: List<Pair<Int, Int>>,
        chunkOffsets: LongArray,
        useCo64: Boolean
    ): ByteArray {
        val hdlr = fullBox(
            "hdlr",
            0,
            0,
            concat(ByteArray(4), ascii(handlerType), ByteArray(12), ascii("$handlerType\u0000"))
        )
        val stszSizes = concat(*sampleSizes.map { u32(it.toLong()) }.toTypedArray())
        val stsz = fullBox("stsz", 0, 0, concat(u32(0), u32(sampleSizes.size.toLong()), stszSizes))

        val stscBody = concat(
            u32(stscEntries.size.toLong()),
            *stscEntries.map { (first, spc) -> concat(u32(first.toLong()), u32(spc.toLong()), u32(1)) }.toTypedArray()
        )
        val stsc = fullBox("stsc", 0, 0, stscBody)

        val chunkBox = if (useCo64) {
            fullBox("co64", 0, 0, concat(u32(chunkOffsets.size.toLong()), *chunkOffsets.map { u64(it) }.toTypedArray()))
        } else {
            fullBox("stco", 0, 0, concat(u32(chunkOffsets.size.toLong()), *chunkOffsets.map { u32(it) }.toTypedArray()))
        }
        val stbl = box("stbl", concat(stsz, stsc, chunkBox))
        val minf = box("minf", stbl)
        val mdia = box("mdia", concat(hdlr, minf))
        return box("trak", mdia)
    }

    private fun buildSyntheticMp4(moovAtTail: Boolean = false, useCo64: Boolean = false): Pair<ByteArray, ByteArray> {
        val ftyp = box("ftyp", concat(ascii("isom"), u32(0x200), ascii("isommp41")))
        val mvhd = fullBox("mvhd", 0, 0, concat(u32(0), u32(0), u32(1000), u32(5000), ByteArray(80)))

        val v0 = ByteArray(16) { 0xAA.toByte() }
        val a0 = byteArrayOf(1, 2, 3, 4, 5, 6)
        val v1 = ByteArray(20) { 0xBB.toByte() }
        val a1 = byteArrayOf(11, 12, 13, 14, 15, 16, 17, 18)
        val a2 = byteArrayOf(21, 22, 23, 24)
        val expectedAudio = concat(a0, a1, a2)

        val mdatPayload = concat(v0, a0, v1, a1, a2)
        val mdat = box("mdat", mdatPayload)

        fun buildMoov(mdatDataStart: Long): ByteArray {
            val vOffsets = longArrayOf(mdatDataStart, mdatDataStart + 16 + 6)
            val aOffsets = longArrayOf(
                mdatDataStart + 16,
                mdatDataStart + 16 + 6 + 20,
                mdatDataStart + 16 + 6 + 20 + 8
            )
            val videoTrak = buildTrackBox("vide", intArrayOf(16, 20), listOf(1 to 1), vOffsets, useCo64)
            val audioTrak = buildTrackBox("soun", intArrayOf(2, 4, 4, 4, 4), listOf(1 to 2, 3 to 1), aOffsets, useCo64)
            return box("moov", concat(mvhd, videoTrak, audioTrak))
        }

        return if (moovAtTail) {
            val mdatDataStart = (ftyp.size + 8).toLong()
            val moov = buildMoov(mdatDataStart)
            concat(ftyp, mdat, moov) to expectedAudio
        } else {
            val dummy = buildMoov(0L)
            val mdatDataStart = (ftyp.size + dummy.size + 8).toLong()
            val realMoov = buildMoov(mdatDataStart)
            concat(ftyp, realMoov, mdat) to expectedAudio
        }
    }

    @Test
    fun parseAndRemuxHeadAndTailCo64Mp4() {
        for ((tail, co64) in listOf(false to false, true to false, true to true)) {
            val (mp4, expectedAudio) = buildSyntheticMp4(moovAtTail = tail, useCo64 = co64)
            val top = Mp4AudioExtractor.readTopLevelBoxes(mp4)
            val moovBox = top.first { it.type == "moov" }
            val moovBytes = mp4.copyOfRange(moovBox.offset.toInt(), (moovBox.offset + moovBox.size!!).toInt())
            val parsed = Mp4AudioExtractor.parseMp4AudioTrackFromMoov(moovBytes)
            assertNotNull(parsed)
            assertEquals(expectedAudio.size, parsed!!.totalAudioBytes)

            val collector = Mp4AudioExtractor.StreamAudioChunkCollector(parsed.chunks, parsed.totalAudioBytes)
            var off = 0
            while (off < mp4.size) {
                val len = minOf(19, mp4.size - off)
                collector.push(mp4.copyOfRange(off, off + len), len, off.toLong())
                off += len
            }
            assertTrue(collector.isDone())
            assertArrayEquals(expectedAudio, collector.getAudioData())

            val m4a = Mp4AudioExtractor.buildAudioOnlyM4a(parsed, collector.getAudioData())
            val m4aTop = Mp4AudioExtractor.readTopLevelBoxes(m4a)
            assertEquals(listOf("ftyp", "moov", "mdat"), m4aTop.map { it.type })
        }
    }

    @Test
    fun parseMultipartByteRangesPreservesBinaryNullsAndCrlf() {
        val boundary = "BOUNDARY_99"
        val ct = "multipart/byteranges; boundary=\"$boundary\""
        assertEquals(boundary, Mp4AudioExtractor.extractMultipartBoundary(ct))

        val p0 = byteArrayOf(0, 13, 10, 45, 45, 66)
        val p1 = byteArrayOf(99, 0, 1, 2)
        val body = concat(
            ascii("--$boundary\r\nContent-Range: bytes 10-15/100\r\nContent-Type: application/octet-stream\r\n\r\n"),
            p0,
            ascii("\r\n--$boundary\r\nContent-Range: bytes 30-33/100\r\n\r\n"),
            p1,
            ascii("\r\n--$boundary--\r\n")
        )
        val parts = Mp4AudioExtractor.parseMultipartByteRanges(body, boundary)
        assertEquals(2, parts.size)
        assertEquals(10L, parts[0].start)
        assertArrayEquals(p0, parts[0].bytes)
        assertEquals(30L, parts[1].start)
        assertArrayEquals(p1, parts[1].bytes)
    }

    @Test
    fun buildMultiRangeBatchesRespectsLimits() {
        val spans = (0 until 125).map { i ->
            Mp4AudioExtractor.ChunkSpan(i * 100L, i * 100L + 50L, emptyList())
        }
        val batches = Mp4AudioExtractor.buildMultiRangeBatches(spans, maxRanges = 50, maxHeaderChars = 1600)
        assertEquals(3, batches.size)
        assertEquals(50, batches[0].spans.size)
        assertTrue(batches.all { it.rangeHeader.startsWith("bytes=") && it.rangeHeader.length <= 1600 })
    }

    @Test
    fun mockServerExtractSupportsRangeAndStreamingFallback() = runTest {
        val (mp4, expectedAudio) = buildSyntheticMp4(moovAtTail = true, useCo64 = false)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == null || range.contains(",")) {
                    return MockResponse().setResponseCode(200).setBody(Buffer().write(mp4))
                }
                val m = Regex("""bytes=(\d+)-(\d+)""").find(range)!!
                val start = m.groupValues[1].toInt()
                val end = minOf(mp4.size - 1, m.groupValues[2].toInt())
                val slice = mp4.copyOfRange(start, end + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${mp4.size}")
                    .setBody(Buffer().write(slice))
            }
        }
        server.start()
        try {
            val out = ByteArrayOutputStream()
            val result = Mp4AudioExtractor.extractAudioM4aToStream(
                client = OkHttpClient(),
                url = server.url("/video.mp4").toString(),
                output = out
            )
            assertEquals("range-sparse", result.strategy)
            val m4a = out.toByteArray()
            val top = Mp4AudioExtractor.readTopLevelBoxes(m4a)
            val mdat = top.first { it.type == "mdat" }
            val actualPayload = m4a.copyOfRange(
                (mdat.offset + mdat.headerSize).toInt(),
                (mdat.offset + mdat.size!!).toInt()
            )
            assertArrayEquals(expectedAudio, actualPayload)
        } finally {
            server.shutdown()
        }
    }
}

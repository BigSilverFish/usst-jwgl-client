package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.subtitle.FlvAudioDemuxer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class FlvAudioDemuxerTest {

    private fun writeFlvTag(out: ByteArrayOutputStream, tagType: Int, tsMs: Int, data: ByteArray) {
        out.write(tagType and 0x1F)
        out.write((data.size ushr 16) and 0xFF)
        out.write((data.size ushr 8) and 0xFF)
        out.write(data.size and 0xFF)
        out.write((tsMs ushr 16) and 0xFF)
        out.write((tsMs ushr 8) and 0xFF)
        out.write(tsMs and 0xFF)
        out.write((tsMs ushr 24) and 0xFF)
        out.write(byteArrayOf(0, 0, 0)) // StreamID = 0
        out.write(data)
        val total = 11 + data.size
        out.write(byteArrayOf(((total ushr 24) and 0xFF).toByte(), ((total ushr 16) and 0xFF).toByte(), ((total ushr 8) and 0xFF).toByte(), (total and 0xFF).toByte()))
    }

    @Test
    fun parseAacAudioSpecificConfigAndDemuxFlvAudioTags() {
        // 0x12 0x10 = AAC-LC (2), 44100 Hz (index 4), stereo (2)
        val (sr, ch) = FlvAudioDemuxer.parseAacAudioSpecificConfig(byteArrayOf(0x12, 0x10))
        assertEquals(44100, sr)
        assertEquals(2, ch)

        val baos = ByteArrayOutputStream()
        baos.write(byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 5, 0, 0, 0, 9))
        baos.write(ByteArray(4)) // PrevTagSize0

        // Video tag (should be skipped cleanly)
        writeFlvTag(baos, 9, 0, byteArrayOf(0x17, 0x00, 0x00, 0x00, 0x00))
        // Audio sequence header tag (soundFormat=10 => 0xAF, aacPacketType=0)
        writeFlvTag(baos, 8, 120, byteArrayOf(0xAF.toByte(), 0x00, 0x12, 0x10))
        // Audio raw AAC tag (soundFormat=10 => 0xAF, aacPacketType=1)
        writeFlvTag(baos, 8, 250, byteArrayOf(0xAF.toByte(), 0x01, 0x21, 0x10, 0x04))

        val collected = mutableListOf<FlvAudioDemuxer.FlvAudioTag>()
        FlvAudioDemuxer().readAudioTags(ByteArrayInputStream(baos.toByteArray())) { tag ->
            collected.add(tag)
        }

        assertEquals(2, collected.size)
        assertEquals(0, collected[0].aacPacketType)
        assertArrayEquals(byteArrayOf(0x12, 0x10), collected[0].payload)
        assertEquals(1, collected[1].aacPacketType)
        assertEquals(250L, collected[1].timestampMs)
        assertArrayEquals(byteArrayOf(0x21, 0x10, 0x04), collected[1].payload)
    }
}

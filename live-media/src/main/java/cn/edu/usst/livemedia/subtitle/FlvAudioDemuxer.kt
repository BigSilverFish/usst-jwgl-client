package cn.edu.usst.livemedia.subtitle

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Demuxes live HTTP-FLV streams (soundFormat=10 AAC) in pure Kotlin and decodes AAC frames via MediaCodec to 16kHz mono PCM16.
 * Allows real-time lecture subtitles without AudioPlaybackCapture screen-record confirmation prompts.
 */
class FlvAudioDemuxer {

    companion object {
        private val AAC_SAMPLE_RATES = intArrayOf(
            96000, 88200, 64000, 48000, 44100, 32000,
            24000, 22050, 16000, 12000, 11025, 8000, 7350
        )

        fun parseAacAudioSpecificConfig(asc: ByteArray): Pair<Int, Int> {
            if (asc.size < 2) return 44100 to 1
            val b0 = asc[0].toInt() and 0xFF
            val b1 = asc[1].toInt() and 0xFF
            val freqIdx = ((b0 and 0x07) shl 1) or ((b1 ushr 7) and 0x01)
            val channels = (b1 ushr 3) and 0x0F
            val sampleRate = AAC_SAMPLE_RATES.getOrElse(freqIdx) { 44100 }
            return sampleRate to channels.coerceAtLeast(1)
        }
    }

    data class FlvAudioTag(
        val timestampMs: Long,
        val aacPacketType: Int, // 0 = AudioSpecificConfig, 1 = Raw AAC frame
        val payload: ByteArray
    )

    fun readAudioTags(
        input: InputStream,
        shouldStop: () -> Boolean = { false },
        onTag: (FlvAudioTag) -> Unit
    ) {
        val hdr = ByteArray(13) // 9-byte FLV header + 4-byte PreviousTagSize0
        readFullyOrThrow(input, hdr)
        if (hdr[0] != 'F'.code.toByte() || hdr[1] != 'L'.code.toByte() || hdr[2] != 'V'.code.toByte()) {
            throw IllegalArgumentException("非标准 FLV 直播流头部")
        }

        val tagHdr = ByteArray(11)
        val prevSizeBuf = ByteArray(4)
        while (!shouldStop()) {
            val n = readBytesLenient(input, tagHdr)
            if (n < 11) break

            val tagType = tagHdr[0].toInt() and 0x1F
            val dataSize = ((tagHdr[1].toInt() and 0xFF) shl 16) or
                ((tagHdr[2].toInt() and 0xFF) shl 8) or
                (tagHdr[3].toInt() and 0xFF)
            val tsLower = ((tagHdr[4].toInt() and 0xFF) shl 16) or
                ((tagHdr[5].toInt() and 0xFF) shl 8) or
                (tagHdr[6].toInt() and 0xFF)
            val tsExt = (tagHdr[7].toInt() and 0xFF) shl 24
            val timestampMs = (tsExt or tsLower).toLong() and 0xFFFFFFFFL

            if (tagType == 8 && dataSize >= 2) {
                val data = ByteArray(dataSize)
                readFullyOrThrow(input, data)
                val headerByte = data[0].toInt() and 0xFF
                val soundFormat = (headerByte ushr 4) and 0x0F
                if (soundFormat == 10) { // AAC
                    val aacPacketType = data[1].toInt() and 0xFF
                    val aacPayload = data.copyOfRange(2, data.size)
                    onTag(FlvAudioTag(timestampMs, aacPacketType, aacPayload))
                }
            } else if (dataSize > 0) {
                skipFullyOrThrow(input, dataSize.toLong())
            }

            if (readBytesLenient(input, prevSizeBuf) < 4) break
        }
    }

    class LiveAacDecoderSession(
        private val onPcm16k: (ShortArray) -> Unit
    ) : AutoCloseable {
        private var codec: MediaCodec? = null
        private var sampleRate = 44100
        private var channels = 1
        private var resampler = MediaCodecPcmDecoder.LinearPcmResampler(44100, 16000)
        private val bufferInfo = MediaCodec.BufferInfo()

        fun feedTag(tag: FlvAudioTag) {
            if (tag.aacPacketType == 0) {
                initCodecWithAsc(tag.payload)
                return
            }
            val c = codec ?: return
            if (tag.payload.isEmpty()) return
            val inIdx = c.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                val buf = c.getInputBuffer(inIdx)
                buf?.clear()
                buf?.put(tag.payload)
                c.queueInputBuffer(inIdx, 0, tag.payload.size, tag.timestampMs * 1000L, 0)
            }
            drainOutput(c)
        }

        private fun initCodecWithAsc(asc: ByteArray) {
            close()
            val (sr, ch) = parseAacAudioSpecificConfig(asc)
            sampleRate = sr
            channels = ch
            resampler = MediaCodecPcmDecoder.LinearPcmResampler(sr, 16000)

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch).apply {
                setInteger(MediaFormat.KEY_IS_ADTS, 0)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setByteBuffer("csd-0", ByteBuffer.wrap(asc))
            }
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(format, null, null, 0)
                start()
            }
        }

        private fun drainOutput(c: MediaCodec) {
            while (true) {
                val outIdx = c.dequeueOutputBuffer(bufferInfo, 0L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = c.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            resampler.updateSourceRate(sampleRate)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }

                    outIdx >= 0 -> {
                        val outBuf = c.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val shorts = ShortArray(bufferInfo.size / 2)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                            val mono = MediaCodecPcmDecoder.mixToMono(shorts, channels)
                            val pcm16k = resampler.pushMono(mono)
                            if (pcm16k.isNotEmpty()) onPcm16k(pcm16k)
                        }
                        c.releaseOutputBuffer(outIdx, false)
                    }

                    else -> break
                }
            }
        }

        override fun close() {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
        }
    }

    private fun readBytesLenient(input: InputStream, dest: ByteArray): Int {
        var offset = 0
        while (offset < dest.size) {
            val r = input.read(dest, offset, dest.size - offset)
            if (r == -1) break
            offset += r
        }
        return offset
    }

    private fun readFullyOrThrow(input: InputStream, dest: ByteArray) {
        if (readBytesLenient(input, dest) < dest.size) {
            throw EOFException("FLV 流意外结束")
        }
    }

    private fun skipFullyOrThrow(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val r = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (r == -1) throw EOFException("FLV 跳转时流意外结束")
                remaining -= r
            }
        }
    }
}

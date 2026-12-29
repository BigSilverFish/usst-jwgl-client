package androidx.media3.decoder.ffmpeg

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import cn.edu.usst.livemedia.subtitle.MediaCodecPcmDecoder
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.locks.LockSupport
import kotlin.math.sqrt

/**
 * Direct in-process C FFmpeg audio decoder bridge via Jellyfin Media3 FFmpeg extension.
 * Lives in package `androidx.media3.decoder.ffmpeg` to access package-private `FfmpegAudioDecoder`
 * without reflection, bypassing Android's cross-process `media.swcodec` Binder IPC bottleneck.
 */
@OptIn(UnstableApi::class)
object InProcessFfmpegAudioBridge {

    private const val TAG = "InProcessFfmpeg"

    fun isSupported(mimeType: String): Boolean = runCatching {
        FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mimeType)
    }.getOrDefault(false)

    fun decodeAudioTrackTo16kPcm(
        extractor: MediaExtractor,
        trackFormat: MediaFormat,
        outputPcmFile: File,
        shouldContinue: () -> Boolean,
        onProgress: ((Int, String) -> Unit)? = null
    ): MediaCodecPcmDecoder.DecodedPcmFile {
        val startElapsedMs = SystemClock.elapsedRealtime()
        val mime = trackFormat.getString(MediaFormat.KEY_MIME)
            ?: error("Missing MIME type in audio track format")
        val initRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 44100
        val initChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else 1
        val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
            trackFormat.getLong(MediaFormat.KEY_DURATION)
        } else 0L

        val initData = buildList {
            for (key in arrayOf("csd-0", "csd-1", "csd-2")) {
                val csd = trackFormat.getByteBuffer(key) ?: continue
                val dup = csd.duplicate()
                val bytes = ByteArray(dup.remaining())
                dup.get(bytes)
                add(bytes)
            }
        }

        val format = Format.Builder()
            .setSampleMimeType(mime)
            .setSampleRate(initRate)
            .setChannelCount(initChannels)
            .setInitializationData(initData)
            .build()

        val decoder = FfmpegAudioDecoder(format, 16, 16, 16384, false)
        val writer = MediaCodecPcmDecoder.Pcm16kStreamWriter(outputPcmFile, initRate, initChannels)
        var rawShorts = ShortArray(4096)
        var inputDone = false
        var outputDone = false
        var lastReportedPct = -1

        try {
            writer.stream.use {
                while (!outputDone) {
                    if (!shouldContinue()) {
                        throw CancellationException("Audio decode cancelled")
                    }

                    var madeProgress = false

                    while (!inputDone) {
                        val inBuf = decoder.dequeueInputBuffer() ?: break
                        madeProgress = true
                        inBuf.clear()
                        val sampleSize = if (Build.VERSION.SDK_INT >= 28) extractor.sampleSize else -1L
                        val estSampleSize = sampleSize.takeIf { it in 1L..1_048_576L }?.toInt() ?: 65536
                        inBuf.ensureSpaceForWrite(estSampleSize.coerceAtLeast(16384))
                        val bufData = inBuf.data ?: error("DecoderInputBuffer has null data")
                        bufData.clear()
                        val readBytes = extractor.readSampleData(bufData, 0)
                        if (readBytes < 0) {
                            inBuf.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                            bufData.limit(0)
                            bufData.position(0)
                            decoder.queueInputBuffer(inBuf)
                            inputDone = true
                        } else {
                            bufData.limit(readBytes)
                            bufData.position(0)
                            inBuf.timeUs = extractor.sampleTime
                            decoder.queueInputBuffer(inBuf)
                            extractor.advance()
                        }
                    }

                    while (!outputDone) {
                        val outBuf = decoder.dequeueOutputBuffer() ?: break
                        madeProgress = true
                        try {
                            if (outBuf.isEndOfStream) {
                                outputDone = true
                                break
                            }
                            writer.updateFormat(decoder.sampleRate, decoder.channelCount)
                            val data = outBuf.data
                            if (data != null && data.remaining() > 0) {
                                val shortCount = data.remaining() / 2
                                if (shortCount > rawShorts.size) {
                                    rawShorts = ShortArray(shortCount)
                                }
                                data.duplicate()
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer()
                                    .get(rawShorts, 0, shortCount)
                                writer.pushInterleaved(rawShorts, shortCount)
                            }
                            if (durationUs > 0L && outBuf.timeUs > 0L) {
                                val pct = ((outBuf.timeUs * 100L) / durationUs).toInt().coerceIn(0, 99)
                                if (pct >= lastReportedPct + 5) {
                                    lastReportedPct = pct
                                    onProgress?.invoke(pct, "正在原生高速解码音轨 ($pct%)...")
                                }
                            }
                        } finally {
                            outBuf.release()
                        }
                    }

                    if (!madeProgress && !outputDone) {
                        LockSupport.parkNanos(100_000L)
                    }
                }
                writer.flushTail()
            }
        } finally {
            runCatching { decoder.release() }
        }

        val elapsedMs = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(1L)
        val decodedFile = writer.toDecodedPcmFile()
        val speedX = decodedFile.durationMs.toDouble() / elapsedMs.toDouble()
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "FFmpeg decoded %ds (%dHz %dch) in %dms (%.1fx realtime)",
                decodedFile.durationMs / 1000L,
                decodedFile.sourceSampleRate,
                decodedFile.sourceChannels,
                elapsedMs,
                speedX
            )
        )
        onProgress?.invoke(100, String.format(Locale.US, "原生解码完成 (%.1fs)", elapsedMs / 1000.0))
        return decodedFile
    }
}

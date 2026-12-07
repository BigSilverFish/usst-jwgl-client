package cn.edu.usst.livemedia.subtitle

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.decoder.ffmpeg.InProcessFfmpegAudioBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * High-throughput asynchronous MediaExtractor + MediaCodec decoder running on a dedicated high-priority HandlerThread.
 * Eliminates polling waits and per-frame allocations, uses exact integer decimation for integer-multiple rates
 * (e.g. 48kHz -> 16kHz), and streams directly to a temporary 16kHz PCM16 file with per-30ms RMS frames.
 */
object MediaCodecPcmDecoder {

    private const val TAG = "MediaCodecPcmDecoder"
    private const val TARGET_RATE = 16000
    private const val FRAME_MS = 30
    private const val FRAME_SAMPLES = (TARGET_RATE * FRAME_MS) / 1000 // 480 samples
    private const val PCM_SCALE_INV_SQ = 1.0 / (32768.0 * 32768.0)

    data class DecodedPcmFile(
        val pcmFile: File,
        val totalSamples: Int,
        val durationMs: Long,
        val sourceSampleRate: Int,
        val sourceChannels: Int,
        val frameRms: FloatArray
    ) {
        fun readSegmentSamples(startSample: Int, endSample: Int): ShortArray {
            val count = (endSample - startSample).coerceAtLeast(0)
            if (count == 0) return ShortArray(0)
            val byteBuf = ByteArray(count * 2)
            RandomAccessFile(pcmFile, "r").use { raf ->
                raf.seek(startSample.toLong() * 2L)
                raf.readFully(byteBuf)
            }
            val shorts = ShortArray(count)
            ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return shorts
        }
    }

    suspend fun decodeMediaFileTo16kPcm(
        inputFile: File,
        outputPcmFile: File,
        onProgress: ((Int, String) -> Unit)? = null
    ): DecodedPcmFile = withContext(Dispatchers.IO) {
        val startElapsedMs = SystemClock.elapsedRealtime()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var handlerThread: HandlerThread? = null
        var outStream: BufferedOutputStream? = null
        val finished = AtomicBoolean(false)

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) {
                throw IOException("媒体文件中未找到可解码音轨（可能为无声 PPT/采集卡机位）")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!

            if (InProcessFfmpegAudioBridge.isSupported(mime)) {
                try {
                    return@withContext InProcessFfmpegAudioBridge.decodeAudioTrackTo16kPcm(
                        extractor = extractor,
                        trackFormat = trackFormat,
                        outputPcmFile = outputPcmFile,
                        shouldContinue = { coroutineContext.isActive },
                        onProgress = onProgress
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "In-process FFmpeg decode failed, falling back to MediaCodec: ${t.message}")
                    runCatching { outputPcmFile.delete() }
                    runCatching { extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                }
            }

            var srcRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 44100
            var srcChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 1
            val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L

            val writer = Pcm16kStreamWriter(outputPcmFile, srcRate, srcChannels)
            outStream = writer.stream

            val thread = HandlerThread("LiveAudioDecode", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
            handlerThread = thread
            val decodeHandler = Handler(thread.looper)

            // Reusable scratch buffer accessed solely on decodeHandler
            var rawShorts = ShortArray(4096)
            var inputDone = false
            var lastReportedPct = -1

            val completion = CompletableDeferred<Unit>()
            val createdCodec = MediaCodec.createDecoderByType(mime)
            codec = createdCodec

            createdCodec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(mc: MediaCodec, index: Int) {
                    if (finished.get() || inputDone) return
                    try {
                        val inBuf = mc.getInputBuffer(index) ?: return
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            mc.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            mc.queueInputBuffer(index, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    } catch (t: Throwable) {
                        if (finished.compareAndSet(false, true)) {
                            completion.completeExceptionally(t)
                        }
                    }
                }

                override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) {
                    if (finished.get()) return
                    val newRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    } else writer.srcRate
                    val newCh = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else writer.srcChannels
                    writer.updateFormat(newRate, newCh)
                }

                override fun onOutputBufferAvailable(mc: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    if (finished.get()) return
                    try {
                        val outBuf = mc.getOutputBuffer(index)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortCount = info.size / 2
                            if (shortCount > rawShorts.size) {
                                rawShorts = ShortArray(shortCount)
                            }
                            outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(rawShorts, 0, shortCount)
                            writer.pushInterleaved(rawShorts, shortCount)
                        }

                        if (durationUs > 0L && info.presentationTimeUs > 0L) {
                            val pct = ((info.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 99)
                            if (pct >= lastReportedPct + 5) {
                                lastReportedPct = pct
                                onProgress?.invoke(pct, "正在高速解码音轨 ($pct%)...")
                            }
                        }

                        mc.releaseOutputBuffer(index, false)

                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            writer.flushTail()
                            if (finished.compareAndSet(false, true)) {
                                completion.complete(Unit)
                            }
                        }
                    } catch (t: Throwable) {
                        if (finished.compareAndSet(false, true)) {
                            completion.completeExceptionally(t)
                        }
                    }
                }

                override fun onError(mc: MediaCodec, e: MediaCodec.CodecException) {
                    if (finished.compareAndSet(false, true)) {
                        completion.completeExceptionally(e)
                    }
                }
            }, decodeHandler)

            val configuredWithOperatingRate = runCatching {
                trackFormat.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                trackFormat.setInteger(MediaFormat.KEY_PRIORITY, 0)
                createdCodec.configure(trackFormat, null, null, 0)
            }.isSuccess

            if (!configuredWithOperatingRate) {
                val fallbackFormat = extractor.getTrackFormat(audioTrackIndex)
                createdCodec.configure(fallbackFormat, null, null, 0)
            }

            createdCodec.start()
            try {
                completion.await()
            } catch (e: CancellationException) {
                finished.set(true)
                throw e
            }

            val elapsedMs = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(1L)
            val decodedFile = writer.toDecodedPcmFile()
            val speedX = decodedFile.durationMs.toDouble() / elapsedMs.toDouble()
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "Decoded %ds (%dHz %dch) in %dms (%.1fx realtime)",
                    decodedFile.durationMs / 1000L,
                    decodedFile.sourceSampleRate,
                    decodedFile.sourceChannels,
                    elapsedMs,
                    speedX
                )
            )
            onProgress?.invoke(
                100,
                String.format(Locale.US, "音轨解码完成 (%.1fs)", elapsedMs / 1000.0)
            )

            decodedFile
        } finally {
            finished.set(true)
            handlerThread?.let { thread ->
                runCatching { thread.quitSafely() }
                runCatching { thread.join(1500L) }
            }
            runCatching { outStream?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    internal fun mixToMonoInto(
        interleaved: ShortArray,
        sampleCount: Int,
        channels: Int,
        dst: ShortArray
    ): Int {
        if (sampleCount <= 0) return 0
        if (channels <= 1) {
            System.arraycopy(interleaved, 0, dst, 0, sampleCount)
            return sampleCount
        }
        val frames = sampleCount / channels
        if (channels == 2) {
            for (i in 0 until frames) {
                val base = i shl 1
                dst[i] = ((interleaved[base].toInt() + interleaved[base + 1].toInt()) shr 1).toShort()
            }
            return frames
        }
        for (i in 0 until frames) {
            var sum = 0
            val base = i * channels
            for (c in 0 until channels) {
                sum += interleaved[base + c].toInt()
            }
            dst[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return frames
    }

    internal fun mixToMono(interleaved: ShortArray, channels: Int): ShortArray {
        if (channels <= 1) return interleaved
        val frames = interleaved.size / channels
        val mono = ShortArray(frames)
        mixToMonoInto(interleaved, interleaved.size, channels, mono)
        return mono
    }

    internal fun writeShortsLittleEndian(
        shorts: ShortArray,
        count: Int,
        out: BufferedOutputStream,
        scratch: ByteArray
    ) {
        var idx = 0
        while (idx < count) {
            val batch = min(count - idx, scratch.size / 2)
            for (i in 0 until batch) {
                val v = shorts[idx + i].toInt()
                scratch[i * 2] = (v and 0xFF).toByte()
                scratch[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            out.write(scratch, 0, batch * 2)
            idx += batch
        }
    }

    class LinearPcmResampler(private var srcRate: Int, private val dstRate: Int = 16000) {
        private var fracPos = 0.0
        private var lastSample = 0.0
        private var hasLast = false
        private var decimSum = 0
        private var decimCount = 0

        fun updateSourceRate(newRate: Int) {
            if (newRate > 0 && newRate != srcRate) {
                srcRate = newRate
                fracPos = 0.0
                hasLast = false
                decimSum = 0
                decimCount = 0
            }
        }

        fun maxOutputSize(inputCount: Int): Int {
            if (inputCount <= 0) return 0
            if (srcRate == dstRate) return inputCount
            if (srcRate > dstRate && srcRate % dstRate == 0) {
                val factor = srcRate / dstRate
                return (inputCount + decimCount) / factor + 1
            }
            val step = srcRate.toDouble() / dstRate.toDouble()
            return ceil(inputCount / step).toInt() + 4
        }

        fun pushMonoInto(input: ShortArray, inputCount: Int, output: ShortArray): Int {
            if (inputCount <= 0) return 0
            if (srcRate == dstRate) {
                System.arraycopy(input, 0, output, 0, inputCount)
                return inputCount
            }

            if (srcRate > dstRate && srcRate % dstRate == 0) {
                val factor = srcRate / dstRate
                var outCount = 0
                for (i in 0 until inputCount) {
                    decimSum += input[i].toInt()
                    decimCount++
                    if (decimCount == factor) {
                        output[outCount++] = (decimSum / factor).toShort()
                        decimSum = 0
                        decimCount = 0
                    }
                }
                return outCount
            }

            val step = srcRate.toDouble() / dstRate.toDouble()
            var outCount = 0
            val maxFracBound = inputCount - 1.0
            while (fracPos < maxFracBound) {
                val idx = floor(fracPos).toInt()
                val frac = fracPos - idx
                val s0 = if (idx < 0 && hasLast) {
                    lastSample
                } else {
                    input[idx.coerceIn(0, inputCount - 1)].toDouble()
                }
                val s1 = input[(idx + 1).coerceIn(0, inputCount - 1)].toDouble()
                val interp = s0 + (s1 - s0) * frac
                output[outCount++] = interp.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                fracPos += step
            }
            lastSample = input[inputCount - 1].toDouble()
            hasLast = true
            fracPos -= inputCount
            return outCount
        }

        fun pushMono(input: ShortArray): ShortArray {
            if (input.isEmpty()) return ShortArray(0)
            if (srcRate == dstRate) return input
            val cap = maxOutputSize(input.size)
            val out = ShortArray(cap)
            val written = pushMonoInto(input, input.size, out)
            return if (written == out.size) out else out.copyOf(written)
        }
    }

    /**
     * Stateful zero-allocation pipeline that downmixes interleaved PCM -> resamples to 16kHz mono ->
     * writes little-endian PCM16 to disk and accumulates per-30ms RMS energy frames.
     */
    internal class Pcm16kStreamWriter(
        private val outputPcmFile: File,
        initialSrcRate: Int,
        initialChannels: Int
    ) {
        val stream = BufferedOutputStream(FileOutputStream(outputPcmFile), 262_144)
        var srcRate: Int = initialSrcRate
            private set
        var srcChannels: Int = initialChannels
            private set

        private val resampler = LinearPcmResampler(initialSrcRate, TARGET_RATE)
        private var monoScratch = ShortArray(2048)
        private var resampledScratch = ShortArray(2048)
        private val outByteBuf = ByteArray(65536)
        private var rmsBuf = FloatArray(16384)
        private var rmsCount = 0
        private var frameSumSq = 0L
        private var framePos = 0
        private var total16kSamples = 0

        fun updateFormat(newRate: Int, newChannels: Int) {
            if (newRate > 0 && newRate != srcRate) {
                srcRate = newRate
                resampler.updateSourceRate(newRate)
            }
            if (newChannels > 0) {
                srcChannels = newChannels
            }
        }

        fun pushInterleaved(rawShorts: ShortArray, shortCount: Int) {
            if (shortCount <= 0) return
            if (shortCount > monoScratch.size) {
                monoScratch = ShortArray(shortCount)
            }
            val monoCount = mixToMonoInto(rawShorts, shortCount, srcChannels, monoScratch)
            val neededOut = resampler.maxOutputSize(monoCount)
            if (neededOut > resampledScratch.size) {
                resampledScratch = ShortArray(neededOut)
            }
            val outCount = resampler.pushMonoInto(monoScratch, monoCount, resampledScratch)
            if (outCount <= 0) return

            writeShortsLittleEndian(resampledScratch, outCount, stream, outByteBuf)
            total16kSamples += outCount
            for (i in 0 until outCount) {
                val s = resampledScratch[i].toLong()
                frameSumSq += s * s
                framePos++
                if (framePos == FRAME_SAMPLES) {
                    appendRms(frameSumSq, FRAME_SAMPLES)
                    frameSumSq = 0L
                    framePos = 0
                }
            }
        }

        fun flushTail() {
            if (framePos > 0) {
                appendRms(frameSumSq, framePos)
                framePos = 0
                frameSumSq = 0L
            }
            stream.flush()
        }

        fun toDecodedPcmFile(): DecodedPcmFile {
            val audioDurationMs = (total16kSamples * 1000L) / TARGET_RATE
            return DecodedPcmFile(
                pcmFile = outputPcmFile,
                totalSamples = total16kSamples,
                durationMs = audioDurationMs,
                sourceSampleRate = srcRate,
                sourceChannels = srcChannels,
                frameRms = rmsBuf.copyOf(rmsCount)
            )
        }

        private fun appendRms(sumSq: Long, sampleCount: Int) {
            if (rmsCount == rmsBuf.size) {
                rmsBuf = rmsBuf.copyOf(rmsBuf.size * 2)
            }
            rmsBuf[rmsCount++] = sqrt((sumSq.toDouble() / sampleCount) * PCM_SCALE_INV_SQ).toFloat()
        }
    }
}

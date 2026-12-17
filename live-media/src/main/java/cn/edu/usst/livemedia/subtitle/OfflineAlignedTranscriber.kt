package cn.edu.usst.livemedia.subtitle

import cn.edu.usst.livemedia.asr.AsrEngine
import cn.edu.usst.livemedia.asr.NonRetryableAsrException
import cn.edu.usst.livemedia.export.Mp4AudioExtractor
import cn.edu.usst.livemedia.model.TranscriptCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

object OfflineAlignedTranscriber {

    data class ProgressUpdate(
        val percent: Int?,
        val message: String
    )

    data class BatchTranscriptionResult(
        val cues: List<TranscriptCue>,
        val totalSegments: Int,
        val skippedCount: Int,
        val abortedReason: String? = null
    )

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun transcribeVodStream(
        cacheDir: File,
        streamUrl: String,
        headers: Map<String, String>,
        asrEngine: AsrEngine,
        concurrency: Int = 2,
        courseTitle: String = "",
        hotwords: String = "",
        onPartialCues: ((List<TranscriptCue>) -> Unit)? = null,
        onProgress: (ProgressUpdate) -> Unit
    ): BatchTranscriptionResult = withContext(Dispatchers.IO) {
        val workDir = File(cacheDir, "offline_sub_work").apply { mkdirs() }
        val tempM4a = File(workDir, "audio_${System.currentTimeMillis()}.m4a")
        val tempPcm = File(workDir, "pcm_${System.currentTimeMillis()}.raw")

        try {
            onProgress(ProgressUpdate(5, "正在仅分离 MP4 纯音轨..."))
            FileOutputStream(tempM4a).use { out ->
                val res = Mp4AudioExtractor.extractAudioM4aToStream(
                    client = downloadClient,
                    url = streamUrl,
                    headers = headers,
                    output = out
                ) { prog ->
                    val scaled = prog.percent?.let { (5 + it * 0.25).toInt() }
                    onProgress(ProgressUpdate(scaled, prog.message))
                }
                val audioMb = String.format("%.1f", res.audioBytes / (1024.0 * 1024.0))
                val dlMb = String.format("%.1f", res.downloadedBytes / (1024.0 * 1024.0))
                onProgress(ProgressUpdate(32, "音轨就绪 (${audioMb} MB · 仅下 ${dlMb} MB)，准备高速解码..."))
            }

            coroutineContext.ensureActive()
            val decoded = MediaCodecPcmDecoder.decodeMediaFileTo16kPcm(tempM4a, tempPcm) { pct, msg ->
                onProgress(ProgressUpdate((32 + pct * 0.18).toInt(), msg))
            }

            coroutineContext.ensureActive()
            onProgress(ProgressUpdate(52, "正在按语音停顿精准切片..."))
            val bounds = PcmVadSegmenter.computeSegmentsFromFrameRms(
                frameRms = decoded.frameRms,
                totalSamples = decoded.totalSamples,
                frameSamples = 480
            )
            if (bounds.isEmpty()) {
                throw IOException("未在音轨中检测到有效语音段落（如选择了 PPT/采集卡机位，请切换教师视角重试）")
            }

            val asrPrompt = TranscriptSanitizer.buildAsrPrompt(courseTitle, hotwords)
            transcribeBoundedSegments(
                bounds = bounds,
                concurrency = concurrency,
                asrEngine = asrEngine,
                prompt = asrPrompt,
                readSegmentWav = { seg ->
                    val pcm = decoded.readSegmentSamples(seg.startSample, seg.endSample)
                    PcmVadSegmenter.encodeWavFromInt16(pcm, 16000)
                },
                onPartialCues = onPartialCues,
                onProgress = onProgress
            )
        } finally {
            runCatching { tempM4a.delete() }
            runCatching { tempPcm.delete() }
        }
    }

    internal suspend fun transcribeBoundedSegments(
        bounds: List<PcmVadSegmenter.SegmentBounds>,
        concurrency: Int,
        asrEngine: AsrEngine,
        readSegmentWav: (PcmVadSegmenter.SegmentBounds) -> ByteArray,
        prompt: String = "",
        retryDelaysMs: LongArray = longArrayOf(500L, 1500L),
        maxConsecutiveFailures: Int = 5,
        onPartialCues: ((List<TranscriptCue>) -> Unit)? = null,
        onProgress: (ProgressUpdate) -> Unit
    ): BatchTranscriptionResult = coroutineScope {
        val totalSegs = bounds.size
        val workerCount = concurrency.coerceIn(1, 3).coerceAtMost(totalSegs.coerceAtLeast(1))
        val nextIdx = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val skippedCount = AtomicInteger(0)
        val consecutiveFailures = AtomicInteger(0)
        val stopEarly = AtomicBoolean(false)
        val fatalError = AtomicReference<Throwable?>(null)
        val lastTransientError = AtomicReference<String?>(null)
        val collected = mutableListOf<TranscriptCue>()
        val collectLock = Any()
        val startedAtMs = System.currentTimeMillis()

        onProgress(ProgressUpdate(55, "识别语音段落 0/$totalSegs (${asrEngine.displayName})..."))

        (0 until workerCount).map {
            async(Dispatchers.IO) {
                while (!stopEarly.get()) {
                    coroutineContext.ensureActive()
                    val idx = nextIdx.getAndIncrement()
                    if (idx >= totalSegs) break
                    val seg = bounds[idx]
                    try {
                        val wav = readSegmentWav(seg)
                        val rawText = transcribeWithRetry(asrEngine, wav, "seg_${seg.index}.wav", prompt, retryDelaysMs)
                        val text = TranscriptSanitizer.cleanAsrText(rawText, seg.endMs - seg.startMs, prompt)
                        consecutiveFailures.set(0)
                        if (text.isNotBlank()) {
                            val cue = TranscriptCue(
                                id = UUID.randomUUID().toString(),
                                startMs = seg.startMs,
                                endMs = seg.endMs,
                                text = text,
                                source = "offline-aligned"
                            )
                            val snapshot = synchronized(collectLock) {
                                collected.add(cue)
                                collected.sortedBy { it.startMs }
                            }
                            onPartialCues?.invoke(snapshot)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NonRetryableAsrException) {
                        fatalError.compareAndSet(null, e)
                        stopEarly.set(true)
                        break
                    } catch (t: Throwable) {
                        lastTransientError.set(t.message ?: "单段识别超时")
                        skippedCount.incrementAndGet()
                        if (consecutiveFailures.incrementAndGet() >= maxConsecutiveFailures) {
                            stopEarly.set(true)
                            break
                        }
                    }

                    val done = completedCount.incrementAndGet()
                    val pct = (55 + (done * 45) / totalSegs).coerceIn(55, 99)
                    val elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000.0).coerceAtLeast(0.5)
                    val etaSec = ((elapsedSec / done) * (totalSegs - done)).toInt().coerceAtLeast(0)
                    val skipNote = skippedCount.get().let { if (it > 0) " · 跳过$it" else "" }
                    onProgress(
                        ProgressUpdate(
                            pct,
                            "识别语音段落 $done/$totalSegs ($pct%$skipNote · 约剩 ${etaSec}s)..."
                        )
                    )
                }
            }
        }.awaitAll()

        val finalCues = synchronized(collectLock) { collected.sortedBy { it.startMs } }
        val fatal = fatalError.get()
        if (fatal != null && finalCues.isEmpty()) {
            throw fatal
        }
        val skipped = skippedCount.get()
        val abortMsg = when {
            fatal != null -> fatal.message
            stopEarly.get() -> lastTransientError.get() ?: "连续请求失败过多，已保留已完成部分"
            else -> null
        }

        if (finalCues.isEmpty() && abortMsg != null) {
            throw IOException(abortMsg)
        }

        val summary = when {
            abortMsg != null -> "已保留 ${finalCues.size} 条已识别字幕（中途中断：$abortMsg）"
            skipped > 0 -> "已生成 ${finalCues.size} 条对齐字幕（跳过 $skipped 段超时音频）"
            else -> "已生成 ${finalCues.size} 条精准对齐字幕"
        }
        onProgress(ProgressUpdate(100, summary))
        BatchTranscriptionResult(
            cues = finalCues,
            totalSegments = totalSegs,
            skippedCount = skipped,
            abortedReason = abortMsg
        )
    }

    internal suspend fun transcribeWithRetry(
        asrEngine: AsrEngine,
        wav: ByteArray,
        fileName: String,
        prompt: String = "",
        retryDelaysMs: LongArray = longArrayOf(500L, 1500L)
    ): String {
        var lastError: Throwable? = null
        val totalAttempts = retryDelaysMs.size + 1
        for (attempt in 0 until totalAttempts) {
            coroutineContext.ensureActive()
            try {
                return asrEngine.transcribeWav(wav, fileName, prompt).trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NonRetryableAsrException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
                if (attempt < retryDelaysMs.size) {
                    delay(retryDelaysMs[attempt])
                }
            }
        }
        throw lastError ?: IOException("识别段落失败")
    }
}

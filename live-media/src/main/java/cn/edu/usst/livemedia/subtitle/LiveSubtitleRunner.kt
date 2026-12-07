package cn.edu.usst.livemedia.subtitle

import android.content.Context
import cn.edu.usst.livemedia.asr.AsrEngine
import cn.edu.usst.livemedia.asr.RealtimeAsrListener
import cn.edu.usst.livemedia.model.SubtitleJobMode
import cn.edu.usst.livemedia.model.SubtitleJobState
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.sniffer.LiveSessionStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class LiveSubtitleRunner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val stateStore: LiveSessionStateStore,
    private val cacheStore: SubtitleCacheStore,
    private val onRequestClockWatch: (Boolean) -> Unit,
    private val onOverlayTextChanged: (text: String, badge: String, visible: Boolean) -> Unit
) {
    private val _cues = MutableStateFlow<List<TranscriptCue>>(emptyList())
    val cues: StateFlow<List<TranscriptCue>> = _cues.asStateFlow()

    private val _jobState = MutableStateFlow(SubtitleJobState())
    val jobState: StateFlow<SubtitleJobState> = _jobState.asStateFlow()

    private val _activeCueId = MutableStateFlow<String?>(null)
    val activeCueId: StateFlow<String?> = _activeCueId.asStateFlow()

    private var activeJob: Job? = null
    private var activeEngine: AsrEngine? = null

    private val streamClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    fun tryRestoreCachedForCurrentMedia(mediaKey: String?, courseTitle: String?): Boolean {
        val cached = cacheStore.findCues(mediaKey, courseTitle) ?: return false
        _cues.value = cached
        _jobState.value = SubtitleJobState(
            mode = SubtitleJobMode.IDLE,
            statusText = "已命中本地缓存字幕 (${cached.size} 条 · 点击可直接同步播放)",
            cachedAvailable = true,
            activeMediaKey = mediaKey
        )
        return true
    }

    fun startOfflineAligned(
        streamUrl: String,
        mediaKey: String,
        courseTitle: String,
        headers: Map<String, String>,
        engine: AsrEngine,
        concurrency: Int,
        hotwords: String = ""
    ) {
        stopAll(preserveCues = false)
        _jobState.value = SubtitleJobState(
            mode = SubtitleJobMode.OFFLINE_GENERATING,
            progressPercent = 0,
            statusText = "准备生成全视频精准对齐字幕...",
            activeMediaKey = mediaKey
        )

        activeJob = scope.launch {
            try {
                val batchResult = OfflineAlignedTranscriber.transcribeVodStream(
                    cacheDir = context.cacheDir,
                    streamUrl = streamUrl,
                    headers = headers,
                    asrEngine = engine,
                    concurrency = concurrency,
                    courseTitle = courseTitle,
                    hotwords = hotwords,
                    onPartialCues = { partial ->
                        _cues.value = partial
                    }
                ) { prog ->
                    _jobState.value = SubtitleJobState(
                        mode = SubtitleJobMode.OFFLINE_GENERATING,
                        progressPercent = prog.percent,
                        statusText = prog.message,
                        activeMediaKey = mediaKey
                    )
                }
                _cues.value = batchResult.cues
                cacheStore.saveCues(mediaKey, courseTitle, batchResult.cues)
                startTimedReplay(batchResult.cues, mediaKey)
                if (batchResult.abortedReason != null || batchResult.skippedCount > 0) {
                    val detail = batchResult.abortedReason
                        ?.let { "部分对齐字幕已保存 (${batchResult.cues.size} 条 · $it)" }
                        ?: "对齐字幕同步中 (${batchResult.cues.size} 条 · 已跳过 ${batchResult.skippedCount} 段)"
                    _jobState.value = _jobState.value.copy(statusText = detail)
                }
            } catch (_: CancellationException) {
                _jobState.value = SubtitleJobState(
                    mode = SubtitleJobMode.IDLE,
                    statusText = "已取消生成对齐字幕",
                    activeMediaKey = mediaKey
                )
            } catch (t: Throwable) {
                _jobState.value = SubtitleJobState(
                    mode = SubtitleJobMode.ERROR,
                    statusText = t.message ?: "生成对齐字幕失败",
                    activeMediaKey = mediaKey
                )
            }
        }
    }

    fun importPlatformCaptions(
        rawText: String,
        formatHint: String,
        mediaKey: String,
        courseTitle: String
    ): Int {
        val parsed = SubtitleExporter.parseSubtitleText(rawText, formatHint)
        if (parsed.isEmpty()) return 0
        _cues.value = parsed
        cacheStore.saveCues(mediaKey, courseTitle, parsed)
        startTimedReplay(parsed, mediaKey)
        return parsed.size
    }

    fun startTimedReplay(cuesList: List<TranscriptCue> = _cues.value, mediaKey: String? = null) {
        if (cuesList.isEmpty()) return
        stopAll(preserveCues = true)
        _cues.value = cuesList
        onRequestClockWatch(true)
        onOverlayTextChanged("", "SRT", true)
        _jobState.value = SubtitleJobState(
            mode = SubtitleJobMode.TIMED_REPLAY,
            statusText = "已开启对齐字幕同步播放 (${cuesList.size} 条 · 拖动进度条自动同步)",
            cachedAvailable = true,
            activeMediaKey = mediaKey
        )

        activeJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val clock = stateStore.snapshot.value.playbackClock
                val activeCue = clock?.let {
                    SubtitleExporter.findCueAtTime(cuesList, it.extrapolatedTimeMs())
                }
                _activeCueId.value = activeCue?.id
                onOverlayTextChanged(activeCue?.text.orEmpty(), "SRT", true)
                delay(150L)
            }
        }
    }

    fun startLiveStreamSubtitles(
        streamUrl: String,
        headers: Map<String, String>,
        engine: AsrEngine
    ) {
        stopAll(preserveCues = false)
        activeEngine = engine
        onOverlayTextChanged("正在连接直播实时字幕...", "LIVE", true)
        _jobState.value = SubtitleJobState(
            mode = SubtitleJobMode.LIVE_STREAMING,
            statusText = "正在拉取直播音频轨并启动 ${engine.displayName}..."
        )

        activeJob = scope.launch(Dispatchers.IO) {
            var decoderSession: FlvAudioDemuxer.LiveAacDecoderSession? = null
            try {
                engine.startRealtimeSession(object : RealtimeAsrListener {
                    override fun onStatus(status: String) {
                        _jobState.value = _jobState.value.copy(statusText = status)
                    }

                    override fun onInterim(text: String, startMs: Long) {
                        _jobState.value = _jobState.value.copy(interimText = text)
                        if (text.isNotBlank()) {
                            onOverlayTextChanged(text, "LIVE", true)
                        }
                    }

                    override fun onFinal(cue: TranscriptCue) {
                        val next = _cues.value + cue
                        _cues.value = next
                        _activeCueId.value = cue.id
                        _jobState.value = _jobState.value.copy(interimText = "")
                        onOverlayTextChanged(cue.text, "LIVE", true)
                    }

                    override fun onError(message: String) {
                        _jobState.value = _jobState.value.copy(
                            mode = SubtitleJobMode.ERROR,
                            statusText = message
                        )
                    }
                })

                val reqBuilder = Request.Builder().url(streamUrl)
                headers.forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }

                decoderSession = FlvAudioDemuxer.LiveAacDecoderSession { pcm16k ->
                    engine.pushPcm16(pcm16k)
                }
                val demuxer = FlvAudioDemuxer()

                streamClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("连接直播音频流失败 (HTTP ${resp.code})")
                    val input = resp.body?.byteStream() ?: throw IOException("直播流为空")
                    demuxer.readAudioTags(input, shouldStop = { !isActive }) { tag ->
                        decoderSession.feedTag(tag)
                    }
                }
            } catch (_: CancellationException) {
                // normal user stop
            } catch (t: Throwable) {
                _jobState.value = SubtitleJobState(
                    mode = SubtitleJobMode.ERROR,
                    statusText = t.message ?: "直播实时字幕中断"
                )
            } finally {
                runCatching { decoderSession?.close() }
                runCatching { engine.stopRealtimeSession() }
                activeEngine = null
            }
        }
    }

    fun stopAll(preserveCues: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        onRequestClockWatch(false)
        if (!preserveCues) {
            _cues.value = emptyList()
            _activeCueId.value = null
        }
        val engine = activeEngine
        activeEngine = null
        if (engine != null) {
            scope.launch(Dispatchers.IO) { runCatching { engine.stopRealtimeSession() } }
        }
        if (!preserveCues) {
            onOverlayTextChanged("", "", false)
        } else {
            onOverlayTextChanged("", "SRT", false)
        }
        val cur = _jobState.value
        if (cur.mode != SubtitleJobMode.ERROR || !preserveCues) {
            _jobState.value = cur.copy(
                mode = SubtitleJobMode.IDLE,
                progressPercent = null,
                interimText = "",
                statusText = if (_cues.value.isNotEmpty()) {
                    "已暂停显示（保留 ${_cues.value.size} 条字幕，可随时复用）"
                } else "就绪"
            )
        }
    }

    fun clearCuesAndCache(mediaKey: String?) {
        stopAll(preserveCues = false)
        cacheStore.removeCues(mediaKey)
        _jobState.value = SubtitleJobState(mode = SubtitleJobMode.IDLE, statusText = "已清空字幕")
    }

    fun replaceCues(newCues: List<TranscriptCue>, mediaKey: String?, courseTitle: String, statusText: String) {
        _cues.value = newCues
        if (mediaKey != null && newCues.isNotEmpty()) {
            cacheStore.saveCues(mediaKey, courseTitle, newCues)
        }
        _jobState.value = _jobState.value.copy(statusText = statusText)
    }

    fun setExternalJobState(mode: SubtitleJobMode, progressPercent: Int?, statusText: String) {
        _jobState.value = _jobState.value.copy(
            mode = mode,
            progressPercent = progressPercent,
            statusText = statusText
        )
    }
}

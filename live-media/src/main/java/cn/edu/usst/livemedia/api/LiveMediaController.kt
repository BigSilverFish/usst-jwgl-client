package cn.edu.usst.livemedia.api

import android.content.Context
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.Toast
import androidx.fragment.app.FragmentManager
import cn.edu.usst.livemedia.asr.AsrEngine
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.asr.DashScopeRealtimeAsrEngine
import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.asr.OpenAiCompatibleAsrEngine
import cn.edu.usst.livemedia.export.LiveExportRepository
import cn.edu.usst.livemedia.export.LiveExportService
import cn.edu.usst.livemedia.export.MediaBucket
import cn.edu.usst.livemedia.export.MediaStoreSaver
import cn.edu.usst.livemedia.model.AsrMode
import cn.edu.usst.livemedia.model.AsrSettings
import cn.edu.usst.livemedia.model.ExportKind
import cn.edu.usst.livemedia.model.ExportTaskState
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.OverlayStyle
import cn.edu.usst.livemedia.model.SubtitleJobMode
import cn.edu.usst.livemedia.model.SubtitleJobState
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.model.buildLiveExportBaseName
import cn.edu.usst.livemedia.model.buildLiveExportFilename
import cn.edu.usst.livemedia.model.computeStepsBackToLiveResourceHome
import cn.edu.usst.livemedia.model.isPlaybackRoute
import cn.edu.usst.livemedia.model.normalizeRouteKey
import cn.edu.usst.livemedia.model.resolveLiveResourceHomeUrl
import cn.edu.usst.livemedia.player.GlobalSubtitleOverlayService
import cn.edu.usst.livemedia.player.LiveNativePlayerActivity
import cn.edu.usst.livemedia.player.LivePlaybackSessionHub
import cn.edu.usst.livemedia.player.LivePlayerLaunchPayload
import cn.edu.usst.livemedia.sniffer.LiveSessionSnapshot
import cn.edu.usst.livemedia.sniffer.LiveSessionStateStore
import cn.edu.usst.livemedia.sniffer.LiveSnifferBridge
import cn.edu.usst.livemedia.sniffer.LiveWebViewInterceptor
import cn.edu.usst.livemedia.subtitle.LiveSubtitleRunner
import cn.edu.usst.livemedia.subtitle.SubtitleCacheStore
import cn.edu.usst.livemedia.subtitle.SubtitleExporter
import cn.edu.usst.livemedia.subtitle.TranscriptMeta
import cn.edu.usst.livemedia.subtitle.TranscriptPolisher
import cn.edu.usst.livemedia.ui.LiveMediaBottomSheet
import cn.edu.usst.livemedia.ui.NativeSubtitleOverlayView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LiveMediaController(
    context: Context,
    private val scope: CoroutineScope,
    private val hostBridge: LiveMediaHostBridge
) {
    private val appContext = context.applicationContext
    private val hostActivityRef = WeakReference(context)
    private val stateStore = LiveSessionStateStore()
    private val settingsStore = AsrSettingsStore(appContext)
    private val cacheStore = SubtitleCacheStore(appContext)
    private val interceptor = LiveWebViewInterceptor(stateStore)

    private val _overlayStyle = MutableStateFlow(settingsStore.loadOverlayStyle())
    val overlayStyle: StateFlow<OverlayStyle> = _overlayStyle.asStateFlow()

    private val overlayView = NativeSubtitleOverlayView(context).apply {
        attachTo(hostBridge.getOverlayRoot())
        applyStyle(_overlayStyle.value)
        onCloseRequested = { setOverlayVisible(false) }
        onSeekSecondsRequested = { sec -> seekVideoToSeconds(sec) }
    }

    private val snifferJs: String by lazy { loadAsset("live_core/main-world-sniffer.js") }

    private val subtitleRunner = LiveSubtitleRunner(
        context = appContext,
        scope = scope,
        stateStore = stateStore,
        cacheStore = cacheStore,
        onRequestClockWatch = { enabled ->
            setWebViewClockWatchActive(enabled)
        },
        onOverlayTextChanged = { text, badge, visible ->
            scope.launch(Dispatchers.Main) {
                syncScrollingOverlay(textOverride = text, badge = badge, visible = visible)
                if (_overlayStyle.value.visible != visible) {
                    val next = _overlayStyle.value.copy(visible = visible)
                    _overlayStyle.value = next
                    settingsStore.saveOverlayStyle(next)
                }
            }
        }
    )

    val sessionSnapshot: StateFlow<LiveSessionSnapshot> = stateStore.snapshot
    val exportState: StateFlow<ExportTaskState> = LiveExportRepository.state
    val subtitleCues: StateFlow<List<TranscriptCue>> = subtitleRunner.cues
    val subtitleJobState: StateFlow<SubtitleJobState> = subtitleRunner.jobState
    val activeCueId: StateFlow<String?> = subtitleRunner.activeCueId

    companion object {
        private const val TAG = "LiveMediaCtrl"
    }

    @Volatile
    private var isReleased = false
    private var currentIsLiveDomain = false
    private var webViewClockPollJob: Job? = null
    private var delayedResniffJob: Job? = null
    private var autoLaunchJob: Job? = null
    private var pendingAutoLaunchRouteKey: String? = null
    private var lastAutoLaunchedRouteKey: String? = null
    private var suppressedRouteKey: String? = null

    init {
        LivePlaybackSessionHub.onSelectEpisodeRequested = { episodeIdx ->
            val clickedTitle = stateStore.snapshot.value.episodes.firstOrNull { it.index == episodeIdx }?.title.orEmpty()
            stateStore.clearStreamsForEpisodeSwitch(clickedTitle)
            LivePlaybackSessionHub.bumpEpisodeSwitchGeneration()
            postCommandToWebView("SELECT_EPISODE", """{"index":$episodeIdx}""")
        }
        LivePlaybackSessionHub.onNativePlayerClosed = { stayOnWebPage ->
            val curUrl = normalizeRouteKey(stateStore.snapshot.value.pageUrl)
            suppressedRouteKey = curUrl
            Log.d(TAG, "NativePlayer closed (stayOnWeb=$stayOnWebPage, suppressed=$curUrl)")
            if (stayOnWebPage) {
                setWebViewVideoSuppressed(false)
            } else {
                setWebViewVideoSuppressed(true)
                runOnActiveWebView { webView ->
                    val activeUrl = webView.url?.takeIf { it.isNotBlank() } ?: curUrl
                    if (isPlaybackRoute(activeUrl) || isPlaybackRoute(curUrl)) {
                        val bf = webView.copyBackForwardList()
                        val urls = List(bf.size) { bf.getItemAtIndex(it)?.url.orEmpty() }
                        val steps = computeStepsBackToLiveResourceHome(urls, bf.currentIndex)
                        if (steps < 0) {
                            webView.goBackOrForward(steps)
                        } else {
                            webView.loadUrl(resolveLiveResourceHomeUrl(activeUrl))
                        }
                    } else {
                        setWebViewVideoSuppressed(false)
                    }
                }
            }
        }

        scope.launch {
            stateStore.snapshot.collect { snap ->
                LivePlaybackSessionHub.updateSessionStreamsAndEpisodes(
                    streams = snap.streams,
                    episodes = snap.episodes,
                    courseTitle = snap.courseTitle,
                    episodeLabel = snap.resolvedEpisodeLabel()
                )

                val audioStream = stateStore.preferredAudioStream(MediaKind.MP4)
                    ?: stateStore.preferredAudioStream()
                if (audioStream != null &&
                    subtitleRunner.cues.value.isEmpty() &&
                    subtitleRunner.jobState.value.mode == SubtitleJobMode.IDLE
                ) {
                    subtitleRunner.tryRestoreCachedForCurrentMedia(
                        mediaKey = audioStream.normalizedKey,
                        courseTitle = snap.courseTitle
                    )
                }

                val routeKey = normalizeRouteKey(snap.pageUrl)
                if (!isPlaybackRoute(routeKey)) {
                    autoLaunchJob?.cancel()
                    autoLaunchJob = null
                    pendingAutoLaunchRouteKey = null
                    lastAutoLaunchedRouteKey = null
                    if (suppressedRouteKey != null && routeKey.isNotEmpty() && routeKey != suppressedRouteKey) {
                        suppressedRouteKey = null
                    }
                } else {
                    val autoEnabled = settingsStore.isAutoNativePlayerEnabled()
                    val playerActive = LivePlaybackSessionHub.nativePlayerActive.value
                    val canSchedule = autoEnabled &&
                        snap.streams.isNotEmpty() &&
                        routeKey != lastAutoLaunchedRouteKey &&
                        routeKey != suppressedRouteKey &&
                        !playerActive
                    if (canSchedule) {
                        if (autoLaunchJob?.isActive != true || pendingAutoLaunchRouteKey != routeKey) {
                            autoLaunchJob?.cancel()
                            pendingAutoLaunchRouteKey = routeKey
                            Log.d(TAG, "Scheduling autoLaunch (500ms) for $routeKey, streams=${snap.streams.size}")
                            autoLaunchJob = scope.launch(Dispatchers.Main) {
                                delay(500L)
                                val latestSnap = stateStore.snapshot.value
                                val hostCtx = hostActivityRef.get() ?: return@launch
                                val latestKey = normalizeRouteKey(latestSnap.pageUrl)
                                if (
                                    settingsStore.isAutoNativePlayerEnabled() &&
                                    isPlaybackRoute(latestKey) &&
                                    latestSnap.streams.isNotEmpty() &&
                                    latestKey != lastAutoLaunchedRouteKey &&
                                    latestKey != suppressedRouteKey &&
                                    !LivePlaybackSessionHub.nativePlayerActive.value
                                ) {
                                    lastAutoLaunchedRouteKey = latestKey
                                    pendingAutoLaunchRouteKey = null
                                    Log.d(TAG, "Auto-launching LiveNativePlayerActivity for $latestKey (${latestSnap.streams.size} streams)")
                                    openNativePlayer(hostCtx)
                                }
                            }
                        }
                    } else if (snap.streams.isEmpty()) {
                        Log.d(TAG, "On playback route $routeKey waiting for streams (autoEnabled=$autoEnabled)")
                    }
                }
            }
        }
    }

    fun createJsBridge(): LiveSnifferBridge = LiveSnifferBridge(stateStore)

    fun onPageStarted(url: String?) {
        onUrlChanged(url, isPageFinished = false)
    }

    fun onPageFinished(url: String?) {
        onUrlChanged(url, isPageFinished = true)
    }

    fun onUrlChanged(url: String?, isPageFinished: Boolean = false) {
        val isLive = isLiveUrl(url)
        currentIsLiveDomain = isLive
        if (!isLive || url.isNullOrBlank()) {
            if (!isLive) overlayView.updateCaption("", "", false)
            return
        }
        val cleanUrl = normalizeRouteKey(url)
        val prevKey = normalizeRouteKey(stateStore.snapshot.value.pageUrl)
        if (cleanUrl != prevKey) {
            Log.d(TAG, "onUrlChanged(finished=$isPageFinished): $prevKey -> $cleanUrl")
            stateStore.onRouteChanged(cleanUrl)
        }
        injectCoreScripts()
        if (!LivePlaybackSessionHub.nativePlayerActive.value && !isPlaybackRoute(cleanUrl)) {
            setWebViewVideoSuppressed(false)
        }
        requestPageResniff()
        if (isPlaybackRoute(cleanUrl) && stateStore.snapshot.value.streams.isEmpty()) {
            delayedResniffJob?.cancel()
            delayedResniffJob = scope.launch(Dispatchers.Main) {
                delay(600L)
                if (isPlaybackRoute(stateStore.snapshot.value.pageUrl) && stateStore.snapshot.value.streams.isEmpty()) {
                    injectCoreScripts()
                    requestPageResniff()
                }
            }
        }
    }

    fun onPassiveRequestSniffed(request: WebResourceRequest?) {
        interceptor.onRequest(request)
    }

    fun onFullscreenChanged(isFullscreen: Boolean) {
        overlayView.onFullscreenChanged(isFullscreen)
    }

    fun openPanel(fragmentManager: FragmentManager) {
        if (fragmentManager.findFragmentByTag(LiveMediaBottomSheet.TAG) != null) return
        requestPageResniff()
        LiveMediaBottomSheet.newInstance(this).show(fragmentManager, LiveMediaBottomSheet.TAG)
    }

    fun setOverlayVisible(visible: Boolean) {
        val next = _overlayStyle.value.copy(visible = visible)
        _overlayStyle.value = next
        settingsStore.saveOverlayStyle(next)
        overlayView.applyStyle(next)
        if (visible && subtitleRunner.cues.value.isNotEmpty() &&
            subtitleRunner.jobState.value.mode == SubtitleJobMode.IDLE
        ) {
            val key = (stateStore.preferredAudioStream(MediaKind.MP4) ?: stateStore.preferredAudioStream())?.normalizedKey
            subtitleRunner.startTimedReplay(subtitleRunner.cues.value, key)
        } else {
            syncScrollingOverlay(null, if (stateStore.snapshot.value.pageMode == "live") "LIVE" else "SRT", visible)
        }
    }

    fun setOverlayFontSize(fontSizeSp: Float) {
        val next = _overlayStyle.value.copy(fontSizeSp = fontSizeSp)
        _overlayStyle.value = next
        settingsStore.saveOverlayStyle(next)
        overlayView.applyStyle(next)
    }

    fun requestPageResniff() {
        postCommandToWebView("QUERY_STATE", "{}")
    }

    fun seekVideoToSeconds(seconds: Double) {
        postCommandToWebView("SEEK_VIDEO", """{"seconds":$seconds,"play":true}""")
    }

    fun openNativePlayer(context: Context, preferredStream: MediaStream? = null) {
        val snap = stateStore.snapshot.value
        if (snap.streams.isEmpty()) {
            Toast.makeText(context, "暂未捕获到可播放的音视频流，请先点击网页播放", Toast.LENGTH_SHORT).show()
            return
        }
        // Pause & mute background WebView video while native player takes over
        setWebViewVideoSuppressed(true)
        val cookieUrl = snap.streams.first().fullUrl
        val payload = LivePlayerLaunchPayload(
            courseTitle = snap.courseTitle,
            teacher = snap.teacher,
            classroom = snap.classroom,
            pageMode = snap.pageMode,
            pageUrl = snap.pageUrl,
            cookie = hostBridge.getCookiesForUrl(cookieUrl),
            streams = snap.streams,
            initialPositionMs = snap.playbackClock?.currentTimeMs ?: 0L,
            initialCues = subtitleRunner.cues.value,
            preferredStreamKey = preferredStream?.normalizedKey,
            episodeLabel = snap.resolvedEpisodeLabel()
        )
        LivePlaybackSessionHub.setLaunchPayload(payload)
        LiveNativePlayerActivity.launch(context)
    }

    fun toggleGlobalSubtitleOverlay(context: Context) {
        if (LivePlaybackSessionHub.globalOverlayRunning.value) {
            GlobalSubtitleOverlayService.stop(context)
            Toast.makeText(context, "已关闭全局滚动字幕浮窗", Toast.LENGTH_SHORT).show()
            return
        }
        if (!GlobalSubtitleOverlayService.canDrawOverlays(context)) {
            GlobalSubtitleOverlayService.openOverlayPermissionSettings(context)
            return
        }
        LivePlaybackSessionHub.onSeekRequested = { posMs -> seekVideoToSeconds(posMs / 1000.0) }
        if (subtitleRunner.cues.value.isNotEmpty() &&
            subtitleRunner.jobState.value.mode == SubtitleJobMode.IDLE
        ) {
            val key = (stateStore.preferredAudioStream(MediaKind.MP4) ?: stateStore.preferredAudioStream())?.normalizedKey
            subtitleRunner.startTimedReplay(subtitleRunner.cues.value, key)
        } else {
            syncScrollingOverlay(
                textOverride = null,
                badge = if (stateStore.snapshot.value.pageMode == "live") "LIVE" else "SRT",
                visible = _overlayStyle.value.visible
            )
        }
        GlobalSubtitleOverlayService.start(context)
        Toast.makeText(context, "已开启全局滚动字幕（可拖动切换精简/滚动）", Toast.LENGTH_SHORT).show()
    }

    private fun syncScrollingOverlay(textOverride: String?, badge: String, visible: Boolean) {
        val cues = subtitleRunner.cues.value
        val activeId = subtitleRunner.activeCueId.value
        val activeIdx = if (activeId != null) {
            cues.indexOfFirst { it.id == activeId }
        } else if (badge == "LIVE" && cues.isNotEmpty()) {
            cues.lastIndex
        } else -1
        val interim = subtitleRunner.jobState.value.interimText.ifBlank {
            if (cues.isEmpty()) textOverride.orEmpty() else ""
        }
        val snap = stateStore.snapshot.value
        val overlayState = cn.edu.usst.livemedia.player.SubtitleOverlayState(
            cues = cues,
            activeCueIndex = activeIdx,
            interimText = interim,
            badge = badge,
            isPlaying = !(snap.playbackClock?.paused ?: false),
            title = snap.courseTitle,
            visible = visible
        )
        overlayView.updateScrollingState(overlayState)
        LivePlaybackSessionHub.updateOverlayState { overlayState.copy(visible = visible || LivePlaybackSessionHub.globalOverlayRunning.value) }
    }

    fun startExport(stream: MediaStream, kind: ExportKind) {
        val snap = stateStore.snapshot.value
        val title = buildString {
            val base = buildLiveExportBaseName(snap.courseTitle, "USST_Course", snap.resolvedEpisodeLabel())
            append(base)
            if (stream.viewName.isNotBlank()) {
                append("_")
                append(stream.viewName.substringBefore(" ("))
            }
        }
        val cookie = hostBridge.getCookiesForUrl(stream.fullUrl)
        LiveExportService.startExport(
            context = appContext,
            url = stream.fullUrl,
            title = title,
            kind = kind,
            cookie = cookie,
            referer = stateStore.snapshot.value.pageUrl.ifBlank { "https://live.usst.edu.cn/" }
        )
    }

    fun stopOrCancelExport() {
        LiveExportService.stopOrCancel(appContext, LiveExportRepository.state.value.kind)
    }

    fun startOfflineAlignedSubtitles(stream: MediaStream) {
        val settings = settingsStore.loadAsrSettings()
        val engine = createAsrEngine(settings)
        val cookie = hostBridge.getCookiesForUrl(stream.fullUrl)
        val headers = buildHeaders(cookie)
        val title = stateStore.snapshot.value.courseTitle.ifBlank { "USST_Course" }
        subtitleRunner.startOfflineAligned(
            streamUrl = stream.fullUrl,
            mediaKey = stream.normalizedKey,
            courseTitle = title,
            headers = headers,
            engine = engine,
            concurrency = settings.concurrency,
            hotwords = settings.hotwords
        )
    }

    fun startLiveSubtitles(stream: MediaStream) {
        val settings = settingsStore.loadAsrSettings()
        val engine = createAsrEngine(settings)
        val cookie = hostBridge.getCookiesForUrl(stream.fullUrl)
        val headers = buildHeaders(cookie)
        subtitleRunner.startLiveStreamSubtitles(
            streamUrl = stream.fullUrl,
            headers = headers,
            engine = engine
        )
    }

    fun togglePrimarySubtitleAction() {
        val st = subtitleRunner.jobState.value
        if (st.mode == SubtitleJobMode.TIMED_REPLAY || st.mode == SubtitleJobMode.LIVE_STREAMING) {
            subtitleRunner.stopAll(preserveCues = true)
            return
        }
        if (st.mode == SubtitleJobMode.OFFLINE_GENERATING) {
            subtitleRunner.stopAll(preserveCues = true)
            return
        }

        val currentCues = subtitleRunner.cues.value
        val snap = stateStore.snapshot.value
        val preferredVod = stateStore.preferredAudioStream(MediaKind.MP4)
        val preferredLive = stateStore.preferredAudioStream(MediaKind.FLV)
        val targetMediaKey = (preferredVod ?: preferredLive)?.normalizedKey

        if (currentCues.isNotEmpty()) {
            subtitleRunner.startTimedReplay(currentCues, targetMediaKey)
            return
        }
        if (subtitleRunner.tryRestoreCachedForCurrentMedia(targetMediaKey, snap.courseTitle)) {
            subtitleRunner.startTimedReplay(subtitleRunner.cues.value, targetMediaKey)
            return
        }
        if (preferredVod != null) {
            startOfflineAlignedSubtitles(preferredVod)
        } else if (preferredLive != null) {
            startLiveSubtitles(preferredLive)
        } else {
            subtitleRunner.stopAll(preserveCues = true)
        }
    }

    fun stopSubtitlesOnly() {
        subtitleRunner.stopAll(preserveCues = true)
    }

    fun clearAllSubtitles() {
        val key = (stateStore.preferredAudioStream(MediaKind.MP4) ?: stateStore.preferredAudioStream())?.normalizedKey
        subtitleRunner.clearCuesAndCache(key)
    }

    fun importFirstPlatformCaption(): Int {
        val snap = stateStore.snapshot.value
        val first = snap.platformCaptions.firstOrNull() ?: return 0
        val key = (stateStore.preferredAudioStream()?.normalizedKey ?: first.url)
        return subtitleRunner.importPlatformCaptions(
            rawText = first.rawText,
            formatHint = first.kind,
            mediaKey = key,
            courseTitle = snap.courseTitle
        )
    }

    suspend fun exportTranscript(format: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cues = subtitleRunner.cues.value
            require(cues.isNotEmpty()) { "当前没有可导出的字幕内容" }
            val snap = stateStore.snapshot.value
            val activeEpisode = snap.resolvedEpisodeLabel()
            val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val meta = TranscriptMeta(
                title = snap.courseTitle.ifBlank { "课程逐字稿" },
                episode = activeEpisode,
                teacher = snap.teacher,
                classroom = snap.classroom,
                exportedAt = dateStr
            )
            val content = when (format.lowercase(Locale.ROOT)) {
                "srt" -> SubtitleExporter.exportToSrt(cues)
                "vtt" -> SubtitleExporter.exportToVtt(cues)
                "txt" -> SubtitleExporter.exportToTxt(cues, meta)
                "md" -> SubtitleExporter.exportToMarkdown(cues, meta)
                else -> SubtitleExporter.exportToSrt(cues)
            }
            val suffix = if (format.equals("md", ignoreCase = true)) "课堂笔记" else "字幕"
            val safeName = buildLiveExportFilename(snap.courseTitle, "课程逐字稿", suffix, format, activeEpisode)
            val mime = when (format.lowercase(Locale.ROOT)) {
                "md" -> "text/markdown"
                "vtt" -> "text/vtt"
                else -> "text/plain"
            }
            val target = MediaStoreSaver.openTarget(appContext, MediaBucket.DOCUMENT, safeName, mime)
            try {
                target.outputStream.write(content.toByteArray(Charsets.UTF_8))
                val saved = target.commit()
                "已导出至 ${saved.displayPath}"
            } catch (t: Throwable) {
                target.abort()
                throw t
            }
        }
    }

    fun loadAsrSettings(): AsrSettings = settingsStore.loadAsrSettings()

    fun saveAsrSettings(settings: AsrSettings) {
        settingsStore.saveAsrSettings(settings)
    }

    fun loadLlmSettings(): LlmSettings = settingsStore.loadLlmSettings()

    fun saveLlmSettings(settings: LlmSettings) {
        settingsStore.saveLlmSettings(settings)
    }

    suspend fun testLlmConnection(settings: LlmSettings): Result<String> =
        TranscriptPolisher.testConnection(settings)

    private var polishJob: Job? = null

    fun isPolishingActive(): Boolean = polishJob?.isActive == true

    fun cancelPolishSubtitles() {
        polishJob?.cancel()
        polishJob = null
        val curCount = subtitleRunner.cues.value.size
        subtitleRunner.setExternalJobState(
            if (curCount > 0) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE,
            null,
            "已停止 AI 润色（保留 $curCount 条字幕）"
        )
    }

    fun polishCurrentSubtitles(): Boolean {
        if (polishJob?.isActive == true) {
            cancelPolishSubtitles()
            return true
        }
        val currentCues = subtitleRunner.cues.value
        if (currentCues.isEmpty()) return false
        val llm = settingsStore.loadLlmSettings()
        val normalized = TranscriptPolisher.normalizeChatCompletionsEndpoint(llm.endpoint)
        val check = EndpointSecurityValidator.validate(normalized)
        if (!check.isValid || (!check.isPrivateOrLoopback && llm.apiKey.isBlank())) {
            return false
        }
        val snap = stateStore.snapshot.value
        val asr = settingsStore.loadAsrSettings()
        val mediaKey = (stateStore.preferredAudioStream(MediaKind.MP4) ?: stateStore.preferredAudioStream())?.normalizedKey
        val courseTitle = snap.courseTitle.ifBlank { "课程逐字稿" }

        subtitleRunner.setExternalJobState(SubtitleJobMode.LLM_POLISHING, 0, "准备 AI 润色纠错...")
        polishJob = scope.launch {
            try {
                val res = TranscriptPolisher.polishCues(
                    cues = currentCues,
                    settings = llm.copy(endpoint = check.normalizedUrl),
                    courseTitle = courseTitle,
                    hotwords = asr.hotwords
                ) { prog ->
                    subtitleRunner.setExternalJobState(SubtitleJobMode.LLM_POLISHING, prog.percent, prog.message)
                }
                subtitleRunner.replaceCues(
                    res.cues,
                    mediaKey,
                    courseTitle,
                    "AI 润色完成（修正 ${res.modifiedCount} 条 · 清理 ${res.droppedCount} 条杂音）"
                )
                subtitleRunner.startTimedReplay(res.cues, mediaKey)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // handled
            } catch (t: Throwable) {
                subtitleRunner.setExternalJobState(SubtitleJobMode.ERROR, null, t.message ?: "AI 润色失败")
            } finally {
                polishJob = null
            }
        }
        return true
    }

    fun isAutoNativePlayerEnabled(): Boolean = settingsStore.isAutoNativePlayerEnabled()

    fun setAutoNativePlayerEnabled(enabled: Boolean) {
        settingsStore.setAutoNativePlayerEnabled(enabled)
    }

    suspend fun testAsrConnection(settings: AsrSettings): Result<String> =
        createAsrEngine(settings).testConnection()

    private fun createAsrEngine(settings: AsrSettings): AsrEngine {
        if (settings.mode == AsrMode.LOCAL_PROVIDER) {
            val provider = LiveMediaAsrRegistry.availableProviders(appContext).firstOrNull()
            if (provider != null) {
                return provider.createEngine(appContext, settings)
            }
        }
        return when (settings.mode) {
            AsrMode.DASHSCOPE_REALTIME -> DashScopeRealtimeAsrEngine(settings)
            AsrMode.OPENAI_COMPATIBLE, AsrMode.LOCAL_PROVIDER -> OpenAiCompatibleAsrEngine(settings)
        }
    }

    private inline fun runOnActiveWebView(crossinline block: (WebView) -> Unit) {
        if (isReleased) return
        val webView = hostBridge.getWebView()
        webView.post {
            if (isReleased) return@post
            block(webView)
        }
    }

    private fun setWebViewVideoSuppressed(suppressed: Boolean) {
        val flag = if (suppressed) "true" else "false"
        val js = """
            (function(){
              window.__usst_native_player_active = $flag;
              function collectVideos(root, out) {
                if (!root) return;
                try {
                  var vids = root.querySelectorAll ? root.querySelectorAll('video') : [];
                  for (var i = 0; i < vids.length; i++) out.push(vids[i]);
                  var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
                  for (var j = 0; j < all.length; j++) {
                    if (all[j].shadowRoot) collectVideos(all[j].shadowRoot, out);
                  }
                } catch (_) {}
              }
              if (!window.__usst_native_play_guard_installed) {
                window.__usst_native_play_guard_installed = true;
                document.addEventListener('play', function(e) {
                  try {
                    var t = e && e.target;
                    if (window.__usst_native_player_active && t && t.tagName === 'VIDEO') {
                      if (!t.muted) { t.__usst_muted_by_native = true; t.muted = true; }
                      t.pause();
                    }
                  } catch (_) {}
                }, true);
              }
              var videos = [];
              collectVideos(document, videos);
              for (var k = 0; k < videos.length; k++) {
                var v = videos[k];
                try {
                  if (window.__usst_native_player_active) {
                    if (!v.muted) { v.__usst_muted_by_native = true; v.muted = true; }
                    v.pause();
                  } else if (v.__usst_muted_by_native === true) {
                    v.muted = false;
                    v.__usst_muted_by_native = false;
                  }
                } catch (_) {}
              }
            })();
        """.trimIndent()
        runOnActiveWebView { webView ->
            webView.evaluateJavascript(js, null)
        }
    }

    private fun injectCoreScripts() {
        runOnActiveWebView { webView ->
            if (snifferJs.isNotBlank()) {
                webView.evaluateJavascript(snifferJs, null)
            }
        }
        if (LivePlaybackSessionHub.nativePlayerActive.value) {
            setWebViewVideoSuppressed(true)
        }
    }

    private fun postCommandToWebView(type: String, payloadJson: String) {
        val quotedType = JSONObject.quote(type)
        val js = "window.postMessage({source:'USST_LIVE_COMMAND',type:$quotedType,payload:$payloadJson},'*');"
        runOnActiveWebView { webView ->
            webView.evaluateJavascript(js, null)
        }
    }

    private fun buildHeaders(cookie: String): Map<String, String> = buildMap {
        if (cookie.isNotBlank()) put("Cookie", cookie)
        put("Referer", stateStore.snapshot.value.pageUrl.ifBlank { "https://live.usst.edu.cn/" })
        put("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
    }

    private fun loadAsset(path: String): String = try {
        appContext.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: Throwable) {
        ""
    }

    private fun isLiveUrl(url: String?): Boolean =
        !url.isNullOrBlank() && url.contains("live.usst.edu.cn", ignoreCase = true)

    private fun setWebViewClockWatchActive(enabled: Boolean) {
        postCommandToWebView("SET_TIMED_CLOCK_WATCH", """{"enabled":$enabled}""")
        webViewClockPollJob?.cancel()
        webViewClockPollJob = null
        if (!enabled) return
        webViewClockPollJob = scope.launch(Dispatchers.Main) {
            while (isActive && !isReleased) {
                val webView = hostBridge.getWebView()
                webView.evaluateJavascript(
                    "window.__usst_read_player_clock ? window.__usst_read_player_clock() : '__MISSING__'"
                ) { raw ->
                    if (isReleased || raw == null || raw == "null") return@evaluateJavascript
                    val unwrapped = runCatching {
                        if (raw.startsWith("\"") && raw.endsWith("\"")) {
                            JSONTokener(raw).nextValue().toString()
                        } else raw
                    }.getOrNull().orEmpty()
                    if (unwrapped == "__MISSING__") {
                        injectCoreScripts()
                        postCommandToWebView("SET_TIMED_CLOCK_WATCH", """{"enabled":true}""")
                    } else if (unwrapped.startsWith("{")) {
                        runCatching {
                            val obj = JSONObject(unwrapped)
                            stateStore.updatePlaybackClock(
                                currentTimeMs = obj.optLong("currentTimeMs", 0L),
                                durationMs = obj.optLong("durationMs", 0L),
                                paused = obj.optBoolean("paused", false),
                                playbackRate = obj.optDouble("playbackRate", 1.0).toFloat(),
                                source = obj.optString("source", "poller")
                            )
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    fun release() {
        isReleased = true
        webViewClockPollJob?.cancel()
        webViewClockPollJob = null
        delayedResniffJob?.cancel()
        delayedResniffJob = null
        autoLaunchJob?.cancel()
        autoLaunchJob = null
        subtitleRunner.stopAll(preserveCues = true)
        overlayView.detach()
        LiveMediaBottomSheet.activeControllerRef = null
    }
}

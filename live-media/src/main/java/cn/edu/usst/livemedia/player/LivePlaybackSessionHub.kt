package cn.edu.usst.livemedia.player

import cn.edu.usst.livemedia.model.CourseEpisode
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.TranscriptCue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LivePlayerLaunchPayload(
    val courseTitle: String,
    val teacher: String,
    val classroom: String,
    val pageMode: String,
    val pageUrl: String,
    val cookie: String,
    val streams: List<MediaStream>,
    val initialPositionMs: Long = 0L,
    val initialCues: List<TranscriptCue> = emptyList(),
    val preferredStreamKey: String? = null,
    val episodeLabel: String = ""
)

data class SubtitleOverlayState(
    val cues: List<TranscriptCue> = emptyList(),
    val activeCueIndex: Int = -1,
    val interimText: String = "",
    val badge: String = "SRT",
    val isPlaying: Boolean = false,
    val title: String = "",
    val visible: Boolean = false
)

object LivePlaybackSessionHub {
    private val _launchPayload = MutableStateFlow<LivePlayerLaunchPayload?>(null)
    val launchPayload: StateFlow<LivePlayerLaunchPayload?> = _launchPayload.asStateFlow()

    private val _overlayState = MutableStateFlow(SubtitleOverlayState())
    val overlayState: StateFlow<SubtitleOverlayState> = _overlayState.asStateFlow()

    private val _globalOverlayRunning = MutableStateFlow(false)
    val globalOverlayRunning: StateFlow<Boolean> = _globalOverlayRunning.asStateFlow()

    private val _liveStreams = MutableStateFlow<List<MediaStream>>(emptyList())
    val liveStreams: StateFlow<List<MediaStream>> = _liveStreams.asStateFlow()

    private val _episodes = MutableStateFlow<List<CourseEpisode>>(emptyList())
    val episodes: StateFlow<List<CourseEpisode>> = _episodes.asStateFlow()

    private val _courseTitle = MutableStateFlow("")
    val courseTitle: StateFlow<String> = _courseTitle.asStateFlow()

    private val _episodeLabel = MutableStateFlow("")
    val episodeLabel: StateFlow<String> = _episodeLabel.asStateFlow()

    private val _nativePlayerActive = MutableStateFlow(false)
    val nativePlayerActive: StateFlow<Boolean> = _nativePlayerActive.asStateFlow()

    private val _episodeSwitchGeneration = MutableStateFlow(0)
    val episodeSwitchGeneration: StateFlow<Int> = _episodeSwitchGeneration.asStateFlow()

    @Volatile
    var onSeekRequested: ((Long) -> Unit)? = null

    @Volatile
    var onTogglePlayPause: (() -> Unit)? = null

    @Volatile
    var onSelectEpisodeRequested: ((Int) -> Unit)? = null

    @Volatile
    var onNativePlayerClosed: ((stayOnWebPage: Boolean) -> Unit)? = null

    fun setLaunchPayload(payload: LivePlayerLaunchPayload) {
        _launchPayload.value = payload
        _liveStreams.value = payload.streams
        if (payload.courseTitle.isNotBlank()) _courseTitle.value = payload.courseTitle
        _episodeLabel.value = payload.episodeLabel
    }

    fun updateSessionStreamsAndEpisodes(
        streams: List<MediaStream>,
        episodes: List<CourseEpisode>,
        courseTitle: String,
        episodeLabel: String = ""
    ) {
        _liveStreams.value = streams
        _episodes.value = episodes
        if (courseTitle.isNotBlank()) _courseTitle.value = courseTitle
        val activeEpTitle = episodes.firstOrNull { it.isActive }?.title?.trim().orEmpty()
        _episodeLabel.value = activeEpTitle.ifEmpty { episodeLabel.trim() }
    }

    fun bumpEpisodeSwitchGeneration() {
        _episodeSwitchGeneration.value = _episodeSwitchGeneration.value + 1
    }

    fun setNativePlayerActive(active: Boolean) {
        _nativePlayerActive.value = active
    }

    fun notifyNativePlayerClosed(stayOnWebPage: Boolean) {
        onNativePlayerClosed?.invoke(stayOnWebPage)
    }

    fun requestSelectEpisode(index: Int) {
        onSelectEpisodeRequested?.invoke(index)
    }

    fun updateOverlayState(transform: (SubtitleOverlayState) -> SubtitleOverlayState) {
        _overlayState.value = transform(_overlayState.value)
    }

    fun setGlobalOverlayRunning(running: Boolean) {
        _globalOverlayRunning.value = running
    }

    fun requestSeek(positionMs: Long) {
        onSeekRequested?.invoke(positionMs.coerceAtLeast(0L))
    }

    fun requestTogglePlayPause() {
        onTogglePlayPause?.invoke()
    }
}

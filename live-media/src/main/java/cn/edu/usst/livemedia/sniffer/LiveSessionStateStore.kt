package cn.edu.usst.livemedia.sniffer

import android.os.SystemClock
import cn.edu.usst.livemedia.model.CourseEpisode
import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.PlatformCaptionItem
import cn.edu.usst.livemedia.model.PlaybackClock
import cn.edu.usst.livemedia.model.cameraNameForViewNum
import cn.edu.usst.livemedia.model.inferCameraLabel
import cn.edu.usst.livemedia.model.isGenericCameraLabel
import cn.edu.usst.livemedia.model.isLikelySilentView
import cn.edu.usst.livemedia.model.isPlaybackRoute
import cn.edu.usst.livemedia.model.normalizeMediaKey
import cn.edu.usst.livemedia.model.normalizeRouteKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

data class LiveSessionSnapshot(
    val pageMode: String = "unknown",
    val courseTitle: String = "",
    val episodeLabel: String = "",
    val teacher: String = "",
    val classroom: String = "",
    val pageUrl: String = "",
    val streams: List<MediaStream> = emptyList(),
    val episodes: List<CourseEpisode> = emptyList(),
    val platformCaptions: List<PlatformCaptionItem> = emptyList(),
    val playbackClock: PlaybackClock? = null
) {
    fun resolvedEpisodeLabel(): String =
        episodes.firstOrNull { it.isActive }?.title?.takeIf { it.isNotBlank() }
            ?: episodeLabel.takeIf { it.isNotBlank() }
            ?: episodes.singleOrNull()?.title.orEmpty()
}

class LiveSessionStateStore {
    private val _snapshot = MutableStateFlow(LiveSessionSnapshot())
    val snapshot: StateFlow<LiveSessionSnapshot> = _snapshot.asStateFlow()

    fun resetForNewNavigation(pageUrl: String) {
        _snapshot.update {
            LiveSessionSnapshot(pageUrl = pageUrl)
        }
    }

    fun onRouteChanged(newUrl: String) {
        val cleanNew = normalizeRouteKey(newUrl)
        if (cleanNew.isEmpty()) return
        _snapshot.update { prev ->
            val cleanPrev = normalizeRouteKey(prev.pageUrl)
            if (cleanNew == cleanPrev) {
                return@update prev
            }
            val enteringPlaybackFromNonPlayback = !isPlaybackRoute(cleanPrev) && isPlaybackRoute(cleanNew)
            if (enteringPlaybackFromNonPlayback) {
                prev.copy(
                    pageUrl = cleanNew,
                    episodeLabel = "",
                    episodes = emptyList(),
                    platformCaptions = emptyList(),
                    playbackClock = null
                )
            } else {
                LiveSessionSnapshot(pageUrl = cleanNew)
            }
        }
    }

    fun updateEpisodes(episodes: List<CourseEpisode>) {
        val activeTitle = episodes.firstOrNull { it.isActive }?.title?.trim().orEmpty()
        _snapshot.update { cur ->
            cur.copy(
                episodes = episodes,
                episodeLabel = activeTitle.ifEmpty { cur.episodeLabel }
            )
        }
    }

    fun clearStreamsForEpisodeSwitch(nextEpisodeLabel: String = "") {
        _snapshot.update { cur ->
            cur.copy(
                streams = emptyList(),
                playbackClock = null,
                episodeLabel = nextEpisodeLabel.trim()
            )
        }
    }

    fun updateMeta(
        courseTitle: String? = null,
        episodeLabel: String? = null,
        teacher: String? = null,
        classroom: String? = null,
        pageMode: String? = null,
        pageUrl: String? = null
    ) {
        _snapshot.update { cur ->
            val nextMode = if (!pageMode.isNullOrBlank() && pageMode != "unknown") pageMode else cur.pageMode
            val nextTitle = courseTitle?.trim()?.takeIf { title ->
                title.isNotEmpty() &&
                    !title.equals("智慧教学", ignoreCase = true) &&
                    !title.equals("资源管理", ignoreCase = true) &&
                    !title.endsWith(" - 资源管理")
            } ?: cur.courseTitle
            val incomingEp = episodeLabel?.trim().orEmpty()
            val curEp = cur.episodeLabel
            val incomingHasBoth = incomingEp.contains("周") && incomingEp.contains("节")
            val curHasBoth = curEp.contains("周") && curEp.contains("节")
            val nextEpisodeLabel = when {
                incomingEp.isEmpty() -> curEp
                curEp.isEmpty() -> incomingEp
                incomingHasBoth -> incomingEp
                !curHasBoth -> incomingEp
                else -> curEp
            }
            cur.copy(
                pageMode = nextMode,
                courseTitle = nextTitle,
                episodeLabel = nextEpisodeLabel,
                teacher = teacher?.trim()?.takeIf { it.isNotEmpty() } ?: cur.teacher,
                classroom = classroom?.trim()?.takeIf { it.isNotEmpty() } ?: cur.classroom,
                pageUrl = pageUrl?.takeIf { it.isNotBlank() } ?: cur.pageUrl
            )
        }
    }

    fun addOrMergeStream(
        fullUrl: String,
        viewNum: Int = 0,
        explicitLabel: String? = null,
        kindHint: MediaKind? = null,
        source: String = "sniffer"
    ) {
        val cleanUrl = fullUrl.trim()
        if (cleanUrl.isEmpty() || cleanUrl.startsWith("blob:", ignoreCase = true)) return

        val kind = kindHint?.takeIf { it != MediaKind.UNKNOWN } ?: MediaKind.classifyUrl(cleanUrl)
        if (kind == MediaKind.UNKNOWN && !cleanUrl.contains("CloudIPC", ignoreCase = true)) return

        val normKey = normalizeMediaKey(cleanUrl)
        val label = inferCameraLabel(cleanUrl, explicitLabel, kind, viewNum)
        val inferredMode = when {
            kind == MediaKind.FLV -> "live"
            kind == MediaKind.MP4 && cleanUrl.lowercase(Locale.ROOT).contains("/vod/") -> "vod"
            else -> null
        }

        _snapshot.update { cur ->
            val list = cur.streams.toMutableList()
            val idx = list.indexOfFirst { it.normalizedKey == normKey }
            if (idx >= 0) {
                val existing = list[idx]
                val betterViewNum = if (viewNum > 0) viewNum else existing.viewNum
                val betterName = when {
                    betterViewNum > 0 && cameraNameForViewNum(betterViewNum) != null ->
                        cameraNameForViewNum(betterViewNum)!! + " (${kind.name})"
                    !isGenericCameraLabel(label) && (isGenericCameraLabel(existing.viewName) || source == "api") ->
                        label
                    else -> existing.viewName
                }
                val betterUrl = if (cleanUrl.length >= existing.fullUrl.length) cleanUrl else existing.fullUrl
                val merged = existing.copy(
                    viewNum = betterViewNum,
                    viewName = betterName,
                    fullUrl = betterUrl,
                    kind = if (existing.kind == MediaKind.UNKNOWN) kind else existing.kind,
                    source = if (source == "api") "api" else existing.source,
                    likelySilent = isLikelySilentView(betterViewNum, betterName)
                )
                list[idx] = merged
            } else {
                val id = "$source-$viewNum-${normKey.hashCode().toUInt()}"
                list.add(
                    MediaStream(
                        id = id,
                        viewNum = viewNum,
                        viewName = label,
                        fullUrl = cleanUrl,
                        normalizedKey = normKey,
                        kind = kind,
                        source = source,
                        likelySilent = isLikelySilentView(viewNum, label)
                    )
                )
            }
            val nextMode = if (cur.pageMode == "unknown" && inferredMode != null) inferredMode else cur.pageMode
            cur.copy(pageMode = nextMode, streams = sortStreams(list))
        }
    }

    fun addPlatformCaption(item: PlatformCaptionItem) {
        if (item.rawText.isBlank()) return
        _snapshot.update { cur ->
            val exists = cur.platformCaptions.any { it.url == item.url && it.rawText == item.rawText }
            if (exists) cur else cur.copy(platformCaptions = cur.platformCaptions + item)
        }
    }

    fun updatePlaybackClock(
        currentTimeMs: Long,
        durationMs: Long,
        paused: Boolean,
        playbackRate: Float,
        source: String
    ) {
        val clk = PlaybackClock(
            currentTimeMs = currentTimeMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            paused = paused,
            playbackRate = if (playbackRate > 0f) playbackRate else 1f,
            source = source,
            updatedAtElapsedMs = SystemClock.elapsedRealtime()
        )
        _snapshot.update { it.copy(playbackClock = clk) }
    }

    fun preferredAudioStream(kindFilter: MediaKind? = null): MediaStream? {
        val all = _snapshot.value.streams
        val filtered = if (kindFilter != null) all.filter { it.kind == kindFilter } else all
        if (filtered.isEmpty()) return null
        return filtered.firstOrNull { !it.likelySilent && (it.viewNum == 1 || it.viewNum == 2) }
            ?: filtered.firstOrNull { !it.likelySilent }
            ?: filtered.firstOrNull()
    }

    private fun sortStreams(items: List<MediaStream>): List<MediaStream> {
        return items.sortedWith(
            compareBy<MediaStream>(
                { it.likelySilent },
                { if (it.viewNum in 1..4) it.viewNum else 99 },
                { it.viewName }
            )
        )
    }
}

package cn.edu.usst.livemedia.player

import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.TranscriptCue
import kotlin.math.max

sealed class PlayableTrackOption {
    abstract val id: String
    abstract val label: String
    abstract val primaryAudioStream: MediaStream
    abstract val primaryVideoStream: MediaStream

    data class Merged(
        val videoStream: MediaStream,
        val audioStream: MediaStream
    ) : PlayableTrackOption() {
        override val id: String = "merged:${videoStream.normalizedKey}+${audioStream.normalizedKey}"
        override val label: String = run {
            val videoLabel = if (videoStream.viewNum == 5 || videoStream.viewName.contains("PPT", ignoreCase = true)) {
                "PPT画面"
            } else {
                videoStream.viewName.substringBefore(" (").trim()
            }
            val audioLabel = if (audioStream.viewNum == 1 || audioStream.viewNum == 2 || audioStream.viewName.contains("教师")) {
                "教师声音"
            } else {
                "${audioStream.viewName.substringBefore(" (").trim()}声音"
            }
            "$videoLabel + $audioLabel (合流)"
        }
        override val primaryAudioStream: MediaStream = audioStream
        override val primaryVideoStream: MediaStream = videoStream
    }

    data class Single(
        val stream: MediaStream
    ) : PlayableTrackOption() {
        override val id: String = "single:${stream.normalizedKey}"
        override val label: String = if (stream.likelySilent) "${stream.viewName} (仅画面/可能无声)" else stream.viewName
        override val primaryAudioStream: MediaStream = stream
        override val primaryVideoStream: MediaStream = stream
    }
}

object MultiTrackStreamComposer {

    /**
     * Builds track choices, prepending PPT capture-card + Teacher audio merge whenever both exist in matching media families.
     */
    fun buildPlayableOptions(streams: List<MediaStream>): List<PlayableTrackOption> {
        val playable = streams.filter {
            it.kind == MediaKind.MP4 || it.kind == MediaKind.FLV || it.kind == MediaKind.HLS || it.kind == MediaKind.UNKNOWN
        }.distinctBy { it.normalizedKey }
        if (playable.isEmpty()) return emptyList()

        val options = mutableListOf<PlayableTrackOption>()
        val silentPpt = playable.firstOrNull { it.likelySilent }
        val teacherVoiced = playable.firstOrNull { !it.likelySilent && (it.viewNum == 1 || it.viewNum == 2) }
            ?: playable.firstOrNull { !it.likelySilent }

        if (silentPpt != null &&
            teacherVoiced != null &&
            silentPpt.normalizedKey != teacherVoiced.normalizedKey &&
            isCompatibleForMerge(silentPpt.kind, teacherVoiced.kind)
        ) {
            options.add(PlayableTrackOption.Merged(videoStream = silentPpt, audioStream = teacherVoiced))
        }

        playable.forEach { options.add(PlayableTrackOption.Single(it)) }
        return options
    }

    private fun isCompatibleForMerge(a: MediaKind, b: MediaKind): Boolean {
        val isVodA = (a == MediaKind.MP4 || a == MediaKind.UNKNOWN)
        val isVodB = (b == MediaKind.MP4 || b == MediaKind.UNKNOWN)
        return isVodA == isVodB
    }

    /**
     * Given track groups from MergingMediaSource(videoSource, audioSource):
     * - video group 0 belongs to PPT capture-card video
     * - audio group (audioGroupCount - 1) belongs to Teacher audio even when PPT also contains a silent audio track.
     */
    fun resolveMergedTrackIndices(videoGroupCount: Int, audioGroupCount: Int): Pair<Int, Int> {
        val vidIdx = if (videoGroupCount > 0) 0 else -1
        val audIdx = if (audioGroupCount > 0) audioGroupCount - 1 else -1
        return vidIdx to audIdx
    }

    /**
     * Picks the best single-stream fallback when a merged PPT+teacher source fails to play:
     * prefer the voiced audio stream's own Single option, otherwise the first Single option.
     */
    fun findMergedFallbackIndex(
        options: List<PlayableTrackOption>,
        failed: PlayableTrackOption.Merged
    ): Int {
        val audioKey = failed.audioStream.normalizedKey
        val exactAudioIdx = options.indexOfFirst {
            it is PlayableTrackOption.Single && it.stream.normalizedKey == audioKey
        }
        if (exactAudioIdx >= 0) return exactAudioIdx
        return options.indexOfFirst { it is PlayableTrackOption.Single }
    }

    /**
     * Binary search for the active cue index at [timeMs] (for scrolling highlight). Returns -1 if none.
     */
    fun findActiveCueIndex(cues: List<TranscriptCue>, timeMs: Long): Int {
        if (cues.isEmpty() || timeMs < 0L) return -1
        var lo = 0
        var hi = cues.lastIndex
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= timeMs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate < 0) return -1
        val cue = cues[candidate]
        val effectiveEnd = max(cue.endMs, cue.startMs + 800L)
        return if (timeMs <= effectiveEnd + 350L) candidate else -1
    }
}

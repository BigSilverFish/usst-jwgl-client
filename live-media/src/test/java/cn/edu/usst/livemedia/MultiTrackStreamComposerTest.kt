package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.model.isPlaybackRoute
import cn.edu.usst.livemedia.player.MultiTrackStreamComposer
import cn.edu.usst.livemedia.player.PlayableTrackOption
import cn.edu.usst.livemedia.sniffer.LiveSessionStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiTrackStreamComposerTest {

    @Test
    fun buildPlayableOptionsPrependsPptPlusTeacherMergedOption() {
        val ppt = MediaStream(
            id = "s1",
            viewNum = 5,
            viewName = "PPT大屏采集卡 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/vod/ppt.mp4?auth_key=1",
            normalizedKey = "https://livevod.usst.edu.cn/vod/ppt.mp4",
            kind = MediaKind.MP4,
            likelySilent = true
        )
        val teacher = MediaStream(
            id = "s2",
            viewNum = 1,
            viewName = "教师全景 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/vod/teacher.mp4?auth_key=2",
            normalizedKey = "https://livevod.usst.edu.cn/vod/teacher.mp4",
            kind = MediaKind.MP4,
            likelySilent = false
        )

        val options = MultiTrackStreamComposer.buildPlayableOptions(listOf(ppt, teacher))
        assertEquals(3, options.size)
        val merged = options[0] as PlayableTrackOption.Merged
        assertEquals(ppt.normalizedKey, merged.videoStream.normalizedKey)
        assertEquals(teacher.normalizedKey, merged.audioStream.normalizedKey)
        assertEquals(teacher.normalizedKey, merged.primaryAudioStream.normalizedKey)
        assertTrue(options[1] is PlayableTrackOption.Single)
        assertTrue(options[2] is PlayableTrackOption.Single)
    }

    @Test
    fun buildPlayableOptionsSkipsMergeWhenAllStreamsVoiced() {
        val teacher1 = MediaStream(
            id = "s1",
            viewNum = 1,
            viewName = "教师全景",
            fullUrl = "https://live.usst.edu.cn/1.flv",
            normalizedKey = "https://live.usst.edu.cn/1.flv",
            kind = MediaKind.FLV,
            likelySilent = false
        )
        val options = MultiTrackStreamComposer.buildPlayableOptions(listOf(teacher1))
        assertEquals(1, options.size)
        assertTrue(options[0] is PlayableTrackOption.Single)
    }

    @Test
    fun resolveMergedTrackIndicesHandlesBothZeroAndSilentPptAudio() {
        // Case 1: PPT has 0 audio tracks, Teacher has 1 audio track -> total audio groups = 1
        assertEquals(0 to 0, MultiTrackStreamComposer.resolveMergedTrackIndices(videoGroupCount = 2, audioGroupCount = 1))
        // Case 2: PPT has 1 silent audio track, Teacher has 1 audio track -> total audio groups = 2
        assertEquals(0 to 1, MultiTrackStreamComposer.resolveMergedTrackIndices(videoGroupCount = 2, audioGroupCount = 2))
    }

    @Test
    fun findActiveCueIndexReturnsMatchingCueAcrossBoundaries() {
        val cues = listOf(
            TranscriptCue("a", 1000L, 3000L, "第一句"),
            TranscriptCue("b", 5000L, 8000L, "第二句")
        )
        assertEquals(-1, MultiTrackStreamComposer.findActiveCueIndex(cues, 500L))
        assertEquals(0, MultiTrackStreamComposer.findActiveCueIndex(cues, 1500L))
        assertEquals(-1, MultiTrackStreamComposer.findActiveCueIndex(cues, 4000L))
        assertEquals(1, MultiTrackStreamComposer.findActiveCueIndex(cues, 6500L))
    }

    @Test
    fun isPlaybackRouteIdentifiesPlayerPagesAndExcludesListPages() {
        assertTrue(isPlaybackRoute("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/play-video?teclId=3903"))
        assertTrue(isPlaybackRoute("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/play-live?courseId=101"))
        assertTrue(isPlaybackRoute("https://live.usst.edu.cn/jy-application-resourcemanage-ui/#/play-center"))
        assertFalse(isPlaybackRoute("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/videoList"))
        assertFalse(isPlaybackRoute("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/liveList"))
        assertFalse(isPlaybackRoute("https://jwgl.usst.edu.cn/"))
    }

    @Test
    fun routeTransitionPreservesEarlyStreamsIntoPlaybackAndClearsBetweenVideos() {
        val store = LiveSessionStateStore()
        store.onRouteChanged("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/videoList")
        // Early webRequest stream arrives during transition to playback
        store.addOrMergeStream(
            fullUrl = "https://livevod.usst.edu.cn/vod/a/1.mp4",
            viewNum = 1,
            kindHint = MediaKind.MP4,
            source = "webRequest"
        )
        store.onRouteChanged("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/play-video?teclId=100")
        assertEquals(1, store.snapshot.value.streams.size)

        // Duplicate same-route event does not wipe streams
        store.onRouteChanged("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/play-video?teclId=100")
        assertEquals(1, store.snapshot.value.streams.size)

        // Switching to a different video clears previous video's streams
        store.onRouteChanged("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/play-video?teclId=200")
        assertEquals(0, store.snapshot.value.streams.size)
    }
}

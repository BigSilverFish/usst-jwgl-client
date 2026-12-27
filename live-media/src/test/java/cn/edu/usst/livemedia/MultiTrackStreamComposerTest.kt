package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.model.cameraDescriptionForStream
import cn.edu.usst.livemedia.model.computeStepsBackToLiveResourceHome
import cn.edu.usst.livemedia.model.inferCameraLabel
import cn.edu.usst.livemedia.model.isPlaybackRoute
import cn.edu.usst.livemedia.model.resolveLiveResourceHomeUrl
import cn.edu.usst.livemedia.player.MultiTrackStreamComposer
import cn.edu.usst.livemedia.player.PlayableTrackOption
import cn.edu.usst.livemedia.sniffer.LiveSessionStateStore
import cn.edu.usst.livemedia.sniffer.LiveSnifferBridge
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

    @Test
    fun inferCameraLabelAndMergeUpgradeIvsStreamsWithoutDowngrading() {
        val store = LiveSessionStateStore()
        val teacherUrl = "https://livevod.usst.edu.cn/ivs/123/56108/record.mp4"
        val pptUrl = "https://livevod.usst.edu.cn/ivs/123/56109/record.mp4"

        // Early sniff yields generic channel ID labels
        assertEquals("机位 56108 (MP4)", inferCameraLabel(teacherUrl, null, MediaKind.MP4, 0))
        store.addOrMergeStream(teacherUrl, viewNum = 0, explicitLabel = null, kindHint = MediaKind.MP4, source = "webRequest")
        store.addOrMergeStream(pptUrl, viewNum = 0, explicitLabel = null, kindHint = MediaKind.MP4, source = "webRequest")
        assertEquals("机位 56108 (MP4)", store.snapshot.value.streams.first { it.fullUrl == teacherUrl }.viewName)

        // API view info upgrades labels to semantic camera roles
        store.addOrMergeStream(teacherUrl, viewNum = 1, explicitLabel = "教师1", kindHint = MediaKind.MP4, source = "api")
        store.addOrMergeStream(pptUrl, viewNum = 5, explicitLabel = "PPT", kindHint = MediaKind.MP4, source = "api")

        val teacher = store.snapshot.value.streams.first { it.fullUrl == teacherUrl }
        val ppt = store.snapshot.value.streams.first { it.fullUrl == pptUrl }
        assertEquals("教师全景 (MP4)", teacher.viewName)
        assertEquals("PPT大屏 (MP4)", ppt.viewName)
        assertFalse(teacher.likelySilent)
        assertTrue(ppt.likelySilent)

        // Subsequent generic sniff event must NOT downgrade semantic labels
        store.addOrMergeStream(teacherUrl, viewNum = 0, explicitLabel = "机位 56108 (MP4)", kindHint = MediaKind.MP4, source = "performance")
        store.addOrMergeStream(pptUrl, viewNum = 0, explicitLabel = "机位 56109 (MP4)", kindHint = MediaKind.MP4, source = "webRequest")
        assertEquals("教师全景 (MP4)", store.snapshot.value.streams.first { it.fullUrl == teacherUrl }.viewName)
        assertEquals("PPT大屏 (MP4)", store.snapshot.value.streams.first { it.fullUrl == pptUrl }.viewName)

        // Merged option label contains no sparkle emoji
        val options = MultiTrackStreamComposer.buildPlayableOptions(store.snapshot.value.streams)
        val merged = options.first() as PlayableTrackOption.Merged
        assertFalse(merged.label.contains("✨"))
        assertEquals("PPT画面 + 教师声音 (合流)", merged.label)
    }

    @Test
    fun cameraDescriptionForStreamIncludesRoleAndIvsChannelId() {
        val teacher = MediaStream(
            id = "t",
            viewNum = 1,
            viewName = "教师全景 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/ivs/123/56108/a.mp4",
            kind = MediaKind.MP4
        )
        val ppt = MediaStream(
            id = "p",
            viewNum = 5,
            viewName = "PPT大屏 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/ivs/123/56109/a.mp4",
            kind = MediaKind.MP4
        )
        val board = MediaStream(
            id = "b",
            viewNum = 6,
            viewName = "电子白板/黑板 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/ivs/123/56110/a.mp4",
            kind = MediaKind.MP4
        )
        val student = MediaStream(
            id = "s",
            viewNum = 3,
            viewName = "学生全景 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/ivs/123/56111/a.mp4",
            kind = MediaKind.MP4
        )

        val tDesc = cameraDescriptionForStream(teacher)
        val pDesc = cameraDescriptionForStream(ppt)
        val bDesc = cameraDescriptionForStream(board)
        val sDesc = cameraDescriptionForStream(student)

        assertTrue(tDesc.contains("教师全景") && tDesc.contains("黑板") && tDesc.contains("#56108"))
        assertTrue(pDesc.contains("PPT") && pDesc.contains("无音频") && pDesc.contains("#56109"))
        assertTrue(bDesc.contains("黑板") && bDesc.contains("无音频") && bDesc.contains("#56110"))
        assertTrue(sDesc.contains("学生全景") && sDesc.contains("#56111"))
    }

    @Test
    fun snifferBridgeProcessesVodApiCameraViews() {
        val store = LiveSessionStateStore()
        val bridge = LiveSnifferBridge(store)
        val json = """
            {
              "type": "API_CAMERA_VIEWS",
              "payload": {
                "teclId": "3903",
                "views": [
                  {
                    "viewNum": 1,
                    "viewName": "教师全景 (MP4)",
                    "fullUrl": "https://livevod.usst.edu.cn/ivs/99/56108/1.mp4",
                    "kind": "mp4"
                  },
                  {
                    "viewNum": 5,
                    "viewName": "PPT大屏 (MP4)",
                    "fullUrl": "https://livevod.usst.edu.cn/ivs/99/56109/1.mp4",
                    "kind": "mp4"
                  },
                  {
                    "viewNum": 6,
                    "viewName": "电子白板/黑板 (MP4)",
                    "fullUrl": "https://livevod.usst.edu.cn/ivs/99/56110/1.mp4",
                    "kind": "mp4"
                  }
                ]
              }
            }
        """.trimIndent()
        bridge.onEvent(json)
        val streams = store.snapshot.value.streams
        assertEquals(3, streams.size)
        assertEquals("教师全景 (MP4)", streams.first { it.viewNum == 1 }.viewName)
        assertEquals("PPT大屏 (MP4)", streams.first { it.viewNum == 5 }.viewName)
        assertEquals("电子白板/黑板 (MP4)", streams.first { it.viewNum == 6 }.viewName)
    }

    @Test
    fun findMergedFallbackIndexPrefersTeacherAudioStream() {
        val ppt = MediaStream(
            id = "s1",
            viewNum = 5,
            viewName = "PPT大屏 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/vod/ppt.mp4",
            normalizedKey = "https://livevod.usst.edu.cn/vod/ppt.mp4",
            kind = MediaKind.MP4,
            likelySilent = true
        )
        val teacher = MediaStream(
            id = "s2",
            viewNum = 1,
            viewName = "教师全景 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/vod/teacher.mp4",
            normalizedKey = "https://livevod.usst.edu.cn/vod/teacher.mp4",
            kind = MediaKind.MP4,
            likelySilent = false
        )
        val merged = PlayableTrackOption.Merged(videoStream = ppt, audioStream = teacher)
        val options = listOf(merged, PlayableTrackOption.Single(ppt), PlayableTrackOption.Single(teacher))

        assertEquals(2, MultiTrackStreamComposer.findMergedFallbackIndex(options, merged))
    }

    @Test
    fun findMergedFallbackIndexFallsBackToFirstSingleOrNegativeOne() {
        val ppt = MediaStream(
            id = "s1",
            viewNum = 5,
            viewName = "PPT大屏 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/vod/ppt.mp4",
            normalizedKey = "https://livevod.usst.edu.cn/vod/ppt.mp4",
            kind = MediaKind.MP4,
            likelySilent = true
        )
        val teacher = MediaStream(
            id = "s2",
            viewNum = 1,
            viewName = "教师全景 (MP4)",
            fullUrl = "https://livevod.usst.edu.cn/vod/teacher.mp4",
            normalizedKey = "https://livevod.usst.edu.cn/vod/teacher.mp4",
            kind = MediaKind.MP4,
            likelySilent = false
        )
        val merged = PlayableTrackOption.Merged(videoStream = ppt, audioStream = teacher)

        assertEquals(1, MultiTrackStreamComposer.findMergedFallbackIndex(listOf(merged, PlayableTrackOption.Single(ppt)), merged))
        assertEquals(-1, MultiTrackStreamComposer.findMergedFallbackIndex(listOf(merged), merged))
    }

    @Test
    fun computeStepsBackToLiveResourceHomeSkipsPlaybackAndAuthEntries() {
        val history = listOf(
            "https://ids6.usst.edu.cn/authserver/login",
            "https://live.usst.edu.cn/jy-application-resourcemanage/oauth2/authorize?json=0",
            "https://live.usst.edu.cn/jy-application-resourcemanage-ui/",
            "https://live.usst.edu.cn/jy-application-resourcemanage-ui/#/play-center?id=1",
            "https://live.usst.edu.cn/jy-application-resourcemanage-ui/#/play-center?id=2"
        )
        assertEquals(-2, computeStepsBackToLiveResourceHome(history, currentIndex = 4))
        assertEquals(
            0,
            computeStepsBackToLiveResourceHome(
                listOf(
                    "https://ids6.usst.edu.cn/authserver/login",
                    "https://live.usst.edu.cn/jy-application-resourcemanage-ui/#/play-center?id=1"
                ),
                currentIndex = 1
            )
        )
    }

    @Test
    fun resolveLiveResourceHomeUrlMatchesDesktopOrMobileUi() {
        assertEquals(
            "https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/liveList",
            resolveLiveResourceHomeUrl("https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/play-video?teclId=1")
        )
        assertEquals(
            "https://live.usst.edu.cn/jy-application-resourcemanage-ui/",
            resolveLiveResourceHomeUrl("https://live.usst.edu.cn/jy-application-resourcemanage-ui/#/play-center?id=1")
        )
    }
}

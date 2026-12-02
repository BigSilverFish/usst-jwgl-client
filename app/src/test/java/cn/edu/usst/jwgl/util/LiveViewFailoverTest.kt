package cn.edu.usst.jwgl.util

import android.content.ContextWrapper
import cn.edu.usst.jwgl.data.model.LiveCameraConstant
import cn.edu.usst.jwgl.data.model.LiveDeviceViewDto
import cn.edu.usst.jwgl.data.network.LiveUsstClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveViewFailoverTest {

    private class FakeAppContext : ContextWrapper(null) {
        override fun getApplicationContext(): android.content.Context = this
    }

    private fun view(viewNum: Int): LiveDeviceViewDto = LiveDeviceViewDto(
        deviViewNum = viewNum,
        chanNameMainPlayUrl = "https://live.usst.edu.cn/live/stream_$viewNum.flv",
        mainTokenStr = "tok",
        chanGbidMain = null,
        deviceStatus = 1
    )

    @Test
    fun selectOptimalCandidateViews_keepsPptFirstAndRetainsCameraFallbacks() {
        val client = LiveUsstClient(FakeAppContext())
        val ordered = client.selectOptimalCandidateViews(
            listOf(
                view(LiveCameraConstant.VIEW_STUDENT_1),
                view(LiveCameraConstant.VIEW_TEACHER_1),
                view(LiveCameraConstant.VIEW_PPT),
                view(LiveCameraConstant.VIEW_TEACHER_2),
                view(LiveCameraConstant.VIEW_COMPOSITE)
            )
        )

        assertEquals(
            listOf(
                LiveCameraConstant.VIEW_PPT,
                LiveCameraConstant.VIEW_COMPOSITE,
                LiveCameraConstant.VIEW_TEACHER_2,
                LiveCameraConstant.VIEW_TEACHER_1
            ),
            ordered.map { it.deviViewNum }
        )
    }

    @Test
    fun classifySampledPixels_detectsBlueSignalLossWithOsdTextAndAcceptsNormalSlides() {
        val blue = 0xFF0A2BFF.toInt()
        val whiteText = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()

        // 90% pure blue + 10% white OSD text ("信号丢失" / clock) -> BLUE_NO_SIGNAL
        val signalLossPixels = IntArray(500) { idx ->
            if (idx % 10 == 0) whiteText else blue
        }
        assertEquals(
            SmartLiveQrRollcallManager.Companion.FrameSignalState.BLUE_NO_SIGNAL,
            SmartLiveQrRollcallManager.classifySampledPixels(signalLossPixels)
        )

        // 96% black -> DARK_NO_SIGNAL
        val darkPixels = IntArray(500) { idx ->
            if (idx % 25 == 0) whiteText else black
        }
        assertEquals(
            SmartLiveQrRollcallManager.Companion.FrameSignalState.DARK_NO_SIGNAL,
            SmartLiveQrRollcallManager.classifySampledPixels(darkPixels)
        )

        // Normal PPT slide (white background + dark QR + blue header) -> VALID
        val slidePixels = IntArray(500) { idx ->
            when {
                idx < 100 -> blue
                idx % 3 == 0 -> black
                else -> whiteText
            }
        }
        assertEquals(
            SmartLiveQrRollcallManager.Companion.FrameSignalState.VALID,
            SmartLiveQrRollcallManager.classifySampledPixels(slidePixels)
        )
    }

    @Test
    fun liveViewScheduler_failsOverOnSignalLossAndHonorsManualPreference() {
        val ppt = view(LiveCameraConstant.VIEW_PPT)
        val composite = view(LiveCameraConstant.VIEW_COMPOSITE)
        val teacher = view(LiveCameraConstant.VIEW_TEACHER_2)
        val scheduler = SmartLiveQrRollcallManager.LiveViewScheduler(listOf(ppt, composite, teacher))

        assertEquals(ppt.deviViewNum, scheduler.nextView(null, 1_000L).deviViewNum)

        // PPT reports blue-screen signal loss -> immediately fails over to composite
        scheduler.reportSignalLoss(ppt.deviViewNum, nowMs = 1_000L, cooldownMs = 25_000L)
        assertTrue(scheduler.hasAlternativeReady(ppt.deviViewNum, 1_000L))
        assertEquals(composite.deviViewNum, scheduler.nextView(null, 1_150L).deviViewNum)

        // Composite also fails -> moves to teacher camera
        scheduler.reportStreamFailure(composite.deviViewNum, nowMs = 1_150L, cooldownMs = 15_000L)
        assertEquals(teacher.deviViewNum, scheduler.nextView(null, 1_400L).deviViewNum)

        // Manual preference overrides cooldown
        assertEquals(ppt.deviViewNum, scheduler.nextView(ppt, 2_000L).deviViewNum)

        // After cooldown expires, PPT becomes primary again
        assertEquals(ppt.deviViewNum, scheduler.nextView(null, 27_000L).deviViewNum)
    }
}

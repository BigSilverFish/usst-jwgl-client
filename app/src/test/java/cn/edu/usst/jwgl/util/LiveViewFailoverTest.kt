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
}

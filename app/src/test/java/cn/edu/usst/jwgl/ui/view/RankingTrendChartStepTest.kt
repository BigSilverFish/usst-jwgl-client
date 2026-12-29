package cn.edu.usst.jwgl.ui.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingTrendChartStepTest {

    @Test
    fun `single point or enough width keeps step 1`() {
        assertEquals(1, RankingTrendChartView.computeXLabelStep(1, 300f, 50f, 8f))
        assertEquals(1, RankingTrendChartView.computeXLabelStep(4, 300f, 50f, 8f))
    }

    @Test
    fun `large font narrow plot increases step to avoid overlap`() {
        // 8 points -> 7 intervals; label+gap = 90px -> required = 630px on 260px plot -> ceil(630/260) = 3
        val step = RankingTrendChartView.computeXLabelStep(
            pointCount = 8,
            plotWidthPx = 260f,
            maxLabelWidthPx = 80f,
            minGapPx = 10f
        )
        assertEquals(3, step)
        assertTrue(step > 1)
    }

    @Test
    fun `non-positive plot width safely returns 1`() {
        assertEquals(1, RankingTrendChartView.computeXLabelStep(5, 0f, 60f, 8f))
    }
}

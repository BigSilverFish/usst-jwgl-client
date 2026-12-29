package cn.edu.usst.jwgl.ui.adapter

import cn.edu.usst.jwgl.data.model.CourseGrade
import cn.edu.usst.jwgl.ui.view.PearlBreathingClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseGradeProgressHelperTest {

    @Test
    fun `standard 30-70 course resolves independent per-item tiers and weights`() {
        val grade = CourseGrade(
            courseId = "MATH103",
            courseName = "线性代数",
            regularScore = "90",
            regularRatio = "30",
            finalScore = "86",
            finalRatio = "70",
            overallScore = "87"
        )
        val section = CourseGradeProgressHelper.buildSubScoreSection(grade)

        assertTrue(section.visible)
        assertTrue(section.regular.visible)
        assertTrue(section.regular.showDot)
        assertEquals("平时 (30%)", section.regular.labelText)
        assertEquals("90分", section.regular.scoreText)
        assertEquals(GradeScoreTier.GREEN, section.regular.tier)
        assertEquals(90f, section.regular.progressPercent, 0.001f)
        assertEquals(0.3f, section.regular.segmentWeight, 0.001f)

        assertTrue(section.finalExam.visible)
        assertTrue(section.finalExam.showDot)
        assertEquals("期末 (70%)", section.finalExam.labelText)
        assertEquals("86分", section.finalExam.scoreText)
        assertEquals(GradeScoreTier.BLUE, section.finalExam.tier)
        assertEquals(86f, section.finalExam.progressPercent, 0.001f)
        assertEquals(0.7f, section.finalExam.segmentWeight, 0.001f)
    }

    @Test
    fun `100-0 course uses single full segment and hides zero-weight dot`() {
        val grade = CourseGrade(
            courseId = "PE102",
            courseName = "体育(2)",
            regularScore = "90",
            regularRatio = "100",
            finalScore = "90",
            finalRatio = "0",
            overallScore = "90"
        )
        val section = CourseGradeProgressHelper.buildSubScoreSection(grade)

        assertTrue(section.visible)
        assertEquals(1f, section.regular.segmentWeight, 0.001f)
        assertEquals(0f, section.finalExam.segmentWeight, 0.001f)
        assertTrue(section.regular.showDot)
        assertFalse(section.finalExam.showDot)
        assertTrue(section.regular.visible)
        assertTrue(section.finalExam.visible)
        assertEquals("90分", section.regular.scoreText)
        assertEquals("90分", section.finalExam.scoreText)
        assertEquals("期末", section.finalExam.labelText)
    }

    @Test
    fun `missing sub-scores collapses entire section`() {
        val grade = CourseGrade(
            courseId = "PE102",
            courseName = "大学体育(2)",
            regularScore = "",
            regularRatio = "",
            finalScore = "   ",
            finalRatio = "",
            overallScore = "优秀"
        )
        val section = CourseGradeProgressHelper.buildSubScoreSection(grade)

        assertFalse(section.visible)
    }

    @Test
    fun `missing ratios falls back to 50-50 and omits parentheses`() {
        val grade = CourseGrade(
            regularScore = "82",
            regularRatio = "",
            finalScore = "74",
            finalRatio = "0",
            overallScore = "78"
        )
        val section = CourseGradeProgressHelper.buildSubScoreSection(grade)

        assertTrue(section.visible)
        assertEquals(0.5f, section.regular.segmentWeight, 0.001f)
        assertEquals(0.5f, section.finalExam.segmentWeight, 0.001f)
        assertEquals("平时", section.regular.labelText)
        assertEquals("期末", section.finalExam.labelText)
        assertEquals(GradeScoreTier.BLUE, section.regular.tier)
        assertEquals(GradeScoreTier.PURPLE, section.finalExam.tier)
    }

    @Test
    fun `ratios with trailing percent are parsed without double percent`() {
        val grade = CourseGrade(
            regularScore = "95",
            regularRatio = "40%",
            finalScore = "84",
            finalRatio = " 60 % ",
            overallScore = "88.5"
        )
        val section = CourseGradeProgressHelper.buildSubScoreSection(grade)

        assertEquals("平时 (40%)", section.regular.labelText)
        assertEquals("期末 (60%)", section.finalExam.labelText)
        assertEquals(0.4f, section.regular.segmentWeight, 0.001f)
        assertEquals(0.6f, section.finalExam.segmentWeight, 0.001f)
    }

    @Test
    fun `non-numeric grades map tiers and progress without appending unit`() {
        assertEquals(GradeScoreTier.GREEN, CourseGradeProgressHelper.resolveTier("优秀"))
        assertEquals(GradeScoreTier.BLUE, CourseGradeProgressHelper.resolveTier("良好"))
        assertEquals(GradeScoreTier.PURPLE, CourseGradeProgressHelper.resolveTier("中等"))
        assertEquals(GradeScoreTier.ORANGE, CourseGradeProgressHelper.resolveTier("及格"))
        assertEquals(GradeScoreTier.RED, CourseGradeProgressHelper.resolveTier("不及格"))
        assertEquals(GradeScoreTier.RED, CourseGradeProgressHelper.resolveTier("不合格"))

        assertEquals(95f, CourseGradeProgressHelper.parseScoreProgress("优秀"), 0.001f)
        assertEquals(85f, CourseGradeProgressHelper.parseScoreProgress("良好"), 0.001f)
        assertEquals(75f, CourseGradeProgressHelper.parseScoreProgress("中等"), 0.001f)
        assertEquals(65f, CourseGradeProgressHelper.parseScoreProgress("及格"), 0.001f)
        assertEquals(45f, CourseGradeProgressHelper.parseScoreProgress("不及格"), 0.001f)

        assertEquals("优秀", CourseGradeProgressHelper.formatScoreText("优秀"))
        assertEquals("88.5分", CourseGradeProgressHelper.formatScoreText("88.5"))
        assertEquals("--", CourseGradeProgressHelper.formatScoreText(""))
    }

    @Test
    fun `numeric progress clamps out-of-range scores`() {
        assertEquals(0f, CourseGradeProgressHelper.parseScoreProgress("-5"), 0.001f)
        assertEquals(100f, CourseGradeProgressHelper.parseScoreProgress("108"), 0.001f)
    }

    @Test
    fun `computeStackedBarFractions calculates 30-70 weighted contributions and softens regular`() {
        val result = CourseGradeProgressHelper.computeStackedBarFractions(
            firstWeight = 0.3f,
            firstPercent = 90f,
            secondWeight = 0.7f,
            secondPercent = 86f
        )
        assertEquals(0.27f, result.firstFraction, 0.0001f)
        assertEquals(0.602f, result.secondFraction, 0.0001f)
        assertTrue(result.softenFirst)
    }

    @Test
    fun `computeStackedBarFractions sums to full track for 100-100 course`() {
        val result = CourseGradeProgressHelper.computeStackedBarFractions(
            firstWeight = 40f,
            firstPercent = 100f,
            secondWeight = 60f,
            secondPercent = 100f
        )
        assertEquals(0.4f, result.firstFraction, 0.0001f)
        assertEquals(0.6f, result.secondFraction, 0.0001f)
        assertEquals(1.0f, result.firstFraction + result.secondFraction, 0.0001f)
        assertTrue(result.softenFirst)
    }

    @Test
    fun `computeStackedBarFractions keeps full opacity for 100-0 and 0-100 single-segment courses`() {
        val onlyRegular = CourseGradeProgressHelper.computeStackedBarFractions(
            firstWeight = 1f,
            firstPercent = 92f,
            secondWeight = 0f,
            secondPercent = 92f
        )
        assertEquals(0.92f, onlyRegular.firstFraction, 0.0001f)
        assertEquals(0f, onlyRegular.secondFraction, 0.0001f)
        assertFalse(onlyRegular.softenFirst)

        val onlyFinal = CourseGradeProgressHelper.computeStackedBarFractions(
            firstWeight = 0f,
            firstPercent = 0f,
            secondWeight = 1f,
            secondPercent = 88f
        )
        assertEquals(0f, onlyFinal.firstFraction, 0.0001f)
        assertEquals(0.88f, onlyFinal.secondFraction, 0.0001f)
        assertFalse(onlyFinal.softenFirst)
    }

    @Test
    fun `computeStackedBarFractions clamps out-of-range percentages`() {
        val result = CourseGradeProgressHelper.computeStackedBarFractions(
            firstWeight = 0.5f,
            firstPercent = -10f,
            secondWeight = 0.5f,
            secondPercent = 120f
        )
        assertEquals(0f, result.firstFraction, 0.0001f)
        assertEquals(0.5f, result.secondFraction, 0.0001f)
        assertTrue(result.softenFirst)
    }

    @Test
    fun `resolveOverallGpaTier maps all 9 standard GPA tiers and continuous values`() {
        assertEquals(OverallGpaTier.GPA_4_5, CourseGradeProgressHelper.resolveOverallGpaTier(4.5, "96"))
        assertEquals(OverallGpaTier.GPA_4_0, CourseGradeProgressHelper.resolveOverallGpaTier(4.0, "92"))
        assertEquals(OverallGpaTier.GPA_3_5, CourseGradeProgressHelper.resolveOverallGpaTier(3.5, "87"))
        assertEquals(OverallGpaTier.GPA_3_5, CourseGradeProgressHelper.resolveOverallGpaTier(3.7, "87"))
        assertEquals(OverallGpaTier.GPA_3_0, CourseGradeProgressHelper.resolveOverallGpaTier(3.0, "82"))
        assertEquals(OverallGpaTier.GPA_2_5, CourseGradeProgressHelper.resolveOverallGpaTier(2.5, "77"))
        assertEquals(OverallGpaTier.GPA_2_0, CourseGradeProgressHelper.resolveOverallGpaTier(2.0, "72"))
        assertEquals(OverallGpaTier.GPA_1_5, CourseGradeProgressHelper.resolveOverallGpaTier(1.5, "65"))
        assertEquals(OverallGpaTier.GPA_1_0, CourseGradeProgressHelper.resolveOverallGpaTier(1.0, "60"))
        assertEquals(OverallGpaTier.GPA_0_0, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "52"))
    }

    @Test
    fun `resolveOverallGpaTier falls back cleanly when gpa is zero or missing`() {
        assertEquals(OverallGpaTier.GPA_4_5, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "96"))
        assertEquals(OverallGpaTier.GPA_2_5, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "76"))
        assertEquals(OverallGpaTier.GPA_0_0, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "52"))
        assertEquals(OverallGpaTier.GPA_1_5, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "合格"))
        assertEquals(OverallGpaTier.GPA_0_0, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "不及格"))
        assertEquals(OverallGpaTier.GPA_4_0, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "优秀"))
        assertEquals(OverallGpaTier.DEFAULT, CourseGradeProgressHelper.resolveOverallGpaTier(0.0, "   "))
    }

    @Test
    fun `PearlBreathingClock computePhases returns expected cosine-eased cycle`() {
        val p0 = PearlBreathingClock.computePhases(0L)
        assertEquals(0f, p0.easedPhase, 0.0001f)
        assertEquals(0f, p0.cyclePhase, 0.0001f)

        val pHalf = PearlBreathingClock.computePhases(1800L)
        assertEquals(1f, pHalf.easedPhase, 0.0001f)
        assertEquals(0.5f, pHalf.cyclePhase, 0.0001f)

        val pFull = PearlBreathingClock.computePhases(3600L)
        assertEquals(0f, pFull.easedPhase, 0.0001f)
        assertEquals(0f, pFull.cyclePhase, 0.0001f)
    }

    @Test
    fun `PearlBreathingClock interpolateCyclicColor hits exact stops and wraps smoothly`() {
        val stops = intArrayOf(
            0xFF000000.toInt(),
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt()
        )
        assertEquals(stops[0], PearlBreathingClock.interpolateCyclicColor(stops, 0f))
        assertEquals(stops[1], PearlBreathingClock.interpolateCyclicColor(stops, 1f / 3f))
        assertEquals(stops[2], PearlBreathingClock.interpolateCyclicColor(stops, 2f / 3f))
        assertEquals(stops[0], PearlBreathingClock.interpolateCyclicColor(stops, 1f))
        assertEquals(0xFF7F0000.toInt(), PearlBreathingClock.interpolateCyclicColor(stops, 1f / 6f))
        assertEquals(
            0xFF800000.toInt(),
            PearlBreathingClock.interpolateCyclicColor(intArrayOf(0xFF000000.toInt(), 0xFFFF0000.toInt()), 0.25f)
        )
    }
}

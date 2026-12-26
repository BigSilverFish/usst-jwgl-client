package cn.edu.usst.jwgl.data.demo

import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.sandbox.SelectionChannelStateResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoModeIsolationTest {

    @After
    fun tearDown() {
        DemoModeManager.exitDemoMode()
    }

    @Test
    fun demoProfileMatchesRequiredPersona() {
        val profile = DemoModeManager.enterDemoModeForTest()
        assertTrue(DemoModeManager.isActive)
        assertEquals("1234567890", profile.studentId)
        assertEquals("演示专用", profile.name)
        assertEquals("2025", profile.grade)
        assertEquals("4", profile.durationYears)
        assertEquals("演示专用学院", profile.college)
        assertEquals("制药工程（演示）", profile.major)
        assertEquals("演示专用班", profile.className)
    }

    @Test
    fun demoDatasetIsCrossModuleCoherentAndNonEmpty() {
        DemoModeManager.enterDemoModeForTest()

        val grades = DemoModeManager.demoGrades()
        assertEquals(2, grades.semesters.size)
        assertTrue(grades.totalCredits > 30.0)
        assertTrue(grades.cumulativeGpa in 3.5..4.5)
        grades.semesters.flatMap { it.courses }.forEach { course ->
            assertFalse("regularRatio should not include %: ${course.regularRatio}", course.regularRatio.contains("%"))
            assertFalse("finalRatio should not include %: ${course.finalRatio}", course.finalRatio.contains("%"))
            assertEquals(
                "Course ${course.courseId} GPA mismatch",
                DemoDataFactory.usstScoreToGpa(course.overallScore.toDouble()),
                course.gpa,
                0.001
            )
        }

        val progress = DemoModeManager.demoAcademicProgress()
        assertEquals("制药工程（演示）", progress.majorName)
        assertTrue(progress.categories.isNotEmpty())
        assertTrue(progress.coursesByCategory.isNotEmpty())

        val ranking = DemoModeManager.demoRankingHistory()
        assertTrue(ranking.snapshots.size >= 2)
        assertEquals("制药工程（演示）", ranking.latestSnapshot?.major)
        assertEquals(grades.cumulativeGpa, ranking.snapshots[1].weightedGpa ?: -1.0, 0.001)

        val exams = DemoModeManager.demoExams()
        assertTrue(exams.size >= 4)

        val tt = DemoModeManager.demoTimetable()
        assertTrue(tt.courses.size >= 10)
        // Includes overlapping pair on Thu nodes 6-7 to demonstrate side-by-side rendering
        val thu67 = tt.courses.filter { it.dayOfWeek == 4 && it.startSection == 6 }
        assertTrue(thu67.size >= 2)

        assertTrue(DemoModeManager.demoTronClassCourses().isNotEmpty())
        assertTrue(DemoModeManager.demoTronClassTodos().isNotEmpty())
        assertTrue(DemoModeManager.demoTronClassRollcalls().isNotEmpty())
        assertTrue(DemoModeManager.demoChaoXingCourses().isNotEmpty())
        assertTrue(DemoModeManager.demoChaoXingTodos().isNotEmpty())
        assertTrue(DemoModeManager.demoChaoXingRollcalls().isNotEmpty())

        assertTrue(DemoModeManager.demoColleges().isNotEmpty())
        assertTrue(DemoModeManager.demoSchoolCourses().size >= 12)
        assertTrue(DemoModeManager.demoFreeClassrooms("一教").isNotEmpty())

        val plans = DemoModeManager.loadDemoSandboxPlans("2026-2027-2")
        assertEquals(1, plans.size)
        assertNotNull(DemoModeManager.getDemoActivePlanId("2026-2027-2"))
        assertEquals(2, plans.first().entries.size)
        assertEquals(5.0, plans.first().entries.sumOf { it.xf }, 0.01)

        val selCtx = DemoModeManager.demoSelectionContext()
        assertEquals(
            SelectionChannelState.PREVIEW_ONLY,
            SelectionChannelStateResolver.resolveChannelState(selCtx)
        )
        assertEquals(3, selCtx.categories.size)
        selCtx.categories.forEach { cat ->
            val courses = DemoModeManager.demoSelectionCourses(cat.id)
            assertTrue("Category ${cat.id} should have courses", courses.isNotEmpty())
            courses.forEach { c ->
                val classes = DemoModeManager.demoTeachingClasses(c.courseUniqueId)
                assertTrue("Course ${c.courseId} should have teaching classes", classes.isNotEmpty())
            }
        }

        val selected = DemoModeManager.demoSelectedCourses()
        assertEquals(4, selected.size)
        assertEquals(12.0, selected.sumOf { it.credit }, 0.01)
        val targetTt = DemoModeManager.demoTimetable("2026", "12")
        assertEquals(
            selected.map { it.courseId }.toSet(),
            targetTt.courses.map { it.courseCode }.toSet()
        )
    }

    @Test
    fun exitDemoModeResetsInMemoryStateCleanly() {
        DemoModeManager.enterDemoModeForTest()
        assertTrue(DemoModeManager.isActive)

        DemoModeManager.saveDemoSandboxPlans("2026-2027-2", emptyList())
        assertTrue(DemoModeManager.loadDemoSandboxPlans("2026-2027-2").isEmpty())

        DemoModeManager.exitDemoMode()
        assertFalse(DemoModeManager.isActive)

        // Re-entering produces fresh initial seed data (no stale mutations)
        DemoModeManager.enterDemoModeForTest()
        assertEquals(1, DemoModeManager.loadDemoSandboxPlans("2026-2027-2").size)
    }

    @Test
    fun usstScoreToGpaFollowsOfficialStepScale() {
        val expected = listOf(
            59.0 to 0.0,
            60.0 to 1.0,
            61.0 to 1.5,
            69.0 to 1.5,
            70.0 to 2.0,
            74.0 to 2.0,
            75.0 to 2.5,
            79.0 to 2.5,
            80.0 to 3.0,
            84.0 to 3.0,
            85.0 to 3.5,
            89.0 to 3.5,
            90.0 to 4.0,
            94.0 to 4.0,
            95.0 to 4.5,
            100.0 to 4.5
        )
        expected.forEach { (score, gpa) ->
            assertEquals("score=$score", gpa, DemoDataFactory.usstScoreToGpa(score), 0.001)
        }
    }
}

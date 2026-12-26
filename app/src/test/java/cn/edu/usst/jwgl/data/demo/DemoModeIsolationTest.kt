package cn.edu.usst.jwgl.data.demo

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
        }

        val progress = DemoModeManager.demoAcademicProgress()
        assertEquals("制药工程（演示）", progress.majorName)
        assertTrue(progress.categories.isNotEmpty())
        assertTrue(progress.coursesByCategory.isNotEmpty())

        val ranking = DemoModeManager.demoRankingHistory()
        assertTrue(ranking.snapshots.size >= 2)
        assertEquals("制药工程（演示）", ranking.latestSnapshot?.major)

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
        assertTrue(plans.first().entries.isNotEmpty())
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
}

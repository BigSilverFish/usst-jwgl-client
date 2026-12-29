package cn.edu.usst.jwgl.domain.portal

import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class PortalCourseFilterTest {

    private val baseNowMs = 1_800_000_000_000L

    private fun course(
        id: String,
        platform: LearningPlatform,
        cleanName: String,
        name: String = cleanName,
        teacher: String = "王老师",
        code: String? = null,
        semester: String? = "2026-2027-1"
    ) = UnifiedCourse(
        unifiedId = id,
        platform = platform,
        originalCourseId = id,
        name = name,
        cleanName = cleanName,
        teacherName = teacher,
        courseCode = code,
        semesterCode = semester
    )

    private fun todo(
        id: String,
        platform: LearningPlatform,
        deadlineMs: Long? = baseNowMs + 60_000L,
        isSubmitted: Boolean = false,
        isLocked: Boolean = false
    ) = UnifiedTodo(
        unifiedId = id,
        platform = platform,
        originalTodoId = id,
        courseId = "c_$id",
        originalCourseId = "1",
        courseName = "课程",
        cleanCourseName = "课程",
        title = "作业$id",
        cleanTitle = "作业$id",
        deadlineDate = deadlineMs?.let(::Date),
        deadlineMillis = deadlineMs,
        isSubmitted = isSubmitted,
        isLocked = isLocked
    )

    private fun bulletin(id: String, platform: LearningPlatform) = UnifiedBulletin(
        unifiedId = id,
        platform = platform,
        originalBulletinId = id,
        courseId = "c_$id",
        originalCourseId = "1",
        courseName = "课程",
        title = "公告$id",
        content = "正文",
        cleanContent = "正文"
    )

    @Test
    fun apply_singlePlatformModeForcesTronClassFilter() {
        val todos = listOf(
            todo("tc", LearningPlatform.TRONCLASS),
            todo("cx", LearningPlatform.CHAOXING),
            todo("dual", LearningPlatform.DUAL),
            todo("overdue", LearningPlatform.TRONCLASS, deadlineMs = baseNowMs - 10L)
        )
        val bulletins = listOf(
            bulletin("tc_b", LearningPlatform.TRONCLASS),
            bulletin("cx_b", LearningPlatform.CHAOXING),
            bulletin("dual_b", LearningPlatform.DUAL)
        )
        val courses = listOf(
            course("tc_c", LearningPlatform.TRONCLASS, "高等数学"),
            course("cx_c", LearningPlatform.CHAOXING, "大学物理"),
            course("dual_c", LearningPlatform.DUAL, "数据结构")
        )

        val snapshot = PortalCourseFilter.apply(
            allTodos = todos,
            allBulletins = bulletins,
            allCourses = courses,
            criteria = PortalFilterCriteria(
                isDualPlatformMode = false,
                platformFilter = LearningPlatform.CHAOXING,
                selectedSemester = "2026-2027-1",
                searchQuery = ""
            ),
            nowMs = baseNowMs
        )

        assertEquals(LearningPlatform.TRONCLASS, snapshot.effectivePlatformFilter)
        assertEquals(listOf("tc", "dual"), snapshot.filteredTodos.map { it.unifiedId })
        assertEquals(listOf("tc_b", "dual_b"), snapshot.filteredBulletins.map { it.unifiedId })
        assertEquals(listOf("tc_c", "dual_c"), snapshot.filteredCourses.map { it.unifiedId })
        assertEquals("本学期在读课程", snapshot.courseSectionTitle)
    }

    @Test
    fun apply_dualPlatformVisibilityAndChaoXingSkipsSemesterFilter() {
        val courses = listOf(
            course("tc_cur", LearningPlatform.TRONCLASS, "高数", semester = "2026-2027-1"),
            course("cx_old", LearningPlatform.CHAOXING, "通识课", semester = "2024-2025-2"),
            course("cx_none", LearningPlatform.CHAOXING, "拓展课", semester = null),
            course("dual_cur", LearningPlatform.DUAL, "数据结构", semester = "2026-2027-1")
        )

        val cxSnap = PortalCourseFilter.apply(
            emptyList(), emptyList(), courses,
            PortalFilterCriteria(true, LearningPlatform.CHAOXING, "2026-2027-1", ""),
            nowMs = baseNowMs
        )
        assertEquals(listOf("cx_old", "cx_none", "dual_cur"), cxSnap.filteredCourses.map { it.unifiedId })
        assertEquals("超星学习通在修课程", cxSnap.courseSectionTitle)

        val dualOnlySnap = PortalCourseFilter.apply(
            emptyList(), emptyList(), courses,
            PortalFilterCriteria(true, LearningPlatform.DUAL, PortalCourseFilter.SEMESTER_ALL, ""),
            nowMs = baseNowMs
        )
        assertEquals(listOf("dual_cur"), dualOnlySnap.filteredCourses.map { it.unifiedId })

        val otherSnap = PortalCourseFilter.apply(
            emptyList(), emptyList(), courses,
            PortalFilterCriteria(true, null, PortalCourseFilter.SEMESTER_OTHER, ""),
            nowMs = baseNowMs
        )
        assertEquals(listOf("cx_none"), otherSnap.filteredCourses.map { it.unifiedId })
        assertEquals("其他/拓展课程", otherSnap.courseSectionTitle)
    }

    @Test
    fun apply_searchMatchesAllFieldsCaseInsensitively() {
        val courses = listOf(
            course("1", LearningPlatform.TRONCLASS, "数据结构", name = "数据结构(CS101)", teacher = "Alice", code = "CS-101"),
            course("2", LearningPlatform.TRONCLASS, "操作系统", name = "操作系统原理", teacher = "Bob", code = "OS-202")
        )
        fun search(q: String) = PortalCourseFilter.apply(
            emptyList(), emptyList(), courses,
            PortalFilterCriteria(true, null, PortalCourseFilter.SEMESTER_ALL, q),
            nowMs = baseNowMs
        )

        assertEquals(listOf("1"), search("cs101").filteredCourses.map { it.unifiedId })
        assertEquals(listOf("1"), search("alice").filteredCourses.map { it.unifiedId })
        assertEquals(listOf("2"), search("os-202").filteredCourses.map { it.unifiedId })
        assertEquals(listOf("2"), search("  操作 ").filteredCourses.map { it.unifiedId })
        assertEquals("搜索结果 (\"  操作 \")", search("  操作 ").courseSectionTitle)
    }

    @Test
    fun resolveCourseSectionTitle_coversAllSixBranches() {
        assertEquals(
            "搜索结果 (\"高数\")",
            PortalCourseFilter.resolveCourseSectionTitle("高数", LearningPlatform.CHAOXING, "ALL", "2026-2027-1")
        )
        assertEquals(
            "超星学习通在修课程",
            PortalCourseFilter.resolveCourseSectionTitle("", LearningPlatform.CHAOXING, "2025-2026-2", "2026-2027-1")
        )
        assertEquals(
            "本学期在读课程",
            PortalCourseFilter.resolveCourseSectionTitle("", null, "2026-2027-1", "2026-2027-1")
        )
        assertEquals(
            "全部学期课程",
            PortalCourseFilter.resolveCourseSectionTitle("", null, "ALL", "2026-2027-1")
        )
        assertEquals(
            "其他/拓展课程",
            PortalCourseFilter.resolveCourseSectionTitle("", null, "OTHER", "2026-2027-1")
        )
        assertEquals(
            "在读课程 (2025-2026-2)",
            PortalCourseFilter.resolveCourseSectionTitle("", null, "2025-2026-2", "2026-2027-1")
        )
    }

    @Test
    fun resolveSemesterChips_handlesEmptyInvalidFallbackAndOtherBucket() {
        val emptyPlan = PortalCourseFilter.resolveSemesterChips(emptyList(), "2026-2027-1")
        assertTrue(emptyPlan.chips.isEmpty())
        assertEquals("", emptyPlan.latestSemester)
        assertFalse(emptyPlan.hasOther)

        val courses = listOf(
            course("1", LearningPlatform.TRONCLASS, "A", semester = "2025-2026-2"),
            course("2", LearningPlatform.TRONCLASS, "B", semester = "2026-2027-1"),
            course("3", LearningPlatform.CHAOXING, "C", semester = null)
        )
        val fallbackPlan = PortalCourseFilter.resolveSemesterChips(courses, "2020-2021-1")
        assertEquals("2026-2027-1", fallbackPlan.effectiveSelectedSemester)
        assertEquals("2026-2027-1", fallbackPlan.latestSemester)
        assertTrue(fallbackPlan.hasOther)
        assertEquals(
            listOf("2026-2027-1 (本学期)", "2025-2026-2", "全部学期", "其他课程"),
            fallbackPlan.chips.map { it.label }
        )
        assertEquals(listOf(true, false, false, false), fallbackPlan.chips.map { it.isSelected })

        val otherSelected = PortalCourseFilter.resolveSemesterChips(courses, PortalCourseFilter.SEMESTER_OTHER)
        assertEquals(PortalCourseFilter.SEMESTER_OTHER, otherSelected.effectiveSelectedSemester)
        assertTrue(otherSelected.chips.last().isSelected)
    }

    @Test
    fun findCourseMatchingScheduledName_prefersExactLatestThenClosestFuzzy() {
        val courses = listOf(
            course("old_exact", LearningPlatform.TRONCLASS, "高等数学(A)", semester = "2025-2026-2"),
            course("new_exact", LearningPlatform.TRONCLASS, "高等数学（B）", semester = "2026-2027-1"),
            course("fuzzy_long", LearningPlatform.TRONCLASS, "线性代数进阶专题", semester = "2026-2027-1"),
            course("fuzzy_old_short", LearningPlatform.TRONCLASS, "线性代数A", semester = "2025-2026-1"),
            course("fuzzy_new_short", LearningPlatform.TRONCLASS, "线性代数B", semester = "2026-2027-1")
        )

        assertEquals("new_exact", PortalCourseFilter.findCourseMatchingScheduledName(courses, "高等数学")?.unifiedId)
        assertEquals("fuzzy_new_short", PortalCourseFilter.findCourseMatchingScheduledName(courses, "线性代数")?.unifiedId)
        assertNull(PortalCourseFilter.findCourseMatchingScheduledName(courses, "不存在课程"))
        assertNull(PortalCourseFilter.findCourseMatchingScheduledName(courses, "   "))
    }
}

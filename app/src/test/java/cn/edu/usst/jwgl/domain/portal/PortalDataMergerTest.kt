package cn.edu.usst.jwgl.domain.portal

import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassTodo
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class PortalDataMergerTest {

    private val baseNowMs = 1_800_000_000_000L // fixed UTC timestamp

    private fun isoUtc(millis: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(millis))
    }

    private fun makeTcTodo(
        id: Long,
        courseId: Long = 100L,
        courseName: String = "高等数学(2026-2027-1)",
        title: String = "作业$id",
        deadlineMs: Long? = baseNowMs + TimeUnit.HOURS.toMillis(12),
        isLocked: Boolean = false
    ) = TronClassTodo(
        id = id,
        title = title,
        courseId = courseId,
        courseName = courseName,
        endTime = deadlineMs?.let(::isoUtc),
        type = "homework",
        isLocked = isLocked
    )

    private fun makeCxTodo(
        id: String,
        courseId: String = "200",
        classId: String = "300",
        courseName: String = "大学物理",
        title: String = "实验报告",
        deadlineMs: Long? = baseNowMs + TimeUnit.HOURS.toMillis(24),
        isSubmitted: Boolean = false,
        isLocked: Boolean = false
    ) = UnifiedTodo(
        unifiedId = "cx_work_$id",
        platform = LearningPlatform.CHAOXING,
        originalTodoId = id,
        courseId = "cx_${courseId}_$classId",
        originalCourseId = courseId,
        originalClassId = classId,
        courseName = courseName,
        cleanCourseName = courseName,
        title = title,
        cleanTitle = title,
        deadlineDate = deadlineMs?.let(::Date),
        deadlineMillis = deadlineMs,
        isSubmitted = isSubmitted,
        isLocked = isLocked
    )

    private fun makeTcCourse(
        id: Long,
        name: String,
        courseCode: String? = null,
        teacher: String? = "张老师"
    ) = TronClassCourse(
        id = id,
        name = name,
        courseCode = courseCode,
        teacher = teacher
    )

    private fun makeCxCourse(
        courseId: String,
        classId: String,
        courseName: String,
        teacherName: String = "李老师"
    ) = ChaoXingCourse(
        courseId = courseId,
        classId = classId,
        courseName = courseName,
        teacherName = teacherName
    )

    private fun makeTcBulletin(
        id: Long,
        courseId: Long = 100L,
        title: String = "公告$id",
        createdAt: String = isoUtc(baseNowMs - TimeUnit.HOURS.toMillis(1))
    ) = TronClassBulletin(
        id = id,
        title = title,
        content = "<p>正文$id</p>",
        createdAt = createdAt,
        courseId = courseId,
        courseName = "高等数学"
    )

    private fun makeCxNotice(
        id: String,
        publishMillis: Long,
        title: String = "通知$id"
    ) = UnifiedBulletin(
        unifiedId = "cx_notice_$id",
        platform = LearningPlatform.CHAOXING,
        originalBulletinId = id,
        courseId = "cx_200_300",
        originalCourseId = "200",
        courseName = "大学物理",
        title = title,
        content = "内容$id",
        cleanContent = "内容$id",
        publishMillis = publishMillis
    )

    @Test
    fun isTodoActive_respectsDeadlineLockAndSubmittedBoundaries() {
        assertFalse(PortalDataMerger.isTodoActive(makeCxTodo("1", deadlineMs = baseNowMs), baseNowMs))
        assertFalse(PortalDataMerger.isTodoActive(makeCxTodo("2", deadlineMs = baseNowMs - 1L), baseNowMs))
        assertTrue(PortalDataMerger.isTodoActive(makeCxTodo("3", deadlineMs = baseNowMs + 1L), baseNowMs))
        assertTrue(PortalDataMerger.isTodoActive(makeCxTodo("4", deadlineMs = null), baseNowMs))
        assertFalse(PortalDataMerger.isTodoActive(makeCxTodo("5", deadlineMs = baseNowMs + 10_000L, isLocked = true), baseNowMs))
        assertFalse(PortalDataMerger.isTodoActive(makeCxTodo("6", deadlineMs = baseNowMs + 10_000L, isSubmitted = true), baseNowMs))
        assertFalse(PortalDataMerger.isTodoActive(makeCxTodo("7", deadlineMs = null, isLocked = true), baseNowMs))
        assertFalse(PortalDataMerger.isTodoActive(makeCxTodo("8", deadlineMs = null, isSubmitted = true), baseNowMs))
    }

    @Test
    fun sanitizeChaoXingTodos_filtersBeforeDedupAndEnrichesTruncatedCourseName() {
        val cxCourses = listOf(
            makeCxCourse(courseId = "200", classId = "300", courseName = "大学物理学(A)")
        )
        val overdueDup = makeCxTodo(
            id = "old_1",
            courseName = "大学物理学...",
            title = "第一章习题",
            deadlineMs = baseNowMs - TimeUnit.HOURS.toMillis(2)
        )
        val activeDup = makeCxTodo(
            id = "new_2",
            courseName = "大学物理学...",
            title = "第一章习题",
            deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(5)
        )
        val submitted = makeCxTodo(
            id = "sub_3",
            title = "第二章习题",
            isSubmitted = true
        )
        val locked = makeCxTodo(
            id = "lock_4",
            title = "第三章习题",
            isLocked = true
        )

        val result = PortalDataMerger.sanitizeChaoXingTodos(
            cxTodos = listOf(overdueDup, activeDup, submitted, locked),
            cxCourses = cxCourses,
            nowMs = baseNowMs
        )

        assertEquals(1, result.size)
        assertEquals("new_2", result.first().originalTodoId)
        assertEquals("大学物理学(A)", result.first().cleanCourseName)
    }

    @Test
    fun mergeTodos_singlePlatformDedupsFiltersAndSortsNullDeadlinesLast() {
        val tNoDdl = makeTcTodo(id = 1L, title = "无期限任务", deadlineMs = null)
        val tLate = makeTcTodo(id = 2L, title = "晚截止", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(48))
        val tEarly = makeTcTodo(id = 3L, title = "早截止", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(6))
        val tOverdue = makeTcTodo(id = 4L, title = "已逾期", deadlineMs = baseNowMs - TimeUnit.HOURS.toMillis(1))
        val tLocked = makeTcTodo(id = 5L, title = "已锁定", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(2), isLocked = true)
        val tSameSigDup = makeTcTodo(id = 6L, title = "早截止", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(6))
        val cxIgnored = makeCxTodo(id = "cx_9", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(1))

        val filtered = PortalDataMerger.mergeTodos(
            tcTodos = listOf(tNoDdl, tLate, tEarly, tOverdue, tLocked, tSameSigDup),
            cxTodos = listOf(cxIgnored),
            dualMode = false,
            filterActiveTcTodos = true,
            nowMs = baseNowMs
        )
        assertEquals(listOf("3", "2", "1"), filtered.map { it.originalTodoId })

        val unfiltered = PortalDataMerger.mergeTodos(
            tcTodos = listOf(tNoDdl, tOverdue, tLocked),
            dualMode = false,
            filterActiveTcTodos = false,
            nowMs = baseNowMs
        )
        assertEquals(listOf("4", "5", "1"), unfiltered.map { it.originalTodoId })
    }

    @Test
    fun mergeTodos_dualPlatformCombinesAndSortsByDeadlineAscending() {
        val tcLater = makeTcTodo(id = 10L, title = "畅课任务", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(20))
        val cxSooner = makeCxTodo(id = "cx_1", courseId = "200", classId = "300", title = "超星任务", deadlineMs = baseNowMs + TimeUnit.HOURS.toMillis(4))
        val cxCourses = listOf(makeCxCourse("200", "300", "大学物理"))
        val tcNoDdl = makeTcTodo(id = 11L, title = "畅课无期限", deadlineMs = null)

        val result = PortalDataMerger.mergeTodos(
            tcTodos = listOf(tcNoDdl, tcLater),
            cxTodos = listOf(cxSooner),
            cxCourses = cxCourses,
            dualMode = true,
            nowMs = baseNowMs
        )

        assertEquals(listOf("cx_1", "10", "11"), result.map { it.originalTodoId })
    }

    @Test
    fun mergeBulletins_deduplicatesByUnifiedIdAndSortsDescending() {
        val bOld = makeTcBulletin(id = 1L, createdAt = isoUtc(baseNowMs - TimeUnit.HOURS.toMillis(10)))
        val bNew = makeTcBulletin(id = 2L, createdAt = isoUtc(baseNowMs - TimeUnit.HOURS.toMillis(1)))
        val bDup = makeTcBulletin(id = 2L, title = "重复公告2", createdAt = isoUtc(baseNowMs - TimeUnit.HOURS.toMillis(1)))
        val cxMid = makeCxNotice(id = "9", publishMillis = baseNowMs - TimeUnit.HOURS.toMillis(5))

        val single = PortalDataMerger.mergeBulletins(
            tcBulletins = listOf(bOld, bNew, bDup),
            cxNotices = listOf(cxMid),
            dualMode = false
        )
        assertEquals(listOf("tc_bulletin_2", "tc_bulletin_1"), single.map { it.unifiedId })

        val dual = PortalDataMerger.mergeBulletins(
            tcBulletins = listOf(bOld, bNew, bDup),
            cxNotices = listOf(cxMid, cxMid),
            dualMode = true
        )
        assertEquals(listOf("tc_bulletin_2", "cx_notice_9", "tc_bulletin_1"), dual.map { it.unifiedId })
    }

    @Test
    fun mergeCourses_handlesCustomSemestersManualBindingsUnboundPairsAndLabExclusion() {
        val tcMath = makeTcCourse(id = 1L, name = "高等数学A(2026-2027-1)")
        val tcLab = makeTcCourse(id = 2L, name = "大学物理实验(2026-2027-1)")
        val tcNoSem = makeTcCourse(id = 3L, name = "工程伦理")
        val cxTheory = makeCxCourse(courseId = "202", classId = "c2", courseName = "大学物理")
        val cxManualTarget = makeCxCourse(courseId = "999", classId = "c9", courseName = "微积分拓展")
        val cxUnbound = makeCxCourse(courseId = "101", classId = "c1", courseName = "高等数学A")

        // Single mode applies tc custom semester and skips fusion
        val single = PortalDataMerger.mergeCourses(
            tcCourses = listOf(tcNoSem),
            cxCourses = listOf(cxManualTarget),
            dualMode = false,
            prefs = PortalCourseFusionPreferences(tcCustomSemesters = mapOf("3" to "2025-2026-2"))
        )
        assertEquals(1, single.size)
        assertEquals("2025-2026-2", single.first().semesterCode)
        assertEquals(LearningPlatform.TRONCLASS, single.first().platform)

        // Dual mode with empty cxCourses falls back cleanly
        val dualEmptyCx = PortalDataMerger.mergeCourses(
            tcCourses = listOf(tcMath),
            cxCourses = emptyList(),
            dualMode = true
        )
        assertEquals(1, dualEmptyCx.size)
        assertEquals(LearningPlatform.TRONCLASS, dualEmptyCx.first().platform)

        // Dual mode respects manualBindings, unboundPairs blacklist, and lab/theory exclusion
        val dual = PortalDataMerger.mergeCourses(
            tcCourses = listOf(tcMath, tcLab, tcNoSem),
            cxCourses = listOf(cxTheory, cxManualTarget, cxUnbound),
            dualMode = true,
            prefs = PortalCourseFusionPreferences(
                tcCustomSemesters = mapOf("3" to "2026-2027-1"),
                manualBindings = mapOf("1" to "999"),
                unboundPairs = setOf("1_101")
            )
        )
        val fusedMath = dual.first { it.originalCourseId == "1" }
        assertEquals(LearningPlatform.DUAL, fusedMath.platform)
        assertEquals("999", fusedMath.rawChaoXingCourse?.courseId)

        val labOnly = dual.first { it.originalCourseId == "2" }
        assertEquals(LearningPlatform.TRONCLASS, labOnly.platform)

        val cxTheoryOnly = dual.first { it.unifiedId == "cx_202_c2" }
        assertEquals(LearningPlatform.CHAOXING, cxTheoryOnly.platform)

        val cxUnboundOnly = dual.first { it.unifiedId == "cx_101_c1" }
        assertEquals(LearningPlatform.CHAOXING, cxUnboundOnly.platform)
    }

    @Test
    fun selectTargetCoursesForBulletins_picksLatestSemesterOrFallsBackToLimit() {
        val withSem = listOf(
            makeTcCourse(1L, "旧课(2025-2026-2)"),
            makeTcCourse(2L, "新课A(2026-2027-1)"),
            makeTcCourse(3L, "新课B(2026-2027-1)")
        )
        assertEquals(listOf(2L, 3L), PortalDataMerger.selectTargetCoursesForBulletins(withSem).map { it.id })

        val noSem = (1L..15L).map { makeTcCourse(it, "拓展课$it") }
        assertEquals(12, PortalDataMerger.selectTargetCoursesForBulletins(noSem).size)
        assertEquals(5, PortalDataMerger.selectTargetCoursesForBulletins(noSem, fallbackLimit = 5).size)
        assertTrue(PortalDataMerger.selectTargetCoursesForBulletins(emptyList()).isEmpty())
    }

    @Test
    fun filterTodosWithinWindow_respectsExactBoundariesAndNullDeadlines() {
        val dayMs = TimeUnit.DAYS.toMillis(1)
        val atNow = makeCxTodo("atNow", deadlineMs = baseNowMs)
        val justAfterNow = makeCxTodo("afterNow", deadlineMs = baseNowMs + 1L)
        val atMax = makeCxTodo("atMax", deadlineMs = baseNowMs + 7 * dayMs)
        val pastMax = makeCxTodo("pastMax", deadlineMs = baseNowMs + 7 * dayMs + 1L)
        val noDdl = makeCxTodo("noDdl", deadlineMs = null)

        val result = PortalDataMerger.filterTodosWithinWindow(
            activeTodos = listOf(atNow, justAfterNow, atMax, pastMax, noDdl),
            withinDays = 7,
            nowMs = baseNowMs
        )
        assertEquals(listOf("afterNow", "atMax", "noDdl"), result.map { it.originalTodoId })
    }

    @Test
    fun filterBulletinsWithinWindow_keepsZeroTimestampAndRecentOnly() {
        val dayMs = TimeUnit.DAYS.toMillis(1)
        val unknownTime = makeCxNotice("zero", publishMillis = 0L)
        val exactEdge = makeCxNotice("edge", publishMillis = baseNowMs - 7 * dayMs)
        val tooOld = makeCxNotice("old", publishMillis = baseNowMs - 7 * dayMs - 1L)
        val recent = makeCxNotice("recent", publishMillis = baseNowMs - dayMs)

        val result = PortalDataMerger.filterBulletinsWithinWindow(
            bulletins = listOf(unknownTime, exactEdge, tooOld, recent),
            withinDays = 7,
            nowMs = baseNowMs
        )
        assertEquals(listOf("zero", "edge", "recent"), result.map { it.originalBulletinId })
    }
}

package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.AuthoritativeCourseModule
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CachedSelectionPreviewSnapshot
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TeachingClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPreviewSnapshotTest {

    @Test
    fun `snapshot sanitizedForStorage strips doJxbId and validates semester and expiry`() {
        val nowMs = 1_797_600_000_000L
        val tab01 = SelectionCategoryTab("01", "主修课程", "XK1", "1", "2024", "1208")
        val course = SelectionCourse("12080010", "KCH_1", "计算机网络", 3.0, "48", "01", "专业必修", 50)
        val tc = TeachingClass(
            jxbId = "JXB_1",
            doJxbId = "SECRET_TICKET_TOKEN",
            className = "(2026-2027-2)-12080010-01",
            jxbbh = "01",
            teacherInfo = "1001/王教授/教授",
            scheduleTime = "周二第3-5节{1-16周}",
            location = "一教201",
            campus = "军工路校区",
            capacity = 60,
            selectedCount = 50,
            remainingCapacity = 10,
            credit = 3.0,
            collegeName = "光电学院",
            teachingMode = "中文教学"
        )
        val snap = CachedSelectionPreviewSnapshot(
            semesterCode = "2026-2027-2",
            xkxnm = "2026",
            xkxqm = "12",
            roundName = "第一轮",
            timeRange = "2026-12-21 12:30:00 ~ 2026-12-25 16:00:00",
            savedAt = nowMs - 3600_000L,
            categories = listOf(tab01),
            coursesByTab = mapOf("01" to listOf(course)),
            classesByCourseId = mapOf("KCH_1" to listOf(tc))
        )

        assertTrue(snap.isValidFor("2026-2027-2", nowMs = nowMs))
        assertFalse(snap.isValidFor("2027-2028-1", nowMs = nowMs))
        assertFalse(snap.isValidFor("2026-2027-2", nowMs = nowMs + 15L * 24 * 3600 * 1000L))

        val sanitized = snap.sanitizedForStorage()
        assertEquals("", sanitized.classesByCourseId["KCH_1"]?.first()?.doJxbId)

        val offlineCtx = sanitized.toOfflineSelectionContext()
        assertTrue(offlineCtx.indexParams.isEmpty())
        assertEquals(1, offlineCtx.categories.size)
    }

    @Test
    fun `categorizePlanCourses prioritizes selection pool visibility and promotes major pool courses`() {
        val inPoolScheduled = AcademicCourse(
            name = "嵌入式系统软件开发",
            code = "12080100",
            credits = 3.0,
            status = "notStarted",
            suggestedSemester = "2026-2027-2",
            courseNature = "必修",
            categoryId = "CAT_MAJOR",
            categoryName = "专业核心"
        )
        val inPoolTermMismatchPromoted = AcademicCourse(
            name = "编译原理",
            code = "12080200",
            credits = 3.0,
            status = "notStarted",
            suggestedSemester = "2027-2028-1",
            suggestedTermOrder = 7,
            courseNature = "必修",
            categoryId = "CAT_MAJOR",
            categoryName = "专业核心"
        )
        val notInPoolSuppressed = AcademicCourse(
            name = "跨专业限制课",
            code = "99990001",
            credits = 2.0,
            status = "notStarted",
            suggestedSemester = "2026-2027-2",
            courseNature = "必修",
            categoryId = "CAT_MAJOR",
            categoryName = "专业核心"
        )

        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                majorName = "计算机科学与技术",
                categories = listOf(CreditCategory(id = "CAT_MAJOR", name = "专业核心", earned = 0.0, required = 10.0))
            ),
            flatCourses = listOf(inPoolScheduled, inPoolTermMismatchPromoted, notInPoolSuppressed),
            updatedAt = 1000L
        )
        val profile = StudentProfile(studentId = "24350101", grade = "2024")
        val plan = SandboxPlan(id = "p1", name = "主选", semesterCode = "2026-2027-2")

        val catalog = AuthoritativeSelectionCatalog(
            semesterCode = "2026-2027-2",
            roundName = "第一轮",
            updatedAt = 1000L,
            byCode = mapOf(
                "12080100" to AuthoritativeCourseModule("12080100", "K1", "嵌入式系统软件开发", "01", "主修课程", "专业必修"),
                "12080200" to AuthoritativeCourseModule("12080200", "K2", "编译原理", "01", "主修课程", "专业必修")
            )
        )

        val result = SandboxRuleEngine.categorizePlanCourses(
            bundle = bundle,
            targetSemesterCode = "2026-2027-2",
            studentProfile = profile,
            rules = SandboxRulesConfig.empty(),
            plan = plan,
            schoolCourses = emptyList(),
            authoritativeCatalog = catalog
        )

        assertTrue(result.isBackedBySelectionCatalog)
        val plannedCodes = result.plannedForTerm.map { it.course.code }.toSet()
        assertEquals(setOf("12080100", "12080200"), plannedCodes)
        assertTrue(result.deferredOrOther.any { it.course.code == "99990001" && it.ruleBadge == "本轮选课池未开" })

        // 无选课池时保持原全校课表退化逻辑
        val fallback = SandboxRuleEngine.categorizePlanCourses(
            bundle = bundle,
            targetSemesterCode = "2026-2027-2",
            studentProfile = profile,
            rules = SandboxRulesConfig.empty(),
            plan = plan,
            schoolCourses = emptyList(),
            authoritativeCatalog = null
        )
        assertFalse(fallback.isBackedBySelectionCatalog)
        assertTrue(fallback.plannedForTerm.any { it.course.code == "99990001" })
    }

    @Test
    fun `synthesizeClassesFromSchoolCourses produces read-only fallback classes without doJxbId`() {
        val lappItem = LappCourseItem(
            bjdm = "(2026-2027-2)-12080050-02",
            bjmc = "(2026-2027-2)-12080050-02",
            kcdm = "12080050",
            kcmc = "计算机图形学",
            xf = "2.5",
            lsmc = "李老师",
            lszc = "副教授",
            xy = "光电学院",
            zj = 3,
            jc = 6,
            jccd = 2,
            jsdd = "一教302",
            qsz = 1,
            jsz = 16,
            zc = "1-16周"
        )
        val merged = MergedSchoolCourse.fromLappItems(listOf(lappItem))
        val course = SelectionCourse("12080050", "KCH_50", "计算机图形学", 2.5, "40", "10", "通识课程", 0)

        val classes = SandboxRuleEngine.synthesizeClassesFromSchoolCourses(course, merged)
        assertEquals(1, classes.size)
        val tc = classes.first()
        assertEquals("", tc.doJxbId)
        assertEquals("02", tc.jxbbh)
        assertTrue(tc.scheduleTime.contains("周三6-7节"))
        assertEquals("全校课表补充", tc.teachingMode)

        val peItem2 = LappCourseItem(
            bjdm = "(2026-2027-2)-31101604-02",
            bjmc = "(2026-2027-2)-31101604-02",
            kcdm = "31101604",
            kcmc = "游泳4",
            xf = "1.0",
            lsmc = "张三",
            lsgh = "10086",
            lszc = "讲师",
            zj = 3,
            jc = 3,
            jccd = 2,
            qsz = 1,
            jsz = 16,
            zc = "1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,",
            jsdd = ""
        )
        val peItem1 = peItem2.copy(
            bjdm = "(2026-2027-2)-31101604-01",
            bjmc = "(2026-2027-2)-31101604-01",
            lsmc = "李四",
            zj = 1
        )
        val peMerged = MergedSchoolCourse.fromLappItems(listOf(peItem2, peItem1))
        val peCourse = SelectionCourse("31101604", "KCH_SWIM4", "游泳4", 1.0, "32", "05", "体育分项", 0)
        val peClasses = SandboxRuleEngine.synthesizeClassesFromSchoolCourses(peCourse, peMerged)
        assertEquals(listOf("01", "02"), peClasses.map { it.jxbbh })
        assertEquals("10086/李四/讲师", peClasses[0].teacherInfo)
        assertEquals("10086/张三/讲师", peClasses[1].teacherInfo)
        assertTrue(peClasses[0].scheduleTime.contains("{1-16周}"))
        assertFalse(peClasses[0].scheduleTime.contains("1,2,3"))
    }
}

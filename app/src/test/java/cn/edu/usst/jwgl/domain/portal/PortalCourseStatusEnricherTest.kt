package cn.edu.usst.jwgl.domain.portal

import cn.edu.usst.jwgl.data.model.ChaoXingActiveItem
import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.model.UnifiedActiveRollcall
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalCourseStatusEnricherTest {

    private fun makeTcUnifiedCourse(id: Long, cleanName: String) = UnifiedCourse(
        unifiedId = "tc_$id",
        platform = LearningPlatform.TRONCLASS,
        originalCourseId = id.toString(),
        name = cleanName,
        cleanName = cleanName,
        teacherName = "教师",
        rawTronClassCourse = TronClassCourse(id = id, name = cleanName)
    )

    private fun makeDualUnifiedCourse(tcId: Long, cxId: String, cleanName: String) = UnifiedCourse(
        unifiedId = "dual_${tcId}_$cxId",
        platform = LearningPlatform.DUAL,
        originalCourseId = tcId.toString(),
        originalClassId = "cls_$cxId",
        name = cleanName,
        cleanName = cleanName,
        teacherName = "教师",
        rawTronClassCourse = TronClassCourse(id = tcId, name = cleanName),
        rawChaoXingCourse = ChaoXingCourse(courseId = cxId, classId = "cls_$cxId", courseName = cleanName)
    )

    private fun makeTodo(
        id: String,
        platform: LearningPlatform,
        originalCourseId: String,
        cleanCourseName: String
    ) = UnifiedTodo(
        unifiedId = id,
        platform = platform,
        originalTodoId = id,
        courseId = "c_$originalCourseId",
        originalCourseId = originalCourseId,
        courseName = cleanCourseName,
        cleanCourseName = cleanCourseName,
        title = "作业$id",
        cleanTitle = "作业$id"
    )

    @Test
    fun normalizeCourseMatchKey_stripsParensSeparatorsAndLowercases() {
        assertEquals(
            "digitalimageprocessing",
            PortalCourseStatusEnricher.normalizeCourseMatchKey("  Digital-Image_Processing (A)·（2026） ")
        )
        assertEquals(
            "高等数学",
            PortalCourseStatusEnricher.normalizeCourseMatchKey("高等数学（实验）•- ")
        )
    }

    @Test
    fun attachTodoCounts_matchesByIdAndFallsBackByNameWhenIdInvalid() {
        val unchangedCourse = makeTcUnifiedCourse(99L, "无待办课程").copy(uncompletedTodoCount = 0)
        val dualCourse = makeDualUnifiedCourse(10L, "cx_10", "数据结构")
        val cxCourse = UnifiedCourse(
            unifiedId = "cx_20_cls",
            platform = LearningPlatform.CHAOXING,
            originalCourseId = "20",
            originalClassId = "cls",
            name = "概率论",
            cleanName = "概率论",
            teacherName = "教师",
            rawChaoXingCourse = ChaoXingCourse(courseId = "20", classId = "cls", courseName = "概率论")
        )

        val todos = listOf(
            makeTodo("t1", LearningPlatform.TRONCLASS, "10", "无关名称"),
            makeTodo("t2", LearningPlatform.CHAOXING, "cx_10", "无关名称"),
            makeTodo("t3", LearningPlatform.CHAOXING, "0", "数据结构(1班)"),
            makeTodo("t4", LearningPlatform.CHAOXING, "", "概率论与数理统计"),
            makeTodo("t5", LearningPlatform.TRONCLASS, "999", "概率论") // valid mismatched ID must NOT fallback by name
        )

        val enriched = PortalCourseStatusEnricher.attachTodoCounts(
            courses = listOf(unchangedCourse, dualCourse, cxCourse),
            activeTodos = todos
        )

        assertSame(unchangedCourse, enriched[0])
        assertEquals(3, enriched[1].uncompletedTodoCount)
        assertEquals(1, enriched[2].uncompletedTodoCount)
    }

    @Test
    fun resolveRollcallCourseIds_matchesByTcIdCxIdAndNormalizedNameFallback() {
        val tcById = makeTcUnifiedCourse(101L, "软件工程")
        val cxById = makeDualUnifiedCourse(202L, "cx_202", "计算机网络")
        val byName = makeTcUnifiedCourse(303L, "大学英语(A)")
        val untouched = makeTcUnifiedCourse(404L, "体育")

        val rollcalls = listOf(
            UnifiedActiveRollcall(
                unifiedId = "rc_tc",
                platform = LearningPlatform.TRONCLASS,
                courseName = "其他名称",
                typeDisplayName = "雷达",
                effectiveId = 1L,
                rawTronClassRollcall = TronClassRollcall(id = 1L, courseId = 101L)
            ),
            UnifiedActiveRollcall(
                unifiedId = "rc_cx",
                platform = LearningPlatform.CHAOXING,
                courseName = "其他名称",
                typeDisplayName = "二维码",
                effectiveId = 2L,
                rawChaoXingSign = ChaoXingCourse("cx_202", "cls", "其他") to ChaoXingActiveItem.createSynthetic(activeId = 2L, signTypeName = "二维码签到")
            ),
            UnifiedActiveRollcall(
                unifiedId = "rc_name",
                platform = LearningPlatform.TRONCLASS,
                courseName = "大学英语（进阶）",
                typeDisplayName = "口令",
                effectiveId = 3L,
                rawTronClassRollcall = TronClassRollcall(id = 3L, courseId = 0L)
            )
        )

        val matched = PortalCourseStatusEnricher.resolveRollcallCourseIds(
            courses = listOf(tcById, cxById, byName, untouched),
            unsignedRollcalls = rollcalls
        )
        assertEquals(setOf("tc_101", "dual_202_cx_202", "tc_303"), matched)
        assertTrue(PortalCourseStatusEnricher.resolveRollcallCourseIds(emptyList(), rollcalls).isEmpty())
        assertTrue(PortalCourseStatusEnricher.resolveRollcallCourseIds(listOf(tcById), emptyList()).isEmpty())
    }
}

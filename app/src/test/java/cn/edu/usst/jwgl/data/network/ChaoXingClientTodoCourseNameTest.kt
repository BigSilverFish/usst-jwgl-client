package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import org.junit.Assert.assertEquals
import org.junit.Test

class ChaoXingClientTodoCourseNameTest {

    private val courses = listOf(
        ChaoXingCourse(
            courseId = "245678901",
            classId = "98765432",
            courseName = "Web应用开发"
        ),
        ChaoXingCourse(
            courseId = "245678902",
            classId = "98765433",
            courseName = "Web应用开发"
        ),
        ChaoXingCourse(
            courseId = "245678999",
            classId = "98765999",
            courseName = "算法设计与分析"
        )
    )

    @Test
    fun `resolveTodoCourseName resolves full name by courseId and classId`() {
        val resolved = ChaoXingClient.resolveTodoCourseName(
            rawHtmlCourseName = "《Web应用开...》",
            courseId = "245678901",
            classId = "98765432",
            courses = courses
        )
        assertEquals("Web应用开发", resolved)
    }

    @Test
    fun `resolveTodoCourseName resolves full name by unique truncated prefix when courseId is missing`() {
        val resolved = ChaoXingClient.resolveTodoCourseName(
            rawHtmlCourseName = "《Web应用开…》",
            courseId = "0",
            classId = null,
            courses = courses
        )
        assertEquals("Web应用开发", resolved)
    }

    @Test
    fun `resolveTodoCourseName keeps ellipsis for unmatched truncated names and cleans normal names`() {
        assertEquals(
            "高等数学A…",
            ChaoXingClient.resolveTodoCourseName(
                rawHtmlCourseName = "《高等数学A...》",
                courseId = "0",
                classId = null,
                courses = courses
            )
        )
        assertEquals(
            "大学物理",
            ChaoXingClient.resolveTodoCourseName(
                rawHtmlCourseName = "《大学物理》",
                courseId = "0",
                classId = null,
                courses = courses
            )
        )
    }

    @Test
    fun `enrichTodoCourseNames backfills cached truncated ChaoXing todos without modifying TronClass todos`() {
        val cxTodo = UnifiedTodo(
            unifiedId = "cx_work_1",
            platform = LearningPlatform.CHAOXING,
            originalTodoId = "1",
            courseId = "cx_245678901_98765432",
            originalCourseId = "245678901",
            originalClassId = "98765432",
            courseName = "Web应用开",
            cleanCourseName = "Web应用开",
            title = "期末题目参考",
            cleanTitle = "期末题目参考",
            deadlineDate = null,
            deadlineMillis = null,
            type = "homework",
            typeDisplayName = "作业",
            isSubmitted = false,
            isLocked = false
        )
        val tcTodo = cxTodo.copy(
            unifiedId = "tc_hw_2",
            platform = LearningPlatform.TRONCLASS,
            courseName = "项目管理",
            cleanCourseName = "项目管理"
        )

        val enriched = ChaoXingClient.enrichTodoCourseNames(listOf(cxTodo, tcTodo), courses)
        assertEquals("Web应用开发", enriched[0].courseName)
        assertEquals("Web应用开发", enriched[0].cleanCourseName)
        assertEquals("项目管理", enriched[1].courseName)
    }
}

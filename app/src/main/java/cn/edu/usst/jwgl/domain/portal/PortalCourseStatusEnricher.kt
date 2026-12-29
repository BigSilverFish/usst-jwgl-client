package cn.edu.usst.jwgl.domain.portal

import cn.edu.usst.jwgl.data.model.UnifiedActiveRollcall
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.data.model.UnifiedTodo

object PortalCourseStatusEnricher {

    private val PARENS_REGEX = Regex("\\([^)]*\\)|（[^）]*）")
    private val SEPARATOR_REGEX = Regex("[\\s·•\\-_]")

    fun normalizeCourseMatchKey(raw: String): String {
        return raw.replace(PARENS_REGEX, "")
            .replace(SEPARATOR_REGEX, "")
            .lowercase()
            .trim()
    }

    /**
     * 为课程列表挂载各课程当前的未完成待办计数。
     * 优先按平台课程 ID 精确匹配；仅当待办无有效 courseId（空或 "0"）时才回退名称匹配。
     */
    fun attachTodoCounts(
        courses: List<UnifiedCourse>,
        activeTodos: List<UnifiedTodo>
    ): List<UnifiedCourse> {
        if (courses.isEmpty()) return courses
        return courses.map { course ->
            val courseKey = normalizeCourseMatchKey(course.cleanName)
            val tcId = course.rawTronClassCourse?.id?.toString()
            val cxId = course.rawChaoXingCourse?.courseId
            val todoCount = activeTodos.count { todo ->
                val todoCid = todo.originalCourseId.trim()
                val hasValidId = todoCid.isNotEmpty() && todoCid != "0"
                val idMatch = hasValidId && (
                    (todo.platform.isTronClass && tcId != null && tcId == todoCid) ||
                        (todo.platform.isChaoXing && cxId != null && cxId == todoCid)
                    )
                if (idMatch) {
                    true
                } else if (!hasValidId && courseKey.isNotEmpty()) {
                    val todoKey = normalizeCourseMatchKey(todo.cleanCourseName)
                    todoKey.isNotEmpty() && (
                        todoKey == courseKey || todoKey.contains(courseKey) || courseKey.contains(todoKey)
                        )
                } else {
                    false
                }
            }
            if (course.uncompletedTodoCount == todoCount) course else course.copy(uncompletedTodoCount = todoCount)
        }
    }

    /**
     * 从已筛出的“未签/待确认”活跃签到列表中，匹配出对应课程的 unifiedId 集合用于卡片高亮。
     */
    fun resolveRollcallCourseIds(
        courses: List<UnifiedCourse>,
        unsignedRollcalls: List<UnifiedActiveRollcall>
    ): Set<String> {
        if (courses.isEmpty() || unsignedRollcalls.isEmpty()) return emptySet()
        return courses.mapNotNull { course ->
            val tcId = course.rawTronClassCourse?.id
            val cxId = course.rawChaoXingCourse?.courseId
            val courseKey = normalizeCourseMatchKey(course.cleanName)
            val matched = unsignedRollcalls.any { active ->
                val rcTcCourseId = active.rawTronClassRollcall?.courseId
                val rcCxCourseId = active.rawChaoXingSign?.first?.courseId
                when {
                    active.platform.isTronClass && tcId != null && rcTcCourseId != null && rcTcCourseId > 0L && tcId == rcTcCourseId -> true
                    active.platform.isChaoXing && !cxId.isNullOrBlank() && !rcCxCourseId.isNullOrBlank() && cxId == rcCxCourseId -> true
                    courseKey.isNotEmpty() -> {
                        val rcKey = normalizeCourseMatchKey(active.courseName)
                        rcKey.isNotEmpty() && (rcKey == courseKey || rcKey.contains(courseKey) || courseKey.contains(rcKey))
                    }
                    else -> false
                }
            }
            if (matched) course.unifiedId else null
        }.toSet()
    }
}

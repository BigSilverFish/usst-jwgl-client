package cn.edu.usst.jwgl.domain.portal

import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassTodo
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import cn.edu.usst.jwgl.data.network.ChaoXingClient
import java.util.concurrent.TimeUnit

data class PortalCourseFusionPreferences(
    val tcCustomSemesters: Map<String, String> = emptyMap(),
    val cxCustomSemesters: Map<String, String> = emptyMap(),
    val manualBindings: Map<String, String> = emptyMap(),
    val unboundPairs: Set<String> = emptySet()
)

object PortalDataMerger {

    /**
     * 统一待办有效判据（支持注入 nowMs 进行确定性单测）：
     * 未锁定、未提交，且无截止时间或尚未到达截止时间。
     */
    fun isTodoActive(
        todo: UnifiedTodo,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (todo.isLocked || todo.isSubmitted) return false
        val ddl = todo.deadlineMillis ?: return true
        return ddl > nowMs
    }

    /**
     * 清洗超星待办（落盘缓存与合并前共用）：
     * 先按课程表补全截断课程名，再剔除逾期/锁定/已提交项，最后去重。
     * 注意：必须在去重前过滤失效项，避免旧的逾期条目通过签名覆盖新的有效条目。
     */
    fun sanitizeChaoXingTodos(
        cxTodos: List<UnifiedTodo>,
        cxCourses: List<ChaoXingCourse> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): List<UnifiedTodo> {
        if (cxTodos.isEmpty()) return emptyList()
        val enriched = ChaoXingClient.enrichTodoCourseNames(cxTodos, cxCourses)
        val active = enriched.filter { isTodoActive(it, nowMs) }
        return UnifiedTodo.deduplicateTodos(active)
    }

    /**
     * 合并单/双平台待办：
     * 统一完成过滤、课程名补全、去重与按 deadlineMillis 升序排列（无 DDL 排最后）。
     */
    fun mergeTodos(
        tcTodos: List<TronClassTodo>,
        cxTodos: List<UnifiedTodo> = emptyList(),
        cxCourses: List<ChaoXingCourse> = emptyList(),
        dualMode: Boolean,
        filterActiveTcTodos: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): List<UnifiedTodo> {
        val unifiedTc = tcTodos
            .map { UnifiedTodo.fromTronClass(it) }
            .let { list -> if (filterActiveTcTodos) list.filter { isTodoActive(it, nowMs) } else list }

        val merged = buildList(unifiedTc.size + if (dualMode) cxTodos.size else 0) {
            addAll(unifiedTc)
            if (dualMode && cxTodos.isNotEmpty()) {
                val enrichedCx = ChaoXingClient.enrichTodoCourseNames(cxTodos, cxCourses)
                addAll(enrichedCx.filter { isTodoActive(it, nowMs) })
            }
        }

        return UnifiedTodo.deduplicateTodos(merged)
            .sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }
    }

    /**
     * 合并单/双平台课程公告：按 unifiedId 去重并按 publishMillis 降序排列。
     */
    fun mergeBulletins(
        tcBulletins: List<TronClassBulletin>,
        cxNotices: List<UnifiedBulletin> = emptyList(),
        dualMode: Boolean
    ): List<UnifiedBulletin> {
        val combined = buildList(tcBulletins.size + if (dualMode) cxNotices.size else 0) {
            addAll(tcBulletins.map { UnifiedBulletin.fromTronClass(it) })
            if (dualMode && cxNotices.isNotEmpty()) {
                addAll(cxNotices)
            }
        }
        return combined
            .distinctBy { it.unifiedId }
            .sortedByDescending { it.publishMillis }
    }

    /**
     * 融合单/双平台课程列表（同时服务首页快照、离线缓存、课程长按修改学期/绑定后的即时刷新）。
     */
    fun mergeCourses(
        tcCourses: List<TronClassCourse>,
        cxCourses: List<ChaoXingCourse> = emptyList(),
        dualMode: Boolean,
        prefs: PortalCourseFusionPreferences = PortalCourseFusionPreferences()
    ): List<UnifiedCourse> {
        if (dualMode && cxCourses.isNotEmpty()) {
            val latestTcSem = tcCourses.mapNotNull { it.extractSemesterCode() }.maxOrNull()
            return UnifiedCourse.fuseCourses(
                tcCourses = tcCourses,
                cxCourses = cxCourses,
                fallbackSemesterCode = latestTcSem,
                customSemesterMap = prefs.cxCustomSemesters,
                tcCustomSemesterMap = prefs.tcCustomSemesters,
                manualBindings = prefs.manualBindings,
                unboundPairs = prefs.unboundPairs
            )
        }
        return tcCourses.map { course ->
            UnifiedCourse.fromTronClass(
                course = course,
                customSemesterCode = prefs.tcCustomSemesters[course.id.toString()]
            )
        }
    }

    /**
     * 选取首页/微件聚合公告时要拉取的目标畅课课程：
     * 优先取最新学期全部课程；若无学期代码，降级取前 [fallbackLimit] 门。
     */
    fun selectTargetCoursesForBulletins(
        tcCourses: List<TronClassCourse>,
        fallbackLimit: Int = 12
    ): List<TronClassCourse> {
        if (tcCourses.isEmpty()) return emptyList()
        val latestSemester = tcCourses.mapNotNull { it.extractSemesterCode() }
            .distinct()
            .sortedDescending()
            .firstOrNull()
        return if (latestSemester != null) {
            tcCourses.filter { it.extractSemesterCode() == latestSemester }
        } else {
            tcCourses.take(fallbackLimit)
        }
    }

    /**
     * 微件待办时间窗过滤：保留“未定截止时间”及未来 [withinDays] 天内的待办。
     */
    fun filterTodosWithinWindow(
        activeTodos: List<UnifiedTodo>,
        withinDays: Int = 7,
        nowMs: Long = System.currentTimeMillis()
    ): List<UnifiedTodo> {
        val maxMs = nowMs + TimeUnit.DAYS.toMillis(withinDays.toLong())
        return activeTodos.filter { todo ->
            val ddl = todo.deadlineMillis
            ddl == null || ddl in (nowMs + 1)..maxMs
        }
    }

    /**
     * 微件公告时间窗过滤：保留近 [withinDays] 天内公告及无法解析时间的条目（publishMillis <= 0）。
     */
    fun filterBulletinsWithinWindow(
        bulletins: List<UnifiedBulletin>,
        withinDays: Int = 7,
        nowMs: Long = System.currentTimeMillis()
    ): List<UnifiedBulletin> {
        val minMs = nowMs - TimeUnit.DAYS.toMillis(withinDays.toLong())
        return bulletins.filter { it.publishMillis <= 0L || it.publishMillis >= minMs }
    }
}

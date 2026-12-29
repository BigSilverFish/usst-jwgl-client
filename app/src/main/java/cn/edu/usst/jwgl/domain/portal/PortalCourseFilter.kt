package cn.edu.usst.jwgl.domain.portal

import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import kotlin.math.abs

data class PortalFilterCriteria(
    val isDualPlatformMode: Boolean,
    val platformFilter: LearningPlatform?,
    val selectedSemester: String?,
    val searchQuery: String
)

data class PortalFilteredSnapshot(
    val effectivePlatformFilter: LearningPlatform?,
    val activeAllTodos: List<UnifiedTodo>,
    val filteredTodos: List<UnifiedTodo>,
    val filteredBulletins: List<UnifiedBulletin>,
    val filteredCourses: List<UnifiedCourse>,
    val latestSemesterCode: String,
    val courseSectionTitle: String
)

data class SemesterChipItem(
    val code: String,
    val label: String,
    val isSelected: Boolean
)

data class SemesterChipsPlan(
    val effectiveSelectedSemester: String?,
    val latestSemester: String,
    val semesterCodes: List<String>,
    val hasOther: Boolean,
    val chips: List<SemesterChipItem>
)

object PortalCourseFilter {

    const val SEMESTER_ALL = "ALL"
    const val SEMESTER_OTHER = "OTHER"

    fun matchesPlatform(platform: LearningPlatform, filter: LearningPlatform?): Boolean = when (filter) {
        null -> true
        LearningPlatform.TRONCLASS -> platform.isTronClass
        LearningPlatform.CHAOXING -> platform.isChaoXing
        LearningPlatform.DUAL -> platform == LearningPlatform.DUAL
    }

    fun resolveSemesterChips(
        courses: List<UnifiedCourse>,
        currentSelectedSemester: String?
    ): SemesterChipsPlan {
        if (courses.isEmpty()) {
            return SemesterChipsPlan(
                effectiveSelectedSemester = currentSelectedSemester,
                latestSemester = "",
                semesterCodes = emptyList(),
                hasOther = false,
                chips = emptyList()
            )
        }

        val semesterCodes = courses.mapNotNull { it.semesterCode }
            .distinct()
            .sortedDescending()
        val latestSemester = semesterCodes.firstOrNull() ?: ""
        val otherCount = courses.count { it.semesterCode == null }

        val effectiveSelected = if (
            currentSelectedSemester == null ||
            (!semesterCodes.contains(currentSelectedSemester) &&
                currentSelectedSemester != SEMESTER_OTHER &&
                currentSelectedSemester != SEMESTER_ALL)
        ) {
            latestSemester
        } else {
            currentSelectedSemester
        }

        val chips = buildList {
            for (code in semesterCodes) {
                val label = if (code == latestSemester) "$code (本学期)" else code
                add(SemesterChipItem(code, label, code == effectiveSelected))
            }
            add(SemesterChipItem(SEMESTER_ALL, "全部学期", effectiveSelected == SEMESTER_ALL))
            if (otherCount > 0) {
                add(SemesterChipItem(SEMESTER_OTHER, "其他课程", effectiveSelected == SEMESTER_OTHER))
            }
        }

        return SemesterChipsPlan(
            effectiveSelectedSemester = effectiveSelected,
            latestSemester = latestSemester,
            semesterCodes = semesterCodes,
            hasOther = otherCount > 0,
            chips = chips
        )
    }

    fun apply(
        allTodos: List<UnifiedTodo>,
        allBulletins: List<UnifiedBulletin>,
        allCourses: List<UnifiedCourse>,
        criteria: PortalFilterCriteria,
        nowMs: Long = System.currentTimeMillis()
    ): PortalFilteredSnapshot {
        val effectiveFilter = if (criteria.isDualPlatformMode) {
            criteria.platformFilter
        } else {
            LearningPlatform.TRONCLASS
        }
        val rawQuery = criteria.searchQuery
        val query = rawQuery.trim().lowercase()
        val selectedSem = criteria.selectedSemester

        val activeAllTodos = allTodos.filter { PortalDataMerger.isTodoActive(it, nowMs) }
        val filteredTodos = activeAllTodos.filter { matchesPlatform(it.platform, effectiveFilter) }
        val filteredBulletins = allBulletins.filter { matchesPlatform(it.platform, effectiveFilter) }

        var courses = allCourses.filter { matchesPlatform(it.platform, effectiveFilter) }
        val latestSemester = allCourses.mapNotNull { it.semesterCode }
            .distinct()
            .sortedDescending()
            .firstOrNull() ?: ""

        if (effectiveFilter != LearningPlatform.CHAOXING) {
            courses = when (selectedSem) {
                null, "", SEMESTER_ALL -> courses
                SEMESTER_OTHER -> courses.filter { it.semesterCode == null }
                else -> courses.filter { it.semesterCode == selectedSem }
            }
        }

        if (query.isNotBlank()) {
            courses = courses.filter { c ->
                c.cleanName.lowercase().contains(query) ||
                    c.name.lowercase().contains(query) ||
                    c.teacherName.lowercase().contains(query) ||
                    (c.courseCode?.lowercase()?.contains(query) == true)
            }
        }

        val title = resolveCourseSectionTitle(
            rawQuery = rawQuery,
            effectiveFilter = effectiveFilter,
            selectedSemester = selectedSem,
            latestSemester = latestSemester
        )

        return PortalFilteredSnapshot(
            effectivePlatformFilter = effectiveFilter,
            activeAllTodos = activeAllTodos,
            filteredTodos = filteredTodos,
            filteredBulletins = filteredBulletins,
            filteredCourses = courses,
            latestSemesterCode = latestSemester,
            courseSectionTitle = title
        )
    }

    fun resolveCourseSectionTitle(
        rawQuery: String,
        effectiveFilter: LearningPlatform?,
        selectedSemester: String?,
        latestSemester: String
    ): String = when {
        rawQuery.trim().isNotBlank() -> "搜索结果 (\"$rawQuery\")"
        effectiveFilter == LearningPlatform.CHAOXING -> "超星学习通在修课程"
        selectedSemester == latestSemester -> "本学期在读课程"
        selectedSemester == SEMESTER_ALL -> "全部学期课程"
        selectedSemester == SEMESTER_OTHER -> "其他/拓展课程"
        else -> "在读课程 ($selectedSemester)"
    }

    /**
     * 点击顶部 Hero 排课卡片时，按名称匹配课程门户中的对应课程：
     * 优先精确匹配（多学期取最新），其次包含匹配（长度差最小优先，其次最新学期）。
     */
    fun findCourseMatchingScheduledName(
        courses: List<UnifiedCourse>,
        scheduledCourseName: String
    ): UnifiedCourse? {
        val targetKey = PortalCourseStatusEnricher.normalizeCourseMatchKey(scheduledCourseName)
        if (targetKey.isEmpty() || courses.isEmpty()) return null

        val exactMatch = courses
            .filter { PortalCourseStatusEnricher.normalizeCourseMatchKey(it.cleanName) == targetKey }
            .sortedByDescending { it.semesterCode.orEmpty() }
            .firstOrNull()
        if (exactMatch != null) return exactMatch

        return courses
            .mapNotNull { course ->
                val key = PortalCourseStatusEnricher.normalizeCourseMatchKey(course.cleanName)
                if (key.isNotEmpty() && (key.contains(targetKey) || targetKey.contains(key))) {
                    course to abs(key.length - targetKey.length)
                } else {
                    null
                }
            }
            .sortedWith(
                compareBy<Pair<UnifiedCourse, Int>> { it.second }
                    .thenByDescending { it.first.semesterCode.orEmpty() }
            )
            .firstOrNull()
            ?.first
    }
}

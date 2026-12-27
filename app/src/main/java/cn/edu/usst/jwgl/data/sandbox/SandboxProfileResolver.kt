package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntrySource
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.util.CoordinateUtils
import cn.edu.usst.jwgl.util.SemesterHelper

/**
 * 学生画像校准与预置课表构建器：
 * 1. 专业代码、自动目标学期、每学期学分上限、相对修读学期计算
 * 2. 权威校区推断与跨校区判定
 * 3. 个人课表 / 已选清单 -> 沙盘预置底图转换
 */
object SandboxProfileResolver {

    /**
     * 提取权威专业代码（如 "1208"）：
     * 优先从学籍专业名称括号内提取，其次依次回退到下学期/本学期课表 ZYH_ID 与选课上下文 major。
     */
    fun resolveStudentMajorCode(
        profile: StudentProfile?,
        targetTimetable: TimetableData? = null,
        currentTimetable: TimetableData? = null,
        liveSelectionContext: SelectionContext? = null
    ): String {
        return profile?.extractMajorCode()?.takeIf { it.isNotBlank() }
            ?: targetTimetable?.majorCode?.trim()?.takeIf { it.isNotBlank() }
            ?: currentTimetable?.majorCode?.trim()?.takeIf { it.isNotBlank() }
            ?: liveSelectionContext?.categories?.firstOrNull()?.major?.trim().orEmpty()
    }

    /**
     * 根据当前周次与配置表（前 current_semester_max_week 周选本学期，其后选下学期）自动决定目标学期。
     */
    fun resolveAutoTargetSemester(
        currentWeek: Int,
        currentSemester: Pair<String, String>,
        rules: SandboxRulesConfig
    ): Triple<String, String, Boolean> {
        val maxCurrentWeek = rules.targetSemester?.currentSemesterMaxWeek ?: 6
        return if (currentWeek <= maxCurrentWeek) {
            Triple(currentSemester.first, currentSemester.second, false)
        } else {
            val next = SemesterHelper.getNextSemester(currentSemester.first, currentSemester.second)
            Triple(next.first, next.second, true)
        }
    }

    /**
     * 基于精确专业代码/专业全称解析每学期学分上限：
     * 返回 null 表示该专业在规则中明确豁免（不提示学分上限警告）。
     */
    fun resolveCreditLimit(
        profile: StudentProfile?,
        majorCode: String,
        rules: SandboxRulesConfig
    ): Pair<Double?, String> {
        val limitCfg = rules.creditLimit ?: return null to ""
        val effCode = majorCode.trim().ifBlank { profile?.extractMajorCode().orEmpty() }
        val rawMajor = profile?.major?.trim().orEmpty()
        val cleanMajor = profile?.cleanMajorName().orEmpty()

        val matchedSpecial = limitCfg.specialMajorRules.orEmpty().firstOrNull { rule ->
            val codeHit = effCode.isNotBlank() &&
                rule.majorCodes.orEmpty().any { it.trim().equals(effCode, ignoreCase = true) }
            val nameHit = (rawMajor.isNotBlank() || cleanMajor.isNotBlank()) &&
                rule.majorNames.orEmpty().any { target ->
                    val t = target.trim()
                    t.isNotBlank() && (t.equals(rawMajor, ignoreCase = true) || t.equals(cleanMajor, ignoreCase = true))
                }
            codeHit || nameHit
        }
        if (matchedSpecial != null) {
            return matchedSpecial.maxCredits to matchedSpecial.note.orEmpty()
        }
        return limitCfg.defaultMaxCredits to ""
    }

    private enum class CampusGroup {
        JUNGONG_GENERAL,
        JUNGONG_516,
        JUNGONG_1100,
        FUXING,
        YINGKOU,
        UNKNOWN
    }

    private fun toCampusGroup(raw: String?): CampusGroup {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.contains("待定") || text.contains("不限")) return CampusGroup.UNKNOWN
        return when {
            text.contains("复兴") -> CampusGroup.FUXING
            text.contains("营口") -> CampusGroup.YINGKOU
            text.contains("1100") -> CampusGroup.JUNGONG_1100
            text.contains("516") || text.contains("本部") -> CampusGroup.JUNGONG_516
            text.contains("军工") -> CampusGroup.JUNGONG_GENERAL
            else -> CampusGroup.UNKNOWN
        }
    }

    /**
     * 根据入学年级与目标学期代码计算学生当前处于第几学期 (1..8+)
     * 例如 grade="2024", targetSemesterCode="2026-2027-2" -> 6 (大三下)
     */
    fun computeStudyTermOrder(gradeStr: String?, targetSemesterCode: String): Int {
        val entryYear = Regex("""(\d{4})""").find(gradeStr.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            ?: return 0
        val semParts = targetSemesterCode.split("-")
        val startYear = semParts.getOrNull(0)?.toIntOrNull() ?: return 0
        val termNum = semParts.getOrNull(2)?.toIntOrNull() ?: 1
        return ((startYear - entryYear) * 2 + termNum).coerceIn(1, 12)
    }

    private fun inferSubCampusFromTimetableCourses(tb: TimetableData?): String {
        if (tb == null || tb.courses.isEmpty()) return ""
        val courseCampuses = tb.courses.mapNotNull { c ->
            val rawRoom = c.classroom.trim()
            val mapped = if (rawRoom.isNotEmpty()) {
                CoordinateUtils.findMatchingBuilding(rawRoom)?.campus
            } else null
            when {
                !mapped.isNullOrBlank() && mapped.contains("本部") -> "军工路516号(本部)"
                !mapped.isNullOrBlank() -> mapped
                c.campusName.isNotBlank() && c.campusName.contains("本部") -> "军工路516号(本部)"
                c.campusName.isNotBlank() && toCampusGroup(c.campusName) != CampusGroup.JUNGONG_GENERAL -> c.campusName.trim()
                else -> null
            }
        }
        if (courseCampuses.isEmpty()) return ""
        return courseCampuses.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
    }

    /**
     * 权威校区推断：优先从下学期/本学期上课教室定位精确子校区（区分军工路 516 本部与 1100 号），其次使用课表 xqmc
     */
    fun resolveStudentCampus(
        nextTimetable: TimetableData?,
        currentTimetable: TimetableData?
    ): String {
        val nextSub = inferSubCampusFromTimetableCourses(nextTimetable)
        if (nextSub.isNotBlank()) return nextSub

        val nextRaw = nextTimetable?.campusName?.trim().orEmpty()
        if (nextRaw.isNotBlank() && toCampusGroup(nextRaw) != CampusGroup.JUNGONG_GENERAL) {
            return nextRaw
        }

        val curSub = inferSubCampusFromTimetableCourses(currentTimetable)
        if (curSub.isNotBlank() && (nextRaw.isBlank() || isSameCampusArea(nextRaw, curSub))) {
            return curSub
        }

        return nextRaw.ifBlank { currentTimetable?.campusName?.trim().orEmpty() }
    }

    fun inferCourseCampus(course: MergedSchoolCourse): String {
        val inferred = course.slots.mapNotNull { slot ->
            val room = slot.jsdd.trim()
            if (room.isEmpty()) null else CoordinateUtils.findMatchingBuilding(room)?.campus
        }
        if (inferred.isEmpty()) return ""
        val first = inferred.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
        return when {
            first.contains("本部") -> "军工路516号(本部)"
            else -> first
        }
    }

    fun isSameCampusArea(studentCampus: String, courseCampus: String): Boolean {
        val stuGroup = toCampusGroup(studentCampus)
        val crsGroup = toCampusGroup(courseCampus)
        if (stuGroup == CampusGroup.UNKNOWN || crsGroup == CampusGroup.UNKNOWN) return true
        if (stuGroup == crsGroup) return true
        val stuIsJungong = stuGroup in setOf(CampusGroup.JUNGONG_GENERAL, CampusGroup.JUNGONG_516, CampusGroup.JUNGONG_1100)
        val crsIsJungong = crsGroup in setOf(CampusGroup.JUNGONG_GENERAL, CampusGroup.JUNGONG_516, CampusGroup.JUNGONG_1100)
        if (!stuIsJungong || !crsIsJungong) return false
        // 当学生仅确定大区为“军工路校区”时，兼容 516 与 1100；若用户显式选了 516 或 1100，则提示子校区差异
        return stuGroup == CampusGroup.JUNGONG_GENERAL || crsGroup == CampusGroup.JUNGONG_GENERAL
    }

    /**
     * 将下学期个人预置课表聚合为逻辑教学班条目（多节多天合并为一个 SandboxEntry）
     */
    fun groupPresetTimetableEntries(timetable: TimetableData?): List<SandboxEntry> {
        if (timetable == null || timetable.courses.isEmpty()) return emptyList()
        val grouped = timetable.courses.groupBy { c ->
            c.jxbId.ifBlank { c.classCode.ifBlank { "${c.courseCode}_${c.name}_${c.teacher}" } }
        }
        return grouped.values.map { slotCourses ->
            val first = slotCourses.first()
            val slots = slotCourses.map { c ->
                val minW = if (c.weeks.isNotEmpty()) c.weeks.minOrNull() ?: 0 else 0
                val maxW = if (c.weeks.isNotEmpty()) c.weeks.maxOrNull() ?: 0 else 0
                SandboxSlot(
                    zj = c.dayOfWeek,
                    jc = c.startSection,
                    jccd = c.step,
                    jsdd = c.classroom,
                    qsz = minW,
                    jsz = maxW,
                    zc = c.weeks.joinToString(","),
                    weekList = c.weeks
                )
            }.sortedWith(compareBy({ it.zj }, { it.jc }))
            val scheduleText = slots.joinToString("; ") {
                "${it.formattedDayOfWeek}${it.formattedSections}{${it.formattedWeeks}}"
            }
            SandboxEntry(
                kcmc = first.name,
                kcdm = first.courseCode,
                bjdm = first.classCode,
                kclx = first.courseType,
                xf = first.credit,
                lsmc = first.teacher,
                xy = "",
                slots = slots,
                scheduleTimeText = scheduleText,
                location = slots.firstOrNull { it.jsdd.isNotBlank() }?.jsdd ?: "",
                campusName = first.campusName.ifBlank { timetable.campusName },
                jxbId = first.jxbId,
                kchId = first.kchId.ifBlank { first.courseCode },
                categoryId = first.kklxdm,
                source = EntrySource.PRESET_TIMETABLE,
                actionType = EntryActionType.PRESET_KEEP,
                status = EntryStatus.PENDING
            )
        }
    }

    /**
     * 从沙盘条目（含教室位置与校区标签）统计出现频次最高的权威校区。
     */
    fun inferCampusFromEntries(entries: List<SandboxEntry>): String {
        if (entries.isEmpty()) return ""
        val candidates = mutableListOf<String>()
        for (entry in entries) {
            var resolved = false
            for (slot in entry.slots) {
                val room = slot.jsdd.trim()
                if (room.isNotEmpty()) {
                    val mapped = CoordinateUtils.findMatchingBuilding(room)?.campus?.trim().orEmpty()
                    if (mapped.isNotEmpty()) {
                        candidates.add(if (mapped.contains("本部")) "军工路516号(本部)" else mapped)
                        resolved = true
                    }
                }
            }
            if (!resolved) {
                val cn = entry.campusName.trim()
                if (cn.isNotEmpty() && !cn.contains("待定") && !cn.contains("不限")) {
                    candidates.add(if (cn.contains("本部")) "军工路516号(本部)" else cn)
                }
            }
        }
        return candidates.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
    }

    /**
     * 当下学期个人课表接口(xskbcx)暂未发布预置课表时，将选课系统(N253512)已选/预置清单兜底转换为预置底图，
     * 并尽量通过全校课表(Lapp)补齐缺失节次、学院、课程性质与校区。
     */
    fun buildPresetEntriesFromSelectedCourses(
        selectedCourses: List<SelectedCourseItem>,
        schoolCourses: List<MergedSchoolCourse>,
        fallbackCampus: String = ""
    ): List<SandboxEntry> {
        if (selectedCourses.isEmpty()) return emptyList()
        val brRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
        val seenKeys = HashSet<String>()
        val result = mutableListOf<SandboxEntry>()

        for (item in selectedCourses) {
            val dedupKey = item.jxbId.ifBlank {
                item.className.ifBlank { "${item.courseId}_${item.courseName}" }
            }
            if (!seenKeys.add(dedupKey)) continue

            val teacherClean = item.teacherInfo.split("/")
                .let { parts -> if (parts.size >= 2) parts[1].trim() else item.teacherInfo.trim() }
                .ifBlank { item.teacherInfo.trim() }

            val matchedSchool = when {
                item.className.isNotBlank() -> schoolCourses.firstOrNull {
                    it.bjdm.equals(item.className, ignoreCase = true)
                }
                else -> null
            } ?: if (item.courseId.isNotBlank()) {
                val sameCourse = schoolCourses.filter { it.kcdm == item.courseId }
                when {
                    sameCourse.size == 1 -> sameCourse.first()
                    teacherClean.isNotBlank() -> sameCourse.firstOrNull { sc ->
                        sc.lsmc.contains(teacherClean, ignoreCase = true) ||
                            teacherClean.contains(sc.lsmc, ignoreCase = true)
                    }
                    else -> null
                }
            } else null

            val parsedFromApi = SandboxSlot.parseFromSelectionSchedule(item.scheduleTime, item.location)
            val schoolSlots = matchedSchool?.slots?.map { slot ->
                SandboxSlot(
                    zj = slot.zj,
                    jc = slot.jc,
                    jccd = slot.jccd,
                    jsdd = slot.jsdd,
                    qsz = slot.qsz,
                    jsz = slot.jsz,
                    zc = slot.zc,
                    weekList = slot.weekList
                )
            }.orEmpty()
            val schoolIsShort = matchedSchool != null && SandboxConflictEngine.isShortSemesterSchoolCourse(matchedSchool)
            val textIsShort = SandboxConflictEngine.isShortSemesterText(item.className) ||
                SandboxConflictEngine.isShortSemesterText(item.scheduleTime)
            val baseSlots = when {
                schoolIsShort && schoolSlots.isNotEmpty() -> schoolSlots
                parsedFromApi.isNotEmpty() -> parsedFromApi.map { apiSlot ->
                    if (apiSlot.effectiveWeeks().isNotEmpty() || schoolSlots.isEmpty()) {
                        apiSlot
                    } else {
                        val matchingSchoolSlot = schoolSlots.firstOrNull {
                            it.zj == apiSlot.zj && it.jc == apiSlot.jc
                        } ?: schoolSlots.firstOrNull { it.effectiveWeeks().isNotEmpty() }
                        if (matchingSchoolSlot != null) {
                            apiSlot.copy(
                                qsz = matchingSchoolSlot.qsz,
                                jsz = matchingSchoolSlot.jsz,
                                zc = matchingSchoolSlot.zc,
                                weekList = matchingSchoolSlot.weekList
                            )
                        } else {
                            apiSlot
                        }
                    }
                }
                else -> schoolSlots
            }
            val resolvedSlots = if (textIsShort && !schoolIsShort) {
                baseSlots.map { slot ->
                    val curWeeks = slot.effectiveWeeks()
                    when {
                        curWeeks.isEmpty() -> slot.copy(qsz = 19, jsz = 20, zc = "短学期", weekList = listOf(19, 20))
                        curWeeks.all { it >= 17 } -> slot
                        else -> {
                            val mapped = curWeeks.map { if (it in 1..6) 18 + it else 19 }.distinct().sorted()
                            val finalWeeks = if (mapped.size <= 6) mapped else listOf(19, 20)
                            slot.copy(
                                qsz = finalWeeks.first(),
                                jsz = finalWeeks.last(),
                                zc = "短学期",
                                weekList = finalWeeks
                            )
                        }
                    }
                }
            } else {
                baseSlots
            }

            val normalizedLocation = brRegex.replace(item.location, "; ").trim()
                .ifBlank { resolvedSlots.firstOrNull { it.jsdd.isNotBlank() }?.jsdd.orEmpty() }
            val normalizedTime = brRegex.replace(item.scheduleTime, "; ").trim()
                .ifBlank {
                    resolvedSlots.joinToString("; ") {
                        "${it.formattedDayOfWeek}${it.formattedSections}{${it.formattedWeeks}}"
                    }
                }

            val locCampus = normalizedLocation
                .split(Regex("[;；\n]+"))
                .map { it.trim() }
                .firstNotNullOfOrNull { room ->
                    if (room.isEmpty()) null else CoordinateUtils.findMatchingBuilding(room)?.campus?.trim()
                }?.let { if (it.contains("本部")) "军工路516号(本部)" else it }.orEmpty()

            val schoolCampus = matchedSchool?.let { inferCourseCampus(it) }.orEmpty()
            val resolvedCampus = schoolCampus
                .ifBlank { locCampus }
                .ifBlank { fallbackCampus }

            result.add(
                SandboxEntry(
                    kcmc = item.courseName.ifBlank { matchedSchool?.kcmc.orEmpty() },
                    kcdm = item.courseId.ifBlank { matchedSchool?.kcdm.orEmpty() },
                    bjdm = item.className.ifBlank { matchedSchool?.bjdm.orEmpty() },
                    kclx = matchedSchool?.kclx.orEmpty(),
                    xf = if (item.credit > 0.0) item.credit else (matchedSchool?.xf?.toDoubleOrNull() ?: 0.0),
                    lsmc = teacherClean.ifBlank { matchedSchool?.lsmc.orEmpty() },
                    xy = matchedSchool?.xy.orEmpty(),
                    slots = resolvedSlots,
                    scheduleTimeText = normalizedTime,
                    location = normalizedLocation,
                    campusName = resolvedCampus,
                    jxbId = item.jxbId,
                    kchId = item.courseUniqueId.ifBlank { item.courseId },
                    source = EntrySource.PRESET_TIMETABLE,
                    actionType = EntryActionType.PRESET_KEEP,
                    status = EntryStatus.PENDING
                )
            )
        }
        return result
    }
}

package cn.edu.usst.jwgl.data.sandbox

import android.content.Context
import android.util.Log
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.academic.AcademicInProgressSupplementer
import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.local.SandboxPlanManager
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.AuthoritativeCourseModule
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CandidatePlanRelation
import cn.edu.usst.jwgl.data.model.CategorizedPlanCourses
import cn.edu.usst.jwgl.data.model.CourseItem
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntrySource
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.MergedGeneralModuleAlias
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.model.PlanCourseViewItem
import cn.edu.usst.jwgl.data.model.SandboxAuditReport
import cn.edu.usst.jwgl.data.model.SandboxAuditWarning
import cn.edu.usst.jwgl.data.model.SandboxConflictInfo
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.SchoolCourseClassification
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.SpecialInProgressCourseMapping
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.SubmitSectionPreview
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.model.WarningLevel
import cn.edu.usst.jwgl.data.network.CourseCatalogService
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.util.CoordinateUtils
import cn.edu.usst.jwgl.util.SemesterHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 选课沙盘核心规则与冲突评估引擎：
 * 1. 学生画像校准（校区、英语分级、相对修读学期）
 * 2. 培养方案全树并发提取与 P0->P3 四层裁决推荐
 * 3. 时间冲突检测、预置课模拟换班联动、软警告审计
 * 4. 全校课表 <-> 选课接口教学班多维度评分匹配
 */
object SandboxRuleEngine {

    private const val TAG = "SandboxRuleEngine"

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
            val schoolIsShort = matchedSchool != null && isShortSemesterSchoolCourse(matchedSchool)
            val textIsShort = isShortSemesterText(item.className) || isShortSemesterText(item.scheduleTime)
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

    private val SHORT_SEMESTER_TEXT_REGEX = Regex("""\(\d{4}-\d{4}-3\)|短学期|夏季学期|短\d*周""")

    fun isShortSemesterText(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        return t.isNotEmpty() && SHORT_SEMESTER_TEXT_REGEX.containsMatchIn(t)
    }

    fun isShortSemesterSlot(slot: SandboxSlot): Boolean {
        if (slot.zc.contains("短") || slot.zc.contains("夏季")) return true
        val weeks = slot.effectiveWeeks()
        return weeks.isNotEmpty() && weeks.all { it >= 17 }
    }

    fun isShortSemesterEntry(entry: SandboxEntry): Boolean {
        if (isShortSemesterText(entry.bjdm) || isShortSemesterText(entry.scheduleTimeText)) return true
        if (entry.slots.isEmpty()) return false
        return entry.slots.all { isShortSemesterSlot(it) }
    }

    fun isShortSemesterSchoolCourse(course: MergedSchoolCourse): Boolean {
        if (course.xq.trim() == "3" ||
            isShortSemesterText(course.bjdm) ||
            isShortSemesterText(course.bjmc)
        ) {
            return true
        }
        val nonEmptyWeeks = course.slots.map { it.weekList }.filter { it.isNotEmpty() }
        return nonEmptyWeeks.isNotEmpty() && nonEmptyWeeks.all { wks -> wks.all { it >= 17 } }
    }

    /**
     * 冲突检测：检测候选时段是否与沙盘中已有条目时间冲突
     * 若碰撞对象处于 REPLACED_OUT（已拟换出），标记为 isConditionalRelease=true（仅做依赖提示，不阻塞添加）
     */
    fun findSandboxConflicts(
        candidateSlots: List<SandboxSlot>,
        excludeEntryIds: Set<String> = emptySet(),
        planEntries: List<SandboxEntry>,
        candidateIsShortSemester: Boolean = false
    ): List<SandboxConflictInfo> {
        if (candidateSlots.isEmpty() || planEntries.isEmpty()) return emptyList()
        val conflicts = mutableListOf<SandboxConflictInfo>()

        for (candSlot in candidateSlots) {
            val candStart = candSlot.jc
            val candEnd = candSlot.endSection
            val candWeeks = candSlot.effectiveWeeks().toSet()
            if (candWeeks.isEmpty()) continue
            val candShort = candidateIsShortSemester || isShortSemesterSlot(candSlot)

            for (entry in planEntries) {
                if (entry.id in excludeEntryIds || entry.status == EntryStatus.DROPPED) continue
                val isConditional = entry.status == EntryStatus.REPLACED_OUT
                val entryShort = isShortSemesterEntry(entry)

                for (existSlot in entry.slots) {
                    val existShort = entryShort || isShortSemesterSlot(existSlot)
                    if (candShort != existShort) continue
                    if (existSlot.zj != candSlot.zj) continue
                    val existStart = existSlot.jc
                    val existEnd = existSlot.endSection
                    val overlapStart = maxOf(candStart, existStart)
                    val overlapEnd = minOf(candEnd, existEnd)
                    if (overlapStart > overlapEnd) continue

                    val commonWeeks = (candWeeks intersect existSlot.effectiveWeeks().toSet()).sorted()
                    if (commonWeeks.isNotEmpty()) {
                        conflicts.add(
                            SandboxConflictInfo(
                                conflictEntryId = entry.id,
                                conflictCourseName = entry.kcmc,
                                dayOfWeek = candSlot.zj,
                                startSection = overlapStart,
                                endSection = overlapEnd,
                                overlapWeeks = commonWeeks,
                                isConditionalRelease = isConditional
                            )
                        )
                    }
                }
            }
        }

        return conflicts.distinctBy {
            "${it.conflictEntryId}_${it.dayOfWeek}_${it.startSection}_${it.endSection}_${it.isConditionalRelease}"
        }
    }

    /**
     * 按配置规则判断是否为单开重修班
     */
    fun isRetakeClass(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean {
        val catCfg = rules.categoryRules ?: return false
        val classText = "${course.bjmc} ${course.bjdm} ${course.kclx}"
        if (catCfg.retakeClassKeywords.orEmpty().any { kw -> kw.isNotBlank() && classText.contains(kw, ignoreCase = true) }) {
            return true
        }
        return catCfg.retakeCourseNameKeywords.orEmpty().any { kw ->
            kw.isNotBlank() && course.kcmc.contains(kw, ignoreCase = true)
        }
    }

    /**
     * 按配置规则判断课程是否属于体育课程
     */
    fun isPhysicalEducationCourse(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean {
        val catCfg = rules.categoryRules ?: return false
        val codeHit = catCfg.peCodePrefixes.orEmpty().any { it.isNotBlank() && course.kcdm.startsWith(it) }
        val xyHit = catCfg.peCollegeKeywords.orEmpty().any { it.isNotBlank() && course.xy.contains(it, ignoreCase = true) }
        val nameHit = catCfg.peNameKeywords.orEmpty().any { it.isNotBlank() && course.kcmc.contains(it, ignoreCase = true) }
        return codeHit || xyHit || nameHit
    }

    /**
     * 判断某课程是否为“未标注地点/性别”的体育课候选（适合采用意向占位）
     */
    fun isAmbiguousPhysicalEdCourse(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean {
        if (!isPhysicalEducationCourse(course, rules)) return false
        val hasExplicitGender = Regex("""[（(\[【][男女][)）\]】]|限[男女]""").containsMatchIn("${course.kcmc} ${course.bjmc}")
        val hasLocation = course.slots.any { it.jsdd.isNotBlank() }
        return !hasExplicitGender || !hasLocation
    }

    /**
     * 用于 O(1) 分类筛选的个人培养方案快速索引
     */
    data class AcademicPlanClassificationIndex(
        val byCode: Map<String, AcademicCourse>,
        val byName: Map<String, AcademicCourse>,
        val failedCodes: Set<String>,
        val takenCodes: Set<String> = emptySet(),
        val takenNames: Set<String> = emptySet()
    )

    fun buildPlanClassificationIndex(academicCourses: List<AcademicCourse>): AcademicPlanClassificationIndex {
        val byCode = HashMap<String, AcademicCourse>(academicCourses.size * 2)
        val byName = HashMap<String, AcademicCourse>(academicCourses.size * 2)
        val failed = HashSet<String>()
        val takenCodes = HashSet<String>()
        val takenNames = HashSet<String>()
        for (ac in academicCourses) {
            val code = ac.code.trim()
            val cleanName = ac.name.trim()
            val isTaken = ac.isPassed || ac.isInProgress || ac.isSubstituted
            if (code.isNotBlank()) {
                byCode.putIfAbsent(code, ac)
                if (ac.isFailed) failed.add(code)
                if (isTaken) takenCodes.add(code)
            }
            if (cleanName.isNotBlank()) {
                byName.putIfAbsent(cleanName, ac)
                if (isTaken) takenNames.add(cleanName)
            }
        }
        return AcademicPlanClassificationIndex(
            byCode = byCode,
            byName = byName,
            failedCodes = failed,
            takenCodes = takenCodes,
            takenNames = takenNames
        )
    }

    fun isAlreadyTakenOrInProgress(
        course: MergedSchoolCourse,
        planIndex: AcademicPlanClassificationIndex
    ): Boolean {
        val code = course.kcdm.trim()
        if (code.isNotEmpty() && code in planIndex.takenCodes) return true
        val name = course.kcmc.trim()
        if (name.isNotEmpty() && name in planIndex.takenNames) return true
        return false
    }

    /**
     * 四分类展示门控（阈值与关键词全部由配置规则驱动）：
     * - 体育课程：仅大一、大二（studyTerm 1..peVisibleMaxStudyTerm，或年级未知时保留，或存在体育挂科需重修，或权威选课池开放体育）展示
     * - 单开重修班：仅当全校课表存在命中 retake 关键词的教学班，或权威选课池存在重修课/重修 Tab 时展示
     */
    fun getVisibleSearchCategories(
        studyTerm: Int,
        allSchoolCourses: List<MergedSchoolCourse>,
        academicCourses: List<AcademicCourse>,
        rules: SandboxRulesConfig,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    ): List<SandboxCourseCategory> {
        val list = mutableListOf(
            SandboxCourseCategory.ALL,
            SandboxCourseCategory.MAJOR_FOUNDATION,
            SandboxCourseCategory.GENERAL_EDUCATION
        )
        val catCfg = rules.categoryRules
        val maxPeTerm = catCfg?.peVisibleMaxStudyTerm ?: 4
        val pePrefixes = catCfg?.peCodePrefixes.orEmpty()
        val peNames = catCfg?.peNameKeywords.orEmpty()
        val hasFailedPe = academicCourses.any { ac ->
            ac.isFailed && (
                peNames.any { kw -> kw.isNotBlank() && ac.name.contains(kw, ignoreCase = true) } ||
                    pePrefixes.any { pf -> pf.isNotBlank() && ac.code.startsWith(pf) }
                )
        }
        val hasAuthPe = authoritativeCatalog?.byCode?.values?.any { it.tabName.contains("体育") } == true
        if (studyTerm <= 0 || studyTerm in 1..maxPeTerm || hasFailedPe || hasAuthPe) {
            list.add(SandboxCourseCategory.PHYSICAL_EDUCATION)
        }
        val hasAuthRetake = authoritativeCatalog?.byCode?.values?.any {
            it.isRetake || it.tabName.contains("重修")
        } == true
        if (hasAuthRetake || allSchoolCourses.any { isRetakeClass(it, rules) }) {
            list.add(SandboxCourseCategory.RETAKE_STANDALONE)
        }
        return list
    }

    private fun isMajorCategoryText(text: String, rules: SandboxRulesConfig): Boolean {
        val kws = rules.categoryRules?.majorPlanKeywords.orEmpty()
        return kws.any { kw -> kw.isNotBlank() && text.contains(kw, ignoreCase = true) }
    }

    private fun isGeneralPlanText(text: String, rules: SandboxRulesConfig): Boolean {
        if (isMajorCategoryText(text, rules)) return false
        val kws = rules.categoryRules?.generalPlanKeywords.orEmpty()
        return kws.any { kw -> kw.isNotBlank() && text.contains(kw, ignoreCase = true) }
    }

    private fun isSafePublicGeneralCourse(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean {
        val catCfg = rules.categoryRules ?: return false
        if (catCfg.generalCodePrefixes.orEmpty().any { it.isNotBlank() && course.kcdm.startsWith(it) }) return true
        if (course.kclx.contains("通识") || course.kclx.contains("公选")) return true
        if (CourseCatalogService.getAffiliation(course.kcdm, course.kcmc).isNotBlank()) return true

        val xy = course.xy
        if (catCfg.generalCollegeKeywords.orEmpty().any { it.isNotBlank() && xy.contains(it, ignoreCase = true) }) {
            return true
        }
        val name = course.kcmc
        return catCfg.generalNameKeywords.orEmpty().any { it.isNotBlank() && name.contains(it, ignoreCase = true) }
    }

    private fun matchesStudentCollege(courseCollege: String, studentCollege: String?): Boolean {
        val a = courseCollege.replace("学院", "").trim()
        val b = studentCollege.orEmpty().replace("学院", "").trim()
        if (a.isBlank() || b.isBlank()) return false
        return a.contains(b, ignoreCase = true) || b.contains(a, ignoreCase = true)
    }

    /**
     * 从预览期/实时选课多分类拉取结果聚合当前学号权威模块索引（仅课程级摘要）
     */
    fun buildAuthoritativeCatalog(
        semesterCode: String,
        roundName: String,
        tabCourses: Map<SelectionCategoryTab, List<SelectionCourse>>,
        nowMs: Long = System.currentTimeMillis()
    ): AuthoritativeSelectionCatalog {
        val byCode = LinkedHashMap<String, AuthoritativeCourseModule>()
        val byName = LinkedHashMap<String, AuthoritativeCourseModule>()
        for ((tab, courses) in tabCourses) {
            for (c in courses) {
                val mod = AuthoritativeCourseModule(
                    kcdm = c.courseId.trim(),
                    kchId = c.courseUniqueId.trim(),
                    kcmc = c.courseName.trim(),
                    tabId = tab.id,
                    tabName = tab.name,
                    subModule = c.courseTypeName.trim(),
                    isRetake = c.isRetake,
                    credit = c.credit
                )
                if (mod.kcdm.isNotEmpty()) {
                    val prev = byCode[mod.kcdm]
                    if (prev == null || (prev.isRetake && !mod.isRetake)) {
                        byCode[mod.kcdm] = mod
                    }
                }
                if (mod.kcmc.isNotEmpty()) {
                    val prev = byName[mod.kcmc]
                    if (prev == null || (prev.isRetake && !mod.isRetake)) {
                        byName[mod.kcmc] = mod
                    }
                }
            }
        }
        return AuthoritativeSelectionCatalog(
            semesterCode = semesterCode,
            roundName = roundName,
            updatedAt = nowMs,
            byCode = byCode,
            byName = byName
        )
    }

    fun mergeTabIntoAuthoritativeCatalog(
        existing: AuthoritativeSelectionCatalog?,
        semesterCode: String,
        roundName: String,
        tab: SelectionCategoryTab,
        courses: List<SelectionCourse>,
        nowMs: Long = System.currentTimeMillis()
    ): AuthoritativeSelectionCatalog {
        val single = buildAuthoritativeCatalog(semesterCode, roundName, mapOf(tab to courses), nowMs)
        if (existing == null || existing.semesterCode != semesterCode) {
            return single
        }
        val mergedCode = LinkedHashMap(existing.byCode)
        val mergedName = LinkedHashMap(existing.byName)
        single.byCode.forEach { (k, v) ->
            val prev = mergedCode[k]
            if (prev == null || !v.isRetake || prev.tabId == v.tabId) {
                mergedCode[k] = v
            }
        }
        single.byName.forEach { (k, v) ->
            val prev = mergedName[k]
            if (prev == null || !v.isRetake || prev.tabId == v.tabId) {
                mergedName[k] = v
            }
        }
        return AuthoritativeSelectionCatalog(
            semesterCode = semesterCode,
            roundName = roundName.ifBlank { existing.roundName },
            updatedAt = nowMs,
            byCode = mergedCode,
            byName = mergedName
        )
    }

    /**
     * 对比正式选课四分类进行判定：
     * 0. 若已拉取到预览/正式选课权威模块索引，优先以教务系统真实归属为准（单开重修班班级仍优先归入 RETAKE_STANDALONE）
     * 1. 单开重修班（班级编号含“单开重修班”或“单开重修”）
     * 2. 体育课程（优先于通识-军体类，防止重复）
     * 3. 通识课程（培养方案归属 + 已缓存通识库 + 公共课号段/特征）
     * 4. 专业基础课（培养方案学科/专业树归属 + 同学院课程兜底）
     */
    fun classifySchoolCourse(
        course: MergedSchoolCourse,
        studentProfile: StudentProfile?,
        planIndex: AcademicPlanClassificationIndex,
        rules: SandboxRulesConfig,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    ): SchoolCourseClassification {
        val code = course.kcdm.trim()
        val name = course.kcmc.trim()
        val isFailed = code.isNotBlank() && code in planIndex.failedCodes

        if (isRetakeClass(course, rules)) {
            val badge = if (isFailed) "单开重修·挂科待修" else "单开重修班"
            return SchoolCourseClassification(
                category = SandboxCourseCategory.RETAKE_STANDALONE,
                badgeLabel = badge,
                isPersonalFailedCourse = isFailed
            )
        }

        val auth = authoritativeCatalog?.lookup(code, name)
        if (auth != null) {
            classifyFromAuthoritativeModule(auth, course, isFailed, rules)?.let { return it }
        }

        if (isPhysicalEducationCourse(course, rules)) {
            return SchoolCourseClassification(
                category = SandboxCourseCategory.PHYSICAL_EDUCATION,
                subModule = "通识-军体类",
                badgeLabel = if (isFailed) "体育·重修" else "体育课程",
                isPersonalFailedCourse = isFailed
            )
        }

        val matchedAc = planIndex.byCode[code] ?: planIndex.byName[name]
        if (matchedAc != null) {
            val planText = "${matchedAc.categoryName} ${matchedAc.courseNature}".trim()
            if (isGeneralPlanText(planText, rules)) {
                val sub = CourseCatalogService.getAffiliation(code, name)
                    .ifBlank { matchedAc.categoryName }
                    .ifBlank { CourseCatalogService.heuristicAffiliation(code, name) }
                val shortSub = shortenGeneralModuleLabel(sub, rules)
                val badge = if (shortSub.isNotBlank() && shortSub != "通识") "通识·$shortSub" else "通识课程"
                return SchoolCourseClassification(
                    category = SandboxCourseCategory.GENERAL_EDUCATION,
                    subModule = sub,
                    badgeLabel = if (isFailed) "$badge·重修" else badge,
                    isPersonalFailedCourse = isFailed
                )
            }
            if (isMajorCategoryText(planText, rules) || planText.isNotBlank()) {
                val badge = when {
                    planText.contains("学科基础") -> "学科基础"
                    planText.contains("专业基础") -> "专业基础"
                    planText.contains("专业核心") -> "专业核心"
                    planText.contains("必修") -> "专业必修"
                    else -> "专业基础课"
                }
                return SchoolCourseClassification(
                    category = SandboxCourseCategory.MAJOR_FOUNDATION,
                    subModule = matchedAc.categoryName,
                    badgeLabel = if (isFailed) "$badge·重修" else badge,
                    isPersonalFailedCourse = isFailed
                )
            }
        }

        if (isSafePublicGeneralCourse(course, rules)) {
            val sub = CourseCatalogService.getAffiliation(code, name)
                .ifBlank { CourseCatalogService.heuristicAffiliation(code, name) }
            val shortSub = shortenGeneralModuleLabel(sub, rules)
            val badge = if (shortSub.isNotBlank() && shortSub != "通识") "通识·$shortSub" else "通识课程"
            return SchoolCourseClassification(
                category = SandboxCourseCategory.GENERAL_EDUCATION,
                subModule = sub,
                badgeLabel = badge,
                isPersonalFailedCourse = isFailed
            )
        }

        if (matchesStudentCollege(course.xy, studentProfile?.college) ||
            course.kclx.contains("学科") ||
            course.kclx.contains("专业")
        ) {
            return SchoolCourseClassification(
                category = SandboxCourseCategory.MAJOR_FOUNDATION,
                badgeLabel = "专业基础课",
                isPersonalFailedCourse = isFailed
            )
        }

        return SchoolCourseClassification(
            category = SandboxCourseCategory.OTHER,
            badgeLabel = "跨院/其他",
            isPersonalFailedCourse = isFailed
        )
    }

    private fun classifyFromAuthoritativeModule(
        auth: AuthoritativeCourseModule,
        course: MergedSchoolCourse,
        isFailed: Boolean,
        rules: SandboxRulesConfig
    ): SchoolCourseClassification? {
        val code = course.kcdm.trim()
        val name = course.kcmc.trim()
        return when {
            auth.isRetake || auth.tabName.contains("重修") -> SchoolCourseClassification(
                category = SandboxCourseCategory.RETAKE_STANDALONE,
                subModule = auth.subModule,
                badgeLabel = if (isFailed) "单开重修·挂科待修" else "单开重修班",
                isPersonalFailedCourse = isFailed,
                isAuthoritative = true
            )
            auth.tabName.contains("体育") || isPhysicalEducationCourse(course, rules) -> SchoolCourseClassification(
                category = SandboxCourseCategory.PHYSICAL_EDUCATION,
                subModule = "通识-军体类",
                badgeLabel = if (isFailed) "体育·重修" else "体育课程",
                isPersonalFailedCourse = isFailed,
                isAuthoritative = true
            )
            auth.tabId == "10" || auth.tabName.contains("通识") -> {
                val sub = auth.subModule.ifBlank { CourseCatalogService.getAffiliation(code, name) }
                val shortSub = shortenGeneralModuleLabel(sub, rules)
                val base = if (shortSub.isNotBlank() && shortSub != "通识") "通识·$shortSub" else "通识课程"
                SchoolCourseClassification(
                    category = SandboxCourseCategory.GENERAL_EDUCATION,
                    subModule = sub,
                    badgeLabel = if (isFailed) "$base·重修" else base,
                    isPersonalFailedCourse = isFailed,
                    isAuthoritative = true
                )
            }
            auth.tabId == "01" || auth.tabId == "06" || auth.tabName.contains("学科") || auth.tabName.contains("专业") || auth.tabName.contains("主修") -> {
                val sub = auth.subModule
                val base = when {
                    sub.contains("学科基础") -> "学科基础"
                    sub.contains("专业核心") -> "专业核心"
                    sub.contains("专业基础") -> "专业基础"
                    sub.contains("专业课程") || sub.contains("专业选修") -> "专业课程"
                    else -> "专业基础课"
                }
                SchoolCourseClassification(
                    category = SandboxCourseCategory.MAJOR_FOUNDATION,
                    subModule = sub,
                    badgeLabel = if (isFailed) "$base·重修" else base,
                    isPersonalFailedCourse = isFailed,
                    isAuthoritative = true
                )
            }
            else -> null
        }
    }

    fun shortenGeneralModuleLabel(raw: String, rules: SandboxRulesConfig = SandboxRulesConfig.empty()): String {
        val text = raw.trim()
        if (text.isBlank()) return ""
        val configured = rules.categoryRules?.generalSubmoduleShortLabels.orEmpty()
        for ((keyword, shortLabel) in configured) {
            if (keyword.isNotBlank() && shortLabel.isNotBlank() && text.contains(keyword, ignoreCase = true)) {
                return shortLabel
            }
        }
        return when {
            text.contains("人文经典") -> "人文经典"
            text.contains("艺术修养") -> "艺术修养"
            text.contains("创新思维") -> "创新创业"
            text.contains("全球视野") -> "全球视野"
            text.contains("科学探索") -> "科学探索"
            text.contains("工程创新") -> "工程创新"
            text.contains("劳动教育") -> "劳动教育"
            text.contains("四史") -> "四史教育"
            text.contains("伦理") -> "工程伦理"
            text.contains("数智") -> "数智基础"
            text.contains("计算机") -> "计算机类"
            text.contains("思政") -> "思政类"
            text.contains("英语") -> "英语类"
            else -> text.removePrefix("通识-").take(6)
        }
    }

    data class CandidatePlanMatch(
        val relation: CandidatePlanRelation,
        val exactEntry: SandboxEntry?,
        val presetTargetEntry: SandboxEntry?,
        val sameCodeOtherActive: SandboxEntry?
    )

    private fun isExactSectionMatch(candidate: MergedSchoolCourse, entry: SandboxEntry): Boolean {
        val candKey = candidate.bjmc.ifBlank { candidate.bjdm }.trim()
        if (candKey.isNotEmpty() && entry.bjdm.isNotBlank()) {
            return entry.bjdm.trim().equals(candKey, ignoreCase = true)
        }
        return candidate.kcdm.isNotBlank() &&
            entry.kcdm == candidate.kcdm &&
            entry.lsmc.trim() == candidate.lsmc.trim() &&
            candKey.isEmpty()
    }

    /**
     * 精准识别全校教学班条目与当前沙盘方案条目的关系（防止已选课或预置原班“自己和自己冲突”）
     */
    fun inspectCandidateRelation(
        candidate: MergedSchoolCourse,
        plan: SandboxPlan,
        switchingPresetEntry: SandboxEntry? = null
    ): CandidatePlanMatch {
        val nonDropped = plan.entries.filter { it.status != EntryStatus.DROPPED }
        val exactNonReplaced = nonDropped.firstOrNull {
            it.status != EntryStatus.REPLACED_OUT && isExactSectionMatch(candidate, it)
        }
        val exactReplacedPreset = nonDropped.firstOrNull {
            it.actionType == EntryActionType.PRESET_KEEP &&
                it.status == EntryStatus.REPLACED_OUT &&
                isExactSectionMatch(candidate, it)
        }
        val presetForCourse = switchingPresetEntry ?: nonDropped.firstOrNull {
            it.actionType == EntryActionType.PRESET_KEEP &&
                candidate.kcdm.isNotBlank() &&
                it.kcdm == candidate.kcdm
        }
        val sameCodeOtherActive = nonDropped.firstOrNull {
            it.status != EntryStatus.REPLACED_OUT &&
                candidate.kcdm.isNotBlank() &&
                it.kcdm == candidate.kcdm &&
                it.id != exactNonReplaced?.id &&
                it.id != presetForCourse?.id &&
                it.id != switchingPresetEntry?.id
        }

        val relation = when {
            exactNonReplaced != null && exactNonReplaced.actionType == EntryActionType.PRESET_KEEP ->
                CandidatePlanRelation.PRESET_EXACT_KEEP
            exactNonReplaced != null ->
                CandidatePlanRelation.EXACT_ACTIVE
            exactReplacedPreset != null ->
                CandidatePlanRelation.PRESET_REPLACED_OUT
            presetForCourse != null ->
                CandidatePlanRelation.PRESET_OTHER_SECTION
            sameCodeOtherActive != null ->
                CandidatePlanRelation.SAME_CODE_OTHER_ACTIVE
            else ->
                CandidatePlanRelation.NONE
        }

        return CandidatePlanMatch(
            relation = relation,
            exactEntry = exactNonReplaced ?: exactReplacedPreset,
            presetTargetEntry = presetForCourse,
            sameCodeOtherActive = sameCodeOtherActive
        )
    }

    /**
     * 筛除时间冲突时，自动排除“自身条目”和“当前待换出预置条目”，防止已选课程被隐藏
     */
    fun shouldHideByConflictFilter(
        candidate: MergedSchoolCourse,
        plan: SandboxPlan,
        switchingPresetEntry: SandboxEntry? = null
    ): Boolean {
        val relMatch = inspectCandidateRelation(candidate, plan, switchingPresetEntry)
        val exclude = mutableSetOf<String>()
        switchingPresetEntry?.let { exclude.add(it.id) }
        relMatch.exactEntry?.takeIf { it.status != EntryStatus.REPLACED_OUT }?.let { exclude.add(it.id) }
        val slots = candidate.slots.map { SandboxSlot.fromCourseTimeSlot(it) }
        return findSandboxConflicts(
            candidateSlots = slots,
            excludeEntryIds = exclude,
            planEntries = plan.entries,
            candidateIsShortSemester = isShortSemesterSchoolCourse(candidate)
        ).any { !it.isConditionalRelease }
    }

    /**
     * 综合审计候选教学班：冲突 + 校区 + P1 公共课开放限制 + 英语分级 + 体育意向占位提示
     */
    fun auditCandidateCourse(
        candidate: MergedSchoolCourse,
        plan: SandboxPlan,
        studentProfile: StudentProfile?,
        effectiveCampus: String,
        studyTerm: Int,
        rules: SandboxRulesConfig,
        academicCourses: List<AcademicCourse> = emptyList(),
        switchingPresetEntry: SandboxEntry? = null,
        studentMajorCode: String = ""
    ): SandboxAuditReport {
        val relMatch = inspectCandidateRelation(candidate, plan, switchingPresetEntry)
        val candSlots = candidate.slots.map { SandboxSlot.fromCourseTimeSlot(it) }
        val excludeIds = mutableSetOf<String>()
        switchingPresetEntry?.let { excludeIds.add(it.id) }
        relMatch.exactEntry?.takeIf { it.status != EntryStatus.REPLACED_OUT }?.let { excludeIds.add(it.id) }

        val conflicts = findSandboxConflicts(
            candidateSlots = candSlots,
            excludeEntryIds = excludeIds,
            planEntries = plan.entries,
            candidateIsShortSemester = isShortSemesterSchoolCourse(candidate)
        )
        val warnings = mutableListOf<SandboxAuditWarning>()

        // 1. 同代码重复选课 / 预置替换提醒（严格排除当前教学班自身）
        when (relMatch.relation) {
            CandidatePlanRelation.EXACT_ACTIVE,
            CandidatePlanRelation.PRESET_EXACT_KEEP,
            CandidatePlanRelation.PRESET_REPLACED_OUT -> Unit
            CandidatePlanRelation.PRESET_OTHER_SECTION -> {
                val p = relMatch.presetTargetEntry
                if (switchingPresetEntry == null && p != null) {
                    warnings.add(
                        SandboxAuditWarning(
                            WarningLevel.INFO,
                            "PRESET_SWITCH_AVAILABLE",
                            "下学期已预置同课（${p.bjdm.ifBlank { p.lsmc }}），点「换选此班」可模拟改选"
                        )
                    )
                }
            }
            CandidatePlanRelation.SAME_CODE_OTHER_ACTIVE -> {
                val dup = relMatch.sameCodeOtherActive
                if (dup != null) {
                    warnings.add(
                        SandboxAuditWarning(
                            WarningLevel.WARN,
                            "DUPLICATE_COURSE",
                            "方案中已选同代码其他班《${dup.kcmc}》(${dup.bjdm.ifBlank { dup.lsmc }})"
                        )
                    )
                }
            }
            CandidatePlanRelation.NONE -> Unit
        }

        // 2. 学分上限预警（从配置文件按专业代码/常规上限动态解析，若专业明确豁免则跳过警告）
        val candCredit = candidate.xf.toDoubleOrNull() ?: 0.0
        val alreadyCounted = relMatch.relation == CandidatePlanRelation.EXACT_ACTIVE ||
            relMatch.relation == CandidatePlanRelation.PRESET_EXACT_KEEP
        val creditDelta = if (alreadyCounted) 0.0 else candCredit
        val replacedCredit = switchingPresetEntry?.takeIf { it.status != EntryStatus.REPLACED_OUT }?.xf ?: 0.0
        val projectedCredits = plan.activeNonReplacedCredits() - replacedCredit + creditDelta
        val (effectiveMaxCredits, _) = resolveCreditLimit(studentProfile, studentMajorCode, rules)
        if (effectiveMaxCredits != null && projectedCredits > effectiveMaxCredits && !alreadyCounted) {
            warnings.add(
                SandboxAuditWarning(
                    WarningLevel.WARN,
                    "CREDIT_LIMIT",
                    "加入后总学分将达 ${"%.1f".format(projectedCredits)} 分（超过每学期上限 ${"%.1f".format(effectiveMaxCredits)} 分）"
                )
            )
        }

        // 3. 校区软核验
        val courseCampus = inferCourseCampus(candidate)
        val isCrossCampus = !isSameCampusArea(effectiveCampus, courseCampus)
        if (isCrossCampus) {
            warnings.add(
                SandboxAuditWarning(
                    WarningLevel.WARN,
                    "CROSS_CAMPUS",
                    "上课地点位于「$courseCampus」，与当前校区「$effectiveCampus」不一致（第一轮选课通常禁止跨校区）"
                )
            )
        }

        // 3.5 同名异号培养方案代码校对（防止如 15005000 vs 15004580 跨年级版本误选）
        if (candidate.kcdm.isNotBlank() && candidate.kcmc.isNotBlank() && academicCourses.isNotEmpty()) {
            val sameNameInPlan = academicCourses.filter {
                it.name.trim().equals(candidate.kcmc.trim(), ignoreCase = true) && it.code.isNotBlank()
            }
            if (sameNameInPlan.isNotEmpty() &&
                sameNameInPlan.none { it.code.trim().equals(candidate.kcdm.trim(), ignoreCase = true) }
            ) {
                val expectedDesc = sameNameInPlan
                    .distinctBy { it.code.trim() }
                    .joinToString(" / ") { "${it.code}(${it.credits}分)" }
                warnings.add(
                    SandboxAuditWarning(
                        WarningLevel.WARN,
                        "PLAN_CODE_MISMATCH",
                        "本人培养方案中《${candidate.kcmc}》对应代码为 $expectedDesc，当前班代码为 ${candidate.kcdm}，请核对版本"
                    )
                )
            }
        }

        // 4. P1 公共课开放学期规则审计
        if (studyTerm > 0) {
            val pubRules = rules.publicTermOverrides?.rules.orEmpty()
            for (rule in pubRules) {
                if (rule.courses.any { candidate.kcmc.contains(it, ignoreCase = true) }) {
                    if (studyTerm < rule.minStudyTerm) {
                        warnings.add(
                            SandboxAuditWarning(
                                WarningLevel.WARN,
                                "TERM_NOT_OPEN",
                                "${rule.note.ifBlank { "第${rule.minStudyTerm}学期起可选" }}（当前推算为第${studyTerm}学期）"
                            )
                        )
                    }
                    break
                }
            }
        }

        // 5. 英语分级审计与锁班提示（仅作用于英语分级课本身，避免误伤外语学院二外语种）
        val allTrackNames = rules.englishTracks?.byCategory?.values
            ?.flatMap { it.values.flatten() }
            ?.toSet()
            .orEmpty()
        val isEnglishTrackCourse = candidate.kcmc.contains("大学英语") ||
            candidate.kcmc.contains("学术英语") ||
            allTrackNames.any { it.isNotBlank() && candidate.kcmc.contains(it, ignoreCase = true) }
        if (isEnglishTrackCourse) {
            val stuCat = studentProfile?.studentCategory.orEmpty().trim()
            val expectedCourses = resolveExpectedEnglishCourses(stuCat, studyTerm, rules, academicCourses)
            if (expectedCourses.isNotEmpty() && expectedCourses.none { candidate.kcmc.contains(it, ignoreCase = true) }) {
                val catLabel = stuCat.ifBlank { "当前分级" }
                warnings.add(
                    SandboxAuditWarning(
                        WarningLevel.WARN,
                        "ENGLISH_TRACK_MISMATCH",
                        "$catLabel 本学期推荐 ${expectedCourses.joinToString("/")}，请确认分级衔接"
                    )
                )
            }
            if (candidate.kcmc.contains("大学英语")) {
                warnings.add(
                    SandboxAuditWarning(
                        WarningLevel.INFO,
                        "ENGLISH_LOCK_HINT",
                        "英语按专业锁班，若撞本班必修多半不开放"
                    )
                )
            }
        }

        // 6. 体育课性别与意向占位提示
        val isFuzzyPe = isAmbiguousPhysicalEdCourse(candidate, rules)
        val fullPeText = "${candidate.kcmc} ${candidate.bjmc}"
        val stuGender = studentProfile?.gender.orEmpty().trim()
        if (stuGender.isNotEmpty() && isPhysicalEducationCourse(candidate, rules)) {
            val femaleOnly = Regex("""[（(\[【]女[)）\]】]|限女|女班""").containsMatchIn(fullPeText)
            val maleOnly = Regex("""[（(\[【]男[)）\]】]|限男|男班""").containsMatchIn(fullPeText)
            if ((stuGender.contains("男") && femaleOnly) || (stuGender.contains("女") && maleOnly)) {
                warnings.add(
                    SandboxAuditWarning(
                        WarningLevel.WARN,
                        "GENDER_MISMATCH",
                        "限异性专班，与学籍性别（$stuGender）不符"
                    )
                )
            }
        }
        if (isFuzzyPe) {
            warnings.add(
                SandboxAuditWarning(
                    WarningLevel.INFO,
                    "PE_FUZZY_INTENT",
                    "体育缺场地/性别备注，加入为意向占位（自动匹配本性别班）"
                )
            )
        }

        return SandboxAuditReport(
            conflicts = conflicts,
            warnings = warnings,
            inferredCampus = courseCampus,
            isCrossCampus = isCrossCampus,
            isFuzzyPeCandidate = isFuzzyPe,
            relation = relMatch.relation,
            exactEntryId = relMatch.exactEntry?.id,
            presetTargetEntryId = relMatch.presetTargetEntry?.id
        )
    }

    /**
     * 解析当前学生本学期在云端规则下应修的英语课程名称列表
     */
    fun resolveExpectedEnglishCourses(
        studentCategory: String,
        studyTerm: Int,
        rules: SandboxRulesConfig,
        academicCourses: List<AcademicCourse>
    ): List<String> {
        val tracks = rules.englishTracks?.byCategory.orEmpty()
        if (tracks.isEmpty() || studentCategory.isBlank()) return emptyList()
        val matchedMap = tracks.entries.firstOrNull { (k, _) ->
            studentCategory.contains(k, ignoreCase = true) || k.contains(studentCategory, ignoreCase = true)
        }?.value ?: return emptyList()

        // 1. 优先按学期序号查表；若所查课程在培养方案里已通过/在修，顺延到下一个未修阶段
        val orderedStages = matchedMap.entries
            .mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }
            .sortedBy { it.first }
        if (orderedStages.isEmpty()) return emptyList()

        val passedOrInProgNames = academicCourses
            .filter { it.isPassed || it.isInProgress || it.isSubstituted }
            .map { it.name.trim() }
            .toSet()

        if (studyTerm > 0) {
            val direct = orderedStages.firstOrNull { it.first == studyTerm }?.second
            if (!direct.isNullOrEmpty()) {
                val remaining = direct.filter { name ->
                    passedOrInProgNames.none { it.equals(name, ignoreCase = true) }
                }
                if (remaining.isNotEmpty()) return remaining
            }
        }

        // 回退：找该轨道中第一个尚未全部通过的阶段
        for ((_, stageCourses) in orderedStages) {
            val remaining = stageCourses.filter { name ->
                passedOrInProgNames.none { it.equals(name, ignoreCase = true) }
            }
            if (remaining.isNotEmpty()) return remaining
        }
        return emptyList()
    }

    /**
     * 全树并发拉取 N105515 培养方案课程明细并按课程代码去重缓存（同步补齐本学期在修通识/综合素养课程）
     */
    suspend fun fetchFullAcademicPlan(
        context: Context,
        forceRefresh: Boolean = false,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty(),
        studentGrade: String = "",
        currentTimetable: TimetableData? = null
    ): Result<CachedFullPlanBundle> = withContext(Dispatchers.IO) {
        val planManager = SandboxPlanManager(context)
        val cacheManager = DataCacheManager.getInstance(context)
        val sid = AuthPreferences.currentStudentId(context)
        val (curXnm, curXqm) = SemesterHelper.getCurrentSemester()
        val currentTermKey = "${curXnm}_${curXqm}"

        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            val progress = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoAcademicProgress()
            return@withContext Result.success(
                CachedFullPlanBundle(
                    progress = progress,
                    flatCourses = progress.coursesByCategory.values.flatten(),
                    updatedAt = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp(),
                    supplementedTerm = currentTermKey
                )
            )
        }

        if (!forceRefresh) {
            planManager.getFullAcademicPlan()?.let { cached ->
                if (cached.flatCourses.isNotEmpty()) {
                    if (cached.supplementedTerm == currentTermKey) {
                        return@withContext Result.success(cached)
                    }
                    val sup = AcademicInProgressSupplementer.supplementProgressWithCurrentTimetable(
                        context = context,
                        progress = cached.progress,
                        flatCourses = cached.flatCourses,
                        studentGrade = studentGrade,
                        currentTimetableOverride = currentTimetable,
                        verifyUnloadedLeafOnline = false
                    )
                    val updatedBundle = CachedFullPlanBundle(
                        progress = sup.progress,
                        flatCourses = sup.flatCourses,
                        updatedAt = cached.updatedAt,
                        supplementedTerm = currentTermKey
                    )
                    cacheManager.saveAcademicProgress(updatedBundle.progress, sid.ifBlank { null })
                    planManager.saveFullAcademicPlan(updatedBundle, sid.ifBlank { null })
                    return@withContext Result.success(updatedBundle)
                }
            }
        }

        val progressResult = JwglClient.fetchAcademicProgress(context)
        if (progressResult.isFailure) {
            val fallback = planManager.getFullAcademicPlan()
            return@withContext if (fallback != null) {
                Result.success(fallback)
            } else {
                Result.failure(progressResult.exceptionOrNull() ?: Exception("培养方案加载失败"))
            }
        }

        val progress = progressResult.getOrThrow()
        val orderedNodes = mutableListOf<Triple<String, String, Int>>() // id, name, depth
        fun collect(nodes: List<CreditCategory>, depth: Int) {
            for (n in nodes) {
                if (n.id.isNotBlank()) {
                    orderedNodes.add(Triple(n.id, n.name, depth))
                }
                if (n.children.isNotEmpty()) {
                    collect(n.children, depth + 1)
                }
            }
        }
        collect(progress.categories, 1)

        // 按深度由深到浅请求并优先保留最具体叶子节点归属
        val sem = Semaphore(4)
        val nodeResults = coroutineScope {
            orderedNodes.map { (id, name, depth) ->
                async {
                    sem.withPermit {
                        val list = JwglClient.fetchCreditCategoryCourses(id, sid, context).getOrNull().orEmpty()
                        Triple(id, name, depth) to list.map { it.copy(categoryId = id, categoryName = name) }
                    }
                }
            }.awaitAll()
        }

        val coursesByCategory = linkedMapOf<String, List<AcademicCourse>>()
        val dedupByCode = linkedMapOf<String, Pair<Int, AcademicCourse>>()
        for ((meta, list) in nodeResults) {
            val (id, _, depth) = meta
            if (list.isNotEmpty()) {
                coursesByCategory[id] = list
            }
            for (course in list) {
                val key = course.code.ifBlank { course.name }
                val prev = dedupByCode[key]
                if (prev == null || depth > prev.first) {
                    dedupByCode[key] = depth to course
                }
            }
        }

        val baseProgress = progress.copy(
            coursesByCategory = coursesByCategory,
            updatedAt = System.currentTimeMillis()
        )
        val sup = AcademicInProgressSupplementer.supplementProgressWithCurrentTimetable(
            context = context,
            progress = baseProgress,
            flatCourses = dedupByCode.values.map { it.second },
            studentGrade = studentGrade,
            currentTimetableOverride = currentTimetable,
            verifyUnloadedLeafOnline = false
        )
        val updatedProgress = sup.progress.copy(updatedAt = baseProgress.updatedAt)
        cacheManager.saveAcademicProgress(updatedProgress, sid.ifBlank { null })

        val bundle = CachedFullPlanBundle(
            progress = updatedProgress,
            flatCourses = sup.flatCourses,
            updatedAt = updatedProgress.updatedAt,
            supplementedTerm = currentTermKey
        )
        planManager.saveFullAcademicPlan(bundle, sid.ifBlank { null })
        Result.success(bundle)
    }

    /**
     * P0 -> P3 四层裁决引擎：将培养方案课程分为 4 类沙盘视图分组
     * 若传入了有效的选课预览/实时权威目录 authoritativeCatalog，则优先以本轮真实可见池为裁决依据。
     */
    fun categorizePlanCourses(
        bundle: CachedFullPlanBundle,
        targetSemesterCode: String,
        studentProfile: StudentProfile?,
        rules: SandboxRulesConfig,
        plan: SandboxPlan,
        schoolCourses: List<MergedSchoolCourse>,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    ): CategorizedPlanCourses {
        val studyTerm = computeStudyTermOrder(studentProfile?.grade, targetSemesterCode)
        val coursesByCode = schoolCourses.filter { it.kcdm.isNotBlank() }.groupBy { it.kcdm }
        val coursesByName = schoolCourses.filter { it.kcmc.isNotBlank() }.groupBy { it.kcmc.trim() }
        val useCatalog = authoritativeCatalog?.isNotEmpty == true

        val sandboxActiveCodes = plan.entries
            .filter { it.status != EntryStatus.DROPPED && it.status != EntryStatus.REPLACED_OUT && it.actionType != EntryActionType.PRESET_KEEP }
            .map { it.kcdm }
            .toSet()
        val presetCodes = plan.entries
            .filter { it.actionType == EntryActionType.PRESET_KEEP }
            .map { it.kcdm }
            .toSet()

        val expectedEnglishNames = resolveExpectedEnglishCourses(
            studentCategory = studentProfile?.studentCategory.orEmpty(),
            studyTerm = studyTerm,
            rules = rules,
            academicCourses = bundle.flatCourses
        )
        val allConfiguredEnglishNames = rules.englishTracks?.byCategory?.values
            ?.flatMap { it.values.flatten() }
            ?.toSet()
            .orEmpty()

        val planned = mutableListOf<PlanCourseViewItem>()
        val retakeOrMissed = mutableListOf<PlanCourseViewItem>()
        val deferred = mutableListOf<PlanCourseViewItem>()
        var filteredOut = 0

        val pubRules = rules.publicTermOverrides?.rules.orEmpty()
        val overridePublicTerm = rules.publicTermOverrides?.overridePlanTerm ?: true
        val overrideEnglishTerm = rules.englishTracks?.overridePlanTerm ?: true

        for (ac in bundle.flatCourses) {
            val sections = if (ac.code.isNotBlank()) {
                coursesByCode[ac.code].orEmpty()
            } else {
                coursesByName[ac.name.trim()].orEmpty()
            }
            val inSandbox = ac.code.isNotBlank() && ac.code in sandboxActiveCodes
            val isPreset = ac.code.isNotBlank() && ac.code in presetCodes
            val authMod = if (useCatalog) authoritativeCatalog!!.lookup(ac.code, ac.name) else null

            // P0: 已修、在修、替换直接过滤计入统计（除非已经在本学期被预置）
            if (ac.isPassed || ac.isInProgress || ac.isSubstituted) {
                filteredOut++
                continue
            }

            if (useCatalog && authMod == null) {
                if (isPreset) {
                    planned.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = sections.size.coerceAtLeast(1),
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = true,
                            ruleBadge = "已预置保底"
                        )
                    )
                } else {
                    deferred.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = sections.size,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = false,
                            ruleBadge = "本轮选课池未开"
                        )
                    )
                }
                continue
            }

            val effectiveCount = if (authMod != null) sections.size.coerceAtLeast(1) else sections.size
            val authTag = authMod?.let { m ->
                m.tabName.ifBlank { m.subModule }.ifBlank { "本轮可选" }
            }.orEmpty()

            // P0: 挂科课程置入重修提示区
            if (ac.isFailed) {
                retakeOrMissed.add(
                    PlanCourseViewItem(
                        course = ac,
                        availableSectionCount = effectiveCount,
                        matchedSections = sections,
                        isAlreadyInSandbox = inSandbox,
                        isPresetInTimetable = isPreset,
                        ruleBadge = if (authTag.isNotEmpty()) "重修 · $authTag" else "重修"
                    )
                )
                continue
            }

            // P1: 云端英语分级轨道覆盖
            val isEnglishCourse = ac.name.contains("大学英语") || ac.name in allConfiguredEnglishNames
            if (overrideEnglishTerm && isEnglishCourse && expectedEnglishNames.isNotEmpty()) {
                val hitsExpected = expectedEnglishNames.any { ac.name.contains(it, ignoreCase = true) || it.contains(ac.name, ignoreCase = true) }
                if (hitsExpected) {
                    planned.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = "${studentProfile?.studentCategory?.ifBlank { "英语" } ?: "英语"}推荐"
                        )
                    )
                } else {
                    deferred.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = "非本阶英语",
                            softWarning = "当前分级推荐: ${expectedEnglishNames.joinToString("/")}"
                        )
                    )
                }
                continue
            }

            // P1: 云端思政/公共课开放学期覆盖
            val matchedPubRule = if (overridePublicTerm) {
                pubRules.firstOrNull { rule -> rule.courses.any { ac.name.contains(it, ignoreCase = true) } }
            } else null

            if (matchedPubRule != null) {
                if (studyTerm == 0 || studyTerm >= matchedPubRule.minStudyTerm) {
                    planned.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = "公共必修 · ${matchedPubRule.note.ifBlank { "可选" }}"
                        )
                    )
                } else {
                    deferred.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = "第${matchedPubRule.minStudyTerm}学期起可选",
                            softWarning = matchedPubRule.note
                        )
                    )
                }
                continue
            }

            // P2: 学科基础 / 专业课使用 N105515 建议学期（若在选课池主修类目中可见则自动提权纠正建议学期偏差）
            val matchesTargetByCode = ac.suggestedSemester.isNotBlank() && ac.suggestedSemester == targetSemesterCode
            val matchesTargetByOrder = ac.suggestedTermOrder > 0 && studyTerm > 0 && ac.suggestedTermOrder == studyTerm
            val isEarlierMissed = (ac.suggestedSemester.isNotBlank() && ac.suggestedSemester < targetSemesterCode) ||
                (ac.suggestedTermOrder > 0 && studyTerm > 0 && ac.suggestedTermOrder < studyTerm)
            val isCatalogMajorOpen = authMod != null &&
                !authMod.isRetake &&
                !authMod.tabName.contains("通识") &&
                !authMod.tabName.contains("体育")

            when {
                matchesTargetByCode || matchesTargetByOrder -> {
                    planned.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = if (authTag.isNotEmpty()) "本轮可选 · $authTag" else ac.courseNature.ifBlank { "计划应修" }
                        )
                    )
                }
                isEarlierMissed && (authMod != null || sections.isNotEmpty()) -> {
                    retakeOrMissed.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = if (authTag.isNotEmpty()) "往期未修 · $authTag" else "往期未修"
                        )
                    )
                }
                isCatalogMajorOpen -> {
                    planned.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = "选课池主修 · $authTag"
                        )
                    )
                }
                ac.suggestedSemester.isBlank() && ac.suggestedTermOrder == 0 -> {
                    // 无固定学期标记的模块课程，若下学期开课或在本轮选课池内则放入折叠候补，缺口主要靠 gapModules 卡片展示
                    if (authMod != null || sections.isNotEmpty()) {
                        deferred.add(
                            PlanCourseViewItem(
                                course = ac,
                                availableSectionCount = effectiveCount,
                                matchedSections = sections,
                                isAlreadyInSandbox = inSandbox,
                                isPresetInTimetable = isPreset,
                                ruleBadge = if (authTag.isNotEmpty()) "本轮可选 · $authTag" else ac.categoryName.ifBlank { "选修池" }
                            )
                        )
                    }
                }
                else -> {
                    deferred.add(
                        PlanCourseViewItem(
                            course = ac,
                            availableSectionCount = effectiveCount,
                            matchedSections = sections,
                            isAlreadyInSandbox = inSandbox,
                            isPresetInTimetable = isPreset,
                            ruleBadge = if (authTag.isNotEmpty()) "本轮可选 · $authTag" else ac.suggestedSemester.ifBlank { "其他学期" }
                        )
                    )
                }
            }
        }

        // 排序：优先展示下学期有开课、且尚未在课表预置的必修课
        val sortedPlanned = planned.sortedWith(
            compareByDescending<PlanCourseViewItem> { it.availableSectionCount > 0 }
                .thenBy { it.isPresetInTimetable }
                .thenByDescending { it.course.courseNature.contains("必修") }
                .thenBy { it.course.name }
        )

        // 收集尚有学分缺口的叶子/关键模块节点（扣除本学期在修学分）
        val gapModules = collectGapModules(bundle, rules)

        return CategorizedPlanCourses(
            plannedForTerm = sortedPlanned,
            retakeOrMissed = retakeOrMissed,
            gapModules = gapModules,
            deferredOrOther = deferred,
            filteredOutCount = filteredOut,
            isBackedBySelectionCatalog = useCatalog,
            catalogRoundName = authoritativeCatalog?.roundName.orEmpty()
        )
    }

    fun collectLeafCreditCategories(categories: List<CreditCategory>): List<CreditCategory> {
        val result = mutableListOf<CreditCategory>()
        fun walk(list: List<CreditCategory>) {
            for (c in list) {
                if (c.children.isEmpty()) result.add(c) else walk(c.children)
            }
        }
        walk(categories)
        return result
    }

    fun computeInProgressCreditsByLeaf(
        bundle: CachedFullPlanBundle,
        leafCategories: List<CreditCategory>
    ): Map<String, Double> {
        if (leafCategories.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, Double>()
        for (cat in leafCategories) {
            val fromTree = bundle.progress.coursesByCategory[cat.id].orEmpty()
            val fromFlat = bundle.flatCourses.filter {
                it.categoryId == cat.id ||
                    (it.categoryId.isBlank() && it.categoryName.equals(cat.name, ignoreCase = true))
            }
            val dedup = LinkedHashMap<String, AcademicCourse>()
            for (ac in fromTree + fromFlat) {
                if (!ac.isInProgress) continue
                val key = ac.code.trim().ifBlank { ac.name.trim() }
                if (key.isNotEmpty()) {
                    dedup.putIfAbsent(key, ac)
                }
            }
            val sum = dedup.values.sumOf { it.credits }
            if (sum > 0.0) {
                result[cat.id] = sum
            }
        }
        return result
    }

    private fun buildLeafDisplayContext(
        categories: List<CreditCategory>,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): Map<String, Pair<String, Boolean>> {
        val out = LinkedHashMap<String, Pair<String, Boolean>>()
        val genericNameRegex = Regex("^(选修|限选|任选|方向|模块|子模块|专业选修|公共选修).*")
        val nonSelectableKeywords = rules.categoryRules?.nonSelectableKeywords
            ?.takeIf { it.isNotEmpty() }
            ?: listOf("必修", "集中实践", "毕业设计", "毕业论文", "实习", "军训")
        fun walk(list: List<CreditCategory>, parentName: String) {
            for (c in list) {
                if (c.children.isEmpty()) {
                    val cleanName = c.name.trim()
                    val cleanParent = parentName.trim()
                    val useParent = cleanParent.isNotBlank() &&
                        !cleanParent.contains("培养") &&
                        !cleanParent.contains("总") &&
                        !cleanName.contains(cleanParent) &&
                        (genericNameRegex.matches(cleanName) || cleanName.length <= 5)
                    val title = if (useParent) "${cleanParent.take(8)} · $cleanName" else cleanName
                    val parentNonSelectable = cleanParent.isNotBlank() &&
                        nonSelectableKeywords.any { kw -> cleanParent.contains(kw) }
                    val selfNonSelectable = nonSelectableKeywords.any { kw -> cleanName.contains(kw) }
                    val isSelectable = cleanName.contains("选修") ||
                        (!selfNonSelectable && !parentNonSelectable)
                    out[c.id] = title to isSelectable
                } else {
                    walk(c.children, c.name)
                }
            }
        }
        walk(categories, "")
        return out
    }

    fun resolveCategoryForGapModule(
        moduleId: String,
        moduleName: String,
        displayTitle: String,
        bundle: CachedFullPlanBundle?,
        rules: SandboxRulesConfig
    ): SandboxCourseCategory {
        val combined = "$displayTitle $moduleName".trim()
        if (combined.contains("体育")) {
            return SandboxCourseCategory.PHYSICAL_EDUCATION
        }
        if (combined.contains("军体")) {
            val nodeCourses = bundle?.progress?.coursesByCategory?.get(moduleId).orEmpty()
            val isMilitaryOnlyNode = if (nodeCourses.isNotEmpty()) {
                nodeCourses.any { isMilitaryAcademicCourse(it) } &&
                    nodeCourses.none { isPeAcademicCourse(it, rules) }
            } else {
                extractTrailingModuleNumber(moduleName) == 1
            }
            return if (isMilitaryOnlyNode) {
                SandboxCourseCategory.GENERAL_EDUCATION
            } else {
                SandboxCourseCategory.PHYSICAL_EDUCATION
            }
        }
        val matchesKnownGeneral = CourseCatalogService.KNOWN_GENERAL_MODULES.any { mod ->
            combined.contains(mod, ignoreCase = true) ||
                (moduleName.isNotBlank() && mod.contains(moduleName.trim(), ignoreCase = true))
        }
        val isGeneralOther = combined.contains("其他") &&
            (combined.contains("通识") || combined.contains("综合素养"))
        if (isGeneralOther || combined.contains("综合素养") || combined.contains("伦理") || isGeneralPlanText(combined, rules) || matchesKnownGeneral) {
            return SandboxCourseCategory.GENERAL_EDUCATION
        }
        if (isMajorCategoryText(combined, rules) ||
            listOf("核心", "专业", "学科", "实践", "方向", "模块").any { combined.contains(it) }
        ) {
            return SandboxCourseCategory.MAJOR_FOUNDATION
        }
        val nodeCourses = bundle?.progress?.coursesByCategory?.get(moduleId).orEmpty()
        if (nodeCourses.isNotEmpty()) {
            val generalHits = nodeCourses.count { isGeneralPlanText("${it.categoryName} ${it.courseNature}", rules) }
            return if (generalHits * 2 >= nodeCourses.size) {
                SandboxCourseCategory.GENERAL_EDUCATION
            } else {
                SandboxCourseCategory.MAJOR_FOUNDATION
            }
        }
        return SandboxCourseCategory.ALL
    }

    fun getCourseCodesForGapModule(
        moduleId: String,
        moduleName: String,
        bundle: CachedFullPlanBundle?
    ): Set<String> {
        if (bundle == null) return emptySet()
        val out = HashSet<String>()
        if (moduleId.isNotBlank()) {
            bundle.progress.coursesByCategory[moduleId].orEmpty()
                .mapNotNull { it.code.trim().takeIf(String::isNotBlank) }
                .forEach { out.add(it) }
        }
        val cleanName = moduleName.trim()
        bundle.flatCourses.forEach { ac ->
            val code = ac.code.trim()
            if (code.isBlank()) return@forEach
            val hit = if (moduleId.isNotBlank()) {
                ac.categoryId == moduleId
            } else {
                cleanName.isNotBlank() && ac.categoryName.trim().equals(cleanName, ignoreCase = true)
            }
            if (hit) out.add(code)
        }
        return out
    }

    private fun collectGapModules(
        bundle: CachedFullPlanBundle,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): List<CreditCategory> {
        val leaves = collectLeafCreditCategories(bundle.progress.categories)
        val inProgressMap = computeInProgressCreditsByLeaf(bundle, leaves)
        val ctxMap = buildLeafDisplayContext(bundle.progress.categories, rules)
        return leaves
            .filter { cat ->
                !cat.passed && (cat.required - cat.earned - (inProgressMap[cat.id] ?: 0.0)) > 0.01
            }
            .sortedWith(
                compareByDescending<CreditCategory> { ctxMap[it.id]?.second ?: true }
                    .thenByDescending { (it.required - it.earned - (inProgressMap[it.id] ?: 0.0)).coerceAtLeast(0.0) }
            )
    }

    private fun matchesModuleLabel(label: String, leafName: String): Boolean {
        val a = label.trim()
        val b = leafName.trim()
        if (a.isBlank() || b.isBlank()) return false
        if (a.equals(b, ignoreCase = true)) return true
        val cleanA = a.removePrefix("通识-").trim()
        val cleanB = b.removePrefix("通识-").trim()
        if (cleanA.isNotBlank() && cleanB.isNotBlank() &&
            (cleanA.contains(cleanB, ignoreCase = true) || cleanB.contains(cleanA, ignoreCase = true))
        ) {
            return true
        }
        val shortA = shortenGeneralModuleLabel(a)
        val shortB = shortenGeneralModuleLabel(b)
        return shortA.isNotBlank() && shortA == shortB
    }

    private val TRAILING_MODULE_NUM_REGEX = Regex("""(?:[-_\s（(]*)0*(\d+)[)）\s]*$""")
    private val PE_SPORT_ITEM_KEYWORDS = listOf(
        "羽毛球", "篮球", "足球", "排球", "乒乓", "网球", "游泳", "击剑", "太极", "武术",
        "健美操", "瑜伽", "攀岩", "定向越野", "飞盘", "棒垒球", "跆拳道", "散打", "射箭",
        "龙舟", "轮滑", "匹克球", "气排球", "高尔夫", "体能", "健身", "操舞"
    )
    private val MILITARY_COURSE_KEYWORDS = listOf("军事", "军训", "国防", "国家安全", "人民防空")
    private val MILITARY_COLLEGE_KEYWORDS = listOf("武装", "人武", "军事")

    private fun extractTrailingModuleNumber(name: String): Int? =
        TRAILING_MODULE_NUM_REGEX.find(name.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun stripTrailingModuleNumber(name: String): String =
        name.trim().replace(TRAILING_MODULE_NUM_REGEX, "").trim()

    private fun hasNumberedSiblingLeaf(leaf: CreditCategory, allLeaves: List<CreditCategory>): Boolean {
        if (extractTrailingModuleNumber(leaf.name) == null) return false
        val base = stripTrailingModuleNumber(leaf.name)
        if (base.isBlank()) return false
        return allLeaves.count { stripTrailingModuleNumber(it.name).equals(base, ignoreCase = true) } >= 2
    }

    private fun isMilitaryCourseForGap(
        kcdm: String,
        kcmc: String,
        subModule: String,
        college: String
    ): Boolean {
        if (kcmc.contains("体育") || subModule.contains("体育")) return false
        val text = "$kcmc $subModule"
        if (MILITARY_COURSE_KEYWORDS.any { text.contains(it, ignoreCase = true) }) return true
        if (MILITARY_COLLEGE_KEYWORDS.any { college.contains(it, ignoreCase = true) }) return true
        return false
    }

    private fun isPeCourseForGap(
        kcdm: String,
        kcmc: String,
        subModule: String,
        college: String,
        tabId: String,
        tabName: String,
        rules: SandboxRulesConfig
    ): Boolean {
        if (isMilitaryCourseForGap(kcdm, kcmc, subModule, college)) return false
        if (tabId.trim() == "05" || tabName.contains("体育")) return true
        if (subModule.contains("体育")) return true
        val pePrefixes = rules.categoryRules?.peCodePrefixes?.filter(String::isNotBlank)
            ?.takeIf { it.isNotEmpty() } ?: listOf("3110")
        val code = kcdm.trim()
        if (code.isNotEmpty() && pePrefixes.any { code.startsWith(it) }) return true
        val peColleges = rules.categoryRules?.peCollegeKeywords?.filter(String::isNotBlank)
            ?.takeIf { it.isNotEmpty() } ?: listOf("体育")
        if (college.isNotBlank() && peColleges.any { college.contains(it, ignoreCase = true) }) return true
        val peNames = rules.categoryRules?.peNameKeywords?.filter(String::isNotBlank)
            ?.takeIf { it.isNotEmpty() } ?: listOf("体育")
        val explicitNonPeGeneralModule = subModule.isNotBlank() &&
            !subModule.contains("军体") &&
            !subModule.contains("体育") &&
            CourseCatalogService.KNOWN_GENERAL_MODULES.any { mod ->
                subModule.contains(mod, ignoreCase = true) || mod.contains(subModule, ignoreCase = true)
            }
        if (kcmc.isNotBlank() && peNames.any { kcmc.contains(it, ignoreCase = true) } &&
            (!explicitNonPeGeneralModule || tabId.trim() != "10")
        ) {
            return true
        }
        val canUseSportFallback = tabId.trim() != "10" &&
            !tabName.contains("通识") &&
            (subModule.isBlank() ||
                subModule.contains("军体") ||
                subModule.contains("体育") ||
                subModule.contains("专业课程"))
        return canUseSportFallback && PE_SPORT_ITEM_KEYWORDS.any { kcmc.contains(it, ignoreCase = true) }
    }

    private fun isPeAcademicCourse(ac: AcademicCourse, rules: SandboxRulesConfig): Boolean =
        isPeCourseForGap(ac.code, ac.name, "", "", "", "", rules)

    private fun isMilitaryAcademicCourse(ac: AcademicCourse): Boolean =
        isMilitaryCourseForGap(ac.code, ac.name, "", "")

    private fun collectLeafCourses(
        cat: CreditCategory,
        academicCourses: List<AcademicCourse>,
        coursesByCategory: Map<String, List<AcademicCourse>>
    ): List<AcademicCourse> {
        val fromTree = coursesByCategory[cat.id].orEmpty()
        val fromFlat = academicCourses.filter {
            it.categoryId == cat.id ||
                (it.categoryId.isBlank() && it.categoryName.equals(cat.name, ignoreCase = true))
        }
        return if (fromTree.isEmpty()) fromFlat else if (fromFlat.isEmpty()) fromTree else fromTree + fromFlat
    }

    private fun isExactPlanCourseMatch(
        kcdm: String,
        kcmc: String,
        academicCourses: List<AcademicCourse>,
        coursesByCategory: Map<String, List<AcademicCourse>>
    ): Boolean {
        val code = kcdm.trim()
        val name = kcmc.trim()
        if (code.isBlank() && name.isBlank()) return false
        val all = academicCourses.asSequence() + coursesByCategory.values.asSequence().flatten()
        return all.any { ac ->
            (code.isNotBlank() && ac.code.trim() == code) ||
                (name.isNotBlank() && ac.name.trim().equals(name, ignoreCase = true))
        }
    }

    private fun pickBestGapCandidate(
        label: String,
        kcdm: String,
        isPe: Boolean,
        isMilitary: Boolean,
        candidates: List<CreditCategory>,
        academicCourses: List<AcademicCourse>,
        coursesByCategory: Map<String, List<AcademicCourse>>,
        rules: SandboxRulesConfig
    ): CreditCategory? {
        if (candidates.isEmpty()) return null
        val code = kcdm.trim()
        val annotated = candidates.mapNotNull { cat ->
            val leafCourses = collectLeafCourses(cat, academicCourses, coursesByCategory)
            val leafHasPe = leafCourses.any { isPeAcademicCourse(it, rules) }
            val leafHasMilitary = leafCourses.any { isMilitaryAcademicCourse(it) }
            val leafNum = extractTrailingModuleNumber(cat.name)
            val excludeForPe = isPe && (
                (leafCourses.isNotEmpty() && leafHasMilitary && !leafHasPe) ||
                    (leafCourses.isEmpty() && cat.name.contains("军体") && leafNum == 1)
                )
            val excludeForMilitary = isMilitary && (
                (leafCourses.isNotEmpty() && leafHasPe && !leafHasMilitary) ||
                    (leafCourses.isEmpty() && cat.name.contains("军体") && leafNum == 2)
                )
            if (excludeForPe || excludeForMilitary) {
                null
            } else {
                var score = 0
                if (label.trim().equals(cat.name.trim(), ignoreCase = true)) score += 100
                if (code.length >= 4 && leafCourses.any { it.code.trim().startsWith(code.take(4)) }) score += 90
                if ((isPe && leafHasPe) || (isMilitary && leafHasMilitary)) score += 80
                if (cat.name.contains("军体")) {
                    if (isPe && leafNum == 2) score += 50
                    if (isMilitary && leafNum == 1) score += 50
                }
                if (!cat.passed && cat.missing > 0.01) score += 10
                Triple(cat, score, cat.missing)
            }
        }
        if (annotated.isEmpty()) return null
        if (annotated.size == 1) return annotated.first().first
        return annotated.maxWithOrNull(
            compareBy<Triple<CreditCategory, Int, Double>> { it.second }.thenBy { it.third }
        )?.first
    }

    private val DEFAULT_MERGED_GENERAL_ALIASES = listOf(
        MergedGeneralModuleAlias(
            targetLeafKeyword = "其他",
            parentKeywords = listOf("通识", "综合素养"),
            sourceModules = listOf("人文经典与文化传承", "全球视野与文明对话", "科学探索与持续发展"),
            minGrade = 2025
        )
    )

    private val DEFAULT_SPECIAL_IN_PROGRESS_MAPPINGS = listOf(
        SpecialInProgressCourseMapping(
            courseCodes = listOf("39850000"),
            nameKeywords = listOf("科学与工程伦理", "工程伦理"),
            targetAffiliation = "科学与工程伦理",
            defaultCredits = 1.0
        )
    )

    fun effectiveMergedGeneralAliases(rules: SandboxRulesConfig): List<MergedGeneralModuleAlias> =
        rules.categoryRules?.mergedGeneralModuleAliases
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_MERGED_GENERAL_ALIASES

    fun effectiveSpecialInProgressMappings(rules: SandboxRulesConfig): List<SpecialInProgressCourseMapping> =
        rules.categoryRules?.specialInProgressCourseMappings
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_SPECIAL_IN_PROGRESS_MAPPINGS

    fun buildLeafParentNameMap(categories: List<CreditCategory>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun walk(list: List<CreditCategory>, ancestors: List<String>) {
            for (c in list) {
                if (c.children.isEmpty()) {
                    if (c.id.isNotBlank()) {
                        out[c.id] = ancestors.joinToString(" ")
                    }
                } else {
                    walk(c.children, ancestors + c.name.trim())
                }
            }
        }
        walk(categories, emptyList())
        return out
    }

    private fun parseGradeYear(studentGrade: String): Int? {
        val match = Regex("""(20\d{2})""").find(studentGrade.trim())
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    /**
     * 若缺口卡片对应 2025+ 合并后的「通识/综合素养 · 其他」节点，返回多归属筛选条件（以 `|` 分隔）。
     */
    fun resolveMergedGeneralFilterForGap(
        gap: ModuleGapProgress,
        rules: SandboxRulesConfig
    ): String? {
        val leafName = gap.category.name.trim()
        val combined = "${gap.displayTitle} $leafName".trim()
        for (alias in effectiveMergedGeneralAliases(rules)) {
            if (alias.targetLeafKeyword.isBlank() || !leafName.contains(alias.targetLeafKeyword, ignoreCase = true)) {
                continue
            }
            val parentOk = alias.parentKeywords.isEmpty() ||
                alias.parentKeywords.any { kw -> kw.isNotBlank() && combined.contains(kw, ignoreCase = true) }
            if (parentOk && alias.sourceModules.isNotEmpty()) {
                return alias.sourceModules
                    .map { shortenGeneralModuleLabel(it, rules).ifBlank { it } }
                    .filter(String::isNotBlank)
                    .distinct()
                    .joinToString("|")
                    .takeIf(String::isNotBlank)
            }
        }
        return null
    }

    data class ModuleExcessWarning(
        val moduleId: String,
        val moduleTitle: String,
        val requiredCredits: Double,
        val earnedCredits: Double,
        val inProgressCredits: Double,
        val existingPlannedCredits: Double,
        val candidateCredits: Double,
        val excessCredits: Double,
        val alreadyPassed: Boolean
    ) {
        fun formatSummary(): String = buildString {
            append("模块学分超选：《$moduleTitle》要求 ${"%.1f".format(requiredCredits)} 分，当前已修 ${"%.1f".format(earnedCredits)} 分")
            if (inProgressCredits > 0.01) append(" · 在修 ${"%.1f".format(inProgressCredits)} 分")
            if (existingPlannedCredits > 0.01) append(" · 已选/预选 ${"%.1f".format(existingPlannedCredits)} 分")
            if (alreadyPassed) append("（该模块已达标）")
            append("，再选本课（${"%.1f".format(candidateCredits)} 分）将超出 ${"%.1f".format(excessCredits)} 分")
        }
    }

    data class SelectionCreditExcessCheck(
        val currentTotalCredits: Double,
        val projectedTotalCredits: Double,
        val maxCredits: Double?,
        val isTotalCreditBlocked: Boolean,
        val moduleExcess: ModuleExcessWarning?
    )

    /**
     * 统一评估单次选课 / 预选课是否超出「总学分上限（硬拦截）」与「所属培养方案模块学分（软提醒，覆盖已达标/在修已满模块）」。
     */
    fun evaluateSelectionCreditExcess(
        candidateCode: String,
        candidateName: String,
        candidateCredits: Double,
        candidateSubModule: String = "",
        candidateCollege: String = "",
        candidateTabId: String = "",
        candidateTabName: String = "",
        currentTotalCredits: Double,
        maxCredits: Double?,
        isSameCourseSwitch: Boolean = false,
        replacedCourseCredits: Double = 0.0,
        replacedCourseKeys: Set<String> = emptySet(),
        bundle: CachedFullPlanBundle? = null,
        existingPlanEntries: List<SandboxEntry> = emptyList(),
        existingSelectedCourses: List<SelectedCourseItem> = emptyList(),
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty(),
        studentGrade: String = ""
    ): SelectionCreditExcessCheck {
        val effReplaced = if (isSameCourseSwitch) replacedCourseCredits.coerceAtLeast(0.0) else 0.0
        val projectedTotal = (currentTotalCredits - effReplaced).coerceAtLeast(0.0) + candidateCredits.coerceAtLeast(0.0)
        val isBlocked = maxCredits != null && projectedTotal > maxCredits + 0.001

        val moduleWarning = run {
            if (bundle == null || bundle.progress.categories.isEmpty() || candidateCredits <= 0.001) return@run null
            val netDelta = (candidateCredits - effReplaced).coerceAtLeast(0.0)
            if (isSameCourseSwitch && netDelta <= 0.001) return@run null

            val allLeaves = collectLeafCreditCategories(bundle.progress.categories)
            if (allLeaves.isEmpty()) return@run null
            val parentNames = buildLeafParentNameMap(bundle.progress.categories)
            val ctxMap = buildLeafDisplayContext(bundle.progress.categories, rules)

            val targetLeaf = matchGapModuleForCourse(
                kcdm = candidateCode,
                kcmc = candidateName,
                subModule = candidateSubModule,
                academicCourses = bundle.flatCourses,
                leafCategories = allLeaves,
                coursesByCategory = bundle.progress.coursesByCategory,
                rules = rules,
                college = candidateCollege,
                tabId = candidateTabId,
                tabName = candidateTabName,
                parentNamesByLeafId = parentNames,
                studentGrade = studentGrade
            ) ?: return@run null

            if (targetLeaf.required <= 0.001) return@run null

            val inProgMap = computeInProgressCreditsByLeaf(bundle, listOf(targetLeaf))
            val inProgCredits = inProgMap[targetLeaf.id] ?: 0.0
            val inProgressKeys = HashSet<String>()
            (bundle.flatCourses.asSequence() + bundle.progress.coursesByCategory.values.asSequence().flatten())
                .filter { it.isInProgress }
                .forEach { ac ->
                    ac.code.trim().takeIf(String::isNotEmpty)?.let(inProgressKeys::add)
                    ac.name.trim().lowercase().takeIf(String::isNotEmpty)?.let(inProgressKeys::add)
                }
            val cleanCandCode = candidateCode.trim()
            val cleanCandName = candidateName.trim().lowercase()
            if ((cleanCandCode.isNotEmpty() && cleanCandCode in inProgressKeys) ||
                (cleanCandName.isNotEmpty() && cleanCandName in inProgressKeys)
            ) {
                // 本身已在修，不重复按新增学分警告
                return@run null
            }

            val dedupAdded = LinkedHashMap<String, Double>()
            fun maybeCountCourse(
                code: String,
                name: String,
                credits: Double,
                subMod: String,
                college: String,
                tabId: String,
                tabName: String,
                storedCatId: String
            ) {
                if (credits <= 0.001) return
                val cCode = code.trim()
                val cName = name.trim().lowercase()
                val key = cCode.ifBlank { cName }
                if (key.isEmpty()) return
                if ((cCode.isNotEmpty() && cCode in replacedCourseKeys) ||
                    (cName.isNotEmpty() && cName in replacedCourseKeys)
                ) {
                    return
                }
                if ((cCode.isNotEmpty() && cCode in inProgressKeys) ||
                    (cName.isNotEmpty() && cName in inProgressKeys)
                ) {
                    return
                }
                if (isSameCourseSwitch &&
                    ((cleanCandCode.isNotEmpty() && cCode == cleanCandCode) ||
                        (cleanCandName.isNotEmpty() && cName == cleanCandName))
                ) {
                    return
                }
                val resolvedId = matchGapModuleForCourse(
                    kcdm = cCode,
                    kcmc = name,
                    subModule = subMod,
                    academicCourses = bundle.flatCourses,
                    leafCategories = allLeaves,
                    coursesByCategory = bundle.progress.coursesByCategory,
                    rules = rules,
                    college = college,
                    tabId = tabId,
                    tabName = tabName,
                    parentNamesByLeafId = parentNames,
                    studentGrade = studentGrade
                )?.id ?: storedCatId
                if (resolvedId == targetLeaf.id) {
                    val prev = dedupAdded[key]
                    if (prev == null || credits > prev) dedupAdded[key] = credits
                }
            }

            for (sel in existingSelectedCourses) {
                val auth = authoritativeCatalog?.lookup(sel.courseId, sel.courseName)
                maybeCountCourse(
                    code = sel.courseId,
                    name = sel.courseName,
                    credits = sel.credit,
                    subMod = auth?.subModule.orEmpty(),
                    college = "",
                    tabId = auth?.tabId.orEmpty(),
                    tabName = auth?.tabName.orEmpty(),
                    storedCatId = ""
                )
            }
            for (entry in existingPlanEntries) {
                if (entry.actionType == EntryActionType.PRESET_KEEP ||
                    entry.status == EntryStatus.DROPPED ||
                    entry.status == EntryStatus.REPLACED_OUT
                ) {
                    continue
                }
                val auth = authoritativeCatalog?.lookup(entry.kcdm, entry.kcmc)
                maybeCountCourse(
                    code = entry.kcdm,
                    name = entry.kcmc,
                    credits = entry.xf,
                    subMod = auth?.subModule?.takeIf(String::isNotBlank) ?: entry.kclx,
                    college = entry.xy,
                    tabId = auth?.tabId?.takeIf(String::isNotBlank) ?: entry.categoryId,
                    tabName = auth?.tabName.orEmpty(),
                    storedCatId = entry.categoryNodeId
                )
            }

            val existingPlanned = dedupAdded.values.sum()
            val totalAfter = targetLeaf.earned + inProgCredits + existingPlanned + candidateCredits
            val excess = (totalAfter - targetLeaf.required).coerceAtLeast(0.0)
            if (targetLeaf.passed || totalAfter > targetLeaf.required + 0.001) {
                ModuleExcessWarning(
                    moduleId = targetLeaf.id,
                    moduleTitle = ctxMap[targetLeaf.id]?.first ?: targetLeaf.name,
                    requiredCredits = targetLeaf.required,
                    earnedCredits = targetLeaf.earned,
                    inProgressCredits = inProgCredits,
                    existingPlannedCredits = existingPlanned,
                    candidateCredits = candidateCredits,
                    excessCredits = if (excess > 0.001) excess else candidateCredits,
                    alreadyPassed = targetLeaf.passed
                )
            } else {
                null
            }
        }

        return SelectionCreditExcessCheck(
            currentTotalCredits = currentTotalCredits,
            projectedTotalCredits = projectedTotal,
            maxCredits = maxCredits,
            isTotalCreditBlocked = isBlocked,
            moduleExcess = moduleWarning
        )
    }

    /**
     * 按培养方案代码归属 / 预览权威二级模块 / 通识库归属 / 特例映射 / 2025+合并节点匹配对应的叶子缺口学分节点
     */
    fun matchGapModuleForCourse(
        kcdm: String,
        kcmc: String,
        subModule: String,
        academicCourses: List<AcademicCourse>,
        leafCategories: List<CreditCategory>,
        coursesByCategory: Map<String, List<AcademicCourse>> = emptyMap(),
        rules: SandboxRulesConfig = SandboxRulesConfig.empty(),
        college: String = "",
        tabId: String = "",
        tabName: String = "",
        parentNamesByLeafId: Map<String, String> = emptyMap(),
        studentGrade: String = ""
    ): CreditCategory? {
        if (leafCategories.isEmpty()) return null
        val code = kcdm.trim()
        val name = kcmc.trim()
        val allPlanCourses = if (coursesByCategory.isEmpty()) {
            academicCourses
        } else {
            academicCourses + coursesByCategory.values.flatten()
        }
        val ac = allPlanCourses.firstOrNull { code.isNotBlank() && it.code.trim() == code }
            ?: allPlanCourses.firstOrNull { name.isNotBlank() && it.name.trim().equals(name, ignoreCase = true) }
        if (ac != null) {
            leafCategories.firstOrNull {
                (ac.categoryId.isNotBlank() && it.id == ac.categoryId) ||
                    (ac.categoryName.isNotBlank() && it.name.equals(ac.categoryName, ignoreCase = true))
            }?.let { return it }
        }

        val isMilitary = isMilitaryCourseForGap(code, name, subModule, college)
        val isPe = isPeCourseForGap(code, name, subModule, college, tabId, tabName, rules)
        val labels = LinkedHashSet<String>()
        val trimmedSub = subModule.trim()
        val skipGenericMajorSub = isPe && (trimmedSub == "专业课程" || trimmedSub == "学科基础课程")
        if (trimmedSub.isNotEmpty() && !skipGenericMajorSub) {
            labels.add(trimmedSub)
        }
        CourseCatalogService.getAffiliation(code, name).trim().takeIf(String::isNotEmpty)?.let(labels::add)
        val specialMapping = effectiveSpecialInProgressMappings(rules).firstOrNull { m ->
            (code.isNotEmpty() && m.courseCodes.any { it.trim().equals(code, ignoreCase = true) }) ||
                (name.isNotEmpty() && m.nameKeywords.any { kw -> kw.isNotBlank() && name.contains(kw, ignoreCase = true) })
        }
        specialMapping?.targetAffiliation?.trim()?.takeIf(String::isNotEmpty)?.let(labels::add)
        CourseCatalogService.heuristicAffiliation(code, name).trim().takeIf(String::isNotEmpty)?.let(labels::add)
        if (isPe || isMilitary) {
            labels.add("通识-军体类")
        }
        for (label in labels) {
            val matched = leafCategories.filter { matchesModuleLabel(label, it.name) }
            pickBestGapCandidate(
                label = label,
                kcdm = code,
                isPe = isPe,
                isMilitary = isMilitary,
                candidates = matched,
                academicCourses = academicCourses,
                coursesByCategory = coursesByCategory,
                rules = rules
            )?.let { return it }
        }

        // 2025 级及以后培养方案合并节点兜底（如 人文经典/全球视野/科学探索 -> 通识/综合素养 · 其他）
        val gradeYear = parseGradeYear(studentGrade)
        for (alias in effectiveMergedGeneralAliases(rules)) {
            if (alias.minGrade > 0 && gradeYear != null && gradeYear < alias.minGrade) {
                continue
            }
            val hitsSource = labels.any { lbl ->
                alias.sourceModules.any { src -> matchesModuleLabel(lbl, src) }
            }
            if (!hitsSource) continue
            val fallbackCandidates = leafCategories.filter { leaf ->
                if (!leaf.name.contains(alias.targetLeafKeyword, ignoreCase = true)) {
                    false
                } else {
                    val parentStr = parentNamesByLeafId[leaf.id].orEmpty()
                    if (parentStr.isNotBlank() && alias.parentKeywords.isNotEmpty()) {
                        val combined = "$parentStr ${leaf.name}"
                        alias.parentKeywords.any { kw -> kw.isNotBlank() && combined.contains(kw, ignoreCase = true) }
                    } else {
                        !leaf.name.contains("专业") && !leaf.name.contains("实践")
                    }
                }
            }
            pickBestGapCandidate(
                label = alias.targetLeafKeyword,
                kcdm = code,
                isPe = false,
                isMilitary = false,
                candidates = fallbackCandidates,
                academicCourses = academicCourses,
                coursesByCategory = coursesByCategory,
                rules = rules
            )?.let { return it }
        }
        return null
    }

    /**
     * 结合培养方案「在修」学分与沙盘方案中未删除、未退选、非预置保底的拟选课程，实时计算各缺口模块的剩余/超选学分
     */
    fun computeModuleGapProgress(
        plan: SandboxPlan,
        bundle: CachedFullPlanBundle?,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty(),
        studentGrade: String = ""
    ): List<ModuleGapProgress> {
        if (bundle == null || bundle.progress.categories.isEmpty()) return emptyList()
        val allLeaves = collectLeafCreditCategories(bundle.progress.categories)
        val rawIncomplete = allLeaves.filter { !it.passed && it.missing > 0.01 }
        if (rawIncomplete.isEmpty()) return emptyList()

        val parentNamesByLeafId = buildLeafParentNameMap(bundle.progress.categories)
        val inProgressMap = computeInProgressCreditsByLeaf(bundle, rawIncomplete)
        val inProgressCodes = HashSet<String>()
        bundle.flatCourses.asSequence()
            .filter { it.isInProgress && it.code.isNotBlank() }
            .forEach { inProgressCodes.add(it.code.trim()) }
        bundle.progress.coursesByCategory.values.asSequence()
            .flatten()
            .filter { it.isInProgress && it.code.isNotBlank() }
            .forEach { inProgressCodes.add(it.code.trim()) }

        val leafById = rawIncomplete.associateBy { it.id }
        val creditsByLeafId = LinkedHashMap<String, Double>()
        val activeActionEntries = plan.entries.filter {
            it.actionType != EntryActionType.PRESET_KEEP &&
                it.status != EntryStatus.DROPPED &&
                it.status != EntryStatus.REPLACED_OUT &&
                (it.kcdm.isBlank() || it.kcdm.trim() !in inProgressCodes)
        }
        for (entry in activeActionEntries) {
            val auth = authoritativeCatalog?.lookup(entry.kcdm, entry.kcmc)
            val storedLeaf = entry.categoryNodeId.takeIf { it.isNotBlank() }?.let { leafById[it] }
            val effectiveSubModule = auth?.subModule?.takeIf { it.isNotBlank() } ?: entry.kclx
            val effectiveTabId = auth?.tabId?.takeIf { it.isNotBlank() } ?: entry.categoryId
            val effectiveTabName = auth?.tabName.orEmpty()
            val isPe = isPeCourseForGap(
                kcdm = entry.kcdm,
                kcmc = entry.kcmc,
                subModule = effectiveSubModule,
                college = entry.xy,
                tabId = effectiveTabId,
                tabName = effectiveTabName,
                rules = rules
            )
            val isMilitary = isMilitaryCourseForGap(
                kcdm = entry.kcdm,
                kcmc = entry.kcmc,
                subModule = effectiveSubModule,
                college = entry.xy
            )
            val shouldPreferFresh = storedLeaf == null ||
                isPe ||
                isMilitary ||
                isExactPlanCourseMatch(entry.kcdm, entry.kcmc, bundle.flatCourses, bundle.progress.coursesByCategory) ||
                hasNumberedSiblingLeaf(storedLeaf, allLeaves)
            val matchedLeaf = if (shouldPreferFresh) {
                val fresh = matchGapModuleForCourse(
                    kcdm = entry.kcdm,
                    kcmc = entry.kcmc,
                    subModule = effectiveSubModule,
                    academicCourses = bundle.flatCourses,
                    leafCategories = allLeaves,
                    coursesByCategory = bundle.progress.coursesByCategory,
                    rules = rules,
                    college = entry.xy,
                    tabId = effectiveTabId,
                    tabName = effectiveTabName,
                    parentNamesByLeafId = parentNamesByLeafId,
                    studentGrade = studentGrade
                )
                val projected = fresh?.let { leafById[it.id] }
                when {
                    projected != null -> projected
                    isPe || isMilitary -> null
                    else -> storedLeaf
                }
            } else {
                storedLeaf
            }
            if (matchedLeaf != null) {
                creditsByLeafId[matchedLeaf.id] = (creditsByLeafId[matchedLeaf.id] ?: 0.0) + entry.xf
            }
        }

        val ctxMap = buildLeafDisplayContext(bundle.progress.categories, rules)
        return rawIncomplete.mapNotNull { cat ->
            val inProg = inProgressMap[cat.id] ?: 0.0
            val effMissing = (cat.required - cat.earned - inProg).coerceAtLeast(0.0)
            val added = creditsByLeafId[cat.id] ?: 0.0
            if (effMissing <= 0.01 && added <= 0.01) {
                null
            } else {
                val ctxPair = ctxMap[cat.id]
                ModuleGapProgress(
                    category = cat,
                    sandboxAddedCredits = added,
                    remainingGapCredits = (effMissing - added).coerceAtLeast(0.0),
                    excessCredits = (added - effMissing).coerceAtLeast(0.0),
                    inProgressCredits = inProg,
                    effectiveMissingCredits = effMissing,
                    displayTitle = ctxPair?.first ?: cat.name,
                    isSelectablePool = ctxPair?.second ?: true
                )
            }
        }.sortedWith(
            compareByDescending<ModuleGapProgress> { it.isSelectablePool }
                .thenByDescending { !it.isSatisfied }
                .thenByDescending { it.effectiveMissingCredits }
                .thenByDescending { it.excessCredits }
        )
    }

    fun findGapForModuleName(
        moduleName: String,
        gapList: List<ModuleGapProgress>,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): ModuleGapProgress? {
        if (moduleName.isBlank() || gapList.isEmpty()) return null
        val isPe = moduleName.contains("体育")
        val isMilitary = moduleName.contains("军事") || moduleName.contains("军训")
        var matches = gapList.filter { matchesModuleLabel(moduleName, it.category.name) }
        if (matches.isEmpty() && (isPe || isMilitary)) {
            matches = gapList.filter { it.category.name.contains("军体") }
        }
        if (isPe) {
            matches = matches.filter { extractTrailingModuleNumber(it.category.name) != 1 }
            return matches.sortedWith(
                compareByDescending<ModuleGapProgress> {
                    extractTrailingModuleNumber(it.category.name) == 2 || it.category.name.contains("体育")
                }.thenByDescending { !it.isSatisfied }
            ).firstOrNull()
        }
        if (isMilitary) {
            matches = matches.filter { extractTrailingModuleNumber(it.category.name) != 2 }
            return matches.sortedWith(
                compareByDescending<ModuleGapProgress> {
                    extractTrailingModuleNumber(it.category.name) == 1
                }.thenByDescending { !it.isSatisfied }
            ).firstOrNull()
        }
        if (matches.isEmpty()) {
            for (alias in effectiveMergedGeneralAliases(rules)) {
                val hitsSource = alias.sourceModules.any { src -> matchesModuleLabel(moduleName, src) }
                if (!hitsSource) continue
                matches = gapList.filter { gap ->
                    if (!gap.category.name.contains(alias.targetLeafKeyword, ignoreCase = true)) {
                        false
                    } else {
                        val combined = "${gap.displayTitle} ${gap.category.name}"
                        alias.parentKeywords.isEmpty() ||
                            alias.parentKeywords.any { kw -> kw.isNotBlank() && combined.contains(kw, ignoreCase = true) }
                    }
                }
                if (matches.isNotEmpty()) break
            }
        }
        return matches.sortedByDescending { !it.isSatisfied }.firstOrNull()
    }

    /**
     * 模拟将某预置课程 (PRESET_KEEP / REPLACED_OUT) 换选为新的教学班
     */
    fun applyPresetSwitch(
        plan: SandboxPlan,
        presetEntry: SandboxEntry,
        newCandidate: MergedSchoolCourse,
        inferredCampus: String
    ): SandboxEntry {
        // 移除此前针对该预置班建立的任何旧 SWITCH 条目
        val targetId = presetEntry.jxbId.ifBlank { presetEntry.effectiveKey }
        plan.entries.removeAll {
            it.actionType == EntryActionType.SWITCH &&
                (it.replaceTargetJxbId == targetId || it.replaceTargetBjdm == presetEntry.bjdm)
        }

        // 原预置班标记为虚线释放态 REPLACED_OUT
        presetEntry.status = EntryStatus.REPLACED_OUT

        val switchEntry = SandboxEntry.fromMergedSchoolCourse(
            course = newCandidate,
            categoryNodeId = presetEntry.categoryNodeId,
            inferredCampus = inferredCampus,
            actionType = EntryActionType.SWITCH,
            replaceTargetJxbId = presetEntry.jxbId.ifBlank { presetEntry.effectiveKey },
            replaceTargetBjdm = presetEntry.bjdm,
            replaceTargetCourseName = presetEntry.kcmc,
            priority = (plan.pendingActionEntries().maxOfOrNull { it.priority } ?: 0) + 1
        )
        plan.entries.add(switchEntry)
        return switchEntry
    }

    /**
     * 撤销针对某个原预置班的模拟换班，恢复其保底占用状态
     */
    fun revertPresetSwitch(plan: SandboxPlan, switchOrPresetEntry: SandboxEntry) {
        if (switchOrPresetEntry.actionType == EntryActionType.SWITCH) {
            plan.entries.removeAll { it.id == switchOrPresetEntry.id }
            val orig = plan.entries.firstOrNull {
                it.actionType == EntryActionType.PRESET_KEEP &&
                    ((switchOrPresetEntry.replaceTargetJxbId.isNotBlank() && it.jxbId == switchOrPresetEntry.replaceTargetJxbId) ||
                        (switchOrPresetEntry.replaceTargetBjdm.isNotBlank() && it.bjdm == switchOrPresetEntry.replaceTargetBjdm))
            }
            orig?.status = EntryStatus.PENDING
        } else if (switchOrPresetEntry.actionType == EntryActionType.PRESET_KEEP) {
            val targetId = switchOrPresetEntry.jxbId.ifBlank { switchOrPresetEntry.effectiveKey }
            plan.entries.removeAll {
                it.actionType == EntryActionType.SWITCH &&
                    (it.replaceTargetJxbId == targetId ||
                        (switchOrPresetEntry.bjdm.isNotBlank() && it.replaceTargetBjdm == switchOrPresetEntry.bjdm))
            }
            switchOrPresetEntry.status = EntryStatus.PENDING
        }
    }

    /**
     * 构造一键提交前的双区隔离预检清单（安全新增区 vs 换班风险区）
     */
    fun buildSubmitPreview(plan: SandboxPlan): SubmitSectionPreview {
        val activePending = plan.entries.filter {
            it.actionType != EntryActionType.PRESET_KEEP &&
                it.status in setOf(
                    EntryStatus.PENDING,
                    EntryStatus.FAILED,
                    EntryStatus.MISMATCH,
                    EntryStatus.CONFLICT,
                    EntryStatus.ROLLED_BACK
                )
        }.sortedBy { it.priority }

        val addTasks = activePending.filter { it.actionType == EntryActionType.ADD }
        val switchTasks = activePending.filter { it.actionType == EntryActionType.SWITCH }
        val presetKeepCount = plan.entries.count {
            it.actionType == EntryActionType.PRESET_KEEP && it.status != EntryStatus.REPLACED_OUT
        }

        val replacedPresets = plan.entries.filter {
            it.actionType == EntryActionType.PRESET_KEEP && it.status == EntryStatus.REPLACED_OUT
        }
        val notes = mutableListOf<String>()
        for (add in addTasks) {
            val depConflicts = findSandboxConflicts(
                candidateSlots = add.slots,
                excludeEntryIds = setOf(add.id),
                planEntries = replacedPresets,
                candidateIsShortSemester = isShortSemesterEntry(add)
            )
            for (dc in depConflicts) {
                notes.add("《${add.kcmc}》依赖先完成《${dc.conflictCourseName}》换班才能释放该时段")
            }
        }

        return SubmitSectionPreview(
            safeAddTasks = addTasks,
            riskSwitchTasks = switchTasks,
            presetKeepCount = presetKeepCount,
            conditionalDependencyNotes = notes.distinct()
        )
    }

    fun matchesTeacherName(entryTeacher: String, serverTeacherInfo: String): Boolean {
        val raw = entryTeacher.trim()
        if (raw.isEmpty() || serverTeacherInfo.isBlank()) return false
        if (serverTeacherInfo.contains(raw, ignoreCase = true)) return true
        val tokens = raw.split(Regex("[,，、/\\s]+"))
            .map { it.replace(Regex("[（(].*?[)）]"), "").trim() }
            .filter { it.length >= 2 }
        return tokens.isNotEmpty() && tokens.any { serverTeacherInfo.contains(it, ignoreCase = true) }
    }

    fun matchesScheduleSlots(entry: SandboxEntry, scheduleTime: String): Boolean {
        if (scheduleTime.isBlank() || entry.slots.isEmpty()) return false
        return entry.slots.all { slot ->
            val dayMatch = scheduleTime.contains(slot.formattedDayOfWeek) ||
                scheduleTime.contains(slot.formattedDayOfWeek.replace("周", "星期"))
            val secPattern = if (slot.jccd > 1) "${slot.jc}-${slot.endSection}" else "${slot.jc}"
            dayMatch && scheduleTime.contains(secPattern)
        }
    }

    /**
     * 全校课表条目与选课接口教学班多维度评分匹配（满分 100）
     */
    fun calculateTeachingClassMatchScore(entry: SandboxEntry, teachingClass: TeachingClass): Int {
        if (!entry.isFuzzyIntent && entry.jxbId.isNotBlank() && teachingClass.jxbId == entry.jxbId) {
            return 100
        }

        var score = 0
        val bjdm = entry.bjdm.trim()
        val jxbmc = teachingClass.className.trim()

        val teacherMatched = matchesTeacherName(entry.lsmc, teachingClass.teacherInfo)
        val scheduleMatched = matchesScheduleSlots(entry, teachingClass.scheduleTime)
        val loc = entry.location.trim()
        val tcLoc = teachingClass.location.trim()
        val entryLocMeaningful = loc.isNotEmpty() && !loc.contains("待定")
        val tcLocMeaningful = tcLoc.isNotEmpty() && tcLoc != "--" && !tcLoc.contains("待定")
        val locationMatched = entryLocMeaningful && tcLocMeaningful &&
            (tcLoc.contains(loc, ignoreCase = true) || loc.contains(tcLoc, ignoreCase = true))
        val locationContradicts = entryLocMeaningful && tcLocMeaningful && !locationMatched

        // 1. 班级代码（最高 50 分）；若服务端未返回 jxbmc，则用“教师+时段且地点不冲突”做等价补分
        if (bjdm.isNotEmpty() && jxbmc.isNotEmpty()) {
            if (bjdm.equals(jxbmc, ignoreCase = true)) {
                score += 50
            } else {
                val bjSuffix = bjdm.substringAfterLast("-", "")
                val jxbSuffix = jxbmc.substringAfterLast("-", teachingClass.jxbbh)
                if (bjSuffix.isNotEmpty() && jxbSuffix.isNotEmpty() && bjSuffix == jxbSuffix) {
                    score += 35
                }
            }
        } else if (jxbmc.isEmpty() && teacherMatched && scheduleMatched && !locationContradicts) {
            score += 40
        }

        // 2. 教师姓名（25 分）
        if (teacherMatched) {
            score += 25
        }

        // 3. 上课时间匹配（15 分）
        if (scheduleMatched) {
            score += 15
        }

        // 4. 教室地点（10 分）
        if (locationMatched) {
            score += 10
        }

        return score.coerceAtMost(100)
    }

    /**
     * 从全校课表筛选同课程代码下的可换选替代教学班
     */
    fun findAlternativeSections(
        currentEntry: SandboxEntry,
        allSchoolCourses: List<MergedSchoolCourse>
    ): List<MergedSchoolCourse> {
        if (currentEntry.kcdm.isBlank()) return emptyList()
        return allSchoolCourses.filter { c ->
            c.kcdm == currentEntry.kcdm &&
                (currentEntry.bjdm.isBlank() || (c.bjmc != currentEntry.bjdm && c.bjdm != currentEntry.bjdm))
        }.sortedBy { it.bjmc.ifBlank { it.bjdm } }
    }

    /**
     * 离线快照兜底：当快照尚未采集某门课程的教学班详情时，按课程代码/名称从全校课表合成只读教学班列表
     */
    fun synthesizeClassesFromSchoolCourses(
        course: SelectionCourse,
        schoolCourses: List<MergedSchoolCourse>
    ): List<TeachingClass> {
        if (schoolCourses.isEmpty()) return emptyList()
        val code = course.courseId.trim()
        val name = course.courseName.trim()
        val matched = schoolCourses.filter { sc ->
            (code.isNotEmpty() && sc.kcdm.trim() == code) ||
                (code.isEmpty() && name.isNotEmpty() && sc.kcmc.trim() == name)
        }
        return matched.map { sc ->
            val clsName = sc.bjmc.ifBlank { sc.bjdm }
            val jxbbh = clsName.substringAfterLast("-", "")
                .takeIf { it.length in 1..3 && it.all(Char::isDigit) }
                .orEmpty()
            val teacherInfo = "${sc.lsgh.trim()}/${sc.lsmc.ifBlank { "待定" }}/${sc.lszc.trim()}"
            val scheduleTime = sc.slots.joinToString("; ") { slot ->
                val dayText = when (slot.zj) {
                    1 -> "周一"
                    2 -> "周二"
                    3 -> "周三"
                    4 -> "周四"
                    5 -> "周五"
                    6 -> "周六"
                    7 -> "周日"
                    else -> "周${slot.zj}"
                }
                val secText = if (slot.jccd > 1) "${slot.jc}-${slot.jc + slot.jccd - 1}节" else "${slot.jc}节"
                val weekText = slot.formattedWeeks
                    .ifBlank { slot.zc.trim().trimEnd(',') }
                    .ifBlank { "${slot.qsz}-${slot.jsz}周" }
                "$dayText$secText{$weekText}"
            }
            val locations = sc.slots.map { it.jsdd.trim() }.filter { it.isNotEmpty() }.distinct()
            TeachingClass(
                jxbId = clsName.ifBlank { "${code}_${sc.lsmc}" },
                doJxbId = "",
                className = clsName,
                jxbbh = jxbbh,
                teacherInfo = teacherInfo,
                scheduleTime = scheduleTime,
                location = locations.joinToString(" / ").ifBlank { "地点待定" },
                campus = inferCourseCampus(sc),
                capacity = 0,
                selectedCount = 0,
                remainingCapacity = 0,
                credit = course.credit,
                collegeName = sc.xy.ifBlank { course.collegeName },
                teachingMode = "全校课表补充"
            )
        }.sortedWith(
            compareBy<TeachingClass> { it.jxbbh.toIntOrNull() ?: Int.MAX_VALUE }
                .thenBy { it.className }
        )
    }
}

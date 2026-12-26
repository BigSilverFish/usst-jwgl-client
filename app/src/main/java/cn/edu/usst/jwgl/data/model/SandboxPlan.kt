package cn.edu.usst.jwgl.data.model

import java.io.Serializable
import java.util.UUID

/**
 * 选课沙盘的时间段轻量化模型（用于本地持久化、课表预览与冲突检测）
 */
data class SandboxSlot(
    val zj: Int,                      // 星期 1..7
    val jc: Int,                      // 开始节次 1..13
    val jccd: Int,                    // 连续节数
    val classTimeBegin: String = "",
    val classTimeEnd: String = "",
    val jsdd: String = "",            // 教室地点
    val jsbh: String = "",
    val qsz: Int = 1,
    val jsz: Int = 18,
    val zc: String = "",
    val weekList: List<Int> = emptyList()
) : Serializable {

    val endSection: Int
        get() = (jc + jccd - 1).coerceAtLeast(jc)

    val formattedDayOfWeek: String
        get() = when (zj) {
            1 -> "周一"
            2 -> "周二"
            3 -> "周三"
            4 -> "周四"
            5 -> "周五"
            6 -> "周六"
            7, 0 -> "周日"
            else -> "周$zj"
        }

    val formattedSections: String
        get() = if (jccd > 1) "第${jc}-${jc + jccd - 1}节" else "第${jc}节"

    val formattedWeeks: String
        get() {
            if (weekList.isNotEmpty()) {
                val sorted = weekList.sorted()
                val minW = sorted.first()
                val maxW = sorted.last()
                val isConsecutive = sorted.size == (maxW - minW + 1)
                val isStep2 = sorted.size > 1 && sorted.zipWithNext().all { (a, b) -> b - a == 2 }
                val isAllOdd = isStep2 && sorted.all { it % 2 != 0 }
                val isAllEven = isStep2 && sorted.all { it % 2 == 0 }
                return when {
                    isConsecutive -> if (minW == maxW) "${minW}周" else "${minW}-${maxW}周"
                    isAllOdd -> "${minW}-${maxW}周(单周)"
                    isAllEven -> "${minW}-${maxW}周(双周)"
                    else -> "${minW}-${maxW}周(共${sorted.size}周)"
                }
            }
            return if (qsz > 0 && jsz >= qsz) {
                if (qsz == jsz) "${qsz}周" else "${qsz}-${jsz}周"
            } else {
                "全学期"
            }
        }

    val formattedTime: String
        get() = CourseTimeSlot.formatSlotTime(jc, jccd, classTimeBegin, classTimeEnd, isLegacy12Node = false)

    fun effectiveWeeks(maxWeek: Int = 20): List<Int> {
        if (weekList.isNotEmpty()) return weekList
        if (qsz in 1..30 && jsz >= qsz) return (qsz..jsz).toList()
        return emptyList()
    }

    companion object {
        fun fromCourseTimeSlot(slot: CourseTimeSlot): SandboxSlot {
            val endSec = if (slot.jccd > 1) slot.jc + slot.jccd - 1 else slot.jc
            val normalizedBegin = CourseTimeSlot.normalizeTimeHHmm(slot.classTimeBegin)
            val normalizedEnd = CourseTimeSlot.normalizeTimeHHmm(slot.classTimeEnd)
            val begin = if (slot.isLegacy12Node) {
                CourseTimeSlot.getStandardStartTime(slot.jc, isLegacy12Node = true).ifEmpty { normalizedBegin }
            } else {
                normalizedBegin
            }
            val end = if (slot.isLegacy12Node) {
                CourseTimeSlot.getStandardEndTime(endSec, isLegacy12Node = true).ifEmpty { normalizedEnd }
            } else {
                normalizedEnd
            }
            return SandboxSlot(
                zj = slot.zj,
                jc = slot.jc,
                jccd = slot.jccd,
                classTimeBegin = begin,
                classTimeEnd = end,
                jsdd = slot.jsdd,
                jsbh = slot.jsbh,
                qsz = slot.qsz,
                jsz = slot.jsz,
                zc = slot.zc,
                weekList = slot.weekList
            )
        }

        private fun parseWeeksToken(rawWeeks: String): Triple<Int, Int, List<Int>> {
            val cleaned = rawWeeks.trim()
            if (cleaned.isEmpty()) return Triple(0, 0, emptyList())
            val isOdd = cleaned.contains("单")
            val isEven = cleaned.contains("双")
            val isShortTerm = cleaned.contains("短") || cleaned.contains("夏季")
            val weekNums = mutableSetOf<Int>()
            val rangeRegex = Regex("""(\d{1,2})\s*[-~至]\s*(\d{1,2})""")
            val ranges = rangeRegex.findAll(cleaned).toList()
            if (ranges.isNotEmpty()) {
                for (m in ranges) {
                    val s = m.groupValues[1].toIntOrNull() ?: continue
                    val e = m.groupValues[2].toIntOrNull() ?: continue
                    for (w in s..e.coerceAtLeast(s)) {
                        if (isOdd && w % 2 == 0) continue
                        if (isEven && w % 2 != 0) continue
                        val mapped = if (isShortTerm && w in 1..6) 18 + w else w
                        if (mapped in 1..30) weekNums.add(mapped)
                    }
                }
            } else {
                Regex("""\d{1,2}""").findAll(cleaned).forEach { m ->
                    val raw = m.value.toIntOrNull() ?: return@forEach
                    val mapped = if (isShortTerm && raw in 1..6) 18 + raw else raw
                    if (mapped in 1..30) weekNums.add(mapped)
                }
            }
            if (weekNums.isEmpty() && isShortTerm) {
                return Triple(19, 20, listOf(19, 20))
            }
            val sorted = weekNums.sorted()
            return if (sorted.isNotEmpty()) {
                Triple(sorted.first(), sorted.last(), sorted)
            } else {
                Triple(0, 0, emptyList())
            }
        }

        /**
         * 解析正方选课接口的上课时段字符串（如 "周一第1-2节{1-16周};周三第3-4节{1-16周(单)}"）
         */
        fun parseFromSelectionSchedule(scheduleTime: String, location: String = ""): List<SandboxSlot> {
            val brRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
            val raw = brRegex.replace(scheduleTime, ";").trim()
            if (raw.isEmpty()) return emptyList()
            val cleanLoc = brRegex.replace(location, ";")
            val locParts = cleanLoc.split(Regex("[;；\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
            val slotRegex = Regex(
                """(?:星期|周)([一二三四五六日天])\s*第?(\d{1,2}(?:-\d{1,2})?(?:[,，、]\d{1,2}(?:-\d{1,2})?)*)节?\s*(?:[\{（(\[【]([^\}）)\]】]+)[\}）)\]】]|((?:短学期|短|夏季)?第?\d{1,2}(?:\s*[-~至]\s*\d{1,2})?周(?:\s*[（(][单双短][）)])?))?"""
            )
            val matches = slotRegex.findAll(raw).toList()
            val slots = mutableListOf<SandboxSlot>()
            matches.forEachIndexed { idx, m ->
                val day = when (m.groupValues[1]) {
                    "一" -> 1; "二" -> 2; "三" -> 3; "四" -> 4
                    "五" -> 5; "六" -> 6; "日", "天" -> 7
                    else -> return@forEachIndexed
                }
                val secToken = m.groupValues[2].trim()
                val rawWeeks = m.groupValues[3].ifBlank { m.groupValues[4] }
                val (qsz, jsz, weekList) = parseWeeksToken(rawWeeks)
                val jsdd = locParts.getOrNull(idx) ?: locParts.firstOrNull().orEmpty()
                val secRanges = secToken.split(Regex("[,，、]+")).map { it.trim() }.filter { it.isNotEmpty() }
                for (rangeStr in secRanges) {
                    val secParts = rangeStr.split("-")
                    val startSec = secParts.firstOrNull()?.toIntOrNull() ?: continue
                    val endSec = secParts.getOrNull(1)?.toIntOrNull() ?: startSec
                    val jccd = (endSec - startSec + 1).coerceIn(1, 12)
                    slots.add(
                        SandboxSlot(
                            zj = day,
                            jc = startSec,
                            jccd = jccd,
                            jsdd = jsdd,
                            qsz = qsz,
                            jsz = jsz,
                            zc = rawWeeks,
                            weekList = weekList
                        )
                    )
                }
            }
            return slots
        }
    }
}

enum class EntrySource {
    SCHOOL_SCHEDULE,    // 从全校课表（LappClient）选入
    SELECTION_API,      // 从选课接口（CourseSelectionService）选入
    PRESET_TIMETABLE    // 来自教务处下学期预置个人课表（xskbcx）
}

enum class EntryActionType {
    ADD,                // 纯新增选课（安全区）
    PRESET_KEEP,        // 教务预置保底课程（保留不提交，默认参与底图碰撞）
    SWITCH              // 预置课换班：先退 replaceTargetJxbId 再选当前新班（高风险隔离区）
}

enum class EntryStatus {
    PENDING,            // 待提交（PRESET_KEEP 默认跳过提交）
    REPLACED_OUT,       // 原预置班已被沙盘中某条 SWITCH 选中替换（虚线释放）
    SUBMITTING,         // 提交中
    SUCCESS,            // 选课/换班成功
    FAILED,             // 选课失败（人满/网络等）
    ROLLED_BACK,        // SWITCH 退旧成功但抢新失败，已自动抢回原预置班
    CONFLICT,           // 与已成功课程或未释放成功的原预置班冲突，跳过
    MISMATCH,           // 锁班受限 / 开放池中未找到匹配班级
    DROPPED             // 已退选
}

/**
 * 选课沙盘中的一门课程条目
 */
data class SandboxEntry(
    val id: String = UUID.randomUUID().toString(),
    val kcmc: String,
    val kcdm: String,
    val bjdm: String = "",                      // 班级代码/名称，如 "(2026-2027-2)-15004960-15"
    val kclx: String = "",
    val xf: Double = 0.0,
    val lsmc: String = "",
    val xy: String = "",
    val slots: List<SandboxSlot> = emptyList(),
    val scheduleTimeText: String = "",
    val location: String = "",
    val categoryNodeId: String = "",            // 培养方案学分树节点ID（用于学分缺口实时联动）
    val campusName: String = "",

    // 选课接口字段（do_jxb_id 仅在实时会话内使用，不跨轮次依赖）
    val jxbId: String = "",
    val doJxbId: String = "",
    val kchId: String = "",
    val categoryId: String = "",

    // 来源与动作类型
    val source: EntrySource = EntrySource.SCHOOL_SCHEDULE,
    val actionType: EntryActionType = EntryActionType.ADD,
    val replaceTargetJxbId: String = "",
    val replaceTargetBjdm: String = "",
    val replaceTargetCourseName: String = "",
    val isFuzzyIntent: Boolean = false,         // true = 体育等缺失地点/性别时的意向占位（时间+教师）

    // 状态与排序
    var priority: Int = 0,
    var status: EntryStatus = EntryStatus.PENDING,
    var submitResult: String? = null,
    var capacity: Int = 0,
    var selectedCount: Int = 0
) : Serializable {

    val effectiveKey: String
        get() = bjdm.ifBlank { jxbId.ifBlank { "${kcdm}_${lsmc}_${scheduleTimeText}" } }

    fun toCourseItems(colorIndex: Int = 0): List<CourseItem> {
        if (slots.isEmpty()) return emptyList()
        return slots.mapIndexed { idx, s ->
            CourseItem(
                id = "sb_${id}_$idx",
                name = kcmc.ifBlank { "未命名课程" },
                teacher = lsmc,
                classroom = s.jsdd.ifBlank { location.ifBlank { "待定" } },
                dayOfWeek = s.zj.coerceIn(1, 7),
                startSection = s.jc.coerceIn(1, 13),
                step = s.jccd.coerceIn(1, 8),
                rawSections = if (s.jccd > 1) "${s.jc}-${s.jc + s.jccd - 1}" else "${s.jc}",
                weeks = s.weekList,
                rawWeeks = s.formattedWeeks,
                credit = xf,
                courseType = kclx,
                colorIndex = colorIndex,
                courseCode = kcdm,
                examType = "",
                classCode = bjdm,
                jxbId = jxbId,
                kchId = kchId,
                kklxdm = categoryId,
                campusName = campusName
            )
        }
    }

    companion object {
        fun fromMergedSchoolCourse(
            course: MergedSchoolCourse,
            categoryNodeId: String = "",
            inferredCampus: String = "",
            actionType: EntryActionType = EntryActionType.ADD,
            replaceTargetJxbId: String = "",
            replaceTargetBjdm: String = "",
            replaceTargetCourseName: String = "",
            isFuzzyIntent: Boolean = false,
            priority: Int = 0,
            kchId: String = "",
            categoryId: String = ""
        ): SandboxEntry {
            val sandboxSlots = course.slots.map { SandboxSlot.fromCourseTimeSlot(it) }
            val scheduleText = sandboxSlots.joinToString("; ") {
                "${it.formattedDayOfWeek}${it.formattedSections}{${it.formattedWeeks}}"
            }
            val firstLoc = sandboxSlots.firstOrNull { it.jsdd.isNotBlank() }?.jsdd ?: ""
            return SandboxEntry(
                kcmc = course.kcmc,
                kcdm = course.kcdm,
                bjdm = course.bjmc.ifBlank { course.bjdm },
                kclx = course.kclx.ifBlank { course.category },
                xf = course.xf.toDoubleOrNull() ?: 0.0,
                lsmc = course.lsmc,
                xy = course.xy,
                slots = sandboxSlots,
                scheduleTimeText = scheduleText,
                location = firstLoc,
                categoryNodeId = categoryNodeId,
                campusName = inferredCampus,
                jxbId = "",
                doJxbId = "",
                kchId = kchId.ifBlank { course.kcdm },
                categoryId = categoryId,
                source = EntrySource.SCHOOL_SCHEDULE,
                actionType = actionType,
                replaceTargetJxbId = replaceTargetJxbId,
                replaceTargetBjdm = replaceTargetBjdm,
                replaceTargetCourseName = replaceTargetCourseName,
                isFuzzyIntent = isFuzzyIntent,
                priority = priority
            )
        }

        fun fromSelectionCourse(
            course: SelectionCourse,
            section: TeachingClass,
            tab: SelectionCategoryTab,
            actionType: EntryActionType = EntryActionType.ADD,
            replaceTargetJxbId: String = "",
            replaceTargetBjdm: String = "",
            replaceTargetCourseName: String = "",
            priority: Int = 0,
            categoryNodeId: String = ""
        ): SandboxEntry {
            val parsedSlots = SandboxSlot.parseFromSelectionSchedule(section.scheduleTime, section.location)
            val teacherClean = section.teacherInfo.split("/")
                .let { parts -> if (parts.size >= 2) parts[1].trim() else section.teacherInfo.trim() }
                .ifBlank { section.teacherInfo.trim() }
            return SandboxEntry(
                kcmc = course.courseName,
                kcdm = course.courseId,
                bjdm = section.className.ifBlank { section.jxbbh },
                kclx = course.courseTypeName.ifBlank { tab.name },
                xf = if (section.credit > 0.0) section.credit else course.credit,
                lsmc = teacherClean,
                xy = section.collegeName.ifBlank { course.collegeName },
                slots = parsedSlots,
                scheduleTimeText = section.scheduleTime,
                location = section.location,
                categoryNodeId = categoryNodeId,
                campusName = section.campus,
                jxbId = section.jxbId,
                doJxbId = "",
                kchId = course.courseUniqueId,
                categoryId = tab.id,
                source = EntrySource.SELECTION_API,
                actionType = actionType,
                replaceTargetJxbId = replaceTargetJxbId,
                replaceTargetBjdm = replaceTargetBjdm,
                replaceTargetCourseName = replaceTargetCourseName,
                isFuzzyIntent = false,
                priority = priority,
                capacity = section.capacity,
                selectedCount = section.selectedCount
            )
        }
    }
}

/**
 * 一份完整的选课沙盘方案
 */
data class SandboxPlan(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    val semesterCode: String,                   // 如 "2026-2027-2"
    val entries: MutableList<SandboxEntry> = mutableListOf(),
    var campusOverride: String? = null,         // 用户手动覆写的目标校区（null = 自动推断）
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis()
) : Serializable {

    fun activeDisplayEntries(): List<SandboxEntry> =
        entries.filter { it.status != EntryStatus.DROPPED }

    fun activeNonReplacedCredits(): Double =
        entries.filter {
            it.status != EntryStatus.DROPPED && it.status != EntryStatus.REPLACED_OUT
        }.sumOf { it.xf }

    fun pendingActionEntries(): List<SandboxEntry> =
        entries.filter {
            it.actionType != EntryActionType.PRESET_KEEP &&
                it.status != EntryStatus.DROPPED &&
                it.status != EntryStatus.REPLACED_OUT
        }.sortedBy { it.priority }
}

data class SandboxConflictInfo(
    val conflictEntryId: String,
    val conflictCourseName: String,
    val dayOfWeek: Int,
    val startSection: Int,
    val endSection: Int,
    val overlapWeeks: List<Int>,
    val isConditionalRelease: Boolean = false
) : Serializable {
    fun formatSummary(): String {
        val dayStr = when (dayOfWeek) {
            1 -> "周一"; 2 -> "周二"; 3 -> "周三"; 4 -> "周四"
            5 -> "周五"; 6 -> "周六"; 7 -> "周日"; else -> "周$dayOfWeek"
        }
        val secStr = if (startSection == endSection) "第${startSection}节" else "第${startSection}-${endSection}节"
        val wkStr = if (overlapWeeks.size <= 3) {
            overlapWeeks.joinToString(",") + "周"
        } else {
            "${overlapWeeks.first()}-${overlapWeeks.last()}周等${overlapWeeks.size}周"
        }
        val prefix = if (isConditionalRelease) "[依赖换班释放] " else ""
        return "${prefix}与《$conflictCourseName》在 $dayStr $secStr ($wkStr) 时间重叠"
    }
}

enum class WarningLevel { INFO, WARN }

enum class CandidatePlanRelation {
    NONE,                    // 尚未关联，可直接加入
    EXACT_ACTIVE,            // 本教学班已作为有效任务在沙盘方案中
    PRESET_EXACT_KEEP,       // 本教学班正是官方预置保底原班
    PRESET_REPLACED_OUT,     // 本教学班是已被拟换出的原预置班（可一键恢复）
    PRESET_OTHER_SECTION,    // 官方预置了同课其他班（点按钮可模拟换班）
    SAME_CODE_OTHER_ACTIVE   // 方案中已新增同代码其他教学班
}

data class SandboxAuditWarning(
    val level: WarningLevel,
    val code: String,
    val message: String
) : Serializable

data class SandboxAuditReport(
    val conflicts: List<SandboxConflictInfo>,
    val warnings: List<SandboxAuditWarning>,
    val inferredCampus: String,
    val isCrossCampus: Boolean,
    val isFuzzyPeCandidate: Boolean = false,
    val relation: CandidatePlanRelation = CandidatePlanRelation.NONE,
    val exactEntryId: String? = null,
    val presetTargetEntryId: String? = null
) : Serializable {
    val hasBlockingConflict: Boolean
        get() = conflicts.any { !it.isConditionalRelease }

    val hasAnyAlert: Boolean
        get() = conflicts.isNotEmpty() || warnings.isNotEmpty()
}

data class PlanCourseViewItem(
    val course: AcademicCourse,
    val availableSectionCount: Int = 0,
    val matchedSections: List<MergedSchoolCourse> = emptyList(),
    val isAlreadyInSandbox: Boolean = false,
    val isPresetInTimetable: Boolean = false,
    val ruleBadge: String = "",
    val softWarning: String = ""
) : Serializable

data class CategorizedPlanCourses(
    val plannedForTerm: List<PlanCourseViewItem> = emptyList(),
    val retakeOrMissed: List<PlanCourseViewItem> = emptyList(),
    val gapModules: List<CreditCategory> = emptyList(),
    val deferredOrOther: List<PlanCourseViewItem> = emptyList(),
    val filteredOutCount: Int = 0,
    val isBackedBySelectionCatalog: Boolean = false,
    val catalogRoundName: String = ""
) : Serializable

data class SubmitSectionPreview(
    val safeAddTasks: List<SandboxEntry> = emptyList(),
    val riskSwitchTasks: List<SandboxEntry> = emptyList(),
    val presetKeepCount: Int = 0,
    val conditionalDependencyNotes: List<String> = emptyList()
) : Serializable

/**
 * 选课沙盘全校开课四大正式选课对照分类
 */
enum class SandboxCourseCategory(val displayName: String, val shortBadge: String) {
    ALL("全部", "全部"),
    MAJOR_FOUNDATION("专业基础课", "专业基础"),
    GENERAL_EDUCATION("通识课程", "通识"),
    PHYSICAL_EDUCATION("体育课程", "体育"),
    RETAKE_STANDALONE("单开重修班", "单开重修"),
    OTHER("跨院/其他", "其他")
}

data class SchoolCourseClassification(
    val category: SandboxCourseCategory,
    val subModule: String = "",
    val badgeLabel: String = category.shortBadge,
    val isPersonalFailedCourse: Boolean = false,
    val isAuthoritative: Boolean = false
) : Serializable

/**
 * 预览期 / 实时选课拉取到的单门课程权威模块归属记录
 */
data class AuthoritativeCourseModule(
    val kcdm: String,
    val kchId: String = "",
    val kcmc: String = "",
    val tabId: String = "",
    val tabName: String = "",
    val subModule: String = "",
    val isRetake: Boolean = false,
    val credit: Double = 0.0
) : Serializable

/**
 * 当前学号本轮真实选课池权威模块索引（课程级聚合）
 */
data class AuthoritativeSelectionCatalog(
    val semesterCode: String = "",
    val roundName: String = "",
    val updatedAt: Long = 0L,
    val byCode: Map<String, AuthoritativeCourseModule> = emptyMap(),
    val byName: Map<String, AuthoritativeCourseModule> = emptyMap()
) : Serializable {
    val isNotEmpty: Boolean
        get() = byCode.isNotEmpty() || byName.isNotEmpty()

    fun lookup(kcdm: String, kcmc: String = ""): AuthoritativeCourseModule? {
        val code = kcdm.trim()
        if (code.isNotEmpty()) {
            byCode[code]?.let { return it }
        }
        val name = kcmc.trim()
        if (name.isNotEmpty()) {
            byName[name]?.let { return it }
        }
        return null
    }
}

/**
 * 结合沙盘拟选课程后的实时模块学分缺口进度
 */
data class ModuleGapProgress(
    val category: CreditCategory,
    val sandboxAddedCredits: Double,
    val remainingGapCredits: Double,
    val excessCredits: Double,
    val inProgressCredits: Double = 0.0,
    val effectiveMissingCredits: Double = (category.missing - inProgressCredits).coerceAtLeast(0.0),
    val displayTitle: String = category.name,
    val isSelectablePool: Boolean = true
) : Serializable {
    val isSatisfied: Boolean
        get() = remainingGapCredits <= 0.01

    val isOverSelected: Boolean
        get() = excessCredits > 0.01
}

/**
 * 选课预览 / 选课池离线只读快照（按学号 + 学期加密落盘，剥离会话令牌与提交票据 do_jxb_id）
 */
data class CachedSelectionPreviewSnapshot(
    val semesterCode: String = "",
    val xkxnm: String = "",
    val xkxqm: String = "",
    val roundName: String = "",
    val timeRange: String = "",
    val savedAt: Long = 0L,
    val categories: List<SelectionCategoryTab> = emptyList(),
    val colleges: List<SelectionFilterOption> = emptyList(),
    val attributions: List<SelectionFilterOption> = emptyList(),
    val coursesByTab: Map<String, List<SelectionCourse>> = emptyMap(),
    val classesByCourseId: Map<String, List<TeachingClass>> = emptyMap(),
    val selectedCourses: List<SelectedCourseItem> = emptyList()
) : Serializable {

    val isUsable: Boolean
        get() = categories.isNotEmpty() && coursesByTab.values.any { it.isNotEmpty() }

    fun isValidFor(
        targetSemester: String,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = 14L * 24 * 3600 * 1000L
    ): Boolean {
        if (!isUsable) return false
        if (targetSemester.isNotBlank() && semesterCode.isNotBlank() && semesterCode != targetSemester) {
            return false
        }
        if (savedAt <= 0L) return false
        val age = nowMs - savedAt
        return age in 0L..maxAgeMs
    }

    fun toOfflineSelectionContext(): SelectionContext = SelectionContext(
        xkxnm = xkxnm,
        xkxqm = xkxqm,
        roundName = roundName,
        timeRange = timeRange,
        indexParams = emptyMap(),
        categories = categories,
        collegeOptions = colleges,
        affiliationOptions = attributions
    )

    fun sanitizedForStorage(): CachedSelectionPreviewSnapshot {
        val strippedClasses = classesByCourseId.mapValues { (_, list) ->
            list.map { tc ->
                if (tc.doJxbId.isNotEmpty()) tc.copy(doJxbId = "") else tc
            }
        }
        return copy(classesByCourseId = strippedClasses)
    }
}

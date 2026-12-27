package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.TeachingClass

enum class LiveCourseVisualStatus {
    NONE,
    SELECTED,
    PRESELECTED,
    PRESWITCH
}

enum class LiveClassVisualStatus {
    NONE,
    SELECTED,
    PRESELECTED,
    PRESWITCH
}

enum class LiveClassSmartActionType {
    DROP,              // 退选
    SANDBOX_PRESELECT, // 预选 / ✓ 已预选
    SANDBOX_PRESWITCH, // 预换 / ✓ 已预换
    LIVE_SELECT,       // 选课
    LIVE_TRY_SELECT,   // 试选
    LIVE_SWITCH        // 换选
}

data class LiveClassSmartAction(
    val type: LiveClassSmartActionType,
    val label: String
)

data class LiveSelectionSummary(
    val selectedCount: Int,
    val selectedCredits: Double,
    val preselectCount: Int,
    val preselectCredits: Double,
    val preswitchCount: Int,
    val projectedTotalCredits: Double,
    val maxCredits: Double?,
    val isOverCreditLimit: Boolean
)

/**
 * 实时选课列表与教学班子行的视觉状态判定器（纯函数，无 Android 依赖）
 *
 * 优先级：
 * 课程级：PRESWITCH（黄色）> SELECTED（绿色）> PRESELECTED（蓝色）> NONE
 * 教学班级：SELECTED（绿色）> PRESWITCH（黄色）> PRESELECTED（蓝色）> NONE
 */
object LiveSelectionStatusResolver {

    fun matchesCourse(entry: SandboxEntry, course: SelectionCourse): Boolean {
        if (entry.status == EntryStatus.DROPPED || entry.status == EntryStatus.REPLACED_OUT) {
            return false
        }
        val codeMatch = entry.kcdm.isNotBlank() &&
            course.courseId.isNotBlank() &&
            entry.kcdm.equals(course.courseId, ignoreCase = true)
        if (codeMatch) return true

        val uniqueIdMatch = entry.kchId.isNotBlank() &&
            course.courseUniqueId.isNotBlank() &&
            entry.kchId.equals(course.courseUniqueId, ignoreCase = true)
        if (uniqueIdMatch) return true

        if (entry.kcdm.isBlank() && entry.kchId.isBlank()) {
            val entryName = entry.kcmc.trim()
            val courseName = course.courseName.trim()
            if (entryName.isNotEmpty() && entryName.equals(courseName, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun matchesTeachingClass(
        entry: SandboxEntry,
        tc: TeachingClass,
        course: SelectionCourse? = null
    ): Boolean {
        if (entry.status == EntryStatus.DROPPED || entry.status == EntryStatus.REPLACED_OUT) {
            return false
        }
        if (course != null && !matchesCourse(entry, course)) {
            return false
        }
        val tcHasSyntheticJxbId = tc.className.isNotBlank() && tc.jxbId == tc.className
        if (entry.jxbId.isNotBlank() && tc.jxbId.isNotBlank() && !tcHasSyntheticJxbId) {
            return entry.jxbId == tc.jxbId
        }
        if (entry.bjdm.isNotBlank() && tc.className.isNotBlank()) {
            return entry.bjdm.trim().equals(tc.className.trim(), ignoreCase = true)
        }
        // 跨源兜底：如沙盘条目来自全校课表(jxbId为空)，且选课接口教学班缺失 jxbmc(className为空)
        val hasCourseIdentity = (course != null && matchesCourse(entry, course)) || entry.kcdm.isNotBlank()
        if (!hasCourseIdentity) return false
        if (!matchesTeacherName(entry.lsmc, tc.teacherInfo)) return false
        if (!matchesScheduleSlots(entry, tc.scheduleTime)) return false

        val eLoc = entry.location.trim()
        val tLoc = tc.location.trim()
        val eLocMeaningful = eLoc.isNotEmpty() && eLoc != "--" && !eLoc.contains("待定")
        val tLocMeaningful = tLoc.isNotEmpty() && tLoc != "--" && !tLoc.contains("待定")
        if (eLocMeaningful && tLocMeaningful &&
            !tLoc.contains(eLoc, ignoreCase = true) &&
            !eLoc.contains(tLoc, ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    private fun isEntryAlreadyRealized(
        entry: SandboxEntry,
        selectedCourses: List<SelectedCourseItem>
    ): Boolean {
        return selectedCourses.any { sel ->
            (entry.jxbId.isNotBlank() && sel.jxbId == entry.jxbId) ||
                (entry.bjdm.isNotBlank() && sel.className.trim().equals(entry.bjdm.trim(), ignoreCase = true)) ||
                (entry.kcdm.isNotBlank() &&
                    sel.courseId.equals(entry.kcdm, ignoreCase = true) &&
                    matchesTeacherName(entry.lsmc, sel.teacherInfo) &&
                    matchesScheduleSlots(entry, sel.scheduleTime))
        }
    }

    fun resolveCourseStatus(
        course: SelectionCourse,
        selectedCourses: List<SelectedCourseItem>,
        sandboxEntries: List<SandboxEntry>
    ): LiveCourseVisualStatus {
        val activeCourseEntries = sandboxEntries.filter { matchesCourse(it, course) }

        val hasPendingSwitch = activeCourseEntries.any { entry ->
            entry.actionType == EntryActionType.SWITCH &&
                entry.status != EntryStatus.SUCCESS &&
                !isEntryAlreadyRealized(entry, selectedCourses)
        }
        if (hasPendingSwitch) return LiveCourseVisualStatus.PRESWITCH

        val isSelected = selectedCourses.any { sel ->
            sel.courseId == course.courseId || sel.courseUniqueId == course.courseUniqueId
        }
        if (isSelected) return LiveCourseVisualStatus.SELECTED

        val hasPreselect = activeCourseEntries.any { entry ->
            entry.actionType == EntryActionType.ADD
        }
        if (hasPreselect) return LiveCourseVisualStatus.PRESELECTED

        return LiveCourseVisualStatus.NONE
    }

    fun resolveClassStatus(
        tc: TeachingClass,
        course: SelectionCourse,
        selectedCourses: List<SelectedCourseItem>,
        sandboxEntries: List<SandboxEntry>
    ): LiveClassVisualStatus {
        val isSelected = selectedCourses.any { sel ->
            (tc.jxbId.isNotBlank() && sel.jxbId == tc.jxbId) ||
                (tc.className.isNotBlank() && sel.className.equals(tc.className, ignoreCase = true))
        }
        if (isSelected) return LiveClassVisualStatus.SELECTED

        val matchedEntry = sandboxEntries.firstOrNull { entry ->
            entry.actionType != EntryActionType.PRESET_KEEP &&
                matchesTeachingClass(entry, tc, course)
        } ?: return LiveClassVisualStatus.NONE

        return when {
            matchedEntry.actionType == EntryActionType.SWITCH &&
                matchedEntry.status != EntryStatus.SUCCESS -> LiveClassVisualStatus.PRESWITCH
            matchedEntry.actionType == EntryActionType.ADD -> LiveClassVisualStatus.PRESELECTED
            else -> LiveClassVisualStatus.NONE
        }
    }

    /**
     * 单按钮智能态决策：
     * 1. 已是当前已选班 -> 退选
     * 2. 预览期/离线快照/未开放/夜间禁选 -> 预选/预换（或 ✓ 已预选/已预换）
     * 3. 可选期 + 已满 -> 试选/换选
     * 4. 可选期 + 有余量 -> 选课/换选
     */
    fun resolveClassSmartAction(
        course: SelectionCourse,
        tc: TeachingClass,
        channelState: SelectionChannelState,
        isOfflineSnapshot: Boolean,
        exactSelected: SelectedCourseItem?,
        selectedForCourse: SelectedCourseItem?,
        classStatus: LiveClassVisualStatus
    ): LiveClassSmartAction {
        if (exactSelected != null) {
            return LiveClassSmartAction(LiveClassSmartActionType.DROP, "退选")
        }

        val effectiveState = if (isOfflineSnapshot) SelectionChannelState.PREVIEW_ONLY else channelState
        val isFull = tc.remainingCapacity <= 0
        val hasOtherSelected = selectedForCourse != null

        fun sandboxAction(): LiveClassSmartAction = when (classStatus) {
            LiveClassVisualStatus.PRESWITCH ->
                LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESWITCH, "✓ 已预换")
            LiveClassVisualStatus.PRESELECTED ->
                LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESELECT, "✓ 已预选")
            else -> if (hasOtherSelected) {
                LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESWITCH, "预换")
            } else {
                LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESELECT, "预选")
            }
        }

        return when (effectiveState) {
            SelectionChannelState.PREVIEW_ONLY,
            SelectionChannelState.CLOSED,
            SelectionChannelState.DROP_ONLY -> sandboxAction()
            SelectionChannelState.OPEN_SELECTABLE -> {
                if (hasOtherSelected) {
                    LiveClassSmartAction(LiveClassSmartActionType.LIVE_SWITCH, "换选")
                } else if (isFull) {
                    LiveClassSmartAction(LiveClassSmartActionType.LIVE_TRY_SELECT, "试选")
                } else {
                    LiveClassSmartAction(LiveClassSmartActionType.LIVE_SELECT, "选课")
                }
            }
        }
    }

    fun computeSelectionSummary(
        selectedCourses: List<SelectedCourseItem>,
        planEntries: List<SandboxEntry>,
        maxCredits: Double? = null
    ): LiveSelectionSummary {
        val selectedCount: Int
        val selectedCredits: Double
        if (selectedCourses.isNotEmpty()) {
            selectedCount = selectedCourses.size
            selectedCredits = selectedCourses.sumOf { it.credit }
        } else {
            val presets = planEntries.filter {
                it.actionType == EntryActionType.PRESET_KEEP &&
                    it.status != EntryStatus.DROPPED
            }
            selectedCount = presets.size
            selectedCredits = presets.sumOf { it.xf }
        }

        val activeAdds = planEntries.filter { entry ->
            entry.actionType == EntryActionType.ADD &&
                entry.status != EntryStatus.DROPPED &&
                entry.status != EntryStatus.REPLACED_OUT &&
                !isEntryAlreadyRealized(entry, selectedCourses) &&
                selectedCourses.none { sel ->
                    (entry.kcdm.isNotBlank() && sel.courseId.equals(entry.kcdm, ignoreCase = true)) ||
                        (entry.kchId.isNotBlank() && sel.courseUniqueId.equals(entry.kchId, ignoreCase = true))
                }
        }
        val activeSwitches = planEntries.filter { entry ->
            entry.actionType == EntryActionType.SWITCH &&
                entry.status != EntryStatus.DROPPED &&
                entry.status != EntryStatus.REPLACED_OUT &&
                entry.status != EntryStatus.SUCCESS &&
                !isEntryAlreadyRealized(entry, selectedCourses)
        }

        val preselectCredits = activeAdds.sumOf { it.xf }
        val projectedTotal = selectedCredits + preselectCredits
        val overLimit = maxCredits != null && projectedTotal > maxCredits + 1e-6

        return LiveSelectionSummary(
            selectedCount = selectedCount,
            selectedCredits = selectedCredits,
            preselectCount = activeAdds.size,
            preselectCredits = preselectCredits,
            preswitchCount = activeSwitches.size,
            projectedTotalCredits = projectedTotal,
            maxCredits = maxCredits,
            isOverCreditLimit = overLimit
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
                campus = SandboxProfileResolver.inferCourseCampus(sc),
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

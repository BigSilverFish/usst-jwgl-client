package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxConflictInfo
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SandboxSlot

/**
 * 选课沙盘排课冲突检测、短学期判定、基础课程属性判定与预置换班状态机。
 */
object SandboxConflictEngine {

    private val SHORT_SEMESTER_TEXT_REGEX = Regex("""\(\d{4}-\d{4}-3\)|短学期|夏季学期|短\d*周""")

    internal fun isShortSemesterText(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        return t.isNotEmpty() && SHORT_SEMESTER_TEXT_REGEX.containsMatchIn(t)
    }

    internal fun isShortSemesterSlot(slot: SandboxSlot): Boolean {
        if (slot.zc.contains("短") || slot.zc.contains("夏季")) return true
        val weeks = slot.effectiveWeeks()
        return weeks.isNotEmpty() && weeks.all { it >= 17 }
    }

    fun isShortSemesterEntry(entry: SandboxEntry): Boolean {
        if (isShortSemesterText(entry.bjdm) || isShortSemesterText(entry.scheduleTimeText)) return true
        if (entry.slots.isEmpty()) return false
        return entry.slots.all { isShortSemesterSlot(it) }
    }

    internal fun isShortSemesterSchoolCourse(course: MergedSchoolCourse): Boolean {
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
    internal fun isPhysicalEducationCourse(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean {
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
}

package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.CandidatePlanRelation
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxAuditReport
import cn.edu.usst.jwgl.data.model.SandboxAuditWarning
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.WarningLevel

/**
 * 候选教学班入盘前的软警告审计引擎与英语分级轨道解析器。
 */
object SandboxCandidateAuditor {

    internal data class CandidatePlanMatch(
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
    internal fun inspectCandidateRelation(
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
        return SandboxConflictEngine.findSandboxConflicts(
            candidateSlots = slots,
            excludeEntryIds = exclude,
            planEntries = plan.entries,
            candidateIsShortSemester = SandboxConflictEngine.isShortSemesterSchoolCourse(candidate)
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

        val conflicts = SandboxConflictEngine.findSandboxConflicts(
            candidateSlots = candSlots,
            excludeEntryIds = excludeIds,
            planEntries = plan.entries,
            candidateIsShortSemester = SandboxConflictEngine.isShortSemesterSchoolCourse(candidate)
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
        val (effectiveMaxCredits, _) = SandboxProfileResolver.resolveCreditLimit(studentProfile, studentMajorCode, rules)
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
        val courseCampus = SandboxProfileResolver.inferCourseCampus(candidate)
        val isCrossCampus = !SandboxProfileResolver.isSameCampusArea(effectiveCampus, courseCampus)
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
        val isFuzzyPe = SandboxConflictEngine.isAmbiguousPhysicalEdCourse(candidate, rules)
        val fullPeText = "${candidate.kcmc} ${candidate.bjmc}"
        val stuGender = studentProfile?.gender.orEmpty().trim()
        if (stuGender.isNotEmpty() && SandboxConflictEngine.isPhysicalEducationCourse(candidate, rules)) {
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
    internal fun resolveExpectedEnglishCourses(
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
}

package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SelectedCourseItem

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
 * 选课总学分上限（硬拦截）与所属培养方案模块超选（软提醒）统一评估器。
 */
object SandboxCreditLimitEvaluator {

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

            val allLeaves = CreditGapRuleMatcher.collectLeafCreditCategories(bundle.progress.categories)
            if (allLeaves.isEmpty()) return@run null
            val parentNames = CreditGapRuleMatcher.buildLeafParentNameMap(bundle.progress.categories)
            val ctxMap = CreditGapRuleMatcher.buildLeafDisplayContext(bundle.progress.categories, rules)

            val targetLeaf = CreditGapRuleMatcher.matchGapModuleForCourse(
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

            val inProgMap = CreditGapRuleMatcher.computeInProgressCreditsByLeaf(bundle, listOf(targetLeaf))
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
                val resolvedId = CreditGapRuleMatcher.matchGapModuleForCourse(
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
}

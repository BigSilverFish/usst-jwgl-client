package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedGeneralModuleAlias
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SpecialInProgressCourseMapping
import cn.edu.usst.jwgl.data.network.CourseCatalogService

/**
 * 培养方案学分缺口节点归属、在修学分汇总与合并节点映射的唯一规则源
 * （同时服务于 SandboxRuleEngine 与 AcademicInProgressSupplementer）。
 */
object CreditGapRuleMatcher {

    val TRAILING_MODULE_NUM_REGEX = Regex("""(?:[-_\s（(]*)0*(\d+)[)）\s]*$""")
    val PE_SPORT_ITEM_KEYWORDS = listOf(
        "羽毛球", "篮球", "足球", "排球", "乒乓", "网球", "游泳", "击剑", "太极", "武术",
        "健美操", "瑜伽", "攀岩", "定向越野", "飞盘", "棒垒球", "跆拳道", "散打", "射箭",
        "龙舟", "轮滑", "匹克球", "气排球", "高尔夫", "体能", "健身", "操舞"
    )
    val MILITARY_COURSE_KEYWORDS = listOf("军事", "军训", "国防", "国家安全", "人民防空")
    val MILITARY_COLLEGE_KEYWORDS = listOf("武装", "人武", "军事")

    val DEFAULT_MERGED_GENERAL_ALIASES = listOf(
        MergedGeneralModuleAlias(
            targetLeafKeyword = "其他",
            parentKeywords = listOf("通识", "综合素养"),
            sourceModules = listOf("人文经典与文化传承", "全球视野与文明对话", "科学探索与持续发展"),
            minGrade = 2025
        )
    )

    val DEFAULT_SPECIAL_IN_PROGRESS_MAPPINGS = listOf(
        SpecialInProgressCourseMapping(
            courseCodes = listOf("39850000"),
            nameKeywords = listOf("科学与工程伦理", "工程伦理"),
            targetAffiliation = "科学与工程伦理",
            defaultCredits = 1.0
        )
    )

    fun effectiveMergedGeneralAliases(rules: SandboxRulesConfig = SandboxRulesConfig.empty()): List<MergedGeneralModuleAlias> =
        rules.categoryRules?.mergedGeneralModuleAliases
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_MERGED_GENERAL_ALIASES

    fun effectiveSpecialInProgressMappings(rules: SandboxRulesConfig = SandboxRulesConfig.empty()): List<SpecialInProgressCourseMapping> =
        rules.categoryRules?.specialInProgressCourseMappings
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_SPECIAL_IN_PROGRESS_MAPPINGS

    fun matchSpecialInProgressMapping(
        code: String,
        name: String,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): SpecialInProgressCourseMapping? {
        val cleanCode = code.trim()
        val cleanName = name.trim()
        val mappings = effectiveSpecialInProgressMappings(rules)
        for (m in mappings) {
            if (cleanCode.isNotEmpty() && m.courseCodes.any { it.trim().equals(cleanCode, ignoreCase = true) }) {
                return m
            }
        }
        for (m in mappings) {
            if (cleanName.isNotEmpty() && m.nameKeywords.any { kw -> kw.isNotBlank() && cleanName.contains(kw, ignoreCase = true) }) {
                return m
            }
        }
        return null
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

    internal fun computeInProgressCreditsByLeaf(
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

    internal fun buildLeafDisplayContext(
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
        if (isGeneralOther ||
            combined.contains("综合素养") ||
            combined.contains("伦理") ||
            SandboxCourseClassifier.isGeneralPlanText(combined, rules) ||
            matchesKnownGeneral
        ) {
            return SandboxCourseCategory.GENERAL_EDUCATION
        }
        if (SandboxCourseClassifier.isMajorCategoryText(combined, rules) ||
            listOf("核心", "专业", "学科", "实践", "方向", "模块").any { combined.contains(it) }
        ) {
            return SandboxCourseCategory.MAJOR_FOUNDATION
        }
        val nodeCourses = bundle?.progress?.coursesByCategory?.get(moduleId).orEmpty()
        if (nodeCourses.isNotEmpty()) {
            val generalHits = nodeCourses.count {
                SandboxCourseClassifier.isGeneralPlanText("${it.categoryName} ${it.courseNature}", rules)
            }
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

    internal fun collectGapModules(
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

    fun matchesModuleLabel(
        label: String,
        leafName: String,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): Boolean {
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
        val shortA = SandboxCourseClassifier.shortenGeneralModuleLabel(a, rules)
        val shortB = SandboxCourseClassifier.shortenGeneralModuleLabel(b, rules)
        return shortA.isNotBlank() && shortA == shortB
    }

    fun extractTrailingModuleNumber(name: String): Int? =
        TRAILING_MODULE_NUM_REGEX.find(name.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun stripTrailingModuleNumber(name: String): String =
        name.trim().replace(TRAILING_MODULE_NUM_REGEX, "").trim()

    private fun hasNumberedSiblingLeaf(leaf: CreditCategory, allLeaves: List<CreditCategory>): Boolean {
        if (extractTrailingModuleNumber(leaf.name) == null) return false
        val base = stripTrailingModuleNumber(leaf.name)
        if (base.isBlank()) return false
        return allLeaves.count { stripTrailingModuleNumber(it.name).equals(base, ignoreCase = true) } >= 2
    }

    fun isMilitaryCourseForGap(
        kcdm: String,
        kcmc: String,
        subModule: String,
        college: String = ""
    ): Boolean {
        if (kcmc.contains("体育") || subModule.contains("体育")) return false
        val text = "$kcmc $subModule"
        if (MILITARY_COURSE_KEYWORDS.any { text.contains(it, ignoreCase = true) }) return true
        if (college.isNotBlank() && MILITARY_COLLEGE_KEYWORDS.any { college.contains(it, ignoreCase = true) }) return true
        return false
    }

    fun isPeCourseForGap(
        kcdm: String,
        kcmc: String,
        subModule: String,
        college: String = "",
        tabId: String = "",
        tabName: String = "",
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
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

    fun collectLeafCourses(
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

    fun pickBestGapCandidate(
        label: String,
        kcdm: String,
        isPe: Boolean,
        isMilitary: Boolean,
        candidates: List<CreditCategory>,
        academicCourses: List<AcademicCourse>,
        coursesByCategory: Map<String, List<AcademicCourse>>,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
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

    fun parseGradeYear(studentGrade: String): Int? =
        Regex("""(20\d{2})""").find(studentGrade.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()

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
                    .map { SandboxCourseClassifier.shortenGeneralModuleLabel(it, rules).ifBlank { it } }
                    .filter(String::isNotBlank)
                    .distinct()
                    .joinToString("|")
                    .takeIf(String::isNotBlank)
            }
        }
        return null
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
        matchSpecialInProgressMapping(code, name, rules)
            ?.targetAffiliation?.trim()?.takeIf(String::isNotEmpty)?.let(labels::add)
        CourseCatalogService.heuristicAffiliation(code, name).trim().takeIf(String::isNotEmpty)?.let(labels::add)
        if (isPe || isMilitary) {
            labels.add("通识-军体类")
        }
        for (label in labels) {
            val matched = leafCategories.filter { matchesModuleLabel(label, it.name, rules) }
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
                alias.sourceModules.any { src -> matchesModuleLabel(lbl, src, rules) }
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
        var matches = gapList.filter { matchesModuleLabel(moduleName, it.category.name, rules) }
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
                val hitsSource = alias.sourceModules.any { src -> matchesModuleLabel(moduleName, src, rules) }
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
}

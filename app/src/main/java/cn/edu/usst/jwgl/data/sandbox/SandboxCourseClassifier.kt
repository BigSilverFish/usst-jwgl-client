package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AuthoritativeCourseModule
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SchoolCourseClassification
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.network.CourseCatalogService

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

/**
 * 全校开课分类、权威选课目录聚合与通识模块简称归一化工具。
 */
object SandboxCourseClassifier {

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
        if (hasAuthRetake || allSchoolCourses.any { SandboxConflictEngine.isRetakeClass(it, rules) }) {
            list.add(SandboxCourseCategory.RETAKE_STANDALONE)
        }
        return list
    }

    internal fun isMajorCategoryText(text: String, rules: SandboxRulesConfig): Boolean {
        val kws = rules.categoryRules?.majorPlanKeywords.orEmpty()
        return kws.any { kw -> kw.isNotBlank() && text.contains(kw, ignoreCase = true) }
    }

    internal fun isGeneralPlanText(text: String, rules: SandboxRulesConfig): Boolean {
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

        if (SandboxConflictEngine.isRetakeClass(course, rules)) {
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

        if (SandboxConflictEngine.isPhysicalEducationCourse(course, rules)) {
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
            auth.tabName.contains("体育") || SandboxConflictEngine.isPhysicalEducationCourse(course, rules) -> SchoolCourseClassification(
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
}

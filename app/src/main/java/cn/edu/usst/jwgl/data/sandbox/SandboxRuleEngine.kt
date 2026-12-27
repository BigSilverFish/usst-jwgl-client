package cn.edu.usst.jwgl.data.sandbox

import android.content.Context
import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CategorizedPlanCourses
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.model.SandboxAuditReport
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
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.model.TimetableData

/**
 * 选课沙盘统一门面层（Thin Facade）。
 * 具体领域逻辑已拆分至：
 * - [SandboxProfileResolver]：学生画像、学期、学分上限、校区校准与预置底图
 * - [SandboxConflictEngine]：短学期判定、冲突检测、重修/体育判定与预置换班
 * - [SandboxCourseClassifier]：课程索引、权威目录聚合、分类判定与标签归一化
 * - [SandboxCandidateAuditor]：候选课程软警告审计与英语分级轨道解析
 * - [AcademicPlanRepository]：培养方案并发拉取缓存与 P0->P3 四层裁决推荐
 * - [CreditGapRuleMatcher]：学分缺口节点归属与合并节点唯一规则源
 * - [SandboxCreditLimitEvaluator]：总学分上限与所属模块超选统一评估
 * - [LiveSelectionStatusResolver]：实盘状态判定与教学班匹配/兜底合成
 */
object SandboxRuleEngine {

    // --- 画像与预置底图 ---

    fun resolveStudentMajorCode(
        profile: StudentProfile?,
        targetTimetable: TimetableData? = null,
        currentTimetable: TimetableData? = null,
        liveSelectionContext: SelectionContext? = null
    ): String = SandboxProfileResolver.resolveStudentMajorCode(
        profile, targetTimetable, currentTimetable, liveSelectionContext
    )

    fun resolveAutoTargetSemester(
        currentWeek: Int,
        currentSemester: Pair<String, String>,
        rules: SandboxRulesConfig
    ): Triple<String, String, Boolean> = SandboxProfileResolver.resolveAutoTargetSemester(
        currentWeek, currentSemester, rules
    )

    fun resolveCreditLimit(
        profile: StudentProfile?,
        majorCode: String,
        rules: SandboxRulesConfig
    ): Pair<Double?, String> = SandboxProfileResolver.resolveCreditLimit(profile, majorCode, rules)

    fun computeStudyTermOrder(gradeStr: String?, targetSemesterCode: String): Int =
        SandboxProfileResolver.computeStudyTermOrder(gradeStr, targetSemesterCode)

    fun resolveStudentCampus(
        nextTimetable: TimetableData?,
        currentTimetable: TimetableData?
    ): String = SandboxProfileResolver.resolveStudentCampus(nextTimetable, currentTimetable)

    fun inferCourseCampus(course: MergedSchoolCourse): String =
        SandboxProfileResolver.inferCourseCampus(course)

    fun isSameCampusArea(studentCampus: String, courseCampus: String): Boolean =
        SandboxProfileResolver.isSameCampusArea(studentCampus, courseCampus)

    fun groupPresetTimetableEntries(timetable: TimetableData?): List<SandboxEntry> =
        SandboxProfileResolver.groupPresetTimetableEntries(timetable)

    fun inferCampusFromEntries(entries: List<SandboxEntry>): String =
        SandboxProfileResolver.inferCampusFromEntries(entries)

    fun buildPresetEntriesFromSelectedCourses(
        selectedCourses: List<SelectedCourseItem>,
        schoolCourses: List<MergedSchoolCourse>,
        fallbackCampus: String = ""
    ): List<SandboxEntry> = SandboxProfileResolver.buildPresetEntriesFromSelectedCourses(
        selectedCourses, schoolCourses, fallbackCampus
    )

    // --- 冲突检测与预置换班 ---

    fun isShortSemesterEntry(entry: SandboxEntry): Boolean =
        SandboxConflictEngine.isShortSemesterEntry(entry)

    fun findSandboxConflicts(
        candidateSlots: List<SandboxSlot>,
        excludeEntryIds: Set<String> = emptySet(),
        planEntries: List<SandboxEntry>,
        candidateIsShortSemester: Boolean = false
    ): List<SandboxConflictInfo> = SandboxConflictEngine.findSandboxConflicts(
        candidateSlots, excludeEntryIds, planEntries, candidateIsShortSemester
    )

    fun isRetakeClass(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean =
        SandboxConflictEngine.isRetakeClass(course, rules)

    fun isAmbiguousPhysicalEdCourse(course: MergedSchoolCourse, rules: SandboxRulesConfig): Boolean =
        SandboxConflictEngine.isAmbiguousPhysicalEdCourse(course, rules)

    fun applyPresetSwitch(
        plan: SandboxPlan,
        presetEntry: SandboxEntry,
        newCandidate: MergedSchoolCourse,
        inferredCampus: String
    ): SandboxEntry = SandboxConflictEngine.applyPresetSwitch(
        plan, presetEntry, newCandidate, inferredCampus
    )

    fun revertPresetSwitch(plan: SandboxPlan, switchOrPresetEntry: SandboxEntry) =
        SandboxConflictEngine.revertPresetSwitch(plan, switchOrPresetEntry)

    // --- 分类与权威目录 ---

    fun buildPlanClassificationIndex(academicCourses: List<AcademicCourse>): AcademicPlanClassificationIndex =
        SandboxCourseClassifier.buildPlanClassificationIndex(academicCourses)

    fun isAlreadyTakenOrInProgress(
        course: MergedSchoolCourse,
        planIndex: AcademicPlanClassificationIndex
    ): Boolean = SandboxCourseClassifier.isAlreadyTakenOrInProgress(course, planIndex)

    fun getVisibleSearchCategories(
        studyTerm: Int,
        allSchoolCourses: List<MergedSchoolCourse>,
        academicCourses: List<AcademicCourse>,
        rules: SandboxRulesConfig,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    ): List<SandboxCourseCategory> = SandboxCourseClassifier.getVisibleSearchCategories(
        studyTerm, allSchoolCourses, academicCourses, rules, authoritativeCatalog
    )

    fun buildAuthoritativeCatalog(
        semesterCode: String,
        roundName: String,
        tabCourses: Map<SelectionCategoryTab, List<SelectionCourse>>,
        nowMs: Long = System.currentTimeMillis()
    ): AuthoritativeSelectionCatalog = SandboxCourseClassifier.buildAuthoritativeCatalog(
        semesterCode, roundName, tabCourses, nowMs
    )

    fun mergeTabIntoAuthoritativeCatalog(
        existing: AuthoritativeSelectionCatalog?,
        semesterCode: String,
        roundName: String,
        tab: SelectionCategoryTab,
        courses: List<SelectionCourse>,
        nowMs: Long = System.currentTimeMillis()
    ): AuthoritativeSelectionCatalog = SandboxCourseClassifier.mergeTabIntoAuthoritativeCatalog(
        existing, semesterCode, roundName, tab, courses, nowMs
    )

    fun classifySchoolCourse(
        course: MergedSchoolCourse,
        studentProfile: StudentProfile?,
        planIndex: AcademicPlanClassificationIndex,
        rules: SandboxRulesConfig,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    ): SchoolCourseClassification = SandboxCourseClassifier.classifySchoolCourse(
        course, studentProfile, planIndex, rules, authoritativeCatalog
    )

    fun shortenGeneralModuleLabel(raw: String, rules: SandboxRulesConfig = SandboxRulesConfig.empty()): String =
        SandboxCourseClassifier.shortenGeneralModuleLabel(raw, rules)

    // --- 候选审计 ---

    fun shouldHideByConflictFilter(
        candidate: MergedSchoolCourse,
        plan: SandboxPlan,
        switchingPresetEntry: SandboxEntry? = null
    ): Boolean = SandboxCandidateAuditor.shouldHideByConflictFilter(candidate, plan, switchingPresetEntry)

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
    ): SandboxAuditReport = SandboxCandidateAuditor.auditCandidateCourse(
        candidate, plan, studentProfile, effectiveCampus, studyTerm, rules,
        academicCourses, switchingPresetEntry, studentMajorCode
    )

    // --- 培养方案拉取与推荐分类 ---

    suspend fun fetchFullAcademicPlan(
        context: Context,
        forceRefresh: Boolean = false,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty(),
        studentGrade: String = "",
        currentTimetable: TimetableData? = null
    ): Result<CachedFullPlanBundle> = AcademicPlanRepository.fetchFullAcademicPlan(
        context, forceRefresh, rules, studentGrade, currentTimetable
    )

    fun categorizePlanCourses(
        bundle: CachedFullPlanBundle,
        targetSemesterCode: String,
        studentProfile: StudentProfile?,
        rules: SandboxRulesConfig,
        plan: SandboxPlan,
        schoolCourses: List<MergedSchoolCourse>,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null
    ): CategorizedPlanCourses = AcademicPlanRepository.categorizePlanCourses(
        bundle, targetSemesterCode, studentProfile, rules, plan, schoolCourses, authoritativeCatalog
    )

    // --- 学分缺口与节点归属 ---

    fun collectLeafCreditCategories(categories: List<CreditCategory>): List<CreditCategory> =
        CreditGapRuleMatcher.collectLeafCreditCategories(categories)

    fun buildLeafParentNameMap(categories: List<CreditCategory>): Map<String, String> =
        CreditGapRuleMatcher.buildLeafParentNameMap(categories)

    fun resolveCategoryForGapModule(
        moduleId: String,
        moduleName: String,
        displayTitle: String,
        bundle: CachedFullPlanBundle?,
        rules: SandboxRulesConfig
    ): SandboxCourseCategory = CreditGapRuleMatcher.resolveCategoryForGapModule(
        moduleId, moduleName, displayTitle, bundle, rules
    )

    fun getCourseCodesForGapModule(
        moduleId: String,
        moduleName: String,
        bundle: CachedFullPlanBundle?
    ): Set<String> = CreditGapRuleMatcher.getCourseCodesForGapModule(moduleId, moduleName, bundle)

    fun resolveMergedGeneralFilterForGap(
        gap: ModuleGapProgress,
        rules: SandboxRulesConfig
    ): String? = CreditGapRuleMatcher.resolveMergedGeneralFilterForGap(gap, rules)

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
    ): CreditCategory? = CreditGapRuleMatcher.matchGapModuleForCourse(
        kcdm, kcmc, subModule, academicCourses, leafCategories, coursesByCategory,
        rules, college, tabId, tabName, parentNamesByLeafId, studentGrade
    )

    fun computeModuleGapProgress(
        plan: SandboxPlan,
        bundle: CachedFullPlanBundle?,
        authoritativeCatalog: AuthoritativeSelectionCatalog? = null,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty(),
        studentGrade: String = ""
    ): List<ModuleGapProgress> = CreditGapRuleMatcher.computeModuleGapProgress(
        plan, bundle, authoritativeCatalog, rules, studentGrade
    )

    fun findGapForModuleName(
        moduleName: String,
        gapList: List<ModuleGapProgress>,
        rules: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): ModuleGapProgress? = CreditGapRuleMatcher.findGapForModuleName(moduleName, gapList, rules)

    // --- 总学分与模块超选评估 ---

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
    ): SelectionCreditExcessCheck = SandboxCreditLimitEvaluator.evaluateSelectionCreditExcess(
        candidateCode, candidateName, candidateCredits, candidateSubModule, candidateCollege,
        candidateTabId, candidateTabName, currentTotalCredits, maxCredits, isSameCourseSwitch,
        replacedCourseCredits, replacedCourseKeys, bundle, existingPlanEntries,
        existingSelectedCourses, authoritativeCatalog, rules, studentGrade
    )

    // --- 实盘匹配与离线教学班合成 ---

    fun synthesizeClassesFromSchoolCourses(
        course: SelectionCourse,
        schoolCourses: List<MergedSchoolCourse>
    ): List<TeachingClass> = LiveSelectionStatusResolver.synthesizeClassesFromSchoolCourses(course, schoolCourses)
}

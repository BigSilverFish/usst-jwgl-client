package cn.edu.usst.jwgl.data.sandbox

import android.content.Context
import cn.edu.usst.jwgl.data.academic.AcademicInProgressSupplementer
import cn.edu.usst.jwgl.data.demo.DemoModeManager
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.local.SandboxPlanManager
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CategorizedPlanCourses
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.PlanCourseViewItem
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.util.SemesterHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 培养方案全树并发拉取缓存仓库与 P0 -> P3 四层裁决推荐编排。
 * 将依赖 Android Context / 网络 IO / 本地缓存的逻辑与纯规则引擎解耦。
 */
object AcademicPlanRepository {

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

        if (DemoModeManager.isActive) {
            val progress = DemoModeManager.demoAcademicProgress()
            return@withContext Result.success(
                CachedFullPlanBundle(
                    progress = progress,
                    flatCourses = progress.coursesByCategory.values.flatten(),
                    updatedAt = DemoModeManager.demoTimestamp(),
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
        val studyTerm = SandboxProfileResolver.computeStudyTermOrder(studentProfile?.grade, targetSemesterCode)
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

        val expectedEnglishNames = SandboxCandidateAuditor.resolveExpectedEnglishCourses(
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
        val gapModules = CreditGapRuleMatcher.collectGapModules(bundle, rules)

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
}

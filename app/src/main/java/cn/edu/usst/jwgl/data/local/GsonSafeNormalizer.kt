package cn.edu.usst.jwgl.data.local

import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.CategoryRulesConfig
import cn.edu.usst.jwgl.data.model.CourseItem
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.CreditLimitConfig
import cn.edu.usst.jwgl.data.model.DropOnlyDailyWindowConfig
import cn.edu.usst.jwgl.data.model.EnglishTracksConfig
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntrySource
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.GeneralSubModulePreset
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.MergedGeneralModuleAlias
import cn.edu.usst.jwgl.data.model.PublicTermOverridesConfig
import cn.edu.usst.jwgl.data.model.PublicTermRule
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.SelectionWindowConfig
import cn.edu.usst.jwgl.data.model.SpecialInProgressCourseMapping
import cn.edu.usst.jwgl.data.model.SpecialMajorCreditRule
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TargetSemesterRuleConfig
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.model.UnscheduledCourseItem
import java.util.UUID

/**
 * Defensive normalizers for models deserialized via Gson.
 *
 * Older app versions cached JSON payloads without newly added Kotlin non-null properties
 * (e.g. TimetableData.campusName / CourseItem.jxbId / AcademicCourse.suggestedSemester).
 * Gson bypasses Kotlin primary constructor defaults via Unsafe allocation and leaves missing
 * fields as JVM `null`, which throws NPE when Kotlin intrinsics (like `isBlank()`) are called.
 */
object GsonSafeNormalizer {

    fun safeStr(value: String?, default: String = ""): String = value ?: default

    /**
     * Normalizes nullable strings and literal `"null"` strings produced by `JSONObject.optString`
     * when JSON values are `null` or persisted as `"null"` in older caches.
     */
    fun safeNonNullLiteral(value: String?, default: String = ""): String {
        if (value == null) return default
        val trimmed = value.trim()
        return if (trimmed.equals("null", ignoreCase = true)) default else value
    }

    fun <T> safeList(value: List<T>?): List<T> = value ?: emptyList()

    fun <T : Any> safeObj(value: T?, default: T): T = value ?: default

    fun normalizeProfile(raw: StudentProfile): StudentProfile = StudentProfile(
        studentId = safeStr(raw.studentId),
        name = safeStr(raw.name),
        pinyin = safeStr(raw.pinyin),
        gender = safeStr(raw.gender),
        college = safeStr(raw.college),
        major = safeStr(raw.major),
        className = safeStr(raw.className),
        grade = safeStr(raw.grade),
        status = safeStr(raw.status, "在读"),
        durationYears = safeStr(raw.durationYears, "4"),
        educationLevel = safeStr(raw.educationLevel, "本科"),
        studentCategory = safeStr(raw.studentCategory),
        phone = safeStr(raw.phone)
    )

    fun normalizeCourseItem(raw: CourseItem): CourseItem = CourseItem(
        id = safeStr(raw.id),
        name = safeStr(raw.name),
        teacher = safeStr(raw.teacher),
        classroom = safeStr(raw.classroom),
        dayOfWeek = raw.dayOfWeek,
        startSection = raw.startSection,
        step = raw.step,
        rawSections = safeStr(raw.rawSections),
        weeks = safeList(raw.weeks),
        rawWeeks = safeStr(raw.rawWeeks),
        credit = raw.credit,
        courseType = safeStr(raw.courseType),
        colorIndex = raw.colorIndex,
        courseCode = safeStr(raw.courseCode),
        examType = safeStr(raw.examType),
        classCode = safeStr(raw.classCode),
        jxbId = safeStr(raw.jxbId),
        kchId = safeStr(raw.kchId),
        kklxdm = safeStr(raw.kklxdm),
        campusId = safeStr(raw.campusId),
        campusName = safeStr(raw.campusName)
    )

    private fun normalizeUnscheduledItem(raw: UnscheduledCourseItem): UnscheduledCourseItem = UnscheduledCourseItem(
        name = safeStr(raw.name),
        teacher = safeStr(raw.teacher),
        classCode = safeStr(raw.classCode),
        courseCode = safeStr(raw.courseCode),
        examType = safeStr(raw.examType),
        credit = raw.credit,
        courseType = safeStr(raw.courseType)
    )

    fun normalizeTimetable(raw: TimetableData): TimetableData = TimetableData(
        academicYear = safeStr(raw.academicYear),
        semester = safeStr(raw.semester),
        semesterTitle = safeStr(raw.semesterTitle),
        studentName = safeStr(raw.studentName),
        className = safeStr(raw.className),
        courses = safeList(raw.courses).map { normalizeCourseItem(it) },
        currentWeek = raw.currentWeek,
        unscheduledCourses = safeList(raw.unscheduledCourses).map { normalizeUnscheduledItem(it) },
        campusId = safeStr(raw.campusId),
        campusName = safeStr(raw.campusName),
        gradeCode = safeStr(raw.gradeCode),
        majorCode = safeStr(raw.majorCode)
    )

    fun normalizeCreditCategory(raw: CreditCategory): CreditCategory = CreditCategory(
        id = safeStr(raw.id),
        parentId = safeStr(raw.parentId),
        name = safeStr(raw.name),
        earned = raw.earned,
        required = raw.required,
        passed = raw.passed,
        children = safeList(raw.children).map { normalizeCreditCategory(it) }
    )

    fun normalizeAcademicCourse(raw: AcademicCourse): AcademicCourse = AcademicCourse(
        name = safeStr(raw.name),
        code = safeStr(raw.code),
        credits = raw.credits,
        term = safeStr(raw.term),
        score = safeStr(raw.score),
        status = safeStr(raw.status, "other"),
        suggestedSemester = safeStr(raw.suggestedSemester),
        suggestedTermOrder = raw.suggestedTermOrder,
        courseNature = safeStr(raw.courseNature),
        categoryId = safeStr(raw.categoryId),
        categoryName = safeStr(raw.categoryName),
        isSupplementedFromTimetable = raw.isSupplementedFromTimetable
    )

    fun normalizeAcademicProgress(raw: AcademicProgress): AcademicProgress {
        val rawMap: Map<String, List<AcademicCourse>> = safeObj(raw.coursesByCategory, emptyMap())
        val normalizedMap = linkedMapOf<String, List<AcademicCourse>>()
        for ((k, v) in rawMap) {
            val safeKey = safeStr(k)
            normalizedMap[safeKey] = safeList(v).map { normalizeAcademicCourse(it) }
        }
        return AcademicProgress(
            majorName = safeStr(raw.majorName),
            earned = raw.earned,
            required = raw.required,
            categories = safeList(raw.categories).map { normalizeCreditCategory(it) },
            coursesByCategory = normalizedMap,
            updatedAt = raw.updatedAt
        )
    }

    fun normalizeLappCourseItem(raw: LappCourseItem): LappCourseItem = LappCourseItem(
        id = safeNonNullLiteral(raw.id),
        bjdm = safeNonNullLiteral(raw.bjdm),
        bjmc = safeNonNullLiteral(raw.bjmc),
        kcdm = safeNonNullLiteral(raw.kcdm),
        kcmc = safeNonNullLiteral(raw.kcmc),
        kclx = safeNonNullLiteral(raw.kclx),
        xf = safeNonNullLiteral(raw.xf),
        xs = safeNonNullLiteral(raw.xs),
        xy = safeNonNullLiteral(raw.xy),
        lsmc = safeNonNullLiteral(raw.lsmc),
        lsgh = safeNonNullLiteral(raw.lsgh),
        lszc = safeNonNullLiteral(raw.lszc),
        zj = raw.zj,
        jc = raw.jc,
        jccd = raw.jccd,
        classTimeBegin = safeNonNullLiteral(raw.classTimeBegin),
        classTimeEnd = safeNonNullLiteral(raw.classTimeEnd),
        jsdd = safeNonNullLiteral(raw.jsdd),
        jsbh = safeNonNullLiteral(raw.jsbh),
        qsz = raw.qsz,
        jsz = raw.jsz,
        zc = safeNonNullLiteral(raw.zc),
        xn = safeNonNullLiteral(raw.xn),
        xq = safeNonNullLiteral(raw.xq)
    )

    fun normalizeFullPlanBundle(raw: CachedFullPlanBundle): CachedFullPlanBundle = CachedFullPlanBundle(
        progress = normalizeAcademicProgress(safeObj(raw.progress, AcademicProgress())),
        flatCourses = safeList(raw.flatCourses).map { normalizeAcademicCourse(it) },
        updatedAt = raw.updatedAt,
        supplementedTerm = safeStr(raw.supplementedTerm)
    )

    fun normalizeSandboxSlot(raw: SandboxSlot): SandboxSlot = SandboxSlot(
        zj = raw.zj,
        jc = raw.jc,
        jccd = raw.jccd,
        classTimeBegin = safeNonNullLiteral(raw.classTimeBegin),
        classTimeEnd = safeNonNullLiteral(raw.classTimeEnd),
        jsdd = safeNonNullLiteral(raw.jsdd),
        jsbh = safeNonNullLiteral(raw.jsbh),
        qsz = raw.qsz,
        jsz = raw.jsz,
        zc = safeNonNullLiteral(raw.zc),
        weekList = safeList(raw.weekList)
    )

    fun normalizeSandboxEntry(raw: SandboxEntry): SandboxEntry = SandboxEntry(
        id = safeStr(raw.id).ifBlank { UUID.randomUUID().toString() },
        kcmc = safeStr(raw.kcmc),
        kcdm = safeStr(raw.kcdm),
        bjdm = safeStr(raw.bjdm),
        kclx = safeStr(raw.kclx),
        xf = raw.xf,
        lsmc = safeStr(raw.lsmc),
        xy = safeStr(raw.xy),
        slots = safeList(raw.slots).map { normalizeSandboxSlot(it) },
        scheduleTimeText = safeStr(raw.scheduleTimeText),
        location = safeStr(raw.location),
        categoryNodeId = safeStr(raw.categoryNodeId),
        campusName = safeStr(raw.campusName),
        jxbId = safeStr(raw.jxbId),
        doJxbId = safeStr(raw.doJxbId),
        kchId = safeStr(raw.kchId),
        categoryId = safeStr(raw.categoryId),
        source = safeObj(raw.source, EntrySource.SCHOOL_SCHEDULE),
        actionType = safeObj(raw.actionType, EntryActionType.ADD),
        replaceTargetJxbId = safeStr(raw.replaceTargetJxbId),
        replaceTargetBjdm = safeStr(raw.replaceTargetBjdm),
        replaceTargetCourseName = safeStr(raw.replaceTargetCourseName),
        isFuzzyIntent = raw.isFuzzyIntent,
        priority = raw.priority,
        status = safeObj(raw.status, EntryStatus.PENDING),
        submitResult = raw.submitResult,
        capacity = raw.capacity,
        selectedCount = raw.selectedCount
    )

    fun normalizeSandboxPlan(raw: SandboxPlan): SandboxPlan = SandboxPlan(
        id = safeStr(raw.id).ifBlank { UUID.randomUUID().toString() },
        name = safeStr(raw.name, "主选方案"),
        semesterCode = safeStr(raw.semesterCode),
        entries = safeList(raw.entries).map { normalizeSandboxEntry(it) }.toMutableList(),
        campusOverride = raw.campusOverride?.takeIf { it.isNotBlank() },
        createdAt = raw.createdAt,
        updatedAt = raw.updatedAt
    )

    private fun cleanStringList(raw: List<String>?): List<String>? =
        raw?.mapNotNull { safeStr(it).trim().takeIf(String::isNotBlank) }

    fun normalizeSandboxRules(
        raw: SandboxRulesConfig?,
        baseline: SandboxRulesConfig = SandboxRulesConfig.empty()
    ): SandboxRulesConfig {
        if (raw == null) return baseline

        val baseSem = baseline.targetSemester
        val rawSem = raw.targetSemester
        val semCfg = if (rawSem == null && baseSem == null) {
            null
        } else {
            TargetSemesterRuleConfig(
                currentSemesterMaxWeek = rawSem?.currentSemesterMaxWeek ?: baseSem?.currentSemesterMaxWeek,
                allowManualSwitch = rawSem?.allowManualSwitch ?: baseSem?.allowManualSwitch
            )
        }

        val baseLimit = baseline.creditLimit
        val rawLimit = raw.creditLimit
        val limitCfg = if (rawLimit == null && baseLimit == null) {
            null
        } else {
            val cleanedSpecial = (rawLimit?.specialMajorRules ?: baseLimit?.specialMajorRules)?.map { rule ->
                SpecialMajorCreditRule(
                    majorCodes = cleanStringList(rule.majorCodes).orEmpty(),
                    majorNames = cleanStringList(rule.majorNames).orEmpty(),
                    maxCredits = rule.maxCredits,
                    note = safeStr(rule.note)
                )
            }.orEmpty()
            CreditLimitConfig(
                defaultMaxCredits = rawLimit?.defaultMaxCredits ?: baseLimit?.defaultMaxCredits,
                specialMajorRules = cleanedSpecial
            )
        }

        val campusList = cleanStringList(raw.campusChoices) ?: cleanStringList(baseline.campusChoices)

        val baseCat = baseline.categoryRules
        val rawCat = raw.categoryRules
        val catCfg = if (rawCat == null && baseCat == null) {
            null
        } else {
            val presets = (rawCat?.generalSubmodulePresets ?: baseCat?.generalSubmodulePresets)?.mapNotNull { p ->
                val lbl = safeStr(p.label).trim()
                if (lbl.isBlank()) null else GeneralSubModulePreset(
                    label = lbl,
                    filter = p.filter?.trim()?.takeIf(String::isNotBlank)
                )
            }
            val rawShortLabels = rawCat?.generalSubmoduleShortLabels ?: baseCat?.generalSubmoduleShortLabels
            val cleanShortLabels = rawShortLabels?.entries
                ?.mapNotNull { (k, v) ->
                    val ck = safeStr(k).trim()
                    val cv = safeStr(v).trim()
                    if (ck.isNotBlank() && cv.isNotBlank()) ck to cv else null
                }
                ?.toMap()
            val rawMergedAliases = rawCat?.mergedGeneralModuleAliases ?: baseCat?.mergedGeneralModuleAliases
            val cleanMergedAliases = rawMergedAliases?.mapNotNull { alias ->
                val targetKw = safeStr(alias.targetLeafKeyword).trim()
                val sources = cleanStringList(alias.sourceModules).orEmpty()
                if (targetKw.isBlank() || sources.isEmpty()) {
                    null
                } else {
                    MergedGeneralModuleAlias(
                        targetLeafKeyword = targetKw,
                        parentKeywords = cleanStringList(alias.parentKeywords).orEmpty(),
                        sourceModules = sources,
                        minGrade = alias.minGrade.coerceAtLeast(0)
                    )
                }
            }
            val rawSpecialMappings = rawCat?.specialInProgressCourseMappings ?: baseCat?.specialInProgressCourseMappings
            val cleanSpecialMappings = rawSpecialMappings?.mapNotNull { mapping ->
                val targetAff = safeStr(mapping.targetAffiliation).trim()
                val codes = cleanStringList(mapping.courseCodes).orEmpty()
                val kws = cleanStringList(mapping.nameKeywords).orEmpty()
                if (targetAff.isBlank() || (codes.isEmpty() && kws.isEmpty())) {
                    null
                } else {
                    SpecialInProgressCourseMapping(
                        courseCodes = codes,
                        nameKeywords = kws,
                        targetAffiliation = targetAff,
                        defaultCredits = mapping.defaultCredits.coerceAtLeast(0.0)
                    )
                }
            }
            CategoryRulesConfig(
                retakeClassKeywords = cleanStringList(rawCat?.retakeClassKeywords) ?: cleanStringList(baseCat?.retakeClassKeywords),
                retakeCourseNameKeywords = cleanStringList(rawCat?.retakeCourseNameKeywords) ?: cleanStringList(baseCat?.retakeCourseNameKeywords),
                peVisibleMaxStudyTerm = rawCat?.peVisibleMaxStudyTerm ?: baseCat?.peVisibleMaxStudyTerm,
                peCodePrefixes = cleanStringList(rawCat?.peCodePrefixes) ?: cleanStringList(baseCat?.peCodePrefixes),
                peCollegeKeywords = cleanStringList(rawCat?.peCollegeKeywords) ?: cleanStringList(baseCat?.peCollegeKeywords),
                peNameKeywords = cleanStringList(rawCat?.peNameKeywords) ?: cleanStringList(baseCat?.peNameKeywords),
                generalCodePrefixes = cleanStringList(rawCat?.generalCodePrefixes) ?: cleanStringList(baseCat?.generalCodePrefixes),
                generalCollegeKeywords = cleanStringList(rawCat?.generalCollegeKeywords) ?: cleanStringList(baseCat?.generalCollegeKeywords),
                generalNameKeywords = cleanStringList(rawCat?.generalNameKeywords) ?: cleanStringList(baseCat?.generalNameKeywords),
                majorPlanKeywords = cleanStringList(rawCat?.majorPlanKeywords) ?: cleanStringList(baseCat?.majorPlanKeywords),
                generalPlanKeywords = cleanStringList(rawCat?.generalPlanKeywords) ?: cleanStringList(baseCat?.generalPlanKeywords),
                generalSubmodulePresets = presets,
                nonSelectableKeywords = cleanStringList(rawCat?.nonSelectableKeywords) ?: cleanStringList(baseCat?.nonSelectableKeywords),
                generalSubmoduleShortLabels = cleanShortLabels,
                mergedGeneralModuleAliases = cleanMergedAliases,
                specialInProgressCourseMappings = cleanSpecialMappings
            )
        }

        val rawPub = raw.publicTermOverrides
        val basePub = baseline.publicTermOverrides
        val pubCfg = if (rawPub == null && basePub == null) {
            null
        } else {
            val rules = rawPub?.rules?.let { safeList(it) }?.map { r ->
                PublicTermRule(
                    courses = safeList(r.courses).mapNotNull { safeStr(it).takeIf(String::isNotBlank) },
                    minStudyTerm = if (r.minStudyTerm > 0) r.minStudyTerm else 1,
                    note = safeStr(r.note)
                )
            } ?: basePub?.rules.orEmpty()
            PublicTermOverridesConfig(
                overridePlanTerm = rawPub?.overridePlanTerm ?: basePub?.overridePlanTerm ?: true,
                rules = rules
            )
        }

        val rawEng = raw.englishTracks
        val baseEng = baseline.englishTracks
        val engCfg = if (rawEng == null && baseEng == null) {
            null
        } else {
            val cleanedMap = rawEng?.byCategory?.let { rawCatMap ->
                val map = linkedMapOf<String, Map<String, List<String>>>()
                for ((catKey, stageMap) in rawCatMap) {
                    val safeStageMap: Map<String, List<String>> = safeObj(stageMap, emptyMap())
                    val cleanedStages = linkedMapOf<String, List<String>>()
                    for ((termKey, courseList) in safeStageMap) {
                        cleanedStages[safeStr(termKey)] = safeList(courseList).mapNotNull { safeStr(it).takeIf(String::isNotBlank) }
                    }
                    if (safeStr(catKey).isNotBlank()) {
                        map[safeStr(catKey)] = cleanedStages
                    }
                }
                map
            } ?: baseEng?.byCategory.orEmpty()
            EnglishTracksConfig(
                overridePlanTerm = rawEng?.overridePlanTerm ?: baseEng?.overridePlanTerm ?: true,
                byCategory = cleanedMap
            )
        }

        val rawDropWin = raw.dropOnlyDailyWindow
        val baseDropWin = baseline.dropOnlyDailyWindow
        val dropWinCfg = if (rawDropWin == null && baseDropWin == null) {
            null
        } else {
            DropOnlyDailyWindowConfig(
                enabled = rawDropWin?.enabled ?: baseDropWin?.enabled,
                startTime = rawDropWin?.startTime?.trim()?.takeIf(String::isNotBlank) ?: baseDropWin?.startTime,
                endTime = rawDropWin?.endTime?.trim()?.takeIf(String::isNotBlank) ?: baseDropWin?.endTime,
                note = rawDropWin?.note?.trim()?.takeIf(String::isNotBlank) ?: baseDropWin?.note
            )
        }

        val windowsCfg = raw.selectionWindows?.let { normalizeSelectionWindows(it) } ?: baseline.selectionWindows

        return SandboxRulesConfig(
            schemaVersion = raw.schemaVersion ?: baseline.schemaVersion,
            targetSemester = semCfg,
            creditLimit = limitCfg,
            campusChoices = campusList,
            categoryRules = catCfg,
            publicTermOverrides = pubCfg,
            englishTracks = engCfg,
            dropOnlyDailyWindow = dropWinCfg,
            selectionWindows = windowsCfg
        )
    }

    fun normalizeSelectionWindows(raw: List<SelectionWindowConfig>?): List<SelectionWindowConfig> {
        return safeList(raw).map { item ->
            val rawMap: Map<String, String> = safeObj(item.gradeStartTimes, emptyMap())
            val cleanedGrades = linkedMapOf<String, String>()
            for ((k, v) in rawMap) {
                val safeKey = safeStr(k).trim()
                val safeVal = safeStr(v).trim()
                if (safeKey.isNotBlank() && safeVal.isNotBlank()) {
                    cleanedGrades[safeKey] = safeVal
                }
            }
            SelectionWindowConfig(
                semesterId = safeStr(item.semesterId).trim(),
                roundName = safeStr(item.roundName).trim(),
                startTime = safeStr(item.startTime).trim(),
                endTime = safeStr(item.endTime).trim(),
                gradeStartTimes = cleanedGrades
            )
        }
    }
}

package cn.edu.usst.jwgl.data.academic

import android.content.Context
import android.util.Log
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.SpecialInProgressCourseMapping
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.network.CourseCatalogService
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.data.sandbox.CreditGapRuleMatcher
import cn.edu.usst.jwgl.util.SemesterHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 本学期在修通识/综合素养课程补齐协作者（服务于「成绩查询 -> 学分节点视图」）。
 *
 * 背景：正方教务「学生学业情况查询」接口不会把本学期在修的“通识-综合素养类”等课程
 * （例如网课/未排课或《科学与工程伦理(39850000)》）标记为在修返回。
 */
object AcademicInProgressSupplementer {

    private const val TAG = "AcademicSupplementer"
    private const val CATALOG_TIMEOUT_MS = 4_000L

    data class TimetableCourseCandidate(
        val code: String,
        val name: String,
        val credit: Double,
        val courseType: String,
        val termLabel: String
    )

    data class ResolvedSupplementCandidate(
        val candidate: TimetableCourseCandidate,
        val affiliation: String,
        val resolvedCredit: Double
    )

    data class SupplementOutcome(
        val progress: AcademicProgress,
        val flatCourses: List<AcademicCourse>,
        val addedCourses: List<AcademicCourse>,
        val changed: Boolean
    )

    fun extractUniqueCurrentTermCourses(
        timetable: TimetableData?,
        termLabel: String = ""
    ): List<TimetableCourseCandidate> {
        if (timetable == null) return emptyList()
        val effectiveTerm = termLabel.ifBlank {
            val sem = SemesterHelper.getCurrentSemester()
            val xnm = timetable.academicYear.ifBlank { sem.first }
            val xqm = timetable.semester.ifBlank { sem.second }
            val xqNum = when (xqm) {
                "3" -> "1"
                "12" -> "2"
                "16" -> "3"
                else -> xqm
            }
            val startYr = xnm.toIntOrNull()
            if (startYr != null) "${startYr}-${startYr + 1} $xqNum" else "$xnm $xqNum"
        }

        val map = LinkedHashMap<String, TimetableCourseCandidate>()
        for (c in timetable.courses) {
            val code = c.courseCode.trim()
            val name = c.name.trim()
            val key = code.ifBlank { name }
            if (key.isBlank()) continue
            val prev = map[key]
            if (prev == null) {
                map[key] = TimetableCourseCandidate(
                    code = code,
                    name = name,
                    credit = c.credit.coerceAtLeast(0.0),
                    courseType = c.courseType.trim(),
                    termLabel = effectiveTerm
                )
            } else {
                map[key] = prev.copy(
                    credit = maxOf(prev.credit, c.credit.coerceAtLeast(0.0)),
                    courseType = prev.courseType.ifBlank { c.courseType.trim() }
                )
            }
        }
        for (u in timetable.unscheduledCourses.orEmpty()) {
            val code = u.courseCode.trim()
            val name = u.name.trim()
            val key = code.ifBlank { name }
            if (key.isBlank()) continue
            val prev = map[key]
            if (prev == null) {
                map[key] = TimetableCourseCandidate(
                    code = code,
                    name = name,
                    credit = u.credit.coerceAtLeast(0.0),
                    courseType = u.courseType.trim(),
                    termLabel = effectiveTerm
                )
            } else {
                map[key] = prev.copy(
                    credit = maxOf(prev.credit, u.credit.coerceAtLeast(0.0)),
                    courseType = prev.courseType.ifBlank { u.courseType.trim() }
                )
            }
        }
        return map.values.toList()
    }

    fun matchSpecialMapping(code: String, name: String): SpecialInProgressCourseMapping? =
        CreditGapRuleMatcher.matchSpecialInProgressMapping(code, name)

    fun isGeneralOrEthicsAffiliation(affiliation: String): Boolean {
        val aff = affiliation.trim()
        if (aff.isBlank()) return false
        if (aff == "通识课程" || aff == "任选类") return false
        if (aff.contains("综合素养") || aff.contains("伦理") || aff.contains("通识")) return true
        if (CourseCatalogService.KNOWN_GENERAL_MODULES.any { mod ->
                aff.equals(mod, ignoreCase = true) ||
                    aff.contains(mod, ignoreCase = true) ||
                    mod.contains(aff, ignoreCase = true)
            }
        ) {
            return true
        }
        return CreditGapRuleMatcher.DEFAULT_MERGED_GENERAL_ALIASES
            .flatMap { it.sourceModules }
            .any { src -> aff.contains(src, ignoreCase = true) || src.contains(aff, ignoreCase = true) }
    }

    fun stripPreviousSupplements(progress: AcademicProgress): AcademicProgress {
        val cleaned = LinkedHashMap<String, List<AcademicCourse>>()
        for ((k, list) in progress.coursesByCategory) {
            val filtered = list.filterNot { it.isSupplementedFromTimetable }
            if (filtered.isNotEmpty()) {
                cleaned[k] = filtered
            }
        }
        return progress.copy(coursesByCategory = cleaned)
    }

    fun stripPreviousSupplements(flatCourses: List<AcademicCourse>): List<AcademicCourse> =
        flatCourses.filterNot { it.isSupplementedFromTimetable }

    private fun collectKnownCourseKeys(
        progress: AcademicProgress,
        flatCourses: List<AcademicCourse>
    ): Pair<Set<String>, Set<String>> {
        val codes = HashSet<String>()
        val names = HashSet<String>()
        val all = progress.coursesByCategory.values.asSequence().flatten() + flatCourses.asSequence()
        for (ac in all) {
            if (ac.isSupplementedFromTimetable) continue
            val code = ac.code.trim()
            val name = ac.name.trim()
            if (code.isNotEmpty()) codes.add(code)
            if (name.isNotEmpty()) names.add(name.lowercase())
        }
        return codes to names
    }

    fun applySupplementsToProgress(
        progress: AcademicProgress,
        flatCourses: List<AcademicCourse>,
        resolved: List<ResolvedSupplementCandidate>,
        studentGrade: String = ""
    ): SupplementOutcome {
        val cleanProgress = stripPreviousSupplements(progress)
        val cleanFlat = stripPreviousSupplements(flatCourses)
        val allLeaves = CreditGapRuleMatcher.collectLeafCreditCategories(cleanProgress.categories)
        if (allLeaves.isEmpty() || resolved.isEmpty()) {
            val changed = cleanProgress.coursesByCategory != progress.coursesByCategory ||
                cleanFlat.size != flatCourses.size
            return SupplementOutcome(cleanProgress, cleanFlat, emptyList(), changed)
        }

        val parentNames = CreditGapRuleMatcher.buildLeafParentNameMap(cleanProgress.categories)
        val (knownCodes, knownNames) = collectKnownCourseKeys(cleanProgress, cleanFlat)
        val updatedMap = LinkedHashMap<String, MutableList<AcademicCourse>>()
        cleanProgress.coursesByCategory.forEach { (k, v) -> updatedMap[k] = v.toMutableList() }
        val updatedFlat = cleanFlat.toMutableList()
        val added = mutableListOf<AcademicCourse>()

        for (item in resolved) {
            val cand = item.candidate
            val code = cand.code.trim()
            val name = cand.name.trim()
            if ((code.isNotEmpty() && code in knownCodes) ||
                (name.isNotEmpty() && name.lowercase() in knownNames)
            ) {
                continue
            }
            if (!isGeneralOrEthicsAffiliation(item.affiliation) && matchSpecialMapping(code, name) == null) {
                continue
            }

            val leaf = CreditGapRuleMatcher.matchGapModuleForCourse(
                kcdm = code,
                kcmc = name,
                subModule = item.affiliation,
                academicCourses = cleanFlat,
                leafCategories = allLeaves,
                coursesByCategory = cleanProgress.coursesByCategory,
                parentNamesByLeafId = parentNames,
                studentGrade = studentGrade
            ) ?: continue

            val existingLeafCourses = updatedMap[leaf.id].orEmpty()
            val alreadyInLeaf = existingLeafCourses.any { ec ->
                (code.isNotEmpty() && ec.code.trim() == code) ||
                    (name.isNotEmpty() && ec.name.trim().equals(name, ignoreCase = true))
            }
            if (alreadyInLeaf) continue

            val synthetic = AcademicCourse(
                name = name.ifBlank { code },
                code = code,
                credits = item.resolvedCredit.coerceAtLeast(0.0),
                term = cand.termLabel,
                score = "",
                status = "inProgress",
                courseNature = item.affiliation,
                categoryId = leaf.id,
                categoryName = leaf.name,
                isSupplementedFromTimetable = true
            )
            updatedMap.getOrPut(leaf.id) { mutableListOf() }.add(synthetic)
            updatedFlat.add(synthetic)
            added.add(synthetic)
        }

        val finalProgress = cleanProgress.copy(coursesByCategory = updatedMap)
        val changed = finalProgress.coursesByCategory != progress.coursesByCategory ||
            updatedFlat != flatCourses
        return SupplementOutcome(
            progress = finalProgress,
            flatCourses = updatedFlat,
            addedCourses = added,
            changed = changed
        )
    }

    fun computeInProgressCreditsByNodeTree(
        progress: AcademicProgress,
        extraFlatCourses: List<AcademicCourse> = emptyList()
    ): Map<String, Double> {
        val result = LinkedHashMap<String, Double>()
        val flatByCatId = extraFlatCourses.filter { it.categoryId.isNotBlank() }.groupBy { it.categoryId }

        fun collectUniqueInProgress(cat: CreditCategory): Map<String, Double> {
            val courseCredits = LinkedHashMap<String, Double>()
            if (cat.children.isEmpty()) {
                val combined = progress.coursesByCategory[cat.id].orEmpty() + flatByCatId[cat.id].orEmpty()
                for (ac in combined) {
                    if (!ac.isInProgress) continue
                    val key = ac.code.trim().ifBlank { ac.name.trim() }
                    if (key.isEmpty()) continue
                    val prev = courseCredits[key]
                    if (prev == null || ac.credits > prev) {
                        courseCredits[key] = ac.credits
                    }
                }
            } else {
                for (child in cat.children) {
                    val childMap = collectUniqueInProgress(child)
                    for ((k, v) in childMap) {
                        val prev = courseCredits[k]
                        if (prev == null || v > prev) {
                            courseCredits[k] = v
                        }
                    }
                }
                for (ac in progress.coursesByCategory[cat.id].orEmpty()) {
                    if (!ac.isInProgress) continue
                    val key = ac.code.trim().ifBlank { ac.name.trim() }
                    if (key.isEmpty()) continue
                    val prev = courseCredits[key]
                    if (prev == null || ac.credits > prev) {
                        courseCredits[key] = ac.credits
                    }
                }
            }
            val sum = courseCredits.values.sum()
            if (sum > 0.0 && cat.id.isNotBlank()) {
                result[cat.id] = sum
            }
            return courseCredits
        }

        for (root in progress.categories) {
            collectUniqueInProgress(root)
        }
        return result
    }

    suspend fun supplementProgressWithCurrentTimetable(
        context: Context,
        progress: AcademicProgress,
        flatCourses: List<AcademicCourse>,
        studentGrade: String = "",
        currentTimetableOverride: TimetableData? = null,
        verifyUnloadedLeafOnline: Boolean = false
    ): SupplementOutcome = withContext(Dispatchers.IO) {
        val cleanProgress = stripPreviousSupplements(progress)
        val cleanFlat = stripPreviousSupplements(flatCourses)
        val sid = AuthPreferences.currentStudentId(context)
        val cacheManager = DataCacheManager.getInstance(context)
        val (curXnm, curXqm) = SemesterHelper.getCurrentSemester()

        val curTimetable = currentTimetableOverride?.takeIf {
            (it.academicYear.isBlank() || it.academicYear == curXnm) &&
                (it.semester.isBlank() || it.semester == curXqm)
        } ?: cacheManager.getTimetable(curXnm, curXqm, sid.ifBlank { null })
            ?: run {
                val fetched = withTimeoutOrNull(CATALOG_TIMEOUT_MS) {
                    JwglClient.fetchTimetableStandard(curXnm, curXqm, context).getOrNull()
                        ?.takeIf { it.courses.isNotEmpty() || !it.unscheduledCourses.isNullOrEmpty() }
                        ?: JwglClient.fetchTimetableFast(curXnm, curXqm, context).getOrNull()
                }
                if (fetched != null) {
                    cacheManager.saveTimetable(curXnm, curXqm, fetched, sid.ifBlank { null })
                }
                fetched
            }

        val candidates = extractUniqueCurrentTermCourses(curTimetable)
        if (candidates.isEmpty()) {
            val changed = cleanProgress.coursesByCategory != progress.coursesByCategory ||
                cleanFlat.size != flatCourses.size
            return@withContext SupplementOutcome(cleanProgress, cleanFlat, emptyList(), changed)
        }

        val (knownCodes, knownNames) = collectKnownCourseKeys(cleanProgress, cleanFlat)
        val missing = candidates.filter { cand ->
            val code = cand.code.trim()
            val name = cand.name.trim()
            !(code.isNotEmpty() && code in knownCodes) &&
                !(name.isNotEmpty() && name.lowercase() in knownNames)
        }
        if (missing.isEmpty()) {
            val changed = cleanProgress.coursesByCategory != progress.coursesByCategory ||
                cleanFlat.size != flatCourses.size
            return@withContext SupplementOutcome(cleanProgress, cleanFlat, emptyList(), changed)
        }

        val semaphore = Semaphore(4)
        val resolved = coroutineScope {
            missing.map { cand ->
                async {
                    semaphore.withPermit {
                        resolveCandidateAffiliation(context, cand)
                    }
                }
            }.awaitAll().filterNotNull()
        }

        var workingProgress = cleanProgress
        if (verifyUnloadedLeafOnline && resolved.isNotEmpty()) {
            val allLeaves = CreditGapRuleMatcher.collectLeafCreditCategories(workingProgress.categories)
            val parentNames = CreditGapRuleMatcher.buildLeafParentNameMap(workingProgress.categories)
            val unloadedLeafIds = resolved.mapNotNull { item ->
                CreditGapRuleMatcher.matchGapModuleForCourse(
                    kcdm = item.candidate.code,
                    kcmc = item.candidate.name,
                    subModule = item.affiliation,
                    academicCourses = cleanFlat,
                    leafCategories = allLeaves,
                    coursesByCategory = workingProgress.coursesByCategory,
                    parentNamesByLeafId = parentNames,
                    studentGrade = studentGrade
                )?.id
            }.distinct().filter { workingProgress.coursesByCategory[it].isNullOrEmpty() }

            if (unloadedLeafIds.isNotEmpty()) {
                val fetchedLeaves = linkedMapOf<String, List<AcademicCourse>>()
                coroutineScope {
                    unloadedLeafIds.map { leafId ->
                        async {
                            semaphore.withPermit {
                                val list = withTimeoutOrNull(CATALOG_TIMEOUT_MS) {
                                    JwglClient.fetchCreditCategoryCourses(leafId, sid, context).getOrNull()
                                }
                                if (!list.isNullOrEmpty()) {
                                    leafId to list.map { it.copy(categoryId = leafId) }
                                } else {
                                    null
                                }
                            }
                        }
                    }.awaitAll().forEach { pair ->
                        if (pair != null) fetchedLeaves[pair.first] = pair.second
                    }
                }
                if (fetchedLeaves.isNotEmpty()) {
                    val mergedMap = LinkedHashMap(workingProgress.coursesByCategory)
                    mergedMap.putAll(fetchedLeaves)
                    workingProgress = workingProgress.copy(coursesByCategory = mergedMap)
                }
            }
        }

        applySupplementsToProgress(
            progress = workingProgress,
            flatCourses = cleanFlat,
            resolved = resolved,
            studentGrade = studentGrade
        )
    }

    private suspend fun resolveCandidateAffiliation(
        context: Context,
        cand: TimetableCourseCandidate
    ): ResolvedSupplementCandidate? {
        val code = cand.code.trim()
        val name = cand.name.trim()
        val special = matchSpecialMapping(code, name)

        var affiliation = CourseCatalogService.getAffiliation(code, name).trim()
        var credit = cand.credit.takeIf { it > 0.0 }
            ?: CourseCatalogService.getCachedCredit(code, name)
            ?: 0.0

        val shouldQueryCatalog = code.isNotEmpty() &&
            !CourseCatalogService.hasAuthoritativeAffiliation(code) &&
            !CourseCatalogService.hasKnownEmptyAffiliation(code)
        if (shouldQueryCatalog) {
            try {
                val info = withTimeoutOrNull(CATALOG_TIMEOUT_MS) {
                    CourseCatalogService.queryCourseByCode(context, code).getOrNull()
                }
                if (info != null) {
                    if (info.courseAffiliation.isNotBlank()) {
                        affiliation = info.courseAffiliation.trim()
                    }
                    if (credit <= 0.0 && info.credit > 0f) {
                        credit = info.credit.toDouble()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Catalog lookup failed for $code $name", e)
            }
        }

        val isGenericAff = affiliation.isBlank() || affiliation == "通识课程" || affiliation == "任选类"
        if (isGenericAff && special != null) {
            affiliation = special.targetAffiliation.trim()
        }
        if (credit <= 0.0 && special != null && special.defaultCredits > 0.0) {
            credit = special.defaultCredits
        }

        if (affiliation.isBlank()) return null
        if (!isGeneralOrEthicsAffiliation(affiliation) && special == null) return null

        return ResolvedSupplementCandidate(
            candidate = cand,
            affiliation = affiliation,
            resolvedCredit = credit.coerceAtLeast(0.0)
        )
    }
}

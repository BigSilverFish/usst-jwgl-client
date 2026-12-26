package cn.edu.usst.jwgl.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CachedSelectionPreviewSnapshot
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.TeachingClass
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

data class CachedFullPlanBundle(
    val progress: AcademicProgress,
    val flatCourses: List<AcademicCourse>,
    val updatedAt: Long,
    val supplementedTerm: String = ""
)

/**
 * 选课沙盘本地持久化管理器（按账号与学期隔离，支持多方案与全树培养计划缓存）
 */
class SandboxPlanManager(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val TAG = "SandboxPlanManager"
        private const val PREF_NAME = "usst_sandbox_plans"
        private const val PREFIX_PLANS = "plans_"
        private const val PREFIX_ACTIVE = "active_plan_"
        private const val PREFIX_AUTH_CATALOG = "auth_catalog_"
        private const val PLAN_CACHE_FILE_PREFIX = "sandbox_academic_tree_"
        private const val PREVIEW_SNAPSHOT_FILE_PREFIX = "sandbox_preview_snapshot_"
        private val shareGson = Gson()

        fun formatAccountPrefix(studentId: String?): String {
            val trimmed = studentId?.trim().orEmpty()
            return if (trimmed.isNotBlank()) "${trimmed}_" else "default_"
        }

        /**
         * 将方案序列化为适合跨账号分享的可移植 JSON（剥离官方预置隐私及运行时令牌）
         */
        fun exportShareJson(plan: SandboxPlan): String {
            val sanitizedEntries = plan.entries
                .filter { it.actionType != EntryActionType.PRESET_KEEP && it.status != EntryStatus.DROPPED }
                .map {
                    it.copy(
                        doJxbId = "",
                        status = EntryStatus.PENDING,
                        submitResult = null
                    )
                }
                .toMutableList()
            val shareCopy = SandboxPlan(
                id = plan.id,
                name = plan.name,
                semesterCode = plan.semesterCode,
                entries = sanitizedEntries,
                campusOverride = plan.campusOverride
            )
            return shareGson.toJson(shareCopy)
        }

        /**
         * 从分享 JSON 解析出适配当前学号与官方预置课表的新方案
         */
        fun parseImportedPlan(
            rawJson: String,
            targetSemesterCode: String,
            latestPresets: List<SandboxEntry> = emptyList()
        ): Result<SandboxPlan> {
            val cleaned = rawJson.trim().removePrefix("\uFEFF")
            if (!cleaned.startsWith("{")) {
                return Result.failure(IllegalArgumentException("格式无效：请粘贴完整的方案 JSON 文本"))
            }
            return try {
                val rawPlan = shareGson.fromJson(cleaned, SandboxPlan::class.java)
                    ?: return Result.failure(IllegalArgumentException("无法解析方案 JSON"))
                val normalized = GsonSafeNormalizer.normalizeSandboxPlan(rawPlan)

                val presetsByCode = latestPresets
                    .filter { it.kcdm.isNotBlank() }
                    .groupBy { it.kcdm }

                val adaptedEntries = mutableListOf<SandboxEntry>()
                var order = 1
                for (entry in normalized.entries) {
                    if (entry.actionType == EntryActionType.PRESET_KEEP || entry.status == EntryStatus.DROPPED) {
                        continue
                    }
                    if (entry.kcmc.isBlank() && entry.kcdm.isBlank()) continue

                    val matchedLocalPreset = presetsByCode[entry.kcdm]?.firstOrNull()
                    if (entry.actionType == EntryActionType.SWITCH && matchedLocalPreset != null) {
                        // 若与本人的预置原班恰好同一个班，则无需换班
                        if (entry.bjdm.isNotBlank() && entry.bjdm == matchedLocalPreset.bjdm) {
                            continue
                        }
                        adaptedEntries.add(
                            entry.copy(
                                id = java.util.UUID.randomUUID().toString(),
                                doJxbId = "",
                                actionType = EntryActionType.SWITCH,
                                replaceTargetJxbId = matchedLocalPreset.jxbId.ifBlank { matchedLocalPreset.effectiveKey },
                                replaceTargetBjdm = matchedLocalPreset.bjdm,
                                replaceTargetCourseName = matchedLocalPreset.kcmc,
                                priority = order++,
                                status = EntryStatus.PENDING,
                                submitResult = null
                            )
                        )
                    } else {
                        adaptedEntries.add(
                            entry.copy(
                                id = java.util.UUID.randomUUID().toString(),
                                doJxbId = "",
                                actionType = if (matchedLocalPreset != null) EntryActionType.SWITCH else EntryActionType.ADD,
                                replaceTargetJxbId = matchedLocalPreset?.let { it.jxbId.ifBlank { it.effectiveKey } } ?: "",
                                replaceTargetBjdm = matchedLocalPreset?.bjdm ?: "",
                                replaceTargetCourseName = matchedLocalPreset?.kcmc ?: "",
                                priority = order++,
                                status = EntryStatus.PENDING,
                                submitResult = null
                            )
                        )
                    }
                }

                // 合并本人官方预置底图（匹配了换班则标记原班为 REPLACED_OUT）
                val switchedTargets = adaptedEntries
                    .filter { it.actionType == EntryActionType.SWITCH }
                    .flatMap { listOfNotNull(it.replaceTargetJxbId.ifBlank { null }, it.replaceTargetBjdm.ifBlank { null }) }
                    .toSet()

                val finalEntries = mutableListOf<SandboxEntry>()
                for (preset in latestPresets) {
                    val isReplaced = (preset.jxbId.isNotBlank() && preset.jxbId in switchedTargets) ||
                        (preset.bjdm.isNotBlank() && preset.bjdm in switchedTargets)
                    finalEntries.add(
                        preset.copy(
                            status = if (isReplaced) EntryStatus.REPLACED_OUT else EntryStatus.PENDING
                        )
                    )
                }
                finalEntries.addAll(adaptedEntries)

                val baseName = normalized.name.trim().ifBlank { "导入方案" }
                Result.success(
                    SandboxPlan(
                        name = "$baseName (导入)",
                        semesterCode = targetSemesterCode,
                        entries = finalEntries,
                        campusOverride = normalized.campusOverride
                    )
                )
            } catch (e: Exception) {
                Result.failure(IllegalArgumentException("JSON 解析失败：${e.message ?: "格式错误"}"))
            }
        }

        /**
         * 将官方预置课表同步至方案条目集合，同时保留用户已有的 ADD / SWITCH 规划。
         * @param allowClearAll 为 true 时，若最新官方预置为空，则清理由其他途径残留的 PRESET_KEEP 条目。
         */
        fun reconcilePresetEntries(
            entries: MutableList<SandboxEntry>,
            latestPresets: List<SandboxEntry>,
            allowClearAll: Boolean = false
        ): Boolean {
            if (latestPresets.isEmpty() && !allowClearAll) return false
            var changed = false

            val existingPresetsByKey = entries
                .filter { it.actionType == EntryActionType.PRESET_KEEP }
                .associateBy { it.jxbId.ifBlank { it.effectiveKey } }

            val switchedTargets = entries
                .filter { it.actionType == EntryActionType.SWITCH && it.status != EntryStatus.DROPPED }
                .flatMap { listOfNotNull(it.replaceTargetJxbId.ifBlank { null }, it.replaceTargetBjdm.ifBlank { null }) }
                .toSet()

            val latestKeys = latestPresets.map { it.jxbId.ifBlank { it.effectiveKey } }.toSet()

            val removed = entries.removeAll { entry ->
                entry.actionType == EntryActionType.PRESET_KEEP &&
                    entry.jxbId.ifBlank { entry.effectiveKey } !in latestKeys
            }
            if (removed) changed = true

            for (preset in latestPresets) {
                val key = preset.jxbId.ifBlank { preset.effectiveKey }
                val existing = existingPresetsByKey[key]
                val isReplacedOut = (preset.jxbId.isNotBlank() && preset.jxbId in switchedTargets) ||
                    (preset.bjdm.isNotBlank() && preset.bjdm in switchedTargets)
                val desiredStatus = if (isReplacedOut) EntryStatus.REPLACED_OUT else EntryStatus.PENDING

                if (existing == null) {
                    entries.add(0, preset.copy(status = desiredStatus))
                    changed = true
                } else {
                    val idx = entries.indexOf(existing)
                    if (idx >= 0 && (existing.slots != preset.slots || existing.status != desiredStatus || existing.kchId != preset.kchId)) {
                        entries[idx] = preset.copy(
                            id = existing.id,
                            status = desiredStatus
                        )
                        changed = true
                    }
                }
            }
            return changed
        }
    }

    private fun accountPrefix(studentId: String? = null): String {
        val sid = if (!studentId.isNullOrBlank()) studentId else AuthPreferences.currentStudentId(context)
        return formatAccountPrefix(sid)
    }

    private fun plansKey(semesterCode: String, studentId: String? = null): String =
        "${accountPrefix(studentId)}${PREFIX_PLANS}$semesterCode"

    private fun activeKey(semesterCode: String, studentId: String? = null): String =
        "${accountPrefix(studentId)}${PREFIX_ACTIVE}$semesterCode"

    fun loadPlans(semesterCode: String, studentId: String? = null): List<SandboxPlan> {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.loadDemoSandboxPlans(semesterCode)
        }
        val json = prefs.getString(plansKey(semesterCode, studentId), null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<SandboxPlan>>() {}.type
            gson.fromJson<List<SandboxPlan>>(json, type)
                ?.map { GsonSafeNormalizer.normalizeSandboxPlan(it) }
                ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse sandbox plans for $semesterCode", e)
            emptyList()
        }
    }

    private fun persistPlans(semesterCode: String, plans: List<SandboxPlan>, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.saveDemoSandboxPlans(semesterCode, plans)
            return
        }
        prefs.edit().putString(plansKey(semesterCode, studentId), gson.toJson(plans)).apply()
    }

    fun getOrCreateActivePlan(
        semesterCode: String,
        defaultName: String = "主选方案",
        studentId: String? = null
    ): SandboxPlan {
        val plans = loadPlans(semesterCode, studentId).toMutableList()
        if (plans.isEmpty()) {
            val created = SandboxPlan(name = defaultName, semesterCode = semesterCode)
            plans.add(created)
            persistPlans(semesterCode, plans, studentId)
            setActivePlan(semesterCode, created.id, studentId)
            return created
        }
        val activeId = if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.getDemoActivePlanId(semesterCode)
        } else {
            prefs.getString(activeKey(semesterCode, studentId), null)
        }
        return plans.find { it.id == activeId } ?: plans.first().also {
            setActivePlan(semesterCode, it.id, studentId)
        }
    }

    fun setActivePlan(semesterCode: String, planId: String, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.setDemoActivePlanId(semesterCode, planId)
            return
        }
        prefs.edit().putString(activeKey(semesterCode, studentId), planId).apply()
    }

    fun savePlan(plan: SandboxPlan, studentId: String? = null) {
        plan.updatedAt = System.currentTimeMillis()
        val plans = loadPlans(plan.semesterCode, studentId).toMutableList()
        val idx = plans.indexOfFirst { it.id == plan.id }
        if (idx >= 0) {
            plans[idx] = plan
        } else {
            plans.add(plan)
        }
        persistPlans(plan.semesterCode, plans, studentId)
    }

    fun createPlan(
        name: String,
        semesterCode: String,
        presetEntries: List<SandboxEntry> = emptyList(),
        activate: Boolean = true,
        studentId: String? = null
    ): SandboxPlan {
        val cleanName = name.trim().ifBlank { "备选方案" }
        val newPlan = SandboxPlan(
            name = cleanName,
            semesterCode = semesterCode,
            entries = presetEntries.map { it.copy() }.toMutableList()
        )
        savePlan(newPlan, studentId)
        if (activate) {
            setActivePlan(semesterCode, newPlan.id, studentId)
        }
        return newPlan
    }

    fun duplicatePlan(
        source: SandboxPlan,
        newName: String,
        activate: Boolean = true,
        studentId: String? = null
    ): SandboxPlan {
        val copiedEntries = source.entries.map { entry ->
            entry.copy(
                id = java.util.UUID.randomUUID().toString(),
                status = if (entry.status == EntryStatus.REPLACED_OUT) EntryStatus.REPLACED_OUT else EntryStatus.PENDING,
                submitResult = null
            )
        }.toMutableList()
        val newPlan = SandboxPlan(
            name = newName.trim().ifBlank { "${source.name} (副本)" },
            semesterCode = source.semesterCode,
            entries = copiedEntries,
            campusOverride = source.campusOverride
        )
        savePlan(newPlan, studentId)
        if (activate) {
            setActivePlan(source.semesterCode, newPlan.id, studentId)
        }
        return newPlan
    }

    fun renamePlan(semesterCode: String, planId: String, newName: String, studentId: String? = null) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val plans = loadPlans(semesterCode, studentId).toMutableList()
        val target = plans.find { it.id == planId } ?: return
        target.name = trimmed
        target.updatedAt = System.currentTimeMillis()
        persistPlans(semesterCode, plans, studentId)
    }

    fun deletePlan(semesterCode: String, planId: String, studentId: String? = null): SandboxPlan? {
        val plans = loadPlans(semesterCode, studentId).toMutableList()
        if (plans.size <= 1) return plans.firstOrNull()
        plans.removeAll { it.id == planId }
        persistPlans(semesterCode, plans, studentId)
        val activeId = if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.getDemoActivePlanId(semesterCode)
        } else {
            prefs.getString(activeKey(semesterCode, studentId), null)
        }
        val nextActive = if (activeId == planId) plans.firstOrNull() else plans.find { it.id == activeId } ?: plans.firstOrNull()
        if (nextActive != null) {
            setActivePlan(semesterCode, nextActive.id, studentId)
        }
        return nextActive
    }

    /**
     * 将从 xskbcx 拉取到的下学期预置课程同步进方案，同时完好保留已建立的 SWITCH 换班映射状态。
     */
    fun syncPresetCourses(
        plan: SandboxPlan,
        latestPresets: List<SandboxEntry>,
        studentId: String? = null,
        allowClearAll: Boolean = false
    ): Boolean {
        val changed = reconcilePresetEntries(plan.entries, latestPresets, allowClearAll = allowClearAll)
        if (changed) {
            savePlan(plan, studentId)
        }
        return changed
    }

    fun saveAuthoritativeCatalog(
        semesterCode: String,
        catalog: AuthoritativeSelectionCatalog,
        studentId: String? = null
    ) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val key = "${accountPrefix(studentId)}${PREFIX_AUTH_CATALOG}$semesterCode"
        prefs.edit().putString(key, gson.toJson(catalog)).apply()
    }

    fun getAuthoritativeCatalog(
        semesterCode: String,
        studentId: String? = null
    ): AuthoritativeSelectionCatalog? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return null
        val key = "${accountPrefix(studentId)}${PREFIX_AUTH_CATALOG}$semesterCode"
        val json = prefs.getString(key, null) ?: return null
        return try {
            val raw = gson.fromJson(json, AuthoritativeSelectionCatalog::class.java) ?: return null
            AuthoritativeSelectionCatalog(
                semesterCode = raw.semesterCode.orEmpty(),
                roundName = raw.roundName.orEmpty(),
                updatedAt = raw.updatedAt,
                byCode = raw.byCode.orEmpty(),
                byName = raw.byName.orEmpty()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached authoritative catalog for $semesterCode", e)
            null
        }
    }

    // --- Full Academic Plan Tree Cache ---

    private fun planTreeCacheFile(studentId: String? = null): File {
        val safe = accountPrefix(studentId).replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(context.filesDir, "${PLAN_CACHE_FILE_PREFIX}${safe}v1.enc")
    }

    fun saveFullAcademicPlan(bundle: CachedFullPlanBundle, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val json = gson.toJson(bundle)
        try {
            ScheduleCacheCrypto.encryptAndWrite(context, planTreeCacheFile(studentId), json)
        } catch (e: Exception) {
            Log.w(TAG, "Encrypted full plan cache write failed, falling back to prefs", e)
            prefs.edit().putString("${accountPrefix(studentId)}full_plan_json", json).apply()
        }
    }

    fun getFullAcademicPlan(studentId: String? = null): CachedFullPlanBundle? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return null
        val file = planTreeCacheFile(studentId)
        val json = try {
            if (file.exists()) ScheduleCacheCrypto.readAndDecrypt(context, file) else null
        } catch (e: Exception) {
            Log.w(TAG, "Encrypted full plan cache read failed", e)
            null
        } ?: prefs.getString("${accountPrefix(studentId)}full_plan_json", null)

        if (json.isNullOrBlank()) return null
        return try {
            gson.fromJson(json, CachedFullPlanBundle::class.java)
                ?.let { GsonSafeNormalizer.normalizeFullPlanBundle(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached full academic plan", e)
            null
        }
    }

    // --- Selection Preview Offline Snapshot Cache ---

    private fun previewSnapshotFile(semesterCode: String, studentId: String? = null): File {
        val safeAccount = accountPrefix(studentId).replace(Regex("[^A-Za-z0-9_-]"), "_")
        val safeSem = semesterCode.trim().ifBlank { "default" }.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(context.filesDir, "${PREVIEW_SNAPSHOT_FILE_PREFIX}${safeAccount}${safeSem}_v1.enc")
    }

    @Synchronized
    fun savePreviewSnapshot(snapshot: CachedSelectionPreviewSnapshot, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val sanitized = snapshot.sanitizedForStorage()
        val json = gson.toJson(sanitized)
        try {
            ScheduleCacheCrypto.encryptAndWrite(context, previewSnapshotFile(sanitized.semesterCode, studentId), json)
        } catch (e: Exception) {
            Log.w(TAG, "Encrypted preview snapshot write failed", e)
        }
    }

    @Synchronized
    fun getPreviewSnapshot(semesterCode: String, studentId: String? = null): CachedSelectionPreviewSnapshot? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return null
        val file = previewSnapshotFile(semesterCode, studentId)
        val json = try {
            if (file.exists()) ScheduleCacheCrypto.readAndDecrypt(context, file) else null
        } catch (e: Exception) {
            Log.w(TAG, "Encrypted preview snapshot read failed", e)
            null
        }
        if (json.isNullOrBlank()) return null
        return try {
            val raw = gson.fromJson(json, CachedSelectionPreviewSnapshot::class.java) ?: return null
            CachedSelectionPreviewSnapshot(
                semesterCode = GsonSafeNormalizer.safeStr(raw.semesterCode),
                xkxnm = GsonSafeNormalizer.safeStr(raw.xkxnm),
                xkxqm = GsonSafeNormalizer.safeStr(raw.xkxqm),
                roundName = GsonSafeNormalizer.safeStr(raw.roundName),
                timeRange = GsonSafeNormalizer.safeStr(raw.timeRange),
                savedAt = raw.savedAt,
                categories = GsonSafeNormalizer.safeList(raw.categories),
                colleges = GsonSafeNormalizer.safeList(raw.colleges),
                attributions = GsonSafeNormalizer.safeList(raw.attributions),
                coursesByTab = GsonSafeNormalizer.safeObj(raw.coursesByTab, emptyMap())
                    .mapValues { (_, list) -> GsonSafeNormalizer.safeList(list) },
                classesByCourseId = GsonSafeNormalizer.safeObj(raw.classesByCourseId, emptyMap())
                    .mapValues { (_, list) -> GsonSafeNormalizer.safeList(list) },
                selectedCourses = GsonSafeNormalizer.safeList(raw.selectedCourses)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached preview snapshot for $semesterCode", e)
            null
        }
    }

    @Synchronized
    fun mergeSnapshotClasses(
        semesterCode: String,
        courseUniqueId: String,
        classes: List<TeachingClass>,
        studentId: String? = null
    ): CachedSelectionPreviewSnapshot? {
        if (courseUniqueId.isBlank() || classes.isEmpty()) return null
        return mergeSnapshotClassesBatch(semesterCode, mapOf(courseUniqueId to classes), studentId)
    }

    @Synchronized
    fun mergeSnapshotClassesBatch(
        semesterCode: String,
        updates: Map<String, List<TeachingClass>>,
        studentId: String? = null
    ): CachedSelectionPreviewSnapshot? {
        if (semesterCode.isBlank() || updates.isEmpty()) return null
        val existing = getPreviewSnapshot(semesterCode, studentId) ?: return null
        val mergedClasses = existing.classesByCourseId.toMutableMap()
        var changed = false
        for ((courseId, classList) in updates) {
            if (courseId.isBlank() || classList.isEmpty()) continue
            val stripped = classList.map { tc -> if (tc.doJxbId.isNotEmpty()) tc.copy(doJxbId = "") else tc }
            if (mergedClasses[courseId] != stripped) {
                mergedClasses[courseId] = stripped
                changed = true
            }
        }
        if (!changed) return existing
        val updated = existing.copy(classesByCourseId = mergedClasses)
        savePreviewSnapshot(updated, studentId)
        return updated
    }

    fun importAndActivatePlan(
        rawJson: String,
        targetSemesterCode: String,
        latestPresets: List<SandboxEntry> = emptyList(),
        studentId: String? = null
    ): Result<SandboxPlan> {
        val parsed = parseImportedPlan(rawJson, targetSemesterCode, latestPresets)
        return parsed.map { imported ->
            savePlan(imported, studentId)
            setActivePlan(targetSemesterCode, imported.id, studentId)
            imported
        }
    }
}

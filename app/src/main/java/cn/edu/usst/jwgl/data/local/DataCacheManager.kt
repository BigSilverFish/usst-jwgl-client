package cn.edu.usst.jwgl.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.model.GradeReport
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TimetableData
import com.google.gson.Gson
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CachedGradesBundle(
    val report: GradeReport?,
    val updateTime: Long
)

data class CachedAcademicProgressBundle(
    val progress: AcademicProgress?,
    val updateTime: Long
)

data class CachedRankingBundle(
    val report: RankingHistoryReport?,
    val updateTime: Long
)

class DataCacheManager(private val context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val securePrefs: SharedPreferences by lazy { getOrCreateSecurePrefs(context) }
    private val gson = sharedGson
    private val memGradeReport = java.util.concurrent.ConcurrentHashMap<String, GradeReport>()
    private val memGradesUpdateTime = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val memAcademicProgress = java.util.concurrent.ConcurrentHashMap<String, AcademicProgress>()
    private val memAcademicUpdateTime = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val memRankingReport = java.util.concurrent.ConcurrentHashMap<String, RankingHistoryReport>()
    private val memRankingUpdateTime = java.util.concurrent.ConcurrentHashMap<String, Long>()

    init {
        migrateLegacyPlaintextCachesIfNeeded()
    }

    private fun migrateLegacyPlaintextCachesIfNeeded() {
        if (plaintextMigrationCheckedInProcess) return
        synchronized(DataCacheManager::class.java) {
            if (plaintextMigrationCheckedInProcess) return
            if (prefs.getBoolean(KEY_LEGACY_PLAINTEXT_MIGRATED, false)) {
                plaintextMigrationCheckedInProcess = true
                return
            }

            val legacySid = try {
                val authSp = context.getSharedPreferences("usst_jwgl_auth", Context.MODE_PRIVATE)
                authSp.getString("auth_student_id", null) ?: authSp.getString("student_id", null)
            } catch (_: Exception) { null }

            if (!legacySid.isNullOrBlank()) {
                val prefix = "${legacySid}_"
                val editor = prefs.edit()
                var changed = false
                for ((k, v) in prefs.all) {
                    if (k.startsWith(PREFIX_TIMETABLE_JSON) && !k.contains("_cache_timetable_json_") && v is String) {
                        editor.putString(prefix + k, v)
                        editor.remove(k)
                        changed = true
                    } else if (k.startsWith(PREFIX_TIMETABLE_TIME) && !k.contains("_cache_timetable_time_") && v is Long) {
                        editor.putLong(prefix + k, v)
                        editor.remove(k)
                        changed = true
                    } else if (k.startsWith(PREFIX_EXAM_JSON) && !k.contains("_cache_exam_json_") && v is String) {
                        editor.putString(prefix + k, v)
                        editor.remove(k)
                        changed = true
                    } else if (k.startsWith(PREFIX_EXAM_TIME) && !k.contains("_cache_exam_time_") && v is Long) {
                        editor.putLong(prefix + k, v)
                        editor.remove(k)
                        changed = true
                    }
                }
                if (changed) editor.apply()
            }

            prefs.edit().putBoolean(KEY_LEGACY_PLAINTEXT_MIGRATED, true).apply()
            plaintextMigrationCheckedInProcess = true
        }
    }

    companion object {
        private const val TAG = "DataCacheManager"
        private const val PREF_NAME = "usst_jwgl_data_cache"
        private const val SECURE_PREF_NAME = "usst_jwgl_secure_data_cache"

        private const val KEY_PROFILE_JSON = "cache_profile_json"
        private const val KEY_PROFILE_TIME = "cache_profile_time"
        private const val KEY_FAST_HINT_ID = "cache_fast_hint_id"
        private const val KEY_FAST_HINT_NAME = "cache_fast_hint_name"
        private const val KEY_FAST_HINT_COLLEGE = "cache_fast_hint_college"
        private const val KEY_FAST_HINT_MAJOR = "cache_fast_hint_major"
        private const val KEY_FAST_HINT_CLASS = "cache_fast_hint_class"

        private const val PREFIX_TIMETABLE_JSON = "cache_timetable_json_"
        private const val PREFIX_TIMETABLE_TIME = "cache_timetable_time_"

        private const val PREFIX_EXAM_JSON = "cache_exam_json_"
        private const val PREFIX_EXAM_TIME = "cache_exam_time_"

        private const val KEY_GRADES_JSON = "cache_grades_json"
        private const val KEY_GRADES_TIME = "cache_grades_time"

        private const val KEY_ACADEMIC_PROGRESS_JSON = "cache_academic_progress_json"
        private const val KEY_ACADEMIC_PROGRESS_TIME = "cache_academic_progress_time"

        private const val KEY_RANKING_HISTORY_JSON = "cache_ranking_history_json"
        private const val KEY_RANKING_HISTORY_TIME = "cache_ranking_history_time"

        private const val KEY_LEGACY_PLAINTEXT_MIGRATED = "cache_legacy_plaintext_migrated"
        private const val KEY_LEGACY_ENCRYPTED_MIGRATED = "cache_legacy_encrypted_migrated"
        private const val FAST_GRADES_FILE_PREFIX = "fast_grades_cache_"
        private const val FAST_ACADEMIC_FILE_PREFIX = "fast_academic_cache_"
        private const val FAST_RANKING_FILE_PREFIX = "fast_ranking_cache_"

        @Volatile
        private var cachedSecurePrefs: SharedPreferences? = null

        @Volatile
        private var plaintextMigrationCheckedInProcess = false

        @Volatile
        private var encryptedMigrationCheckedInProcess = false

        @Volatile
        private var defaultInstance: DataCacheManager? = null
        private val sharedGson = Gson()

        fun getInstance(context: Context): DataCacheManager {
            return defaultInstance ?: synchronized(this) {
                defaultInstance ?: DataCacheManager(context.applicationContext).also { defaultInstance = it }
            }
        }

        private fun getOrCreateSecurePrefs(context: Context): SharedPreferences {
            val appCtx = context.applicationContext
            val secure = cachedSecurePrefs ?: synchronized(this) {
                cachedSecurePrefs ?: createSecurePrefs(appCtx).also { cachedSecurePrefs = it }
            }
            migrateLegacyEncryptedCachesIfNeeded(appCtx, secure)
            return secure
        }

        private fun migrateLegacyEncryptedCachesIfNeeded(context: Context, securePrefs: SharedPreferences) {
            if (encryptedMigrationCheckedInProcess) return
            synchronized(this) {
                if (encryptedMigrationCheckedInProcess) return
                val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_LEGACY_ENCRYPTED_MIGRATED, false)) {
                    encryptedMigrationCheckedInProcess = true
                    return
                }

                val legacySid = try {
                    val authSp = context.getSharedPreferences("usst_jwgl_auth", Context.MODE_PRIVATE)
                    authSp.getString("auth_student_id", null) ?: authSp.getString("student_id", null)
                } catch (_: Exception) { null }

                if (!legacySid.isNullOrBlank()) {
                    val prefix = "${legacySid}_"
                    val oldGrades = securePrefs.getString(KEY_GRADES_JSON, null) ?: prefs.getString(KEY_GRADES_JSON, null)
                    if (!oldGrades.isNullOrBlank()) {
                        val oldTime = securePrefs.getLong(KEY_GRADES_TIME, prefs.getLong(KEY_GRADES_TIME, System.currentTimeMillis()))
                        securePrefs.edit()
                            .putString(prefix + KEY_GRADES_JSON, oldGrades)
                            .putLong(prefix + KEY_GRADES_TIME, oldTime)
                            .remove(KEY_GRADES_JSON)
                            .remove(KEY_GRADES_TIME)
                            .apply()
                        prefs.edit().remove(KEY_GRADES_JSON).remove(KEY_GRADES_TIME).apply()
                    }
                }

                prefs.edit().putBoolean(KEY_LEGACY_ENCRYPTED_MIGRATED, true).apply()
                encryptedMigrationCheckedInProcess = true
            }
        }

        private fun createSecurePrefs(context: Context): SharedPreferences {
            return try {
                val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                EncryptedSharedPreferences.create(
                    SECURE_PREF_NAME,
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (e: LinkageError) {
                Log.w(TAG, "Hardware keystore unavailable in runtime, falling back to private prefs", e)
                context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            } catch (e: Exception) {
                Log.w(TAG, "Hardware keystore securePrefs init failed, falling back to private prefs", e)
                context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            }
        }
    }

    private fun getAccountPrefix(studentId: String? = null): String {
        val sid = if (!studentId.isNullOrBlank()) studentId else AuthPreferences.currentStudentId(context)
        return if (sid.isNotBlank()) "${sid}_" else ""
    }

    private fun getFastAccountPrefix(studentId: String? = null): String {
        val sid = if (!studentId.isNullOrBlank()) {
            studentId
        } else {
            try {
                AuthPreferences.currentStudentId(context)
            } catch (_: Exception) {
                ""
            }
        }
        return if (sid.isNotBlank()) "${sid}_" else ""
    }

    private fun fastCacheFile(filePrefix: String, accountPrefix: String): File? {
        val dir = try {
            context.filesDir
        } catch (_: Throwable) {
            null
        } ?: return null
        val safeSuffix = accountPrefix.ifBlank { "default_" }.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(dir, "${filePrefix}${safeSuffix}v1.enc")
    }

    private fun writeFastEncryptedBundle(file: File?, timestamp: Long, json: String) {
        if (file == null) return
        try {
            ScheduleCacheCrypto.encryptAndWrite(context, file, "$timestamp\n$json")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write fast encrypted cache ${file.name}", e)
        }
    }

    private fun readFastEncryptedBundle(file: File?): Pair<Long, String>? {
        if (file == null || !file.exists()) return null
        val content = try {
            ScheduleCacheCrypto.readAndDecrypt(context, file)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read fast encrypted cache ${file.name}", e)
            null
        } ?: return null
        val newlineIdx = content.indexOf('\n')
        if (newlineIdx <= 0) return null
        val ts = content.substring(0, newlineIdx).toLongOrNull() ?: 0L
        val json = content.substring(newlineIdx + 1)
        if (json.isBlank()) return null
        return ts to json
    }

    private fun deleteFastCacheFilesForPrefix(accountPrefix: String) {
        listOf(
            fastCacheFile(FAST_GRADES_FILE_PREFIX, accountPrefix),
            fastCacheFile(FAST_ACADEMIC_FILE_PREFIX, accountPrefix),
            fastCacheFile(FAST_RANKING_FILE_PREFIX, accountPrefix)
        ).forEach { file ->
            try {
                if (file != null && file.exists()) file.delete()
            } catch (_: Exception) {}
        }
    }

    fun getGradesFromMemoryFast(studentId: String? = null): CachedGradesBundle? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return CachedGradesBundle(
                report = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoGrades(),
                updateTime = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
            )
        }
        val prefix = getFastAccountPrefix(studentId)
        val report = memGradeReport[prefix] ?: return null
        return CachedGradesBundle(
            report = report,
            updateTime = memGradesUpdateTime[prefix] ?: 0L
        )
    }

    fun getAcademicProgressFromMemoryFast(studentId: String? = null): CachedAcademicProgressBundle? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return CachedAcademicProgressBundle(
                progress = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoAcademicProgress(),
                updateTime = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
            )
        }
        val prefix = getFastAccountPrefix(studentId)
        val progress = memAcademicProgress[prefix] ?: return null
        return CachedAcademicProgressBundle(
            progress = progress,
            updateTime = memAcademicUpdateTime[prefix] ?: 0L
        )
    }

    // --- Profile Cache (Encrypted) ---
    fun saveProfile(profile: StudentProfile, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val targetSid = if (!studentId.isNullOrBlank()) studentId else profile.studentId.ifBlank { AuthPreferences(context).getStudentId() }
        // 防御性保护：若传入档案的关键信息（姓名、学院、专业）均为空，且本地已有有效档案，坚决拒绝覆盖合法缓存
        if (profile.name.isBlank() && profile.college.isBlank() && profile.major.isBlank()) {
            val existing = getProfile(targetSid)
            if (existing != null && (existing.name.isNotBlank() || existing.college.isNotBlank() || existing.major.isNotBlank())) {
                Log.w(TAG, "Rejecting saving empty profile over existing valid profile")
                return
            }
        }

        val prefix = getAccountPrefix(targetSid)
        val keyJson = prefix + KEY_PROFILE_JSON
        val keyTime = prefix + KEY_PROFILE_TIME
        val json = gson.toJson(profile)

        securePrefs.edit()
            .putString(keyJson, json)
            .putLong(keyTime, System.currentTimeMillis())
            .apply()

        if (prefs !== securePrefs && prefs.contains(keyJson)) {
            prefs.edit().remove(keyJson).remove(keyTime).apply()
        }

        // 同步更新轻量非敏感档案概要（用于冷启动首帧渲染，零 Keystore 开销）
        try {
            val accId = if (targetSid.isNotBlank()) targetSid else profile.studentId.trim()
            if (accId.isNotBlank()) {
                val editor = prefs.edit().putString(KEY_FAST_HINT_ID, accId)
                if (profile.name.isNotBlank()) editor.putString(KEY_FAST_HINT_NAME, profile.name)
                if (profile.college.isNotBlank()) editor.putString(KEY_FAST_HINT_COLLEGE, profile.college)
                if (profile.major.isNotBlank()) editor.putString(KEY_FAST_HINT_MAJOR, profile.major)
                if (profile.className.isNotBlank()) editor.putString(KEY_FAST_HINT_CLASS, profile.className)
                editor.apply()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update fast profile hint", e)
        }
    }

    fun clearProfile(studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        val keyJson = prefix + KEY_PROFILE_JSON
        val keyTime = prefix + KEY_PROFILE_TIME
        securePrefs.edit().remove(keyJson).remove(keyTime).apply()
        val pEditor = prefs.edit()
        if (prefs !== securePrefs) {
            pEditor.remove(keyJson).remove(keyTime)
        }
        val hintId = prefs.getString(KEY_FAST_HINT_ID, "").orEmpty()
        if (studentId.isNullOrBlank() || hintId == studentId) {
            pEditor.remove(KEY_FAST_HINT_ID)
                .remove(KEY_FAST_HINT_NAME)
                .remove(KEY_FAST_HINT_COLLEGE)
                .remove(KEY_FAST_HINT_MAJOR)
                .remove(KEY_FAST_HINT_CLASS)
        }
        pEditor.apply()
    }

    /**
     * 零 Keystore 开销读取当前账号的轻量非敏感档案概要，仅用于冷启动首帧渲染与快道跳转。
     * 完整加密档案由调用方在后台线程异步水合。
     */
    fun getFastProfileHint(studentId: String? = null): StudentProfile? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoProfile()
        }
        return try {
            val savedId = prefs.getString(KEY_FAST_HINT_ID, "").orEmpty().trim()
            if (savedId.isBlank()) return null
            if (!studentId.isNullOrBlank() && savedId != studentId.trim()) return null
            val name = prefs.getString(KEY_FAST_HINT_NAME, "").orEmpty()
            val college = prefs.getString(KEY_FAST_HINT_COLLEGE, "").orEmpty()
            val major = prefs.getString(KEY_FAST_HINT_MAJOR, "").orEmpty()
            val className = prefs.getString(KEY_FAST_HINT_CLASS, "").orEmpty()
            if (name.isBlank() && college.isBlank() && major.isBlank()) {
                return null
            }
            StudentProfile(
                studentId = savedId,
                name = name,
                college = college,
                major = major,
                className = className
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read fast profile hint", e)
            null
        }
    }

    fun getProfile(studentId: String? = null): StudentProfile? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoProfile()
        }
        val prefix = getAccountPrefix(studentId)
        val keyJson = prefix + KEY_PROFILE_JSON
        val keyTime = prefix + KEY_PROFILE_TIME

        var json = securePrefs.getString(keyJson, null)
        if (json.isNullOrEmpty() && prefs !== securePrefs) {
            json = prefs.getString(keyJson, null)
            if (!json.isNullOrEmpty()) {
                securePrefs.edit()
                    .putString(keyJson, json)
                    .putLong(keyTime, prefs.getLong(keyTime, System.currentTimeMillis()))
                    .apply()
                prefs.edit().remove(keyJson).remove(keyTime).apply()
            }
        }

        // 向下兼容：如果分桶未命中，尝试读取未分桶的旧缓存并迁移
        if (json.isNullOrEmpty()) {
            json = securePrefs.getString(KEY_PROFILE_JSON, null) ?: prefs.getString(KEY_PROFILE_JSON, null)
            if (!json.isNullOrEmpty()) {
                try {
                    val legacyProfile = gson.fromJson(json, StudentProfile::class.java)
                        ?.let { GsonSafeNormalizer.normalizeProfile(it) }
                    val targetSid = if (!studentId.isNullOrBlank()) studentId else AuthPreferences(context).getStudentId()
                    // 仅当旧档案学号与目标学号匹配或无学号时予以继承
                    if (legacyProfile != null && (targetSid.isBlank() || legacyProfile.studentId.isBlank() || legacyProfile.studentId == targetSid)) {
                        securePrefs.edit()
                            .putString(keyJson, json)
                            .putLong(keyTime, securePrefs.getLong(KEY_PROFILE_TIME, System.currentTimeMillis()))
                            .apply()
                        return legacyProfile
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse legacy StudentProfile during migration", e)
                }
            }
        }

        if (json.isNullOrEmpty()) return null
        return try {
            gson.fromJson(json, StudentProfile::class.java)
                ?.let { GsonSafeNormalizer.normalizeProfile(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached StudentProfile", e)
            null
        }
    }

    fun getProfileUpdateTime(studentId: String? = null): Long {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
        }
        val prefix = getAccountPrefix(studentId)
        val keyTime = prefix + KEY_PROFILE_TIME
        val t = securePrefs.getLong(keyTime, 0L)
        if (t > 0L) return t
        val p = prefs.getLong(keyTime, 0L)
        if (p > 0L) return p
        // 回退读取旧 key
        val oldT = securePrefs.getLong(KEY_PROFILE_TIME, 0L)
        if (oldT > 0L) return oldT
        return prefs.getLong(KEY_PROFILE_TIME, 0L)
    }

    // --- Timetable Cache ---
    fun saveTimetable(xnm: String, xqm: String, data: TimetableData, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        val baseKey = "${xnm}_${xqm}"
        val keyJson = prefix + PREFIX_TIMETABLE_JSON + baseKey
        val keyTime = prefix + PREFIX_TIMETABLE_TIME + baseKey
        val json = gson.toJson(data)
        prefs.edit()
            .putString(keyJson, json)
            .putLong(keyTime, System.currentTimeMillis())
            .apply()
    }

    fun getTimetable(xnm: String, xqm: String, studentId: String? = null): TimetableData? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimetable(xnm, xqm)
        }
        val prefix = getAccountPrefix(studentId)
        val baseKey = "${xnm}_${xqm}"
        val keyJson = prefix + PREFIX_TIMETABLE_JSON + baseKey
        val json = prefs.getString(keyJson, null) ?: return null
        return try {
            gson.fromJson(json, TimetableData::class.java)
                ?.let { GsonSafeNormalizer.normalizeTimetable(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached TimetableData for key $keyJson", e)
            null
        }
    }

    fun getTimetableUpdateTime(xnm: String, xqm: String, studentId: String? = null): Long {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
        }
        val prefix = getAccountPrefix(studentId)
        val baseKey = "${xnm}_${xqm}"
        val keyTime = prefix + PREFIX_TIMETABLE_TIME + baseKey
        val t = prefs.getLong(keyTime, 0L)
        if (t > 0L) return t
        return if (prefix.isEmpty()) prefs.getLong(PREFIX_TIMETABLE_TIME + baseKey, 0L) else 0L
    }

    fun getAllCachedTimetables(studentId: String? = null): List<TimetableData> {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return listOf(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimetable())
        }
        val prefix = getAccountPrefix(studentId)
        val targetPrefix = prefix + PREFIX_TIMETABLE_JSON
        val list = mutableListOf<TimetableData>()
        for ((k, v) in prefs.all) {
            if (k.startsWith(targetPrefix) && v is String) {
                try {
                    val data = gson.fromJson(v, TimetableData::class.java)
                        ?.let { GsonSafeNormalizer.normalizeTimetable(it) }
                    if (data != null) list.add(data)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse cached TimetableData for key $k", e)
                }
            }
        }
        return list
    }

    // --- Grades Cache (Fast Keystore AES-GCM File + EncryptedSharedPreferences Backup) ---
    fun saveGrades(report: GradeReport, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        val now = System.currentTimeMillis()
        memGradeReport[prefix] = report
        memGradesUpdateTime[prefix] = now
        val json = gson.toJson(report)
        writeFastEncryptedBundle(fastCacheFile(FAST_GRADES_FILE_PREFIX, prefix), now, json)

        val keyJson = prefix + KEY_GRADES_JSON
        val keyTime = prefix + KEY_GRADES_TIME
        securePrefs.edit()
            .putString(keyJson, json)
            .putLong(keyTime, now)
            .apply()
        if (prefs !== securePrefs && prefs.contains(keyJson)) {
            prefs.edit().remove(keyJson).remove(keyTime).apply()
        }
    }

    suspend fun getGradesAsync(studentId: String? = null): GradeReport? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        getGrades(studentId)
    }

    fun getGradesWithTime(studentId: String? = null): CachedGradesBundle {
        val report = getGrades(studentId)
        return CachedGradesBundle(
            report = report,
            updateTime = getGradesUpdateTime(studentId)
        )
    }

    fun warmUpGradesCache(studentId: String? = null) {
        try {
            getGradesWithTime(studentId)
        } catch (e: Exception) {
            Log.w(TAG, "warmUpGradesCache failed", e)
        }
    }

    fun getGrades(studentId: String? = null): GradeReport? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoGrades()
        }
        val prefix = getAccountPrefix(studentId)
        memGradeReport[prefix]?.let { return it }

        val fastFile = fastCacheFile(FAST_GRADES_FILE_PREFIX, prefix)
        readFastEncryptedBundle(fastFile)?.let { (ts, fastJson) ->
            try {
                val report = gson.fromJson(fastJson, GradeReport::class.java)
                if (report != null) {
                    memGradeReport[prefix] = report
                    if (ts > 0L) {
                        memGradesUpdateTime[prefix] = ts
                    }
                    return report
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse fast GradeReport cache", e)
            }
        }

        val keyJson = prefix + KEY_GRADES_JSON
        val keyTime = prefix + KEY_GRADES_TIME

        var json = securePrefs.getString(keyJson, null)
        if (json.isNullOrEmpty() && prefs !== securePrefs) {
            json = prefs.getString(keyJson, null)
            if (!json.isNullOrEmpty()) {
                securePrefs.edit()
                    .putString(keyJson, json)
                    .putLong(keyTime, prefs.getLong(keyTime, System.currentTimeMillis()))
                    .apply()
                prefs.edit().remove(keyJson).remove(keyTime).apply()
            }
        }

        if (json.isNullOrEmpty()) return null
        return try {
            val report = gson.fromJson(json, GradeReport::class.java)
            if (report != null) {
                memGradeReport[prefix] = report
                val ts = securePrefs.getLong(keyTime, 0L).takeIf { it > 0L }
                    ?: prefs.getLong(keyTime, 0L).takeIf { it > 0L }
                    ?: System.currentTimeMillis()
                memGradesUpdateTime[prefix] = ts
                writeFastEncryptedBundle(fastFile, ts, json)
            }
            report
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached GradeReport", e)
            null
        }
    }

    fun getGradesUpdateTime(studentId: String? = null): Long {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
        }
        val prefix = getAccountPrefix(studentId)
        memGradesUpdateTime[prefix]?.takeIf { it > 0L }?.let { return it }
        readFastEncryptedBundle(fastCacheFile(FAST_GRADES_FILE_PREFIX, prefix))?.first?.takeIf { it > 0L }?.let { ts ->
            memGradesUpdateTime[prefix] = ts
            return ts
        }
        val keyTime = prefix + KEY_GRADES_TIME
        val resolved = securePrefs.getLong(keyTime, 0L).takeIf { it > 0L }
            ?: prefs.getLong(keyTime, 0L).takeIf { it > 0L }
            ?: securePrefs.getLong(KEY_GRADES_TIME, 0L).takeIf { it > 0L }
            ?: prefs.getLong(KEY_GRADES_TIME, 0L)
        if (resolved > 0L) {
            memGradesUpdateTime[prefix] = resolved
        }
        return resolved
    }

    // --- Academic Progress / Credit Nodes Cache ---
    fun saveAcademicProgress(progress: AcademicProgress, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        memAcademicProgress[prefix] = progress
        memAcademicUpdateTime[prefix] = progress.updatedAt
        val json = gson.toJson(progress)
        writeFastEncryptedBundle(fastCacheFile(FAST_ACADEMIC_FILE_PREFIX, prefix), progress.updatedAt, json)

        val keyJson = prefix + KEY_ACADEMIC_PROGRESS_JSON
        val keyTime = prefix + KEY_ACADEMIC_PROGRESS_TIME
        securePrefs.edit()
            .putString(keyJson, json)
            .putLong(keyTime, progress.updatedAt)
            .apply()
    }

    fun getAcademicProgressWithTime(studentId: String? = null): CachedAcademicProgressBundle {
        val progress = getAcademicProgress(studentId)
        return CachedAcademicProgressBundle(
            progress = progress,
            updateTime = getAcademicProgressUpdateTime(studentId)
        )
    }

    fun getAcademicProgress(studentId: String? = null): AcademicProgress? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoAcademicProgress()
        }
        val prefix = getAccountPrefix(studentId)
        memAcademicProgress[prefix]?.let { return it }

        val fastFile = fastCacheFile(FAST_ACADEMIC_FILE_PREFIX, prefix)
        readFastEncryptedBundle(fastFile)?.let { (ts, fastJson) ->
            try {
                val progress = gson.fromJson(fastJson, AcademicProgress::class.java)
                    ?.let { GsonSafeNormalizer.normalizeAcademicProgress(it) }
                if (progress != null) {
                    memAcademicProgress[prefix] = progress
                    if (ts > 0L) {
                        memAcademicUpdateTime[prefix] = ts
                    }
                    return progress
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse fast AcademicProgress cache", e)
            }
        }

        val keyJson = prefix + KEY_ACADEMIC_PROGRESS_JSON
        val json = securePrefs.getString(keyJson, null) ?: prefs.getString(keyJson, null)
        if (json.isNullOrEmpty()) return null
        return try {
            gson.fromJson(json, AcademicProgress::class.java)
                ?.let { GsonSafeNormalizer.normalizeAcademicProgress(it) }
                ?.also { progress ->
                memAcademicProgress[prefix] = progress
                val ts = progress.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                memAcademicUpdateTime[prefix] = ts
                writeFastEncryptedBundle(fastFile, ts, json)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached AcademicProgress", e)
            null
        }
    }

    fun getAcademicProgressUpdateTime(studentId: String? = null): Long {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
        }
        val prefix = getAccountPrefix(studentId)
        memAcademicUpdateTime[prefix]?.takeIf { it > 0L }?.let { return it }
        readFastEncryptedBundle(fastCacheFile(FAST_ACADEMIC_FILE_PREFIX, prefix))?.first?.takeIf { it > 0L }?.let { ts ->
            memAcademicUpdateTime[prefix] = ts
            return ts
        }
        val keyTime = prefix + KEY_ACADEMIC_PROGRESS_TIME
        val resolved = securePrefs.getLong(keyTime, 0L).takeIf { it > 0L }
            ?: prefs.getLong(keyTime, 0L)
        if (resolved > 0L) {
            memAcademicUpdateTime[prefix] = resolved
        }
        return resolved
    }

    // --- Ranking History Cache ---
    fun saveRankingHistory(report: RankingHistoryReport, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        val ts = report.fetchedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
        memRankingReport[prefix] = report
        memRankingUpdateTime[prefix] = ts
        val json = gson.toJson(report)
        writeFastEncryptedBundle(fastCacheFile(FAST_RANKING_FILE_PREFIX, prefix), ts, json)

        val keyJson = prefix + KEY_RANKING_HISTORY_JSON
        val keyTime = prefix + KEY_RANKING_HISTORY_TIME
        securePrefs.edit()
            .putString(keyJson, json)
            .putLong(keyTime, ts)
            .apply()
    }

    fun getRankingHistoryWithTime(studentId: String? = null): CachedRankingBundle {
        val report = getRankingHistory(studentId)
        return CachedRankingBundle(
            report = report,
            updateTime = getRankingHistoryUpdateTime(studentId)
        )
    }

    fun getRankingHistory(studentId: String? = null): RankingHistoryReport? {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoRankingHistory()
        }
        val prefix = getAccountPrefix(studentId)
        memRankingReport[prefix]?.let { return it }

        val fastFile = fastCacheFile(FAST_RANKING_FILE_PREFIX, prefix)
        readFastEncryptedBundle(fastFile)?.let { (ts, fastJson) ->
            try {
                val report = gson.fromJson(fastJson, RankingHistoryReport::class.java)
                if (report != null && report.snapshots.isNotEmpty()) {
                    memRankingReport[prefix] = report
                    if (ts > 0L) memRankingUpdateTime[prefix] = ts
                    return report
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse fast RankingHistoryReport cache", e)
            }
        }

        val keyJson = prefix + KEY_RANKING_HISTORY_JSON
        val json = securePrefs.getString(keyJson, null) ?: prefs.getString(keyJson, null)
        if (json.isNullOrEmpty()) return null
        return try {
            gson.fromJson(json, RankingHistoryReport::class.java)?.takeIf { it.snapshots.isNotEmpty() }?.also { report ->
                memRankingReport[prefix] = report
                val ts = report.fetchedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                memRankingUpdateTime[prefix] = ts
                writeFastEncryptedBundle(fastFile, ts, json)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached RankingHistoryReport", e)
            null
        }
    }

    fun getRankingHistoryUpdateTime(studentId: String? = null): Long {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimestamp()
        }
        val prefix = getAccountPrefix(studentId)
        memRankingUpdateTime[prefix]?.takeIf { it > 0L }?.let { return it }
        readFastEncryptedBundle(fastCacheFile(FAST_RANKING_FILE_PREFIX, prefix))?.first?.takeIf { it > 0L }?.let { ts ->
            memRankingUpdateTime[prefix] = ts
            return ts
        }
        val keyTime = prefix + KEY_RANKING_HISTORY_TIME
        val resolved = securePrefs.getLong(keyTime, 0L).takeIf { it > 0L }
            ?: prefs.getLong(keyTime, 0L)
        if (resolved > 0L) memRankingUpdateTime[prefix] = resolved
        return resolved
    }

    // --- Exams Cache ---
    fun saveExams(xnm: String, xqm: String, exams: List<ExamItem>, studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        val baseKey = "${xnm}_${xqm}"
        val keyJson = prefix + PREFIX_EXAM_JSON + baseKey
        val keyTime = prefix + PREFIX_EXAM_TIME + baseKey
        val json = gson.toJson(exams)
        prefs.edit()
            .putString(keyJson, json)
            .putLong(keyTime, System.currentTimeMillis())
            .apply()
    }

    fun getExams(xnm: String, xqm: String, studentId: String? = null): List<ExamItem> {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoExams(xnm, xqm)
        }
        val prefix = getAccountPrefix(studentId)
        val baseKey = "${xnm}_${xqm}"
        val keyJson = prefix + PREFIX_EXAM_JSON + baseKey
        val json = prefs.getString(keyJson, null) ?: return emptyList()
        return try {
            val type = object : com.google.gson.reflect.TypeToken<List<ExamItem>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse cached ExamItems for key $keyJson", e)
            emptyList()
        }
    }

    fun clearExams(studentId: String? = null) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val prefix = getAccountPrefix(studentId)
        val editor = prefs.edit()
        for (k in prefs.all.keys) {
            if (k.startsWith(prefix + PREFIX_EXAM_JSON) || k.startsWith(prefix + PREFIX_EXAM_TIME)) {
                editor.remove(k)
            }
        }
        editor.apply()
    }

    fun getAllCachedExams(studentId: String? = null): List<ExamItem> {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return cn.edu.usst.jwgl.data.demo.DemoModeManager.demoExams()
        }
        val prefix = getAccountPrefix(studentId)
        val targetPrefix = prefix + PREFIX_EXAM_JSON
        val all = prefs.all
        val list = mutableListOf<ExamItem>()
        for ((k, v) in all) {
            if (k.startsWith(targetPrefix) && v is String) {
                try {
                    val type = object : com.google.gson.reflect.TypeToken<List<ExamItem>>() {}.type
                    val items = gson.fromJson<List<ExamItem>>(v, type)
                    if (items != null) list.addAll(items)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse cached exam item for key $k", e)
                }
            }
        }
        if (list.isEmpty() && prefix.isNotEmpty()) {
            for ((k, v) in all) {
                if (k.startsWith(PREFIX_EXAM_JSON) && !k.contains("_cache_exam_json_") && v is String) {
                    try {
                        val type = object : com.google.gson.reflect.TypeToken<List<ExamItem>>() {}.type
                        val items = gson.fromJson<List<ExamItem>>(v, type)
                        if (items != null) list.addAll(items)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to parse legacy cached exam item for key $k", e)
                    }
                }
            }
        }
        return list.distinctBy { "${it.courseName}_${it.examTime}_${it.location}" }
            .filterNot { it.courseCode == "1001001" || it.courseCode == "1002002" }
    }

    // --- Format update time helper ---
    fun formatUpdateTime(timestamp: Long): String {
        if (timestamp <= 0L) return "尚未更新"
        val diff = System.currentTimeMillis() - timestamp
        if (diff < 60_000) return "刚刚更新"
        if (diff < 3600_000) return "${diff / 60_000}分钟前更新"
        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return "更新于 " + sdf.format(Date(timestamp))
    }

    /**
     * 清理指定账号专属的本地缓存
     */
    fun clearAccountCache(studentId: String) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        if (studentId.isBlank()) return
        val prefix = "${studentId}_"
        memGradeReport.remove(prefix)
        memGradesUpdateTime.remove(prefix)
        memAcademicProgress.remove(prefix)
        memAcademicUpdateTime.remove(prefix)
        memRankingReport.remove(prefix)
        memRankingUpdateTime.remove(prefix)
        deleteFastCacheFilesForPrefix(prefix)
        val pEditor = prefs.edit()
        for (k in prefs.all.keys) {
            if (k.startsWith(prefix)) {
                pEditor.remove(k)
            }
        }
        pEditor.apply()

        val sEditor = securePrefs.edit()
        for (k in securePrefs.all.keys) {
            if (k.startsWith(prefix)) {
                sEditor.remove(k)
            }
        }
        sEditor.apply()
    }

    fun clearAll() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        memGradeReport.clear()
        memGradesUpdateTime.clear()
        memAcademicProgress.clear()
        memAcademicUpdateTime.clear()
        memRankingReport.clear()
        memRankingUpdateTime.clear()
        try {
            context.filesDir?.listFiles { _, name ->
                name.startsWith(FAST_GRADES_FILE_PREFIX) ||
                    name.startsWith(FAST_ACADEMIC_FILE_PREFIX) ||
                    name.startsWith(FAST_RANKING_FILE_PREFIX)
            }?.forEach { it.delete() }
        } catch (_: Throwable) {}
        prefs.edit().clear().apply()
        if (prefs !== securePrefs) {
            securePrefs.edit().clear().apply()
        }
    }
}

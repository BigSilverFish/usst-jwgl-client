package cn.edu.usst.jwgl.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

class AuthPreferences(private val context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val securePrefs: SharedPreferences by lazy { getOrCreateSecurePrefs(context) }

    companion object {
        private const val TAG = "AuthPreferences"
        private const val PREF_NAME = "usst_jwgl_auth_prefs"
        private const val SECURE_PREF_NAME = "usst_jwgl_secure_prefs"
        private const val KEY_STUDENT_ID = "pref_student_id"
        private const val KEY_PASSWORD = "pref_password"
        private const val KEY_AUTO_LOGIN = "pref_auto_login"
        private const val KEY_DISCLAIMER_AGREED = "pref_disclaimer_agreed"
        private const val KEY_INITIAL_SYNC_COMPLETED = "pref_initial_sync_completed"
        private const val KEY_MIGRATED = "pref_migrated_to_encrypted"
        private const val KEY_LAST_LOGIN_STUDENT_ID = "pref_last_login_student_id"

        private val volatileMemoryFallback = InMemorySharedPreferences()

        @Volatile
        private var cachedSecurePrefs: SharedPreferences? = null

        @Volatile
        private var migrationCheckedInProcess = false

        fun currentStudentId(context: Context): String {
            return AuthPreferences(context.applicationContext).getStudentId()
        }

        private fun getOrCreateSecurePrefs(context: Context): SharedPreferences {
            return cachedSecurePrefs ?: synchronized(this) {
                cachedSecurePrefs ?: createSecurePrefs(context.applicationContext).also {
                    if (it !== volatileMemoryFallback) {
                        cachedSecurePrefs = it
                    }
                }
            }
        }

        private fun createSecurePrefs(context: Context): SharedPreferences {
            return try {
                createEncryptedPrefsInternal(context)
            } catch (firstErr: LinkageError) {
                Log.w(TAG, "Hardware keystore unavailable in runtime; using volatile RAM-only store", firstErr)
                volatileMemoryFallback
            } catch (firstEx: Exception) {
                Log.w(TAG, "EncryptedSharedPreferences init failed, resetting corrupted keyset and retrying", firstEx)
                try {
                    context.deleteSharedPreferences(SECURE_PREF_NAME)
                    createEncryptedPrefsInternal(context)
                } catch (retryEx: Exception) {
                    Log.e(TAG, "Hardware keystore unavailable after reset; using volatile RAM-only store (never persisted to disk)", retryEx)
                    volatileMemoryFallback
                }
            }
        }

        private fun createEncryptedPrefsInternal(context: Context): SharedPreferences {
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            return EncryptedSharedPreferences.create(
                SECURE_PREF_NAME,
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }

    /**
     * Volatile RAM-only SharedPreferences used only when Android Keystore is permanently broken on the device.
     * Ensures credentials are NEVER written to disk in plaintext.
     */
    internal class InMemorySharedPreferences : SharedPreferences {
        private val map = java.util.concurrent.ConcurrentHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = key != null && map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private var clearFlag = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) pending[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearFlag = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearFlag) map.clear()
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    init {
        if (!migrationCheckedInProcess) {
            synchronized(AuthPreferences::class.java) {
                if (!migrationCheckedInProcess) {
                    migrateFromPlaintext()
                    migrationCheckedInProcess = true
                }
            }
        }
    }

    /**
     * One-time migration: moves any plaintext password from the old prefs
     * into the encrypted store, then removes the plaintext copy.
     */
    private fun migrateFromPlaintext() {
        if (prefs.getBoolean(KEY_MIGRATED, false)) return
        val oldPassword = prefs.getString(KEY_PASSWORD, null)
        val oldStudentId = prefs.getString(KEY_STUDENT_ID, null)
        if (!oldPassword.isNullOrEmpty()) {
            securePrefs.edit().putString(KEY_PASSWORD, oldPassword).apply()
        }
        if (!oldStudentId.isNullOrEmpty()) {
            securePrefs.edit().putString(KEY_STUDENT_ID, oldStudentId).apply()
        }
        prefs.edit()
            .remove(KEY_PASSWORD)
            .putBoolean(KEY_MIGRATED, true)
            .apply()
    }

    fun hasAgreedDisclaimer(): Boolean = prefs.getBoolean(KEY_DISCLAIMER_AGREED, false)

    fun setDisclaimerAgreed(agreed: Boolean) {
        prefs.edit().putBoolean(KEY_DISCLAIMER_AGREED, agreed).apply()
    }

    private fun initialSyncPrefKey(studentId: String? = null): String {
        val sid = studentId?.trim()?.takeIf { it.isNotEmpty() } ?: getStudentId().trim()
        return if (sid.isNotEmpty()) "${KEY_INITIAL_SYNC_COMPLETED}_$sid" else KEY_INITIAL_SYNC_COMPLETED
    }

    fun hasInitialSyncCompleted(studentId: String? = null): Boolean =
        prefs.getBoolean(initialSyncPrefKey(studentId), false)

    fun setInitialSyncCompleted(completed: Boolean, studentId: String? = null) {
        prefs.edit().putBoolean(initialSyncPrefKey(studentId), completed).apply()
    }

    /**
     * 保存当前账号凭据（若更换了登录学号，自动清理前一账号残留缓存与课表数据）
     */
    fun saveCredentials(studentId: String, password: String, autoLogin: Boolean) {
        // 0. 换号重新登录数据隔离检测：若切换了新学号，主动清除前一账号的业务缓存与课表数据
        val lastStudentId = getLastLoginStudentId()
        if (lastStudentId.isNotBlank() && lastStudentId != studentId) {
            Log.i(TAG, "[AccountIsolation] Account changed from $lastStudentId to $studentId. Purging old cache.")
            try {
                DataCacheManager.getInstance(context).clearAll()
                cn.edu.usst.jwgl.data.wakeup.AppDatabase.getDatabase(context).clearAllScheduleData()
                TronClassDataCacheManager.clearDataCache(context)
            } catch (e: Exception) {
                Log.w(TAG, "[AccountIsolation] Error purging old cache on account change", e)
            }
            setInitialSyncCompleted(false, studentId)
            setInitialSyncCompleted(false, lastStudentId)
        }
        setLastLoginStudentId(studentId)

        prefs.edit()
            .putString(KEY_STUDENT_ID, studentId)
            .putBoolean(KEY_AUTO_LOGIN, autoLogin)
            .apply()
        securePrefs.edit()
            .putString(KEY_STUDENT_ID, studentId)
            .putString(KEY_PASSWORD, password)
            .apply()
    }

    /**
     * 获取当前登录学号
     */
    fun getStudentId(): String {
        val secureId = securePrefs.getString(KEY_STUDENT_ID, null)
        if (!secureId.isNullOrEmpty()) return secureId
        return prefs.getString(KEY_STUDENT_ID, "") ?: ""
    }

    /**
     * 获取当前登录账号密码（解密）
     */
    fun getPassword(): String {
        return securePrefs.getString(KEY_PASSWORD, "") ?: ""
    }

    fun isAutoLoginEnabled(): Boolean {
        return prefs.getBoolean(KEY_AUTO_LOGIN, false)
    }

    fun clearAutoLogin() {
        prefs.edit().putBoolean(KEY_AUTO_LOGIN, false).apply()
    }

    fun getLastLoginStudentId(): String {
        return prefs.getString(KEY_LAST_LOGIN_STUDENT_ID, "") ?: ""
    }

    fun setLastLoginStudentId(studentId: String) {
        prefs.edit().putString(KEY_LAST_LOGIN_STUDENT_ID, studentId).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        securePrefs.edit().clear().apply()
    }

    /**
     * 完整退出登录：容错执行清理会话、Cookie、所有业务数据缓存、课表数据库以及本地密码凭据
     */
    fun performFullLogout() {
        val currentId = getStudentId()

        // 1. 清理教务网络会话
        try {
            cn.edu.usst.jwgl.data.network.JwglClient.clearSession()
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to clear Jwgl session", e)
        }

        // 2. 清理 WebView Cookie 及直录播会话
        try {
            cn.edu.usst.jwgl.data.network.LiveUsstClient.clearSession(context)
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to clear LiveUsst/WebView session", e)
        }

        // 3. 清理畅课会话与缓存
        try {
            TronClassPreferences(context).clearSession()
            TronClassDataCacheManager.clearDataCache(context)
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to clear TronClass session/cache", e)
        }

        // 4. 清理学籍、成绩、考试等全部业务缓存
        try {
            DataCacheManager.getInstance(context).clearAll()
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to clear DataCacheManager", e)
        }

        // 5. 清理本地课表数据库与系统级闹钟提醒
        try {
            cn.edu.usst.jwgl.util.CourseReminderManager.cancelAllReminders(context)
            cn.edu.usst.jwgl.util.CourseReminderManager.cancelAllExamReminders(context, currentId)
            cn.edu.usst.jwgl.worker.TronClassDdlScheduler.cancel(context)
            cn.edu.usst.jwgl.worker.RollcallMonitorScheduler.cancel(context)
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to cancel reminders/alarms", e)
        }
        try {
            cn.edu.usst.jwgl.data.wakeup.AppDatabase.getDatabase(context).clearAllScheduleData()
            cn.edu.usst.jwgl.data.wakeup.AppDatabase.closeAll()
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to clear schedule database", e)
        }

        // 6. 清理凭据与自动登录状态（按安全策略默认不保留密码）
        try {
            clearAll()
        } catch (e: Exception) {
            Log.w(TAG, "Logout: Failed to clear credentials from preferences", e)
        }

        // 7. 重置最后登录账号
        setLastLoginStudentId("")
    }
}

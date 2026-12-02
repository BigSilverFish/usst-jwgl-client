package cn.edu.usst.jwgl.data.local

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.CourseGrade
import cn.edu.usst.jwgl.data.model.GradeReport
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.SemesterGradeSummary
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassTodo
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ColdStartStorageWarmupTest {

    private class RecordingSharedPreferences : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any>()
        val editApplyCount = AtomicInteger(0)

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
                editApplyCount.incrementAndGet()
                if (clearFlag) map.clear()
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class FakeAppContext(private val tempDir: java.io.File? = null) : ContextWrapper(null) {
        private val prefsMap = ConcurrentHashMap<String, RecordingSharedPreferences>()
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "cn.edu.usst.jwgl.test"
        override fun getFilesDir(): java.io.File? = tempDir
        override fun getCacheDir(): java.io.File? = tempDir
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            return prefsMap.getOrPut(name ?: "default") { RecordingSharedPreferences() }
        }
        fun recordingPrefs(name: String): RecordingSharedPreferences =
            prefsMap.getOrPut(name) { RecordingSharedPreferences() }
    }

    @Test
    fun tronClassDataCacheManager_skipsInitWriteWhenNoLegacyKeysAndWarmsHomeCache() {
        val ctx = FakeAppContext()
        val cacheMgr = TronClassDataCacheManager(ctx)

        assertEquals(0, ctx.recordingPrefs("usst_tronclass_data_cache").editApplyCount.get())

        cacheMgr.saveHomeBulletins(listOf(TronClassBulletin(id = 11L, title = "期中通知")), studentId = "2435050001")
        cacheMgr.clearMemoryCache()
        cacheMgr.warmUpHomeCache("2435050001")

        // After warmUpHomeCache, removing backing key still serves from L1 memory cache.
        ctx.recordingPrefs("usst_tronclass_data_cache").edit().clear().apply()
        val cached = cacheMgr.getCachedHomeBulletins("2435050001")
        assertEquals(listOf("期中通知"), cached.map { it.title })
    }

    @Test
    fun chaoXingPreferences_snapshotCachesAndInvalidatesOnExternalClearOrUpdate() {
        val ctx = FakeAppContext()
        val cxPrefs = ChaoXingPreferences(ctx)

        val coursesA = listOf(ChaoXingCourse(courseId = "c1", classId = "cl1", courseName = "线性代数"))
        val todosA = listOf(
            UnifiedTodo(
                unifiedId = "cx_1",
                platform = LearningPlatform.CHAOXING,
                originalTodoId = "1",
                courseId = "cx_c1_cl1",
                originalCourseId = "c1",
                courseName = "线性代数",
                cleanCourseName = "线性代数",
                title = "作业一",
                cleanTitle = "作业一",
                deadlineMillis = 2000L
            )
        )
        val noticesA = listOf(
            UnifiedBulletin(
                unifiedId = "cx_n1",
                platform = LearningPlatform.CHAOXING,
                originalBulletinId = "n1",
                courseId = "cx_c1_cl1",
                originalCourseId = "c1",
                courseName = "线性代数",
                title = "调课通知",
                content = "本周五停课",
                cleanContent = "本周五停课",
                publishMillis = 1000L
            )
        )

        cxPrefs.saveCachedCourses(coursesA, studentId = "2435050001")
        cxPrefs.saveCachedTodos(todosA, studentId = "2435050001")
        cxPrefs.saveCachedNotices(noticesA, studentId = "2435050001")

        assertEquals(listOf("线性代数"), cxPrefs.getCachedCourses("2435050001").map { it.courseName })
        assertTrue(cxPrefs.getCachedCourses("2435050002").isEmpty())
        assertEquals(listOf("作业一"), cxPrefs.getCachedTodos("2435050001").map { it.title })
        assertEquals(listOf("调课通知"), cxPrefs.getCachedNotices("2435050001").map { it.title })

        // Clearing underlying prefs immediately invalidates snapshot check on next read.
        ctx.recordingPrefs("usst_chaoxing_prefs").edit().clear().apply()
        assertTrue(cxPrefs.getCachedCourses("2435050001").isEmpty())
        assertTrue(cxPrefs.getCachedTodos("2435050001").isEmpty())
        assertTrue(cxPrefs.getCachedNotices("2435050001").isEmpty())
    }

    @Test
    fun tronClassPreferences_warmUpAndSessionMetaUpdatesTrackAccountState() {
        val ctx = FakeAppContext()
        val tcPrefs = TronClassPreferences(ctx)
        val sid = "2435050003"

        tcPrefs.clearSession(sid)
        assertFalse(tcPrefs.warmUp(sid).isLoggedIn)

        tcPrefs.saveSession(
            sessionId = "sess-123",
            userName = "测试同学",
            userNo = sid,
            studentId = sid
        )
        assertTrue(tcPrefs.isLoggedIn(sid))
        assertEquals("测试同学", tcPrefs.getSessionMetaFast(sid)?.userName)

        tcPrefs.setUserName("新名字", sid)
        assertEquals("新名字", tcPrefs.getUserName(sid))

        tcPrefs.saveCachedCourses(listOf(TronClassCourse(id = 1L, name = "高等数学")), sid)
        tcPrefs.saveCachedTodos(listOf(TronClassTodo(id = 2L, title = "习题", courseId = 1L, courseName = "高等数学")), sid)

        val meta = tcPrefs.warmUp(sid)
        assertTrue(meta.isLoggedIn)
        assertEquals("新名字", meta.userName)
        assertEquals(sid, meta.userNo)

        tcPrefs.clearSession(sid)
        assertFalse(tcPrefs.isLoggedIn(sid))
        assertNull(tcPrefs.getUserName(sid))
    }

    @Test
    fun dataCacheManager_cachesAndClearsGradesAndAcademicBundles() {
        val ctx = FakeAppContext()
        val dcm = DataCacheManager(ctx)
        val sid = "2435050004"

        val report = GradeReport(
            totalCredits = 12.0,
            cumulativeGpa = 3.75,
            cumulativeWeightedScore = 88.5,
            semesters = listOf(
                SemesterGradeSummary(
                    semesterTitle = "2025-2026学年 第1学期",
                    totalCredits = 12.0,
                    weightedAverageScore = 88.5,
                    weightedGpa = 3.75,
                    courses = listOf(
                        CourseGrade(
                            courseName = "大学物理",
                            courseId = "PHY101",
                            credit = 4.0,
                            overallScore = "90",
                            gpa = 4.0,
                            semesterTitle = "2025-2026学年 第1学期"
                        )
                    )
                )
            )
        )
        dcm.saveGrades(report, studentId = sid)
        val gradesBundle = dcm.getGradesWithTime(sid)
        assertNotNull(gradesBundle.report)
        assertEquals(12.0, gradesBundle.report!!.totalCredits, 0.001)
        assertTrue(gradesBundle.updateTime > 0L)

        val progress = AcademicProgress(
            majorName = "计算机科学与技术",
            required = 160.0,
            earned = 80.0,
            categories = emptyList(),
            updatedAt = 123456789L
        )
        dcm.saveAcademicProgress(progress, studentId = sid)
        val acadBundle = dcm.getAcademicProgressWithTime(sid)
        assertNotNull(acadBundle.progress)
        assertEquals(123456789L, acadBundle.updateTime)

        dcm.clearAccountCache(sid)
        assertNull(dcm.getGradesWithTime(sid).report)
        assertEquals(0L, dcm.getGradesWithTime(sid).updateTime)
        assertNull(dcm.getAcademicProgressWithTime(sid).progress)
        assertEquals(0L, dcm.getAcademicProgressWithTime(sid).updateTime)
    }

    @Test
    fun dataCacheManager_fastFileMirrorServesGradesWithoutSecurePrefsAndWarmsMemory() {
        val dir = java.nio.file.Files.createTempDirectory("dcm_fast_test").toFile()
        try {
            val ctx = FakeAppContext(dir)
            val dcm1 = DataCacheManager(ctx)
            val sid = "2435050005"

            assertNull(dcm1.getGradesFromMemoryFast(sid))
            val report = GradeReport(
                totalCredits = 16.0,
                cumulativeGpa = 3.9,
                cumulativeWeightedScore = 91.2,
                semesters = listOf(
                    SemesterGradeSummary(
                        semesterTitle = "2025-2026学年 第2学期",
                        totalCredits = 16.0,
                        weightedAverageScore = 91.2,
                        weightedGpa = 3.9,
                        courses = emptyList()
                    )
                )
            )
            dcm1.saveGrades(report, studentId = sid)
            assertNotNull(dcm1.getGradesFromMemoryFast(sid))

            // Wipe SharedPreferences; fresh DataCacheManager must still load from fast encrypted file.
            ctx.recordingPrefs("usst_jwgl_data_cache").edit().clear().apply()
            ctx.recordingPrefs("usst_jwgl_secure_data_cache").edit().clear().apply()

            val dcm2 = DataCacheManager(ctx)
            assertNull(dcm2.getGradesFromMemoryFast(sid))
            dcm2.warmUpGradesCache(sid)
            val fastMem = dcm2.getGradesFromMemoryFast(sid)
            assertNotNull(fastMem)
            assertEquals(16.0, fastMem!!.report!!.totalCredits, 0.001)
            assertTrue(fastMem.updateTime > 0L)

            dcm2.clearAccountCache(sid)
            assertNull(dcm2.getGradesFromMemoryFast(sid))
            assertNull(dcm2.getGradesWithTime(sid).report)
        } finally {
            dir.deleteRecursively()
        }
    }
}

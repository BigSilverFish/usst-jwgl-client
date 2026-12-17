package cn.edu.usst.jwgl.data.network

import android.content.ContextWrapper
import android.content.SharedPreferences
import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.model.RollcallSubmitResult
import cn.edu.usst.jwgl.data.model.TronClassStudentRollcall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class RollcallVerificationTest {

    private class FakeSharedPreferences : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any>()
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

    private class FakeAppContext : ContextWrapper(null) {
        private val prefsMap = ConcurrentHashMap<String, SharedPreferences>()
        override fun getApplicationContext(): android.content.Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            return prefsMap.getOrPut(name ?: "default") { FakeSharedPreferences() }
        }
    }

    @Test
    fun parseStudentRollcallsVerification_avoidsFalsePositivesFromTopStatusOrSubsetList() {
        val topLevelOnly = """{"status":"on_call_fine","student_rollcalls":[]}"""
        assertEquals(
            RollcallVerificationState.UNAVAILABLE,
            parseStudentRollcallsVerification(topLevelOnly, "2435055230")
        )

        val subsetAllFineWithoutSelf = """
            {
              "status": "on_call_fine",
              "student_rollcalls": [
                {"user_no": "2435055999", "status": "on_call_fine"},
                {"user_no": "2435055888", "status": "on_call_fine"}
              ]
            }
        """.trimIndent()
        assertEquals(
            RollcallVerificationState.UNAVAILABLE,
            parseStudentRollcallsVerification(subsetAllFineWithoutSelf, "2435055230")
        )
    }

    @Test
    fun parseStudentRollcallsVerification_distinguishesConfirmedAndAbsentForTargetStudent() {
        val absentBody = """
            {
              "student_rollcalls": [
                {"user_no": "2435055999", "rollcall_status": "on_call_fine"},
                {"user_no": "2435055230", "rollcall_status": "absent"}
              ]
            }
        """.trimIndent()
        assertEquals(
            RollcallVerificationState.NOT_CONFIRMED,
            parseStudentRollcallsVerification(absentBody, "2435055230")
        )

        val confirmedBody = """
            {
              "student_rollcalls": [
                {"student_no": "2435055999", "student_status": "absent"},
                {"student_no": "2435055230", "student_status": "on_call_fine"}
              ]
            }
        """.trimIndent()
        assertEquals(
            RollcallVerificationState.CONFIRMED,
            parseStudentRollcallsVerification(confirmedBody, "2435055230")
        )
    }

    @Test
    fun invalidateConfirmed_clearsStaleConfirmedWithoutTouchingUnknownOrRejected() {
        val store = RollcallSubmissionStore(FakeAppContext())
        assertTrue(store.claim("2435055230", 1001L))
        assertTrue(store.record("2435055230", 1001L, "confirmed"))
        assertFalse(store.claim("2435055230", 1001L))

        assertTrue(store.invalidateConfirmed("2435055230", 1001L))
        assertNull(store.state("2435055230", 1001L))
        assertTrue(store.claim("2435055230", 1001L))

        // Unknown remains protected against double-send
        assertTrue(store.invalidateConfirmed("2435055230", 1001L))
        assertEquals("unknown", store.state("2435055230", 1001L))
    }

    @Test
    fun sessionVerifiedCache_tracksAndInvalidatesPerAccountAndSessionId() {
        TronClassAuthApi.invalidateVerifiedSession("2435055230")
        assertFalse(TronClassAuthApi.isSessionVerified("2435055230", "sid-1"))

        TronClassAuthApi.markSessionVerified("2435055230", "sid-1")
        assertTrue(TronClassAuthApi.isSessionVerified("2435055230", "sid-1"))
        assertFalse(TronClassAuthApi.isSessionVerified("2435055230", "sid-2"))
        assertFalse(TronClassAuthApi.isSessionVerified("2435055999", "sid-1"))

        TronClassAuthApi.invalidateVerifiedSession("2435055230")
        assertFalse(TronClassAuthApi.isSessionVerified("2435055230", "sid-1"))
    }

    @Test
    fun parseStudentRollcallsVerification_matchesTargetUserIdWhenUserNoMissingOrDifferent() {
        val byUserIdBody = """
            {
              "student_rollcalls": [
                {"user_id": 987654, "status": "on_call_fine"}
              ]
            }
        """.trimIndent()
        assertEquals(
            RollcallVerificationState.CONFIRMED,
            parseStudentRollcallsVerification(byUserIdBody, "2435055230", targetUserId = 987654L)
        )
        assertEquals(
            RollcallVerificationState.UNAVAILABLE,
            parseStudentRollcallsVerification(byUserIdBody, "2435055230", targetUserId = 111111L)
        )
    }

    @Test
    fun releaseUnconfirmedToRejected_demotesUnknownAndConfirmedAndAllowsRetry() {
        val store = RollcallSubmissionStore(FakeAppContext())
        assertTrue(store.claim("2435055230", 2001L))
        assertEquals("unknown", store.state("2435055230", 2001L))

        assertTrue(store.releaseUnconfirmedToRejected("2435055230", 2001L))
        assertEquals("rejected", store.state("2435055230", 2001L))
        assertFalse(store.claim("2435055230", 2001L, allowRejectedRetry = false))
        assertTrue(store.claim("2435055230", 2001L, allowRejectedRetry = true))

        assertTrue(store.record("2435055230", 2001L, "confirmed"))
        assertTrue(store.releaseUnconfirmedToRejected("2435055230", 2001L))
        assertEquals("rejected", store.state("2435055230", 2001L))
    }

    @Test
    fun resolveVerifiedSubmissionOutcome_preventsFailOpenFakeSuccess() {
        val writeOk = RollcallSubmitResult(true, "已确认签到状态：已到", "已到", distance = 5.0)

        // 1. CONFIRMED -> marks confirmed and returns success=true
        val store1 = RollcallSubmissionStore(FakeAppContext())
        assertTrue(store1.claim("2435055230", 3001L))
        val resConfirmed = resolveVerifiedSubmissionOutcome(
            store1, "2435055230", 3001L, writeOk, RollcallVerificationState.CONFIRMED
        )
        assertTrue(resConfirmed.success)
        assertEquals("confirmed", store1.state("2435055230", 3001L))

        // 2. NOT_CONFIRMED -> demotes "unknown" to "rejected" (unlocking retry) and returns success=false
        val store2 = RollcallSubmissionStore(FakeAppContext())
        assertTrue(store2.claim("2435055230", 3002L))
        val resNotConfirmed = resolveVerifiedSubmissionOutcome(
            store2, "2435055230", 3002L, writeOk, RollcallVerificationState.NOT_CONFIRMED
        )
        assertFalse(resNotConfirmed.success)
        assertEquals("rejected", store2.state("2435055230", 3002L))

        // 3. UNAVAILABLE -> never promotes to confirmed, keeps "unknown" lock, returns success=false
        val store3 = RollcallSubmissionStore(FakeAppContext())
        assertTrue(store3.claim("2435055230", 3003L))
        val resUnavailable = resolveVerifiedSubmissionOutcome(
            store3, "2435055230", 3003L, writeOk, RollcallVerificationState.UNAVAILABLE
        )
        assertFalse(resUnavailable.success)
        assertEquals("unknown", store3.state("2435055230", 3003L))
    }

    @Test
    fun parseRollcallAttendanceStats_matchesMultiIdFieldsAndStudentStatus() {
        val body = """
            {
              "student_rollcalls": [
                {"user_id": 987654, "student_status": "on_call_fine"},
                {"student_id": "2435055888", "rollcall_status": "on_call_arrive_late"},
                {"user_no": "2435055999", "status": "absent"}
              ]
            }
        """.trimIndent()

        val matchedByUserId = parseRollcallAttendanceStats(
            rollcallId = 4001L,
            body = body,
            targetStudentId = "2435055230",
            targetUserId = 987654L,
            fallbackAccountId = "2435055230"
        )
        requireNotNull(matchedByUserId)
        assertEquals(1, matchedByUserId.presentCount)
        assertEquals(1, matchedByUserId.lateCount)
        assertEquals(1, matchedByUserId.absentCount)
        assertEquals(3, matchedByUserId.totalCount)
        assertEquals("on_call_fine", matchedByUserId.myStatus)

        val matchedByStudentId = parseRollcallAttendanceStats(
            rollcallId = 4001L,
            body = body,
            targetStudentId = "2435055888",
            targetUserId = 0L,
            fallbackAccountId = "2435055888"
        )
        requireNotNull(matchedByStudentId)
        assertEquals("on_call_arrive_late", matchedByStudentId.myStatus)

        val unmatched = parseRollcallAttendanceStats(
            rollcallId = 4001L,
            body = body,
            targetStudentId = "2435050000",
            targetUserId = 111111L,
            fallbackAccountId = "2435050000"
        )
        requireNotNull(unmatched)
        assertNull(unmatched.myStatus)
    }

    @Test
    fun parseStudentRollcallsVerification_rejectsOngoingOnCallAndUserIdCollisionWhenStudentNoDiffers() {
        val ongoingOnCallBody = """
            {
              "student_rollcalls": [
                {"user_no": "2435055230", "rollcall_status": "on_call", "status": "on_call"}
              ]
            }
        """.trimIndent()
        assertEquals(
            RollcallVerificationState.NOT_CONFIRMED,
            parseStudentRollcallsVerification(ongoingOnCallBody, "2435055230")
        )

        val collidingUserIdBody = """
            {
              "student_rollcalls": [
                {"user_no": "2435055999", "user_id": 987654, "student_status": "on_call_fine"}
              ]
            }
        """.trimIndent()
        assertEquals(
            RollcallVerificationState.UNAVAILABLE,
            parseStudentRollcallsVerification(collidingUserIdBody, "2435055230", targetUserId = 987654L)
        )

        val stats = parseRollcallAttendanceStats(
            rollcallId = 5001L,
            body = collidingUserIdBody,
            targetStudentId = "2435055230",
            targetUserId = 987654L,
            fallbackAccountId = "2435055230"
        )
        requireNotNull(stats)
        assertNull(stats.myStatus)
    }

    @Test
    fun parseRollcallAttendanceStats_doesNotCountOngoingOnCallAsPresent() {
        val body = """
            {
              "student_rollcalls": [
                {"user_no": "2435055230", "rollcall_status": "on_call"},
                {"user_no": "2435055999", "student_status": "on_call_fine"},
                {"user_no": "2435055888", "student_status": "absent"}
              ]
            }
        """.trimIndent()
        val stats = parseRollcallAttendanceStats(
            rollcallId = 5002L,
            body = body,
            targetStudentId = "2435055230"
        )
        requireNotNull(stats)
        assertEquals(1, stats.presentCount)
        assertEquals(1, stats.absentCount)
        assertEquals(3, stats.totalCount)
        assertEquals("on_call", stats.myStatus)
    }

    @Test
    fun studentRollcallActiveConfirmation_requiresExplicitStudentStatusAndIgnoresActivityOnCall() {
        val ongoingNullStudentStatus = TronClassStudentRollcall(
            rollcallId = 6001L,
            studentStatus = null,
            status = "on_call"
        )
        assertFalse(ongoingNullStudentStatus.isConfirmedAttendanceForActiveRollcall())
        assertTrue(ongoingNullStudentStatus.isExplicitlyUnconfirmedForActiveRollcall())

        val literalNullString = TronClassStudentRollcall(
            rollcallId = 6002L,
            studentStatus = "null",
            status = "on_call"
        )
        assertFalse(literalNullString.isConfirmedAttendanceForActiveRollcall())
        assertTrue(literalNullString.isExplicitlyUnconfirmedForActiveRollcall())

        val bareOnCallStudentStatus = TronClassStudentRollcall(
            rollcallId = 6003L,
            studentStatus = "on_call",
            status = "on_call"
        )
        assertFalse(bareOnCallStudentStatus.isConfirmedAttendanceForActiveRollcall())
        assertTrue(bareOnCallStudentStatus.isExplicitlyUnconfirmedForActiveRollcall())

        val absentStudentStatus = TronClassStudentRollcall(
            rollcallId = 6004L,
            studentStatus = "absent",
            status = "on_call"
        )
        assertFalse(absentStudentStatus.isConfirmedAttendanceForActiveRollcall())
        assertTrue(absentStudentStatus.isExplicitlyUnconfirmedForActiveRollcall())

        val fineStudentStatus = TronClassStudentRollcall(
            rollcallId = 6005L,
            studentStatus = "on_call_fine",
            status = "on_call"
        )
        assertTrue(fineStudentStatus.isConfirmedAttendanceForActiveRollcall())
        assertFalse(fineStudentStatus.isExplicitlyUnconfirmedForActiveRollcall())

        val lateStudentStatus = TronClassStudentRollcall(
            rollcallId = 6006L,
            studentStatus = "on_call_arrive_late",
            status = "in_progress"
        )
        assertTrue(lateStudentStatus.isConfirmedAttendanceForActiveRollcall())
        assertFalse(lateStudentStatus.isExplicitlyUnconfirmedForActiveRollcall())

        val statusOnlyFine = TronClassStudentRollcall(
            rollcallId = 6007L,
            studentStatus = null,
            status = "on_call_fine"
        )
        assertTrue(statusOnlyFine.isConfirmedAttendanceForActiveRollcall())
        assertFalse(statusOnlyFine.isExplicitlyUnconfirmedForActiveRollcall())

        val absentOverridesTopFine = TronClassStudentRollcall(
            rollcallId = 6008L,
            studentStatus = "absent",
            status = "on_call_fine"
        )
        assertFalse(absentOverridesTopFine.isConfirmedAttendanceForActiveRollcall())
        assertTrue(absentOverridesTopFine.isExplicitlyUnconfirmedForActiveRollcall())
    }

    @Test
    fun parseOngoingRollcallsVerification_handlesStrictStatusesAndCourseIdExtraction() {
        val body = """
            {
              "rollcalls": [
                {"id": 7001, "course_id": 101, "status": "on_call_fine"},
                {"rollcall_id": 7002, "courseId": 102, "status": "on_call_arrive_late"},
                {"id": 7003, "course_id": 103, "status": "on_call", "rollcall_status": "on_call_fine"},
                {"id": 7004, "course_id": 104, "status": "absent"},
                {"id": 7005, "course_id": 105, "status": "on_call"},
                {"id": 7006, "course_id": 106, "status": "in_progress"},
                {"id": 7007, "course_id": 107, "status": "on_call_fine", "student_status": "absent"},
                {"id": 7008, "course_id": 108, "status": "on_call", "student_status": "on_call_fine"}
              ]
            }
        """.trimIndent()

        assertEquals(RollcallVerificationState.CONFIRMED, parseOngoingRollcallsVerification(body, 7001L))
        assertEquals(RollcallVerificationState.CONFIRMED, parseOngoingRollcallsVerification(body, 7002L))
        assertEquals(RollcallVerificationState.CONFIRMED, parseOngoingRollcallsVerification(body, 7003L))
        assertEquals(RollcallVerificationState.NOT_CONFIRMED, parseOngoingRollcallsVerification(body, 7004L))
        assertEquals(RollcallVerificationState.UNAVAILABLE, parseOngoingRollcallsVerification(body, 7005L))
        assertEquals(RollcallVerificationState.UNAVAILABLE, parseOngoingRollcallsVerification(body, 7006L))
        assertEquals(RollcallVerificationState.NOT_CONFIRMED, parseOngoingRollcallsVerification(body, 7007L))
        assertEquals(RollcallVerificationState.CONFIRMED, parseOngoingRollcallsVerification(body, 7008L))
        assertEquals(RollcallVerificationState.UNAVAILABLE, parseOngoingRollcallsVerification(body, 9999L))

        assertEquals(101L, extractCourseIdFromOngoingRollcalls(body, 7001L))
        assertEquals(102L, extractCourseIdFromOngoingRollcalls(body, 7002L))
        assertEquals(0L, extractCourseIdFromOngoingRollcalls(body, 9999L))
    }

    @Test
    fun parseStudentRollcallsVerificationDetailed_reportsSanitizedMatchMetadata() {
        val bodyByUserNo = """
            {
              "student_rollcalls": [
                {"user_no": "2435055999", "user_id": 111, "student_status": "on_call_fine"},
                {"student_no": "2435055230", "user_id": 987654, "status": "absent"}
              ]
            }
        """.trimIndent()
        val detailStudentNo = parseStudentRollcallsVerificationDetailed(bodyByUserNo, "2435055230", targetUserId = 987654L)
        assertEquals(RollcallVerificationState.NOT_CONFIRMED, detailStudentNo.state)
        assertEquals("student_no", detailStudentNo.matchedBy)
        assertEquals("absent", detailStudentNo.matchedStatus)
        assertEquals(2, detailStudentNo.listSize)
        assertEquals(listOf("status", "student_no", "user_id"), detailStudentNo.entryKeys)
        assertFalse(detailStudentNo.entryKeys.any { it.contains("2435055230") })

        val bodyByUserId = """
            {
              "student_rollcalls": [
                {"user_id": 987654, "student_status": "on_call_fine"}
              ]
            }
        """.trimIndent()
        val detailUserId = parseStudentRollcallsVerificationDetailed(bodyByUserId, "2435055230", targetUserId = 987654L)
        assertEquals(RollcallVerificationState.CONFIRMED, detailUserId.state)
        assertEquals("user_id", detailUserId.matchedBy)
        assertEquals("on_call_fine", detailUserId.matchedStatus)
        assertEquals(1, detailUserId.listSize)
        assertEquals(listOf("student_status", "user_id"), detailUserId.entryKeys)

        val unmatched = parseStudentRollcallsVerificationDetailed(bodyByUserId, "2435055230", targetUserId = 222222L)
        assertEquals(RollcallVerificationState.UNAVAILABLE, unmatched.state)
        assertNull(unmatched.matchedBy)
        assertNull(unmatched.matchedStatus)
        assertEquals(1, unmatched.listSize)
    }
}

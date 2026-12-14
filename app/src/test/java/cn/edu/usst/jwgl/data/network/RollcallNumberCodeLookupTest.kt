package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.model.NumberCodeLookupResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RollcallNumberCodeLookupTest {

    private fun target(id: Long = 1001L, courseId: Long = 2002L, expired: Boolean = false) = TronClassRollcall(
        id = id,
        courseId = courseId,
        courseName = "高等数学",
        type = "number",
        classroom = "一教101",
        isExpired = expired
    )

    @Test
    fun parsesValidFourDigitStringCode() {
        val body = """{"id": 1001, "course_id": 2002, "is_expired": false, "number_code": "0451"}"""
        val res = RollcallNumberCodeLookup.parse(body, target())
        assertTrue(res is NumberCodeLookupResult.Found)
        assertEquals("0451", (res as NumberCodeLookupResult.Found).code)
    }

    @Test
    fun parsesValidFourDigitIntegerCode() {
        val body = """{"rollcall": {"rollcall_id": 1001, "course_id": 2002, "code": 4321}}"""
        val res = RollcallNumberCodeLookup.parse(body, target())
        assertTrue(res is NumberCodeLookupResult.Found)
        assertEquals("4321", (res as NumberCodeLookupResult.Found).code)
    }

    @Test
    fun rejectsExpiredOrMismatchedId() {
        val expiredBody = """{"id": 1001, "course_id": 2002, "is_expired": true, "number_code": "1234"}"""
        val expiredRes = RollcallNumberCodeLookup.parse(expiredBody, target())
        assertTrue(expiredRes is NumberCodeLookupResult.Unavailable && expiredRes.isTerminal)

        val mismatchBody = """{"id": 9999, "course_id": 2002, "number_code": "1234"}"""
        val mismatchRes = RollcallNumberCodeLookup.parse(mismatchBody, target())
        assertTrue(mismatchRes is NumberCodeLookupResult.Unavailable && mismatchRes.isTerminal)
    }

    @Test
    fun rejectsConflictingCodes() {
        val conflictBody = """{"id": 1001, "course_id": 2002, "number_code": "1111", "rollcall": {"id": 1001, "course_id": 2002, "code": "2222"}}"""
        val res = RollcallNumberCodeLookup.parse(conflictBody, target())
        assertTrue(res is NumberCodeLookupResult.Unavailable && res.isTerminal)
    }
}

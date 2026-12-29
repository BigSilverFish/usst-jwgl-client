package cn.edu.usst.jwgl.ui

import cn.edu.usst.jwgl.data.model.StudentProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LoginCommitTest {
    @Test fun failedOrMismatchedLoginDoesNotSwitchAccounts() = runTest {
        val writes = mutableListOf<String>()
        val responses = listOf(
            Result.failure(IllegalStateException("认证失败")),
            Result.success(StudentProfile(studentId = "A")),
            Result.success(StudentProfile())
        )
        for (response in responses) {
            assertTrue(loginAndCommit("B", { response }) { writes += it.studentId }.isFailure)
        }
        assertTrue(writes.isEmpty())
        assertTrue(loginAndCommit("B", {
            assertTrue(writes.isEmpty())
            Result.success(StudentProfile(studentId = "B"))
        }) { writes += it.studentId }.isSuccess)
        assertEquals(listOf("B"), writes)
    }

    @Test fun ssoOnlyReusesPasswordsForTheConfirmedAccount() {
        assertEquals("", matchingPassword("B", "A" to "old", "B" to ""))
        assertEquals("new", matchingPassword("B", "B" to "new", "B" to "old"))
        assertEquals("old", matchingPassword("B", "A" to "new", "B" to "old"))
    }
}

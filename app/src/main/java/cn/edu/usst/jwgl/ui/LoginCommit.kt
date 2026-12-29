package cn.edu.usst.jwgl.ui

import cn.edu.usst.jwgl.data.model.StudentProfile
import java.io.IOException

// saveCredentials also switches the active database and clears the previous account's caches.
internal suspend fun loginAndCommit(
    studentId: String,
    authenticate: suspend () -> Result<StudentProfile>,
    commit: (StudentProfile) -> Unit
): Result<StudentProfile> {
    val result = authenticate()
    val profile = result.getOrNull() ?: return result
    if (studentId.isBlank() || profile.studentId.trim() != studentId) {
        return Result.failure(IOException("教务返回的学号与登录账号不一致，请重新登录"))
    }
    commit(profile)
    return result
}

internal fun matchingPassword(studentId: String, vararg candidates: Pair<String, String>): String =
    candidates.firstOrNull { (id, password) ->
        studentId.isNotBlank() && id.trim() == studentId && password.isNotEmpty()
    }?.second.orEmpty()

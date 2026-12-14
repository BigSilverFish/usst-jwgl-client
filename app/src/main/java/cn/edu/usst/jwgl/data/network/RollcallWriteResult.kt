package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.model.RollcallAttendanceStats
import cn.edu.usst.jwgl.data.model.RollcallSubmitResult
import cn.edu.usst.jwgl.data.model.STRICT_ATTENDED_ROLLCALL_STATUSES
import cn.edu.usst.jwgl.data.model.cleanRollcallStatusToken
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal enum class RollcallVerificationState {
    CONFIRMED,
    NOT_CONFIRMED,
    UNAVAILABLE
}

internal data class RollcallWriteResult(val result: RollcallSubmitResult, val state: String)

internal fun parseRollcallWriteResult(httpCode: Int, body: String): RollcallWriteResult {
    val obj = try { JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject } catch (_: Exception) { null }
    fun text(key: String): String? = try { obj?.get(key)?.takeIf { it.isJsonPrimitive }?.asString } catch (_: Exception) { null }
    val distance = extractDistance(obj)
    val rawErrorCode = text("error_code")?.takeIf { it.isNotBlank() } ?: text("errorCode")?.takeIf { it.isNotBlank() }
    val normalizedErrorCode = rawErrorCode?.lowercase(java.util.Locale.ROOT)?.trim()
    val rawMessage = text("message")?.takeIf { it.isNotBlank() }

    fun mapErrorMessage(defaultMessage: String): String = when {
        normalizedErrorCode == "rollcall_radar_out_of_scope" ||
            normalizedErrorCode == "radar_out_of_rollcall_scope" ||
            rawMessage?.contains("scope", ignoreCase = true) == true ->
            "当前定位超出签到有效范围${distance?.let { " (相距约 ${it.toInt()} 米)" } ?: ""}，请靠近教室或切换为教学楼基准模式"
        normalizedErrorCode == "radar_rollcall_position_invalid" ||
            normalizedErrorCode == "rollcall_position_invalid" ->
            "经纬度坐标为空或无效，请重新定位"
        normalizedErrorCode == "rollcall_device_already_in_use" ->
            "该设备已为其他账号签过到，无法重复签到"
        normalizedErrorCode == "radar_signal_invalid_no_signal" ->
            "本堂课开启了蓝牙信标验证，需要教室蓝牙信号支持"
        normalizedErrorCode == "rollcall_beacon_nonce_invalid" ||
            normalizedErrorCode == "radar_signal_invalid" ||
            normalizedErrorCode == "radar_signal_invalid_timestamp" ->
            "雷达信标信号无效或已过期"
        rawMessage != null -> rawMessage
        else -> defaultMessage
    }

    if (httpCode !in 200..299) {
        val fallback = if (httpCode == 404) "点名已结束或已关闭" else "签到未成功 ($httpCode)，请查看官方记录"
        val message = mapErrorMessage(fallback)
        // A server/proxy error can arrive after the attendance write was applied.
        val state = if (httpCode in 400..499 && httpCode != 408) "rejected" else "unknown"
        return RollcallWriteResult(RollcallSubmitResult(false, message, distance = distance), state)
    }
    val status = text("status")?.lowercase()?.trim()
    val explicitFailure = (try { obj?.get("success")?.asBoolean == false } catch (_: Exception) { false }) ||
        !rawErrorCode.isNullOrBlank()
    val confirmed = !explicitFailure && status in setOf("on_call", "on_call_fine", "on_call_arrive_late", "on_call_leave_early", "on_call_arrive_late_leave_early", "present", "attended", "late", "leave_early")
    val name = text("status_name") ?: status
    if (confirmed) return RollcallWriteResult(RollcallSubmitResult(true, "已确认签到状态：$name", name, distance), "confirmed")
    val rejected = explicitFailure || status in setOf("absent", "failed", "error", "closed", "expired")
    return if (rejected) {
        val message = if (!rawErrorCode.isNullOrBlank()) mapErrorMessage("签到未成功，请查看官方记录") else (rawMessage ?: "签到未成功，请查看官方记录")
        RollcallWriteResult(RollcallSubmitResult(false, message, name, distance), "rejected")
    } else {
        RollcallWriteResult(RollcallSubmitResult(false, "请求结果尚未确认，请查询官方签到记录；不会再次发送", name, distance), "unknown")
    }
}

internal fun decodeTronClassQrId(raw: String, compact: Boolean): Long? {
    val clean = raw.trim().trimStart('\u0010', '\u001a')
    val radix = if (compact) 36 else 10
    return clean.toLongOrNull(radix)?.takeIf { it > 0L }
}

internal fun extractDistance(root: com.google.gson.JsonObject?): Double? {
    if (root == null) return null
    fun findIn(obj: com.google.gson.JsonObject): Double? {
        for (key in listOf("distance", "scope_distance", "distance_meters", "distanceMeters", "scopeDistance")) {
            val elem = obj.get(key)
            if (elem != null && elem.isJsonPrimitive) {
                val d = elem.asString.toDoubleOrNull()
                if (d != null && d.isFinite() && d >= 0.0) return d
            }
        }
        for (subKey in listOf("data", "result", "error", "errors", "scope", "rollcall")) {
            val sub = obj.get(subKey)
            if (sub != null && sub.isJsonObject) {
                val d = findIn(sub.asJsonObject)
                if (d != null) return d
            }
        }
        return null
    }
    return findIn(root)
}

internal data class StudentRollcallsVerificationDetail(
    val state: RollcallVerificationState,
    val matchedBy: String? = null,
    val matchedStatus: String? = null,
    val entryKeys: List<String> = emptyList(),
    val listSize: Int = 0
)

internal fun parseStudentRollcallsVerification(
    body: String,
    targetStudentId: String,
    targetUserId: Long = 0L
): RollcallVerificationState =
    parseStudentRollcallsVerificationDetailed(body, targetStudentId, targetUserId).state

internal fun parseStudentRollcallsVerificationDetailed(
    body: String,
    targetStudentId: String,
    targetUserId: Long = 0L
): StudentRollcallsVerificationDetail {
    val expected = targetStudentId.trim()
    val expectedUid = if (targetUserId > 0L) targetUserId.toString() else null
    if ((expected.isBlank() && expectedUid == null) || body.isBlank()) {
        return StudentRollcallsVerificationDetail(RollcallVerificationState.UNAVAILABLE)
    }
    val root = try {
        JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    } ?: return StudentRollcallsVerificationDetail(RollcallVerificationState.UNAVAILABLE)

    val arr = root.get("student_rollcalls")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: return StudentRollcallsVerificationDetail(RollcallVerificationState.UNAVAILABLE)
    if (arr.size() == 0) return StudentRollcallsVerificationDetail(RollcallVerificationState.UNAVAILABLE)

    fun optStr(obj: JsonObject, key: String): String {
        val el = obj.get(key) ?: return ""
        return if (el.isJsonPrimitive) el.asString.trim() else ""
    }

    val attendedStatuses = STRICT_ATTENDED_ROLLCALL_STATUSES

    for (elem in arr) {
        if (!elem.isJsonObject) continue
        val entry = elem.asJsonObject
        val explicitStudentNoKeys = listOf("user_no", "student_no")
            .filter { k -> optStr(entry, k).let { it.isNotBlank() && !it.equals("null", ignoreCase = true) } }
        val matchedBy: String? = if (explicitStudentNoKeys.isNotEmpty()) {
            if (expected.isNotBlank()) {
                explicitStudentNoKeys.firstOrNull { k -> optStr(entry, k).equals(expected, ignoreCase = true) }
            } else {
                null
            }
        } else {
            val fallbackKeys = listOf("student_id", "user_id")
                .filter { k -> optStr(entry, k).let { it.isNotBlank() && !it.equals("null", ignoreCase = true) } }
            fallbackKeys.firstOrNull { k ->
                val candidate = optStr(entry, k)
                (expected.isNotBlank() && candidate.equals(expected, ignoreCase = true)) ||
                    (expectedUid != null && candidate == expectedUid)
            }
        }
        if (matchedBy == null) continue

        val status = listOf("student_status", "student_rollcall_status", "rollcall_status", "status")
            .firstNotNullOfOrNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) } }
            ?.lowercase()
            ?.trim()
            .orEmpty()

        val state = if (status in attendedStatuses) {
            RollcallVerificationState.CONFIRMED
        } else {
            RollcallVerificationState.NOT_CONFIRMED
        }
        return StudentRollcallsVerificationDetail(
            state = state,
            matchedBy = matchedBy,
            matchedStatus = status.ifBlank { null },
            entryKeys = entry.keySet().sorted(),
            listSize = arr.size()
        )
    }
    return StudentRollcallsVerificationDetail(
        state = RollcallVerificationState.UNAVAILABLE,
        listSize = arr.size()
    )
}

private fun findMatchingOngoingRollcallEntry(
    body: String,
    targetRollcallId: Long
): JsonObject? {
    if (targetRollcallId <= 0L || body.isBlank()) return null
    val root = try {
        JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    } ?: return null
    val arr = root.get("rollcalls")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
    for (elem in arr) {
        if (!elem.isJsonObject) continue
        val item = elem.asJsonObject
        val matched = listOf("id", "rollcall_id", "rollcallId").any { key ->
            val el = item.get(key)
            val id = if (el != null && el.isJsonPrimitive) el.asString.trim().toLongOrNull() else null
            id == targetRollcallId
        }
        if (matched) return item
    }
    return null
}

internal fun parseOngoingRollcallsVerification(
    body: String,
    targetRollcallId: Long
): RollcallVerificationState {
    val item = findMatchingOngoingRollcallEntry(body, targetRollcallId)
        ?: return RollcallVerificationState.UNAVAILABLE

    fun cleanField(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        val el = item.get(key)
        if (el != null && el.isJsonPrimitive) el.asString.cleanRollcallStatusToken() else null
    }

    val studentStatus = cleanField("student_status", "student_rollcall_status")
    if (studentStatus != null) {
        return when {
            studentStatus in STRICT_ATTENDED_ROLLCALL_STATUSES -> RollcallVerificationState.CONFIRMED
            studentStatus == "absent" -> RollcallVerificationState.NOT_CONFIRMED
            else -> RollcallVerificationState.UNAVAILABLE
        }
    }

    val status = cleanField("status")
    val rollcallStatus = cleanField("rollcall_status", "rollcallStatus")
    return when {
        status in STRICT_ATTENDED_ROLLCALL_STATUSES || rollcallStatus in STRICT_ATTENDED_ROLLCALL_STATUSES ->
            RollcallVerificationState.CONFIRMED
        status == "absent" || rollcallStatus == "absent" ->
            RollcallVerificationState.NOT_CONFIRMED
        else ->
            RollcallVerificationState.UNAVAILABLE
    }
}

internal fun extractCourseIdFromOngoingRollcalls(
    body: String,
    targetRollcallId: Long
): Long {
    val item = findMatchingOngoingRollcallEntry(body, targetRollcallId) ?: return 0L
    return listOf("course_id", "courseId").firstNotNullOfOrNull { key ->
        val el = item.get(key)
        if (el != null && el.isJsonPrimitive) el.asString.trim().toLongOrNull()?.takeIf { it > 0L } else null
    } ?: 0L
}

internal fun resolveVerifiedSubmissionOutcome(
    store: RollcallSubmissionStore,
    account: String,
    rollcallId: Long,
    writeResult: RollcallSubmitResult,
    verification: RollcallVerificationState
): RollcallSubmitResult {
    return when (verification) {
        RollcallVerificationState.CONFIRMED -> {
            store.record(account, rollcallId, "confirmed")
            writeResult
        }
        RollcallVerificationState.NOT_CONFIRMED -> {
            store.releaseUnconfirmedToRejected(account, rollcallId)
            RollcallSubmitResult(
                success = false,
                message = "服务端花名册未检测到本人签到记录，请重新签到",
                distance = writeResult.distance
            )
        }
        RollcallVerificationState.UNAVAILABLE -> {
            // Never promote UNAVAILABLE to confirmed; keep "unknown" claim to prevent double submission.
            RollcallSubmitResult(
                success = false,
                message = "已提交响应但服务端花名册暂未核实，请前往官方记录确认",
                statusName = writeResult.statusName,
                distance = writeResult.distance
            )
        }
    }
}

internal fun parseRollcallAttendanceStats(
    rollcallId: Long,
    body: String,
    targetStudentId: String,
    targetUserId: Long = 0L,
    fallbackAccountId: String = ""
): RollcallAttendanceStats? {
    if (body.isBlank()) return null
    val root = try {
        JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    } ?: return null

    val arr = root.get("student_rollcalls")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray

    fun optStr(obj: JsonObject, key: String): String {
        val el = obj.get(key) ?: return ""
        return if (el.isJsonPrimitive) el.asString.trim() else ""
    }

    val expectedStudent = targetStudentId.trim()
    val expectedFallback = fallbackAccountId.trim()
    val expectedUid = if (targetUserId > 0L) targetUserId.toString() else null

    var presentCount = 0
    var lateCount = 0
    var absentCount = 0
    val totalCount = arr?.size() ?: 0
    var myStatus: String? = null

    if (arr != null) {
        for (elem in arr) {
            if (!elem.isJsonObject) continue
            val entry = elem.asJsonObject
            val eStatus = listOf("student_status", "student_rollcall_status", "rollcall_status", "status")
                .firstNotNullOfOrNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && it != "null" } }
                ?.lowercase()
                ?.trim()
                .orEmpty()

            when {
                eStatus == "on_call_fine" || eStatus == "present" || eStatus == "attended" -> presentCount++
                eStatus == "on_call_arrive_late" || eStatus == "late" -> lateCount++
                eStatus == "absent" -> absentCount++
            }

            if (myStatus == null && eStatus.isNotBlank()) {
                val explicitStudentNos = listOf("user_no", "student_no")
                    .mapNotNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) } }
                val matched = if (explicitStudentNos.isNotEmpty()) {
                    explicitStudentNos.any { candidate ->
                        (expectedStudent.isNotBlank() && candidate.equals(expectedStudent, ignoreCase = true)) ||
                            (expectedFallback.isNotBlank() && candidate.equals(expectedFallback, ignoreCase = true))
                    }
                } else {
                    val fallbackIds = listOf("student_id", "user_id")
                        .mapNotNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) } }
                    fallbackIds.any { candidate ->
                        (expectedStudent.isNotBlank() && candidate.equals(expectedStudent, ignoreCase = true)) ||
                            (expectedFallback.isNotBlank() && candidate.equals(expectedFallback, ignoreCase = true)) ||
                            (expectedUid != null && candidate == expectedUid)
                    }
                }
                if (matched) {
                    myStatus = eStatus
                }
            }
        }
    }

    return RollcallAttendanceStats(
        rollcallId = rollcallId,
        presentCount = presentCount,
        totalCount = totalCount,
        lateCount = lateCount,
        absentCount = absentCount,
        myStatus = myStatus
    )
}

internal fun summarizeRollcallJsonForDiagnostic(body: String): String {
    if (body.isBlank()) return "emptyBody"
    val obj = try {
        JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    } ?: return "nonJson(len=${body.length})"

    val keys = obj.keySet().sorted()
    val safeKeys = listOf(
        "status",
        "status_name",
        "student_status",
        "student_rollcall_status",
        "rollcall_status",
        "success",
        "errorCode",
        "message"
    )
    val fields = safeKeys.mapNotNull { key ->
        val el = obj.get(key) ?: return@mapNotNull null
        if (!el.isJsonPrimitive) return@mapNotNull null
        val raw = el.asString.replace("\r", " ").replace("\n", " ").trim()
        if (raw.isEmpty()) return@mapNotNull null
        val clipped = if (key == "message" && raw.length > 80) raw.take(80) + "..." else raw
        "$key=$clipped"
    }
    val listSize = listOf("student_rollcalls", "data").firstNotNullOfOrNull { key ->
        obj.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.size()
    }
    return buildString {
        if (fields.isNotEmpty()) {
            append(fields.joinToString(", "))
            append(", ")
        }
        if (listSize != null) {
            append("listSize=").append(listSize).append(", ")
        }
        append("keys=").append(keys)
    }
}

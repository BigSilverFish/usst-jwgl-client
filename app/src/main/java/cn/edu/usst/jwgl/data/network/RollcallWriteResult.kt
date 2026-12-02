package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.model.RollcallAttendanceStats
import cn.edu.usst.jwgl.data.model.RollcallSubmitResult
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
    if (httpCode !in 200..299) {
        val errorCode = text("errorCode")
        val rawMessage = text("message")?.takeIf { it.isNotBlank() }
        val message = when {
            errorCode == "ROLLCALL_RADAR_OUT_OF_SCOPE" || rawMessage?.contains("scope", ignoreCase = true) == true ->
                "当前定位超出签到有效范围${distance?.let { " (相距约 ${it.toInt()} 米)" } ?: ""}，请靠近教室或切换为教学楼基准模式"
            errorCode == "RADAR_ROLLCALL_POSITION_INVALID" -> "经纬度坐标为空或无效，请重新定位"
            errorCode == "ROLLCALL_DEVICE_ALREADY_IN_USE" -> "该设备已为其他账号签过到，无法重复签到"
            errorCode == "RADAR_SIGNAL_INVALID_NO_SIGNAL" -> "本堂课开启了蓝牙信标验证，需要教室蓝牙信号支持"
            rawMessage != null -> rawMessage
            httpCode == 404 -> "点名已结束或已关闭"
            else -> "签到未成功 ($httpCode)，请查看官方记录"
        }
        // A server/proxy error can arrive after the attendance write was applied.
        val state = if (httpCode in 400..499 && httpCode != 408) "rejected" else "unknown"
        return RollcallWriteResult(RollcallSubmitResult(false, message, distance = distance), state)
    }
    val status = text("status")?.lowercase()?.trim()
    val explicitFailure = (try { obj?.get("success")?.asBoolean == false } catch (_: Exception) { false }) ||
        !text("errorCode").isNullOrBlank()
    val confirmed = !explicitFailure && status in setOf("on_call", "on_call_fine", "on_call_arrive_late", "on_call_leave_early", "on_call_arrive_late_leave_early", "present", "attended", "late", "leave_early")
    val name = text("status_name") ?: status
    if (confirmed) return RollcallWriteResult(RollcallSubmitResult(true, "已确认签到状态：$name", name, distance), "confirmed")
    val rejected = explicitFailure || status in setOf("absent", "failed", "error", "closed", "expired")
    return if (rejected) {
        RollcallWriteResult(RollcallSubmitResult(false, text("message") ?: "签到未成功，请查看官方记录", name, distance), "rejected")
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

internal fun parseStudentRollcallsVerification(
    body: String,
    targetStudentId: String,
    targetUserId: Long = 0L
): RollcallVerificationState {
    val expected = targetStudentId.trim()
    val expectedUid = if (targetUserId > 0L) targetUserId.toString() else null
    if ((expected.isBlank() && expectedUid == null) || body.isBlank()) return RollcallVerificationState.UNAVAILABLE
    val root = try {
        JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    } ?: return RollcallVerificationState.UNAVAILABLE

    val arr = root.get("student_rollcalls")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
        ?: return RollcallVerificationState.UNAVAILABLE
    if (arr.size() == 0) return RollcallVerificationState.UNAVAILABLE

    fun optStr(obj: JsonObject, key: String): String {
        val el = obj.get(key) ?: return ""
        return if (el.isJsonPrimitive) el.asString.trim() else ""
    }

    val attendedStatuses = setOf(
        "on_call",
        "on_call_fine",
        "on_call_arrive_late",
        "on_call_leave_early",
        "on_call_arrive_late_leave_early",
        "present",
        "attended",
        "late",
        "leave_early"
    )

    for (elem in arr) {
        if (!elem.isJsonObject) continue
        val entry = elem.asJsonObject
        val idCandidates = listOf("user_no", "student_no", "student_id", "user_id")
            .mapNotNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && it != "null" } }
        if (idCandidates.isEmpty()) continue
        val matched = idCandidates.any { candidate ->
            (expected.isNotBlank() && candidate.equals(expected, ignoreCase = true)) ||
                (expectedUid != null && candidate == expectedUid)
        }
        if (!matched) continue

        val status = listOf("student_status", "student_rollcall_status", "rollcall_status", "status")
            .firstNotNullOfOrNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && it != "null" } }
            ?.lowercase()
            ?.trim()
            .orEmpty()

        return if (status in attendedStatuses) {
            RollcallVerificationState.CONFIRMED
        } else {
            RollcallVerificationState.NOT_CONFIRMED
        }
    }
    return RollcallVerificationState.UNAVAILABLE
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
                eStatus == "on_call_fine" || eStatus == "on_call" || eStatus == "present" || eStatus == "attended" -> presentCount++
                eStatus == "on_call_arrive_late" || eStatus == "late" -> lateCount++
                eStatus == "absent" -> absentCount++
            }

            if (myStatus == null && eStatus.isNotBlank()) {
                val idCandidates = listOf("user_no", "student_no", "student_id", "user_id")
                    .mapNotNull { k -> optStr(entry, k).takeIf { it.isNotBlank() && it != "null" } }
                val matched = idCandidates.any { candidate ->
                    (expectedStudent.isNotBlank() && candidate.equals(expectedStudent, ignoreCase = true)) ||
                        (expectedFallback.isNotBlank() && candidate.equals(expectedFallback, ignoreCase = true)) ||
                        (expectedUid != null && candidate == expectedUid)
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

package cn.edu.usst.jwgl.data.network

import android.util.Log
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.model.*
import cn.edu.usst.jwgl.data.network.TronClassClient.Companion.BASE_URL
import cn.edu.usst.jwgl.util.AppAuthExpiredException
import cn.edu.usst.jwgl.util.AppNetworkException
import cn.edu.usst.jwgl.util.RollcallDiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal class TronClassRollcallApi(
    private val executor: TronClassSessionExecutor,
    private val authApi: TronClassAuthApi
) {
    companion object {
        private const val TAG = "TronClassRollcallApi"
    }

    private val context get() = executor.context
    private val prefs get() = executor.prefs
    private val gson get() = executor.gson
    private val okHttpClient get() = executor.okHttpClient
    private val submissionClient get() = executor.submissionClient

    private fun accountKey() = executor.accountKey()
    private suspend fun executeRequest(request: Request, expectedAccount: String? = null) = executor.executeRequest(request, expectedAccount)
    private suspend fun refreshSessionOnce(account: String, previousSession: String?) = executor.refreshSessionOnce(account, previousSession)
    private suspend fun ensureSessionForAccount(studentId: String) = authApi.ensureSessionForAccount(studentId)
    private suspend fun refreshSession(studentId: String? = null) = authApi.refreshSession(studentId)
    private fun getUserNo(account: String? = null): String {
        val target = account?.takeIf { it.isNotBlank() } ?: accountKey()
        return prefs.getUserNo(target)?.takeIf { it.isNotBlank() }
            ?: target.ifBlank { cn.edu.usst.jwgl.data.local.DataCacheManager(context).getProfile()?.studentId ?: "" }
    }

    suspend fun fetchOngoingRollcalls(expectedAccount: String? = null): Result<List<TronClassRollcall>> = withContext(Dispatchers.IO) {
        try {
            val url = "$BASE_URL/api/radar/rollcalls?api_version=1.1.0"
            val req = Request.Builder().url(url).get().build()
            val resp = executeRequest(req, expectedAccount)
            val body = resp.body?.string() ?: ""

            if (resp.code == 401) {
                return@withContext Result.failure(AppAuthExpiredException("一网畅学登录已失效，请重新授权登录"))
            }

            if (!resp.isSuccessful) {
                return@withContext Result.failure(AppNetworkException(resp.code, "查询签到状态失败 (${resp.code})", url = url))
            }

            val json = JSONObject(body)
            val arr = json.optJSONArray("rollcalls") ?: throw org.json.JSONException("Missing rollcalls array")
            val list = mutableListOf<TronClassRollcall>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val isNumber = item.optBoolean("is_number", false)
                    val isRadar = item.optBoolean("is_radar", false)
                    val isSelfRegistration = item.optBoolean("is_self_registration", false)
                    val ids = listOf("id", "rollcallId", "rollcall_id").filter { item.has(it) && !item.isNull(it) }
                        .map { item.optString(it).toLongOrNull()?.takeIf { id -> id > 0L }
                            ?: throw org.json.JSONException("Invalid activity ID") }.distinct()
                    if (ids.size != 1) throw org.json.JSONException("Missing or conflicting activity IDs")
                    val courseIds = listOf("courseId", "course_id").filter { item.has(it) && !item.isNull(it) }
                        .map { item.optString(it).toLongOrNull()?.takeIf { id -> id > 0L }
                            ?: throw org.json.JSONException("Invalid course ID") }.distinct()
                    if (courseIds.size > 1) throw org.json.JSONException("Conflicting course IDs")
                    val rawType = item.optString("type", item.optString("source", "")).lowercase(Locale.ROOT).trim()
                    val resolvedType = when {
                        isNumber || rawType == "number" -> "number"
                        isRadar || rawType == "radar" || rawType == "roomis" -> "radar"
                        isSelfRegistration || rawType == "self_registration" -> "self_registration"
                        rawType == "qr" || rawType == "qr_code" || rawType == "qr_rollcall" -> "qr_code"
                        else -> "unknown"
                    }
                    val courseTitle = item.optString("course_title",
                        item.optString("courseName",
                            item.optString("course_name",
                                item.optString("title", null))))
                    val rLat = if (item.has("latitude") && !item.isNull("latitude")) item.optDouble("latitude") else null
                    val rLng = if (item.has("longitude") && !item.isNull("longitude")) item.optDouble("longitude") else null
                    val rScope = if (item.has("scope") && !item.isNull("scope")) item.optDouble("scope") else null
                    val rClassroom = item.optString("classroom", null)
                    val rawNumberCode = listOf("number_code", "numberCode", "code")
                        .firstNotNullOfOrNull { key ->
                            if (item.has(key) && !item.isNull(key)) {
                                item.optString(key)?.trim()?.takeIf { it.matches(Regex("^[0-9]{4}$")) }
                            } else null
                        }

                    fun optClean(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
                        if (item.has(key) && !item.isNull(key)) {
                            item.optString(key).trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                        } else {
                            null
                        }
                    }
                    val status = optClean("status")
                    val studentStatus = optClean("student_status", "student_rollcall_status")
                    val rollcallStatus = optClean("rollcall_status", "rollcallStatus")
                    val isExpired = item.optBoolean("is_expired", false)
                    val itemKeys = item.keys().asSequence().toList().sorted()
                    val scoredValue = if (item.has("scored") && !item.isNull("scored")) item.opt("scored")?.toString() else null
                    val hasAnsweredAt = item.has("answered_at") && !item.isNull("answered_at")
                    val diagDetail =
                        "rollcallId=${ids.single()}, courseId=${courseIds.singleOrNull() ?: 0L}, type=$resolvedType, isRadar=$isRadar, isNumber=$isNumber, status=$status, studentStatus=$studentStatus, rollcallStatus=$rollcallStatus, scored=$scoredValue, hasAnsweredAt=$hasAnsweredAt, isExpired=$isExpired, keys=$itemKeys"
                    Log.i(TAG, "ongoingRollcall $diagDetail")
                    RollcallDiagnosticLogger.record(context, "RADAR_LIST", diagDetail)

                    val r = TronClassRollcall(
                        id = ids.single(),
                        rollcallId = ids.single(),
                        courseId = courseIds.singleOrNull() ?: 0L,
                        courseName = courseTitle,
                        type = resolvedType,
                        status = status,
                        studentStatus = studentStatus,
                        source = optClean("source"),
                        isNumber = isNumber,
                        isRadar = isRadar,
                        isSelfRegistration = isSelfRegistration,
                        latitude = rLat,
                        longitude = rLng,
                        scope = rScope,
                        classroom = rClassroom,
                        numberCode = rawNumberCode,
                        createdAt = optClean("created_at"),
                        rollcallTime = optClean("rollcall_time"),
                        isExpired = isExpired,
                        rollcallStatus = rollcallStatus
                    )
                    list.add(r)
                }
            }

            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "fetchOngoingRollcalls error", e)
            Result.failure(e)
        }
    }

    /**
     * 8. 提交二维码签到
     * PUT /api/rollcall/{rollcallId}/answer_qr_rollcall
     * Body: { "data": qrTokenData, "deviceId": deviceId }
     */
    suspend fun answerQRRollcall(
        rollcallId: Long,
        qrTokenData: String,
        customSessionId: String? = null,
        customDeviceId: String? = null,
        customAccountKey: String? = null,
        allowRejectedRetry: Boolean = true,
        courseIdHint: Long = 0L
    ): Result<RollcallSubmitResult> {
        val capturedAccount = customAccountKey ?: accountKey()
        return withContext(Dispatchers.IO) {
            if (rollcallId <= 0 || qrTokenData.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("请先选择有效活动并重新扫描二维码"))
            }
            try {
                val url = "$BASE_URL/api/rollcall/$rollcallId/answer_qr_rollcall"
                val targetDeviceId = customDeviceId ?: prefs.getDeviceId(capturedAccount)
                val payload = JSONObject().apply {
                    put("data", qrTokenData)
                    put("deviceId", targetDeviceId)
                }

                val reqBuilder = Request.Builder()
                    .url(url)
                    .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

                if (!customSessionId.isNullOrBlank()) {
                    reqBuilder.header("x-session-id", customSessionId)
                    reqBuilder.header("Cookie", "session_id=$customSessionId")
                }

                val req = reqBuilder.build()
                submitProtectedRollcall(
                    req,
                    rollcallId,
                    customSessionId,
                    customAccountKey,
                    capturedAccount,
                    allowRejectedRetry = allowRejectedRetry,
                    courseIdHint = courseIdHint
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "answerQRRollcall error", e)
                Result.failure(e)
            }
        }
    }

    /**
     * 9. 提交数字口令签到
     * PUT /api/rollcall/{rollcallId}/answer_number_rollcall
     * Body: { "numberCode": "1234", "deviceId": deviceId }
     */
    suspend fun answerNumberRollcall(
        rollcallId: Long,
        numberCode: String,
        customSessionId: String? = null,
        customDeviceId: String? = null,
        customAccountKey: String? = null,
        courseIdHint: Long = 0L
    ): Result<RollcallSubmitResult> {
        val capturedAccount = customAccountKey ?: accountKey()
        return withContext(Dispatchers.IO) {
            try {
                val targetRollcallId = rollcallId
                if (targetRollcallId <= 0L || !numberCode.matches(Regex("[0-9]{4}"))) {
                    return@withContext Result.failure(IllegalArgumentException("必须选择明确的数字签到活动并输入四位数字"))
                }
                val url = "$BASE_URL/api/rollcall/$targetRollcallId/answer_number_rollcall"
                val targetDeviceId = customDeviceId ?: prefs.getDeviceId(capturedAccount)
                val payload = JSONObject().apply {
                    put("numberCode", numberCode.trim())
                    put("deviceId", targetDeviceId)
                }

                val reqBuilder = Request.Builder()
                    .url(url)
                    .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

                if (!customSessionId.isNullOrBlank()) {
                    reqBuilder.header("x-session-id", customSessionId)
                    reqBuilder.header("Cookie", "session_id=$customSessionId")
                }

                val req = reqBuilder.build()
                submitProtectedRollcall(
                    req,
                    targetRollcallId,
                    customSessionId,
                    customAccountKey,
                    capturedAccount,
                    allowRejectedRetry = true,
                    courseIdHint = courseIdHint
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "answerNumberRollcall error", e)
                Result.failure(e)
            }
        }
    }

    /**
     * 9.2 提交学生自主点名
     * PUT /api/rollcall/{rollcallId}/answer_self_registration_rollcall
     * Body: { "deviceId": deviceId }
     */
    suspend fun answerSelfRegistrationRollcall(
        rollcallId: Long,
        customSessionId: String? = null,
        customDeviceId: String? = null,
        customAccountKey: String? = null,
        courseIdHint: Long = 0L
    ): Result<RollcallSubmitResult> {
        val capturedAccount = customAccountKey ?: accountKey()
        return withContext(Dispatchers.IO) {
            try {
                if (rollcallId <= 0L) {
                    return@withContext Result.failure(IllegalArgumentException("请先选择明确的自主签到活动"))
                }
                val url = "$BASE_URL/api/rollcall/$rollcallId/answer_self_registration_rollcall"
                val targetDeviceId = customDeviceId ?: prefs.getDeviceId(capturedAccount)
                val payload = JSONObject().apply {
                    put("deviceId", targetDeviceId)
                }

                val reqBuilder = Request.Builder()
                    .url(url)
                    .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

                if (!customSessionId.isNullOrBlank()) {
                    reqBuilder.header("x-session-id", customSessionId)
                    reqBuilder.header("Cookie", "session_id=$customSessionId")
                }

                val req = reqBuilder.build()
                submitProtectedRollcall(
                    req,
                    rollcallId,
                    customSessionId,
                    customAccountKey,
                    capturedAccount,
                    allowRejectedRetry = true,
                    courseIdHint = courseIdHint
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "answerSelfRegistrationRollcall error", e)
                Result.failure(e)
            }
        }
    }

    private data class ProtectedRollcallOutcome(
        val submitResult: RollcallSubmitResult,
        val httpCode: Int? = null,
        val rawBody: String? = null
    )

    private suspend fun submitProtectedRollcall(
        request: Request, rollcallId: Long, customSessionId: String?, customAccountKey: String?, capturedAccount: String,
        allowRejectedRetry: Boolean = false,
        courseIdHint: Long = 0L
    ): Result<RollcallSubmitResult> =
        submitProtectedRollcallWithRaw(
            request, rollcallId, customSessionId, customAccountKey, capturedAccount, allowRejectedRetry, courseIdHint
        ).map { it.submitResult }

    private suspend fun submitProtectedRollcallWithRaw(
        request: Request, rollcallId: Long, customSessionId: String?, customAccountKey: String?, capturedAccount: String,
        allowRejectedRetry: Boolean = false,
        courseIdHint: Long = 0L
    ): Result<ProtectedRollcallOutcome> {
        val account = capturedAccount
        if (account.isBlank() || (!customSessionId.isNullOrBlank() && customAccountKey.isNullOrBlank())) {
            return Result.failure(IllegalArgumentException("无法确认本次签到账号"))
        }
        var session = customSessionId ?: prefs.getSessionId(account)?.takeIf { it.isNotBlank() }
        if (customSessionId.isNullOrBlank() && !session.isNullOrBlank() && !TronClassAuthApi.isSessionVerified(account, session)) {
            session = ensureSessionForAccount(account).getOrNull()
        } else if (session.isNullOrBlank()) {
            session = ensureSessionForAccount(account).getOrNull()
        }
        if (session.isNullOrBlank()) return Result.failure(AppAuthExpiredException())
        val body = request.body ?: return Result.failure(IllegalArgumentException("缺少签到内容"))
        val authBuilder = request.newBuilder().header("x-session-id", session)
        if (request.header("Cookie") == null) {
            authBuilder.header("Cookie", "session_id=$session")
        }
        val authenticated = authBuilder.method(request.method, SingleAttemptRequestBody(body)).build()
        currentCoroutineContext().ensureActive()
        if (customAccountKey == null && account != accountKey()) throw CancellationException("Account changed before submission")
        val store = RollcallSubmissionStore(context)
        var claimed = store.claim(account, rollcallId, allowRejectedRetry)
        if (!claimed && store.state(account, rollcallId) == "confirmed") {
            RollcallDiagnosticLogger.record(
                context,
                "SUBMIT_SKIP",
                "rollcallId=$rollcallId, reason=local_confirmed_recheck, isCustomAccount=${customAccountKey != null}"
            )
            val check = verifyRollcallAttendance(rollcallId, account, session, account, courseIdHint)
            if (check == RollcallVerificationState.CONFIRMED) {
                return recoverUnknownRollcall(
                    account = account,
                    rollcallId = rollcallId,
                    result = Result.success(RollcallSubmitResult(true, "官方记录已确认本活动签到成功")),
                    customSessionId = if (customAccountKey != null) session else null,
                    courseIdHint = courseIdHint
                ).map { ProtectedRollcallOutcome(it) }
            } else if (check == RollcallVerificationState.NOT_CONFIRMED) {
                RollcallDiagnosticLogger.record(
                    context,
                    "SUBMIT_UNLOCK",
                    "rollcallId=$rollcallId, reason=recheck_not_confirmed_cleared_local_confirmed"
                )
                store.invalidateConfirmed(account, rollcallId)
                claimed = store.claim(account, rollcallId, allowRejectedRetry)
            } else {
                RollcallDiagnosticLogger.record(
                    context,
                    "SUBMIT_SKIP",
                    "rollcallId=$rollcallId, reason=local_confirmed_recheck_unavailable, isCustomAccount=${customAccountKey != null}"
                )
                return Result.success(ProtectedRollcallOutcome(RollcallSubmitResult(false, "本机有旧签到记录但暂无法从官方花名册核实，请前往畅课官方确认")))
            }
        }
        if (!claimed) {
            val state = store.state(account, rollcallId)
            RollcallDiagnosticLogger.record(
                context,
                "SUBMIT_SKIP",
                "rollcallId=$rollcallId, reason=store_locked, storeState=$state, isCustomAccount=${customAccountKey != null}"
            )
            if (state == null) return Result.failure(Exception("无法持久化签到保护记录，本次未发送"))
            return recoverUnknownRollcall(
                account = account,
                rollcallId = rollcallId,
                result = Result.success(RollcallSubmitResult(false, "本活动已有提交记录，请查询官方状态；为避免消耗错误次数不会再次发送")),
                customSessionId = if (customAccountKey != null) session else null,
                courseIdHint = courseIdHint
            ).map { ProtectedRollcallOutcome(it) }
        }
        var activeSession = session
        var capturedHttpCode: Int? = null
        var capturedRawBody: String? = null
        val result = try {
            var response = executeRequest(authenticated)
            if (response.code == 401) {
                response.close()
                var refreshedSession = if (customAccountKey == null) {
                    if (refreshSessionOnce(account, session).getOrDefault(false)) {
                        prefs.getSessionId(account)?.takeIf { it.isNotBlank() && it != session }
                    } else null
                } else {
                    refreshSession(account)
                    prefs.getSessionId(account)?.takeIf { it.isNotBlank() && it != session }
                }
                if (refreshedSession.isNullOrBlank()) {
                    val auth = cn.edu.usst.jwgl.data.local.AuthPreferences(context)
                    val pwd = if (auth.getStudentId().trim() == account) auth.getPassword() else ""
                    if (pwd.isNotBlank() && authApi.silentLoginTronClass(account, pwd).isSuccess) {
                        refreshedSession = prefs.getSessionId(account)?.takeIf { it.isNotBlank() && it != session }
                    }
                }
                if (!refreshedSession.isNullOrBlank()) {
                    activeSession = refreshedSession
                    val retriedReq = request.newBuilder()
                        .header("x-session-id", refreshedSession)
                        .header("Cookie", "session_id=$refreshedSession")
                        .method(request.method, SingleAttemptRequestBody(body))
                        .build()
                    response = executeRequest(retriedReq)
                } else {
                    store.record(account, rollcallId, "rejected")
                    return Result.success(ProtectedRollcallOutcome(RollcallSubmitResult(false, "一网畅学登录已失效，请重新授权登录"), 401, null))
                }
            }
            val (httpCode, rawBody) = response.use { it.code to it.body?.string().orEmpty() }
            capturedHttpCode = httpCode
            capturedRawBody = rawBody
            val parsed = parseRollcallWriteResult(httpCode, rawBody)
            RollcallDiagnosticLogger.record(
                context,
                "SUBMIT_HTTP",
                "rollcallId=$rollcallId, http=$httpCode, writeState=${parsed.state}, writeStatus=${parsed.result.statusName}, ${summarizeRollcallJsonForDiagnostic(rawBody)}"
            )
            if (parsed.result.success) {
                var verified = verifyRollcallAttendance(rollcallId, account, activeSession, account, courseIdHint)
                if (verified != RollcallVerificationState.CONFIRMED) {
                    kotlinx.coroutines.delay(800L)
                    verified = verifyRollcallAttendance(rollcallId, account, activeSession, account, courseIdHint)
                }
                Log.i(
                    TAG,
                    "submitProtectedRollcall rollcallId=$rollcallId, writeState=${parsed.state}, writeStatus=${parsed.result.statusName}, verified=$verified"
                )
                val outcome = resolveVerifiedSubmissionOutcome(
                    store = store,
                    account = account,
                    rollcallId = rollcallId,
                    writeResult = parsed.result,
                    verification = verified
                )
                RollcallDiagnosticLogger.record(
                    context,
                    "SUBMIT_VERIFY",
                    "rollcallId=$rollcallId, writeState=${parsed.state}, verified=$verified, finalSuccess=${outcome.success}, storeState=${store.state(account, rollcallId)}"
                )
                Result.success(outcome)
            } else {
                Log.i(
                    TAG,
                    "submitProtectedRollcall rollcallId=$rollcallId, writeState=${parsed.state}, msg=${parsed.result.message}"
                )
                store.record(account, rollcallId, parsed.state)
                Result.success(parsed.result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The durable unknown claim is intentionally retained across process death and timeouts.
            RollcallDiagnosticLogger.record(
                context,
                "SUBMIT_ERR",
                "rollcallId=$rollcallId, error=${e.javaClass.simpleName}"
            )
            Result.success(RollcallSubmitResult(false, "请求结果未知，请查询官方签到记录；不会再次发送"))
        }
        return recoverUnknownRollcall(
            account = account,
            rollcallId = rollcallId,
            result = result,
            customSessionId = if (customAccountKey != null) activeSession else null,
            courseIdHint = courseIdHint
        ).map { ProtectedRollcallOutcome(it, capturedHttpCode, capturedRawBody) }
    }

    private suspend fun recoverUnknownRollcall(
        account: String,
        rollcallId: Long,
        result: Result<RollcallSubmitResult>,
        customSessionId: String? = null,
        courseIdHint: Long = 0L,
        retryDelayMs: Long = 1200L
    ): Result<RollcallSubmitResult> {
        val store = RollcallSubmissionStore(context)
        if (result.getOrNull()?.success == true || store.state(account, rollcallId) != "unknown") {
            return result
        }
        if (customSessionId.isNullOrBlank() && account != accountKey()) {
            return result
        }
        var resolvedCourseId = resolveCourseIdHint(
            rollcallId = rollcallId,
            account = account,
            customSessionId = customSessionId,
            courseIdHint = courseIdHint
        )
        if (resolvedCourseId <= 0L && account == accountKey()) {
            resolvedCourseId = fetchOngoingRollcalls(account).getOrNull()?.singleOrNull {
                it.getEffectiveId() == rollcallId && it.courseId > 0L
            }?.courseId ?: 0L
        }
        if (resolvedCourseId <= 0L) return result

        suspend fun checkConfirmedRecord(): TronClassStudentRollcall? {
            val records = fetchCourseStudentRollcalls(resolvedCourseId, account, customSessionId).getOrNull() ?: return null
            val match = records.singleOrNull { it.getEffectiveId() == rollcallId } ?: return null
            if (match.isConfirmedAttendanceForActiveRollcall()) {
                store.record(account, rollcallId, "confirmed")
                return match
            }
            return null
        }

        checkConfirmedRecord()?.let { firstRecord ->
            return Result.success(RollcallSubmitResult(true, "官方记录已确认：${firstRecord.getStatusDisplayName()}"))
        }
        if (retryDelayMs > 0L) {
            kotlinx.coroutines.delay(retryDelayMs)
            checkConfirmedRecord()?.let { secondRecord ->
                return Result.success(RollcallSubmitResult(true, "官方记录已确认：${secondRecord.getStatusDisplayName()}"))
            }
        }
        return result
    }

    /** Read-only recovery for a write whose result is unknown. Absence never enables another write. */
    suspend fun queryRollcallAttendance(rollcall: TronClassRollcall, expectedAccount: String? = null): Result<TronClassStudentRollcall?> {
        val account = expectedAccount ?: accountKey()
        if (account != accountKey()) throw CancellationException("Account changed before checking attendance")
        if (account.isBlank() || rollcall.courseId <= 0L || rollcall.getEffectiveId() <= 0L) {
            return Result.failure(IllegalArgumentException("缺少明确的账号、课程或活动"))
        }
        return withContext(Dispatchers.IO) {
            val records = fetchCourseStudentRollcalls(rollcall.courseId, account).getOrElse {
                if (it is CancellationException) throw it
                return@withContext Result.failure(it)
            }
            if (account != accountKey()) throw CancellationException("Account changed while checking attendance")
            val matches = records.filter { it.getEffectiveId() == rollcall.getEffectiveId() }
            if (matches.size > 1) return@withContext Result.failure(Exception("本活动记录不唯一，请查看官方平台"))
            val record = matches.singleOrNull()
            if (record?.isAttended() == true || record?.isLateOrEarly() == true) {
                RollcallSubmissionStore(context).record(account, rollcall.getEffectiveId(), "confirmed")
            }
            Result.success(record)
        }
    }

    /**
     * 9.1 查询点名精简信息（检测是否启用了蓝牙信标等）
     * GET /api/rollcall/{rollcallId}/lite
     */
    suspend fun getRollcallInfoLite(rollcallId: Long): Result<JSONObject> = withContext(Dispatchers.IO) {
        try {
            val url = "$BASE_URL/api/rollcall/$rollcallId/lite"
            val req = Request.Builder().url(url).get().build()
            val resp = executeRequest(req)
            val body = resp.body?.string() ?: ""
            if (resp.isSuccessful) {
                Result.success(JSONObject(body))
            } else {
                Result.failure(Exception("获取点名详情失败 (${resp.code})"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "getRollcallInfoLite error", e)
            Result.failure(e)
        }
    }

    /**
     * 9.2 提交雷达点名（定位签到）
     * PUT /api/rollcall/{rollcallId}/answer?api_version=1.76
     * Body: { "deviceId": "...", "latitude": 31.xxx, "longitude": 121.xxx, "accuracy": 15.0, "altitude": 10.0, "radarSignal": null }
     */
    suspend fun answerRadarRollcall(
        rollcallId: Long,
        latitude: Double,
        longitude: Double,
        accuracy: Double? = null,
        customSessionId: String? = null,
        customDeviceId: String? = null,
        customAccountKey: String? = null,
        courseIdHint: Long = 0L
    ): Result<RollcallSubmitResult> {
        val capturedAccount = customAccountKey ?: accountKey()
        return withContext(Dispatchers.IO) {
        try {
            if (capturedAccount.isBlank() || rollcallId <= 0L || !latitude.isFinite() || !longitude.isFinite() ||
                latitude !in -90.0..90.0 || longitude !in -180.0..180.0 || (accuracy != null && (!accuracy.isFinite() || accuracy < 0.0))) {
                return@withContext Result.failure(IllegalArgumentException("签到活动或位置无效"))
            }
            val url = "$BASE_URL/api/rollcall/$rollcallId/answer?api_version=1.76"
            val targetDeviceId = customDeviceId ?: prefs.getDeviceId(capturedAccount)
            val payload = JSONObject().apply {
                put("deviceId", targetDeviceId)
                put("latitude", latitude)
                put("longitude", longitude)
                if (accuracy != null) put("accuracy", accuracy)
                put("altitude", 10.0)
                put("radarSignal", JSONObject.NULL)
            }

            Log.i(TAG, "Submitting radar rollcall: rollcallId=$rollcallId, lat=***, lng=***, devId=***, hasCustomSession=${!customSessionId.isNullOrBlank()}")

            val reqBuilder = Request.Builder()
                .url(url)
                .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

            if (!customSessionId.isNullOrBlank()) {
                reqBuilder.header("x-session-id", customSessionId)
                reqBuilder.header("Cookie", "session_id=$customSessionId")
            }

            // Only an explicit new radar action may retry a definite rejection; unknown writes remain blocked.
            submitProtectedRollcall(
                reqBuilder.build(),
                rollcallId,
                customSessionId,
                customAccountKey,
                capturedAccount,
                allowRejectedRetry = true,
                courseIdHint = courseIdHint
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "answerRadarRollcall error", e)
            Result.failure(e)
        }
        }
    }

    suspend fun executeRawAuthenticatedGet(
        url: String,
        customSessionId: String? = null,
        expectedAccount: String? = null
    ): Result<Pair<Int, String>> = withContext(Dispatchers.IO) {
        try {
            val reqBuilder = Request.Builder().url(url).get()
            if (!customSessionId.isNullOrBlank()) {
                reqBuilder.header("x-session-id", customSessionId)
                reqBuilder.header("Cookie", "session_id=$customSessionId")
            }
            val resp = executeRequest(reqBuilder.build(), expectedAccount)
            resp.use { r ->
                Result.success(r.code to r.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun executeCustomSessionGetWithRefresh(
        url: String,
        account: String,
        initialSessionId: String
    ): Pair<okhttp3.Response, String> {
        fun buildReq(sid: String): Request = Request.Builder()
            .url(url)
            .header("x-session-id", sid)
            .header("Cookie", "session_id=$sid")
            .get()
            .build()

        var activeSid = initialSessionId
        var resp = okHttpClient.newCall(buildReq(activeSid)).awaitBuffered().response(buildReq(activeSid))
        if (resp.code == 401 && account.isNotBlank()) {
            resp.close()
            refreshSession(account)
            val refreshed = prefs.getSessionId(account)?.takeIf { it.isNotBlank() && it != activeSid }
                ?: run {
                    val auth = cn.edu.usst.jwgl.data.local.AuthPreferences(context)
                    val pwd = if (auth.getStudentId().trim() == account) auth.getPassword() else ""
                    if (pwd.isNotBlank() && authApi.silentLoginTronClass(account, pwd).isSuccess) {
                        prefs.getSessionId(account)?.takeIf { it.isNotBlank() && it != activeSid }
                    } else null
                }
            if (!refreshed.isNullOrBlank()) {
                activeSid = refreshed
            }
            val retryReq = buildReq(activeSid)
            resp = okHttpClient.newCall(retryReq).awaitBuffered().response(retryReq)
        }
        return resp to activeSid
    }

    private suspend fun resolveCourseIdHint(
        rollcallId: Long,
        account: String,
        customSessionId: String?,
        courseIdHint: Long
    ): Long {
        if (courseIdHint > 0L) return courseIdHint
        if (rollcallId <= 0L) return 0L
        return try {
            val url = "$BASE_URL/api/rollcall/$rollcallId/lite"
            val resp = if (!customSessionId.isNullOrBlank()) {
                executeCustomSessionGetWithRefresh(url, account, customSessionId).first
            } else {
                executeRequest(Request.Builder().url(url).get().build(), account)
            }
            resp.use { r ->
                if (!r.isSuccessful) return@use 0L
                val json = JSONObject(r.body?.string().orEmpty())
                json.optLong("course_id", 0L).takeIf { it > 0L }
                    ?: json.optLong("courseId", 0L).takeIf { it > 0L }
                    ?: 0L
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0L
        }
    }

    suspend fun verifyRollcallAttendance(
        rollcallId: Long,
        studentId: String,
        customSessionId: String? = null,
        expectedAccount: String? = null,
        courseIdHint: Long = 0L
    ): RollcallVerificationState = withContext(Dispatchers.IO) {
        if (rollcallId <= 0L || studentId.isBlank()) return@withContext RollcallVerificationState.UNAVAILABLE
        val account = expectedAccount ?: accountKey()
        try {
            var effectiveSessionId = customSessionId

            // Channel 1 (Primary): official student-scoped ongoing rollcalls (/api/radar/rollcalls).
            val radarUrl = "$BASE_URL/api/radar/rollcalls?api_version=1.1.0"
            val radarResp = if (!effectiveSessionId.isNullOrBlank()) {
                val (r, updatedSid) = executeCustomSessionGetWithRefresh(radarUrl, account, effectiveSessionId)
                effectiveSessionId = updatedSid
                r
            } else {
                executeRequest(Request.Builder().url(radarUrl).get().build(), account)
            }
            val (radarCode, radarBody) = radarResp.use { it.code to if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            val radarParsed = parseOngoingRollcallsVerification(radarBody, rollcallId)
            if (radarParsed == RollcallVerificationState.CONFIRMED) {
                Log.i(TAG, "verifyRollcallAttendance rollcallId=$rollcallId, radar=CONFIRMED")
                RollcallDiagnosticLogger.record(
                    context,
                    "VERIFY",
                    "rollcallId=$rollcallId, radarHttp=$radarCode, radar=CONFIRMED, final=CONFIRMED"
                )
                RollcallSubmissionStore(context).record(account, rollcallId, "confirmed")
                return@withContext RollcallVerificationState.CONFIRMED
            }
            if (radarParsed == RollcallVerificationState.NOT_CONFIRMED) {
                Log.i(TAG, "verifyRollcallAttendance rollcallId=$rollcallId, radar=NOT_CONFIRMED")
                RollcallDiagnosticLogger.record(
                    context,
                    "VERIFY",
                    "rollcallId=$rollcallId, radarHttp=$radarCode, radar=NOT_CONFIRMED, final=NOT_CONFIRMED"
                )
                return@withContext RollcallVerificationState.NOT_CONFIRMED
            }

            // Channel 2 (Secondary): student's own course rollcall history.
            val radarCourseId = extractCourseIdFromOngoingRollcalls(radarBody, rollcallId)
            val effectiveCourseHint = if (courseIdHint > 0L) courseIdHint else radarCourseId
            val resolvedCourseId = resolveCourseIdHint(rollcallId, account, effectiveSessionId, effectiveCourseHint)
            if (resolvedCourseId > 0L) {
                val records = fetchCourseStudentRollcalls(resolvedCourseId, account, effectiveSessionId).getOrNull()
                val match = records?.singleOrNull { it.getEffectiveId() == rollcallId }
                val courseState = when {
                    match == null -> RollcallVerificationState.UNAVAILABLE
                    match.isConfirmedAttendanceForActiveRollcall() -> RollcallVerificationState.CONFIRMED
                    match.isExplicitlyUnconfirmedForActiveRollcall() -> RollcallVerificationState.NOT_CONFIRMED
                    else -> RollcallVerificationState.UNAVAILABLE
                }
                if (courseState == RollcallVerificationState.CONFIRMED) {
                    RollcallSubmissionStore(context).record(account, rollcallId, "confirmed")
                }
                if (courseState != RollcallVerificationState.UNAVAILABLE) {
                    Log.i(
                        TAG,
                        "verifyRollcallAttendance rollcallId=$rollcallId, radar=$radarParsed, courseId=$resolvedCourseId, studentStatus=${match?.studentStatus}, activityStatus=${match?.status}, final=$courseState"
                    )
                    RollcallDiagnosticLogger.record(
                        context,
                        "VERIFY",
                        "rollcallId=$rollcallId, radarHttp=$radarCode, radar=$radarParsed, courseId=$resolvedCourseId, courseStudentStatus=${match?.studentStatus}, courseStatus=${match?.status}, final=$courseState"
                    )
                    return@withContext courseState
                }
            }

            // Channel 3 (Last-resort fallback): class roster (/student_rollcalls).
            val url = "$BASE_URL/api/rollcall/$rollcallId/student_rollcalls"
            val resp = if (!effectiveSessionId.isNullOrBlank()) {
                val (r, updatedSid) = executeCustomSessionGetWithRefresh(url, account, effectiveSessionId)
                effectiveSessionId = updatedSid
                r
            } else {
                executeRequest(Request.Builder().url(url).get().build(), account)
            }
            val (rosterCode, rosterBody) = resp.use { it.code to if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            val userIdHint = prefs.getUserId(account)
            val rosterDetail = parseStudentRollcallsVerificationDetailed(rosterBody, studentId, userIdHint)
            if (rosterDetail.state == RollcallVerificationState.CONFIRMED) {
                RollcallSubmissionStore(context).record(account, rollcallId, "confirmed")
            }
            Log.i(
                TAG,
                "verifyRollcallAttendance rollcallId=$rollcallId, radar=$radarParsed, courseId=$resolvedCourseId, roster=${rosterDetail.state}, matchedBy=${rosterDetail.matchedBy}, matchedStatus=${rosterDetail.matchedStatus}, final=${rosterDetail.state}"
            )
            RollcallDiagnosticLogger.record(
                context,
                "VERIFY",
                "rollcallId=$rollcallId, radarHttp=$radarCode, radar=$radarParsed, courseId=$resolvedCourseId, rosterHttp=$rosterCode, roster=${rosterDetail.state}, matchedBy=${rosterDetail.matchedBy}, matchedStatus=${rosterDetail.matchedStatus}, listSize=${rosterDetail.listSize}, entryKeys=${rosterDetail.entryKeys}, final=${rosterDetail.state}"
            )
            rosterDetail.state
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "verifyRollcallAttendance error for rollcall $rollcallId, student $studentId: ${e.message}")
            RollcallDiagnosticLogger.record(
                context,
                "VERIFY_ERR",
                "rollcallId=$rollcallId, error=${e.javaClass.simpleName}"
            )
            RollcallVerificationState.UNAVAILABLE
        }
    }

    /**
     * 查询指定点名的实时出勤人数与全班统计
     * GET /api/rollcall/{rollcallId}/student_rollcalls
     */
    suspend fun fetchRollcallAttendanceStats(
        rollcallId: Long,
        expectedAccount: String? = null
    ): Result<cn.edu.usst.jwgl.data.model.RollcallAttendanceStats> = withContext(Dispatchers.IO) {
        if (rollcallId <= 0L) return@withContext Result.failure(IllegalArgumentException("点名 ID 无效"))
        val account = expectedAccount ?: accountKey()
        try {
            val url = "$BASE_URL/api/rollcall/$rollcallId/student_rollcalls"
            val req = Request.Builder().url(url).get().build()
            val resp = executeRequest(req, account)
            if (!resp.isSuccessful) {
                return@withContext Result.failure(Exception("获取出勤统计失败 (${resp.code})"))
            }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return@withContext Result.failure(Exception("响应为空"))

            val stats = parseRollcallAttendanceStats(
                rollcallId = rollcallId,
                body = body,
                targetStudentId = getUserNo(account),
                targetUserId = prefs.getUserId(account),
                fallbackAccountId = account
            ) ?: return@withContext Result.failure(Exception("响应格式无效"))
            Result.success(stats)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetchRollcallAttendanceStats error for rollcall $rollcallId: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * 10. 解析扫码得到的二维码字符串
     * 深度对齐一网畅学官方协议：
     * 1. 短链格式: https://.../j?p=... 或 /scanner-jumper?p=... (以及 _p 参数)
     * 2. 官方 Base36 压缩算法 (4~rollcallId!3~data!0~courseId, 包含 \u0010 前缀)
     * 3. 标准 JSON 格式
     * 4. 任意带有 rollcallId/data 查询参数的链接
     */

    suspend fun fetchCourseStudentRollcalls(
        courseId: Long,
        expectedAccount: String? = null,
        customSessionId: String? = null
    ): Result<List<TronClassStudentRollcall>> = withContext(Dispatchers.IO) {
        val account = expectedAccount ?: accountKey()
        if (account.isBlank() || courseId <= 0L) return@withContext Result.failure(IllegalArgumentException("缺少明确的账号或课程"))
        try {
            var activeSession = customSessionId
            var uid = prefs.getUserId(account)
            if (uid <= 0L) {
                // 尝试从 /api/users/me 补全用户 ID
                try {
                    val meUrl = "$BASE_URL/api/users/me"
                    val meResp = if (!activeSession.isNullOrBlank()) {
                        val (r, updatedSid) = executeCustomSessionGetWithRefresh(meUrl, account, activeSession)
                        activeSession = updatedSid
                        r
                    } else {
                        executeRequest(Request.Builder().url(meUrl).build(), account)
                    }
                    meResp.use { resp ->
                        if (resp.isSuccessful) {
                            val meJson = JSONObject(resp.body?.string() ?: "")
                            uid = meJson.optLong("id", 0L)
                            if (uid > 0L) {
                                prefs.setUserId(uid, account)
                            }
                        } else if (resp.code == 401) {
                            return@withContext Result.failure(AppAuthExpiredException())
                        } else if (resp.code == 403) {
                            return@withContext Result.failure(AppNetworkException(403, "当前账号无权读取签到记录"))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to auto-resolve user ID via /api/users/me", e)
                }
            }

            if (uid <= 0L) {
                Log.w(TAG, "fetchCourseStudentRollcalls aborted: user ID is missing")
                return@withContext Result.failure(Exception("无法获取当前用户信息，请重新登录一网畅学"))
            }

            val url = "$BASE_URL/api/course/$courseId/student/$uid/rollcalls"
            val resp = if (!activeSession.isNullOrBlank()) {
                val (r, _) = executeCustomSessionGetWithRefresh(url, account, activeSession)
                r
            } else {
                executeRequest(Request.Builder().url(url).build(), account)
            }
            val (respCode, respSuccessful, body) = resp.use { Triple(it.code, it.isSuccessful, it.body?.string() ?: "") }

            if (!respSuccessful) {
                Log.w(TAG, "fetchCourseStudentRollcalls HTTP $respCode for course $courseId: ${body.take(200)}")
                return@withContext Result.failure(if (respCode == 401) AppAuthExpiredException()
                    else AppNetworkException(respCode, "获取签到历史失败 ($respCode)", url = url))
            }

            val list = mutableListOf<TronClassStudentRollcall>()
            val trimmed = body.trim()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    list.add(parseStudentRollcallJson(obj))
                }
            } else if (trimmed.startsWith("{")) {
                val json = JSONObject(trimmed)
                val arr = json.optJSONArray("rollcalls") ?: json.optJSONArray("data")
                    ?: throw org.json.JSONException("Missing rollcall history array")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        list.add(parseStudentRollcallJson(obj))
                    }
                }
            } else throw org.json.JSONException("Invalid rollcall history response")

            // 按时间从新到旧倒序排序
            list.sortByDescending { it.rollcallTime ?: it.createdAt ?: "" }

            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "fetchCourseStudentRollcalls failed for course $courseId", e)
            Result.failure(e)
        }
    }

    private fun parseStudentRollcallJson(obj: JSONObject): TronClassStudentRollcall {
        val activityKeys = listOf("rollcall_id", "rollcallId").filter { obj.has(it) && !obj.isNull(it) }
            .ifEmpty { listOf("id") }
        val activityIds = activityKeys.map {
            obj.optString(it).toLongOrNull()?.takeIf { value -> value > 0L }
                ?: throw org.json.JSONException("Invalid history activity ID")
        }.distinct()
        if (activityIds.size != 1) throw org.json.JSONException("Conflicting history activity IDs")
        val rollcallId = activityIds.single()
        val id = obj.optLong("id", rollcallId)
        val title = obj.optString("title").takeIf { it.isNotBlank() }
        val rollcallTime = obj.optString("rollcall_time", obj.optString("rollcallTime", obj.optString("created_at", ""))).takeIf { it.isNotBlank() }
        val createdAt = obj.optString("created_at").takeIf { it.isNotBlank() }
        val type = obj.optString("type").takeIf { it.isNotBlank() }
        val isRadar = obj.optBoolean("is_radar", false)
        val isNumber = obj.optBoolean("is_number", false)
        fun optClean(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
            if (obj.has(key) && !obj.isNull(key)) {
                obj.optString(key).trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            } else {
                null
            }
        }
        val studentStatus = optClean("student_status", "student_rollcall_status", "statusType")
        val status = optClean("status")
        val rollcallStatus = optClean("rollcall_status", "rollcallStatus")

        return TronClassStudentRollcall(
            rollcallId = rollcallId,
            id = id,
            title = title,
            rollcallTime = rollcallTime,
            createdAt = createdAt,
            type = type,
            isRadar = isRadar,
            isNumber = isNumber,
            studentStatus = studentStatus,
            status = status,
            rollcallStatus = rollcallStatus
        )
    }

}

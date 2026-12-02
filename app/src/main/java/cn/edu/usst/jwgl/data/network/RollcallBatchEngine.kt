package cn.edu.usst.jwgl.data.network

import android.content.Context
import android.util.Log
import cn.edu.usst.jwgl.data.local.AccountVault
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.model.AccountProfile
import cn.edu.usst.jwgl.data.model.MultiAccountRollcallResult
import cn.edu.usst.jwgl.data.model.NumberCodeLookupResult
import cn.edu.usst.jwgl.data.model.RollcallSubmitResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.util.CoordinateUtils
import cn.edu.usst.jwgl.util.DeveloperModeManager
import cn.edu.usst.jwgl.util.TrilaterationSolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

internal class RollcallBatchEngine(
    context: Context,
    private val tronClassClient: TronClassClient = TronClassClient(context.applicationContext)
) {

    companion object {
        private const val TAG = "RollcallBatchEngine"
    }

    private val appContext = context.applicationContext
    private val tcPrefs = TronClassPreferences.getInstance(appContext)
    private val submissionStore = RollcallSubmissionStore(appContext)

    data class RadarCandidatePoint(
        val latitude: Double,
        val longitude: Double,
        val accuracy: Double? = 15.0,
        val label: String
    )

    sealed class RadarProbeResult {
        data class InRange(val submitResult: RollcallSubmitResult) : RadarProbeResult()
        data class Distance(val distanceMeters: Double) : RadarProbeResult()
        data class Error(val message: String) : RadarProbeResult()
    }

    fun getTargetAccountsOrdered(): List<AccountProfile> {
        val vault = AccountVault.getInstance(appContext)
        val currId = AuthPreferences.currentStudentId(appContext)
        val ordered = MultiAccountRollcallResult.orderAccountsPrimaryFirst(vault.getAccounts(), currId)
        if (!DeveloperModeManager.isDeveloperMode(appContext) || !tcPrefs.isRollcallMultiAccountSignEnabled()) {
            return ordered.filter { it.studentId == currId }.ifEmpty { ordered.take(1) }
        }
        return ordered
    }

    suspend fun lookupNumberRollcallCode(rollcall: TronClassRollcall): NumberCodeLookupResult =
        withContext(Dispatchers.IO) {
            val account = AuthPreferences.currentStudentId(appContext)
            val rollcallId = rollcall.getEffectiveId()
            if (account.isBlank() || rollcallId <= 0L || rollcall.getNormalizedType() != "number") {
                return@withContext NumberCodeLookupResult.Unavailable(true, "请先选择明确的数字签到活动和课程")
            }

            val immediate = RollcallNumberCodeLookup.coerceNumberCodeString(rollcall.numberCode)
            if (immediate != null) {
                return@withContext NumberCodeLookupResult.Found(immediate, rollcallId, rollcall.courseId)
            }

            try {
                val ongoing = tronClassClient.fetchOngoingRollcalls(account).getOrDefault(emptyList())
                val matched = ongoing.firstOrNull {
                    it.getEffectiveId() == rollcallId && it.getNormalizedType() == "number" && !it.isExpired
                }
                if (matched != null) {
                    val codeFromOngoing = RollcallNumberCodeLookup.coerceNumberCodeString(matched.numberCode)
                    if (codeFromOngoing != null) {
                        return@withContext NumberCodeLookupResult.Found(codeFromOngoing, rollcallId, matched.courseId)
                    }
                }

                var targetForLookup = if (rollcall.courseId > 0L) rollcall else (matched ?: rollcall)
                if (targetForLookup.courseId <= 0L) {
                    val liteResp = tronClassClient.executeRawAuthenticatedGet(
                        url = "${TronClassClient.BASE_URL}/api/rollcall/$rollcallId/lite",
                        expectedAccount = account
                    ).getOrNull()
                    if (liteResp != null && liteResp.first in 200..299) {
                        val liteJson = runCatching { JSONObject(liteResp.second) }.getOrNull()
                        val discoveredCourseId = liteJson?.optLong("course_id", 0L)?.takeIf { it > 0L }
                            ?: liteJson?.optLong("courseId", 0L)?.takeIf { it > 0L }
                            ?: 0L
                        if (discoveredCourseId > 0L) {
                            targetForLookup = targetForLookup.copy(courseId = discoveredCourseId)
                        }
                    }
                }

                if (targetForLookup.courseId <= 0L) {
                    return@withContext NumberCodeLookupResult.Unavailable(false, "缺少明确的课程信息")
                }

                val primaryResp = tronClassClient.executeRawAuthenticatedGet(
                    url = "${TronClassClient.BASE_URL}/api/rollcall/$rollcallId/student_rollcalls",
                    expectedAccount = account
                ).getOrNull()
                val primaryResult = when {
                    primaryResp == null -> NumberCodeLookupResult.Unavailable(false, "无法读取数字码，请检查网络")
                    primaryResp.first == 401 -> NumberCodeLookupResult.Unavailable(false, "登录已失效，请重新授权")
                    primaryResp.first == 403 -> NumberCodeLookupResult.Unavailable(true, "当前账号无权读取本活动数字码")
                    primaryResp.first in 200..299 -> RollcallNumberCodeLookup.parse(primaryResp.second, targetForLookup)
                    else -> NumberCodeLookupResult.Unavailable(false, "获取数字码失败 (${primaryResp.first})")
                }
                if (primaryResult is NumberCodeLookupResult.Found) {
                    return@withContext primaryResult
                }

                val fallbackResp = tronClassClient.executeRawAuthenticatedGet(
                    url = "${TronClassClient.BASE_URL}/api/rollcall/$rollcallId/lite",
                    expectedAccount = account
                ).getOrNull()
                if (fallbackResp != null && fallbackResp.first in 200..299) {
                    val fallbackResult = RollcallNumberCodeLookup.parse(fallbackResp.second, targetForLookup)
                    if (fallbackResult is NumberCodeLookupResult.Found) {
                        return@withContext fallbackResult
                    }
                }

                currentCoroutineContext().ensureActive()
                if (account != AuthPreferences.currentStudentId(appContext)) {
                    throw CancellationException("Account changed during number code lookup")
                }
                primaryResult
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                NumberCodeLookupResult.Unavailable(false, "无法读取数字码，请检查网络")
            }
        }

    suspend fun probeRadarCoordinate(
        rollcallId: Long,
        latitude: Double,
        longitude: Double,
        courseIdHint: Long = 0L
    ): RadarProbeResult = withContext(Dispatchers.IO) {
        val capturedAccount = AuthPreferences.currentStudentId(appContext)
        if (capturedAccount.isBlank() || rollcallId <= 0L) {
            return@withContext RadarProbeResult.Error("账号或活动无效")
        }
        val (sessionId, deviceId) = tronClassClient.ensureSessionForAccountWithDevice(
            studentId = capturedAccount,
            fastPathIfVerified = true
        ).getOrElse {
            return@withContext RadarProbeResult.Error("未登录或会话失效")
        }

        val res = tronClassClient.answerRadarRollcall(
            rollcallId = rollcallId,
            latitude = latitude,
            longitude = longitude,
            accuracy = 60.0,
            customSessionId = sessionId,
            customDeviceId = deviceId,
            customAccountKey = capturedAccount,
            courseIdHint = courseIdHint
        )
        val submitResult = res.getOrNull()
            ?: return@withContext RadarProbeResult.Error(res.exceptionOrNull()?.message ?: "探针网络请求异常")

        if (submitResult.success) {
            return@withContext RadarProbeResult.InRange(submitResult)
        }
        val dist = submitResult.distance
        if (dist != null && dist >= 0.0) {
            return@withContext RadarProbeResult.Distance(dist)
        }
        RadarProbeResult.Error(submitResult.message.ifBlank { "探针未返回距离" })
    }

    suspend fun batchAnswerNumber(
        rollcallId: Long,
        numberCode: String,
        courseIdHint: Long = 0L
    ): List<MultiAccountRollcallResult> = withContext(Dispatchers.IO) {
        val accounts = getTargetAccountsOrdered()
        if (accounts.isEmpty()) {
            val currId = AuthPreferences.currentStudentId(appContext)
            val single = tronClassClient.answerNumberRollcall(rollcallId, numberCode, courseIdHint = courseIdHint)
            val s = single.getOrNull()
            return@withContext listOf(
                MultiAccountRollcallResult(
                    studentId = currId,
                    studentName = "当前用户",
                    success = s?.success == true,
                    message = s?.message ?: (single.exceptionOrNull()?.message ?: "未知结果"),
                    statusName = s?.statusName.orEmpty()
                )
            )
        }

        val results = mutableListOf<MultiAccountRollcallResult>()
        for (acc in accounts) {
            val nameDisplay = acc.studentName.ifBlank { acc.studentId }
            val sessionRes = tronClassClient.ensureSessionForAccountWithDevice(acc.studentId)
            val session = sessionRes.getOrNull()
            if (session == null) {
                val err = sessionRes.exceptionOrNull()?.message ?: "登录失效"
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, "畅课授权失败: $err"))
                continue
            }
            val res = tronClassClient.answerNumberRollcall(
                rollcallId = rollcallId,
                numberCode = numberCode,
                customSessionId = session.first,
                customDeviceId = session.second,
                customAccountKey = acc.studentId,
                courseIdHint = courseIdHint
            )
            val s = res.getOrNull()
            if (s != null) {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, s.success, s.message, s.statusName.orEmpty()))
            } else {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, res.exceptionOrNull()?.message ?: "签到请求失败"))
            }
        }
        results
    }

    suspend fun batchAnswerQr(
        rollcallId: Long,
        qrTokenData: String,
        courseIdHint: Long = 0L
    ): List<MultiAccountRollcallResult> = withContext(Dispatchers.IO) {
        val accounts = getTargetAccountsOrdered()
        if (accounts.isEmpty()) {
            val currId = AuthPreferences.currentStudentId(appContext)
            val single = tronClassClient.answerQRRollcall(rollcallId, qrTokenData, courseIdHint = courseIdHint)
            val s = single.getOrNull()
            return@withContext listOf(
                MultiAccountRollcallResult(
                    studentId = currId,
                    studentName = "当前用户",
                    success = s?.success == true,
                    message = s?.message ?: (single.exceptionOrNull()?.message ?: "未知结果"),
                    statusName = s?.statusName.orEmpty()
                )
            )
        }

        suspend fun submitSingle(studentId: String, studentName: String, fastPath: Boolean): MultiAccountRollcallResult {
            val nameDisplay = studentName.ifBlank { studentId }
            val (sid, devId) = tronClassClient.ensureSessionForAccountWithDevice(studentId, fastPathIfVerified = fastPath)
                .getOrElse { err ->
                    return MultiAccountRollcallResult(studentId, nameDisplay, false, "畅课授权失败: ${err.message ?: "登录失效"}")
                }
            val res = tronClassClient.answerQRRollcall(
                rollcallId = rollcallId,
                qrTokenData = qrTokenData,
                customSessionId = sid,
                customDeviceId = devId,
                customAccountKey = studentId,
                courseIdHint = courseIdHint
            )
            val s = res.getOrNull()
            return if (s != null) {
                MultiAccountRollcallResult(studentId, nameDisplay, s.success, s.message, s.statusName.orEmpty())
            } else {
                MultiAccountRollcallResult(studentId, nameDisplay, false, res.exceptionOrNull()?.message ?: "签到请求失败")
            }
        }

        val primary = submitSingle(accounts.first().studentId, accounts.first().studentName, fastPath = true)
        if (accounts.size == 1) return@withContext listOf(primary)

        val semaphore = Semaphore(3)
        val others = coroutineScope {
            accounts.drop(1).map { acc ->
                async {
                    semaphore.withPermit {
                        submitSingle(acc.studentId, acc.studentName, fastPath = false)
                    }
                }
            }.awaitAll()
        }
        listOf(primary) + others
    }

    suspend fun batchAnswerRadar(
        rollcallId: Long,
        latitude: Double,
        longitude: Double,
        accuracy: Double? = null,
        courseIdHint: Long = 0L
    ): List<MultiAccountRollcallResult> = withContext(Dispatchers.IO) {
        val accounts = getTargetAccountsOrdered()
        if (accounts.isEmpty()) {
            val currId = AuthPreferences.currentStudentId(appContext)
            val single = tronClassClient.answerRadarRollcall(rollcallId, latitude, longitude, accuracy, courseIdHint = courseIdHint)
            val s = single.getOrNull()
            return@withContext listOf(
                MultiAccountRollcallResult(
                    studentId = currId,
                    studentName = "当前用户",
                    success = s?.success == true,
                    message = s?.message ?: "未知结果",
                    statusName = s?.statusName.orEmpty()
                )
            )
        }

        val results = mutableListOf<MultiAccountRollcallResult>()
        for (acc in accounts) {
            val nameDisplay = acc.studentName.ifBlank { acc.studentId }
            val sessionRes = tronClassClient.ensureSessionForAccountWithDevice(acc.studentId)
            val session = sessionRes.getOrNull()
            if (session == null) {
                val err = sessionRes.exceptionOrNull()?.message ?: "登录失效"
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, "畅课授权失败: $err"))
                continue
            }
            val res = tronClassClient.answerRadarRollcall(
                rollcallId = rollcallId,
                latitude = latitude,
                longitude = longitude,
                accuracy = accuracy,
                customSessionId = session.first,
                customDeviceId = session.second,
                customAccountKey = acc.studentId,
                courseIdHint = courseIdHint
            )
            val s = res.getOrNull()
            if (s != null) {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, s.success, s.message, s.statusName.orEmpty()))
            } else {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, res.exceptionOrNull()?.message ?: "签到请求失败"))
            }
        }
        results
    }

    suspend fun batchAnswerSelfRegistration(
        rollcallId: Long,
        courseIdHint: Long = 0L
    ): List<MultiAccountRollcallResult> = withContext(Dispatchers.IO) {
        val accounts = getTargetAccountsOrdered()
        if (accounts.isEmpty()) {
            val currId = AuthPreferences.currentStudentId(appContext)
            val single = tronClassClient.answerSelfRegistrationRollcall(rollcallId, courseIdHint = courseIdHint)
            val s = single.getOrNull()
            return@withContext listOf(
                MultiAccountRollcallResult(
                    studentId = currId,
                    studentName = "当前用户",
                    success = s?.success == true,
                    message = s?.message ?: "未知结果",
                    statusName = s?.statusName.orEmpty()
                )
            )
        }

        val results = mutableListOf<MultiAccountRollcallResult>()
        for (acc in accounts) {
            val nameDisplay = acc.studentName.ifBlank { acc.studentId }
            val sessionRes = tronClassClient.ensureSessionForAccountWithDevice(acc.studentId)
            val session = sessionRes.getOrNull()
            if (session == null) {
                val err = sessionRes.exceptionOrNull()?.message ?: "登录失效"
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, "畅课授权失败: $err"))
                continue
            }
            val res = tronClassClient.answerSelfRegistrationRollcall(
                rollcallId = rollcallId,
                customSessionId = session.first,
                customDeviceId = session.second,
                customAccountKey = acc.studentId,
                courseIdHint = courseIdHint
            )
            val s = res.getOrNull()
            if (s != null) {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, s.success, s.message, s.statusName.orEmpty()))
            } else {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, res.exceptionOrNull()?.message ?: "签到请求失败"))
            }
        }
        results
    }

    suspend fun batchAnswerRadarWithTrilaterationFallback(
        rollcallId: Long,
        primaryCandidates: List<RadarCandidatePoint>,
        classroom: String? = null,
        courseName: String? = null,
        courseIdHint: Long = 0L,
        allowTrilaterationFallback: Boolean = true,
        onProgress: ((String) -> Unit)? = null
    ): List<MultiAccountRollcallResult> = withContext(Dispatchers.IO) {
        val accounts = getTargetAccountsOrdered()
        val currId = AuthPreferences.currentStudentId(appContext)
        val primaryAcc = accounts.find { it.studentId == currId } ?: accounts.firstOrNull()
        val primaryId = primaryAcc?.studentId ?: currId
        val primaryName = primaryAcc?.studentName?.ifBlank { primaryAcc.studentId } ?: "当前用户"

        var primarySession: Pair<String, String>? = null
        if (primaryAcc != null) {
            val sessionRes = tronClassClient.ensureSessionForAccountWithDevice(primaryAcc.studentId)
            val s = sessionRes.getOrNull()
            if (s == null) {
                val err = sessionRes.exceptionOrNull()?.message ?: "登录失效"
                return@withContext listOf(
                    MultiAccountRollcallResult(primaryAcc.studentId, primaryName, false, "畅课授权失败: $err")
                )
            }
            primarySession = s
        }

        val observations = mutableListOf<TrilaterationSolver.AnchorObservation>()
        var sawOutOfScopeDistance = false
        var winningCoord: Triple<Double, Double, Double?>? = null
        var primaryResult: RollcallSubmitResult? = null
        var lastErrorMsg: String? = null

        for (cand in primaryCandidates) {
            onProgress?.invoke("正在尝试【${cand.label}】雷达签到...")
            val res = tronClassClient.answerRadarRollcall(
                rollcallId = rollcallId,
                latitude = cand.latitude,
                longitude = cand.longitude,
                accuracy = cand.accuracy,
                customSessionId = primarySession?.first,
                customDeviceId = primarySession?.second,
                customAccountKey = primaryAcc?.studentId,
                courseIdHint = courseIdHint
            )
            val sRes = res.getOrNull()
            if (sRes?.success == true) {
                winningCoord = Triple(cand.latitude, cand.longitude, cand.accuracy)
                primaryResult = sRes
                break
            }

            lastErrorMsg = sRes?.message ?: res.exceptionOrNull()?.message
            val storeState = if (primaryId.isNotBlank()) submissionStore.state(primaryId, rollcallId) else null
            if (storeState == "unknown" || storeState == "confirmed") {
                primaryResult = sRes
                break
            }

            val dist = sRes?.distance
            if (dist != null && dist >= 0.0) {
                sawOutOfScopeDistance = true
                TrilaterationSolver.tryAddObservation(
                    observations,
                    TrilaterationSolver.AnchorObservation(
                        latitude = cand.latitude,
                        longitude = cand.longitude,
                        distanceMeters = dist,
                        name = cand.label
                    )
                )
            } else {
                break
            }
        }

        val stateBeforeFallback = if (primaryId.isNotBlank()) submissionStore.state(primaryId, rollcallId) else null
        if (winningCoord == null &&
            allowTrilaterationFallback &&
            stateBeforeFallback != "unknown" &&
            stateBeforeFallback != "confirmed" &&
            (sawOutOfScopeDistance || primaryCandidates.isEmpty())
        ) {
            val buildings = CoordinateUtils.USST_BUILDINGS
            val candidateAnchors = TrilaterationSolver.getCandidateAnchors(buildings, classroom, courseName)
            val usedAnchorIds = mutableSetOf<String>()
            var extraProbes = 0

            while (observations.size < 3 && extraProbes < 3) {
                val anchor = TrilaterationSolver.selectNextBestAnchor(
                    observations = observations,
                    candidates = candidateAnchors,
                    excludedIds = usedAnchorIds
                ) ?: break
                usedAnchorIds.add(anchor.id)
                extraProbes++
                onProgress?.invoke("常规位置超出范围，补测第 $extraProbes 个最优锚点【${anchor.name}】(${observations.size + 1}/3)...")

                val res = tronClassClient.answerRadarRollcall(
                    rollcallId = rollcallId,
                    latitude = anchor.latitude,
                    longitude = anchor.longitude,
                    accuracy = 60.0,
                    customSessionId = primarySession?.first,
                    customDeviceId = primarySession?.second,
                    customAccountKey = primaryAcc?.studentId,
                    courseIdHint = courseIdHint
                )
                val sRes = res.getOrNull()
                if (sRes?.success == true) {
                    winningCoord = Triple(anchor.latitude, anchor.longitude, 60.0)
                    primaryResult = sRes
                    break
                }

                lastErrorMsg = sRes?.message ?: res.exceptionOrNull()?.message
                val storeState = if (primaryId.isNotBlank()) submissionStore.state(primaryId, rollcallId) else null
                if (storeState == "unknown" || storeState == "confirmed") {
                    primaryResult = sRes
                    break
                }

                val dist = sRes?.distance
                if (dist != null && dist >= 0.0) {
                    TrilaterationSolver.tryAddObservation(
                        observations,
                        TrilaterationSolver.AnchorObservation(
                            latitude = anchor.latitude,
                            longitude = anchor.longitude,
                            distanceMeters = dist,
                            name = anchor.name
                        )
                    )
                } else {
                    break
                }
            }

            val stateAfterProbes = if (primaryId.isNotBlank()) submissionStore.state(primaryId, rollcallId) else null
            if (winningCoord == null &&
                observations.size >= 3 &&
                stateAfterProbes != "unknown" &&
                stateAfterProbes != "confirmed"
            ) {
                val solved = TrilaterationSolver.solve(observations)
                if (TrilaterationSolver.isAcceptableSolution(solved, observations)) {
                    val target = solved!!
                    Log.i(TAG, "Trilateration fallback solved (obs=${observations.size}, extraProbes=$extraProbes, rmse=${target.residualRmse}m)")
                    onProgress?.invoke(String.format(Locale.CHINA, "三点反解收敛 (误差 ±%.1fm)，正在提交签到...", target.residualRmse))
                    val finalRes = tronClassClient.answerRadarRollcall(
                        rollcallId = rollcallId,
                        latitude = target.latitude,
                        longitude = target.longitude,
                        accuracy = 5.0,
                        customSessionId = primarySession?.first,
                        customDeviceId = primarySession?.second,
                        customAccountKey = primaryAcc?.studentId,
                        courseIdHint = courseIdHint
                    )
                    val sRes = finalRes.getOrNull()
                    if (sRes?.success == true) {
                        winningCoord = Triple(target.latitude, target.longitude, 5.0)
                        primaryResult = sRes
                    } else {
                        primaryResult = sRes
                        lastErrorMsg = sRes?.message ?: finalRes.exceptionOrNull()?.message
                    }
                } else {
                    if (lastErrorMsg.isNullOrBlank()) {
                        lastErrorMsg = "三点定位反解残差过大，已放弃自动提交"
                    }
                }
            }
        }

        val primaryOutcome = MultiAccountRollcallResult(
            studentId = primaryId,
            studentName = primaryName,
            success = winningCoord != null,
            message = primaryResult?.message ?: lastErrorMsg ?: "签到未成功",
            statusName = primaryResult?.statusName.orEmpty()
        )

        if (accounts.isEmpty() || winningCoord == null) {
            return@withContext listOf(primaryOutcome)
        }

        val (winLat, winLng, winAcc) = winningCoord
        val results = mutableListOf(primaryOutcome)
        for (acc in accounts) {
            if (acc.studentId == primaryId) continue
            val nameDisplay = acc.studentName.ifBlank { acc.studentId }
            val sessionRes = tronClassClient.ensureSessionForAccountWithDevice(acc.studentId)
            val session = sessionRes.getOrNull()
            if (session == null) {
                val err = sessionRes.exceptionOrNull()?.message ?: "登录失效"
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, "畅课授权失败: $err"))
                continue
            }
            val res = tronClassClient.answerRadarRollcall(
                rollcallId = rollcallId,
                latitude = winLat,
                longitude = winLng,
                accuracy = winAcc,
                customSessionId = session.first,
                customDeviceId = session.second,
                customAccountKey = acc.studentId,
                courseIdHint = courseIdHint
            )
            val s = res.getOrNull()
            if (s != null) {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, s.success, s.message, s.statusName.orEmpty()))
            } else {
                results.add(MultiAccountRollcallResult(acc.studentId, nameDisplay, false, res.exceptionOrNull()?.message ?: "签到请求失败"))
            }
        }
        results
    }
}

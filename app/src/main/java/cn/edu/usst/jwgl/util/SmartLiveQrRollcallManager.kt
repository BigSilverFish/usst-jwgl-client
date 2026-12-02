package cn.edu.usst.jwgl.util

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.model.LiveDeviceViewDto
import cn.edu.usst.jwgl.data.model.MultiAccountRollcallResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.network.ChaoXingClient
import cn.edu.usst.jwgl.data.network.ChaoXingQrPayload
import cn.edu.usst.jwgl.data.network.LiveUsstClient
import cn.edu.usst.jwgl.data.network.RollcallBatchEngine
import cn.edu.usst.jwgl.data.network.TronClassClient
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal class SmartLiveQrRollcallManager(
    context: Context,
    private val tronClassClient: TronClassClient = TronClassClient(context.applicationContext),
    private val chaoXingClient: ChaoXingClient = ChaoXingClient(context.applicationContext),
    private val liveClient: LiveUsstClient = LiveUsstClient(context.applicationContext),
    private val batchEngine: RollcallBatchEngine = RollcallBatchEngine(context.applicationContext, tronClassClient)
) {

    companion object {
        private const val TAG = "SmartLiveQrRollcall"
    }

    private val appContext = context.applicationContext
    private val submissionStore = RollcallSubmissionStore(appContext)

    private val barcodeScanner: BarcodeScanner? by lazy {
        runCatching {
            val options = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE, Barcode.FORMAT_DATA_MATRIX)
                .build()
            BarcodeScanning.getClient(options)
        }.getOrNull()
    }

    data class FrameObservation(
        val frameIndex: Int,
        val viewName: String,
        val bitmap: Bitmap?,
        val detectedQr: String?,
        val message: String
    )

    suspend fun tryAutoSignFromLive(
        rollcall: TronClassRollcall,
        courseName: String,
        classroom: String? = null,
        notifyOnFailure: Boolean = true,
        shouldShowPopup: () -> Boolean = { true }
    ): Boolean {
        var signSuccess = false
        monitorAndAutoSign(
            rollcall = rollcall,
            courseName = courseName,
            classroom = classroom,
            maxDurationSeconds = 25,
            intervalMs = 2500L,
            notifyOnFailure = notifyOnFailure,
            shouldShowPopup = shouldShowPopup,
            onFrameCaptured = { _ -> },
            onCompleted = { success, _ -> signSuccess = success }
        )
        return signSuccess
    }

    suspend fun monitorAndAutoSign(
        rollcall: TronClassRollcall,
        courseName: String,
        classroom: String? = null,
        chaoXingCourseId: String? = null,
        chaoXingClassId: String? = null,
        maxDurationSeconds: Int = 120,
        intervalMs: Long = 2500L,
        designatedLiveCourseId: Long? = null,
        testOnlyNoSubmit: Boolean = false,
        notifyOnFailure: Boolean = true,
        shouldShowPopup: () -> Boolean = { true },
        preferredViewNumProvider: (() -> Int?)? = null,
        onViewsDiscovered: ((List<LiveDeviceViewDto>) -> Unit)? = null,
        onFrameCaptured: (FrameObservation) -> Unit,
        onBatchResults: ((List<MultiAccountRollcallResult>) -> Unit)? = null,
        onCompleted: (Boolean, String) -> Unit
    ) = withContext(Dispatchers.IO) {
        try {
            val rollcallId = rollcall.getEffectiveId()
            val liveCourseId = if (designatedLiveCourseId != null && designatedLiveCourseId > 0L) {
                designatedLiveCourseId
            } else {
                val searchRes = liveClient.searchLiveCourse(courseName, classroom)
                if (searchRes.isFailure) {
                    val msg = searchRes.exceptionOrNull()?.message ?: "检索直播课程失败"
                    withContext(Dispatchers.Main) { onCompleted(false, msg) }
                    return@withContext
                }
                val record = searchRes.getOrNull()
                if (record == null) {
                    val msg = "未检索到【$courseName】对应教室的在线录播"
                    withContext(Dispatchers.Main) { onCompleted(false, msg) }
                    return@withContext
                }
                record.id
            }

            val viewsRes = liveClient.fetchLiveVideoInfos(liveCourseId)
            if (viewsRes.isFailure) {
                val msg = viewsRes.exceptionOrNull()?.message ?: "获取录播机位失败"
                withContext(Dispatchers.Main) { onCompleted(false, msg) }
                return@withContext
            }
            val views = viewsRes.getOrDefault(emptyList())
            val playableViews = views.filter { !it.getFullPlayUrl().isNullOrBlank() }
            if (playableViews.isEmpty()) {
                withContext(Dispatchers.Main) { onCompleted(false, "录播间暂无可用机位推流") }
                return@withContext
            }

            if (onViewsDiscovered != null) {
                withContext(Dispatchers.Main) { onViewsDiscovered(playableViews) }
            }

            val candidates = liveClient.selectOptimalCandidateViews(playableViews).ifEmpty { playableViews }
            val startTime = System.currentTimeMillis()
            var frameCounter = 0
            var candidateIndex = 0
            val triedQrTokens = mutableSetOf<String>()
            var lastBatchResults: List<MultiAccountRollcallResult> = emptyList()

            while (isActive && (System.currentTimeMillis() - startTime) < maxDurationSeconds * 1000L) {
                frameCounter++
                val preferredViewNum = preferredViewNumProvider?.invoke()
                val targetView = if (preferredViewNum != null) {
                    playableViews.firstOrNull { it.deviViewNum == preferredViewNum }
                        ?: candidates[candidateIndex % candidates.size]
                } else if (candidates.size == 1) {
                    candidates[0]
                } else {
                    candidates[candidateIndex % candidates.size]
                }
                candidateIndex++

                val viewUrl = targetView.getFullPlayUrl()
                if (viewUrl.isNullOrBlank()) {
                    delay(intervalMs)
                    continue
                }

                val attempt = try {
                    FlvKeyframeExtractor.extractFirstKeyframeWithDiagnostics(viewUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    FlvKeyframeExtractor.ExtractionAttempt(
                        errorReason = "抽帧异常: ${t.javaClass.simpleName}: ${t.message ?: "未知错误"}"
                    )
                }
                val decodedFrame = attempt.frame

                if (decodedFrame != null) {
                    val scanRes = scanQrFromBitmap(decodedFrame.bitmap)
                    val qr = scanRes.getOrNull()
                    val scannerErr = scanRes.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" }
                    val observationMsg = when {
                        !qr.isNullOrBlank() && testOnlyNoSubmit -> describeDetectedQrForTest(qr)
                        !qr.isNullOrBlank() -> "成功捕获到二维码"
                        scannerErr != null -> "已获取 ${decodedFrame.width}x${decodedFrame.height} 画面帧（识码器不可用: $scannerErr）"
                        else -> "已获取 ${decodedFrame.width}x${decodedFrame.height} 画面帧，未检测到二维码"
                    }

                    withContext(Dispatchers.Main) {
                        onFrameCaptured(
                            FrameObservation(
                                frameIndex = frameCounter,
                                viewName = targetView.viewName,
                                bitmap = decodedFrame.bitmap,
                                detectedQr = qr,
                                message = observationMsg
                            )
                        )
                    }

                    if (!qr.isNullOrBlank()) {
                        if (testOnlyNoSubmit) {
                            delay(intervalMs)
                            continue
                        }

                        if (!chaoXingCourseId.isNullOrBlank() && !chaoXingClassId.isNullOrBlank()) {
                            if (ChaoXingQrPayload.isChaoXingQrUrl(qr)) {
                                val cxParsed = ChaoXingQrPayload.parse(qr).getOrNull()
                                if (cxParsed != null) {
                                    val res = chaoXingClient.submitSign(
                                        courseId = chaoXingCourseId,
                                        classId = chaoXingClassId,
                                        activeId = if (rollcallId > 0L) rollcallId else cxParsed.activeId,
                                        signType = "二维码签到",
                                        enc = cxParsed.enc,
                                        signCode = cxParsed.code,
                                        allowRejectedRetry = true
                                    )
                                    val submit = res.getOrNull()
                                    val ok = submit?.isSuccess == true
                                    val msg = submit?.message ?: res.exceptionOrNull()?.message ?: "学习通扫码签到未成功"
                                    withContext(Dispatchers.Main) { onCompleted(ok, msg) }
                                    return@withContext
                                }
                            }
                        }

                        val parsed = tronClassClient.parseRollcallQr(qr)
                        if (parsed != null) {
                            if (rollcallId > 0L && parsed.rollcallId != rollcallId) {
                                withContext(Dispatchers.Main) {
                                    onFrameCaptured(
                                        FrameObservation(
                                            frameIndex = frameCounter,
                                            viewName = targetView.viewName,
                                            bitmap = decodedFrame.bitmap,
                                            detectedQr = null,
                                            message = "检测到其他点名二维码 (ID:${parsed.rollcallId})，继续等待目标活动 (ID:$rollcallId)..."
                                        )
                                    )
                                }
                                delay(intervalMs)
                                continue
                            }

                            val tokenKey = "${parsed.rollcallId}|${parsed.qrData}"
                            if (!triedQrTokens.add(tokenKey)) {
                                delay(intervalMs)
                                continue
                            }

                            val currentStudentId = AuthPreferences.currentStudentId(appContext)
                            val results = batchEngine.batchAnswerQr(
                                rollcallId = parsed.rollcallId,
                                qrTokenData = parsed.qrData,
                                courseIdHint = rollcall.courseId
                            )
                            lastBatchResults = results
                            val primaryResult = MultiAccountRollcallResult.findPrimaryResult(results, currentStudentId)
                            val primarySuccess = primaryResult?.success == true
                            val successCount = results.count { it.success }
                            val primaryMsg = primaryResult?.message?.takeIf { it.isNotBlank() }
                                ?: results.firstOrNull()?.message
                                ?: if (primarySuccess) "签到成功" else "签到未成功"
                            val summaryMsg = if (results.size > 1) {
                                if (primarySuccess) {
                                    "本人已签 ($successCount/${results.size} 个账号成功)"
                                } else {
                                    "本人未签上 ($successCount/${results.size} 个账号成功)：$primaryMsg"
                                }
                            } else {
                                primaryMsg
                            }

                            val storeState = if (currentStudentId.isNotBlank()) {
                                submissionStore.state(currentStudentId, parsed.rollcallId)
                            } else null
                            val isExpiredQrFailure = !primarySuccess &&
                                storeState == "rejected" &&
                                (primaryMsg.contains("过期") || primaryMsg.contains("失效") ||
                                    primaryMsg.contains("expired", ignoreCase = true) ||
                                    primaryMsg.contains("invalid", ignoreCase = true)) &&
                                !primaryMsg.contains("结束") &&
                                !primaryMsg.contains("关闭") &&
                                !primaryMsg.contains("授权失败")

                            if (!primarySuccess && isExpiredQrFailure &&
                                (System.currentTimeMillis() - startTime) < maxDurationSeconds * 1000L
                            ) {
                                Log.i(TAG, "QR rejected as expired, continuing frame chase: $primaryMsg")
                                withContext(Dispatchers.Main) {
                                    onBatchResults?.invoke(results)
                                    onFrameCaptured(
                                        FrameObservation(
                                            frameIndex = frameCounter,
                                            viewName = targetView.viewName,
                                            bitmap = decodedFrame.bitmap,
                                            detectedQr = null,
                                            message = "二维码已刷新/过期，正在自动追帧捕获最新二维码..."
                                        )
                                    )
                                }
                                delay(intervalMs)
                                continue
                            }

                            if (primarySuccess || notifyOnFailure) {
                                RollcallNotificationHelper.notifyLiveQrResult(
                                    context = appContext,
                                    rollcallId = rollcallId,
                                    courseName = courseName,
                                    success = primarySuccess,
                                    viewName = targetView.viewName,
                                    message = summaryMsg,
                                    shouldShowPopup = shouldShowPopup
                                )
                            }

                            withContext(Dispatchers.Main) {
                                onBatchResults?.invoke(results)
                                onCompleted(primarySuccess, summaryMsg)
                            }
                            return@withContext
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onFrameCaptured(
                            FrameObservation(
                                frameIndex = frameCounter,
                                viewName = targetView.viewName,
                                bitmap = null,
                                detectedQr = null,
                                message = attempt.errorReason ?: "第 $frameCounter 帧解码等待中..."
                            )
                        )
                    }
                }

                delay(intervalMs)
            }

            withContext(Dispatchers.Main) {
                if (lastBatchResults.isNotEmpty()) {
                    onBatchResults?.invoke(lastBatchResults)
                }
                onCompleted(false, "已持续追帧 ${maxDurationSeconds}s，未在大屏上发现有效二维码")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "monitorAndAutoSign failed unexpectedly", t)
            withContext(Dispatchers.Main) {
                onCompleted(false, "抓帧流程异常: ${t.javaClass.simpleName}: ${t.message ?: "未知错误"}")
            }
        }
    }

    suspend fun scanQrFromBitmap(bitmap: Bitmap): Result<String?> =
        suspendCancellableCoroutine { continuation ->
            val scanner = barcodeScanner
            if (scanner == null) {
                if (continuation.isActive) {
                    continuation.resume(Result.failure(IllegalStateException("ML Kit 识码器初始化失败")))
                }
                return@suspendCancellableCoroutine
            }
            try {
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                scanner.process(inputImage)
                    .addOnSuccessListener { barcodes ->
                        val raw = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                        if (continuation.isActive) {
                            continuation.resume(Result.success(raw))
                        }
                    }
                    .addOnFailureListener { e ->
                        if (continuation.isActive) {
                            continuation.resume(Result.failure(e))
                        }
                    }
            } catch (t: Throwable) {
                if (continuation.isActive) {
                    continuation.resume(Result.failure(t))
                }
            }
        }

    private fun describeDetectedQrForTest(rawQr: String): String {
        if (ChaoXingQrPayload.isChaoXingQrUrl(rawQr)) {
            val cx = ChaoXingQrPayload.parse(rawQr).getOrNull()
            if (cx != null) {
                return "识别到学习通签到码 (activeId=${cx.activeId})，测试模式不提交"
            }
        }
        val tc = tronClassClient.parseRollcallQr(rawQr)
        if (tc != null) {
            return "识别到畅课签到码 (rollcallId=${tc.rollcallId})，测试模式不提交"
        }
        return "识别到二维码内容: ${rawQr.take(80)}"
    }
}

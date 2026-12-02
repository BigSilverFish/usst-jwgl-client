package cn.edu.usst.jwgl.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.TextView
import android.widget.Toast
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.model.MultiAccountRollcallResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.network.RollcallBatchEngine
import cn.edu.usst.jwgl.data.network.RollcallPollingSource
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.ui.tronclass.TronClassFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

interface LiveWebBannerHost {
    fun showBanner(title: String, scanning: Boolean, showDialpadIcon: Boolean)
    fun hideBanner()
    fun postDelayedHideBanner(delayMs: Long)
}

internal class LiveRollcallWebController(
    private val activity: Activity,
    private val webView: WebView,
    private val bannerHost: LiveWebBannerHost,
    private val isNumberFabMode: Boolean,
    private val scope: CoroutineScope,
    private val onSetupNumberRollcallFab: (Long, String?) -> Unit,
    private val tronClassClient: TronClassClient = TronClassClient(activity.applicationContext),
    private val batchEngine: RollcallBatchEngine = RollcallBatchEngine(activity.applicationContext, tronClassClient)
) {
    companion object {
        private const val TAG = "LiveRollcallWebCtrl"
    }

    private val appContext = activity.applicationContext
    var isScreenAutoSignInEnabled = true
    private var isPptScanningActive = false
    private var pptScanJob: Job? = null
    private var pollingJob: Job? = null
    private var lastHandledRollcallId: Long = -1L
    private var activeRollcallForCapture: TronClassRollcall? = null

    @Volatile
    private var isSubmittingQr = false

    private val barcodeScanner: BarcodeScanner? by lazy {
        runCatching {
            val options = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE, Barcode.FORMAT_DATA_MATRIX)
                .build()
            BarcodeScanning.getClient(options)
        }.getOrNull()
    }

    inner class LiveQrTestBridge {
        @JavascriptInterface
        fun onTestResult(jsonResult: String) {
            activity.runOnUiThread {
                processTestResult(jsonResult)
            }
        }

        @JavascriptInterface
        fun onPptFrameCaptured(jsonResult: String) {
            activity.runOnUiThread {
                handlePptFrame(jsonResult)
            }
        }
    }

    fun createJsBridge(): LiveQrTestBridge = LiveQrTestBridge()

    fun startLiveRollcallWatcher() {
        stopLiveRollcallWatcher()
        if (!isScreenAutoSignInEnabled) return

        val studentId = AuthPreferences.currentStudentId(appContext)
        if (studentId.isBlank()) return

        pollingJob = scope.launch(Dispatchers.IO) {
            RollcallPollingSource.getInstance(appContext)
                .observe(
                    intervalMillis = 12_000L,
                    enabled = { isScreenAutoSignInEnabled }
                )
                .collect { result ->
                    result.onSuccess { rollcalls ->
                        val active = rollcalls.firstOrNull { it.getEffectiveId() != lastHandledRollcallId }
                        if (active != null) {
                            activity.runOnUiThread {
                                onRollcallTriggered(active)
                            }
                        }
                    }
                }
        }
    }

    fun stopLiveRollcallWatcher() {
        pollingJob?.cancel()
        pollingJob = null
        stopPptScanningLoop()
    }

    private fun onRollcallTriggered(rollcall: TronClassRollcall) {
        val rollcallId = rollcall.getEffectiveId()
        val normType = rollcall.getNormalizedType()
        val courseTitle = rollcall.courseName?.takeIf { it.isNotBlank() } ?: "当前课堂"

        if (normType == "number" || isNumberFabMode) {
            onSetupNumberRollcallFab(rollcallId, rollcall.courseName)
            bannerHost.showBanner(
                title = "请关注大屏展示的 4 位数字口令，点击右下角按钮直接输入",
                scanning = false,
                showDialpadIcon = true
            )
            return
        }

        if (normType != "qr_code") return
        if (isPptScanningActive && activeRollcallForCapture?.getEffectiveId() == rollcallId) return

        activeRollcallForCapture = rollcall
        bannerHost.showBanner(
            title = "检测到【$courseTitle】开启二维码签到，正在从大屏采集卡识别二维码...",
            scanning = true,
            showDialpadIcon = false
        )
        startPptScanningLoop(rollcall)
    }

    private fun startPptScanningLoop(rollcall: TronClassRollcall?) {
        pptScanJob?.cancel()
        isPptScanningActive = true
        activeRollcallForCapture = rollcall

        pptScanJob = scope.launch {
            var attempts = 0
            val maxAttempts = 75
            while (isActive && isPptScanningActive && attempts < maxAttempts) {
                attempts++
                injectPptFrameCaptureJs(isManual = false)
                delay(1200L)
            }
            if (isPptScanningActive) {
                isPptScanningActive = false
                bannerHost.hideBanner()
                Toast.makeText(appContext, "未能从大屏画面中识别到有效二维码，已恢复静默监控", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun stopPptScanningLoop() {
        isPptScanningActive = false
        pptScanJob?.cancel()
        pptScanJob = null
    }

    fun capturePptFrameNow() {
        bannerHost.showBanner(
            title = "正在从大屏采集卡捕获二维码...",
            scanning = true,
            showDialpadIcon = false
        )
        injectPptFrameCaptureJs(isManual = true)
    }

    private fun handlePptFrame(jsonResult: String) {
        scope.launch {
            try {
                val json = JSONObject(jsonResult)
                val isManual = json.optBoolean("isManual", false)
                val status = json.optString("status", "unknown")
                val message = json.optString("message", "")
                val framesArray = json.optJSONArray("frames")

                if (status != "success" || framesArray == null || framesArray.length() == 0) {
                    if (isManual) {
                        bannerHost.hideBanner()
                        Toast.makeText(appContext, "大屏抓帧未能就绪: $message", Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                var qrFound = false
                val totalFrames = framesArray.length()

                for (i in 0 until totalFrames) {
                    val fObj = framesArray.getJSONObject(i)
                    val base64 = fObj.optString("base64", "")
                    if (base64.isBlank()) continue

                    val bitmap = withContext(Dispatchers.Default) {
                        runCatching {
                            val bytes = Base64.decode(base64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                    } ?: continue

                    val rawQr = scanQrFromBitmap(bitmap).getOrNull()
                    if (!rawQr.isNullOrBlank()) {
                        qrFound = true
                        processScannedQrCode(rawQr)
                        break
                    }
                }

                if (!qrFound && isManual) {
                    bannerHost.hideBanner()
                    Toast.makeText(
                        appContext,
                        "已成功捕获 $totalFrames 个画面帧，但当前画面未出现签到二维码（请确认画面中有签到码）",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling PPT frame JSON", e)
            }
        }
    }

    private fun processScannedQrCode(rawQr: String) {
        val parsed = tronClassClient.parseRollcallQr(rawQr)
        val rollcallId = parsed?.rollcallId ?: activeRollcallForCapture?.getEffectiveId()

        if (rollcallId == null || parsed == null) {
            Log.w(TAG, "Unrecognized QR format from live screen: $rawQr")
            return
        }

        if (rollcallId == lastHandledRollcallId || isSubmittingQr) {
            stopPptScanningLoop()
            bannerHost.hideBanner()
            return
        }

        stopPptScanningLoop()
        isSubmittingQr = true
        vibratePhone()

        bannerHost.showBanner(
            title = "已捕获大屏二维码，正在自动提交签到...",
            scanning = true,
            showDialpadIcon = false
        )

        val courseIdHint = activeRollcallForCapture?.courseId ?: 0L
        scope.launch(Dispatchers.IO) {
            try {
                val results = batchEngine.batchAnswerQr(
                    rollcallId = rollcallId,
                    qrTokenData = parsed.qrData,
                    courseIdHint = courseIdHint
                )
                val currentStudentId = AuthPreferences.currentStudentId(appContext)
                val primaryRes = MultiAccountRollcallResult.findPrimaryResult(results, currentStudentId)
                val primarySuccess = primaryRes?.success == true
                val successCount = results.count { it.success }
                val primaryMsg = primaryRes?.message?.takeIf { it.isNotBlank() }
                    ?: results.firstOrNull()?.message.orEmpty()

                withContext(Dispatchers.Main) {
                    if (primarySuccess) {
                        lastHandledRollcallId = rollcallId
                        TronClassFragment.onRollcallCompleted(rollcallId)
                        bannerHost.showBanner(
                            title = if (results.size > 1) {
                                "签到成功！($successCount/${results.size} 个账号成功)"
                            } else {
                                "签到成功！已通过大屏采集卡完成签到"
                            },
                            scanning = false,
                            showDialpadIcon = true
                        )
                        if (results.size > 1 && results.any { !it.success }) {
                            showLiveBatchResultDialog(results, primarySuccess = true)
                        }
                        bannerHost.postDelayedHideBanner(5000L)
                    } else {
                        val errDetail = if (primaryMsg.isNotBlank()) "：$primaryMsg" else ""
                        val batchSuffix = if (results.size > 1) " ($successCount/${results.size} 个账号成功)" else ""
                        bannerHost.showBanner(
                            title = "本人签到未通过$errDetail$batchSuffix",
                            scanning = false,
                            showDialpadIcon = false
                        )
                        if (results.size > 1) {
                            showLiveBatchResultDialog(results, primarySuccess = false)
                        }
                        bannerHost.postDelayedHideBanner(4000L)
                    }
                }
            } finally {
                isSubmittingQr = false
            }
        }
    }

    private fun showLiveBatchResultDialog(
        results: List<MultiAccountRollcallResult>,
        primarySuccess: Boolean
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val successCount = results.count { it.success }
        val title = if (primarySuccess) {
            "📋 本人已签，部分账号未成功 ($successCount/${results.size})"
        } else {
            "📋 大屏扫码签到未通过 ($successCount/${results.size} 成功)"
        }
        val sb = StringBuilder()
        for (r in results) {
            val icon = if (r.success) "🟢" else "🔴"
            val status = if (r.statusName.isNotBlank()) " [${r.statusName}]" else ""
            sb.append("$icon ${r.studentName} (${r.studentId})$status\n")
            sb.append("   ${r.message.trim()}\n\n")
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(sb.toString().trimEnd())
            .setPositiveButton("完成", null)
            .show()
    }

    private suspend fun scanQrFromBitmap(bitmap: Bitmap): Result<String?> =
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

    private fun vibratePhone() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = activity.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(200)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun injectPptFrameCaptureJs(isManual: Boolean) {
        val js = """
            (function() {
                var payload = { isManual: $isManual, status: 'unknown', message: '', frames: [] };
                try {
                    var videos = Array.from(document.querySelectorAll('video'));
                    var iframes = document.querySelectorAll('iframe');
                    for (var f = 0; f < iframes.length; f++) {
                        try {
                            var fVideos = iframes[f].contentDocument.querySelectorAll('video');
                            for (var fv = 0; fv < fVideos.length; fv++) { videos.push(fVideos[fv]); }
                        } catch(e) {}
                    }
                    if (videos.length === 0) {
                        payload.status = 'no_video';
                        payload.message = '页面中未找到任何 <video> 标签 (视频可能尚未初始化)';
                        AndroidLiveQrTest.onPptFrameCaptured(JSON.stringify(payload));
                        return;
                    }
                    var validVideos = videos.filter(function(v) { return (v.videoWidth || 0) > 0; });
                    if (validVideos.length === 0) {
                        payload.status = 'not_ready';
                        payload.message = '检测到 ' + videos.length + ' 个视频元素，但尚未解码出画面 (videoWidth=0，可能正在缓冲或未开始播放)';
                        AndroidLiveQrTest.onPptFrameCaptured(JSON.stringify(payload));
                        return;
                    }
                    var tabs = Array.from(document.querySelectorAll('.van-tab, .tab, button, span, div, a'));
                    var pptTab = tabs.find(function(t) { return t.innerText && t.innerText.trim() === 'PPT'; });
                    var isPptTabActive = pptTab && (
                        pptTab.classList.contains('van-tab--active') ||
                        pptTab.classList.contains('active') ||
                        pptTab.getAttribute('aria-selected') === 'true'
                    );
                    for (var i = 0; i < validVideos.length; i++) {
                        var v = validVideos[i];
                        var vWidth = v.videoWidth;
                        var vHeight = v.videoHeight;
                        var rect = v.getBoundingClientRect();
                        var isLikelyPpt = false;
                        var label = '机位 ' + (i + 1);
                        if (isPptTabActive && rect.width >= 250) {
                            isLikelyPpt = true; label += ' (PPT主视窗)';
                        } else if (rect.width > 0 && rect.width < 320) {
                            isLikelyPpt = true; label += ' (画中画采集卡)';
                        } else if (validVideos.length === 1) {
                            isLikelyPpt = true; label += ' (回放主视窗)';
                        }
                        if (window.__usst_live_chase_enabled && v.seekable && v.seekable.length > 0) {
                            var liveEnd = v.seekable.end(v.seekable.length - 1);
                            if (liveEnd - v.currentTime > 2.0) {
                                v.currentTime = Math.max(0, liveEnd - 0.7);
                            }
                        }
                        try {
                            var scale = Math.min(1, 1280 / vWidth);
                            var canvas = document.createElement('canvas');
                            canvas.width = Math.round(vWidth * scale);
                            canvas.height = Math.round(vHeight * scale);
                            var ctx = canvas.getContext('2d');
                            ctx.drawImage(v, 0, 0, canvas.width, canvas.height);
                            var dataUrl = canvas.toDataURL('image/jpeg', 0.90);
                            var base64 = dataUrl.split(',')[1] || '';
                            if (base64.length > 500) {
                                payload.frames.push({ label: label, isLikelyPpt: isLikelyPpt, width: canvas.width, height: canvas.height, base64: base64 });
                            }
                        } catch(drawErr) {}
                    }
                    if (payload.frames.length > 0) {
                        payload.frames.sort(function(a, b) { return (b.isLikelyPpt ? 1 : 0) - (a.isLikelyPpt ? 1 : 0); });
                        payload.status = 'success';
                        payload.message = '成功抓取 ' + payload.frames.length + ' 个视窗画面';
                    } else {
                        payload.status = 'canvas_error';
                        payload.message = 'Canvas 绘制视频画面失败';
                    }
                } catch(globalErr) {
                    payload.status = 'error';
                    payload.message = globalErr.name + ': ' + globalErr.message;
                }
                AndroidLiveQrTest.onPptFrameCaptured(JSON.stringify(payload));
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun processTestResult(jsonResult: String) {
        scope.launch {
            try {
                val json = JSONObject(jsonResult)
                val pageViewsInfo = json.optString("pageViewsInfo", "")
                val targetsArray = json.optJSONArray("targets")

                val report = StringBuilder()
                report.appendLine("━━━ 直录播多机位帧抓取诊断报告 ━━━")
                report.appendLine()
                if (pageViewsInfo.isNotEmpty()) {
                    report.appendLine("📌 页面机位导航标识: $pageViewsInfo")
                    report.appendLine()
                }

                if (targetsArray == null || targetsArray.length() == 0) {
                    val errorMsg = json.optString("error", "页面中未找到任何正在播放的 <video> 元素")
                    report.appendLine("❌ 未检测到视频流: $errorMsg")
                    report.appendLine("请确认直录播视频已经开始播放，并选择清晰的课程画面后再试。")
                    showTestResultDialog(report.toString())
                    return@launch
                }

                val totalVideos = targetsArray.length()
                report.appendLine("🎬 检测到 $totalVideos 个视频流画面：")
                report.appendLine()

                data class ScanTask(
                    val index: Int,
                    val label: String,
                    val isPptGuess: Boolean,
                    val videoRes: String,
                    val canvasRes: String,
                    val nonBlackPercent: Int,
                    val status: String,
                    val message: String,
                    val bitmap: Bitmap?,
                    val currentTime: Double,
                    val liveEnd: Double,
                    val lag: Double,
                    val playbackRate: Double
                )

                val tasks = mutableListOf<ScanTask>()
                for (i in 0 until totalVideos) {
                    val item = targetsArray.getJSONObject(i)
                    val status = item.optString("status", "unknown")
                    val base64Data = item.optString("frameData", "")
                    val decodedBitmap = if (status == "success" && base64Data.isNotEmpty()) {
                        withContext(Dispatchers.Default) {
                            runCatching {
                                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }.getOrNull()
                        }
                    } else null

                    tasks.add(
                        ScanTask(
                            index = i + 1,
                            label = item.optString("label", "机位 ${i + 1}"),
                            isPptGuess = item.optBoolean("isPptGuess", false),
                            videoRes = "${item.optInt("videoWidth", 0)}×${item.optInt("videoHeight", 0)}",
                            canvasRes = "${item.optInt("canvasWidth", 0)}×${item.optInt("canvasHeight", 0)}",
                            nonBlackPercent = item.optInt("nonBlackPercent", 0),
                            status = status,
                            message = item.optString("message", ""),
                            bitmap = decodedBitmap,
                            currentTime = item.optDouble("currentTime", 0.0),
                            liveEnd = item.optDouble("liveEnd", 0.0),
                            lag = item.optDouble("lag", 0.0),
                            playbackRate = item.optDouble("playbackRate", 1.0)
                        )
                    )
                }

                val scanResults = mutableMapOf<Int, String>()
                for (task in tasks) {
                    val bmp = task.bitmap ?: continue
                    val raw = scanQrFromBitmap(bmp).getOrNull()
                    if (!raw.isNullOrBlank()) {
                        scanResults[task.index] = if (raw.length > 120) raw.take(120) + "..." else raw
                    }
                }

                var hasQrFoundTotal = false
                for (task in tasks) {
                    val pptTag = if (task.isPptGuess) " [🌟可能是PPT/电脑画面]" else ""
                    report.appendLine("▶ 【${task.label}$pptTag】")
                    report.appendLine("   • 原始分辨率: ${task.videoRes} | 画布: ${task.canvasRes}")
                    report.appendLine("   • 非黑像素率: ${task.nonBlackPercent}%")
                    if (task.liveEnd > 0) {
                        val statusTag = if (task.lag <= 1.8) "极低延迟 🟢" else if (task.lag <= 4.5) "平滑追帧中 (${task.playbackRate}x) ⏩" else "滞后较大 ⚠️"
                        report.appendLine("   • 画面延迟测算: 滞后约 ${String.format("%.1f", task.lag)}秒 [$statusTag] (当前: ${String.format("%.1f", task.currentTime)}s, 最新: ${String.format("%.1f", task.liveEnd)}s)")
                    }
                    if (task.status == "success") {
                        report.appendLine("   • 抓帧结果: ✅ 成功 (${task.message})")
                        val qr = scanResults[task.index]
                        if (qr != null) {
                            hasQrFoundTotal = true
                            report.appendLine("   • 二维码识别: 🎉 成功检测到二维码！")
                            report.appendLine("     (1) $qr")
                        } else {
                            report.appendLine("   • 二维码识别: 📭 当前帧未识别到二维码")
                        }
                    } else if (task.status == "cors_blocked") {
                        report.appendLine("   • 抓帧结果: ❌ CORS 跨域阻止 (Tainted Canvas)")
                    } else {
                        report.appendLine("   • 抓帧结果: ❌ 失败 (${task.message})")
                    }
                    report.appendLine()
                }

                report.appendLine("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
                if (hasQrFoundTotal) {
                    report.appendLine("💡 结论: 完美！已从视频流中直接解析到签到二维码！")
                } else {
                    val anySuccess = tasks.any { it.status == "success" && it.nonBlackPercent > 20 }
                    if (anySuccess) {
                        report.appendLine("💡 结论: 视频帧抓取通道畅通，当前画面未出现二维码。")
                    } else {
                        report.appendLine("💡 建议: 若画面全黑或受 CORS 限制，需采用提取视频流原生解码方案。")
                    }
                }

                showTestResultDialog(report.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse multi test result", e)
                Toast.makeText(appContext, "多机位测试结果解析失败，请检查网络或稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showTestResultDialog(report: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val textView = TextView(activity).apply {
            text = report
            setPadding(48, 32, 48, 32)
            setTextIsSelectable(true)
            textSize = 13f
            typeface = Typeface.MONOSPACE
        }
        AlertDialog.Builder(activity)
            .setTitle("🧪 视频帧抓取测试结果")
            .setView(textView)
            .setPositiveButton("确定", null)
            .show()
    }

    fun injectFrameGrabTestJs() {
        val js = """
            (function() {
                var payload = { pageViewsInfo: '', targets: [], error: '' };
                try {
                    var viewKeywords = ['PPT', 'ppt', '课件', '电脑', '大屏', '教师', '全景', '机位', '板书', '电影'];
                    var foundViewLabels = [];
                    var allElements = document.querySelectorAll('button, .van-tab, .tab, .btn, span, div, a');
                    for (var e = 0; e < allElements.length; e++) {
                        var el = allElements[e];
                        if (el.children.length === 0 && el.innerText) {
                            var t = el.innerText.trim();
                            for (var k = 0; k < viewKeywords.length; k++) {
                                if (t.indexOf(viewKeywords[k]) !== -1 && t.length <= 15) {
                                    if (foundViewLabels.indexOf(t) === -1) {
                                        var isCurrentActive = el.classList.contains('active') ||
                                            el.classList.contains('van-tab--active') ||
                                            el.getAttribute('aria-selected') === 'true';
                                        foundViewLabels.push(t + (isCurrentActive ? '(当前选中)' : ''));
                                    }
                                    break;
                                }
                            }
                        }
                    }
                    if (foundViewLabels.length > 0) { payload.pageViewsInfo = foundViewLabels.join(' | '); }
                    var videoList = Array.from(document.querySelectorAll('video'));
                    var iframes = document.querySelectorAll('iframe');
                    for (var f = 0; f < iframes.length; f++) {
                        try {
                            var fVideos = iframes[f].contentDocument.querySelectorAll('video');
                            for (var fv = 0; fv < fVideos.length; fv++) { videoList.push(fVideos[fv]); }
                        } catch(err) {}
                    }
                    if (videoList.length === 0) {
                        payload.error = '页面中未找到任何 <video> 标签（可能尚未加载播放器或处于纯音频状态）';
                        AndroidLiveQrTest.onTestResult(JSON.stringify(payload));
                        return;
                    }
                    for (var i = 0; i < videoList.length; i++) {
                        var v = videoList[i];
                        var rect = v.getBoundingClientRect();
                        var vWidth = v.videoWidth || 0;
                        var vHeight = v.videoHeight || 0;
                        var readyState = v.readyState;
                        var label = '机位 ' + (i + 1);
                        var isPptGuess = false;
                        var vAttrStr = (v.id + ' ' + v.className + ' ' + (v.src || '')).toLowerCase();
                        var parentText = (v.parentElement ? v.parentElement.innerText || '' : '').toLowerCase();
                        if (vAttrStr.indexOf('ppt') !== -1 || vAttrStr.indexOf('screen') !== -1 ||
                            vAttrStr.indexOf('vga') !== -1 || vAttrStr.indexOf('hdmi') !== -1 ||
                            parentText.indexOf('ppt') !== -1 || parentText.indexOf('电脑') !== -1) {
                            label += ' (PPT/电脑采集卡)'; isPptGuess = true;
                        } else if (vAttrStr.indexOf('teacher') !== -1 || parentText.indexOf('教师') !== -1) {
                            label += ' (教师摄像机)';
                        } else if (rect.width > 0 && rect.width < 250 && rect.height < 200) {
                            label += ' (小画中画/副视窗)';
                        } else if (rect.width >= 250) {
                            label += ' (主视窗)';
                        }
                        if (!isPptGuess && payload.pageViewsInfo.indexOf('PPT(当前选中)') !== -1 && rect.width >= 250) {
                            label += ' [当前已切至PPT]'; isPptGuess = true;
                        }
                        var liveEnd = (v.seekable && v.seekable.length > 0) ? v.seekable.end(v.seekable.length - 1) : 0;
                        var currTime = v.currentTime || 0;
                        var lag = liveEnd > 0 ? (liveEnd - currTime) : 0;
                        var item = {
                            id: i + 1, label: label, isPptGuess: isPptGuess,
                            videoWidth: vWidth, videoHeight: vHeight, canvasWidth: 0, canvasHeight: 0,
                            nonBlackPercent: 0, status: 'unknown', message: '', frameData: '',
                            currentTime: currTime, liveEnd: liveEnd, lag: lag, playbackRate: v.playbackRate || 1.0
                        };
                        if (readyState < 2) {
                            item.status = 'no_data'; item.message = '视频流正在缓冲或未就绪 (readyState=' + readyState + ')';
                            payload.targets.push(item); continue;
                        }
                        if (vWidth === 0 || vHeight === 0) {
                            item.status = 'zero_dimension'; item.message = '视频分辨率为 0 (尚未解码出首帧或暂停中)';
                            payload.targets.push(item); continue;
                        }
                        try {
                            var canvas = document.createElement('canvas');
                            var scale = Math.min(1, 720 / vWidth);
                            canvas.width = Math.round(vWidth * scale);
                            canvas.height = Math.round(vHeight * scale);
                            item.canvasWidth = canvas.width; item.canvasHeight = canvas.height;
                            var ctx = canvas.getContext('2d');
                            ctx.drawImage(v, 0, 0, canvas.width, canvas.height);
                            var dataUrl = canvas.toDataURL('image/jpeg', 0.85);
                            var base64 = dataUrl.split(',')[1] || '';
                            item.frameData = base64;
                            var sampleW = Math.min(canvas.width, 100);
                            var sampleH = Math.min(canvas.height, 100);
                            var imgData = ctx.getImageData(0, 0, sampleW, sampleH);
                            var d = imgData.data;
                            var nonBlackCount = 0; var totalSamples = 0;
                            for (var p = 0; p < d.length; p += 16) {
                                totalSamples++;
                                if (d[p] > 12 || d[p+1] > 12 || d[p+2] > 12) nonBlackCount++;
                            }
                            var nonBlackRatio = totalSamples > 0 ? (nonBlackCount / totalSamples) : 0;
                            item.nonBlackPercent = Math.round(nonBlackRatio * 100);
                            item.status = 'success';
                            item.message = nonBlackRatio < 0.05
                                ? '抓帧成功但画面接近全黑 (' + item.nonBlackPercent + '%)，可能走硬件 SurfaceView 解码'
                                : '抓帧成功 (' + Math.round(base64.length / 1024) + 'KB)';
                        } catch(err) {
                            if (err.name === 'SecurityError') {
                                item.status = 'cors_blocked'; item.message = 'CORS 跨域阻止 (Tainted Canvas)';
                            } else {
                                item.status = 'error'; item.message = err.name + ': ' + err.message;
                            }
                        }
                        payload.targets.push(item);
                    }
                } catch(globalErr) {
                    payload.error = '全局异常: ' + globalErr.message;
                }
                AndroidLiveQrTest.onTestResult(JSON.stringify(payload));
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }
}

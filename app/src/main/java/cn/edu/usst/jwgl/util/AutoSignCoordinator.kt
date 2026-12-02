package cn.edu.usst.jwgl.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.RollcallSubmissionStore
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.model.MultiAccountRollcallResult
import cn.edu.usst.jwgl.data.model.NumberCodeLookupResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.network.ChaoXingClient
import cn.edu.usst.jwgl.data.network.LiveUsstClient
import cn.edu.usst.jwgl.data.network.RollcallBatchEngine
import cn.edu.usst.jwgl.data.network.TronClassClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class AutoSignOutcome(
    val handledByAutoSign: Boolean,
    val isTerminal: Boolean
)

internal class AutoSignCoordinator(
    context: Context,
    private val tronClassClient: TronClassClient = TronClassClient(context.applicationContext),
    private val chaoXingClient: ChaoXingClient = ChaoXingClient(context.applicationContext),
    private val liveClient: LiveUsstClient = LiveUsstClient(context.applicationContext)
) {

    private val appContext = context.applicationContext
    private val tcPrefs = TronClassPreferences.getInstance(appContext)
    private val submissionStore = RollcallSubmissionStore(appContext)
    private val batchEngine = RollcallBatchEngine(appContext, tronClassClient)
    private val liveQrManager = SmartLiveQrRollcallManager(
        context = appContext,
        tronClassClient = tronClassClient,
        chaoXingClient = chaoXingClient,
        liveClient = liveClient,
        batchEngine = batchEngine
    )

    companion object {
        fun showStrategyConfigDialog(activity: Activity, onChanged: () -> Unit) {
            if (activity.isFinishing || activity.isDestroyed) return
            val tcPrefs = TronClassPreferences.getInstance(activity)
            val options = arrayOf(
                "不延迟",
                "延迟10秒",
                "延迟30秒",
                "有1人签到时",
                "有10人签到时 (默认)",
                "有一半人签到时",
                "自定义时间",
                "自定义签到人数比例"
            )
            val selectedIdx = tcPrefs.getRollcallAutoSignStrategyIndex()
            MaterialAlertDialogBuilder(activity)
                .setTitle("自动签到时延与触发策略")
                .setSingleChoiceItems(options, selectedIdx) { dialog, which ->
                    dialog.dismiss()
                    when (which) {
                        0 -> {
                            tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_NO_DELAY)
                            onChanged()
                        }
                        1 -> {
                            tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_DELAY_10S)
                            onChanged()
                        }
                        2 -> {
                            tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_DELAY_30S)
                            onChanged()
                        }
                        3 -> {
                            tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_COUNT_1)
                            onChanged()
                        }
                        4 -> {
                            tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_COUNT_10)
                            onChanged()
                        }
                        5 -> {
                            tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_HALF_CLASS)
                            onChanged()
                        }
                        6 -> showCustomTimeDialog(activity, tcPrefs, onChanged)
                        7 -> showCustomRatioDialog(activity, tcPrefs, onChanged)
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        fun showAutoSignSettingsDialog(activity: Activity, onChanged: () -> Unit) {
            if (activity.isFinishing || activity.isDestroyed) return
            val tcPrefs = TronClassPreferences.getInstance(activity)
            val enabled = tcPrefs.isRollcallAutoSignEnabled()
            val strategyText = tcPrefs.getRollcallAutoSignStrategyDisplayName()
            val actions = if (enabled) {
                arrayOf(
                    "关闭自动签到提交 (仅保留监听通知)",
                    "设置自动签到时延与策略 (当前: $strategyText)"
                )
            } else {
                arrayOf("开启自动签到提交 (当前策略: $strategyText)")
            }
            MaterialAlertDialogBuilder(activity)
                .setTitle("课堂签到自动提交设置")
                .setItems(actions) { _, which ->
                    if (!enabled) {
                        tcPrefs.setRollcallAutoSignEnabled(true)
                        onChanged()
                    } else if (which == 0) {
                        tcPrefs.setRollcallAutoSignEnabled(false)
                        onChanged()
                    } else {
                        showStrategyConfigDialog(activity, onChanged)
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        private fun showCustomTimeDialog(
            activity: Activity,
            tcPrefs: TronClassPreferences,
            onChanged: () -> Unit
        ) {
            showNumericInputDialog(
                activity = activity,
                title = "自定义自动签到时延 (秒)",
                message = "设定自首次发现签到活动至开始尝试自动提交的等待时间（0 - 300 秒）：",
                hint = "请输入 0 到 300 之间的秒数",
                initialValue = tcPrefs.getRollcallAutoSignCustomSeconds().toString()
            ) { text ->
                val entered = text.toIntOrNull()
                if (entered == null || entered !in 0..300) {
                    Toast.makeText(activity, "请输入 0 到 300 之间的秒数", Toast.LENGTH_SHORT).show()
                } else {
                    tcPrefs.setRollcallAutoSignCustomSeconds(entered)
                    tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_CUSTOM_TIME)
                    onChanged()
                }
            }
        }

        private fun showCustomRatioDialog(
            activity: Activity,
            tcPrefs: TronClassPreferences,
            onChanged: () -> Unit
        ) {
            showNumericInputDialog(
                activity = activity,
                title = "自定义签到人数比例 (%)",
                message = "设定当班级已出勤人数达到指定比例后跟进提交（1% - 100%）：",
                hint = "请输入 1 到 100 之间的整数百分比",
                initialValue = tcPrefs.getRollcallAutoSignCustomRatio().toString()
            ) { text ->
                val entered = text.toIntOrNull()
                if (entered == null || entered !in 1..100) {
                    Toast.makeText(activity, "请输入 1 到 100 之间的百分比", Toast.LENGTH_SHORT).show()
                } else {
                    tcPrefs.setRollcallAutoSignCustomRatio(entered)
                    tcPrefs.setRollcallAutoSignStrategy(TronClassPreferences.STRATEGY_CUSTOM_RATIO)
                    onChanged()
                }
            }
        }

        private fun showNumericInputDialog(
            activity: Activity,
            title: String,
            message: String,
            hint: String,
            initialValue: String,
            onConfirm: (String) -> Unit
        ) {
            if (activity.isFinishing || activity.isDestroyed) return
            val input = EditText(activity).apply {
                this.hint = hint
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(initialValue)
                setSelection(text.length)
            }
            val container = FrameLayout(activity).apply {
                val pad = (24 * activity.resources.displayMetrics.density).toInt()
                setPadding(pad, (8 * activity.resources.displayMetrics.density).toInt(), pad, 0)
                addView(input)
            }
            MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(message)
                .setView(container)
                .setPositiveButton("确定") { _, _ -> onConfirm(input.text.toString().trim()) }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    suspend fun executeAutoSign(
        rollcall: TronClassRollcall,
        sessionCourseName: String,
        sessionRoom: String?,
        attempt: Int,
        maxAttempts: Int,
        shouldShowPopup: () -> Boolean,
        onForegroundStatus: (String) -> Unit
    ): AutoSignOutcome {
        val rollcallId = rollcall.getEffectiveId()
        val normType = rollcall.getNormalizedType()
        if (normType !in setOf("radar", "number", "qr_code", "self_registration")) {
            return AutoSignOutcome(handledByAutoSign = false, isTerminal = true)
        }

        val cName = rollcall.courseName ?: sessionCourseName
        val strategy = tcPrefs.getRollcallAutoSignStrategy()
        val isHeadcount = TronClassPreferences.isHeadcountStrategy(strategy)
        val delaySeconds = tcPrefs.getRollcallAutoSignDelaySeconds()
        val waitSec = if (attempt == 0 && !isHeadcount) delaySeconds else 0
        val strategyText = tcPrefs.getRollcallAutoSignStrategyDisplayName()

        val waitHint = when {
            waitSec > 0 -> "${waitSec}秒后"
            isHeadcount -> "满足条件 ($strategyText) 后"
            else -> "立即"
        }

        if (attempt == 0) {
            onForegroundStatus("检测到【$cName】签到，将在 $waitHint 尝试自动提交")
            RollcallNotificationHelper.notifyAutoSignDetectedBanner(
                context = appContext,
                rollcallId = rollcallId,
                courseName = cName,
                rollcallType = normType,
                typeDisplayName = rollcall.getTypeDisplayName(),
                waitHint = waitHint,
                classroom = rollcall.classroom ?: sessionRoom,
                latitude = rollcall.latitude,
                longitude = rollcall.longitude,
                scope = rollcall.scope,
                shouldShowPopup = shouldShowPopup
            )
        }

        if (waitSec > 0) {
            delay(waitSec * 1000L)
        }
        if (!currentCoroutineContext().isActive) {
            throw CancellationException("Auto-sign coroutine cancelled")
        }

        if (isHeadcount && attempt == 0) {
            waitForHeadcountCondition(rollcallId, cName, strategy, strategyText, onForegroundStatus)
        }

        val studentBeforeSubmit = AuthPreferences.currentStudentId(appContext)
        val alreadyDoneManually = tcPrefs.isRollcallHandled(rollcallId) || (
            studentBeforeSubmit.isNotBlank() &&
                submissionStore.state(studentBeforeSubmit, rollcallId) == "confirmed"
            )
        if (alreadyDoneManually) {
            RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
            return AutoSignOutcome(handledByAutoSign = true, isTerminal = true)
        }

        val isFinalAttempt = attempt + 1 >= maxAttempts
        val isTerminal = when (normType) {
            "radar" -> handleRadarAutoSign(rollcall, sessionCourseName, sessionRoom, isFinalAttempt, shouldShowPopup, onForegroundStatus)
            "number" -> handleNumberAutoSign(rollcall, sessionCourseName, isFinalAttempt, shouldShowPopup, onForegroundStatus)
            "qr_code" -> handleQrCodeAutoSign(rollcall, sessionCourseName, sessionRoom, isFinalAttempt, shouldShowPopup, onForegroundStatus)
            "self_registration" -> handleSelfRegistrationAutoSign(rollcall, sessionCourseName, isFinalAttempt, shouldShowPopup, onForegroundStatus)
            else -> true
        }
        return AutoSignOutcome(handledByAutoSign = true, isTerminal = isTerminal)
    }

    private suspend fun waitForHeadcountCondition(
        rollcallId: Long,
        courseName: String,
        strategy: String,
        strategyText: String,
        onForegroundStatus: (String) -> Unit
    ) {
        val waitStart = System.currentTimeMillis()
        val targetCount = when (strategy) {
            TronClassPreferences.STRATEGY_COUNT_1 -> 1
            TronClassPreferences.STRATEGY_COUNT_10 -> 10
            else -> 0
        }
        val targetRatio = when (strategy) {
            TronClassPreferences.STRATEGY_HALF_CLASS -> 50
            TronClassPreferences.STRATEGY_CUSTOM_RATIO -> tcPrefs.getRollcallAutoSignCustomRatio()
            else -> 0
        }

        while (currentCoroutineContext().isActive && (System.currentTimeMillis() - waitStart) < 90_000L) {
            val currentSid = AuthPreferences.currentStudentId(appContext)
            val manuallyConfirmed = tcPrefs.isRollcallHandled(rollcallId) || (
                currentSid.isNotBlank() &&
                    submissionStore.state(currentSid, rollcallId) == "confirmed"
                )
            if (manuallyConfirmed) break

            val stats = tronClassClient.fetchRollcallAttendanceStats(rollcallId).getOrNull()
            if (stats != null) {
                val present = stats.presentCount
                val total = stats.totalCount
                val met = when {
                    targetCount > 0 -> {
                        if (total in 1 until targetCount) {
                            present >= total || present >= (total + 1) / 2
                        } else {
                            present >= targetCount
                        }
                    }
                    targetRatio > 0 -> {
                        if (total > 0) (present * 100 / total) >= targetRatio else present >= 1
                    }
                    else -> present >= 1
                }
                if (met) {
                    onForegroundStatus("【$courseName】已有 $present 人签到，正在跟进自动提交...")
                    break
                }
                onForegroundStatus("【$courseName】等待满足签到条件 ($strategyText，当前已签 $present 人)...")
            }
            delay(3000L)
        }
    }

    private suspend fun handleQrCodeAutoSign(
        rollcall: TronClassRollcall,
        sessionCourseName: String,
        sessionRoom: String?,
        isFinalAttempt: Boolean,
        shouldShowPopup: () -> Boolean,
        onForegroundStatus: (String) -> Unit
    ): Boolean {
        val rollcallId = rollcall.getEffectiveId()
        val cName = rollcall.courseName ?: sessionCourseName
        val room = rollcall.classroom
            ?: RollcallScheduleHelper.findMatchingClassSession(appContext, rollcall.courseName)?.room
            ?: sessionRoom

        val success = liveQrManager.tryAutoSignFromLive(
            rollcall = rollcall,
            courseName = cName,
            classroom = room,
            notifyOnFailure = false,
            shouldShowPopup = shouldShowPopup
        )

        if (success) {
            RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
            onForegroundStatus("已自动大屏扫码签到【$cName】")
            return true
        }

        if (isFinalAttempt) {
            RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
            RollcallNotificationHelper.notifyQrRollcall(
                context = appContext,
                rollcallId = rollcallId,
                courseName = cName,
                stage = RollcallAlertStage.AUTO_SIGN_FAILED_FALLBACK,
                shouldShowPopup = shouldShowPopup
            )
            return true
        }
        return false
    }

    private suspend fun handleRadarAutoSign(
        rollcall: TronClassRollcall,
        sessionCourseName: String,
        sessionRoom: String?,
        isFinalAttempt: Boolean,
        shouldShowPopup: () -> Boolean,
        onForegroundStatus: (String) -> Unit
    ): Boolean {
        val rollcallId = rollcall.getEffectiveId()
        val courseName = rollcall.courseName ?: sessionCourseName
        val room = rollcall.classroom
            ?: RollcallScheduleHelper.findMatchingClassSession(appContext, rollcall.courseName)?.room
            ?: sessionRoom
        val matchedBuilding = CoordinateUtils.findMatchingBuilding(room)
            ?: CoordinateUtils.findMatchingBuilding(courseName)

        val candidates = mutableListOf<RollcallBatchEngine.RadarCandidatePoint>()
        val teacherLat = rollcall.latitude
        val teacherLng = rollcall.longitude
        if (teacherLat != null && teacherLng != null && !(teacherLat == 0.0 && teacherLng == 0.0)) {
            val jitterLat = (Math.random() - 0.5) * 0.00003
            val jitterLng = (Math.random() - 0.5) * 0.00003
            candidates.add(
                RollcallBatchEngine.RadarCandidatePoint(
                    latitude = teacherLat + jitterLat,
                    longitude = teacherLng + jitterLng,
                    accuracy = 5.0,
                    label = "教师基准点"
                )
            )
        }

        val deviceLoc = getFreshDeviceLocation()
        if (deviceLoc != null) {
            val (gcjLat, gcjLng) = CoordinateUtils.wgs84ToGcj02(deviceLoc.first, deviceLoc.second)
            candidates.add(
                RollcallBatchEngine.RadarCandidatePoint(
                    latitude = gcjLat,
                    longitude = gcjLng,
                    accuracy = deviceLoc.third,
                    label = "本机定位"
                )
            )
        }

        if (matchedBuilding != null) {
            candidates.add(
                RollcallBatchEngine.RadarCandidatePoint(
                    latitude = matchedBuilding.latitude,
                    longitude = matchedBuilding.longitude,
                    accuracy = 15.0,
                    label = "教学楼(${matchedBuilding.name})"
                )
            )
        }

        val results = batchEngine.batchAnswerRadarWithTrilaterationFallback(
            rollcallId = rollcallId,
            primaryCandidates = candidates,
            classroom = room,
            courseName = courseName,
            courseIdHint = rollcall.courseId,
            allowTrilaterationFallback = true
        )

        val currentStudentId = AuthPreferences.currentStudentId(appContext)
        val primarySuccess = MultiAccountRollcallResult.isPrimaryAccountSuccess(results, currentStudentId)
        val primaryMsg = MultiAccountRollcallResult.findPrimaryResult(results, currentStudentId)?.message.orEmpty()
        val successCount = results.count { it.success }
        val details = when {
            results.size > 1 -> "$successCount/${results.size} 个账号签到成功" + if (!primarySuccess && primaryMsg.isNotBlank()) "（本人：$primaryMsg）" else ""
            primaryMsg.isNotBlank() -> primaryMsg
            primarySuccess -> "签到成功"
            else -> "签到未成功"
        }

        val storeState = if (currentStudentId.isNotBlank()) submissionStore.state(currentStudentId, rollcallId) else null
        val isTerminal = isOutcomeTerminal(primarySuccess, storeState, primaryMsg, isFinalAttempt)

        if (isTerminal) {
            RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
            RollcallNotificationHelper.notifyRadarResult(
                context = appContext,
                rollcallId = rollcallId,
                courseName = courseName,
                building = matchedBuilding,
                success = primarySuccess,
                message = details,
                classroom = room,
                latitude = rollcall.latitude,
                longitude = rollcall.longitude,
                scope = rollcall.scope,
                stage = if (primarySuccess) RollcallAlertStage.AUTO_SIGN_SUCCEEDED else RollcallAlertStage.AUTO_SIGN_FAILED_FALLBACK,
                shouldShowPopup = shouldShowPopup
            )
        }

        if (primarySuccess) {
            onForegroundStatus("已自动签到【$courseName】(${matchedBuilding?.name ?: "智能定位"})")
        }
        return isTerminal
    }

    private suspend fun handleNumberAutoSign(
        rollcall: TronClassRollcall,
        sessionCourseName: String,
        isFinalAttempt: Boolean,
        shouldShowPopup: () -> Boolean,
        onForegroundStatus: (String) -> Unit
    ): Boolean {
        val rollcallId = rollcall.getEffectiveId()
        val courseName = rollcall.courseName ?: sessionCourseName
        val lookupResult = batchEngine.lookupNumberRollcallCode(rollcall)

        if (lookupResult !is NumberCodeLookupResult.Found) {
            val unavailable = lookupResult as? NumberCodeLookupResult.Unavailable
            val isTerminalLookup = unavailable?.isTerminal == true
            if (isTerminalLookup || isFinalAttempt) {
                RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
                RollcallNotificationHelper.notifyNumberRollcall(
                    context = appContext,
                    rollcallId = rollcallId,
                    courseName = courseName,
                    stage = RollcallAlertStage.AUTO_SIGN_FAILED_FALLBACK,
                    shouldShowPopup = shouldShowPopup
                )
                return true
            }
            return false
        }

        val numberCode = lookupResult.code
        val results = batchEngine.batchAnswerNumber(rollcallId, numberCode, courseIdHint = lookupResult.courseId)
        val currentStudentId = AuthPreferences.currentStudentId(appContext)
        val primarySuccess = MultiAccountRollcallResult.isPrimaryAccountSuccess(results, currentStudentId)
        val primaryMsg = MultiAccountRollcallResult.findPrimaryResult(results, currentStudentId)?.message.orEmpty()
        val successCount = results.count { it.success }
        val details = when {
            results.size > 1 -> "$successCount/${results.size} 个账号签到成功" + if (!primarySuccess && primaryMsg.isNotBlank()) "（本人：$primaryMsg）" else ""
            primaryMsg.isNotBlank() -> primaryMsg
            primarySuccess -> "签到成功"
            else -> "签到未成功"
        }

        val storeState = if (currentStudentId.isNotBlank()) submissionStore.state(currentStudentId, rollcallId) else null
        val isTerminal = isOutcomeTerminal(primarySuccess, storeState, primaryMsg, isFinalAttempt)

        if (isTerminal) {
            RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
            RollcallNotificationHelper.notifyNumberAutoResult(
                context = appContext,
                rollcallId = rollcallId,
                courseName = courseName,
                success = primarySuccess,
                message = details,
                shouldShowPopup = shouldShowPopup
            )
        }

        if (primarySuccess) {
            onForegroundStatus("已自动签到【$courseName】(数字口令 $numberCode)")
        }
        return isTerminal
    }

    private suspend fun handleSelfRegistrationAutoSign(
        rollcall: TronClassRollcall,
        sessionCourseName: String,
        isFinalAttempt: Boolean,
        shouldShowPopup: () -> Boolean,
        onForegroundStatus: (String) -> Unit
    ): Boolean {
        val rollcallId = rollcall.getEffectiveId()
        val courseName = rollcall.courseName ?: sessionCourseName
        val results = batchEngine.batchAnswerSelfRegistration(rollcallId, courseIdHint = rollcall.courseId)
        val currentStudentId = AuthPreferences.currentStudentId(appContext)
        val primaryResult = MultiAccountRollcallResult.findPrimaryResult(results, currentStudentId)
        val primarySuccess = MultiAccountRollcallResult.isPrimaryAccountSuccess(results, currentStudentId)
        val primaryMsg = primaryResult?.message.orEmpty()
        val successCount = results.count { it.success }
        val details = when {
            results.size > 1 -> "$successCount/${results.size} 个账号签到成功" + if (!primarySuccess && primaryMsg.isNotBlank()) "（本人：$primaryMsg）" else ""
            primaryMsg.isNotBlank() -> primaryMsg
            primarySuccess -> "签到成功"
            else -> "签到未成功"
        }

        val storeState = if (currentStudentId.isNotBlank()) submissionStore.state(currentStudentId, rollcallId) else null
        val isTerminal = isOutcomeTerminal(primarySuccess, storeState, primaryMsg, isFinalAttempt)

        if (isTerminal) {
            RollcallNotificationHelper.cancelAutoSignDetectedBanner(appContext, rollcallId)
            RollcallNotificationHelper.notifySelfRegistrationResult(
                context = appContext,
                rollcallId = rollcallId,
                courseName = courseName,
                success = primarySuccess,
                message = details,
                shouldShowPopup = shouldShowPopup
            )
        }

        if (primarySuccess) {
            onForegroundStatus("已自动自主签到【$courseName】")
        }
        return isTerminal
    }

    private fun isOutcomeTerminal(
        primarySuccess: Boolean,
        storeState: String?,
        primaryMsg: String,
        isFinalAttempt: Boolean
    ): Boolean {
        if (primarySuccess) return true
        if (storeState == "unknown") return true
        val permanentlyClosed = primaryMsg.contains("已结束") ||
            primaryMsg.contains("已关闭") ||
            primaryMsg.contains("expired", ignoreCase = true) ||
            primaryMsg.contains("closed", ignoreCase = true)
        return permanentlyClosed || isFinalAttempt
    }

    private fun getFreshDeviceLocation(): Triple<Double, Double, Double>? {
        val finePerm = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarsePerm = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (finePerm != PackageManager.PERMISSION_GRANTED && coarsePerm != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        val now = System.currentTimeMillis()
        var bestLoc: Location? = null
        for (p in providers) {
            try {
                if (lm.isProviderEnabled(p)) {
                    val loc = lm.getLastKnownLocation(p)
                    if (loc != null &&
                        (now - loc.time) in 0L..(5 * 60 * 1000L) &&
                        loc.hasAccuracy() &&
                        loc.accuracy > 0f &&
                        loc.accuracy <= 100f
                    ) {
                        if (bestLoc == null || loc.accuracy < bestLoc.accuracy) {
                            bestLoc = loc
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return bestLoc?.let { Triple(it.latitude, it.longitude, it.accuracy.toDouble()) }
    }
}

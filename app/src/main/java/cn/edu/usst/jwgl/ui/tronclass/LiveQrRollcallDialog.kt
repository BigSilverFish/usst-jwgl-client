package cn.edu.usst.jwgl.ui.tronclass

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.LiveDeviceViewDto
import cn.edu.usst.jwgl.data.model.MultiAccountRollcallResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.util.SmartLiveQrRollcallManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class LiveQrRollcallDialog(
    private val activity: Activity,
    private val rollcallId: Long,
    private val liveCourseId: Long,
    private val isTestMode: Boolean,
    private val courseName: String?,
    private val classroom: String?,
    private val chaoXingCourseId: String?,
    private val chaoXingClassId: String?,
    private val onSignSuccess: (() -> Unit)?,
    private val onFallbackCamera: (() -> Unit)?,
    private val tronClassClient: TronClassClient = TronClassClient(activity.applicationContext),
    private val manager: SmartLiveQrRollcallManager = SmartLiveQrRollcallManager(activity.applicationContext, tronClassClient)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var dialog: Dialog? = null
    private var discoveredViews: List<LiveDeviceViewDto> = emptyList()
    private var selectedViewIndex: Int = -1
    private var currentActiveViewNum: Int? = null
    private var lastBatchResults: List<MultiAccountRollcallResult> = emptyList()

    private val isChaoXingMode: Boolean
        get() = !chaoXingCourseId.isNullOrBlank() && !chaoXingClassId.isNullOrBlank()

    fun show() {
        if (activity.isFinishing || activity.isDestroyed) return

        val dp = activity.resources.displayMetrics.density
        fun dpPx(v: Int): Int = (v * dp).toInt()

        val surfaceColor = ContextCompat.getColor(activity, R.color.surface)
        val variantColor = ContextCompat.getColor(activity, R.color.surface_variant)
        val textPrimary = ContextCompat.getColor(activity, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(activity, R.color.text_secondary)
        val primaryColor = ContextCompat.getColor(activity, R.color.primary)
        val accentBlue = ContextCompat.getColor(activity, R.color.grade_blue_text)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpPx(20), dpPx(18), dpPx(20), dpPx(20))
            background = GradientDrawable().apply {
                setColor(surfaceColor)
                val r = dp * 20f
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val cName = courseName ?: "当前课堂"
            text = if (isTestMode) "$cName · 开发者抓帧测试模式" else "$cName · 正在寻找大屏机位推流"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val tvBadge = TextView(activity).apply {
            text = classroom?.takeIf { it.isNotBlank() } ?: "智能匹配"
            textSize = 11f
            setTextColor(accentBlue)
            setPadding(dpPx(8), dpPx(4), dpPx(8), dpPx(4))
            background = GradientDrawable().apply {
                setColor(variantColor)
                cornerRadius = dp * 8f
            }
        }
        headerRow.addView(tvTitle)
        headerRow.addView(tvBadge)
        root.addView(headerRow)

        val tvStats = TextView(activity).apply {
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dpPx(6), 0, 0)
            visibility = if (!isTestMode && !isChaoXingMode && rollcallId > 0L) View.VISIBLE else View.GONE
            text = "👥 正在查询已签到人数..."
        }
        root.addView(tvStats)

        val previewContainer = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpPx(200)
            ).apply {
                topMargin = dpPx(12)
            }
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp * 12f
            }
        }
        val ivPreview = ImageView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val loadingOverlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(dpPx(16), dpPx(16), dpPx(16), dpPx(16))
        }
        val pbLoading = ProgressBar(activity)
        val tvLoadingTip = TextView(activity).apply {
            text = "正在连接智慧录播系统..."
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dpPx(8), 0, 0)
        }
        loadingOverlay.addView(pbLoading)
        loadingOverlay.addView(tvLoadingTip)
        previewContainer.addView(ivPreview)
        previewContainer.addView(loadingOverlay)
        root.addView(previewContainer)

        val statusRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpPx(10), 0, 0)
        }
        val pbScanning = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall).apply {
            layoutParams = LinearLayout.LayoutParams(dpPx(18), dpPx(18)).apply {
                marginEnd = dpPx(8)
            }
        }
        val tvFrameStatus = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = "正在连接智慧录播系统..."
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val tvTimer = TextView(activity).apply {
            text = "准备中"
            textSize = 11.5f
            setTextColor(textSecondary)
        }
        statusRow.addView(pbScanning)
        statusRow.addView(tvFrameStatus)
        statusRow.addView(tvTimer)
        root.addView(statusRow)

        val tvDetailLog = TextView(activity).apply {
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dpPx(4), 0, 0)
            text = "等待提取关键帧..."
        }
        root.addView(tvDetailLog)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpPx(14)
            }
        }
        val btnSwitchView = Button(activity).apply {
            text = "切换通道"
            isEnabled = false
            setTextColor(accentBlue)
            setBackgroundColor(Color.TRANSPARENT)
        }
        val btnAction = Button(activity).apply {
            text = "相机扫码"
            visibility = if (isTestMode) View.GONE else View.VISIBLE
            setTextColor(primaryColor)
            setBackgroundColor(Color.TRANSPARENT)
        }
        val btnClose = Button(activity).apply {
            text = "取消"
            setTextColor(textSecondary)
            setBackgroundColor(Color.TRANSPARENT)
        }
        btnRow.addView(btnSwitchView)
        btnRow.addView(btnAction)
        btnRow.addView(btnClose)
        root.addView(btnRow)

        val dlg = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(root)
            setCancelable(true)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.BOTTOM)
            }
            setOnDismissListener {
                monitorJob?.cancel()
                scope.cancel()
            }
        }
        dialog = dlg

        btnClose.setOnClickListener {
            monitorJob?.cancel()
            dlg.dismiss()
        }

        btnSwitchView.setOnClickListener {
            if (discoveredViews.isEmpty()) return@setOnClickListener
            selectedViewIndex = if (selectedViewIndex == -1) {
                val nextOtherIdx = discoveredViews.indexOfFirst { it.deviViewNum != currentActiveViewNum }
                if (nextOtherIdx >= 0) nextOtherIdx else 0
            } else if (selectedViewIndex + 1 >= discoveredViews.size) {
                -1
            } else {
                selectedViewIndex + 1
            }
            if (selectedViewIndex == -1) {
                tvBadge.text = "自动通道"
                tvDetailLog.text = "已切回自动智能通道（PPT优先，蓝屏自动切摄像机）"
            } else {
                val selected = discoveredViews[selectedViewIndex]
                tvBadge.text = selected.viewName
                tvDetailLog.text = "已手动切换至【${selected.viewName}】，等待下一帧采样..."
            }
        }

        if (!isTestMode) {
            btnAction.setOnClickListener {
                monitorJob?.cancel()
                dlg.dismiss()
                onFallbackCamera?.invoke()
            }
        }

        dlg.show()

        if (!isTestMode && !isChaoXingMode && rollcallId > 0L) {
            scope.launch {
                val stats = tronClassClient.fetchRollcallAttendanceStats(rollcallId).getOrNull()
                if (stats != null && dlg.isShowing) {
                    tvStats.visibility = View.VISIBLE
                    tvStats.text = stats.formatBadgeText()
                } else if (dlg.isShowing) {
                    tvStats.visibility = View.GONE
                }
            }
        }

        val startTime = System.currentTimeMillis()
        val cName = courseName ?: "当前课堂"
        val rollcall = TronClassRollcall(
            id = rollcallId,
            courseId = 0L,
            courseName = cName,
            type = "qr_code",
            classroom = classroom,
            isExpired = false
        )

        monitorJob = scope.launch {
            try {
                manager.monitorAndAutoSign(
                    rollcall = rollcall,
                    courseName = cName,
                    classroom = classroom,
                    chaoXingCourseId = chaoXingCourseId,
                    chaoXingClassId = chaoXingClassId,
                    maxDurationSeconds = 120,
                    intervalMs = 2500L,
                    designatedLiveCourseId = if (isTestMode && liveCourseId > 0L) liveCourseId else null,
                    testOnlyNoSubmit = isTestMode,
                    preferredViewNumProvider = {
                        val views = discoveredViews
                        val idx = selectedViewIndex
                        if (idx in views.indices) views[idx].deviViewNum else null
                    },
                    onViewsDiscovered = { views ->
                        if (!dlg.isShowing) return@monitorAndAutoSign
                        discoveredViews = views
                        if (views.isNotEmpty()) {
                            btnSwitchView.isEnabled = views.size > 1
                            btnSwitchView.text = if (views.size > 1) "切换通道 (${views.size})" else "切换通道"
                        }
                    },
                    onFrameCaptured = { obs ->
                        if (!dlg.isShowing) return@monitorAndAutoSign
                        if (obs.viewNum > 0) {
                            currentActiveViewNum = obs.viewNum
                        }
                        if (obs.bitmap != null) {
                            loadingOverlay.visibility = View.GONE
                            ivPreview.setImageBitmap(obs.bitmap)
                        } else {
                            tvLoadingTip.text = obs.message
                        }
                        tvBadge.text = obs.viewName
                        val elapsed = ((System.currentTimeMillis() - startTime) / 1000).coerceAtLeast(0)
                        tvTimer.text = "第 ${obs.frameIndex} 帧 (${elapsed}s)"
                        if (!obs.detectedQr.isNullOrBlank()) {
                            if (isTestMode) {
                                tvFrameStatus.text = "已识别到二维码（测试模式不提交）"
                                tvDetailLog.text = obs.message
                            } else {
                                tvFrameStatus.text = "🎉 检出二维码！正在自动提交签到..."
                                tvDetailLog.text = "二维码数据已捕获，正在完成签到提交..."
                            }
                        } else {
                            tvFrameStatus.text = "正在实时解析大屏画面 (每 2.5 秒刷新)"
                            tvDetailLog.text = obs.message
                        }
                    },
                    onBatchResults = { results ->
                        lastBatchResults = results
                    },
                    onCompleted = { success, message ->
                        if (!dlg.isShowing) return@monitorAndAutoSign
                        pbScanning.visibility = View.GONE
                        if (success) {
                            tvFrameStatus.text = "✅ 签到成功！"
                            tvDetailLog.text = message
                            onSignSuccess?.invoke()
                            if (lastBatchResults.size > 1 && lastBatchResults.any { !it.success }) {
                                val snapshot = lastBatchResults.toList()
                                dlg.dismiss()
                                val successCount = snapshot.count { it.success }
                                showMultiAccountSummaryDialog(
                                    "📋 本人已签，部分账号未成功 ($successCount/${snapshot.size})",
                                    snapshot
                                )
                            } else {
                                Toast.makeText(activity, "🎉 大屏扫码签到成功！", Toast.LENGTH_SHORT).show()
                                dlg.dismiss()
                            }
                        } else if (isTestMode) {
                            tvFrameStatus.text = "测试采样已结束"
                            tvDetailLog.text = message
                            tvLoadingTip.text = message
                            btnClose.text = "关闭"
                        } else {
                            tvFrameStatus.text = "⚠️ 本人签到未成功"
                            tvDetailLog.text = message
                            btnClose.text = "关闭"
                            val dialogMsg = if (lastBatchResults.size > 1) {
                                buildSummary(lastBatchResults) + "\n\n是否切换为手机相机直接扫码重试？"
                            } else {
                                "$message\n\n是否立即切换为手机相机直接扫码？"
                            }
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                MaterialAlertDialogBuilder(activity)
                                    .setTitle(if (lastBatchResults.size > 1) "大屏扫码签到未全部成功" else "大屏追帧提示")
                                    .setMessage(dialogMsg)
                                    .setPositiveButton("相机扫码") { _, _ ->
                                        dlg.dismiss()
                                        onFallbackCamera?.invoke()
                                    }
                                    .setNegativeButton("取消", null)
                                    .show()
                            }
                        }
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (dlg.isShowing) {
                    val errText = "${t.javaClass.simpleName}: ${t.message ?: "未知错误"}"
                    pbScanning.visibility = View.GONE
                    tvFrameStatus.text = "抓帧过程发生异常"
                    tvDetailLog.text = errText
                    tvLoadingTip.text = errText
                    btnClose.text = "关闭"
                }
            }
        }
    }

    private fun showMultiAccountSummaryDialog(title: String, results: List<MultiAccountRollcallResult>) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(buildSummary(results))
            .setPositiveButton("完成", null)
            .show()
    }

    private fun buildSummary(results: List<MultiAccountRollcallResult>): String {
        val sb = StringBuilder()
        for (r in results) {
            val icon = if (r.success) "🟢" else "🔴"
            val status = if (r.statusName.isNotBlank()) " [${r.statusName}]" else ""
            sb.append("$icon ${r.studentName} (${r.studentId})$status\n")
            sb.append("   ${r.message.trim()}\n\n")
        }
        return sb.toString().trimEnd()
    }
}

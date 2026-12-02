package cn.edu.usst.jwgl.ui.tronclass

import android.app.Activity
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import cn.edu.usst.jwgl.data.model.TronClassActivityCategory
import cn.edu.usst.jwgl.data.model.TronClassActivityItem
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.util.DeveloperModeManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object AutoBrushHelper {

    fun startAutoBrush(
        activity: Activity,
        client: TronClassClient,
        courseId: Long,
        activities: List<TronClassActivityItem>,
        onCompleted: () -> Unit
    ) {
        if (!DeveloperModeManager.isDeveloperMode(activity)) {
            Toast.makeText(activity, "自动刷课功能仅在开发者模式下可用", Toast.LENGTH_SHORT).show()
            return
        }
        if (courseId <= 0L || activities.isEmpty()) {
            Toast.makeText(activity, "自动刷课仅支持一网畅学课程活动", Toast.LENGTH_SHORT).show()
            return
        }

        val uncompleted = activities.filter {
            it.completeness != "full" && it.completeness != "complete"
        }

        if (uncompleted.isEmpty()) {
            if (!activity.isFinishing && !activity.isDestroyed) {
                MaterialAlertDialogBuilder(activity)
                    .setTitle("全部已完成")
                    .setMessage("当前课程的所有章节课件与视频均已达到 100% 学习进度，无需重复刷课。")
                    .setPositiveButton("我知道了", null)
                    .show()
            }
            return
        }

        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle("⚡ 一键自动刷课")
            .setMessage("检测到 ${uncompleted.size} 个未完成的课件/视频。\n\n是否立即启动极速并行同步？\n系统将自动并发模拟观看视频与课件阅读，并将进度同步提交至一网畅学服务器。")
            .setPositiveButton("立即开始") { _, _ ->
                executeAutoBrush(activity, client, uncompleted, onCompleted)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executeAutoBrush(
        activity: Activity,
        client: TronClassClient,
        activities: List<TronClassActivityItem>,
        onCompleted: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dp = activity.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val tvMsg = TextView(activity).apply {
            text = "正在并发同步学习进度，请稍候... (0 / ${activities.size})"
            textSize = 13.5f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = activities.size
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * dp).toInt()
            }
        }
        container.addView(tvMsg)
        container.addView(progressBar)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dialog = AlertDialog.Builder(activity)
            .setTitle("正在自动刷课中...")
            .setView(container)
            .setCancelable(false)
            .create()
        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()

        scope.launch {
            val total = activities.size
            var finishedCount = 0
            val lock = Any()

            try {
                withContext(Dispatchers.IO) {
                    activities.map { act ->
                        async {
                            try {
                                val isVideo = act.getCategory() == TronClassActivityCategory.ONLINE_VIDEO ||
                                    act.isRecordedLessonActivity()
                                val uploadIds = act.getAllUploads().map { it.id }
                                val duration = act.getVideoDuration()
                                if (uploadIds.isEmpty()) {
                                    if (isVideo) {
                                        client.reportVideoProgress(act.id, duration, 0L)
                                    } else {
                                        client.logActivityRead(act.id, 0L)
                                    }
                                } else {
                                    for (upId in uploadIds) {
                                        if (isVideo) {
                                            client.reportVideoProgress(act.id, duration, upId)
                                        } else {
                                            client.logActivityRead(act.id, upId)
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            } finally {
                                val current = synchronized(lock) {
                                    finishedCount++
                                    finishedCount
                                }
                                activity.runOnUiThread {
                                    if (dialog.isShowing) {
                                        progressBar.progress = current
                                        tvMsg.text = "正在并发同步 ($current / $total)..."
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                if (dialog.isShowing) {
                    runCatching { dialog.dismiss() }
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, "🎉 自动刷课完成！正在刷新课程进度", Toast.LENGTH_SHORT).show()
                    onCompleted()
                }
            }
        }
    }
}

package cn.edu.usst.jwgl.ui.tronclass

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import cn.edu.usst.jwgl.data.model.LiveCourseRecord
import cn.edu.usst.jwgl.data.network.LiveUsstClient
import cn.edu.usst.jwgl.util.DeveloperModeManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal object LiveFrameTestHelper {

    fun showLiveFrameTestDialog(activity: Activity, keyword: String = "") {
        if (!DeveloperModeManager.isDeveloperMode(activity) || activity.isFinishing || activity.isDestroyed) return

        val dp = activity.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(pad, pad, pad, pad)
            addView(ProgressBar(activity))
            addView(TextView(activity).apply {
                text = "正在获取当前在线直播课程..."
                textSize = 14f
                setPadding((14 * dp).toInt(), (8 * dp).toInt(), 0, 0)
            })
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val progress = AlertDialog.Builder(activity)
            .setView(row)
            .setCancelable(false)
            .create()
        progress.setOnDismissListener { scope.cancel() }
        progress.show()

        scope.launch {
            val result = LiveUsstClient(activity.applicationContext).fetchOngoingLiveCourses(keyword)
            if (progress.isShowing) runCatching { progress.dismiss() }
            if (activity.isFinishing || activity.isDestroyed) return@launch

            result.onSuccess { records ->
                if (records.isEmpty()) {
                    showEmptyLiveCoursesDialog(activity, keyword)
                } else {
                    showLiveCoursesPickerDialog(activity, records)
                }
            }.onFailure { err ->
                MaterialAlertDialogBuilder(activity)
                    .setTitle("获取直播列表失败")
                    .setMessage(err.message ?: "请检查网络或统一身份认证登录状态")
                    .setPositiveButton("重试") { _, _ -> showLiveFrameTestDialog(activity, keyword) }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        }
    }

    private fun showEmptyLiveCoursesDialog(activity: Activity, lastKeyword: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val msg = if (lastKeyword.isBlank()) {
            "今日暂无在线课程直播记录，可尝试输入课程关键字检索。"
        } else {
            "未检索到包含「$lastKeyword」的直播课程。"
        }
        val hasCrash = !getLastCrashLog(activity).isNullOrBlank()
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("暂无匹配直播")
            .setMessage(msg)
            .setPositiveButton("输入关键字检索") { _, _ -> showLiveKeywordSearchDialog(activity, lastKeyword) }
            .setNegativeButton("关闭", null)
        if (hasCrash) {
            builder.setNeutralButton("上次崩溃日志") { _, _ -> showLastCrashLogDialog(activity) }
        }
        builder.show()
    }

    private fun showLiveKeywordSearchDialog(activity: Activity, initialKeyword: String = "") {
        if (activity.isFinishing || activity.isDestroyed) return
        val input = EditText(activity).apply {
            hint = "输入课程名称关键字（留空查今日全部）"
            setText(initialKeyword)
            setSelection(text.length)
        }
        val container = FrameLayout(activity).apply {
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, (8 * activity.resources.displayMetrics.density).toInt(), pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("检索在线直播课程")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                showLiveFrameTestDialog(activity, input.text.toString().trim())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showLiveCoursesPickerDialog(activity: Activity, records: List<LiveCourseRecord>) {
        if (activity.isFinishing || activity.isDestroyed) return
        val now = System.currentTimeMillis()
        val labels = records.map { record ->
            val name = record.subjName?.takeIf { it.isNotBlank() } ?: "未命名课程"
            val room = record.clroName?.takeIf { it.isNotBlank() } ?: "未知教室"
            val suffix = if (record.isCurrentlyLive(now)) " (直播中)" else ""
            "$name · $room$suffix"
        }.toTypedArray()

        val hasCrash = !getLastCrashLog(activity).isNullOrBlank()
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("选择测试直播课程 (${records.size})")
            .setItems(labels) { _, which ->
                val chosen = records[which]
                LiveQrRollcallDialog(
                    activity = activity,
                    rollcallId = 0L,
                    liveCourseId = chosen.id,
                    isTestMode = true,
                    courseName = chosen.subjName,
                    classroom = chosen.clroName,
                    chaoXingCourseId = null,
                    chaoXingClassId = null,
                    onSignSuccess = null,
                    onFallbackCamera = null
                ).show()
            }
            .setNeutralButton("关键字筛选") { _, _ -> showLiveKeywordSearchDialog(activity) }
            .setNegativeButton("取消", null)
        if (hasCrash) {
            builder.setPositiveButton("上次崩溃日志") { _, _ -> showLastCrashLogDialog(activity) }
        }
        builder.show()
    }

    private fun getLastCrashLog(context: Context): String? = runCatching {
        context.applicationContext.getSharedPreferences("usst_crash_logs", Context.MODE_PRIVATE)
            .getString("last_crash", null)
    }.getOrNull()

    private fun clearLastCrashLog(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences("usst_crash_logs", Context.MODE_PRIVATE)
                .edit()
                .remove("last_crash")
                .apply()
        }
    }

    private fun showLastCrashLogDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val logText = getLastCrashLog(activity)?.takeIf { it.isNotBlank() } ?: "暂无本地崩溃记录。"
        val dp = activity.resources.displayMetrics.density
        val tv = TextView(activity).apply {
            text = logText
            setTextIsSelectable(true)
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
        }
        val scroll = ScrollView(activity).apply { addView(tv) }
        AlertDialog.Builder(activity)
            .setTitle("上次未捕获崩溃日志")
            .setView(scroll)
            .setPositiveButton("复制") { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("last_crash", logText))
                Toast.makeText(activity, "已复制崩溃日志", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("清空") { _, _ ->
                clearLastCrashLog(activity)
                Toast.makeText(activity, "已清空本地崩溃记录", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }
}

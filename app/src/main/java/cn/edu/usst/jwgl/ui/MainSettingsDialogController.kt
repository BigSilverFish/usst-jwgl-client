package cn.edu.usst.jwgl.ui

import android.app.ProgressDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.util.Log
import cn.edu.usst.jwgl.BuildConfig
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import cn.edu.usst.jwgl.util.TimetableSettingHelper
import cn.edu.usst.jwgl.worker.TronClassDdlScheduler
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.model.AppVersionInfo
import cn.edu.usst.jwgl.data.remote.RemoteConfigManager
import cn.edu.usst.jwgl.ui.common.AuthorDisclaimerBottomSheet
import cn.edu.usst.jwgl.util.CourseReminderManager
import cn.edu.usst.jwgl.util.NotificationDiagnosticHelper
import cn.edu.usst.jwgl.util.ThemeManager
import cn.edu.usst.jwgl.util.UpdateDialogHelper
import cn.edu.usst.jwgl.worker.RollcallMonitorScheduler
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * 主界面设置、提醒策略与远程更新弹窗控制器
 */
internal class MainSettingsDialogController(
    private val activity: MainActivity
) {
    private val binding get() = activity.binding
    private val db get() = activity.db
    private var currentTable
        get() = activity.currentTable
        set(value) { activity.currentTable = value }
    private var currentWeek
        get() = activity.currentWeek
        set(value) { activity.currentWeek = value }
    private val scheduleAdapter get() = activity.scheduleAdapter

    fun showWeekPickerDialog() {
        val table = currentTable ?: return
        val realCurrentWeek = CourseUtils.countWeek(table.startDate)
        val maxWeek = table.maxWeek
        val options = Array(maxWeek) { i ->
            val w = i + 1
            if (w == realCurrentWeek) "第 $w 周 (本周)" else "第 $w 周"
        }
        val currentIdx = (currentWeek - 1).coerceIn(0, maxWeek - 1)

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("切换周次 (共 ${maxWeek} 周)")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                val targetWeek = which + 1
                currentWeek = targetWeek
                binding.vpSchedule.setCurrentItem(targetWeek - 1, true)
                activity.updateWeekSelectionUI(targetWeek)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)

        if (currentWeek != realCurrentWeek && realCurrentWeek in 1..maxWeek) {
            builder.setNeutralButton("回到本周") { dialog, _ ->
                currentWeek = realCurrentWeek
                binding.vpSchedule.setCurrentItem(realCurrentWeek - 1, true)
                activity.updateWeekSelectionUI(realCurrentWeek)
                dialog.dismiss()
            }
        }

        builder.safeShow()
    }

    fun showFontSizeDialog() {
        val table = currentTable ?: return
        val options = arrayOf(
            "紧凑 (48dp / 10sp)",
            "标准 (56dp / 11sp)",
            "宽松 (64dp / 12sp)",
            "大号 (72dp / 13sp)"
        )
        val configs = arrayOf(
            Pair(48, 10),
            Pair(56, 11),
            Pair(64, 12),
            Pair(72, 13)
        )

        var currentIdx = configs.indexOfFirst { it.first == table.itemHeight }
        if (currentIdx == -1) currentIdx = 1

        MaterialAlertDialogBuilder(activity)
            .setTitle("课表格子大小")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                val (height, textSize) = configs[which]
                table.itemHeight = height
                table.itemTextSize = textSize
                db.tableDao.updateTable(table)
                scheduleAdapter?.refreshAllFragments()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }


    fun showDarkModeDialog() {
        val options = arrayOf("跟随系统 (默认)", "浅色模式", "深色模式")
        val currentMode = ThemeManager.getThemeMode(activity)

        MaterialAlertDialogBuilder(activity)
            .setTitle("深色模式")
            .setSingleChoiceItems(options, currentMode) { dialog, which ->
                ThemeManager.setThemeMode(activity, which)
                activity.profileBinding?.tvDarkModeStatus?.text = ThemeManager.getThemeModeName(which)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    fun showPhoneNavModeDialog() {
        val options = arrayOf(
            "侧栏模式 (左滑/双击课表空白处呼出)",
            "底栏模式 (底部常驻四栏导航)"
        )
        val currentMode = TimetableSettingHelper.getPhoneNavMode(activity)

        MaterialAlertDialogBuilder(activity)
            .setTitle("导航栏模式 (手机)")
            .setSingleChoiceItems(options, currentMode) { dialog, which ->
                TimetableSettingHelper.setPhoneNavMode(activity, which)
                activity.applyPhoneNavigationMode()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    fun updateReminderSubtitles() {
        val pb = activity.profileBinding ?: return

        val courseMins = CourseReminderManager.getCourseReminderAdvanceMinutes(activity)
        val courseMinsStr = CourseReminderManager.formatAdvanceMinutes(courseMins)
        pb.tvCourseReminderSubtitle.text = if (CourseReminderManager.isReminderEnabled(activity)) {
            "提前 $courseMinsStr · 点击修改"
        } else {
            "已关闭 · 点击可设置提前时长"
        }

        val examMins = CourseReminderManager.getExamReminderAdvanceMinutes(activity)
        val examMinsStr = CourseReminderManager.formatAdvanceMinutes(examMins)
        pb.tvExamReminderSubtitle.text = if (CourseReminderManager.isExamReminderEnabled(activity)) {
            "提前 $examMinsStr · 点击修改"
        } else {
            "已关闭 · 点击可设置提前时长"
        }

        val tcPrefs = TronClassPreferences.getInstance(activity)
        pb.tvTronClassDdl24hSubtitle.text = if (tcPrefs.isDdlReminder24hEnabled()) {
            "截止前 24 小时首轮预警"
        } else {
            "已关闭首轮预警"
        }

        val urgentHours = tcPrefs.getDdlReminderUrgentHours()
        pb.tvTronClassDdlUrgentSubtitle.text = if (tcPrefs.isDdlReminderUrgentEnabled()) {
            "提前 $urgentHours 小时 · 点击设置"
        } else {
            "已关闭 · 点击可设置提前时长"
        }

        val isMonitorEnabled = tcPrefs.isRollcallMonitorEnabled()
        pb.tvRollcallMonitorSubtitle.text = if (isMonitorEnabled) {
            "已开启 · 上课时驻留后台检测签到活动"
        } else {
            "已关闭 · 上课时驻留后台检测签到活动"
        }

        val isPopupEnabled = tcPrefs.isRollcallPopupEnabled()
        val hasOverlay = NotificationDiagnosticHelper.isOverlayPermissionGranted(activity)
        if (pb.switchRollcallPopup.isChecked != isPopupEnabled) {
            pb.switchRollcallPopup.isChecked = isPopupEnabled
        }
        pb.tvRollcallPopupSubtitle.text = if (isPopupEnabled) {
            if (hasOverlay) "已开启 · 亮屏并在桌面居中提醒"
            else "已开启 · 锁屏点亮提醒 (桌面展示需悬浮窗权限)"
        } else {
            "已关闭 · 仅通过通知栏提醒"
        }

        val powerfulEnabled = CourseReminderManager.isPowerfulReminderEnabled(activity)
        pb.tvPowerfulReminderSubtitle.text = if (powerfulEnabled) {
            "已开启高优先级闹钟 · 状态栏常驻 ⏰ 图标，准时提醒"
        } else {
            "标准模式 · 息屏较久时可能出现轻微延迟"
        }
    }

    fun showCourseReminderAdvanceDialog() {
        val options = arrayOf(
            "提前 5 分钟",
            "提前 10 分钟",
            "提前 15 分钟 (推荐)",
            "提前 20 分钟",
            "提前 30 分钟",
            "提前 45 分钟",
            "提前 1 小时"
        )
        val values = intArrayOf(5, 10, 15, 20, 30, 45, 60)
        val currentMins = CourseReminderManager.getCourseReminderAdvanceMinutes(activity)
        var selectedIdx = values.indexOf(currentMins).let { if (it >= 0) it else 2 }

        MaterialAlertDialogBuilder(activity)
            .setTitle("课前提醒时间")
            .setSingleChoiceItems(options, selectedIdx) { dialog, which ->
                val chosenMins = values[which]
                CourseReminderManager.setCourseReminderAdvanceMinutes(activity, chosenMins)
                updateReminderSubtitles()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    fun showExamReminderAdvanceDialog() {
        val options = arrayOf(
            "提前 15 分钟",
            "提前 30 分钟 (推荐)",
            "提前 45 分钟",
            "提前 1 小时",
            "提前 2 小时",
            "提前 3 小时",
            "提前 1 天 (24小时)"
        )
        val values = intArrayOf(15, 30, 45, 60, 120, 180, 1440)
        val currentMins = CourseReminderManager.getExamReminderAdvanceMinutes(activity)
        var selectedIdx = values.indexOf(currentMins).let { if (it >= 0) it else 1 }

        MaterialAlertDialogBuilder(activity)
            .setTitle("考前提醒时间")
            .setSingleChoiceItems(options, selectedIdx) { dialog, which ->
                val chosenMins = values[which]
                CourseReminderManager.setExamReminderAdvanceMinutes(activity, chosenMins)
                updateReminderSubtitles()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    fun showTronClassDdlUrgentAdvanceDialog() {
        val options = arrayOf(
            "提前 1 小时",
            "提前 2 小时 (推荐)",
            "提前 3 小时"
        )
        val values = intArrayOf(1, 2, 3)
        val tcPrefs = TronClassPreferences.getInstance(activity)
        val currentHours = tcPrefs.getDdlReminderUrgentHours()
        val selectedIdx = values.indexOf(currentHours).let { if (it >= 0) it else 1 }

        MaterialAlertDialogBuilder(activity)
            .setTitle("作业临期提醒时间")
            .setSingleChoiceItems(options, selectedIdx) { dialog, which ->
                val chosenHours = values[which]
                tcPrefs.setDdlReminderUrgentHours(chosenHours)
                updateReminderSubtitles()
                TronClassDdlScheduler.scheduleFromPreferences(activity)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    fun showNotificationSettingsDialog() {
        val bottomSheet = cn.edu.usst.jwgl.ui.common.NotificationDiagnosticBottomSheet()
        bottomSheet.show(activity.supportFragmentManager, "NotificationDiagnostic")
    }

    fun showAuthorDisclaimerDialog(allowDismiss: Boolean = false) {
        val existing = activity.supportFragmentManager.findFragmentByTag(AuthorDisclaimerBottomSheet.TAG) as? AuthorDisclaimerBottomSheet
        existing?.dismiss()
        val sheet = AuthorDisclaimerBottomSheet.newInstance(allowDismiss = allowDismiss).apply {
            onAgreedListener = {
                AuthPreferences(this@MainSettingsDialogController.activity).setDisclaimerAgreed(true)
            }
            onDisagreedListener = {
                this@MainSettingsDialogController.activity.finishAffinity()
            }
        }
        sheet.show(activity.supportFragmentManager, AuthorDisclaimerBottomSheet.TAG)
    }

    private var isSyncingConfig = false

    fun syncRemoteConfig(isManual: Boolean, force: Boolean = false) {
        if (isSyncingConfig) return
        if (!isManual && !force && !RemoteConfigManager.shouldPerformDailySync(activity)) {
            Log.d("MainActivity", "Daily sync already completed today (${RemoteConfigManager.getLastDailySyncDate(activity)}), skipping")
            return
        }

        isSyncingConfig = true
        val wasDailySyncPending = RemoteConfigManager.shouldPerformDailySync(activity)
        activity.lifecycleScope.launch {
            try {
                val result = RemoteConfigManager.fetchConfig(activity)
                result.onSuccess { config ->
                    RemoteConfigManager.markDailySyncCompleted(activity)
                    val semConfig = config.semesterConfig
                    activity.profileBinding?.let { pb ->
                        pb.tvAppVersion.text = "v${BuildConfig.VERSION_NAME}"
                        pb.tvSemesterConfigSummary.text = "${semConfig.currentSemester} · 第 1 周 ${semConfig.week1Monday}"
                    }

                    // Calibrate all local tables' start dates and weeks
                    val calibrated = RemoteConfigManager.calibrateTablesAndSync(activity, config)
                    if (calibrated) {
                        val allTables = db.tableDao.getAllTables()
                        val autoTarget = CourseUtils.findAutoScheduleTarget(allTables)
                        if (autoTarget != null) {
                            db.tableDao.setDefaultTable(autoTarget.table.id)
                            currentTable = autoTarget.table
                            currentWeek = autoTarget.week
                        }
                        activity.reloadTimetableFromDb()
                        Toast.makeText(activity, "已根据最新校历与调休安排自动校准课表", Toast.LENGTH_SHORT).show()
                    } else {
                        scheduleAdapter?.refreshAllFragments()
                    }

                    // Update reminders according to holidays & adjustments
                    CourseReminderManager.scheduleUpcomingReminders(activity)

                    if (RemoteConfigManager.isUpdateAvailable(BuildConfig.VERSION_CODE)) {
                        showUpdateDialog(config.appVersion, isManual = isManual)
                    } else if (isManual) {
                        Toast.makeText(activity, "当前已是最新版本，校历与调休配置已同步", Toast.LENGTH_SHORT).show()
                    } else if (wasDailySyncPending) {
                        // Daily first launch check: if there is an adjustment today, give a friendly reminder
                        val todayStr = RemoteConfigManager.getTodayDateString()
                        val todayAdjustments = RemoteConfigManager.getAdjustmentsForDate(todayStr)
                        if (todayAdjustments.isNotEmpty()) {
                            val adj = todayAdjustments.first()
                            val msg = if (adj.type == "HOLIDAY_OFF") "今日【${adj.name}】放假停课" else "今日调休: ${adj.remark}"
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }.onFailure { error ->
                    Log.e("MainActivity", "Remote config sync failed", error)
                    if (RemoteConfigManager.isUpdateAvailable(BuildConfig.VERSION_CODE) &&
                        RemoteConfigManager.getLatestVersion().forceUpdate
                    ) {
                        showUpdateDialog(RemoteConfigManager.getLatestVersion(), isManual = false)
                    } else if (isManual) {
                        val msg = if (error is com.google.gson.JsonSyntaxException) "云端配置文件格式错误(JSON语法)" else "同步云端配置失败: ${error.message ?: "请检查网络"}"
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                isSyncingConfig = false
            }
        }
    }

    fun showUpdateDialog(versionInfo: AppVersionInfo, isManual: Boolean = false) {
        UpdateDialogHelper.showUpdateDialog(activity, versionInfo, forceShow = isManual)
    }

    fun MaterialAlertDialogBuilder.safeShow() {
        if (!activity.isFinishing && !activity.isDestroyed) {
            try {
                show()
            } catch (e: Exception) {
                e.printStackTrace()
            }
}
}
}

package cn.edu.usst.jwgl.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.util.CourseReminderManager
import cn.edu.usst.jwgl.worker.RollcallMonitorScheduler
import cn.edu.usst.jwgl.worker.TronClassDdlScheduler
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            val pendingResult = goAsync()
            val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
                Log.e(TAG, "Unhandled exception in BootReceiver async processing", throwable)
                try {
                    pendingResult.finish()
                } catch (_: Exception) {
                }
            }

            CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler).launch {
                try {
                    // 1. Reschedule rolling 14-day course reminders
                    runIsolated("course_reminders") {
                        CourseReminderManager.scheduleUpcomingReminders(context)
                    }

                    // 2. Reschedule cached exam reminders (fixes missing exam reminders on device reboot)
                    runIsolated("exam_reminders") {
                        if (CourseReminderManager.isExamReminderEnabled(context)) {
                            val exams = DataCacheManager.getInstance(context).getAllCachedExams()
                            CourseReminderManager.scheduleExamReminders(context, exams)
                        }
                    }

                    // 3. Update home screen timetable widgets
                    runIsolated("widget_today") {
                        cn.edu.usst.jwgl.widget.TodayScheduleWidgetProvider.updateAllWidgets(context)
                    }
                    runIsolated("widget_next") {
                        cn.edu.usst.jwgl.widget.NextCourseWidgetProvider.updateAllWidgets(context)
                    }

                    // 4. Reschedule TronClass DDL reminders
                    runIsolated("tronclass_ddl") {
                        TronClassDdlScheduler.scheduleFromPreferences(context)
                    }

                    // 5. Reschedule TronClass classroom rollcall monitoring
                    runIsolated("rollcall_monitor") {
                        RollcallMonitorScheduler.scheduleFromPreferences(context)
                    }
                } finally {
                    try {
                        pendingResult.finish()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private inline fun runIsolated(stepName: String, block: () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "BootReceiver step failed: $stepName", e)
        }
    }
}

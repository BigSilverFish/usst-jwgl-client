package cn.edu.usst.jwgl.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.util.RollcallNotificationHelper
import cn.edu.usst.jwgl.util.RollcallScheduleHelper
import cn.edu.usst.jwgl.util.ScheduledClassSession
import cn.edu.usst.jwgl.worker.RollcallMonitorScheduler
import kotlinx.coroutines.*

class RollcallMonitorService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var pollJob: Job? = null

    private val tronClassClient by lazy { TronClassClient(this) }
    private val chaoXingClient by lazy { cn.edu.usst.jwgl.data.network.ChaoXingClient(this) }
    private val prefs by lazy { TronClassPreferences.getInstance(this) }

    @Volatile
    private var cachedChaoXingCourses: List<cn.edu.usst.jwgl.data.model.ChaoXingCourse> = emptyList()
    @Volatile
    private var lastChaoXingCourseFetchMs: Long = 0L

    companion object {
        private const val TAG = "RollcallMonitorService"
        const val ACTION_START = "cn.edu.usst.jwgl.action.START_MONITOR"
        const val ACTION_STOP = "cn.edu.usst.jwgl.action.STOP_MONITOR"
        const val ACTION_CHECK_NOW = "cn.edu.usst.jwgl.action.CHECK_NOW"

        private const val POLL_INTERVAL_MS = 20_000L // 20 秒轮询一次
        private const val CHAOXING_COURSE_CACHE_TTL_MS = 30 * 60 * 1000L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitoringAndSelf()
            return START_NOT_STICKY
        }

        // 校验开关与登录状态（畅课或超星任一已登录即可运行）
        if (!prefs.isRollcallMonitorEnabled() || (!prefs.isLoggedIn() && !chaoXingClient.isLoggedIn())) {
            Log.i(TAG, "Monitor disabled or not logged in, stopping service.")
            stopMonitoringAndSelf()
            return START_NOT_STICKY
        }

        val currentSession = RollcallScheduleHelper.getCurrentSession(this)
        if (currentSession == null) {
            Log.i(TAG, "Currently not in class. Scheduling next alarm and stopping service.")
            RollcallMonitorScheduler.scheduleNext(this)
            stopMonitoringAndSelf()
            return START_NOT_STICKY
        }

        // 处于上课时段，启动/保持前台服务常驻
        promoteToForeground(currentSession)

        // 启动轮询协程
        startPolling(currentSession)

        return START_STICKY
    }

    private fun promoteToForeground(session: ScheduledClassSession, statusHint: String? = null) {
        val notif = RollcallNotificationHelper.buildForegroundNotification(this, session, statusHint)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    RollcallNotificationHelper.NOTIFICATION_ID_FOREGROUND,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(RollcallNotificationHelper.NOTIFICATION_ID_FOREGROUND, notif)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to startForeground: ${e.message}", e)
        }
    }

    private fun updateForegroundNotification(session: ScheduledClassSession?, statusHint: String?) {
        val notif = RollcallNotificationHelper.buildForegroundNotification(this, session, statusHint)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(RollcallNotificationHelper.NOTIFICATION_ID_FOREGROUND, notif)
    }

    private fun startPolling(initialSession: ScheduledClassSession) {
        pollJob?.cancel()
        pollJob = serviceScope.launch {
            var activeSession: ScheduledClassSession? = initialSession

            while (isActive) {
                try {
                    val now = System.currentTimeMillis()
                    val session = RollcallScheduleHelper.getCurrentSession(this@RollcallMonitorService, now)
                    activeSession = session

                    if (session == null) {
                        // 当前课程及其缓冲区已结束
                        val nextSession = RollcallScheduleHelper.getNextUpcomingSessionToday(this@RollcallMonitorService, now)
                        val gapMinutes = if (nextSession != null) {
                            (nextSession.bufferStartTimeMillis - now) / (60 * 1000L)
                        } else 999L

                        if (nextSession != null && gapMinutes in 0..15) {
                            // 课间休息 <= 15 分钟，保持监听并更新前台常驻通知
                            updateForegroundNotification(nextSession, "课间休息中 · 即将进入【${nextSession.courseName}】")
                            delay(POLL_INTERVAL_MS)
                            continue
                        } else {
                            // 上课时段结束，安排下次闹钟并退出
                            Log.i(TAG, "Class session finished. Scheduling next alarm.")
                            RollcallMonitorScheduler.scheduleNext(this@RollcallMonitorService)
                            stopMonitoringAndSelf()
                            break
                        }
                    }

                    // 检查签到
                    checkRollcallsOnce(session)

                } catch (e: Exception) {
                    Log.w(TAG, "Error in rollcall monitor loop: ${e.message}", e)
                }

                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun checkRollcallsOnce(session: ScheduledClassSession) {
        if (prefs.isLoggedIn()) {
            checkTronClassRollcalls(session)
        }
        if (chaoXingClient.isLoggedIn()) {
            checkChaoXingLocationSigns(session)
        }
    }

    private suspend fun checkTronClassRollcalls(session: ScheduledClassSession) {
        val res = tronClassClient.fetchOngoingRollcalls()
        if (!res.isSuccess) {
            Log.d(TAG, "fetchOngoingRollcalls returned failure: ${res.exceptionOrNull()?.message}")
            return
        }

        val list = res.getOrDefault(emptyList())
        if (list.isEmpty()) return

        for (rollcall in list) {
            val rollcallId = rollcall.getEffectiveId()
            if (rollcallId <= 0L) continue

            // 判断是否已处理
            if (prefs.isRollcallHandled(rollcallId)) {
                continue
            }

            val normType = rollcall.getNormalizedType()
            val cName = rollcall.courseName ?: session.courseName

            // 仅监听提醒模式：标记已处理并通知用户手动签到
            prefs.markRollcallHandled(rollcallId)
            Log.i(TAG, "Notifying user for manual rollcall: id=$rollcallId, type=$normType")
            when (normType) {
                "number" -> RollcallNotificationHelper.notifyNumberRollcall(this, rollcallId, cName)
                "radar" -> {
                    val room = rollcall.classroom ?: session.room
                    RollcallNotificationHelper.notifyRadarResult(
                        context = this,
                        rollcallId = rollcallId,
                        courseName = cName,
                        building = null,
                        success = false,
                        message = "已检测到课堂雷达签到，点击手动使用定位签到",
                        classroom = room,
                        latitude = rollcall.latitude,
                        longitude = rollcall.longitude,
                        scope = rollcall.scope
                    )
                }
                "qr_code" -> RollcallNotificationHelper.notifyQrRollcall(this, rollcallId, cName)
                "self_registration" -> RollcallNotificationHelper.notifyGenericRollcall(
                    this,
                    rollcallId,
                    cName,
                    "自主签到"
                )
                else -> RollcallNotificationHelper.notifyGenericRollcall(
                    this,
                    rollcallId,
                    cName,
                    rollcall.getTypeDisplayName()
                )
            }
        }
    }

    /**
     * 轮询超星学习通进行中的“位置签到”，发现后发送提醒通知由用户手动完成。
     */
    private suspend fun checkChaoXingLocationSigns(session: ScheduledClassSession) {
        val now = System.currentTimeMillis()
        if (cachedChaoXingCourses.isEmpty() || now - lastChaoXingCourseFetchMs > CHAOXING_COURSE_CACHE_TTL_MS) {
            val fetched = chaoXingClient.fetchCourses().getOrNull()
            if (!fetched.isNullOrEmpty()) {
                cachedChaoXingCourses = fetched
                lastChaoXingCourseFetchMs = now
            }
        }
        if (cachedChaoXingCourses.isEmpty()) return

        val activePairs = chaoXingClient.fetchActiveSignsForCourses(cachedChaoXingCourses).getOrNull() ?: return
        val account = cn.edu.usst.jwgl.data.local.AuthPreferences(this).getStudentId()
        val store = cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(this, "chaoxing")

        for ((course, item) in activePairs) {
            if (item.resolvedSignTypeName != "位置签到") continue
            val activeId = item.id
            if (activeId <= 0L) continue
            if (prefs.isRollcallHandled(activeId)) continue
            if (account.isNotBlank() && store.state(account, activeId) != null) {
                prefs.markRollcallHandled(activeId)
                continue
            }

            prefs.markRollcallHandled(activeId)
            RollcallNotificationHelper.notifyGenericRollcall(
                this,
                activeId,
                course.courseName,
                "超星位置签到"
            )
        }
    }

    private fun stopMonitoringAndSelf() {
        pollJob?.cancel()
        pollJob = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        pollJob?.cancel()
        serviceScope.cancel()
        Log.i(TAG, "RollcallMonitorService destroyed.")
    }
}

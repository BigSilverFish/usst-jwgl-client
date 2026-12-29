package cn.edu.usst.livemedia.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import cn.edu.usst.livemedia.ui.FontScaleConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class GlobalSubtitleOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "live_media_global_overlay"
        private const val NOTIFICATION_ID = 41099
        private const val ACTION_START = "cn.edu.usst.livemedia.action.START_GLOBAL_OVERLAY"
        private const val ACTION_STOP = "cn.edu.usst.livemedia.action.STOP_GLOBAL_OVERLAY"

        fun canDrawOverlays(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(context)
            } else true
        }

        fun openOverlayPermissionSettings(context: Context) {
            Toast.makeText(context, "请授予「显示在其他应用上层」权限以开启全局滚动字幕浮窗", Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(intent)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, GlobalSubtitleOverlayService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GlobalSubtitleOverlayService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null
    private var windowManager: WindowManager? = null
    private var floatView: ScrollingSubtitleFloatView? = null
    private var windowLayoutParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!canDrawOverlays(this)) {
            openOverlayPermissionSettings(this)
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat(buildNotification())
        attachOverlayIfNeeded()
        LivePlaybackSessionHub.setGlobalOverlayRunning(true)
        return START_NOT_STICKY
    }

    private fun attachOverlayIfNeeded() {
        if (floatView != null) return
        val wm = windowManager ?: return
        val dm = resources.displayMetrics
        val widthPx = (dm.widthPixels * 0.90f).toInt().coerceAtMost((440 * dm.density).toInt())
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = (dm.heightPixels * 0.14f).toInt()
        }

        val view = ScrollingSubtitleFloatView(FontScaleConfig.wrapContext(this)).apply {
            setGlobalControlsEnabled(true)
            setCompactMode(false)
            onCueClick = { cue -> LivePlaybackSessionHub.requestSeek(cue.startMs) }
            onPlayPauseClick = { LivePlaybackSessionHub.requestTogglePlayPause() }
            onCloseClick = { stopSelf() }
            onDragDelta = { dx, dy ->
                val lp = this@GlobalSubtitleOverlayService.windowLayoutParams
                val v = floatView
                if (lp != null && v != null) {
                    lp.x += dx
                    lp.y = (lp.y + dy).coerceIn(0, dm.heightPixels - 120)
                    runCatching { wm.updateViewLayout(v, lp) }
                }
            }
        }

        runCatching {
            wm.addView(view, params)
            floatView = view
            windowLayoutParams = params
        }.onFailure {
            Toast.makeText(this, "添加全局悬浮窗失败: ${it.message}", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }

        collectorJob?.cancel()
        collectorJob = scope.launch {
            LivePlaybackSessionHub.overlayState.collect { st ->
                floatView?.updateState(st)
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, GlobalSubtitleOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this,
            10,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("USST 全局滚动字幕运行中")
            .setContentText("支持跨应用悬浮看字幕及后台听课")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "关闭浮窗", pendingStop)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "全局实时滚动字幕浮窗", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        collectorJob?.cancel()
        LivePlaybackSessionHub.setGlobalOverlayRunning(false)
        floatView?.let { v -> runCatching { windowManager?.removeViewImmediate(v) } }
        floatView = null
        windowLayoutParams = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        scope.cancel()
        super.onDestroy()
    }
}

package cn.edu.usst.livemedia.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import cn.edu.usst.livemedia.model.ExportKind
import cn.edu.usst.livemedia.model.ExportStatus
import cn.edu.usst.livemedia.model.ExportTaskState
import cn.edu.usst.livemedia.model.sanitizeFilename
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object LiveExportRepository {
    private val _state = MutableStateFlow(ExportTaskState())
    val state: StateFlow<ExportTaskState> = _state.asStateFlow()

    internal val stopRecordingSignal = AtomicBoolean(false)

    private var committing = false

    @Synchronized internal fun begin(newState: ExportTaskState) {
        committing = false
        _state.value = newState
    }

    @Synchronized internal fun updateState(newState: ExportTaskState): Boolean {
        val current = _state.value
        if (newState.taskId != current.taskId || current.status != ExportStatus.RUNNING) return false
        _state.value = newState
        return true
    }

    // Claim the file before publishing it. Cancellation and commit are mutually exclusive.
    @Synchronized internal fun beginCommit(taskId: String) {
        val current = _state.value
        if (current.taskId != taskId || current.status != ExportStatus.RUNNING || committing) {
            throw CancellationException("导出已取消")
        }
        committing = true
    }

    @Synchronized internal fun cancelRunning(): Boolean {
        if (committing) return false
        return updateState(_state.value.copy(status = ExportStatus.CANCELLED, detailMessage = "已取消导出"))
    }

    fun requestStopLiveRecording() {
        stopRecordingSignal.set(true)
    }

    @Synchronized fun resetIdle() {
        if (_state.value.status != ExportStatus.RUNNING) {
            _state.value = ExportTaskState()
        }
    }
}

class LiveExportService : Service() {

    companion object {
        private const val CHANNEL_ID = "live_media_export"
        private const val NOTIFICATION_ID = 41088
        private const val ACTION_START_EXPORT = "cn.edu.usst.livemedia.action.START_EXPORT"
        private const val ACTION_CANCEL_EXPORT = "cn.edu.usst.livemedia.action.CANCEL_EXPORT"
        private const val ACTION_STOP_RECORDING = "cn.edu.usst.livemedia.action.STOP_RECORDING"

        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_KIND = "extra_kind"
        private const val EXTRA_COOKIE = "extra_cookie"
        private const val EXTRA_REFERER = "extra_referer"

        fun startExport(
            context: Context,
            url: String,
            title: String,
            kind: ExportKind,
            cookie: String = "",
            referer: String = "https://live.usst.edu.cn/"
        ) {
            val intent = Intent(context, LiveExportService::class.java).apply {
                action = ACTION_START_EXPORT
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_KIND, kind.name)
                putExtra(EXTRA_COOKIE, cookie)
                putExtra(EXTRA_REFERER, referer)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopOrCancel(context: Context, kind: ExportKind?) {
            if (kind == ExportKind.FLV) {
                LiveExportRepository.requestStopLiveRecording()
            } else {
                val intent = Intent(context, LiveExportService::class.java).apply {
                    action = ACTION_CANCEL_EXPORT
                }
                context.startService(intent)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_EXPORT -> {
                if (LiveExportRepository.cancelRunning()) activeJob?.cancel()
                if (activeJob?.isActive != true) {
                    stopForegroundCompat()
                    stopSelf()
                }
            }

            ACTION_STOP_RECORDING -> {
                LiveExportRepository.requestStopLiveRecording()
            }

            ACTION_START_EXPORT -> {
                val url = intent.getStringExtra(EXTRA_URL).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "USST_Course" }
                val kind = runCatching {
                    ExportKind.valueOf(intent.getStringExtra(EXTRA_KIND).orEmpty())
                }.getOrDefault(ExportKind.MP4)
                val cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty()
                val referer = intent.getStringExtra(EXTRA_REFERER).orEmpty()

                if (url.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundCompat(buildNotification("准备导出", title, null, kind == ExportKind.FLV))
                launchExport(url, title, kind, cookie, referer)
            }
        }
        return START_NOT_STICKY
    }

    private fun launchExport(
        url: String,
        title: String,
        kind: ExportKind,
        cookie: String,
        referer: String
    ) {
        activeJob?.cancel()
        LiveExportRepository.stopRecordingSignal.set(false)
        val taskId = UUID.randomUUID().toString()
        val headers = buildMap {
            if (cookie.isNotBlank()) put("Cookie", cookie)
            if (referer.isNotBlank()) put("Referer", referer)
            put("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
        }

        LiveExportRepository.begin(
            ExportTaskState(
                taskId = taskId,
                title = title,
                kind = kind,
                status = ExportStatus.RUNNING,
                detailMessage = "正在连接媒体服务器..."
            )
        )

        activeJob = serviceScope.launch {
            var target: PendingMediaTarget? = null
            fun commit(file: PendingMediaTarget): SavedFileResult {
                ensureActive()
                LiveExportRepository.beginCommit(taskId)
                return file.commit()
            }
            try {
                val safeTitle = sanitizeFilename(title)
                val savedResult = when (kind) {
                    ExportKind.MP4 -> {
                        target = MediaStoreSaver.openTarget(this@LiveExportService, MediaBucket.VIDEO, "$safeTitle.mp4", "video/mp4")
                        downloadDirectMp4(okHttpClient, url, headers, target.outputStream) { pct, loaded, total ->
                            val detail = if (pct != null) {
                                "正在下载原画 MP4 ($pct% · ${formatMb(loaded)}/${formatMb(total)} MB)"
                            } else {
                                "正在下载原画 MP4 (${formatMb(loaded)} MB)..."
                            }
                            publishProgress(taskId, title, kind, pct, loaded, total, detail)
                        }
                        commit(target)
                    }

                    ExportKind.M4A -> {
                        target = MediaStoreSaver.openTarget(this@LiveExportService, MediaBucket.AUDIO, "$safeTitle.m4a", "audio/mp4")
                        val res = Mp4AudioExtractor.extractAudioM4aToStream(
                            client = okHttpClient,
                            url = url,
                            headers = headers,
                            output = target.outputStream
                        ) { prog ->
                            publishProgress(taskId, title, kind, prog.percent, prog.loadedBytes, prog.totalBytes, prog.message)
                        }
                        val saved = commit(target)
                        val summary = "音频已保存 (${formatMb(res.audioBytes)} MB · ${res.strategy} · 仅下 ${formatMb(res.downloadedBytes)} MB)"
                        val published = LiveExportRepository.updateState(
                            ExportTaskState(
                                taskId = taskId,
                                title = title,
                                kind = kind,
                                status = ExportStatus.COMPLETED,
                                progressPercent = 100,
                                bytesProcessed = res.audioBytes,
                                totalBytes = res.audioBytes,
                                detailMessage = "$summary -> ${saved.displayPath}",
                                outputUriString = saved.uri.toString()
                            )
                        )
                        if (published) showCompletionNotification("纯音频导出完成", "${saved.displayName} (${saved.displayPath})")
                        return@launch
                    }

                    ExportKind.FLV -> {
                        target = MediaStoreSaver.openTarget(this@LiveExportService, MediaBucket.VIDEO, "${safeTitle}_live.flv", "video/x-flv")
                        FlvLiveRecorder.recordToStream(
                            client = okHttpClient,
                            url = url,
                            headers = headers,
                            output = target.outputStream,
                            stopSignal = LiveExportRepository.stopRecordingSignal
                        ) { prog ->
                            val sec = prog.elapsedMs / 1000L
                            publishProgress(
                                taskId,
                                title,
                                kind,
                                null,
                                prog.bytesWritten,
                                0L,
                                "正在录制直播 FLV (${sec}s · ${formatMb(prog.bytesWritten)} MB)..."
                            )
                        }
                        commit(target)
                    }

                    ExportKind.HLS -> {
                        target = MediaStoreSaver.openTarget(this@LiveExportService, MediaBucket.VIDEO, "${safeTitle}_hls.mp4", "video/mp4")
                        HlsStreamExporter.exportToStream(okHttpClient, url, headers, target.outputStream) { pct, bytes, msg ->
                            publishProgress(taskId, title, kind, pct, bytes, 0L, msg)
                        }
                        commit(target)
                    }
                }

                val published = LiveExportRepository.updateState(
                    ExportTaskState(
                        taskId = taskId,
                        title = title,
                        kind = kind,
                        status = ExportStatus.COMPLETED,
                        progressPercent = 100,
                        detailMessage = "已保存至 ${savedResult.displayPath}",
                        outputUriString = savedResult.uri.toString()
                    )
                )
                if (published) showCompletionNotification("导出完成", "${savedResult.displayName} -> ${savedResult.displayPath}")
            } catch (_: CancellationException) {
                target?.abort()
                LiveExportRepository.updateState(
                    ExportTaskState(
                        taskId = taskId,
                        title = title,
                        kind = kind,
                        status = ExportStatus.CANCELLED,
                        detailMessage = "导出已取消"
                    )
                )
            } catch (t: Throwable) {
                target?.abort()
                val published = LiveExportRepository.updateState(
                    ExportTaskState(
                        taskId = taskId,
                        title = title,
                        kind = kind,
                        status = ExportStatus.FAILED,
                        detailMessage = t.message ?: "导出失败"
                    )
                )
                if (published) showCompletionNotification("导出失败", t.message ?: "未知错误")
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (LiveExportRepository.state.value.taskId == taskId) {
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun publishProgress(
        taskId: String,
        title: String,
        kind: ExportKind,
        percent: Int?,
        loaded: Long,
        total: Long,
        detail: String
    ) {
        val published = LiveExportRepository.updateState(
            ExportTaskState(
                taskId = taskId,
                title = title,
                kind = kind,
                status = ExportStatus.RUNNING,
                progressPercent = percent,
                bytesProcessed = loaded,
                totalBytes = total,
                detailMessage = detail
            )
        )
        if (!published) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(title, detail, percent, kind == ExportKind.FLV))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun buildNotification(
        title: String,
        content: String,
        percent: Int?,
        isLiveRecording: Boolean
    ): Notification {
        val actionIntent = Intent(this, LiveExportService::class.java).apply {
            action = if (isLiveRecording) ACTION_STOP_RECORDING else ACTION_CANCEL_EXPORT
        }
        val pendingAction = PendingIntent.getService(
            this,
            if (isLiveRecording) 2 else 1,
            actionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val actionLabel = if (isLiveRecording) "停止录制" else "取消"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (percent != null) setProgress(100, percent, false)
                else setProgress(0, 0, true)
            }
            .addAction(0, actionLabel, pendingAction)
            .build()
    }

    private fun showCompletionNotification(title: String, content: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(content)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID + 1, notif)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "课程录播与音频导出",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun formatMb(bytes: Long): String = String.format("%.1f", bytes / (1024.0 * 1024.0))

    override fun onDestroy() {
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}

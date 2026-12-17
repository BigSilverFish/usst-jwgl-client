package cn.edu.usst.jwgl.util

import android.content.Context
import android.os.Build
import cn.edu.usst.jwgl.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class RollcallDiagnosticLogStore(
    private val file: File,
    private val maxLines: Int = 120,
    private val dedupeWindowMs: Long = 60_000L
) {
    private val lock = Any()
    private var loaded = false
    private val buffer = ArrayDeque<String>()
    private var lastRadarDetail: String? = null
    private var lastRadarTimeMs: Long = 0L

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        val existing = runCatching {
            file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
        val tail = if (existing.size > maxLines) existing.takeLast(maxLines) else existing
        buffer.clear()
        buffer.addAll(tail)
    }

    private fun persistLocked() {
        file.parentFile?.mkdirs()
        val content = if (buffer.isEmpty()) "" else buffer.joinToString(separator = "\n", postfix = "\n")
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        tmpFile.writeText(content, Charsets.UTF_8)
        if (!tmpFile.renameTo(file)) {
            file.writeText(content, Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    fun record(event: String, detail: String, nowMs: Long = System.currentTimeMillis()) {
        val cleanEvent = event.replace("\r", " ").replace("\n", " ").trim().ifBlank { "INFO" }
        val cleanDetail = detail.replace("\r", " ").replace("\n", " ").trim()
            .let { if (it.length > 600) it.take(600) + "..." else it }
        synchronized(lock) {
            ensureLoadedLocked()
            if (cleanEvent == "RADAR_LIST" &&
                cleanDetail == lastRadarDetail &&
                (nowMs - lastRadarTimeMs) in 0L..dedupeWindowMs
            ) {
                return
            }
            if (cleanEvent == "RADAR_LIST") {
                lastRadarDetail = cleanDetail
                lastRadarTimeMs = nowMs
            }
            val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(nowMs))
            buffer.addLast("[$ts] [$cleanEvent] $cleanDetail")
            while (buffer.size > maxLines) {
                buffer.removeFirst()
            }
            persistLocked()
        }
    }

    fun lines(): List<String> = synchronized(lock) {
        ensureLoadedLocked()
        buffer.toList()
    }

    fun count(): Int = synchronized(lock) {
        ensureLoadedLocked()
        buffer.size
    }

    fun clear() {
        synchronized(lock) {
            loaded = true
            buffer.clear()
            lastRadarDetail = null
            lastRadarTimeMs = 0L
            if (file.exists()) {
                file.delete()
            }
        }
    }
}

object RollcallDiagnosticLogger {
    @Volatile
    private var store: RollcallDiagnosticLogStore? = null

    private fun getStore(context: Context): RollcallDiagnosticLogStore {
        store?.let { return it }
        return synchronized(this) {
            store ?: RollcallDiagnosticLogStore(
                File(context.applicationContext.filesDir, "rollcall_diagnostic.log")
            ).also { store = it }
        }
    }

    fun record(context: Context?, event: String, detail: String) {
        if (context == null) return
        runCatching { getStore(context).record(event, detail) }
    }

    fun entryCount(context: Context): Int =
        runCatching { getStore(context).count() }.getOrDefault(0)

    fun clear(context: Context) {
        runCatching { getStore(context).clear() }
    }

    fun exportText(context: Context): String {
        val entries = runCatching { getStore(context).lines() }.getOrDefault(emptyList())
        val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
        return buildString {
            appendLine("=== USST JWGL 签到诊断日志 ===")
            appendLine("AppVersion: ${BuildConfig.VERSION_NAME}")
            appendLine("AndroidSDK: ${Build.VERSION.SDK_INT}")
            appendLine("ExportedAt: $exportedAt")
            appendLine("Entries: ${entries.size}")
            appendLine("Note: 已脱敏，不含学号/姓名/坐标/Cookie/口令")
            appendLine("==================================")
            if (entries.isEmpty()) {
                appendLine("(暂无记录)")
            } else {
                entries.forEach { appendLine(it) }
            }
        }
    }

    fun writeExportFile(context: Context): File {
        val dir = File(context.applicationContext.cacheDir, "diagnostic_logs").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val outFile = File(dir, "rollcall_diagnostic_${ts}.txt")
        outFile.writeText(exportText(context), Charsets.UTF_8)
        return outFile
    }
}

package cn.edu.usst.jwgl.util

import android.content.Context
import android.os.Build
import cn.edu.usst.jwgl.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

enum class SelectionLogCategory(val label: String) {
    ALL("全部"),
    SESSION("会话"),
    SUBMIT_SWITCH("选退与换班"),
    ERROR_ONLY("仅异常")
}

internal class SelectionDiagnosticLogStore(
    private val file: File,
    private val maxLines: Int = 400,
    private val probeDedupeWindowMs: Long = 15_000L,
    private val flushDebounceMs: Long = 500L
) {
    private val lock = Any()
    private var loaded = false
    private var dirty = false
    private val buffer = ArrayDeque<String>()

    private var lastProbeDetail: String? = null
    private var lastProbeTimeMs: Long = 0L
    private var suppressedProbeCount: Int = 0

    private val flushExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "SelectionDiagLogFlush").apply { isDaemon = true }
    }
    private var pendingFlushTask: ScheduledFuture<*>? = null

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
        dirty = false
    }

    private fun scheduleFlushLocked() {
        pendingFlushTask?.cancel(false)
        pendingFlushTask = flushExecutor.schedule({
            synchronized(lock) {
                if (dirty) {
                    runCatching { persistLocked() }
                }
            }
        }, flushDebounceMs, TimeUnit.MILLISECONDS)
    }

    private fun appendLineLocked(nowMs: Long, event: String, detail: String) {
        val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(nowMs))
        buffer.addLast("[$ts] [$event] $detail")
        while (buffer.size > maxLines) {
            buffer.removeFirst()
        }
    }

    private fun flushSuppressedProbeLocked(nowMs: Long) {
        if (suppressedProbeCount > 0) {
            val prev = lastProbeDetail.orEmpty()
            appendLineLocked(nowMs, "PROBE_WAIT", "$prev（已折叠 $suppressedProbeCount 次相同等待）")
            suppressedProbeCount = 0
        }
    }

    fun record(
        event: String,
        detail: String,
        immediateFlush: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanEvent = event.replace("\r", " ").replace("\n", " ").trim().ifBlank { "INFO" }
        val cleanDetail = sanitizeDetail(detail)

        synchronized(lock) {
            ensureLoadedLocked()
            if (cleanEvent == "PROBE_WAIT") {
                if (cleanDetail == lastProbeDetail && (nowMs - lastProbeTimeMs) in 0L..probeDedupeWindowMs) {
                    suppressedProbeCount++
                    return
                }
                val suffix = if (suppressedProbeCount > 0) {
                    val count = suppressedProbeCount
                    suppressedProbeCount = 0
                    "（已折叠 $count 次相同等待）"
                } else {
                    ""
                }
                lastProbeDetail = cleanDetail
                lastProbeTimeMs = nowMs
                appendLineLocked(nowMs, cleanEvent, cleanDetail + suffix)
            } else {
                flushSuppressedProbeLocked(nowMs)
                appendLineLocked(nowMs, cleanEvent, cleanDetail)
            }

            if (immediateFlush || isCriticalEvent(cleanEvent) || flushDebounceMs <= 0L) {
                pendingFlushTask?.cancel(false)
                pendingFlushTask = null
                runCatching { persistLocked() }
            } else {
                dirty = true
                scheduleFlushLocked()
            }
        }
    }

    fun flushNow() {
        synchronized(lock) {
            ensureLoadedLocked()
            pendingFlushTask?.cancel(false)
            pendingFlushTask = null
            if (dirty) {
                runCatching { persistLocked() }
            }
        }
    }

    fun lines(): List<String> = synchronized(lock) {
        ensureLoadedLocked()
        if (dirty) {
            pendingFlushTask?.cancel(false)
            pendingFlushTask = null
            runCatching { persistLocked() }
        }
        buffer.toList()
    }

    fun count(): Int = synchronized(lock) {
        ensureLoadedLocked()
        buffer.size
    }

    fun clear() {
        synchronized(lock) {
            loaded = true
            dirty = false
            pendingFlushTask?.cancel(false)
            pendingFlushTask = null
            buffer.clear()
            lastProbeDetail = null
            lastProbeTimeMs = 0L
            suppressedProbeCount = 0
            if (file.exists()) {
                file.delete()
            }
        }
    }

    companion object {
        private val SENSITIVE_PAIR_REGEX = Regex(
            """(?i)(JSESSIONID|CASTGC|password|pwd|passwd|token|cookie)\s*([:=])\s*[^\s,;'"&]+"""
        )
        private val ERROR_KEYWORDS = listOf(
            "error", "fail", "warn", "失败", "超时", "异常", "繁忙", "掉线", "拦截", "回滚", "中止"
        )

        internal fun sanitizeDetail(raw: String): String {
            val flattened = raw.replace("\r", " ").replace("\n", " ").trim()
            val scrubbed = SENSITIVE_PAIR_REGEX.replace(flattened) { m ->
                "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]"
            }
            return if (scrubbed.length > 600) scrubbed.take(600) + "..." else scrubbed
        }

        internal fun isCriticalEvent(event: String): Boolean {
            val upper = event.uppercase(Locale.ROOT)
            return upper.startsWith("ALARM") ||
                upper.startsWith("SUBMIT") ||
                upper.startsWith("SWITCH") ||
                upper.startsWith("MANUAL") ||
                upper.startsWith("ERROR") ||
                upper.startsWith("SESSION_DROP") ||
                upper.contains("FAIL") ||
                upper.contains("WARN") ||
                upper.contains("ROLLBACK")
        }

        internal fun filterLines(lines: List<String>, category: SelectionLogCategory): List<String> = when (category) {
            SelectionLogCategory.ALL -> lines
            SelectionLogCategory.SESSION -> lines.filter { line ->
                line.contains("[SESSION")
            }
            SelectionLogCategory.SUBMIT_SWITCH -> lines.filter { line ->
                line.contains("[SUBMIT") || line.contains("[SWITCH") || line.contains("[MANUAL")
            }
            SelectionLogCategory.ERROR_ONLY -> lines.filter { line ->
                val lower = line.lowercase(Locale.ROOT)
                ERROR_KEYWORDS.any { lower.contains(it) }
            }
        }
    }
}

object SelectionDiagnosticLogger {
    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var store: SelectionDiagnosticLogStore? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
        }
    }

    private fun getStore(context: Context): SelectionDiagnosticLogStore {
        store?.let { return it }
        return synchronized(this) {
            store ?: SelectionDiagnosticLogStore(
                File(context.applicationContext.filesDir, "selection_diagnostic.log")
            ).also { store = it }
        }
    }

    fun record(context: Context?, event: String, detail: String, immediateFlush: Boolean = false) {
        if (context == null) return
        init(context)
        runCatching { getStore(context).record(event, detail, immediateFlush = immediateFlush) }
    }

    fun record(event: String, detail: String, immediateFlush: Boolean = false) {
        val ctx = appContext ?: return
        runCatching { getStore(ctx).record(event, detail, immediateFlush = immediateFlush) }
    }

    fun flush() {
        val ctx = appContext ?: return
        runCatching { getStore(ctx).flushNow() }
    }

    fun entryCount(context: Context): Int =
        runCatching { getStore(context).count() }.getOrDefault(0)

    fun clear(context: Context) {
        runCatching { getStore(context).clear() }
    }

    fun getLines(context: Context, category: SelectionLogCategory = SelectionLogCategory.ALL): List<String> {
        val all = runCatching { getStore(context).lines() }.getOrDefault(emptyList())
        return SelectionDiagnosticLogStore.filterLines(all, category)
    }

    fun exportText(context: Context, category: SelectionLogCategory = SelectionLogCategory.ALL): String {
        val entries = getLines(context, category)
        val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
        return buildString {
            appendLine("=== USST JWGL 选课诊断日志 ===")
            appendLine("AppVersion: ${BuildConfig.VERSION_NAME}")
            appendLine("AndroidSDK: ${Build.VERSION.SDK_INT}")
            appendLine("ExportedAt: $exportedAt")
            appendLine("Filter: ${category.label}")
            appendLine("Entries: ${entries.size}")
            appendLine("Note: 已脱敏，不含学号/姓名/密码/Cookie/CASTGC/JSESSIONID")
            appendLine("==================================")
            if (entries.isEmpty()) {
                appendLine("(暂无符合条件的记录)")
            } else {
                entries.forEach { appendLine(it) }
            }
        }
    }

    fun writeExportFile(context: Context, category: SelectionLogCategory = SelectionLogCategory.ALL): File {
        val dir = File(context.applicationContext.cacheDir, "diagnostic_logs").apply { mkdirs() }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val outFile = File(dir, "selection_diagnostic_${ts}.txt")
        outFile.writeText(exportText(context, category), Charsets.UTF_8)
        return outFile
    }
}

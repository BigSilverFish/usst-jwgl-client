package cn.edu.usst.livemedia.export

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

object FlvLiveRecorder {
    data class RecordProgress(
        val bytesWritten: Long,
        val elapsedMs: Long
    )

    suspend fun recordToStream(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        output: OutputStream,
        stopSignal: AtomicBoolean,
        onProgress: (RecordProgress) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (v.isNotBlank()) builder.header(k, v) }
        val startedAt = System.currentTimeMillis()
        var totalWritten = 0L
        var lastNotifyAt = 0L

        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("连接直播流失败 (HTTP ${resp.code})")
            }
            val input = resp.body?.byteStream() ?: throw IOException("直播流响应为空")
            val buf = ByteArray(64 * 1024)
            while (!stopSignal.get()) {
                coroutineContext.ensureActive()
                val read = input.read(buf)
                if (read == -1) break
                if (read > 0) {
                    output.write(buf, 0, read)
                    totalWritten += read
                    val now = System.currentTimeMillis()
                    if (now - lastNotifyAt >= 500L) {
                        lastNotifyAt = now
                        output.flush()
                        onProgress(RecordProgress(totalWritten, now - startedAt))
                    }
                }
            }
            output.flush()
        }
        onProgress(RecordProgress(totalWritten, System.currentTimeMillis() - startedAt))
        totalWritten
    }
}

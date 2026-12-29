package cn.edu.usst.livemedia.export

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream

internal suspend fun downloadDirectMp4(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String>,
    output: OutputStream,
    onProgress: (Int?, Long, Long) -> Unit
) = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url)
    headers.forEach { (k, v) -> if (v.isNotBlank()) builder.header(k, v) }
    val call = client.newCall(builder.build())
    // Keep the cancellation hook installed through the entire blocking response read.
    suspendCancellableCoroutine<Unit> { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        continuation.resumeWith(runCatching {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("下载失败 (HTTP ${response.code})")
                val body = response.body ?: throw IOException("响应体为空")
                val total = body.contentLength().coerceAtLeast(0L)
                val input = body.byteStream()
                val buf = ByteArray(64 * 1024)
                var loaded = 0L
                var lastNotify = 0L
                while (true) {
                    ensureActive()
                    val read = input.read(buf)
                    ensureActive()
                    if (read == -1) break
                    output.write(buf, 0, read)
                    loaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastNotify >= 300L) {
                        lastNotify = now
                        val pct = if (total > 0L) ((loaded * 100L) / total).toInt().coerceIn(0, 99) else null
                        onProgress(pct, loaded, total)
                    }
                }
                output.flush()
                ensureActive()
                onProgress(100, loaded, total)
            }
        })
    }
}

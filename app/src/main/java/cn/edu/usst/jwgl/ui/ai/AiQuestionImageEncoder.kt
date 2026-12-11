package cn.edu.usst.jwgl.ui.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.util.Log
import cn.edu.usst.jwgl.data.local.ChaoXingPreferences
import cn.edu.usst.jwgl.data.network.ChaoXingCourseDetailClient
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.ui.tronclass.TronClassImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fetches question/homework images (including authenticated TronClass / ChaoXing URLs),
 * normalizes size and alpha background, and encodes them as OpenAI-compatible Data URLs.
 */
object AiQuestionImageEncoder {

    suspend fun loadAsDataUrls(
        context: Context,
        imageUrls: List<String>,
        maxImages: Int = 4,
        maxEdgePx: Int = 1024
    ): List<String> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val result = ArrayList<String>()
        val candidates = imageUrls.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(maxImages)

        for (url in candidates) {
            if (url.startsWith("data:image/", ignoreCase = true)) {
                result.add(url)
                continue
            }
            val bitmap = fetchBitmapWithFallback(appContext, url, maxEdgePx)
            if (bitmap == null) {
                Log.w("AiQuestionImageEncoder", "Failed to load image host=${runCatching { Uri.parse(url).host }.getOrNull()}")
                continue
            }
            val encoded = encodeBitmapAsDataUrl(bitmap, maxEdgePx)
            if (encoded != null) {
                result.add(encoded)
            }
        }
        result
    }

    private suspend fun fetchBitmapWithFallback(
        appContext: Context,
        url: String,
        maxEdgePx: Int
    ): Bitmap? {
        val primary = runCatching {
            TronClassImageLoader.getOrFetchBitmap(appContext, url, targetWidth = maxEdgePx, targetHeight = maxEdgePx)
        }.getOrNull()
        if (primary != null) return primary

        val isCx = ChaoXingCourseDetailClient.isChaoXingMediaHost(url) ||
            url.contains("chaoxing.com", ignoreCase = true) ||
            url.contains("ananas", ignoreCase = true)
        if (!isCx) return null

        return runCatching {
            val client = TronClassClient(appContext).getOkHttpClient()
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Referer", ChaoXingCourseDetailClient.CHAOXING_REFERER)
                .header("User-Agent", ChaoXingCourseDetailClient.CHAOXING_USER_AGENT)
            val cookies = ChaoXingPreferences(appContext).getCookies()
            if (!cookies.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookies)
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.isEmpty()) return@use null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }.getOrNull()
    }

    suspend fun encodeContentUriAsDataUrl(
        context: Context,
        uri: Uri,
        maxEdgePx: Int = 1024
    ): String? = withContext(Dispatchers.IO) {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var total = 0
                val maxBytes = 12 * 1024 * 1024
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return@use null
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }
        }.getOrNull() ?: return@withContext null
        encodeBytesAsDataUrl(bytes, maxEdgePx)
    }

    internal fun encodeBytesAsDataUrl(bytes: ByteArray, maxEdgePx: Int = 1024): String? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxEdgePx * 2 || bounds.outHeight / sample > maxEdgePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return try {
            encodeBitmapAsDataUrl(bmp, maxEdgePx)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    internal fun encodeBitmapAsDataUrl(source: Bitmap, maxEdgePx: Int): String? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val maxDim = max(source.width, source.height)
        val scaled = if (maxDim > maxEdgePx) {
            val scale = maxEdgePx.toFloat() / maxDim.toFloat()
            val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, targetW, targetH, true)
        } else {
            source
        }

        val whiteBacked = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(whiteBacked)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled !== source && !scaled.isRecycled) {
            scaled.recycle()
        }

        val out = ByteArrayOutputStream()
        whiteBacked.compress(Bitmap.CompressFormat.JPEG, 85, out)
        var bytes = out.toByteArray()
        if (bytes.size > 450_000) {
            out.reset()
            whiteBacked.compress(Bitmap.CompressFormat.JPEG, 72, out)
            bytes = out.toByteArray()
        }
        whiteBacked.recycle()
        if (bytes.isEmpty()) return null

        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        Log.i("AiQuestionImageEncoder", "Loaded image: ${scaled.width}x${scaled.height} jpeg=${bytes.size}B")
        return "data:image/jpeg;base64,$b64"
    }
}

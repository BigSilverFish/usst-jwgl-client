package cn.edu.usst.livemedia.export

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext

object HlsStreamExporter {
    data class KeyInfo(
        val method: String,
        val uri: String?,
        val iv: ByteArray
    )

    data class MediaSegment(
        val index: Int,
        val url: String,
        val key: KeyInfo?
    )

    data class MediaPlaylist(
        val initMapUrl: String?,
        val segments: List<MediaSegment>
    )

    fun isMasterPlaylist(text: String): Boolean = text.contains("#EXT-X-STREAM-INF")

    private fun parseAttributes(attrLine: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val regex = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")
        regex.findAll(attrLine).forEach { m ->
            val key = m.groupValues[1]
            val valStr = m.groupValues[3].ifEmpty { m.groupValues[2] }
            map[key] = valStr
        }
        return map
    }

    private fun resolveUrl(ref: String, baseUrl: String): String {
        val base = baseUrl.toHttpUrlOrNull() ?: return ref
        return base.resolve(ref)?.toString() ?: ref
    }

    fun sequenceToIvBytes(sequence: Int): ByteArray {
        val out = ByteArray(16)
        var seq = sequence.coerceAtLeast(0).toLong()
        for (i in 15 downTo 8) {
            out[i] = (seq and 0xFFL).toByte()
            seq = seq ushr 8
        }
        return out
    }

    fun parseHexIv(ivStr: String): ByteArray {
        val clean = ivStr.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0')
        val out = ByteArray(16)
        for (i in 0 until 16) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
        return out
    }

    fun pickBestVariantUrl(masterText: String, baseUrl: String): String? {
        val lines = masterText.replace("\r\n", "\n").replace("\r", "\n")
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        var bestBw = -1L
        var bestUrl: String? = null
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.removePrefix("#EXT-X-STREAM-INF:"))
                val bw = (attrs["BANDWIDTH"] ?: attrs["AVERAGE-BANDWIDTH"] ?: "0").toLongOrNull() ?: 0L
                val next = lines.getOrNull(i + 1)
                if (next != null && !next.startsWith("#")) {
                    val resolved = resolveUrl(next, baseUrl)
                    if (bw >= bestBw) {
                        bestBw = bw
                        bestUrl = resolved
                    }
                    i += 2
                    continue
                }
            }
            i++
        }
        return bestUrl
    }

    fun parseMediaPlaylist(text: String, baseUrl: String): MediaPlaylist {
        val lines = text.replace("\r\n", "\n").replace("\r", "\n")
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        var mediaSequence = 0
        var initMapUrl: String? = null
        var curMethod = "NONE"
        var curKeyUri: String? = null
        var curIvHex: String? = null
        val segments = mutableListOf<MediaSegment>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.removePrefix("#EXT-X-MEDIA-SEQUENCE:").trim().toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-MAP:"))
                    attrs["URI"]?.let { initMapUrl = resolveUrl(it, baseUrl) }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-KEY:"))
                    curMethod = (attrs["METHOD"] ?: "NONE").uppercase()
                    if (curMethod == "NONE") {
                        curKeyUri = null
                        curIvHex = null
                    } else {
                        curKeyUri = attrs["URI"]?.let { resolveUrl(it, baseUrl) }
                        curIvHex = attrs["IV"]
                    }
                }
                !line.startsWith("#") -> {
                    val seq = mediaSequence + segments.size
                    val key = if (curMethod != "NONE" && curKeyUri != null) {
                        KeyInfo(
                            method = curMethod,
                            uri = curKeyUri,
                            iv = curIvHex?.let(::parseHexIv) ?: sequenceToIvBytes(seq)
                        )
                    } else null
                    segments.add(MediaSegment(segments.size, resolveUrl(line, baseUrl), key))
                }
            }
        }
        return MediaPlaylist(initMapUrl, segments)
    }

    private fun fetchBytes(client: OkHttpClient, url: String, headers: Map<String, String>): ByteArray {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (v.isNotBlank()) builder.header(k, v) }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HLS 请求失败 (HTTP ${resp.code}): $url")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    suspend fun exportToStream(
        client: OkHttpClient,
        m3u8Url: String,
        headers: Map<String, String>,
        output: OutputStream,
        onProgress: (percent: Int, writtenBytes: Long, message: String) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        var playlistUrl = m3u8Url
        var text = String(fetchBytes(client, playlistUrl, headers))
        if (isMasterPlaylist(text)) {
            playlistUrl = pickBestVariantUrl(text, playlistUrl) ?: throw IOException("Master M3U8 未包含可用清晰度")
            text = String(fetchBytes(client, playlistUrl, headers))
        }
        val parsed = parseMediaPlaylist(text, playlistUrl)
        if (parsed.segments.isEmpty()) throw IOException("M3U8 列表未包含媒体分片")

        var totalWritten = 0L
        parsed.initMapUrl?.let { mapUrl ->
            val initBytes = fetchBytes(client, mapUrl, headers)
            output.write(initBytes)
            totalWritten += initBytes.size
        }

        val keyCache = HashMap<String, ByteArray>()
        val totalSegs = parsed.segments.size
        for ((idx, seg) in parsed.segments.withIndex()) {
            coroutineContext.ensureActive()
            var segBytes = fetchBytes(client, seg.url, headers)
            val key = seg.key
            if (key != null && key.method == "AES-128" && key.uri != null) {
                val rawKey = keyCache.getOrPut(key.uri) { fetchBytes(client, key.uri, headers) }
                if (rawKey.size == 16) {
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey, "AES"), IvParameterSpec(key.iv))
                    segBytes = cipher.doFinal(segBytes)
                }
            }
            output.write(segBytes)
            totalWritten += segBytes.size
            val pct = (((idx + 1) * 100) / totalSegs).coerceIn(0, 99)
            onProgress(pct, totalWritten, "正在合并 HLS 分片 (${idx + 1}/$totalSegs)...")
        }
        output.flush()
        totalWritten
    }
}

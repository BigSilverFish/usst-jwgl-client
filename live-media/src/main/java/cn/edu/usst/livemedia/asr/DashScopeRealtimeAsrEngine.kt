package cn.edu.usst.livemedia.asr

import android.util.Base64
import cn.edu.usst.livemedia.model.AsrSettings
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.subtitle.PcmVadSegmenter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DashScopeRealtimeAsrEngine(
    private val settings: AsrSettings,
    private val httpClient: OkHttpClient = defaultClient()
) : AsrEngine {

    companion object {
        private const val DEFAULT_WS_URL = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    override val displayName: String = "阿里云百炼 Realtime (${settings.model})"

    private var activeWs: WebSocket? = null
    private var activeListener: RealtimeAsrListener? = null
    private val closed = AtomicBoolean(true)
    private val eventSeq = AtomicInteger(1)
    private val pcmAccum = ByteArrayOutputStream()
    private val pcmLock = Any()
    private var sessionStartMs = 0L
    private var segmentStartMs = 0L
    private var lastPreview = ""

    private fun buildWsEndpoint(): String {
        val model = settings.model.trim().ifEmpty { "qwen3-asr-flash-realtime" }
        val raw = settings.endpoint.trim().let {
            if (it.startsWith("ws://", ignoreCase = true) || it.startsWith("wss://", ignoreCase = true)) it
            else DEFAULT_WS_URL
        }
        val check = EndpointSecurityValidator.validate(raw)
        if (!check.isValid) {
            throw IOException(check.errorMessage ?: "无效的百炼 WebSocket 地址")
        }
        if (settings.apiKey.isBlank()) {
            throw IOException("阿里云百炼模式必须填写 API Key (sk-...)")
        }
        val httpEquivalent = check.normalizedUrl
            .replaceFirst(Regex("^wss://", RegexOption.IGNORE_CASE), "https://")
            .replaceFirst(Regex("^ws://", RegexOption.IGNORE_CASE), "http://")
        val parsed = httpEquivalent.toHttpUrlOrNull() ?: return "$DEFAULT_WS_URL?model=$model"
        val updated = parsed.newBuilder().setQueryParameter("model", model).build().toString()
        val wsPrefix = if (check.normalizedUrl.startsWith("wss://", ignoreCase = true)) "wss://" else "ws://"
        return updated.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), wsPrefix)
    }

    private fun nextEventId(): String = "evt_${System.currentTimeMillis()}_${eventSeq.getAndIncrement()}"

    private fun buildSessionUpdateJson(): String {
        val langCode = settings.language.trim().let {
            if (it.isNotEmpty() && !it.equals("auto", ignoreCase = true)) {
                it.substringBefore('-').lowercase()
            } else ""
        }
        val transcriptionObj = JSONObject().apply {
            if (langCode.isNotEmpty()) put("language", langCode)
        }
        val turnObj = JSONObject().apply {
            put("type", "server_vad")
            put("threshold", 0.2)
            put("silence_duration_ms", 400)
        }
        val sessionObj = JSONObject().apply {
            put("input_audio_format", "pcm")
            put("sample_rate", 16000)
            put("input_audio_transcription", transcriptionObj)
            put("turn_detection", turnObj)
        }
        return JSONObject().apply {
            put("event_id", nextEventId())
            put("type", "session.update")
            put("session", sessionObj)
        }.toString()
    }

    override suspend fun startRealtimeSession(listener: RealtimeAsrListener) {
        val url = buildWsEndpoint()
        val apiKey = settings.apiKey.trim()
        closed.set(false)
        activeListener = listener
        sessionStartMs = System.currentTimeMillis()
        segmentStartMs = 0L
        lastPreview = ""
        synchronized(pcmLock) { pcmAccum.reset() }

        listener.onStatus("正在连接阿里云百炼 ${settings.model} 实时流...")
        val ready = CompletableDeferred<Unit>()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("OpenAI-Beta", "realtime=v1")
            .build()

        activeWs = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(buildSessionUpdateJson())
                listener.onStatus("Qwen3-ASR Realtime 实时字幕已就绪 (${settings.model})")
                if (!ready.isCompleted) ready.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val data = JSONObject(text)
                    val evType = data.optString("type")
                    when (evType) {
                        "error" -> {
                            val msg = data.optJSONObject("error")?.optString("message")
                                ?: data.optString("message").ifBlank { "服务端返回错误" }
                            listener.onError(msg)
                        }

                        "conversation.item.input_audio_transcription.text",
                        "conversation.item.input_audio_transcription.delta" -> {
                            val combined = (data.optString("text") + data.optString("stash"))
                                .ifBlank { data.optString("delta") }
                                .trim()
                            if (combined.isNotEmpty()) {
                                lastPreview = combined
                                listener.onInterim(combined, segmentStartMs)
                            }
                        }

                        "conversation.item.input_audio_transcription.completed" -> {
                            val nowMs = System.currentTimeMillis() - sessionStartMs
                            val finalTxt = data.optString("transcript").trim().ifEmpty { lastPreview }
                            if (finalTxt.isNotEmpty()) {
                                listener.onFinal(
                                    TranscriptCue(
                                        id = UUID.randomUUID().toString(),
                                        startMs = segmentStartMs,
                                        endMs = maxOf(segmentStartMs, nowMs),
                                        text = finalTxt,
                                        source = "qwen3-asr-realtime"
                                    )
                                )
                            }
                            lastPreview = ""
                            segmentStartMs = nowMs
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = "阿里云百炼连接失败: ${t.message ?: response?.message ?: "网络异常"}"
                if (!ready.isCompleted) ready.completeExceptionally(IOException(msg))
                if (!closed.get()) listener.onError(msg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!closed.get()) listener.onError("阿里云百炼连接已关闭 ($code)")
            }
        })

        withTimeout(7500L) { ready.await() }
    }

    override fun pushPcm16(pcm16: ShortArray) {
        if (closed.get() || pcm16.isEmpty()) return
        synchronized(pcmLock) {
            val bb = ByteBuffer.allocate(pcm16.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in pcm16) bb.putShort(s)
            pcmAccum.write(bb.array())
            if (pcmAccum.size() >= 3200) {
                flushLocked()
            }
        }
    }

    private fun flushLocked() {
        val ws = activeWs ?: return
        if (pcmAccum.size() == 0) return
        val raw = pcmAccum.toByteArray()
        pcmAccum.reset()
        val b64 = Base64.encodeToString(raw, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("event_id", nextEventId())
            put("type", "input_audio_buffer.append")
            put("audio", b64)
        }.toString()
        ws.send(payload)
    }

    override suspend fun stopRealtimeSession() {
        closed.set(true)
        synchronized(pcmLock) { flushLocked() }
        runCatching {
            activeWs?.send(JSONObject().apply {
                put("event_id", nextEventId())
                put("type", "session.finish")
            }.toString())
            activeWs?.close(1000, "done")
        }
        activeWs = null
        activeListener = null
    }

    override suspend fun transcribeWav(wavBytes: ByteArray, fileName: String, prompt: String): String =
        withContext(Dispatchers.IO) {
            val pcmOffset = if (wavBytes.size > 44 && String(wavBytes, 0, 4) == "RIFF") 44 else 0
            val pcmLen = wavBytes.size - pcmOffset
            if (pcmLen <= 0) return@withContext ""
            val url = buildWsEndpoint()
            val apiKey = settings.apiKey.trim()

            val doneDeferred = CompletableDeferred<String>()
            val transcriptParts = mutableListOf<String>()
            val wsClosed = AtomicBoolean(false)
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("OpenAI-Beta", "realtime=v1")
                .build()

            val ws = httpClient.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(buildSessionUpdateJson())
                    val chunkBytes = 16000
                    var cursor = pcmOffset
                    while (cursor < wavBytes.size) {
                        val end = minOf(wavBytes.size, cursor + chunkBytes)
                        val b64 = Base64.encodeToString(wavBytes, cursor, end - cursor, Base64.NO_WRAP)
                        webSocket.send(
                            JSONObject().apply {
                                put("event_id", nextEventId())
                                put("type", "input_audio_buffer.append")
                                put("audio", b64)
                            }.toString()
                        )
                        cursor = end
                    }
                    // Append 500ms trailing silence so server VAD finalizes the utterance cleanly
                    val silence = ByteArray(16000)
                    webSocket.send(
                        JSONObject().apply {
                            put("event_id", nextEventId())
                            put("type", "input_audio_buffer.append")
                            put("audio", Base64.encodeToString(silence, Base64.NO_WRAP))
                        }.toString()
                    )
                    webSocket.send(
                        JSONObject().apply {
                            put("event_id", nextEventId())
                            put("type", "session.finish")
                        }.toString()
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val data = JSONObject(text)
                        when (data.optString("type")) {
                            "conversation.item.input_audio_transcription.completed" -> {
                                val t = data.optString("transcript").trim()
                                if (t.isNotEmpty()) transcriptParts.add(t)
                            }
                            "session.finished" -> {
                                if (!doneDeferred.isCompleted) {
                                    doneDeferred.complete(transcriptParts.joinToString(" ").trim())
                                }
                            }
                            "error" -> {
                                val msg = data.optJSONObject("error")?.optString("message")
                                    ?: data.optString("message").ifBlank { "百炼离线段落识别出错" }
                                if (!doneDeferred.isCompleted) doneDeferred.completeExceptionally(IOException(msg))
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!doneDeferred.isCompleted) {
                        doneDeferred.completeExceptionally(IOException(t.message ?: "百炼连接失败"))
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    wsClosed.set(true)
                    if (!doneDeferred.isCompleted) {
                        doneDeferred.complete(transcriptParts.joinToString(" ").trim())
                    }
                }
            })

            try {
                withTimeout(25000L) { doneDeferred.await() }
            } finally {
                if (!wsClosed.get()) runCatching { ws.close(1000, "finish") }
            }
        }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val dummyListener = object : RealtimeAsrListener {}
            startRealtimeSession(dummyListener)
            pushPcm16(ShortArray(1600))
            stopRealtimeSession()
            "阿里云百炼 WebSocket 鉴权与握手成功 (${settings.model})"
        }
    }
}

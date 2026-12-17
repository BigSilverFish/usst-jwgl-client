package cn.edu.usst.livemedia.asr

import cn.edu.usst.livemedia.model.AsrSettings
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.subtitle.PcmVadSegmenter
import cn.edu.usst.livemedia.subtitle.TranscriptSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OpenAiCompatibleAsrEngine(
    private val settings: AsrSettings,
    private val httpClient: OkHttpClient = defaultClient()
) : AsrEngine {

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // Keep idle pool shorter than Uvicorn/vLLM's 5s keep-alive to avoid half-open socket stalls over adb reverse
            .connectionPool(ConnectionPool(4, 3, TimeUnit.SECONDS))
            .build()
    }

    override val displayName: String = "OpenAI 兼容 (${settings.model})"

    private var rtScope: CoroutineScope? = null
    private var rtListener: RealtimeAsrListener? = null
    private var rtVad: PcmVadSegmenter.EnergyVadChunker? = null
    private val rtClosed = AtomicBoolean(true)
    private val rtSendMutex = Mutex()
    private var rtStartMs = 0L

    private fun validateEndpoint(): String {
        val check = EndpointSecurityValidator.validate(settings.endpoint)
        if (!check.isValid) {
            throw NonRetryableAsrException(check.errorMessage ?: "无效的识别接口地址")
        }
        if (!check.isPrivateOrLoopback && settings.apiKey.isBlank()) {
            throw NonRetryableAsrException("云端接口需要填写 API Key（局域网 vLLM 可留空）")
        }
        return check.normalizedUrl
    }

    override suspend fun transcribeWav(wavBytes: ByteArray, fileName: String, prompt: String): String =
        withContext(Dispatchers.IO) {
            val endpoint = validateEndpoint()
            val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    fileName,
                    wavBytes.toRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("response_format", "json")
                .addFormDataPart("temperature", "0")

            if (settings.model.isNotBlank()) {
                bodyBuilder.addFormDataPart("model", settings.model.trim())
            }
            val lang = settings.language.trim()
            if (lang.isNotBlank() && !lang.equals("auto", ignoreCase = true)) {
                bodyBuilder.addFormDataPart("language", lang.substringBefore('-').lowercase())
            }
            val effectivePrompt = prompt.ifBlank { settings.hotwords }.trim()
            if (effectivePrompt.isNotBlank()) {
                bodyBuilder.addFormDataPart("prompt", effectivePrompt.take(400))
            }

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(bodyBuilder.build())
            if (settings.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${settings.apiKey.trim()}")
            }

            try {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val detail = extractErrorMessage(raw)
                        val msg = "ASR 请求失败 (HTTP ${resp.code}): $detail"
                        if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) {
                            throw NonRetryableAsrException(msg)
                        }
                        throw IOException(msg)
                    }
                    parseTranscriptResponse(raw)
                }
            } catch (e: SocketTimeoutException) {
                throw IOException("ASR 推理响应超时（单段超过 120s 或 USB/Wi-Fi 转发中断）: ${e.message}", e)
            }
        }

    override suspend fun startRealtimeSession(listener: RealtimeAsrListener) {
        val endpoint = validateEndpoint()
        val isLocal = EndpointSecurityValidator.validate(endpoint).isPrivateOrLoopback
        rtScope?.cancel()
        rtScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        rtListener = listener
        rtStartMs = System.currentTimeMillis()
        rtVad = PcmVadSegmenter.EnergyVadChunker(
            sampleRate = 16000,
            rmsThreshold = 0.01,
            adaptiveNoiseFloor = true,
            minSpeechMs = 350,
            silenceHangoverMs = 450,
            maxChunkMs = 6500,
            preRollMs = 250
        )
        rtClosed.set(false)
        val label = if (isLocal) "局域网 GPU VAD 实时识别已就绪" else "VAD 实时分段识别已就绪"
        listener.onStatus("$label (${settings.model})")
    }

    override fun pushPcm16(pcm16: ShortArray) {
        if (rtClosed.get() || pcm16.isEmpty()) return
        val vad = rtVad ?: return
        val elapsed = System.currentTimeMillis() - rtStartMs
        val segments = vad.push(pcm16, elapsed)
        for (seg in segments) {
            enqueueRealtimeSegment(seg)
        }
    }

    private fun enqueueRealtimeSegment(seg: PcmVadSegmenter.SpeechSegment) {
        val scope = rtScope ?: return
        scope.launch {
            rtSendMutex.withLock {
                if (rtClosed.get()) return@withLock
                try {
                    rtListener?.onInterim("正在识别语音段...", seg.startMs)
                    val wav = PcmVadSegmenter.encodeWavFromInt16(seg.pcm, 16000)
                    val rtPrompt = TranscriptSanitizer.buildAsrPrompt("", settings.hotwords)
                    val rawText = transcribeWav(wav, "live_seg.wav", rtPrompt)
                    val text = TranscriptSanitizer.cleanAsrText(rawText, seg.endMs - seg.startMs, rtPrompt)
                    if (text.isNotBlank()) {
                        rtListener?.onFinal(
                            TranscriptCue(
                                id = UUID.randomUUID().toString(),
                                startMs = seg.startMs,
                                endMs = seg.endMs,
                                text = text,
                                source = "openai-vad"
                            )
                        )
                    } else {
                        rtListener?.onInterim("", seg.endMs)
                    }
                } catch (t: Throwable) {
                    if (!rtClosed.get()) {
                        rtListener?.onError(t.message ?: "实时识别请求失败")
                    }
                }
            }
        }
    }

    override suspend fun stopRealtimeSession() {
        val vad = rtVad
        if (vad != null && !rtClosed.get()) {
            val flushed = vad.flush(System.currentTimeMillis() - rtStartMs)
            if (flushed != null) {
                rtSendMutex.withLock {
                    runCatching {
                        val wav = PcmVadSegmenter.encodeWavFromInt16(flushed.pcm, 16000)
                        val rtPrompt = TranscriptSanitizer.buildAsrPrompt("", settings.hotwords)
                        val rawText = transcribeWav(wav, "live_flush.wav", rtPrompt)
                        val text = TranscriptSanitizer.cleanAsrText(rawText, flushed.endMs - flushed.startMs, rtPrompt)
                        if (text.isNotBlank()) {
                            rtListener?.onFinal(
                                TranscriptCue(
                                    id = UUID.randomUUID().toString(),
                                    startMs = flushed.startMs,
                                    endMs = flushed.endMs,
                                    text = text,
                                    source = "openai-vad"
                                )
                            )
                        }
                    }
                }
            }
        }
        rtClosed.set(true)
        rtScope?.cancel()
        rtScope = null
        rtVad = null
        rtListener = null
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = validateEndpoint()
            val silentPcm = ShortArray(8000) // 0.5s silence WAV
            val wav = PcmVadSegmenter.encodeWavFromInt16(silentPcm, 16000)
            transcribeWav(wav, "probe.wav")
            "连接成功 ($endpoint)"
        }
    }

    private fun parseTranscriptResponse(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("{")) return trimmed
        return try {
            val json = JSONObject(trimmed)
            when {
                json.has("text") -> json.optString("text").trim()
                json.has("transcript") -> json.optString("transcript").trim()
                json.has("result") -> json.optString("result").trim()
                else -> ""
            }
        } catch (_: Throwable) {
            trimmed
        }
    }

    private fun extractErrorMessage(raw: String): String {
        return try {
            val json = JSONObject(raw)
            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
                ?: raw.take(180)
        } catch (_: Throwable) {
            raw.take(180).ifBlank { "未知服务错误" }
        }
    }
}

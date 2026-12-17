package cn.edu.usst.livemedia.asr

import cn.edu.usst.livemedia.model.TranscriptCue
import java.io.IOException

class NonRetryableAsrException(message: String, cause: Throwable? = null) : IOException(message, cause)

interface RealtimeAsrListener {
    fun onStatus(status: String) {}
    fun onInterim(text: String, startMs: Long) {}
    fun onFinal(cue: TranscriptCue) {}
    fun onError(message: String) {}
}

interface AsrEngine {
    val displayName: String

    suspend fun transcribeWav(wavBytes: ByteArray, fileName: String = "segment.wav", prompt: String = ""): String

    suspend fun startRealtimeSession(listener: RealtimeAsrListener)

    fun pushPcm16(pcm16: ShortArray)

    suspend fun stopRealtimeSession()

    suspend fun testConnection(): Result<String>
}

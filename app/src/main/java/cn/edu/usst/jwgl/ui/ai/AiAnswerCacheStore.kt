package cn.edu.usst.jwgl.ui.ai

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

class AiAnswerCacheStore internal constructor(account: String?, filesDir: File) {
    constructor(context: Context) : this(aiAccountKey(context), context.applicationContext.filesDir)

    data class CacheEntry(
        val key: String,
        val answer: String,
        val updatedAtMs: Long
    )

    private val cacheFile = account?.let { File(filesDir, "ai_question_cache_$it.json") }
    private var memoryOnly = emptyList<CacheEntry>()
    private val gson = Gson()
    private val lock = Any()

    companion object {
        private const val MAX_ENTRIES = 80
    }

    fun makeKey(questionKey: String, mode: AiTutorMode, model: String): String =
        "$questionKey|${mode.name}|${model.trim()}"

    fun get(cacheKey: String): String? {
        synchronized(lock) {
            val entries = loadLocked()
            return entries.firstOrNull { it.key == cacheKey }?.answer
        }
    }

    fun put(cacheKey: String, answer: String) {
        if (cacheKey.isBlank() || answer.isBlank()) return
        synchronized(lock) {
            val entries = loadLocked().filterNot { it.key == cacheKey }.toMutableList()
            entries.add(0, CacheEntry(key = cacheKey, answer = answer, updatedAtMs = System.currentTimeMillis()))
            while (entries.size > MAX_ENTRIES) {
                entries.removeAt(entries.lastIndex)
            }
            val file = cacheFile
            if (file == null) memoryOnly = entries
            else runCatching { file.writeText(gson.toJson(entries), Charsets.UTF_8) }
        }
    }

    private fun loadLocked(): List<CacheEntry> {
        val file = cacheFile ?: return memoryOnly
        if (!file.exists()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<CacheEntry>>() {}.type
            gson.fromJson<List<CacheEntry>>(file.readText(Charsets.UTF_8), type).orEmpty()
        }.getOrDefault(emptyList())
    }
}

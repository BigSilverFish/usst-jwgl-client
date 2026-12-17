package cn.edu.usst.livemedia.subtitle

import android.content.Context
import cn.edu.usst.livemedia.model.TranscriptCue
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest

class SubtitleCacheStore(private val baseDir: File) {

    constructor(context: Context) : this(File(context.filesDir, "live_media_subtitles"))

    companion object {
        private const val MAX_ENTRIES = 20
    }

    data class CacheIndexEntry(
        val key: String,
        val mediaKey: String,
        val courseTitle: String,
        val fileName: String,
        val updatedAtMs: Long,
        val cueCount: Int
    )

    private val gson = Gson()
    private val lock = Any()
    private val indexFile: File get() = File(baseDir, "index.json")

    private fun ensureDir() {
        if (!baseDir.exists()) baseDir.mkdirs()
    }

    private fun loadIndexLocked(): MutableList<CacheIndexEntry> {
        if (!indexFile.exists()) return mutableListOf()
        return try {
            val type = object : TypeToken<List<CacheIndexEntry>>() {}.type
            val list: List<CacheIndexEntry>? = gson.fromJson(indexFile.readText(Charsets.UTF_8), type)
            list?.toMutableList() ?: mutableListOf()
        } catch (_: Throwable) {
            mutableListOf()
        }
    }

    private fun saveIndexLocked(entries: List<CacheIndexEntry>) {
        ensureDir()
        indexFile.writeText(gson.toJson(entries), Charsets.UTF_8)
    }

    fun saveCues(mediaKey: String, courseTitle: String, cues: List<TranscriptCue>) {
        if (mediaKey.isBlank() || cues.isEmpty()) return
        synchronized(lock) {
            ensureDir()
            val hash = sha256Hex(mediaKey).take(24)
            val fileName = "$hash.json"
            File(baseDir, fileName).writeText(gson.toJson(cues), Charsets.UTF_8)

            val entries = loadIndexLocked().filterNot { it.key == hash }.toMutableList()
            entries.add(
                0,
                CacheIndexEntry(
                    key = hash,
                    mediaKey = mediaKey,
                    courseTitle = courseTitle,
                    fileName = fileName,
                    updatedAtMs = System.currentTimeMillis(),
                    cueCount = cues.size
                )
            )
            while (entries.size > MAX_ENTRIES) {
                val evicted = entries.removeAt(entries.lastIndex)
                runCatching { File(baseDir, evicted.fileName).delete() }
                runCatching { File(baseDir, "${evicted.key}_notes.md").delete() }
            }
            saveIndexLocked(entries)
        }
    }

    fun findCues(mediaKey: String?, courseTitle: String? = null): List<TranscriptCue>? {
        synchronized(lock) {
            val entries = loadIndexLocked()
            if (entries.isEmpty()) return null
            val targetHash = mediaKey?.takeIf { it.isNotBlank() }?.let { sha256Hex(it).take(24) }
            val matchIdx = entries.indexOfFirst { entry ->
                (targetHash != null && entry.key == targetHash) ||
                    (!mediaKey.isNullOrBlank() && entry.mediaKey == mediaKey)
            }.takeIf { it >= 0 } ?: if (!courseTitle.isNullOrBlank()) {
                entries.indexOfFirst { it.courseTitle.equals(courseTitle.trim(), ignoreCase = true) }
            } else -1

            if (matchIdx < 0) return null
            val hit = entries[matchIdx]
            val f = File(baseDir, hit.fileName)
            if (!f.exists()) return null
            return try {
                val type = object : TypeToken<List<TranscriptCue>>() {}.type
                val rawCues: List<TranscriptCue>? = gson.fromJson(f.readText(Charsets.UTF_8), type)
                val cues = rawCues?.mapNotNull { cue ->
                    val cleaned = TranscriptSanitizer.cleanAsrText(cue.text, cue.endMs - cue.startMs, hit.courseTitle)
                    if (cleaned.isEmpty()) null else cue.copy(text = cleaned)
                }
                if (cues.isNullOrEmpty()) null else {
                    // Refresh LRU position
                    val reordered = entries.toMutableList()
                    reordered.removeAt(matchIdx)
                    reordered.add(0, hit.copy(updatedAtMs = System.currentTimeMillis()))
                    saveIndexLocked(reordered)
                    cues
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun removeCues(mediaKey: String?) {
        if (mediaKey.isNullOrBlank()) return
        synchronized(lock) {
            val hash = sha256Hex(mediaKey).take(24)
            val entries = loadIndexLocked()
            val removed = entries.filter { it.key == hash || it.mediaKey == mediaKey }
            removed.forEach {
                runCatching { File(baseDir, it.fileName).delete() }
                runCatching { File(baseDir, "${it.key}_notes.md").delete() }
            }
            saveIndexLocked(entries.filterNot { it.key == hash || it.mediaKey == mediaKey })
        }
    }

    fun saveLectureNotes(mediaKey: String, markdown: String) {
        if (mediaKey.isBlank() || markdown.isBlank()) return
        synchronized(lock) {
            ensureDir()
            val hash = sha256Hex(mediaKey).take(24)
            File(baseDir, "${hash}_notes.md").writeText(markdown, Charsets.UTF_8)
        }
    }

    fun findLectureNotes(mediaKey: String?): String? {
        if (mediaKey.isNullOrBlank()) return null
        synchronized(lock) {
            val hash = sha256Hex(mediaKey).take(24)
            val f = File(baseDir, "${hash}_notes.md")
            if (!f.exists()) return null
            return runCatching { f.readText(Charsets.UTF_8).takeIf { it.isNotBlank() } }.getOrNull()
        }
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

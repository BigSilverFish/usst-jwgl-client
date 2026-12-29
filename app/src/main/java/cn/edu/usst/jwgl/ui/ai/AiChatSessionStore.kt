package cn.edu.usst.jwgl.ui.ai

import android.content.Context
import android.content.SharedPreferences
import cn.edu.usst.jwgl.data.local.AuthPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class StoredChatTurn(
    val role: String,
    val markdown: String,
    val meta: String = "",
    val imageCount: Int = 0
)

data class StoredChatSession(
    val id: String,
    val title: String,
    val updatedAtMs: Long,
    val modelId: String,
    val turns: List<StoredChatTurn>
)

sealed class SessionListRow {
    data class Header(val title: String) : SessionListRow()
    data class Item(
        val session: StoredChatSession,
        val timeLabel: String,
        val roundCount: Int
    ) : SessionListRow()
}

/**
 * Local lightweight conversation history store for standalone AI chat sessions.
 * Keeps up to 50 most recent sessions in private SharedPreferences.
 */
class AiChatSessionStore internal constructor(account: String?, storage: () -> SharedPreferences) {
    constructor(context: Context) : this(aiAccountKey(context), {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    })

    companion object {
        private const val PREF_NAME = "usst_ai_chat_sessions_v1"
        private const val KEY_SESSIONS_JSON = "sessions_json"
        const val MAX_SESSIONS = 50
        const val MAX_TURNS_PER_SESSION = 40

        private val FILLER_PREFIXES = listOf("请帮我", "帮我", "请用", "请问", "给我", "请")

        fun deriveTitle(firstUserText: String, imageCount: Int = 0): String {
            var singleLine = firstUserText
                .replace(Regex("\\s+"), " ")
                .trim()
            if (singleLine.isEmpty()) {
                return if (imageCount > 0) "图片提问（$imageCount 张）" else "新对话"
            }
            for (prefix in FILLER_PREFIXES) {
                if (singleLine.startsWith(prefix)) {
                    val rest = singleLine.removePrefix(prefix).trimStart('，', '、', '：', ':', ' ')
                    if (rest.length >= 4) {
                        singleLine = rest
                        break
                    }
                }
            }
            return if (singleLine.length <= 24) singleLine else singleLine.take(24) + "…"
        }

        fun filterSessions(sessions: List<StoredChatSession>, query: String): List<StoredChatSession> {
            val clean = query.trim()
            if (clean.isEmpty()) return sessions
            val lower = clean.lowercase(Locale.ROOT)
            return sessions.filter { s ->
                s.title.lowercase(Locale.ROOT).contains(lower) ||
                    s.turns.any { it.markdown.lowercase(Locale.ROOT).contains(lower) }
            }
        }

        fun groupSessionsByDate(
            sessions: List<StoredChatSession>,
            nowMs: Long = System.currentTimeMillis()
        ): List<SessionListRow> {
            if (sessions.isEmpty()) return emptyList()
            val sorted = sessions.sortedByDescending { it.updatedAtMs }
            val startOfToday = startOfDayMs(nowMs)
            val startOfYesterday = startOfDayMs(nowMs - 24L * 3_600_000L)
            val sevenDaysAgo = startOfToday - 6L * 24L * 3_600_000L

            val todayFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            val weekFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val olderFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

            val rows = ArrayList<SessionListRow>(sorted.size + 4)
            var lastBucket: String? = null

            for (s in sorted) {
                val t = s.updatedAtMs
                val (bucket, label) = when {
                    t >= startOfToday -> "今天" to todayFmt.format(Date(t))
                    t >= startOfYesterday -> "昨天" to "昨天 ${todayFmt.format(Date(t))}"
                    t >= sevenDaysAgo -> "近 7 天" to weekFmt.format(Date(t))
                    else -> "更早" to olderFmt.format(Date(t))
                }
                if (bucket != lastBucket) {
                    rows.add(SessionListRow.Header(bucket))
                    lastBucket = bucket
                }
                val rounds = s.turns.count { it.role == "user" }
                    .coerceAtLeast((s.turns.size + 1) / 2)
                    .coerceAtLeast(1)
                rows.add(SessionListRow.Item(session = s, timeLabel = label, roundCount = rounds))
            }
            return rows
        }

        private fun startOfDayMs(timeMs: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = timeMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }

        fun serializeSessions(sessions: List<StoredChatSession>): String {
            val arr = JSONArray()
            for (s in sessions.sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)) {
                val turnsArr = JSONArray()
                for (t in s.turns.takeLast(MAX_TURNS_PER_SESSION)) {
                    turnsArr.put(
                        JSONObject()
                            .put("role", t.role)
                            .put("markdown", t.markdown)
                            .put("meta", t.meta)
                            .put("imageCount", t.imageCount)
                    )
                }
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("title", s.title)
                        .put("updatedAtMs", s.updatedAtMs)
                        .put("modelId", s.modelId)
                        .put("turns", turnsArr)
                )
            }
            return arr.toString()
        }

        fun parseSessions(rawJson: String?): List<StoredChatSession> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                val out = ArrayList<StoredChatSession>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    if (id.isEmpty()) continue
                    val turnsArr = obj.optJSONArray("turns") ?: JSONArray()
                    val turns = ArrayList<StoredChatTurn>(turnsArr.length())
                    for (j in 0 until turnsArr.length()) {
                        val tObj = turnsArr.optJSONObject(j) ?: continue
                        val role = tObj.optString("role").trim()
                        if (role.isEmpty()) continue
                        turns.add(
                            StoredChatTurn(
                                role = role,
                                markdown = tObj.optString("markdown"),
                                meta = tObj.optString("meta"),
                                imageCount = tObj.optInt("imageCount", 0)
                            )
                        )
                    }
                    out.add(
                        StoredChatSession(
                            id = id,
                            title = obj.optString("title").ifBlank { "新对话" },
                            updatedAtMs = obj.optLong("updatedAtMs", 0L),
                            modelId = obj.optString("modelId"),
                            turns = turns
                        )
                    )
                }
                out.sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)
            }.getOrDefault(emptyList())
        }
    }

    // The legacy unscoped key has no reliable owner. Never assign it to the next login.
    private val prefs = if (account == null) AuthPreferences.InMemorySharedPreferences() else storage()
    private val sessionKey = "$KEY_SESSIONS_JSON.$account"

    fun listSessions(): List<StoredChatSession> =
        parseSessions(prefs.getString(sessionKey, null))

    fun getSession(sessionId: String): StoredChatSession? =
        listSessions().firstOrNull { it.id == sessionId }

    fun saveSession(session: StoredChatSession) {
        if (session.turns.isEmpty()) return
        val existing = listSessions().filterNot { it.id == session.id }.toMutableList()
        val normalized = session.copy(
            turns = session.turns.takeLast(MAX_TURNS_PER_SESSION)
        )
        existing.add(0, normalized)
        val trimmed = existing.sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)
        prefs.edit().putString(sessionKey, serializeSessions(trimmed)).apply()
    }

    fun renameSession(sessionId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        val updated = listSessions().map { s ->
            if (s.id == sessionId) s.copy(title = clean) else s
        }
        prefs.edit().putString(sessionKey, serializeSessions(updated)).apply()
    }

    fun deleteSession(sessionId: String) {
        val filtered = listSessions().filterNot { it.id == sessionId }
        prefs.edit().putString(sessionKey, serializeSessions(filtered)).apply()
    }

    fun clearAll() {
        prefs.edit().remove(sessionKey).apply()
    }
}

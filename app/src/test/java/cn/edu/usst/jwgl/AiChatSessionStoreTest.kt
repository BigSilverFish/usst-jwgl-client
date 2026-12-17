package cn.edu.usst.jwgl

import cn.edu.usst.jwgl.ui.ai.AiChatSessionStore
import cn.edu.usst.jwgl.ui.ai.SessionListRow
import cn.edu.usst.jwgl.ui.ai.StoredChatSession
import cn.edu.usst.jwgl.ui.ai.StoredChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class AiChatSessionStoreTest {

    @Test
    fun serializeAndParseRoundTripAndEnforceLimits() {
        val raw = (1..55).map { idx ->
            StoredChatSession(
                id = "s_$idx",
                title = "会话 $idx",
                updatedAtMs = idx.toLong() * 1000L,
                modelId = if (idx % 2 == 0) "glm-4.6" else "DeepSeek-V4-Flash",
                turns = listOf(
                    StoredChatTurn(role = "user", markdown = "问题 $idx", imageCount = idx % 2),
                    StoredChatTurn(role = "assistant", markdown = "回答 $idx", meta = "meta-$idx")
                )
            )
        }
        val json = AiChatSessionStore.serializeSessions(raw)
        val parsed = AiChatSessionStore.parseSessions(json)
        assertEquals(AiChatSessionStore.MAX_SESSIONS, parsed.size)
        assertEquals("s_55", parsed.first().id)
        assertEquals(1, parsed.first().turns.first().imageCount)
        assertEquals("回答 55", parsed.first().turns[1].markdown)
    }

    @Test
    fun deriveTitleStripsFillerAndHandlesCorruptJson() {
        assertEquals("短标题", AiChatSessionStore.deriveTitle("  短标题\n "))
        assertEquals("拉格朗日中值定理证明", AiChatSessionStore.deriveTitle("请帮我 拉格朗日中值定理证明"))
        assertEquals("结构化表格对比均值滤波与高斯滤波", AiChatSessionStore.deriveTitle("请用结构化表格对比均值滤波与高斯滤波"))
        assertEquals("请帮我", AiChatSessionStore.deriveTitle("请帮我"))
        val longTitle = AiChatSessionStore.deriveTitle("a".repeat(40))
        assertTrue(longTitle.endsWith("…"))
        assertEquals(25, longTitle.length)
        assertEquals("图片提问（2 张）", AiChatSessionStore.deriveTitle("   ", imageCount = 2))
        assertTrue(AiChatSessionStore.parseSessions("not-valid-json").isEmpty())
        assertTrue(AiChatSessionStore.parseSessions("").isEmpty())
    }

    @Test
    fun filterAndGroupByDateProduceCleanBuckets() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 11, 16, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val sessions = listOf(
            StoredChatSession("1", "拉格朗日证明", now - 30 * 60_000L, "DeepSeek-V4-Flash", listOf(StoredChatTurn("user", "sin x <= x"), StoredChatTurn("assistant", "proof"))),
            StoredChatSession("2", "归并排序", now - 26L * 3_600_000L, "glm-4.6", listOf(StoredChatTurn("user", "python merge sort"), StoredChatTurn("assistant", "def merge(): pass"))),
            StoredChatSession("3", "滤波对比", now - 4L * 24L * 3_600_000L, "DeepSeek-V4-Flash", listOf(StoredChatTurn("user", "滤波"), StoredChatTurn("assistant", "表格"))),
            StoredChatSession("4", "上个月笔记", now - 15L * 24L * 3_600_000L, "DeepSeek-V4-Flash", listOf(StoredChatTurn("user", "notes")))
        )

        val matched = AiChatSessionStore.filterSessions(sessions, "MERGE")
        assertEquals(listOf("2"), matched.map { it.id })

        val rows = AiChatSessionStore.groupSessionsByDate(sessions, now)
        val headers = rows.filterIsInstance<SessionListRow.Header>().map { it.title }
        assertEquals(listOf("今天", "昨天", "近 7 天", "更早"), headers)
        val items = rows.filterIsInstance<SessionListRow.Item>()
        assertEquals(4, items.size)
        assertTrue(items[1].timeLabel.startsWith("昨天 "))
        assertEquals(1, items[0].roundCount)
    }
}

package cn.edu.usst.jwgl.ui.ai

import cn.edu.usst.jwgl.data.demo.DemoModeManager
import cn.edu.usst.jwgl.data.local.AuthPreferences
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AiAccountIsolationTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun chatHistoryDoesNotFollowUserSwitchOrDemo() {
        val prefs = AuthPreferences.InMemorySharedPreferences()
        fun store(id: String) = AiChatSessionStore(aiAccountKey(id)) { prefs }
        val session = StoredChatSession("1", "private", 1, "model", listOf(StoredChatTurn("user", "Hello")))
        prefs.edit().putString("sessions_json", AiChatSessionStore.serializeSessions(listOf(session))).apply()
        val a = store("A")
        assertTrue(a.listSessions().isEmpty())
        a.saveSession(session)
        val b = store("B")
        assertTrue(b.listSessions().isEmpty())
        b.saveSession(session.copy(title = "B"))
        a.clearAll()
        assertEquals("B", store("B").getSession("1")?.title)
        for (id in listOf("", DemoModeManager.DEMO_STUDENT_ID)) {
            val demo = AiChatSessionStore(aiAccountKey(id)) { error("must not open persistent data") }
            demo.saveSession(session)
            assertEquals(session, demo.getSession("1"))
            assertTrue(store(id).listSessions().isEmpty())
        }
    }

    @Test fun cachedAnswersArePrivateAndDemoNeverWritesFiles() {
        fun store(id: String) = AiAnswerCacheStore(aiAccountKey(id), files.root)
        store("A").put("same-question", "A")
        assertNull(store("B").get("same-question"))
        val demo = store(DemoModeManager.DEMO_STUDENT_ID)
        assertNull(demo.get("same-question"))
        demo.put("same-question", "demo")
        assertEquals(1, files.root.listFiles()!!.size)
        assertEquals("A", store("A").get("same-question"))
        assertNull(store("").get("same-question"))
    }
}

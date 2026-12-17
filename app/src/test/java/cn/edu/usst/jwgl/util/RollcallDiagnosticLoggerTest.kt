package cn.edu.usst.jwgl.util

import cn.edu.usst.jwgl.data.network.summarizeRollcallJsonForDiagnostic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RollcallDiagnosticLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun store_persistsAcrossReload_enforcesMaxLines_andClearsCleanly() {
        val logFile = File(tempFolder.root, "diag.log")
        val store1 = RollcallDiagnosticLogStore(logFile, maxLines = 3, dedupeWindowMs = 60_000L)

        store1.record("VERIFY", "line1", nowMs = 1_000L)
        store1.record("VERIFY", "line2", nowMs = 2_000L)
        store1.record("VERIFY", "line3", nowMs = 3_000L)
        store1.record("VERIFY", "line4", nowMs = 4_000L)

        assertEquals(3, store1.count())

        val store2 = RollcallDiagnosticLogStore(logFile, maxLines = 3, dedupeWindowMs = 60_000L)
        val reloaded = store2.lines()
        assertEquals(3, reloaded.size)
        assertTrue(reloaded[0].contains("line2"))
        assertTrue(reloaded[1].contains("line3"))
        assertTrue(reloaded[2].contains("line4"))

        store2.clear()
        assertEquals(0, store2.count())
        assertFalse(logFile.exists())
    }

    @Test
    fun store_deduplicatesIdenticalRadarListWithinWindow_andRecordsChangesImmediately() {
        val logFile = File(tempFolder.root, "radar.log")
        val store = RollcallDiagnosticLogStore(logFile, maxLines = 20, dedupeWindowMs = 60_000L)

        store.record("RADAR_LIST", "rollcallId=1001, status=absent", nowMs = 10_000L)
        store.record("RADAR_LIST", "rollcallId=1001, status=absent", nowMs = 25_000L)
        assertEquals(1, store.count())

        // Status changed -> record immediately even within window
        store.record("RADAR_LIST", "rollcallId=1001, status=on_call_fine", nowMs = 30_000L)
        assertEquals(2, store.count())

        // Same detail after dedupe window expires -> records again
        store.record("RADAR_LIST", "rollcallId=1001, status=on_call_fine", nowMs = 95_000L)
        assertEquals(3, store.count())
    }

    @Test
    fun summarizeRollcallJsonForDiagnostic_keepsSafeFieldsAndExcludesSensitiveFields() {
        val rawJson = """
            {
              "status": "on_call_fine",
              "student_status": "on_call_fine",
              "rollcall_status": "on_call",
              "success": true,
              "errorCode": "NONE",
              "message": "ok",
              "user_no": "2435055230",
              "name": "张三",
              "latitude": 31.29,
              "longitude": 121.55,
              "session_id": "secret_sid_123",
              "code": "1234",
              "student_rollcalls": [{"user_no": "2435055230"}, {"user_no": "2435055999"}]
            }
        """.trimIndent()

        val summary = summarizeRollcallJsonForDiagnostic(rawJson)
        assertTrue(summary.contains("status=on_call_fine"))
        assertTrue(summary.contains("student_status=on_call_fine"))
        assertTrue(summary.contains("rollcall_status=on_call"))
        assertTrue(summary.contains("success=true"))
        assertTrue(summary.contains("errorCode=NONE"))
        assertTrue(summary.contains("listSize=2"))
        assertTrue(summary.contains("keys=["))

        assertFalse(summary.contains("2435055230"))
        assertFalse(summary.contains("张三"))
        assertFalse(summary.contains("31.29"))
        assertFalse(summary.contains("121.55"))
        assertFalse(summary.contains("secret_sid_123"))
        assertFalse(summary.contains("1234"))
    }
}

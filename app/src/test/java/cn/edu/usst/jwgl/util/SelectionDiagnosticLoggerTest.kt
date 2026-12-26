package cn.edu.usst.jwgl.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelectionDiagnosticLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `ring buffer enforces maxLines and persists across reloads`() {
        val file = tempFolder.newFile("sel_diag_ring.log")
        val store = SelectionDiagnosticLogStore(file, maxLines = 5, flushDebounceMs = 0L)
        for (i in 1..8) {
            store.record("SUBMIT", "条目 $i", immediateFlush = true, nowMs = 1_000L + i)
        }
        assertEquals(5, store.count())
        val reloaded = SelectionDiagnosticLogStore(file, maxLines = 5, flushDebounceMs = 0L)
        val lines = reloaded.lines()
        assertEquals(5, lines.size)
        assertTrue(lines.first().contains("条目 4"))
        assertTrue(lines.last().contains("条目 8"))
    }

    @Test
    fun `PROBE_WAIT folds identical entries within window and emits folded count on change`() {
        val file = tempFolder.newFile("sel_diag_dedupe.log")
        val store = SelectionDiagnosticLogStore(file, maxLines = 50, probeDedupeWindowMs = 15_000L, flushDebounceMs = 0L)

        store.record("PROBE_WAIT", "state=PREVIEW_ONLY", nowMs = 1_000L)
        store.record("PROBE_WAIT", "state=PREVIEW_ONLY", nowMs = 2_000L)
        store.record("PROBE_WAIT", "state=PREVIEW_ONLY", nowMs = 5_000L)
        store.record("PROBE", "检测到通道放行 OPEN_SELECTABLE", nowMs = 6_000L)

        val lines = store.lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("[PROBE_WAIT] state=PREVIEW_ONLY"))
        assertTrue(lines[1].contains("已折叠 2 次相同等待"))
        assertTrue(lines[2].contains("[PROBE] 检测到通道放行"))

        // Window expiry folds previous count onto the new entry
        store.record("PROBE_WAIT", "state=CLOSED", nowMs = 10_000L)
        store.record("PROBE_WAIT", "state=CLOSED", nowMs = 12_000L)
        store.record("PROBE_WAIT", "state=CLOSED", nowMs = 30_000L)
        val lines2 = store.lines()
        assertEquals(5, lines2.size)
        assertTrue(lines2.last().contains("已折叠 1 次相同等待"))
    }

    @Test
    fun `sanitizeDetail redacts sensitive cookie and password tokens`() {
        val raw = "req failed JSESSIONID=abc123XYZ; CASTGC=TGT-999 password=mySecret! token:tok_42 cookie=foo=bar"
        val cleaned = SelectionDiagnosticLogStore.sanitizeDetail(raw)
        assertFalse(cleaned.contains("abc123XYZ"))
        assertFalse(cleaned.contains("TGT-999"))
        assertFalse(cleaned.contains("mySecret!"))
        assertFalse(cleaned.contains("tok_42"))
        assertTrue(cleaned.contains("JSESSIONID=[REDACTED]"))
        assertTrue(cleaned.contains("CASTGC=[REDACTED]"))
        assertTrue(cleaned.contains("password=[REDACTED]"))
        assertTrue(cleaned.contains("token:[REDACTED]"))
    }

    @Test
    fun `filterLines filters by SelectionLogCategory accurately`() {
        val sample = listOf(
            "[12-20 12:29:15.000] [SESSION] CASTGC 单跳免密续签成功",
            "[12-20 12:30:01.000] [SUBMIT_FAIL] 新增失败 《高数》 reason=超时",
            "[12-20 12:30:02.000] [SWITCH] 换班回滚成功 《英语》",
            "[12-20 12:32:00.000] [MANUAL] 手动选课 《体育》 ok=true"
        )

        assertEquals(4, SelectionDiagnosticLogStore.filterLines(sample, SelectionLogCategory.ALL).size)
        assertEquals(1, SelectionDiagnosticLogStore.filterLines(sample, SelectionLogCategory.SESSION).size)
        assertEquals(3, SelectionDiagnosticLogStore.filterLines(sample, SelectionLogCategory.SUBMIT_SWITCH).size)
        assertEquals(2, SelectionDiagnosticLogStore.filterLines(sample, SelectionLogCategory.ERROR_ONLY).size)
    }

    @Test
    fun `clear removes persisted file and resets count`() {
        val file = tempFolder.newFile("sel_diag_clear.log")
        val store = SelectionDiagnosticLogStore(file, maxLines = 10, flushDebounceMs = 0L)
        store.record("ALARM", "测试记录", immediateFlush = true)
        assertEquals(1, store.count())
        assertTrue(file.exists())

        store.clear()
        assertEquals(0, store.count())
        assertFalse(file.exists())
    }
}

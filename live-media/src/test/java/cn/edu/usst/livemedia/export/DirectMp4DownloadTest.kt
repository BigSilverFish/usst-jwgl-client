package cn.edu.usst.livemedia.export

import cn.edu.usst.livemedia.model.ExportStatus
import cn.edu.usst.livemedia.model.ExportTaskState
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class DirectMp4DownloadTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().readTimeout(15, TimeUnit.SECONDS).build()
    private val output = ByteArrayOutputStream()
    private val running = ExportTaskState(taskId = "A", status = ExportStatus.RUNNING)

    @After fun close() {
        server.close()
        LiveExportRepository.resetIdle()
    }

    @Test fun completeDownloadPreservesDataAndReportsFinalProgress() = runBlocking {
        server.enqueue(MockResponse().setBody("abc"))
        val progress = mutableListOf<Int?>()
        downloadDirectMp4(client, server.url("/video").toString(), emptyMap(), output) { pct, _, _ ->
            progress += pct
        }
        assertEquals("abc", output.toString("UTF-8"))
        assertEquals(100, progress.last())
    }

    @Test fun cancelInterruptsBlockedRequestBeforeReadTimeout() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val url = server.url("/video").toString()
        val job = launch(Dispatchers.IO) {
            downloadDirectMp4(client, url, emptyMap(), output) { _, _, _ -> fail("unexpected progress") }
        }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withTimeout(3000) { job.cancelAndJoin() }
        assertEquals(0, output.size())
        assertEquals(0, client.dispatcher.runningCallsCount())
    }

    @Test fun cancelDuringBodyReadPreventsFinalProgress() = runBlocking {
        server.enqueue(MockResponse().setBody("x".repeat(8192)).throttleBody(1024, 5, TimeUnit.SECONDS))
        val started = CompletableDeferred<Unit>()
        val progress = mutableListOf<Int?>()
        val job = launch {
            downloadDirectMp4(client, server.url("/video").toString(), emptyMap(), output) { pct, _, _ ->
                progress += pct
                started.complete(Unit)
            }
        }
        withTimeout(5000) { started.await() }
        withTimeout(3000) { job.cancelAndJoin() }
        assertTrue(output.size() in 1 until 8192)
        assertFalse(100 in progress)
    }

    @Test fun cancelledAndSupersededTasksCannotCommitOrPublish() {
        LiveExportRepository.begin(running)
        assertTrue(LiveExportRepository.cancelRunning())
        assertFalse(LiveExportRepository.updateState(running))
        assertThrows(CancellationException::class.java) { LiveExportRepository.beginCommit("A") }
        assertEquals(ExportStatus.CANCELLED, LiveExportRepository.state.value.status)
        LiveExportRepository.begin(running.copy(taskId = "B"))
        val completed = running.copy(status = ExportStatus.COMPLETED)
        assertFalse(LiveExportRepository.updateState(completed))
        LiveExportRepository.beginCommit("B")
        assertFalse(LiveExportRepository.cancelRunning())
        assertTrue(LiveExportRepository.updateState(completed.copy(taskId = "B")))
    }
}

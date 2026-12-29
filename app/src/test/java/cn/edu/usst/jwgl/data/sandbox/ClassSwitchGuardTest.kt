package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.model.*
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import cn.edu.usst.jwgl.data.sandbox.ManualClassSwitchExecutor.AtomicSwitchResult
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClassSwitchGuardTest {
    private val prefs = AuthPreferences.InMemorySharedPreferences()
    private val course = SelectionCourse("C", "uid", "Course", 1.0, "", "", "", 0)
    private fun guard() = ClassSwitchGuard(prefs, "A:term") { true }
    private fun section(count: Any? = 0) = CourseSelectionService.parseTeachingClass(
        JSONObject().put("jxb_id", "new").put("jxbrl", 20).put("yxzrs", count), course)
    private val success = AtomicSwitchResult(EntryStatus.SUCCESS, "OK")

    @Test fun staleMissingAmbiguousOrUnknownSeatsCannotReachDrop() = runTest {
        val responses = listOf(
            Result.failure(IllegalStateException("offline")),
            Result.success(emptyList<TeachingClass>()),
            Result.success(listOf(section().copy(jxbId = "other"))),
            Result.success(listOf(section(), section())),
            Result.success(listOf(section(20))),
            Result.success(listOf(section(null))),
            Result.success(listOf(section("unknown"))),
            Result.success(listOf(section().copy(isChosenByStudent = true)))
        )
        for (response in responses) {
            val result = guard().run("old", "new", { response }) { _, _, _ -> error("unexpected drop") }
            assertEquals(EntryStatus.FAILED, result.outcomeStatus)
        }
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun cancellationBeforeConfirmationDoesNotStartSwitch() = runTest {
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            guard().run("old", "new", { awaitCancellation() }) { _, _, _ -> error("unexpected drop") }
        }
        job.cancelAndJoin()
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun losingViewAfterDropDoesNotInterruptRollbackOrAdmitConcurrentWrites() = runTest {
        val release = CompletableDeferred<Unit>()
        var restored = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            guard().run("old", "new", { Result.success(listOf(section("0"))) }) { target, _, mark ->
                assertEquals(20, target.remainingCapacity)
                mark("选入新班")
                release.await()
                mark("恢复原班")
                restored = true
                AtomicSwitchResult(EntryStatus.ROLLED_BACK, "OK")
            }
        }
        job.cancel()
        val concurrent = guard().run("old", "new", { error("busy") }) { _, _, _ -> success }
        assertEquals(EntryStatus.FAILED, concurrent.outcomeStatus)
        release.complete(Unit)
        job.join()
        assertTrue(restored)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun uncertainOutcomeRequiresReadOnlyVerificationBeforeAnotherMutation() = runTest {
        guard().run("old", "new", { Result.success(listOf(section())) }) { _, _, mark ->
            mark("恢复原班")
            AtomicSwitchResult(EntryStatus.FAILED, "unknown", true)
        }
        val restored = guard()
        assertNotNull(restored.readSelected { Result.failure(Exception("offline")) }.second)
        restored.acknowledge()
        val result = restored.run("old", "new", { error("pending") }) { _, _, _ -> success }
        assertEquals(EntryStatus.FAILED, result.outcomeStatus)
        val selected = SelectedCourseItem("C", "uid", "", "old", "", "", "", "", "", 1.0, "", "")
        assertTrue(restored.readSelected { Result.success(listOf(selected)) }.second!!.contains("原班仍在"))
        restored.acknowledge()
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun accountChangeDuringRefreshStopsBeforeMutation() = runTest {
        var current = true
        val guard = ClassSwitchGuard(prefs, "A:term") { current }
        val result = guard.run("old", "new", {
            current = false
            Result.success(listOf(section()))
        }) { _, _, _ -> error("unexpected drop") }
        assertEquals(EntryStatus.FAILED, result.outcomeStatus)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun successfulSwitchUsesFreshTokenAndLeavesNoPendingWrite() = runTest {
        val fresh = section().copy(doJxbId = "fresh")
        val result = guard().run("old", "new", { Result.success(listOf(fresh)) }) { target, _, _ ->
            assertEquals("fresh", target.doJxbId)
            success
        }
        assertEquals(success, result)
        assertTrue(prefs.all.isEmpty())
    }
}

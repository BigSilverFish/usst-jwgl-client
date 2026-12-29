package cn.edu.usst.jwgl.data.sandbox

import android.content.Context
import android.content.SharedPreferences
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.demo.DemoModeManager
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.sandbox.ManualClassSwitchExecutor.AtomicSwitchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Only the part after the last read can outlive the view. Never replay a write after process death. */
internal class ClassSwitchGuard(
    private val prefs: SharedPreferences,
    private val key: String,
    private val isOwner: () -> Boolean
) {
    companion object {
        private val gate = Mutex()

        fun forAccount(context: Context, owner: String, term: SelectionContext): ClassSwitchGuard {
            val app = context.applicationContext
            return ClassSwitchGuard(
                app.getSharedPreferences("manual_class_switch", Context.MODE_PRIVATE),
                "${owner}:${term.xkxnm}:${term.xkxqm}"
            ) {
                owner.isNotBlank() && !DemoModeManager.isActive &&
                    AuthPreferences.currentStudentId(app) == owner
            }
        }
    }

    fun stillOwner() = isOwner()

    suspend fun run(
        oldId: String,
        targetId: String,
        refresh: suspend () -> Result<List<TeachingClass>>,
        execute: suspend (TeachingClass, List<TeachingClass>, (String) -> Unit) -> AtomicSwitchResult
    ): AtomicSwitchResult {
        fun refused(reason: String) = AtomicSwitchResult(EntryStatus.FAILED, "$reason，本次未退选")
        if (!gate.tryLock()) return refused("正在核对或执行其他换班")
        try {
            if (!isOwner() || oldId.isBlank() || targetId.isBlank() || oldId == targetId) {
                return refused("无法核实账号或教学班")
            }
            if (prefs.contains(key)) return refused("上次换班尚未核实，请先刷新选课入口")
            val classes = refresh().getOrNull() ?: return refused("未能刷新教学班")
            val target = classes.singleOrNull { it.jxbId == targetId }
                ?: return refused("无法唯一确认目标班")
            if (!target.hasSeatData || target.remainingCapacity <= 0 || target.selectedCount >= target.capacity ||
                target.doJxbId.isBlank() || target.isChosenByStudent) {
                return refused("未能确认目标班可选且有余量")
            }
            val record = JSONObject().put("old", oldId).put("new", targetId)
            fun mark(stage: String) = prefs.edit().putString(key, record.put("stage", stage).toString()).commit()
            currentCoroutineContext().ensureActive()
            if (!isOwner() || !mark("退选原班")) return refused("账号已变更或无法保存进度")
            return withContext(NonCancellable) {
                val result = try {
                    execute(target, classes) { stage -> mark(stage) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AtomicSwitchResult(EntryStatus.FAILED, "换班意外中断，请立即刷新并核对已选清单。", true)
                }
                if (!result.isHighAlertRollbackFailure) prefs.edit().remove(key).apply()
                result
            }
        } finally {
            gate.unlock()
        }
    }

    // Wait for an in-flight switch before reading the list in a replacement view.
    suspend fun readSelected(
        query: suspend () -> Result<List<SelectedCourseItem>>
    ): Pair<Result<List<SelectedCourseItem>>, String?> = gate.withLock {
        val selected = query()
        val raw = prefs.getString(key, null)
        if (raw == null || !isOwner()) return@withLock selected to null
        val record = runCatching { JSONObject(raw) }.getOrNull()
        if (selected.isSuccess) verifiedRecord = raw
        val ids = selected.getOrNull()?.map { it.jxbId }?.filter { it.isNotBlank() }.orEmpty()
        val message = when {
            selected.isFailure -> "上次换班中断，暂时无法核实结果，请刷新或到教务系统核对。"
            record?.optString("new") in ids -> "已核实上次换班的目标班在已选清单中。"
            record?.optString("old") in ids -> "已核实上次换班的原班仍在已选清单中。"
            else -> "上次换班在「${record?.optString("stage").orEmpty()}」阶段中断，未找到原班或新班，请立即核对教务系统！"
        }
        selected to message
    }

    private var verifiedRecord: String? = null

    fun acknowledge() {
        val verified = verifiedRecord ?: return
        if (isOwner() && prefs.getString(key, null) == verified) prefs.edit().remove(key).apply()
        verifiedRecord = null
    }
}

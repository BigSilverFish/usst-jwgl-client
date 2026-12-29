package cn.edu.usst.jwgl.data.sandbox

import android.content.Context
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.SelectionOperationResult
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.util.SelectionDiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 实时手动单门课程安全换班事务执行器（无批量提交、无定时或后台蹲守）。
 * 流程：确认新班余量 > 0 -> 退选原班 -> 选入新班 -> 若新班失败则尽力自动选回原班兜底。
 */
object ManualClassSwitchExecutor {

    private const val DEFAULT_RETRY_BASE_DELAY_MS = 500L
    private const val SWITCH_NEW_SELECT_MAX_ATTEMPTS = 2
    private const val ROLLBACK_MAX_ATTEMPTS = 3

    data class AtomicSwitchResult(
        val outcomeStatus: EntryStatus,
        val message: String,
        val isHighAlertRollbackFailure: Boolean = false
    )

    private fun isHardAuthError(message: String?): Boolean {
        val msg = message.orEmpty()
        return msg.contains("缺少学号或密码") ||
            msg.contains("密码错误") ||
            msg.contains("验证码") ||
            (msg.contains("请先登录") && !msg.contains("重新登录"))
    }

    private fun isRecoverableSessionDropError(message: String?): Boolean {
        val msg = message.orEmpty()
        if (isHardAuthError(msg)) return false
        return msg.contains("会话已失效") ||
            msg.contains("登录已失效") ||
            msg.contains("会话超时") ||
            msg.contains("登录超时") ||
            msg.contains("重新登录")
    }

    private fun isTransientNetworkFailure(error: Throwable?): Boolean {
        if (error == null || error is CancellationException) return false
        val msg = error.message
        return !isHardAuthError(msg) && !isRecoverableSessionDropError(msg)
    }

    private fun isTransientBusinessBusyMessage(message: String?): Boolean {
        val msg = message.orEmpty().trim().lowercase()
        if (msg.isEmpty()) return false
        val definitiveRejectKeywords = listOf(
            "已满", "满员", "冲突", "学分", "未开放", "不可选", "限制", "抢光", "抢满"
        )
        if (definitiveRejectKeywords.any { msg.contains(it) }) return false
        val busyKeywords = listOf(
            "繁忙", "人数过多", "稍后再试", "稍后重试", "过于频繁", "请求超时",
            "网络异常", "服务不可用", "502", "503", "504", "429",
            "bad gateway", "gateway", "timeout", "timed out"
        )
        return busyKeywords.any { msg.contains(it) }
    }

    private fun isAlreadySelectedHint(message: String?): Boolean {
        val msg = message.orEmpty()
        return msg.contains("已选") || msg.contains("重复选")
    }

    private fun matchesSelectedItem(
        item: SelectedCourseItem,
        section: TeachingClass,
        course: SelectionCourse? = null
    ): Boolean {
        if (item.jxbId.isNotBlank() && section.jxbId.isNotBlank()) {
            return item.jxbId == section.jxbId
        }
        val classMatch = item.className.isNotBlank() &&
            section.className.isNotBlank() &&
            item.className.trim().equals(section.className.trim(), ignoreCase = true)
        if (!classMatch) return false
        if (course != null && item.courseId.isNotBlank() && course.courseId.isNotBlank()) {
            return item.courseId.trim().equals(course.courseId.trim(), ignoreCase = true)
        }
        return true
    }

    private fun matchesOldSelected(
        item: SelectedCourseItem,
        oldSelected: SelectedCourseItem
    ): Boolean {
        if (item.jxbId.isNotBlank() && oldSelected.jxbId.isNotBlank()) {
            return item.jxbId == oldSelected.jxbId
        }
        return item.className.isNotBlank() &&
            oldSelected.className.isNotBlank() &&
            item.className.trim().equals(oldSelected.className.trim(), ignoreCase = true)
    }

    private class SessionRecoveryBudget(
        private val refresher: (suspend () -> Boolean)?,
        private val maxRefreshes: Int = 2
    ) {
        private var used = 0

        suspend fun tryRecover(message: String?): Boolean {
            val fn = refresher ?: return false
            if (used >= maxRefreshes || !isRecoverableSessionDropError(message)) return false
            used++
            return try {
                fn()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun querySelectedWithRetry(
        context: Context,
        selCtx: SelectionContext,
        maxAttempts: Int = 2,
        retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
        sessionRecovery: SessionRecoveryBudget
    ): Result<List<SelectedCourseItem>> {
        var lastResult: Result<List<SelectedCourseItem>>? = null
        for (attempt in 1..maxAttempts.coerceAtLeast(1)) {
            val res = try {
                CourseSelectionService.querySelectedCourses(selCtx, context = context)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (res.isSuccess) return res
            lastResult = res
            val err = res.exceptionOrNull()
            if (attempt >= maxAttempts) return res
            val recovered = sessionRecovery.tryRecover(err?.message)
            if (!recovered && !isTransientNetworkFailure(err)) return res
            if (retryBaseDelayMs > 0L) delay(retryBaseDelayMs * (1L shl (attempt - 1)))
        }
        return lastResult ?: Result.failure(IllegalStateException("查询已选课程失败"))
    }

    internal suspend fun switchClass(
        context: Context,
        owner: String,
        oldSelected: SelectedCourseItem,
        tab: SelectionCategoryTab,
        selCtx: SelectionContext,
        course: SelectionCourse,
        targetId: String
    ): AtomicSwitchResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val guard = ClassSwitchGuard.forAccount(app, owner, selCtx)
        fun sessionMatches() = guard.stillOwner() && JwglClient.getSessionOwnerStudentId() == owner
        guard.run(oldSelected.jxbId, targetId, refresh = {
            if (!JwglClient.ensureSelectionSessionMatchesActiveAccount(app) || !sessionMatches()) {
                return@run Result.failure(IllegalStateException("无法确认登录账号"))
            }
            CourseSelectionService.queryTeachingClasses(tab, selCtx, course, context = app, forceRefresh = true)
        }) { target, classes, mark ->
            executeAtomicClassSwitch(app, oldSelected, tab, selCtx, course, target, classes, mark, ::sessionMatches) {
                guard.stillOwner() && CourseSelectionService.recoverSelectionSession(app, warmIndex = true)
            }
        }
    }

    private suspend fun executeAtomicClassSwitch(
        context: Context,
        oldSelected: SelectedCourseItem,
        tab: SelectionCategoryTab,
        selCtx: SelectionContext,
        course: SelectionCourse,
        newSec: TeachingClass,
        allClasses: List<TeachingClass>,
        mark: (String) -> Unit,
        stillOwner: () -> Boolean,
        sessionRefresh: (suspend () -> Boolean)? = null
    ): AtomicSwitchResult {
        val appCtx = context.applicationContext
        val recovery = SessionRecoveryBudget(sessionRefresh, maxRefreshes = 2)

        if (newSec.remainingCapacity <= 0) {
            return AtomicSwitchResult(
                EntryStatus.FAILED,
                "新班【${newSec.className.ifBlank { newSec.jxbbh }}】已满员（余量 0/${newSec.capacity}），已保底保留原班"
            )
        }

        val rollbackSection = allClasses.firstOrNull {
            it.jxbId == oldSelected.jxbId && it.doJxbId.isNotBlank()
        } ?: TeachingClass(
            jxbId = oldSelected.jxbId,
            doJxbId = oldSelected.doJxbId.ifBlank { oldSelected.jxbId },
            className = oldSelected.className,
            teacherInfo = oldSelected.teacherInfo,
            scheduleTime = oldSelected.scheduleTime,
            location = oldSelected.location,
            campus = newSec.campus,
            capacity = 0,
            selectedCount = 0,
            remainingCapacity = 1,
            credit = oldSelected.credit,
            collegeName = course.collegeName,
            teachingMode = ""
        )

        suspend fun dropOld(): Result<SelectionOperationResult> = try {
            if (!stillOwner()) throw CancellationException("账号已切换")
            CourseSelectionService.dropCourse(oldSelected, appCtx, stillOwner)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }

        suspend fun selectSec(sec: TeachingClass): Result<SelectionOperationResult> = try {
            if (!stillOwner()) throw CancellationException("账号已切换")
            CourseSelectionService.selectCourse(tab, selCtx, course, sec, appCtx, stillOwner)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }

        // Step 1: Drop old class
        var dropRes = dropOld()
        var dropOp = dropRes.getOrNull()
        val dropErrMsg = dropOp?.message ?: dropRes.exceptionOrNull()?.message
        if (!(dropRes.isSuccess && dropOp?.isSuccess == true) &&
            isRecoverableSessionDropError(dropErrMsg) &&
            recovery.tryRecover(dropErrMsg)
        ) {
            dropRes = dropOld()
            dropOp = dropRes.getOrNull()
        }

        val dropConfirmed = if (dropRes.isSuccess && dropOp?.isSuccess == true) {
            true
        } else if (dropRes.isSuccess && !isTransientBusinessBusyMessage(dropOp?.message)) {
            return AtomicSwitchResult(
                EntryStatus.FAILED,
                "原班退选失败（${dropOp?.message ?: "系统拒绝退选"}），原班未受影响"
            )
        } else if (dropRes.isFailure && isRecoverableSessionDropError(dropRes.exceptionOrNull()?.message)) {
            return AtomicSwitchResult(
                EntryStatus.FAILED,
                "原班退选未执行（${dropRes.exceptionOrNull()?.message ?: "会话已失效"}），原班未受影响"
            )
        } else {
            delay(DEFAULT_RETRY_BASE_DELAY_MS)
            val verifyRes = querySelectedWithRetry(appCtx, selCtx, sessionRecovery = recovery)
            if (verifyRes.isFailure) {
                return AtomicSwitchResult(
                    EntryStatus.FAILED,
                    "⚠️ 原班退选超时且无法核实已选清单，请立即核对原班状态！",
                    isHighAlertRollbackFailure = true
                )
            }
            if (verifyRes.getOrNull()?.any { matchesOldSelected(it, oldSelected) } != true) {
                true
            } else {
                val dropRes2 = dropOld()
                val dropOp2 = dropRes2.getOrNull()
                if (dropRes2.isSuccess && dropOp2?.isSuccess == true) {
                    true
                } else if (dropRes2.isSuccess && !isTransientBusinessBusyMessage(dropOp2?.message)) {
                    return AtomicSwitchResult(
                        EntryStatus.FAILED,
                        "原班退选失败（${dropOp2?.message ?: "系统拒绝退选"}），原班未受影响"
                    )
                } else {
                    val verifyRes2 = querySelectedWithRetry(appCtx, selCtx, sessionRecovery = recovery)
                    if (verifyRes2.isFailure) {
                        return AtomicSwitchResult(
                            EntryStatus.FAILED,
                            "⚠️ 原班退选重试超时且无法核实状态，请立即核对原班！",
                            isHighAlertRollbackFailure = true
                        )
                    }
                    if (verifyRes2.getOrNull()?.any { matchesOldSelected(it, oldSelected) } != true) {
                        true
                    } else {
                        return AtomicSwitchResult(
                            EntryStatus.FAILED,
                            "原班退选连续 2 次失败，已核实原班安全保留"
                        )
                    }
                }
            }
        }
        if (!dropConfirmed) {
            return AtomicSwitchResult(EntryStatus.FAILED, "原班退选未确认，已中止换班")
        }

        // Step 2: Select new class
        mark("选入新班")
        var newFailMsg = "名额已满"
        var hadUncertainNewSelect = false
        for (attempt in 1..SWITCH_NEW_SELECT_MAX_ATTEMPTS) {
            val selectNewRes = selectSec(newSec)
            val selectNewOp = selectNewRes.getOrNull()
            if (selectNewRes.isSuccess && selectNewOp?.isSuccess == true) {
                return AtomicSwitchResult(
                    EntryStatus.SUCCESS,
                    "换班成功：已退【${oldSelected.className.ifBlank { oldSelected.jxbId }}】并选入【${newSec.className.ifBlank { newSec.jxbbh }}】"
                )
            }
            if (selectNewRes.isFailure) hadUncertainNewSelect = true
            newFailMsg = selectNewOp?.message ?: selectNewRes.exceptionOrNull()?.message ?: "名额已满"
            if (attempt >= SWITCH_NEW_SELECT_MAX_ATTEMPTS) break
            if (isRecoverableSessionDropError(newFailMsg)) {
                if (recovery.tryRecover(newFailMsg)) {
                    delay(350L)
                    continue
                }
                break
            }
            val retryable = (selectNewRes.isFailure && isTransientNetworkFailure(selectNewRes.exceptionOrNull())) ||
                (selectNewRes.isSuccess && isTransientBusinessBusyMessage(selectNewOp?.message))
            if (!retryable) break
            delay(350L)
        }

        if (hadUncertainNewSelect) {
            val verifyNewRes = try {
                CourseSelectionService.querySelectedCourses(selCtx, context = appCtx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
            val verifiedList = verifyNewRes.getOrNull()
            if (verifiedList != null) {
                if (verifiedList.any { matchesSelectedItem(it, newSec, course) }) {
                    return AtomicSwitchResult(
                        EntryStatus.SUCCESS,
                        "换班成功（超时后核实教务已录入新班【${newSec.className.ifBlank { newSec.jxbbh }}】）"
                    )
                }
                if (verifiedList.any { matchesOldSelected(it, oldSelected) }) {
                    return AtomicSwitchResult(
                        EntryStatus.ROLLED_BACK,
                        "新班选入失败，核实原班【${oldSelected.className.ifBlank { oldSelected.courseName }}】仍在已选清单"
                    )
                }
            }
        }

        // Step 3: Roll back to original class
        mark("恢复原班")
        var rbFailMsg = "回滚响应失败"
        var hadUncertainRollback = false
        for (rbAttempt in 1..ROLLBACK_MAX_ATTEMPTS) {
            val rollbackRes = selectSec(rollbackSection)
            val rollbackOp = rollbackRes.getOrNull()
            if (rollbackRes.isSuccess && rollbackOp?.isSuccess == true) {
                val msg = if (rbAttempt == 1) {
                    "新班选入失败（$newFailMsg），已自动选回原班【${oldSelected.className.ifBlank { oldSelected.courseName }}】"
                } else {
                    "新班选入失败（$newFailMsg），第 $rbAttempt 次重试成功选回原班【${oldSelected.className.ifBlank { oldSelected.courseName }}】"
                }
                SelectionDiagnosticLogger.record(
                    appCtx,
                    "SWITCH",
                    "换班回滚成功 《${course.courseName}》 rbAttempt=$rbAttempt newFail=$newFailMsg"
                )
                return AtomicSwitchResult(EntryStatus.ROLLED_BACK, msg)
            }
            if (rollbackRes.isFailure || isAlreadySelectedHint(rollbackOp?.message)) {
                hadUncertainRollback = true
            }
            rbFailMsg = rollbackOp?.message ?: rollbackRes.exceptionOrNull()?.message ?: "回滚响应失败"
            if (rbAttempt >= ROLLBACK_MAX_ATTEMPTS) break
            if (isRecoverableSessionDropError(rbFailMsg)) {
                if (recovery.tryRecover(rbFailMsg)) continue
                break
            }
            val retryable = (rollbackRes.isFailure && isTransientNetworkFailure(rollbackRes.exceptionOrNull())) ||
                (rollbackRes.isSuccess && isTransientBusinessBusyMessage(rollbackOp?.message))
            if (!retryable) break
            delay(if (rbAttempt == 1) 400L else 900L)
        }

        if (hadUncertainRollback) {
            val verifyRbRes = querySelectedWithRetry(appCtx, selCtx, sessionRecovery = recovery)
            val verifiedList = verifyRbRes.getOrNull()
            if (verifiedList != null) {
                if (verifiedList.any { matchesOldSelected(it, oldSelected) }) {
                    return AtomicSwitchResult(
                        EntryStatus.ROLLED_BACK,
                        "新班选入失败，超时后核实原班【${oldSelected.className.ifBlank { oldSelected.courseName }}】仍在已选清单"
                    )
                }
                if (verifiedList.any { matchesSelectedItem(it, newSec, course) }) {
                    return AtomicSwitchResult(
                        EntryStatus.SUCCESS,
                        "超时后核实教务已录入新班【${newSec.className.ifBlank { newSec.jxbbh }}】"
                    )
                }
            }
        }

        SelectionDiagnosticLogger.record(
            appCtx,
            "SWITCH_ROLLBACK_FAIL",
            "⚠️ 换班与回滚双失败 《${course.courseName}》 newFail=$newFailMsg rbFail=$rbFailMsg",
            immediateFlush = true
        )
        return AtomicSwitchResult(
            EntryStatus.FAILED,
            "⚠️ 新班失败（$newFailMsg），且自动选回原班失败（$rbFailMsg），请立刻去教务系统手动确认！",
            isHighAlertRollbackFailure = true
        )
    }
}

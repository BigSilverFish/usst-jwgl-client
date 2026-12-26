package cn.edu.usst.jwgl.ui.sandbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import cn.edu.usst.jwgl.data.local.SandboxPlanManager
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 选课沙盘多方案管理弹窗（切换 / 新建 / 复制 / 重命名 / 删除）
 */
object SandboxPlanDialog {

    fun show(
        context: Context,
        semesterCode: String,
        currentPlan: SandboxPlan,
        presetEntries: List<SandboxEntry>,
        planManager: SandboxPlanManager,
        onPlanChanged: (SandboxPlan) -> Unit
    ) {
        val plans = planManager.loadPlans(semesterCode).ifEmpty { listOf(currentPlan) }
        val labels = plans.map { p ->
            val activeTag = if (p.id == currentPlan.id) "★ " else "   "
            val actionCount = p.pendingActionEntries().size
            val credits = "%.1f".format(p.activeNonReplacedCredits())
            "$activeTag${p.name}（预选${actionCount}门 · ${credits}学分）"
        }.toTypedArray()

        MaterialAlertDialogBuilder(context)
            .setTitle("沙盘预选方案 · $semesterCode")
            .setItems(labels) { _, which ->
                val chosen = plans[which]
                planManager.setActivePlan(semesterCode, chosen.id)
                onPlanChanged(chosen)
            }
            .setPositiveButton("新建/导入") { _, _ ->
                showCreateOrCopyDialog(context, semesterCode, currentPlan, presetEntries, planManager, onPlanChanged)
            }
            .setNeutralButton("管理/导出") { _, _ ->
                showManageCurrentDialog(context, semesterCode, currentPlan, planManager, onPlanChanged)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showCreateOrCopyDialog(
        context: Context,
        semesterCode: String,
        currentPlan: SandboxPlan,
        presetEntries: List<SandboxEntry>,
        planManager: SandboxPlanManager,
        onPlanChanged: (SandboxPlan) -> Unit
    ) {
        val options = arrayOf(
            "从当前方案复制（保留全部预选与换班）",
            "新建空白方案（仅含官方预置底图）",
            "从 JSON 文本导入分享方案"
        )
        MaterialAlertDialogBuilder(context)
            .setTitle("创建或导入方案")
            .setItems(options) { _, which ->
                if (which == 2) {
                    showImportJsonDialog(context, semesterCode, presetEntries, planManager, onPlanChanged)
                    return@setItems
                }
                val input = EditText(context).apply {
                    hint = "输入方案名称，如 备选方案 A"
                    setText(if (which == 0) "${currentPlan.name} 副本" else "备选方案")
                    setSelection(text.length)
                }
                val container = LinearLayout(context).apply {
                    val pad = (20 * context.resources.displayMetrics.density).toInt()
                    setPadding(pad, pad / 2, pad, 0)
                    addView(input)
                }
                MaterialAlertDialogBuilder(context)
                    .setTitle("命名新方案")
                    .setView(container)
                    .setPositiveButton("确定") { _, _ ->
                        val name = input.text.toString().trim().ifBlank { "备选方案" }
                        val created = if (which == 0) {
                            planManager.duplicatePlan(currentPlan, name, activate = true)
                        } else {
                            planManager.createPlan(name, semesterCode, presetEntries, activate = true)
                        }
                        onPlanChanged(created)
                        Toast.makeText(context, "已创建并切换至「${created.name}」", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showImportJsonDialog(
        context: Context,
        semesterCode: String,
        presetEntries: List<SandboxEntry>,
        planManager: SandboxPlanManager,
        onPlanChanged: (SandboxPlan) -> Unit
    ) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()

        val input = EditText(context).apply {
            hint = "粘贴好友分享的方案 JSON..."
            minLines = 3
            maxLines = 8
            if (clipText.startsWith("{") && clipText.contains("\"entries\"")) {
                setText(clipText)
            }
        }
        val container = LinearLayout(context).apply {
            val pad = (20 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("导入分享方案 (JSON)")
            .setView(container)
            .setPositiveButton("导入") { _, _ ->
                val raw = input.text.toString()
                planManager.importAndActivatePlan(raw, semesterCode, presetEntries)
                    .onSuccess { imported ->
                        onPlanChanged(imported)
                        Toast.makeText(
                            context,
                            "已导入并切换至「${imported.name}」",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    .onFailure { err ->
                        Toast.makeText(context, err.message ?: "导入失败", Toast.LENGTH_LONG).show()
                    }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showManageCurrentDialog(
        context: Context,
        semesterCode: String,
        currentPlan: SandboxPlan,
        planManager: SandboxPlanManager,
        onPlanChanged: (SandboxPlan) -> Unit
    ) {
        val actions = arrayOf(
            "导出分享 JSON（复制到剪贴板）",
            "重命名当前方案",
            "删除当前方案"
        )
        MaterialAlertDialogBuilder(context)
            .setTitle("管理「${currentPlan.name}」")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        val json = SandboxPlanManager.exportShareJson(currentPlan)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("SandboxPlanJson", json))
                        Toast.makeText(
                            context,
                            "已复制方案 JSON（含 ${currentPlan.pendingActionEntries().size} 门预选，已脱敏个人底图）",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    1 -> {
                        val input = EditText(context).apply {
                            setText(currentPlan.name)
                            setSelection(text.length)
                        }
                        val container = LinearLayout(context).apply {
                            val pad = (20 * context.resources.displayMetrics.density).toInt()
                            setPadding(pad, pad / 2, pad, 0)
                            addView(input)
                        }
                        MaterialAlertDialogBuilder(context)
                            .setTitle("重命名方案")
                            .setView(container)
                            .setPositiveButton("保存") { _, _ ->
                                val newName = input.text.toString().trim()
                                if (newName.isNotEmpty()) {
                                    planManager.renamePlan(semesterCode, currentPlan.id, newName)
                                    currentPlan.name = newName
                                    onPlanChanged(currentPlan)
                                }
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                    else -> {
                        val plans = planManager.loadPlans(semesterCode)
                        if (plans.size <= 1) {
                            Toast.makeText(context, "至少保留一个沙盘方案", Toast.LENGTH_SHORT).show()
                            return@setItems
                        }
                        MaterialAlertDialogBuilder(context)
                            .setTitle("删除方案")
                            .setMessage("确认删除「${currentPlan.name}」吗？该操作不可撤销。")
                            .setPositiveButton("删除") { _, _ ->
                                val next = planManager.deletePlan(semesterCode, currentPlan.id)
                                if (next != null) {
                                    onPlanChanged(next)
                                    Toast.makeText(context, "已删除并切换至「${next.name}」", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}

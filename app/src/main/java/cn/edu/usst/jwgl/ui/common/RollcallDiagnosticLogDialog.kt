package cn.edu.usst.jwgl.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import cn.edu.usst.jwgl.util.RollcallDiagnosticLogger
import com.google.android.material.dialog.MaterialAlertDialogBuilder

object RollcallDiagnosticLogDialog {

    fun show(context: Context, onCleared: (() -> Unit)? = null) {
        val count = RollcallDiagnosticLogger.entryCount(context)
        val text = if (count > 0) {
            RollcallDiagnosticLogger.exportText(context)
        } else {
            "暂无签到诊断日志。\n\n当检测到畅课正在进行的签到或执行签到、核实状态后，这里会自动记录脱敏协议日志（不含学号、姓名、坐标、Cookie 或口令）。"
        }

        val density = context.resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (12 * density).toInt()

        val tv = TextView(context).apply {
            this.text = text
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(padH, padV, padH, padV)
        }
        val scrollView = ScrollView(context).apply {
            addView(tv)
        }

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle("签到诊断日志（${count} 条）")
            .setView(scrollView)
            .setPositiveButton("一键复制") { _, _ ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("rollcall_diagnostic_log", text))
                Toast.makeText(context, "已复制签到诊断日志", Toast.LENGTH_SHORT).show()
            }

        if (count > 0) {
            builder.setNeutralButton("导出 .txt") { _, _ ->
                try {
                    val file = RollcallDiagnosticLogger.writeExportFile(context)
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "签到诊断日志")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "导出签到诊断日志"))
                } catch (_: Exception) {
                    Toast.makeText(context, "导出失败，请使用「一键复制」", Toast.LENGTH_SHORT).show()
                }
            }
            builder.setNegativeButton("清空") { _, _ ->
                RollcallDiagnosticLogger.clear(context)
                Toast.makeText(context, "已清空签到诊断日志", Toast.LENGTH_SHORT).show()
                onCleared?.invoke()
            }
        } else {
            builder.setNegativeButton("关闭", null)
        }

        builder.show()
    }
}

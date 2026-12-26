package cn.edu.usst.jwgl.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.util.SelectionDiagnosticLogger
import cn.edu.usst.jwgl.util.SelectionLogCategory
import com.google.android.material.dialog.MaterialAlertDialogBuilder

object SelectionDiagnosticLogDialog {

    fun show(context: Context, onCleared: (() -> Unit)? = null) {
        val totalCount = SelectionDiagnosticLogger.entryCount(context)
        var currentCategory = SelectionLogCategory.ALL

        val density = context.resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (10 * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * density).toInt(), 0, 0)
        }

        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(padH, (2 * density).toInt(), padH, (8 * density).toInt())
        }
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        }
        root.addView(chipScroll)

        val tvLog = TextView(context).apply {
            textSize = 11.2f
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTextIsSelectable(true)
            setPadding(padH, padV, padH, padV)
        }
        val maxScrollHeight = (380 * density).toInt()
        val scrollView = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxScrollHeight
            )
            addView(tvLog)
        }
        root.addView(scrollView)

        val chipViews = mutableMapOf<SelectionLogCategory, TextView>()

        fun currentDisplayText(): String {
            if (totalCount <= 0) {
                return "暂无选课诊断日志。\n\n当执行实时选课、退选、换班或网络异常排查时，这里会自动记录脱敏诊断日志（不含学号、姓名、密码、Cookie、CASTGC 或 JSESSIONID）。"
            }
            val filtered = SelectionDiagnosticLogger.getLines(context, currentCategory)
            return if (filtered.isEmpty()) {
                "当前筛选「${currentCategory.label}」下暂无记录（总计 $totalCount 条）。"
            } else {
                SelectionDiagnosticLogger.exportText(context, currentCategory)
            }
        }

        fun updateChipStyles() {
            val activeBg = ContextCompat.getColor(context, R.color.primary_container)
            val activeFg = ContextCompat.getColor(context, R.color.on_primary_container)
            val idleBg = ContextCompat.getColor(context, R.color.surface_container)
            val idleFg = ContextCompat.getColor(context, R.color.text_secondary)
            chipViews.forEach { (cat, tv) ->
                val selected = cat == currentCategory
                tv.backgroundTintList = ColorStateList.valueOf(if (selected) activeBg else idleBg)
                tv.setTextColor(if (selected) activeFg else idleFg)
            }
        }

        fun renderLog() {
            tvLog.text = currentDisplayText()
            scrollView.post {
                scrollView.fullScroll(View.FOCUS_DOWN)
            }
        }

        val visibleCategories = SelectionLogCategory.entries
        visibleCategories.forEach { cat ->
            val chip = TextView(context).apply {
                text = cat.label
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setBackgroundResource(R.drawable.bg_badge_rounded)
                setPadding(
                    (11 * density).toInt(),
                    (5 * density).toInt(),
                    (11 * density).toInt(),
                    (5 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (6 * density).toInt()
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    currentCategory = cat
                    updateChipStyles()
                    renderLog()
                }
            }
            chipViews[cat] = chip
            chipRow.addView(chip)
        }

        updateChipStyles()
        renderLog()

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle("选课诊断日志（${totalCount} 条）")
            .setView(root)
            .setPositiveButton("一键复制") { _, _ ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("selection_diagnostic_log", currentDisplayText()))
                Toast.makeText(context, "已复制选课诊断日志", Toast.LENGTH_SHORT).show()
            }

        if (totalCount > 0) {
            builder.setNeutralButton("导出 .txt") { _, _ ->
                try {
                    val file = SelectionDiagnosticLogger.writeExportFile(context, currentCategory)
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "选课诊断日志")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "导出选课诊断日志"))
                } catch (_: Exception) {
                    Toast.makeText(context, "导出失败，请使用「一键复制」", Toast.LENGTH_SHORT).show()
                }
            }
            builder.setNegativeButton("清空") { _, _ ->
                SelectionDiagnosticLogger.clear(context)
                Toast.makeText(context, "已清空选课诊断日志", Toast.LENGTH_SHORT).show()
                onCleared?.invoke()
            }
        } else {
            builder.setNegativeButton("关闭", null)
        }

        builder.show()
    }
}

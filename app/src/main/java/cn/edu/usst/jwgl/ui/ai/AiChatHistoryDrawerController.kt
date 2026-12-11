package cn.edu.usst.jwgl.ui.ai

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.livemedia.llm.LlmChatClient
import com.google.android.material.snackbar.Snackbar
import kotlin.math.max
import kotlin.math.min

/**
 * Right-side slide-out session drawer for [AiChatActivity], supporting real-time search,
 * date bucketing, active highlight, single-item rename/delete with Snackbar undo,
 * and confirmation-guarded clear-all.
 */
class AiChatHistoryDrawerController(
    private val activity: AppCompatActivity,
    private val drawerLayout: DrawerLayout,
    private val snackbarAnchor: View,
    private val sessionStore: AiChatSessionStore,
    private val onSelectSession: (StoredChatSession) -> Unit,
    private val onNewChat: () -> Unit,
    private val onActiveSessionRenamed: (sessionId: String, newTitle: String) -> Unit,
    private val onActiveSessionDeleted: () -> Unit
) {

    val drawerView: LinearLayout
    private val headerRow: LinearLayout
    private val footerRow: LinearLayout
    private val etSearch: EditText
    private val btnClearSearch: ImageButton
    private val rvSessions: RecyclerView
    private val tvEmptyState: TextView
    private val tvCountSummary: TextView
    private val btnClearAll: LinearLayout

    private var activeSessionId: String = ""
    private var searchQuery: String = ""

    private val surfaceColor = ContextCompat.getColor(activity, R.color.surface)
    private val surfaceVar = ContextCompat.getColor(activity, R.color.surface_variant)
    private val primaryColor = ContextCompat.getColor(activity, R.color.primary)
    private val primaryContainer = ContextCompat.getColor(activity, R.color.primary_container)
    private val onPrimaryContainer = ContextCompat.getColor(activity, R.color.on_primary_container)
    private val textPrimary = ContextCompat.getColor(activity, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(activity, R.color.text_secondary)
    private val borderColor = ContextCompat.getColor(activity, R.color.border)

    private fun dp(v: Int): Int = AiChatUiHelper.dp(activity, v)

    private val adapter = SessionAdapter()

    init {
        val drawerWidth = min(dp(316), (activity.resources.displayMetrics.widthPixels * 0.82f).toInt())
        drawerView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceColor)
            isClickable = true
            isFocusable = true
            elevation = dp(12).toFloat()
            layoutParams = DrawerLayout.LayoutParams(
                drawerWidth,
                ViewGroup.LayoutParams.MATCH_PARENT,
                GravityCompat.END
            )
        }

        // Top Header: Title + Close
        headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(8))
        }
        val tvTitle = TextView(activity).apply {
            text = "历史对话"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClose = AiChatUiHelper.buildIconButton(
            activity = activity,
            iconRes = R.drawable.ic_close,
            tintColor = textSecondary,
            contentDesc = "关闭历史侧栏",
            sizeDp = 36,
            paddingDp = 8
        ) { close() }
        headerRow.addView(tvTitle)
        headerRow.addView(btnClose)
        drawerView.addView(headerRow)

        // Prominent New Chat CTA
        val btnNewChat = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(primaryContainer)
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(16), dp(2), dp(16), dp(10))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                close()
                onNewChat()
            }
        }
        btnNewChat.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_ai_new_chat)
            imageTintList = ColorStateList.valueOf(onPrimaryContainer)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(7) }
        })
        btnNewChat.addView(TextView(activity).apply {
            text = "新建对话"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onPrimaryContainer)
        })
        drawerView.addView(btnNewChat)

        // Live Search Box
        val searchBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(surfaceVar)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(999).toFloat()
            }
            setPadding(dp(12), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(16), 0, dp(16), dp(8))
            }
        }
        searchBox.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(textSecondary)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(7) }
        })
        etSearch = EditText(activity).apply {
            hint = "搜索标题或对话内容..."
            setHintTextColor(textSecondary)
            setTextColor(textPrimary)
            textSize = 13f
            maxLines = 1
            isSingleLine = true
            background = null
            setPadding(0, dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    btnClearSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                    refresh(activeSessionId)
                }
            })
        }
        btnClearSearch = AiChatUiHelper.buildIconButton(
            activity = activity,
            iconRes = R.drawable.ic_close,
            tintColor = textSecondary,
            contentDesc = "清空搜索",
            sizeDp = 28,
            paddingDp = 6
        ) {
            etSearch.setText("")
        }.apply {
            visibility = View.GONE
        }
        searchBox.addView(etSearch)
        searchBox.addView(btnClearSearch)
        drawerView.addView(searchBox)

        drawerView.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(borderColor)
        })

        // Grouped Sessions RecyclerView + Empty placeholder
        rvSessions = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            clipToPadding = false
            setPadding(dp(12), dp(6), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            adapter = this@AiChatHistoryDrawerController.adapter
        }
        tvEmptyState = TextView(activity).apply {
            text = "暂无历史对话"
            textSize = 13f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        drawerView.addView(rvSessions)
        drawerView.addView(tvEmptyState)

        // Bottom Footer: Count + Clear All
        drawerView.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(borderColor)
        })
        footerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(14), dp(12))
        }
        tvCountSummary = TextView(activity).apply {
            textSize = 11.5f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnClearAll = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val selectable = TypedValue()
            activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)
            setBackgroundResource(selectable.resourceId)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { confirmClearAll() }
        }
        btnClearAll.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_delete)
            imageTintList = ColorStateList.valueOf(primaryColor)
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(4) }
        })
        btnClearAll.addView(TextView(activity).apply {
            text = "清空历史"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(primaryColor)
        })
        footerRow.addView(tvCountSummary)
        footerRow.addView(btnClearAll)
        drawerView.addView(footerRow)

        drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerClosed(drawerView: View) {
                hideSearchKeyboard()
            }
        })
    }

    fun isOpen(): Boolean = drawerLayout.isDrawerOpen(GravityCompat.END)

    fun open(currentSessionId: String) {
        refresh(currentSessionId)
        drawerLayout.openDrawer(GravityCompat.END)
    }

    fun close() {
        if (isOpen()) {
            drawerLayout.closeDrawer(GravityCompat.END)
        }
    }

    fun refresh(currentSessionId: String) {
        activeSessionId = currentSessionId
        val allSessions = sessionStore.listSessions()
        val filtered = AiChatSessionStore.filterSessions(allSessions, searchQuery)
        val rows = AiChatSessionStore.groupSessionsByDate(filtered)
        adapter.submitRows(rows)

        tvCountSummary.text = "${allSessions.size} / ${AiChatSessionStore.MAX_SESSIONS} 条记录"
        btnClearAll.visibility = if (allSessions.isEmpty()) View.GONE else View.VISIBLE

        if (rows.isEmpty()) {
            rvSessions.visibility = View.GONE
            tvEmptyState.visibility = View.VISIBLE
            tvEmptyState.text = if (searchQuery.isNotBlank()) "未找到匹配的对话" else "暂无历史对话"
        } else {
            rvSessions.visibility = View.VISIBLE
            tvEmptyState.visibility = View.GONE
        }
    }

    fun applyInsets(insets: WindowInsetsCompat) {
        val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        headerRow.setPadding(dp(16), sysBars.top + dp(10), dp(10), dp(8))
        footerRow.setPadding(dp(16), dp(10), dp(14), max(sysBars.bottom, ime.bottom) + dp(12))
    }

    private fun hideSearchKeyboard() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
    }

    private fun confirmClearAll() {
        val count = sessionStore.listSessions().size
        if (count == 0) return
        AlertDialog.Builder(activity)
            .setTitle("清空全部历史对话")
            .setMessage("确定删除全部 $count 条对话记录？此操作无法撤销。")
            .setPositiveButton("确定清空") { _, _ ->
                sessionStore.clearAll()
                close()
                onActiveSessionDeleted()
                Toast.makeText(activity, "已清空历史对话", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showItemMenu(anchor: View, session: StoredChatSession) {
        val popup = PopupMenu(activity, anchor)
        popup.menu.add(0, 1, 0, "重命名")
        popup.menu.add(0, 2, 1, "删除")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showRenameDialog(session)
                2 -> deleteWithUndo(session)
            }
            true
        }
        popup.show()
    }

    private fun showRenameDialog(session: StoredChatSession) {
        val input = EditText(activity).apply {
            setText(session.title)
            setSelection(session.title.length)
            maxLines = 2
        }
        val wrap = android.widget.FrameLayout(activity).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("重命名对话")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val clean = input.text?.toString()?.trim().orEmpty()
                if (clean.isNotEmpty()) {
                    sessionStore.renameSession(session.id, clean)
                    if (session.id == activeSessionId) {
                        onActiveSessionRenamed(session.id, clean)
                    }
                    refresh(activeSessionId)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteWithUndo(session: StoredChatSession) {
        val wasActive = session.id == activeSessionId
        sessionStore.deleteSession(session.id)
        if (wasActive) {
            onActiveSessionDeleted()
        }
        refresh(activeSessionId)
        Snackbar.make(snackbarAnchor, "已删除「${session.title}」", Snackbar.LENGTH_LONG)
            .setAction("撤销") {
                sessionStore.saveSession(session)
                refresh(activeSessionId)
                if (wasActive) {
                    onSelectSession(session)
                }
            }
            .show()
    }

    private inner class SessionAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_HEADER = 0
        private val TYPE_ITEM = 1
        private val rows = mutableListOf<SessionListRow>()

        fun submitRows(newRows: List<SessionListRow>) {
            rows.clear()
            rows.addAll(newRows)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is SessionListRow.Header -> TYPE_HEADER
            is SessionListRow.Item -> TYPE_ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == TYPE_HEADER) {
                val tv = TextView(activity).apply {
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textSecondary)
                    setPadding(dp(6), dp(12), dp(6), dp(4))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    )
                }
                HeaderVH(tv)
            } else {
                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(9), dp(4), dp(9))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                }

                val textCol = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val titleRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val activeDot = View(activity).apply {
                    background = GradientDrawable().apply {
                        setColor(primaryColor)
                        shape = GradientDrawable.OVAL
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                        marginEnd = dp(6)
                    }
                }
                val tvTitle = TextView(activity).apply {
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                titleRow.addView(activeDot)
                titleRow.addView(tvTitle)

                val metaRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(3) }
                }
                val tvMeta = TextView(activity).apply {
                    textSize = 11.5f
                    setTextColor(textSecondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val tvModelTag = TextView(activity).apply {
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(onPrimaryContainer)
                    setPadding(dp(5), dp(1), dp(5), dp(1))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                }
                metaRow.addView(tvMeta)
                metaRow.addView(tvModelTag)

                textCol.addView(titleRow)
                textCol.addView(metaRow)

                val btnMore = AiChatUiHelper.buildIconButton(
                    activity = activity,
                    iconRes = R.drawable.ic_more_vert,
                    tintColor = textSecondary,
                    contentDesc = "更多操作",
                    sizeDp = 32,
                    paddingDp = 6
                ) {}

                card.addView(textCol)
                card.addView(btnMore)
                ItemVH(card, activeDot, tvTitle, tvMeta, tvModelTag, btnMore)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is SessionListRow.Header -> (holder as HeaderVH).tv.text = row.title
                is SessionListRow.Item -> {
                    val h = holder as ItemVH
                    val s = row.session
                    val isActive = s.id == activeSessionId

                    if (isActive) {
                        h.card.background = GradientDrawable().apply {
                            setColor(primaryContainer)
                            cornerRadius = dp(12).toFloat()
                        }
                        h.activeDot.visibility = View.VISIBLE
                        h.tvTitle.setTextColor(onPrimaryContainer)
                        h.tvModelTag.background = GradientDrawable().apply {
                            setColor(surfaceColor)
                            cornerRadius = dp(999).toFloat()
                        }
                    } else {
                        val selectable = TypedValue()
                        activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)
                        h.card.setBackgroundResource(selectable.resourceId)
                        h.activeDot.visibility = View.GONE
                        h.tvTitle.setTextColor(textPrimary)
                        h.tvModelTag.background = GradientDrawable().apply {
                            setColor(primaryContainer)
                            cornerRadius = dp(999).toFloat()
                        }
                    }

                    h.tvTitle.text = s.title
                    h.tvMeta.text = "${row.timeLabel} · ${row.roundCount} 轮对话"

                    val tag = s.modelId.trim()
                    if (tag.isNotEmpty()) {
                        h.tvModelTag.text = tag
                        h.tvModelTag.maxLines = 1
                        h.tvModelTag.ellipsize = TextUtils.TruncateAt.END
                        h.tvModelTag.visibility = View.VISIBLE
                    } else {
                        h.tvModelTag.visibility = View.GONE
                    }

                    h.card.setOnClickListener {
                        close()
                        onSelectSession(s)
                    }
                    h.card.setOnLongClickListener {
                        showItemMenu(h.btnMore, s)
                        true
                    }
                    h.btnMore.setOnClickListener { showItemMenu(h.btnMore, s) }
                }
            }
        }
    }

    private class HeaderVH(val tv: TextView) : RecyclerView.ViewHolder(tv)

    private class ItemVH(
        val card: LinearLayout,
        val activeDot: View,
        val tvTitle: TextView,
        val tvMeta: TextView,
        val tvModelTag: TextView,
        val btnMore: ImageButton
    ) : RecyclerView.ViewHolder(card)
}

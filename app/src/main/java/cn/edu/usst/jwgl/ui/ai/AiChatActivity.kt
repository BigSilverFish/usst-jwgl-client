package cn.edu.usst.jwgl.ui.ai

import cn.edu.usst.jwgl.ui.BaseActivity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.R
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.llm.LlmChatClient
import cn.edu.usst.livemedia.llm.LlmMessage
import cn.edu.usst.livemedia.llm.UsstAiKeyWizardActivity
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Standalone general-purpose AI conversation Activity accessible from
 * "更多功能 - 全校特色服务" (both bottom-bar and navigation-drawer modes).
 */
class AiChatActivity : BaseActivity() {

    companion object {
        private const val MAX_ATTACHED_IMAGES = 4

        fun start(context: Context) {
            context.startActivity(Intent(context, AiChatActivity::class.java))
        }
    }

    private data class ChatTurn(
        val role: String,
        var markdown: String,
        var images: List<String> = emptyList(),
        var streaming: Boolean = false,
        var statusText: String = "",
        var meta: String = ""
    )

    private lateinit var settingsStore: AsrSettingsStore
    private lateinit var sessionStore: AiChatSessionStore

    private var currentModelId: String = LlmChatClient.USST_DEFAULT_MODEL_ID
    private var currentSessionId: String = UUID.randomUUID().toString()
    private var currentSessionTitle: String = ""
    private var activeJob: Job? = null

    private val conversationHistory = mutableListOf<LlmMessage>()
    private val uiTurns = mutableListOf<ChatTurn>()
    private val pendingImages = mutableListOf<String>()

    private var isWebReady = false
    private var pendingScrollMode = "none"
    private var lastRenderMs = 0L

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var historyDrawer: AiChatHistoryDrawerController
    private lateinit var modelChip: AiChatUiHelper.ModelChipViews
    private lateinit var cardOnboarding: MaterialCardView
    private lateinit var progressBar: ProgressBar
    private lateinit var webChat: WebView
    private lateinit var pendingImagesScroll: HorizontalScrollView
    private lateinit var pendingImagesStrip: LinearLayout
    private lateinit var inputContainer: LinearLayout
    private lateinit var etPrompt: EditText
    private lateinit var btnSendOrStop: ImageButton

    private val wizardLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            currentModelId = settingsStore.loadLlmSettings().model.ifBlank { LlmChatClient.USST_DEFAULT_MODEL_ID }
            refreshOnboardingAndHeader()
        } else if (result.resultCode == UsstAiKeyWizardActivity.RESULT_MANUAL_CONFIG) {
            AiSettingsBottomSheet.show(supportFragmentManager) {
                if (!isFinishing && !isDestroyed) {
                    currentModelId = settingsStore.loadLlmSettings().model.ifBlank { LlmChatClient.USST_DEFAULT_MODEL_ID }
                    refreshOnboardingAndHeader()
                }
            }
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null || isFinishing || isDestroyed) return@registerForActivityResult
        if (pendingImages.size >= MAX_ATTACHED_IMAGES) {
            Toast.makeText(this, "单条消息最多附带 $MAX_ATTACHED_IMAGES 张图片", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val dataUrl = AiQuestionImageEncoder.encodeContentUriAsDataUrl(this@AiChatActivity, uri)
            if (isFinishing || isDestroyed) return@launch
            if (dataUrl == null) {
                Toast.makeText(this@AiChatActivity, "图片读取失败或体积过大", Toast.LENGTH_SHORT).show()
                return@launch
            }
            pendingImages.add(dataUrl)
            renderPendingImagesStrip()
        }
    }

    private inner class ChatBridge : AiChatUiHelper.ChatActions {
        @JavascriptInterface
        override fun onCopy(turnIndex: Int) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val text = uiTurns.getOrNull(turnIndex)?.markdown?.takeIf { it.isNotBlank() } ?: return@runOnUiThread
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ai_chat_reply", text))
                Toast.makeText(this@AiChatActivity, "已复制回答", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        override fun onRegenerate() {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                regenerateLastReply()
            }
        }

        @JavascriptInterface
        override fun onSuggestionClick(label: String, prompt: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
                    Toast.makeText(this@AiChatActivity, "演示模式下 AI 助教仅为只读提示", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (activeJob?.isActive == true) return@runOnUiThread
                if (!settingsStore.hasUsableLlmConfig()) {
                    Toast.makeText(this@AiChatActivity, "请先配置上理 AI Key", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                sendMessage(userText = prompt, images = emptyList())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settingsStore = AsrSettingsStore(this)
        sessionStore = AiChatSessionStore(this)
        currentModelId = settingsStore.loadLlmSettings().model.ifBlank { LlmChatClient.USST_DEFAULT_MODEL_ID }

        val surfaceColor = ContextCompat.getColor(this, R.color.surface)
        val surfaceVar = ContextCompat.getColor(this, R.color.surface_variant)
        val surfaceContainerHigh = ContextCompat.getColor(this, R.color.surface_container_high)
        val primaryColor = ContextCompat.getColor(this, R.color.primary)
        val onPrimary = ContextCompat.getColor(this, R.color.on_primary)
        val primaryContainer = ContextCompat.getColor(this, R.color.primary_container)
        val onPrimaryContainer = ContextCompat.getColor(this, R.color.on_primary_container)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        val borderColor = ContextCompat.getColor(this, R.color.border)

        fun dp(v: Int): Int = AiChatUiHelper.dp(this, v)

        val mainContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = DrawerLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(surfaceColor)
        }

        // Top Bar: Back + Curated Model Chip + History + New Chat
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(surfaceColor)
        }
        val btnBack = AiChatUiHelper.buildIconButton(
            activity = this,
            iconRes = R.drawable.ic_arrow_back,
            tintColor = textPrimary,
            contentDesc = "返回",
            sizeDp = 40,
            paddingDp = 8
        ) { finish() }

        modelChip = AiChatUiHelper.buildModelChip(
            context = this,
            surfaceVar = surfaceVar,
            borderColor = borderColor,
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer
        ) {
            AiChatUiHelper.showModelPickerDialog(
                activity = this,
                settingsStore = settingsStore,
                currentModel = activeModelName(),
                title = "切换接入渠道与模型",
                onSelectChannelAndModel = { _, picked ->
                    currentModelId = picked
                    refreshOnboardingAndHeader()
                },
                onOpenFullSettings = {
                    if (!isFinishing && !isDestroyed) {
                        currentModelId = settingsStore.loadLlmSettings().model.ifBlank { LlmChatClient.USST_DEFAULT_MODEL_ID }
                        refreshOnboardingAndHeader()
                    }
                }
            )
        }

        val btnHistory = AiChatUiHelper.buildIconButton(
            activity = this,
            iconRes = R.drawable.ic_ai_history,
            tintColor = textPrimary,
            contentDesc = "历史对话",
            sizeDp = 38,
            paddingDp = 8
        ) {
            hideKeyboard()
            historyDrawer.open(currentSessionId)
        }

        val btnNewChat = AiChatUiHelper.buildIconButton(
            activity = this,
            iconRes = R.drawable.ic_ai_new_chat,
            tintColor = textPrimary,
            contentDesc = "新建对话",
            sizeDp = 38,
            paddingDp = 8
        ) { startNewConversation() }

        topBar.addView(btnBack)
        topBar.addView(modelChip.container)
        topBar.addView(btnHistory)
        topBar.addView(btnNewChat)
        mainContent.addView(topBar)

        mainContent.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(borderColor)
        })

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2))
        }
        mainContent.addView(progressBar)

        cardOnboarding = AiChatUiHelper.buildOnboardingCard(
            context = this,
            surfaceContainerHigh = surfaceContainerHigh,
            primaryColor = primaryColor,
            textPrimary = textPrimary,
            descriptionText = "尚未配置大模型 API Key。可 1 分钟免费登录学校大模型平台 (ai.usst.edu.cn) 自动同步个人 Key 后开始自由对话："
        ) {
            wizardLauncher.launch(UsstAiKeyWizardActivity.createIntent(this))
        }
        mainContent.addView(cardOnboarding)

        webChat = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        AiChatUiHelper.configureChatWebView(webChat, surfaceColor, ChatBridge()) {
            if (isFinishing || isDestroyed) return@configureChatWebView
            isWebReady = true
            webChat.evaluateJavascript("window.applyTheme(${AiChatUiHelper.buildThemeJson(this)});", null)
            flushChatRender(force = true, scrollMode = pendingScrollMode)
        }
        mainContent.addView(webChat)

        mainContent.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(borderColor)
        })

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceColor)
        }

        pendingImagesScroll = HorizontalScrollView(this).apply {
            visibility = View.GONE
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        pendingImagesStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pendingImagesScroll.addView(pendingImagesStrip)
        bottomBar.addView(pendingImagesScroll)

        inputContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(surfaceVar)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(22).toFloat()
            }
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }

        val btnAttachImage = AiChatUiHelper.buildIconButton(
            activity = this,
            iconRes = R.drawable.ic_ai_image,
            tintColor = textSecondary,
            contentDesc = "添加图片",
            sizeDp = 34,
            paddingDp = 6
        ) {
            if (activeJob?.isActive == true) {
                Toast.makeText(this, "请等待当前回复完成", Toast.LENGTH_SHORT).show()
            } else {
                pickImageLauncher.launch("image/*")
            }
        }

        etPrompt = EditText(this).apply {
            hint = "输入消息，支持公式、代码与看图..."
            setHintTextColor(textSecondary)
            setTextColor(textPrimary)
            textSize = 14f
            maxLines = 5
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setHorizontallyScrolling(false)
            setPadding(dp(4), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    handleSendOrStopClick()
                    true
                } else {
                    false
                }
            }
        }

        btnSendOrStop = AiChatUiHelper.buildSendStopButton(this, primaryColor, onPrimary) {
            handleSendOrStopClick()
        }

        inputContainer.addView(btnAttachImage)
        inputContainer.addView(etPrompt)
        inputContainer.addView(btnSendOrStop)
        bottomBar.addView(inputContainer)
        mainContent.addView(bottomBar)

        drawerLayout = DrawerLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setScrimColor(0x66000000)
        }
        drawerLayout.addView(mainContent)
        historyDrawer = AiChatHistoryDrawerController(
            activity = this,
            drawerLayout = drawerLayout,
            snackbarAnchor = mainContent,
            sessionStore = sessionStore,
            onSelectSession = { session -> loadSession(session) },
            onNewChat = { startNewConversation() },
            onActiveSessionRenamed = { id, newTitle ->
                if (id == currentSessionId) {
                    currentSessionTitle = newTitle
                }
            },
            onActiveSessionDeleted = { startNewConversation() }
        )
        drawerLayout.addView(historyDrawer.drawerView)

        setContentView(drawerLayout)
        AiChatUiHelper.applyEdgeToEdge(this, drawerLayout, topBar, bottomBar) { insets ->
            historyDrawer.applyInsets(insets)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (historyDrawer.isOpen()) {
                    historyDrawer.close()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        restoreMostRecentSessionIfAny()
        refreshOnboardingAndHeader()
        AiChatUiHelper.updateSendStopButton(btnSendOrStop, isStreaming = false)
        flushChatRender(force = true, scrollMode = "none")
    }

    private fun activeModelName(): String {
        val raw = currentModelId.ifBlank { LlmChatClient.USST_DEFAULT_MODEL_ID }
        if (pendingImages.isNotEmpty() || uiTurns.any { it.images.isNotEmpty() }) {
            return LlmChatClient.pickVisionModel(raw, settingsStore.loadLlmSettings().endpoint)
        }
        return raw
    }

    private fun refreshOnboardingAndHeader() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            AiChatUiHelper.updateModelChip(
                views = modelChip,
                modelId = "只读演示",
                channelTag = "演示模式"
            )
            cardOnboarding.visibility = View.GONE
            inputContainer.visibility = View.VISIBLE
            etPrompt.isEnabled = false
            etPrompt.hint = "演示模式下 AI 助教仅作只读提示，退出演示后登录可对话"
            btnSendOrStop.isEnabled = false
            btnSendOrStop.alpha = 0.4f
            return
        }
        AiChatUiHelper.updateModelChip(
            views = modelChip,
            modelId = activeModelName(),
            channelTag = AiChatUiHelper.activeChannelTag(settingsStore)
        )
        val configured = settingsStore.hasUsableLlmConfig()
        cardOnboarding.visibility = if (configured) View.GONE else View.VISIBLE
        inputContainer.visibility = if (configured) View.VISIBLE else View.GONE
    }

    private fun renderPendingImagesStrip() {
        pendingImagesStrip.removeAllViews()
        if (pendingImages.isEmpty()) {
            pendingImagesScroll.visibility = View.GONE
            return
        }
        pendingImagesScroll.visibility = View.VISIBLE
        val size = AiChatUiHelper.dp(this, 56)
        val margin = AiChatUiHelper.dp(this, 8)
        val borderColor = ContextCompat.getColor(this, R.color.border)
        val primaryColor = ContextCompat.getColor(this, R.color.primary)

        pendingImages.forEachIndexed { index, dataUrl ->
            val frame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = margin
                }
            }
            val iv = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(size, size)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    setStroke(AiChatUiHelper.dp(this@AiChatActivity, 1), borderColor)
                    cornerRadius = AiChatUiHelper.dp(this@AiChatActivity, 10).toFloat()
                }
                clipToOutline = true
                val b64 = dataUrl.substringAfter("base64,", "")
                runCatching {
                    val decoded = Base64.decode(b64, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(decoded, 0, decoded.size)
                }.getOrNull()?.let { setImageBitmap(it) }
            }
            val btnRemove = TextView(this).apply {
                text = "×"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(primaryColor)
                    shape = GradientDrawable.OVAL
                }
                val bSize = AiChatUiHelper.dp(this@AiChatActivity, 18)
                layoutParams = FrameLayout.LayoutParams(bSize, bSize, Gravity.TOP or Gravity.END).apply {
                    topMargin = AiChatUiHelper.dp(this@AiChatActivity, 2)
                    marginEnd = AiChatUiHelper.dp(this@AiChatActivity, 2)
                }
                setOnClickListener {
                    if (index in pendingImages.indices) {
                        pendingImages.removeAt(index)
                        renderPendingImagesStrip()
                    }
                }
            }
            frame.addView(iv)
            frame.addView(btnRemove)
            pendingImagesStrip.addView(frame)
        }
    }

    private fun handleSendOrStopClick() {
        if (activeJob?.isActive == true) {
            cancelActiveGeneration()
            return
        }
        val query = etPrompt.text?.toString()?.trim().orEmpty()
        if (query.isEmpty() && pendingImages.isEmpty()) return
        if (!settingsStore.hasUsableLlmConfig()) {
            Toast.makeText(this, "请先配置校内 AI Key", Toast.LENGTH_SHORT).show()
            return
        }
        val imagesToSend = pendingImages.toList()
        etPrompt.setText("")
        pendingImages.clear()
        renderPendingImagesStrip()
        hideKeyboard()
        sendMessage(userText = query.ifEmpty { "请分析我发送的图片内容。" }, images = imagesToSend)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(etPrompt.windowToken, 0)
    }

    private fun buildSystemPrompt(extraPrompt: String): String = buildString {
        append("你是上海理工大学（USST）校园助手的通用 AI 伙伴，回答准确、条理清晰、善用 Markdown 排版与 LaTeX 公式（行内用 \$...\$，独立公式用 \$\$...\$\$），代码请标注语言。")
        if (extraPrompt.isNotBlank()) {
            append("\n用户个人偏好要求：").append(extraPrompt.trim())
        }
    }

    private fun sendMessage(userText: String, images: List<String>) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        if (activeJob?.isActive == true || !settingsStore.hasUsableLlmConfig()) return
        if (currentSessionTitle.isBlank()) {
            currentSessionTitle = AiChatSessionStore.deriveTitle(userText, images.size)
        }

        val llm = settingsStore.loadLlmSettings().copy(model = activeModelName())
        val modelLabel = LlmChatClient.displayModelName(llm.model)

        if (conversationHistory.isEmpty()) {
            conversationHistory.add(LlmMessage(role = "system", text = buildSystemPrompt(llm.extraPrompt)))
        }
        conversationHistory.add(LlmMessage(role = "user", text = userText, imageDataUrls = images))
        uiTurns.add(ChatTurn(role = "user", markdown = userText, images = images))

        val replyTurn = ChatTurn(
            role = "assistant",
            markdown = "",
            streaming = true,
            statusText = "正在请求 $modelLabel..."
        )
        uiTurns.add(replyTurn)

        streamIntoTurn(llm, modelLabel, replyTurn, rollbackUserOnFailure = true, scrollOnStart = "force")
    }

    private fun regenerateLastReply() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        if (activeJob?.isActive == true || !settingsStore.hasUsableLlmConfig()) return
        if (uiTurns.isEmpty()) return
        if (uiTurns.last().role == "assistant") {
            uiTurns.removeAt(uiTurns.lastIndex)
        }
        if (conversationHistory.lastOrNull()?.role == "assistant") {
            conversationHistory.removeAt(conversationHistory.lastIndex)
        }
        val llm = settingsStore.loadLlmSettings().copy(model = activeModelName())
        val modelLabel = LlmChatClient.displayModelName(llm.model)
        val replyTurn = ChatTurn(
            role = "assistant",
            markdown = "",
            streaming = true,
            statusText = "正在重新生成 ($modelLabel)..."
        )
        uiTurns.add(replyTurn)
        streamIntoTurn(llm, modelLabel, replyTurn, rollbackUserOnFailure = false, scrollOnStart = "follow")
    }

    private fun streamIntoTurn(
        llm: cn.edu.usst.livemedia.model.LlmSettings,
        modelLabel: String,
        replyTurn: ChatTurn,
        rollbackUserOnFailure: Boolean,
        scrollOnStart: String
    ) {
        progressBar.visibility = View.VISIBLE
        AiChatUiHelper.updateSendStopButton(btnSendOrStop, isStreaming = true)
        flushChatRender(force = true, scrollMode = scrollOnStart)

        activeJob = lifecycleScope.launch {
            try {
                val reply = LlmChatClient.streamChatCompletionMultimodal(
                    settings = llm,
                    messages = conversationHistory.toList(),
                    temperature = 0.4,
                    onThinkingProgress = { thinkingChars ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            replyTurn.statusText = "$modelLabel 深度思考中（$thinkingChars 字）..."
                            flushChatRender(force = false, scrollMode = "follow")
                        }
                    }
                ) { visible, thinking ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (thinking && visible.isEmpty()) {
                            if (!replyTurn.statusText.contains("思考")) {
                                replyTurn.statusText = "$modelLabel 深度思考中..."
                                flushChatRender(force = false, scrollMode = "follow")
                            }
                        } else if (visible.isNotEmpty()) {
                            replyTurn.markdown = visible
                            replyTurn.statusText = "正在输出 (${visible.length} 字)..."
                            flushChatRender(force = false, scrollMode = "follow")
                        }
                    }
                }
                conversationHistory.add(LlmMessage(role = "assistant", text = reply))
                replyTurn.markdown = reply
                replyTurn.streaming = false
                replyTurn.statusText = ""
                replyTurn.meta = modelLabel
                persistCurrentSession()
                flushChatRender(force = true, scrollMode = "follow")
            } catch (_: CancellationException) {
                // Handled in cancelActiveGeneration
            } catch (t: Throwable) {
                if (rollbackUserOnFailure && conversationHistory.lastOrNull()?.role == "user") {
                    conversationHistory.removeAt(conversationHistory.lastIndex)
                }
                replyTurn.streaming = false
                replyTurn.statusText = ""
                replyTurn.meta = "请求失败"
                if (replyTurn.markdown.isBlank()) {
                    replyTurn.markdown = "**请求失败：** ${t.message ?: "请检查网络或大模型配置"}"
                }
                flushChatRender(force = true, scrollMode = "follow")
            } finally {
                progressBar.visibility = View.GONE
                AiChatUiHelper.updateSendStopButton(btnSendOrStop, isStreaming = false)
            }
        }
    }

    private fun cancelActiveGeneration() {
        activeJob?.cancel()
        activeJob = null
        progressBar.visibility = View.GONE
        AiChatUiHelper.updateSendStopButton(btnSendOrStop, isStreaming = false)
        val last = uiTurns.lastOrNull()
        if (last != null && last.streaming) {
            last.streaming = false
            val label = LlmChatClient.displayModelName(activeModelName())
            if (last.markdown.isBlank()) {
                last.statusText = "已停止生成"
            } else {
                last.meta = "已停止 · $label"
                conversationHistory.add(LlmMessage(role = "assistant", text = last.markdown))
                persistCurrentSession()
            }
            flushChatRender(force = true, scrollMode = "none")
        }
    }

    private fun persistCurrentSession() {
        val storedTurns = uiTurns
            .filter { !it.streaming && (it.markdown.isNotBlank() || it.images.isNotEmpty()) }
            .map { StoredChatTurn(role = it.role, markdown = it.markdown, meta = it.meta, imageCount = it.images.size) }
        if (storedTurns.isEmpty()) return
        sessionStore.saveSession(
            StoredChatSession(
                id = currentSessionId,
                title = currentSessionTitle.ifBlank { AiChatSessionStore.deriveTitle(storedTurns.firstOrNull()?.markdown.orEmpty()) },
                updatedAtMs = System.currentTimeMillis(),
                modelId = activeModelName(),
                turns = storedTurns
            )
        )
        if (::historyDrawer.isInitialized && historyDrawer.isOpen()) {
            historyDrawer.refresh(currentSessionId)
        }
    }

    private fun restoreMostRecentSessionIfAny() {
        val latest = sessionStore.listSessions().firstOrNull() ?: return
        loadSession(latest)
    }

    private fun loadSession(session: StoredChatSession) {
        activeJob?.cancel()
        activeJob = null
        currentSessionId = session.id
        currentSessionTitle = session.title
        if (session.modelId.isNotBlank()) {
            currentModelId = session.modelId
        }
        val extraPrompt = settingsStore.loadLlmSettings().extraPrompt
        conversationHistory.clear()
        conversationHistory.add(LlmMessage(role = "system", text = buildSystemPrompt(extraPrompt)))
        uiTurns.clear()
        for (t in session.turns) {
            uiTurns.add(ChatTurn(role = t.role, markdown = t.markdown, meta = t.meta))
            if (t.role == "user" || t.role == "assistant") {
                conversationHistory.add(LlmMessage(role = t.role, text = t.markdown))
            }
        }
        AiChatUiHelper.updateModelChip(
            views = modelChip,
            modelId = activeModelName(),
            channelTag = AiChatUiHelper.activeChannelTag(settingsStore)
        )
        flushChatRender(force = true, scrollMode = "force")
    }

    private fun startNewConversation() {
        activeJob?.cancel()
        activeJob = null
        progressBar.visibility = View.GONE
        AiChatUiHelper.updateSendStopButton(btnSendOrStop, isStreaming = false)
        currentSessionId = UUID.randomUUID().toString()
        currentSessionTitle = ""
        conversationHistory.clear()
        uiTurns.clear()
        pendingImages.clear()
        renderPendingImagesStrip()
        if (::historyDrawer.isInitialized && historyDrawer.isOpen()) {
            historyDrawer.refresh(currentSessionId)
        }
        flushChatRender(force = true, scrollMode = "none")
    }

    private fun flushChatRender(force: Boolean, scrollMode: String = "none") {
        pendingScrollMode = scrollMode
        if (!isWebReady || isFinishing || isDestroyed) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastRenderMs < AiChatUiHelper.STREAM_RENDER_INTERVAL_MS) return
        lastRenderMs = now

        val turnsArr = JSONArray()
        for (turn in uiTurns) {
            val imgsArr = JSONArray()
            turn.images.forEach { imgsArr.put(it) }
            turnsArr.put(
                JSONObject()
                    .put("role", turn.role)
                    .put("markdown", turn.markdown)
                    .put("images", imgsArr)
                    .put("streaming", turn.streaming)
                    .put("statusText", turn.statusText)
                    .put("meta", turn.meta)
            )
        }

        val startersArr = JSONArray()
            .put(
                JSONObject()
                    .put("icon", "derivation")
                    .put("label", "微积分推导")
                    .put("prompt", "用拉格朗日中值定理证明：当 x >= 0 时，sin x <= x，并用清晰步骤说明。")
            )
            .put(
                JSONObject()
                    .put("icon", "code")
                    .put("label", "Python / 算法")
                    .put("prompt", "用 Python 写一个时间复杂度 O(n log n) 的归并排序并解释关键边界条件。")
            )
            .put(
                JSONObject()
                    .put("icon", "feather")
                    .put("label", "润色实验报告")
                    .put("prompt", "帮我把一段实验总结润色得更学术规范，重点突出误差分析与改进方向。")
            )
            .put(
                JSONObject()
                    .put("icon", "book")
                    .put("label", "梳理知识点")
                    .put("prompt", "请用结构化表格对比数字图像处理中均值滤波、高斯滤波和中值滤波的适用场景与优缺点。")
            )

        val emptyState = JSONObject()
            .put("title", "上理 AI 助手")
            .put("subtitle", "校内免费 DeepSeek-V4 / glm-4.6（1M 上下文）与多渠道自由切换，支持公式、代码与看图")
            .put("starters", startersArr)

        val stateJson = JSONObject()
            .put("turns", turnsArr)
            .put("emptyState", emptyState)
            .put("showSuggestions", false)

        webChat.evaluateJavascript("window.renderChat(${stateJson}, ${JSONObject.quote(scrollMode)});", null)
    }

    override fun onDestroy() {
        activeJob?.cancel()
        if (::webChat.isInitialized) {
            isWebReady = false
            webChat.removeJavascriptInterface("AndroidBridge")
            webChat.stopLoading()
            (webChat.parent as? ViewGroup)?.removeView(webChat)
            webChat.destroy()
        }
        super.onDestroy()
    }
}

package cn.edu.usst.jwgl.ui.ai

import cn.edu.usst.jwgl.ui.BaseActivity

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.ui.tronclass.TronClassImageLoader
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

class AiQuestionTutorActivity : BaseActivity() {

    companion object {
        private const val EXTRA_PAYLOAD = "extra_ai_question_payload"

        fun start(context: Context, payload: AiQuestionPayload) {
            val intent = Intent(context, AiQuestionTutorActivity::class.java).apply {
                putExtra(EXTRA_PAYLOAD, payload)
            }
            context.startActivity(intent)
        }
    }

    private data class ChatUiTurn(
        val role: String,
        var markdown: String,
        var streaming: Boolean = false,
        var statusText: String = "",
        var meta: String = ""
    )

    private lateinit var settingsStore: AsrSettingsStore
    private lateinit var cacheStore: AiAnswerCacheStore
    private lateinit var payload: AiQuestionPayload

    private var currentMode = AiTutorMode.GUIDED_HINT
    private var currentModelOverride: String? = null
    private var activeJob: Job? = null
    private val conversationHistory = mutableListOf<LlmMessage>()
    private val uiTurns = mutableListOf<ChatUiTurn>()
    private var loadedImageDataUrls: List<String>? = null
    private val selectedAttachmentIds = linkedSetOf<String>()
    private val extractedAttachments = mutableMapOf<String, ExtractedAttachment>()
    private val loadingAttachmentIds = mutableSetOf<String>()
    private val pdfPageOverrides = mutableMapOf<String, List<Int>>()
    private var hasInitializedAttachments = false
    private var lastDisplayText = ""

    private var isWebReady = false
    private var pendingScrollMode = "none"
    private var lastRenderMs = 0L

    private lateinit var modelChip: AiChatUiHelper.ModelChipViews
    private lateinit var ivModeIcon: ImageView
    private lateinit var tvModeLabel: TextView
    private lateinit var cardOnboarding: MaterialCardView
    private lateinit var progressBar: ProgressBar
    private lateinit var webAnswer: WebView
    private lateinit var inputContainer: LinearLayout
    private lateinit var etFollowUp: EditText
    private lateinit var btnSendOrStop: ImageButton

    private val wizardLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            refreshHeaderControls()
            startInitialGeneration(forceRefresh = true)
        } else if (result.resultCode == UsstAiKeyWizardActivity.RESULT_MANUAL_CONFIG) {
            AiSettingsBottomSheet.show(supportFragmentManager) {
                if (!isFinishing && !isDestroyed) {
                    refreshHeaderControls()
                    if (settingsStore.hasUsableLlmConfig()) {
                        startInitialGeneration(forceRefresh = true)
                    }
                }
            }
        }
    }

    private inner class ViewerBridge : AiChatUiHelper.ChatActions {
        @JavascriptInterface
        override fun onCopy(turnIndex: Int) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val text = uiTurns.getOrNull(turnIndex)?.markdown?.takeIf { it.isNotBlank() }
                    ?: lastDisplayText
                if (text.isBlank()) return@runOnUiThread
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ai_question_help", text))
                Toast.makeText(this@AiQuestionTutorActivity, "已复制解析内容", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        override fun onRegenerate() {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                startInitialGeneration(forceRefresh = true)
            }
        }

        @JavascriptInterface
        override fun onSuggestionClick(label: String, prompt: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                sendFollowUp(userBubbleText = label, promptText = prompt)
            }
        }

        @JavascriptInterface
        fun onImageClick(index: Int) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val url = payload.imageUrls.getOrNull(index) ?: return@runOnUiThread
                showZoomedImageDialog(url)
            }
        }

        @JavascriptInterface
        fun onToggleAttachment(attId: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val ref = payload.attachments.firstOrNull { it.id == attId } ?: return@runOnUiThread
                if (!ref.isSupported) {
                    Toast.makeText(
                        this@AiQuestionTutorActivity,
                        "暂不支持直接解析 .${ref.normalizedExt} 格式，建议先预览或另存为 PDF/DOCX",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@runOnUiThread
                }
                if (activeJob?.isActive == true) {
                    Toast.makeText(this@AiQuestionTutorActivity, "请先等待当前生成完成或点击停止", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (selectedAttachmentIds.contains(attId)) {
                    selectedAttachmentIds.remove(attId)
                } else {
                    selectedAttachmentIds.add(attId)
                }
                refreshHeaderControls()
                pushQuestionContext()
                startInitialGeneration(forceRefresh = false)
            }
        }

        @JavascriptInterface
        fun onPickPdfPages(attId: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val extracted = extractedAttachments[attId] ?: return@runOnUiThread
                if (extracted.totalPdfPages <= 1) return@runOnUiThread
                showPdfPagePickerDialog(extracted.ref, extracted.totalPdfPages)
            }
        }
    }

    private fun dp(v: Int): Int = AiChatUiHelper.dp(this, v)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val p = readPayload(intent)
        if (p == null) {
            finish()
            return
        }
        payload = p
        settingsStore = AsrSettingsStore(this)
        cacheStore = AiAnswerCacheStore(this)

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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(surfaceColor)
        }

        // Layer 1: Secondary-page Top Bar (Back Arrow + Model Chip + Mode Pill)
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
        ) { showQuickModelPicker() }

        val modeToggle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(primaryContainer)
                cornerRadius = dp(999).toFloat()
            }
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val next = if (currentMode == AiTutorMode.GUIDED_HINT) {
                    AiTutorMode.FULL_EXPLANATION
                } else {
                    AiTutorMode.GUIDED_HINT
                }
                switchTutorMode(next)
            }
        }
        ivModeIcon = ImageView(this).apply {
            imageTintList = ColorStateList.valueOf(onPrimaryContainer)
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                marginEnd = dp(5)
            }
        }
        tvModeLabel = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onPrimaryContainer)
        }
        val ivModeSwap = ImageView(this).apply {
            setImageResource(R.drawable.ic_ai_swap)
            imageTintList = ColorStateList.valueOf(onPrimaryContainer)
            alpha = 0.78f
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginStart = dp(4)
            }
        }
        modeToggle.addView(ivModeIcon)
        modeToggle.addView(tvModeLabel)
        modeToggle.addView(ivModeSwap)

        topBar.addView(btnBack)
        topBar.addView(modelChip.container)
        topBar.addView(modeToggle)
        root.addView(topBar)

        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(borderColor)
        })

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2))
        }
        root.addView(progressBar)

        // Onboarding Card (shown only when unconfigured)
        cardOnboarding = AiChatUiHelper.buildOnboardingCard(
            context = this,
            surfaceContainerHigh = surfaceContainerHigh,
            primaryColor = primaryColor,
            textPrimary = textPrimary,
            descriptionText = "尚未配置大模型 API Key。可 1 分钟免费登录学校大模型平台 (ai.usst.edu.cn) 自动同步个人 Key 后直接解析："
        ) {
            wizardLauncher.launch(UsstAiKeyWizardActivity.createIntent(this))
        }
        root.addView(cardOnboarding)

        // Layer 2: Full-Bleed Chat Stream WebView (Markdown + KaTeX + Inline Question Context)
        webAnswer = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        AiChatUiHelper.configureChatWebView(webAnswer, surfaceColor, ViewerBridge()) {
            if (isFinishing || isDestroyed) return@configureChatWebView
            isWebReady = true
            applyWebTheme()
            pushQuestionContext()
            flushChatRender(force = true, scrollMode = pendingScrollMode)
        }
        root.addView(webAnswer)

        // Layer 3: Sleek Bottom Chat Input Bar
        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(borderColor)
        })
        val bottomBar = FrameLayout(this).apply {
            setBackgroundColor(surfaceColor)
        }
        inputContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(surfaceVar)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(22).toFloat()
            }
            setPadding(dp(14), dp(4), dp(6), dp(4))
        }
        etFollowUp = EditText(this).apply {
            hint = "继续追问这道题的某一步..."
            setHintTextColor(textSecondary)
            setTextColor(textPrimary)
            textSize = 14f
            maxLines = 4
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setHorizontallyScrolling(false)
            setPadding(0, dp(6), dp(8), dp(6))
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
        inputContainer.addView(etFollowUp)
        inputContainer.addView(btnSendOrStop)
        bottomBar.addView(inputContainer)
        root.addView(bottomBar)

        setContentView(root)
        AiChatUiHelper.applyEdgeToEdge(this, root, topBar, bottomBar)

        refreshHeaderControls()
        updateSendStopButtonUi(isStreaming = false)
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            etFollowUp.isEnabled = false
            etFollowUp.hint = "演示模式下 AI 助教仅作只读提示，退出演示后登录可解析"
            btnSendOrStop.isEnabled = false
            btnSendOrStop.alpha = 0.4f
            Toast.makeText(this, "演示模式下 AI 助教仅为只读提示，不发起联网解析", Toast.LENGTH_LONG).show()
        } else {
            startInitialGeneration(forceRefresh = false)
        }
    }

    @Suppress("DEPRECATION")
    private fun readPayload(intent: Intent?): AiQuestionPayload? {
        if (intent == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(EXTRA_PAYLOAD, AiQuestionPayload::class.java)
        } else {
            intent.getSerializableExtra(EXTRA_PAYLOAD) as? AiQuestionPayload
        }
    }

    private fun handleSendOrStopClick() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            Toast.makeText(this, "演示模式下 AI 助教仅为只读提示", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeJob?.isActive == true) {
            cancelActiveGeneration()
            return
        }
        val query = etFollowUp.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return
        if (!settingsStore.hasUsableLlmConfig()) {
            Toast.makeText(this, "请先点击上方配置校内 AI Key", Toast.LENGTH_SHORT).show()
            return
        }
        etFollowUp.setText("")
        hideKeyboard()
        sendFollowUp(userBubbleText = query, promptText = query)
    }

    private fun cancelActiveGeneration() {
        activeJob?.cancel()
        activeJob = null
        progressBar.visibility = View.GONE
        updateSendStopButtonUi(isStreaming = false)
        val last = uiTurns.lastOrNull()
        if (last != null && last.streaming) {
            last.streaming = false
            if (last.markdown.isBlank()) {
                last.statusText = "已停止生成"
            } else {
                last.meta = "已停止 · ${LlmChatClient.displayModelName(activeModelName())}"
                lastDisplayText = last.markdown
            }
            flushChatRender(force = true, scrollMode = "none")
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(etFollowUp.windowToken, 0)
    }

    private fun updateSendStopButtonUi(isStreaming: Boolean) {
        if (!::btnSendOrStop.isInitialized) return
        AiChatUiHelper.updateSendStopButton(btnSendOrStop, isStreaming)
    }

    private fun applyWebTheme() {
        if (!isWebReady || isFinishing || isDestroyed) return
        webAnswer.evaluateJavascript("window.applyTheme(${AiChatUiHelper.buildThemeJson(this)});", null)
    }

    private fun pushQuestionContext() {
        if (!isWebReady || isFinishing || isDestroyed) return
        val sub = listOf(
            payload.courseName,
            if (payload.isReviewMode) "错题复盘" else payload.typeName
        ).filter { it.isNotBlank() }.joinToString(" · ")

        val imgArr = JSONArray()
        loadedImageDataUrls?.forEach { imgArr.put(it) }

        val attsArr = JSONArray()
        for (att in payload.attachments) {
            val extracted = extractedAttachments[att.id]
            val selected = selectedAttachmentIds.contains(att.id)
            val loading = loadingAttachmentIds.contains(att.id)
            val meta = when {
                loading -> "解析中..."
                extracted?.errorMessage != null -> extracted.summary
                selected && extracted != null -> extracted.summary
                att.sizeBytes > 0 -> formatFileSizeShort(att.sizeBytes)
                !att.isSupported -> "暂不支持"
                else -> att.normalizedExt.uppercase()
            }
            attsArr.put(
                JSONObject()
                    .put("id", att.id)
                    .put("name", att.name)
                    .put("selected", selected)
                    .put("loading", loading)
                    .put("supported", att.isSupported)
                    .put("totalPages", extracted?.totalPdfPages ?: 0)
                    .put("meta", meta)
            )
        }

        val ctxJson = JSONObject()
            .put("title", payload.questionLabel.ifBlank { "题目解析" })
            .put("subtitle", sub)
            .put("imageCount", payload.imageUrls.size)
            .put("imageDataUrls", imgArr)
            .put("attachments", attsArr)

        webAnswer.evaluateJavascript("window.setQuestionContext(${ctxJson});", null)
    }

    private fun formatFileSizeShort(bytes: Long): String = when {
        bytes < 1024L -> "${bytes}B"
        bytes < 1024L * 1024L -> "${bytes / 1024L}KB"
        else -> String.format("%.1fMB", bytes / (1024.0 * 1024.0))
    }

    private fun showPdfPagePickerDialog(ref: AiAttachmentRef, totalPages: Int) {
        val presets = buildList {
            add("前 4 页 (1-${minOf(4, totalPages)})" to (1..minOf(4, totalPages)).toList())
            if (totalPages > 4) {
                add("第 5-${minOf(8, totalPages)} 页" to (5..minOf(8, totalPages)).toList())
            }
            add("自定义页码..." to emptyList())
        }
        val labels = presets.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择 PDF 解析页码（共 $totalPages 页）")
            .setItems(labels) { _, idx ->
                val chosen = presets[idx].second
                if (chosen.isNotEmpty()) {
                    applyPdfPageSelection(ref.id, chosen)
                } else {
                    val input = EditText(this).apply {
                        hint = "例：1-4 或 1,3,5-6（最多6页）"
                        val prev = pdfPageOverrides[ref.id] ?: extractedAttachments[ref.id]?.selectedPdfPages
                        if (!prev.isNullOrEmpty()) setText(prev.joinToString(","))
                    }
                    AlertDialog.Builder(this)
                        .setTitle("输入页码范围（1~$totalPages，最多6页）")
                        .setView(input)
                        .setPositiveButton("确定") { _, _ ->
                            val parsed = AiAttachmentExtractor.parsePageRange(input.text?.toString().orEmpty(), totalPages)
                            applyPdfPageSelection(ref.id, parsed)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyPdfPageSelection(attId: String, pages: List<Int>) {
        if (pages.isEmpty()) return
        pdfPageOverrides[attId] = pages
        extractedAttachments.remove(attId)
        selectedAttachmentIds.add(attId)
        pushQuestionContext()
        startInitialGeneration(forceRefresh = true)
    }

    private fun flushChatRender(force: Boolean, scrollMode: String = "none") {
        pendingScrollMode = scrollMode
        if (!isWebReady || isFinishing || isDestroyed) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastRenderMs < AiChatUiHelper.STREAM_RENDER_INTERVAL_MS) return
        lastRenderMs = now

        val turnsArr = JSONArray()
        for (turn in uiTurns) {
            turnsArr.put(
                JSONObject()
                    .put("role", turn.role)
                    .put("markdown", turn.markdown)
                    .put("streaming", turn.streaming)
                    .put("statusText", turn.statusText)
                    .put("meta", turn.meta)
            )
        }
        val suggArr = JSONArray()
            .put(JSONObject().put("icon", "example").put("label", "举个例子").put("prompt", QuestionPromptBuilder.FOLLOWUP_EXAMPLE))
            .put(JSONObject().put("icon", "derivation").put("label", "展开推导").put("prompt", QuestionPromptBuilder.FOLLOWUP_DERIVATION))
            .put(JSONObject().put("icon", "pitfall").put("label", "辨析易错点").put("prompt", QuestionPromptBuilder.FOLLOWUP_DISTRACTORS))

        val lastTurnDone = uiTurns.lastOrNull()?.let { !it.streaming && it.role == "assistant" && it.markdown.isNotBlank() } == true
        val stateJson = JSONObject()
            .put("turns", turnsArr)
            .put("showSuggestions", lastTurnDone && uiTurns.size <= 2)
            .put("suggestions", suggArr)

        webAnswer.evaluateJavascript("window.renderChat(${stateJson}, ${JSONObject.quote(scrollMode)});", null)
    }

    private fun showZoomedImageDialog(url: String) {
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val iv = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(360)
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        container.addView(iv)
        TronClassImageLoader.load(iv, url, this, targetWidth = 1280, targetHeight = 1280)
        AlertDialog.Builder(this)
            .setTitle("原题附图放大查看")
            .setView(container)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun activeModelName(): String {
        val override = currentModelOverride?.trim()
        if (!override.isNullOrEmpty()) return override
        val llm = settingsStore.loadLlmSettings()
        val hasSelectedVisualAtt = payload.attachments.any { att ->
            selectedAttachmentIds.contains(att.id) &&
                (att.isPdf || att.normalizedExt == "docx" || att.normalizedExt in setOf("png", "jpg", "jpeg", "webp", "bmp"))
        }
        if (payload.imageUrls.isNotEmpty() || hasSelectedVisualAtt) {
            return LlmChatClient.pickVisionModel(llm.model, llm.endpoint)
        }
        return llm.model.ifBlank { LlmChatClient.USST_DEFAULT_MODEL_ID }
    }

    private fun refreshHeaderControls() {
        AiChatUiHelper.updateModelChip(
            views = modelChip,
            modelId = activeModelName(),
            channelTag = AiChatUiHelper.activeChannelTag(settingsStore)
        )
        if (currentMode == AiTutorMode.GUIDED_HINT) {
            ivModeIcon.setImageResource(R.drawable.ic_ai_lightbulb)
            tvModeLabel.text = "思路启发"
        } else {
            ivModeIcon.setImageResource(R.drawable.ic_ai_book)
            tvModeLabel.text = "完整解析"
        }
    }

    private fun switchTutorMode(mode: AiTutorMode) {
        if (currentMode == mode) return
        currentMode = mode
        refreshHeaderControls()
        startInitialGeneration(forceRefresh = false)
    }

    private fun showQuickModelPicker() {
        val dialogTitle = if (payload.imageUrls.isNotEmpty()) {
            "切换解析模型（含 ${payload.imageUrls.size} 张题图）"
        } else {
            "切换解析模型"
        }
        AiChatUiHelper.showModelPickerDialog(
            activity = this,
            settingsStore = settingsStore,
            currentModel = activeModelName(),
            title = dialogTitle,
            onSelectChannelAndModel = { _, picked ->
                currentModelOverride = picked
                refreshHeaderControls()
                startInitialGeneration(forceRefresh = false)
            },
            onOpenFullSettings = {
                if (!isFinishing && !isDestroyed) {
                    currentModelOverride = null
                    refreshHeaderControls()
                    if (settingsStore.hasUsableLlmConfig()) {
                        startInitialGeneration(forceRefresh = true)
                    }
                }
            }
        )
    }

    private fun preloadContextImagesAsync() {
        if (payload.imageUrls.isEmpty() || loadedImageDataUrls != null) {
            pushQuestionContext()
            return
        }
        val appCtx = applicationContext
        lifecycleScope.launch {
            loadedImageDataUrls = AiQuestionImageEncoder.loadAsDataUrls(appCtx, payload.imageUrls)
            if (!isFinishing && !isDestroyed) pushQuestionContext()
        }
    }

    private fun buildAttachmentCacheSuffix(): String {
        if (selectedAttachmentIds.isEmpty()) return ""
        val parts = selectedAttachmentIds.sorted().map { id ->
            val pages = pdfPageOverrides[id]?.joinToString("-")
            if (pages.isNullOrBlank()) id else "${id}_p$pages"
        }
        return "_att_" + parts.joinToString("+").hashCode().toUInt().toString(16)
    }

    private fun startInitialGeneration(forceRefresh: Boolean) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        activeJob?.cancel()
        uiTurns.clear()
        if (!hasInitializedAttachments) {
            hasInitializedAttachments = true
            AiAttachmentExtractor.shouldAutoAttach(payload)?.let { autoRef ->
                selectedAttachmentIds.add(autoRef.id)
            }
            refreshHeaderControls()
        }
        if (!settingsStore.hasUsableLlmConfig()) {
            cardOnboarding.visibility = View.VISIBLE
            inputContainer.visibility = View.GONE
            progressBar.visibility = View.GONE
            updateSendStopButtonUi(isStreaming = false)
            pushQuestionContext()
            flushChatRender(force = true, scrollMode = "none")
            return
        }
        cardOnboarding.visibility = View.GONE
        inputContainer.visibility = View.VISIBLE

        val llm = settingsStore.loadLlmSettings().copy(model = activeModelName())
        val modelLabel = LlmChatClient.displayModelName(llm.model)
        val baseCacheId = buildString {
            append(payload.cacheKey).append("_v2")
            if (payload.imageUrls.isNotEmpty()) append("_img").append(payload.imageUrls.size)
            append(buildAttachmentCacheSuffix())
        }
        val cacheKey = cacheStore.makeKey(baseCacheId, currentMode, llm.model)

        if (!forceRefresh) {
            val cached = cacheStore.get(cacheKey)
            if (!cached.isNullOrBlank()) {
                val cachedAttTexts = selectedAttachmentIds.mapNotNull { id ->
                    extractedAttachments[id]?.takeIf { it.textContent.isNotBlank() }?.let { it.ref.name to it.textContent }
                }
                val cachedImgsCount = payload.imageUrls.size +
                    selectedAttachmentIds.sumOf { id -> extractedAttachments[id]?.imageDataUrls?.size ?: 0 }
                val initialTextMessages = QuestionPromptBuilder.buildInitialMessages(
                    payload = payload,
                    mode = currentMode,
                    extraPrompt = llm.extraPrompt,
                    attachmentTexts = cachedAttTexts,
                    totalAttachedImages = cachedImgsCount
                )
                progressBar.visibility = View.GONE
                updateSendStopButtonUi(isStreaming = false)
                lastDisplayText = cached
                conversationHistory.clear()
                initialTextMessages.forEach { (role, content) ->
                    conversationHistory.add(LlmMessage(role = role, text = content))
                }
                conversationHistory.add(LlmMessage(role = "assistant", text = cached))
                val attTag = if (selectedAttachmentIds.isNotEmpty()) " · 已读 ${selectedAttachmentIds.size} 附件" else ""
                uiTurns.add(
                    ChatUiTurn(
                        role = "assistant",
                        markdown = cached,
                        streaming = false,
                        meta = "${currentMode.displayName} · $modelLabel$attTag · 缓存"
                    )
                )
                preloadContextImagesAsync()
                flushChatRender(force = true, scrollMode = "none")
                return
            }
        }

        progressBar.visibility = View.VISIBLE
        updateSendStopButtonUi(isStreaming = true)
        lastDisplayText = ""
        conversationHistory.clear()
        val assistantTurn = ChatUiTurn(
            role = "assistant",
            markdown = "",
            streaming = true,
            statusText = when {
                selectedAttachmentIds.isNotEmpty() -> "正在加载与解析已选附件..."
                payload.imageUrls.isNotEmpty() -> "正在读取 ${payload.imageUrls.size} 张题图..."
                else -> "正在请求 $modelLabel..."
            }
        )
        uiTurns.add(assistantTurn)
        pushQuestionContext()
        flushChatRender(force = true, scrollMode = "none")

        activeJob = lifecycleScope.launch {
            try {
                val inlineImages = if (payload.imageUrls.isNotEmpty()) {
                    loadedImageDataUrls ?: AiQuestionImageEncoder.loadAsDataUrls(
                        this@AiQuestionTutorActivity,
                        payload.imageUrls
                    ).also {
                        loadedImageDataUrls = it
                        pushQuestionContext()
                    }
                } else {
                    emptyList()
                }

                val selectedRefs = payload.attachments.filter { selectedAttachmentIds.contains(it.id) }
                val currentExtracted = ArrayList<ExtractedAttachment>(selectedRefs.size)
                for (attRef in selectedRefs) {
                    val cachedAtt = extractedAttachments[attRef.id]
                    val result = if (cachedAtt != null && cachedAtt.errorMessage == null) {
                        cachedAtt
                    } else {
                        loadingAttachmentIds.add(attRef.id)
                        assistantTurn.statusText = "正在解析附件「${attRef.name}」..."
                        pushQuestionContext()
                        flushChatRender(force = true, scrollMode = "none")
                        try {
                            AiAttachmentExtractor.extract(
                                context = this@AiQuestionTutorActivity,
                                ref = attRef,
                                pdfPages = pdfPageOverrides[attRef.id]
                            ).also { extractedAttachments[attRef.id] = it }
                        } finally {
                            loadingAttachmentIds.remove(attRef.id)
                            pushQuestionContext()
                        }
                    }
                    currentExtracted.add(result)
                }

                val attErrors = currentExtracted.mapNotNull { ext ->
                    ext.errorMessage?.let { "${ext.ref.name}: $it" }
                }
                val okExtracted = currentExtracted.filter { it.errorMessage == null }
                val attTexts = okExtracted.filter { it.textContent.isNotBlank() }.map { it.ref.name to it.textContent }
                val attImages = okExtracted.flatMap { it.imageDataUrls }
                val attachedImages = (inlineImages + attImages).take(8)
                val initialTextMessages = QuestionPromptBuilder.buildInitialMessages(
                    payload = payload,
                    mode = currentMode,
                    extraPrompt = llm.extraPrompt,
                    attachmentTexts = attTexts,
                    totalAttachedImages = attachedImages.size
                )

                val requestMessages = initialTextMessages.mapIndexed { idx, (role, content) ->
                    if (idx == initialTextMessages.lastIndex && role == "user") {
                        LlmMessage(role = role, text = content, imageDataUrls = attachedImages)
                    } else {
                        LlmMessage(role = role, text = content)
                    }
                }
                conversationHistory.addAll(requestMessages)

                val errNotice = if (attErrors.isNotEmpty()) "（部分附件未读入：${attErrors.first()}）· " else ""
                assistantTurn.statusText = when {
                    payload.imageUrls.isNotEmpty() && attachedImages.isEmpty() ->
                        "${errNotice}题图拉取失败，仅基于文字解析 ($modelLabel)..."
                    attachedImages.isNotEmpty() && !LlmChatClient.isVisionModel(llm.model) ->
                        "${errNotice}当前模型可能不支持识图，建议切换 ${LlmChatClient.displayModelName(LlmChatClient.USST_DEFAULT_MODEL_ID)}..."
                    else -> "${errNotice}正在请求 $modelLabel 生成${currentMode.displayName}..."
                }
                flushChatRender(force = true, scrollMode = "none")

                val full = LlmChatClient.streamChatCompletionMultimodal(
                    settings = llm,
                    messages = requestMessages,
                    onThinkingProgress = { thinkingChars ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            assistantTurn.statusText = "$modelLabel 深度思考中（$thinkingChars 字）..."
                            flushChatRender(force = false, scrollMode = "none")
                        }
                    }
                ) { visible, thinking ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (thinking && visible.isEmpty()) {
                            if (!assistantTurn.statusText.contains("思考")) {
                                assistantTurn.statusText = "$modelLabel 深度思考中..."
                                flushChatRender(force = false, scrollMode = "none")
                            }
                        } else if (visible.isNotEmpty()) {
                            assistantTurn.markdown = visible
                            assistantTurn.statusText = "正在输出 (${visible.length} 字)..."
                            lastDisplayText = visible
                            flushChatRender(force = false, scrollMode = "follow")
                        }
                    }
                }
                cacheStore.put(cacheKey, full)
                conversationHistory.add(LlmMessage(role = "assistant", text = full))
                lastDisplayText = full
                assistantTurn.markdown = full
                assistantTurn.streaming = false
                assistantTurn.statusText = ""
                val attTag = if (okExtracted.isNotEmpty()) " · 已读 ${okExtracted.size} 附件" else ""
                val imgTag = if (attachedImages.isNotEmpty()) " · 已读 ${attachedImages.size} 图" else ""
                assistantTurn.meta = "${currentMode.displayName} · $modelLabel$attTag$imgTag"
                flushChatRender(force = true, scrollMode = "none")
            } catch (_: CancellationException) {
                // handled gracefully
            } catch (t: Throwable) {
                val errText = t.message ?: "请检查网络或大模型配置"
                assistantTurn.streaming = false
                assistantTurn.statusText = ""
                assistantTurn.meta = "请求失败"
                if (assistantTurn.markdown.isBlank()) {
                    assistantTurn.markdown = "**解析失败：** $errText"
                }
                flushChatRender(force = true, scrollMode = "none")
            } finally {
                progressBar.visibility = View.GONE
                updateSendStopButtonUi(isStreaming = false)
            }
        }
    }

    private fun sendFollowUp(userBubbleText: String, promptText: String) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        if (activeJob?.isActive == true || !settingsStore.hasUsableLlmConfig()) return
        val llm = settingsStore.loadLlmSettings().copy(model = activeModelName())
        val modelLabel = LlmChatClient.displayModelName(llm.model)
        if (payload.imageUrls.isNotEmpty() && loadedImageDataUrls != null && conversationHistory.isNotEmpty()) {
            val userIdx = conversationHistory.indexOfFirst { it.role == "user" }
            if (userIdx >= 0 && conversationHistory[userIdx].imageDataUrls.isEmpty()) {
                conversationHistory[userIdx] = conversationHistory[userIdx].copy(imageDataUrls = loadedImageDataUrls!!)
            }
        }
        conversationHistory.add(LlmMessage(role = "user", text = promptText))
        uiTurns.add(ChatUiTurn(role = "user", markdown = userBubbleText, streaming = false))
        val replyTurn = ChatUiTurn(
            role = "assistant",
            markdown = "",
            streaming = true,
            statusText = "$modelLabel 正在回复..."
        )
        uiTurns.add(replyTurn)

        progressBar.visibility = View.VISIBLE
        updateSendStopButtonUi(isStreaming = true)
        flushChatRender(force = true, scrollMode = "force")

        activeJob = lifecycleScope.launch {
            try {
                val reply = LlmChatClient.streamChatCompletionMultimodal(
                    settings = llm,
                    messages = conversationHistory.toList(),
                    onThinkingProgress = { thinkingChars ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            replyTurn.statusText = "正在思考追问（$thinkingChars 字）..."
                            flushChatRender(force = false, scrollMode = "follow")
                        }
                    }
                ) { visible, thinking ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (thinking && visible.isEmpty()) {
                            if (!replyTurn.statusText.contains("思考")) {
                                replyTurn.statusText = "正在思考追问..."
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
                lastDisplayText = reply
                replyTurn.markdown = reply
                replyTurn.streaming = false
                replyTurn.statusText = ""
                replyTurn.meta = modelLabel
                flushChatRender(force = true, scrollMode = "follow")
            } catch (_: CancellationException) {
                // handled cleanly
            } catch (t: Throwable) {
                if (conversationHistory.lastOrNull()?.role == "user") {
                    conversationHistory.removeAt(conversationHistory.lastIndex)
                }
                replyTurn.streaming = false
                replyTurn.statusText = ""
                replyTurn.meta = "追问失败"
                if (replyTurn.markdown.isBlank()) {
                    replyTurn.markdown = "**追问失败：** ${t.message ?: "网络异常"}"
                }
                flushChatRender(force = true, scrollMode = "follow")
            } finally {
                progressBar.visibility = View.GONE
                updateSendStopButtonUi(isStreaming = false)
            }
        }
    }

    override fun onDestroy() {
        activeJob?.cancel()
        if (::webAnswer.isInitialized) {
            isWebReady = false
            webAnswer.removeJavascriptInterface("AndroidBridge")
            webAnswer.stopLoading()
            (webAnswer.parent as? ViewGroup)?.removeView(webAnswer)
            webAnswer.destroy()
        }
        super.onDestroy()
    }
}

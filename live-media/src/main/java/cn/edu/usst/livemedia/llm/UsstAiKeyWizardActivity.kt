package cn.edu.usst.livemedia.llm

import cn.edu.usst.livemedia.ui.FontScaleActivity

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.livemedia.R
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.model.LlmSettings
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit

class UsstAiKeyWizardActivity : FontScaleActivity() {

    companion object {
        const val USST_AI_URL = "https://ai.usst.edu.cn/"
        const val USST_API_CHAT_ENDPOINT = "https://ai.usst.edu.cn/api/chat/completions"
        const val RESULT_MANUAL_CONFIG = RESULT_FIRST_USER

        fun createIntent(context: Context): Intent =
            Intent(context, UsstAiKeyWizardActivity::class.java)
    }

    private lateinit var rootLayout: LinearLayout
    private lateinit var tvStepHint: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var webView: WebView
    private lateinit var btnSyncKey: MaterialButton

    private lateinit var settingsStore: AsrSettingsStore
    private var isSyncing = false
    private var hasAutoTriggeredSync = false

    private val authClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsStore = AsrSettingsStore(applicationContext)

        buildUi()
        setupWebView()
        setupBackNavigation()
        webView.loadUrl(USST_AI_URL)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val bgSurface = ContextCompat.getColor(this, R.color.live_media_surface)
        val bgVariant = ContextCompat.getColor(this, R.color.live_media_surface_variant)
        val dividerColor = ContextCompat.getColor(this, R.color.live_media_divider)
        val primaryColor = ContextCompat.getColor(this, R.color.live_media_primary)
        val onPrimaryColor = ContextCompat.getColor(this, R.color.live_media_on_primary)
        val textPrimary = ContextCompat.getColor(this, R.color.live_media_text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.live_media_text_secondary)

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgSurface)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgSurface)
            setPadding(dp(8), dp(8), dp(12), dp(8))
        }
        val btnBack = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "←"
            textSize = 16f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { finish() }
        }
        val tvTitle = TextView(this).apply {
            text = "上理免费 AI 一键配置"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        val btnManual = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "手动填写"
            textSize = 13f
            setTextColor(primaryColor)
            setOnClickListener {
                setResult(RESULT_MANUAL_CONFIG)
                finish()
            }
        }
        topBar.addView(btnBack)
        topBar.addView(tvTitle)
        topBar.addView(btnManual)
        rootLayout.addView(topBar)

        // Guidance Banner
        tvStepHint = TextView(this).apply {
            text = "第 1 步：请用校园邮箱登录 ai.usst.edu.cn（免费不限额），登录后将自动识别个人 API Key"
            textSize = 12.5f
            setTextColor(textPrimary)
            setBackgroundColor(bgVariant)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        rootLayout.addView(tvStepHint)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
            max = 100
            visibility = View.GONE
        }
        rootLayout.addView(progressBar)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.WHITE)
        }
        rootLayout.addView(webView)

        val bottomDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(dividerColor)
        }
        rootLayout.addView(bottomDivider)

        // Bottom Action Bar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgSurface)
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        btnSyncKey = MaterialButton(this).apply {
            text = "登录完成后点此一键同步我的 API Key"
            textSize = 14f
            setTextColor(onPrimaryColor)
            setBackgroundColor(primaryColor)
            setOnClickListener { triggerSyncFromWebView(autoTriggered = false) }
        }
        val tvNote = TextView(this).apply {
            text = "仅读取/复用当前账号个人 sk- 密钥，绝不保存登录密码或 JWT；Key 仅加密存本地，请勿分享给他人。"
            textSize = 11f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        bottomBar.addView(btnSyncKey)
        bottomBar.addView(tvNote)
        rootLayout.addView(bottomBar)

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        setContentView(rootLayout)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                checkAutoSyncIfLoggedIn(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                checkAutoSyncIfLoggedIn(url)
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun checkAutoSyncIfLoggedIn(url: String?) {
        val u = url.orEmpty()
        if (hasAutoTriggeredSync || isSyncing) return
        if (!u.startsWith("https://ai.usst.edu.cn", ignoreCase = true)) return
        if (u.contains("/auth", ignoreCase = true)) return

        webView.evaluateJavascript("localStorage.getItem('token')") { raw ->
            val jwt = unwrapJsString(raw)
            if (!jwt.isNullOrBlank() && !hasAutoTriggeredSync && !isSyncing) {
                hasAutoTriggeredSync = true
                tvStepHint.text = "检测到已登录 ai.usst.edu.cn，正在自动读取你的个人 API Key..."
                syncKeyWithEphemeralJwt(jwt)
            }
        }
    }

    private fun triggerSyncFromWebView(autoTriggered: Boolean) {
        if (isSyncing) return
        webView.evaluateJavascript("localStorage.getItem('token')") { raw ->
            val jwt = unwrapJsString(raw)
            if (jwt.isNullOrBlank()) {
                if (!autoTriggered) {
                    Toast.makeText(this, "尚未检测到登录凭据，请先完成登录", Toast.LENGTH_SHORT).show()
                }
                return@evaluateJavascript
            }
            hasAutoTriggeredSync = true
            syncKeyWithEphemeralJwt(jwt)
        }
    }

    private fun syncKeyWithEphemeralJwt(ephemeralJwt: String) {
        if (isSyncing || isFinishing || isDestroyed) return
        isSyncing = true
        btnSyncKey.isEnabled = false
        tvStepHint.text = "第 2 步：正在只读检查个人 API Key（不会重置已有 Key）..."

        lifecycleScope.launch {
            val readRes = withContext(Dispatchers.IO) {
                runCatching { readExistingApiKey(ephemeralJwt) }
            }
            if (isFinishing || isDestroyed) return@launch

            readRes.onFailure { err ->
                isSyncing = false
                btnSyncKey.isEnabled = true
                tvStepHint.text = "读取 API Key 失败：${err.message ?: "网络异常"}，可确认登录后重试"
                Toast.makeText(this@UsstAiKeyWizardActivity, tvStepHint.text, Toast.LENGTH_LONG).show()
            }.onSuccess { existingKey ->
                if (!existingKey.isNullOrBlank()) {
                    proceedWithApiKey(existingKey)
                } else {
                    isSyncing = false
                    btnSyncKey.isEnabled = true
                    tvStepHint.text = "当前账号尚未生成过个人 API Key，请确认首次生成"
                    AlertDialog.Builder(this@UsstAiKeyWizardActivity)
                        .setTitle("首次生成个人 API Key")
                        .setMessage("你的 ai.usst.edu.cn 账号尚未创建 API Key，是否立即一键创建并绑定到本 App？（校内免费学习使用，仅加密保存在本机）")
                        .setPositiveButton("一键生成并绑定") { _, _ ->
                            createFirstApiKey(ephemeralJwt)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
        }
    }

    private fun createFirstApiKey(ephemeralJwt: String) {
        if (isSyncing || isFinishing || isDestroyed) return
        isSyncing = true
        btnSyncKey.isEnabled = false
        tvStepHint.text = "正在首次创建个人 API Key..."

        lifecycleScope.launch {
            val createRes = withContext(Dispatchers.IO) {
                runCatching { postCreateApiKey(ephemeralJwt) }
            }
            if (isFinishing || isDestroyed) return@launch

            createRes.onFailure { err ->
                isSyncing = false
                btnSyncKey.isEnabled = true
                tvStepHint.text = "创建 API Key 失败：${err.message ?: "请尝试网页设置中手动生成"}"
                Toast.makeText(this@UsstAiKeyWizardActivity, tvStepHint.text, Toast.LENGTH_LONG).show()
            }.onSuccess { newKey ->
                if (newKey.isBlank()) {
                    isSyncing = false
                    btnSyncKey.isEnabled = true
                    Toast.makeText(this@UsstAiKeyWizardActivity, "未获取到有效 Key，请稍后重试", Toast.LENGTH_SHORT).show()
                } else {
                    proceedWithApiKey(newKey)
                }
            }
        }
    }

    private suspend fun proceedWithApiKey(apiKey: String) {
        tvStepHint.text = "第 3 步：正在验证 Key 并拉取校内可用模型..."
        val baseSettings = settingsStore.loadLlmSettings().copy(
            presetId = "usst-ai-webui",
            endpoint = USST_API_CHAT_ENDPOINT,
            apiKey = apiKey
        )
        val models = LlmChatClient.fetchAvailableModels(baseSettings).getOrDefault(emptyList())
        isSyncing = false
        btnSyncKey.isEnabled = true
        if (isFinishing || isDestroyed) return

        showUsstModelChoiceDialog(apiKey, baseSettings, models, includeAll = false)
    }

    private fun showUsstModelChoiceDialog(
        apiKey: String,
        baseSettings: LlmSettings,
        fetchedModels: List<String>,
        includeAll: Boolean
    ) {
        val choices = LlmChatClient.filterSelectableModels(
            rawIds = fetchedModels,
            endpoint = baseSettings.endpoint,
            includeHiddenUsstModels = includeAll
        )
        val defaultIdx = choices.indexOfFirst { it.equals(LlmChatClient.USST_DEFAULT_MODEL_ID, ignoreCase = true) }
            .takeIf { it >= 0 } ?: 0
        var chosenIdx = defaultIdx

        val displayLabels = choices.map { LlmChatClient.displayModelName(it) }.toTypedArray()
        val hiddenCount = if (!includeAll) LlmChatClient.countHiddenUsstModels(fetchedModels, baseSettings.endpoint) else 0

        val masked = LlmChatClient.maskApiKey(apiKey)
        tvStepHint.text = "已读取个人 Key ($masked)，请选择默认模型后保存"

        val builder = AlertDialog.Builder(this)
            .setTitle("同步成功 ($masked)")
            .setSingleChoiceItems(LlmChatClient.createModelChoiceAdapter(this, displayLabels), defaultIdx) { _, which ->
                chosenIdx = which
            }
            .setPositiveButton("保存并立即启用") { _, _ ->
                val finalModel = choices[chosenIdx]
                settingsStore.saveUsstSyncedProfile(
                    apiKey = apiKey,
                    model = finalModel,
                    fetchedModels = fetchedModels
                )
                Toast.makeText(
                    this,
                    "已保存上理免费 AI (${LlmChatClient.displayModelName(finalModel)})",
                    Toast.LENGTH_SHORT
                ).show()
                setResult(RESULT_OK)
                finish()
            }
            .setNegativeButton("取消", null)
        if (hiddenCount > 0) {
            builder.setNeutralButton("显示全部 (${fetchedModels.size})") { _, _ ->
                showUsstModelChoiceDialog(apiKey, baseSettings, fetchedModels, includeAll = true)
            }
        }
        builder.show()
    }

    private fun readExistingApiKey(jwt: String): String? {
        val req = Request.Builder()
            .url("https://ai.usst.edu.cn/api/v1/auths/api_key")
            .header("Authorization", "Bearer $jwt")
            .get()
            .build()
        authClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val obj = JSONObject(raw)
            if (obj.isNull("api_key")) return null
            return obj.optString("api_key").trim().takeIf { it.isNotEmpty() }
        }
    }

    private fun postCreateApiKey(jwt: String): String {
        val req = Request.Builder()
            .url("https://ai.usst.edu.cn/api/v1/auths/api_key")
            .header("Authorization", "Bearer $jwt")
            .post("".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        authClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val obj = JSONObject(raw)
            return obj.optString("api_key").trim()
        }
    }

    private fun unwrapJsString(raw: String?): String? {
        if (raw == null || raw == "null" || raw == "undefined") return null
        return runCatching {
            val v = JSONTokener(raw).nextValue()
            v?.toString()?.takeIf { it != "null" && it.isNotBlank() }
        }.getOrNull()
    }

    override fun onDestroy() {
        runCatching {
            if (::webView.isInitialized) {
                webView.stopLoading()
                webView.destroy()
            }
        }
        super.onDestroy()
    }
}

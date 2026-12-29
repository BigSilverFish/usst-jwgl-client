package cn.edu.usst.jwgl.ui.ai

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import cn.edu.usst.jwgl.R
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.llm.LlmChatClient
import cn.edu.usst.livemedia.model.LlmProfile
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.json.JSONObject
import kotlin.math.max

/**
 * Shared UI building blocks for standalone AI chat and tutor activities.
 */
object AiChatUiHelper {
    interface ChatActions {
        @android.webkit.JavascriptInterface fun onCopy(turnIndex: Int)
        @android.webkit.JavascriptInterface fun onRegenerate()
        @android.webkit.JavascriptInterface fun onSuggestionClick(label: String, prompt: String)
    }

    const val VIEWER_ASSET_URL = "file:///android_asset/ai_viewer/viewer.html"
    const val STREAM_RENDER_INTERVAL_MS = 140L

    data class ModelChipViews(
        val container: LinearLayout,
        val tvName: TextView,
        val tvTag: TextView
    )

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    fun applyEdgeToEdge(
        activity: AppCompatActivity,
        root: View,
        topBar: View,
        bottomBar: View,
        onInsetsApplied: ((WindowInsetsCompat) -> Unit)? = null
    ) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        activity.window.statusBarColor = Color.TRANSPARENT
        activity.window.navigationBarColor = Color.TRANSPARENT
        val isDarkMode = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !isDarkMode
            isAppearanceLightNavigationBars = !isDarkMode
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topBar.setPadding(
                sysBars.left + dp(activity, 6),
                sysBars.top + dp(activity, 6),
                sysBars.right + dp(activity, 12),
                dp(activity, 6)
            )
            bottomBar.setPadding(
                sysBars.left + dp(activity, 12),
                dp(activity, 8),
                sysBars.right + dp(activity, 12),
                max(sysBars.bottom, ime.bottom) + dp(activity, 10)
            )
            onInsetsApplied?.invoke(insets)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    fun buildIconButton(
        activity: AppCompatActivity,
        iconRes: Int,
        tintColor: Int,
        contentDesc: String,
        sizeDp: Int = 38,
        paddingDp: Int = 7,
        onClick: () -> Unit
    ): ImageButton = ImageButton(activity).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(tintColor)
        contentDescription = contentDesc
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = dp(activity, paddingDp)
        setPadding(pad, pad, pad, pad)
        val selectableBg = TypedValue()
        activity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, selectableBg, true)
        setBackgroundResource(selectableBg.resourceId)
        val px = dp(activity, sizeDp)
        layoutParams = LinearLayout.LayoutParams(px, px)
        setOnClickListener { onClick() }
    }

    fun buildModelChip(
        context: Context,
        surfaceVar: Int,
        borderColor: Int,
        textPrimary: Int,
        textSecondary: Int,
        primaryContainer: Int,
        onPrimaryContainer: Int,
        onClick: () -> Unit
    ): ModelChipViews {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(surfaceVar)
                setStroke(dp(context, 1), borderColor)
                cornerRadius = dp(context, 999).toFloat()
            }
            setPadding(dp(context, 10), dp(context, 6), dp(context, 8), dp(context, 6))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(context, 2)
                marginEnd = dp(context, 6)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val tvName = TextView(context).apply {
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvTag = TextView(context).apply {
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onPrimaryContainer)
            background = GradientDrawable().apply {
                setColor(primaryContainer)
                cornerRadius = dp(context, 999).toFloat()
            }
            setPadding(dp(context, 6), dp(context, 1), dp(context, 6), dp(context, 1))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(context, 4)
                marginEnd = dp(context, 2)
            }
        }
        val ivChevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(textSecondary)
            layoutParams = LinearLayout.LayoutParams(dp(context, 15), dp(context, 15)).apply {
                marginStart = dp(context, 1)
            }
        }
        container.addView(tvName)
        container.addView(tvTag)
        container.addView(ivChevron)
        return ModelChipViews(container, tvName, tvTag)
    }

    fun activeChannelTag(settingsStore: AsrSettingsStore): String? {
        val profiles = settingsStore.loadLlmProfiles()
        return if (profiles.size > 1) settingsStore.getActiveLlmProfile().name else null
    }

    fun updateModelChip(views: ModelChipViews, modelId: String, channelTag: String? = null) {
        val rawId = LlmChatClient.displayModelName(modelId)
        views.tvName.text = rawId
        val tag = channelTag?.trim().orEmpty()
        if (tag.isNotEmpty()) {
            views.tvTag.text = tag
            views.tvTag.visibility = View.VISIBLE
        } else {
            views.tvTag.visibility = View.GONE
        }
    }

    fun showModelPickerDialog(
        activity: AppCompatActivity,
        settingsStore: AsrSettingsStore,
        currentModel: String,
        title: String,
        onSelectChannelAndModel: (profile: LlmProfile, model: String) -> Unit,
        onOpenFullSettings: () -> Unit
    ) {
        val profiles = settingsStore.loadLlmProfiles()
        var selectedProfile = settingsStore.getActiveLlmProfile()
        var includeHiddenModels = false

        val surfaceVar = ContextCompat.getColor(activity, R.color.surface_variant)
        val primaryContainer = ContextCompat.getColor(activity, R.color.primary_container)
        val onPrimaryContainer = ContextCompat.getColor(activity, R.color.on_primary_container)
        val textPrimary = ContextCompat.getColor(activity, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(activity, R.color.text_secondary)
        val primaryColor = ContextCompat.getColor(activity, R.color.primary)
        val borderColor = ContextCompat.getColor(activity, R.color.border)

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 4))
        }

        val tvChannelHeader = TextView(activity).apply {
            text = if (profiles.size > 1) "接入渠道" else "当前接入渠道：${selectedProfile.name}"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(activity, 6))
        }
        container.addView(tvChannelHeader)

        val channelScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            visibility = if (profiles.size > 1) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 10) }
        }
        val channelRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        channelScroll.addView(channelRow)
        container.addView(channelScroll)

        container.addView(TextView(activity).apply {
            text = "可用模型"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            setPadding(0, dp(activity, 2), 0, dp(activity, 4))
        })

        val modelScroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val radioGroup = RadioGroup(activity).apply {
            orientation = RadioGroup.VERTICAL
        }
        modelScroll.addView(radioGroup)
        container.addView(modelScroll)

        val btnShowAll = TextView(activity).apply {
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(primaryColor)
            setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 4))
            visibility = View.GONE
        }
        container.addView(btnShowAll)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(container)
            .setNeutralButton("渠道与模型设置") { _, _ ->
                AiSettingsBottomSheet.show(activity.supportFragmentManager) {
                    onOpenFullSettings()
                }
            }
            .setNegativeButton("取消", null)
            .create()

        lateinit var rebuildContent: () -> Unit
        rebuildContent = {
            channelRow.removeAllViews()
            for (p in profiles) {
                val isSel = p.id == selectedProfile.id
                val pill = TextView(activity).apply {
                    text = p.name
                    textSize = 12.5f
                    setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (isSel) onPrimaryContainer else textPrimary)
                    background = GradientDrawable().apply {
                        setColor(if (isSel) primaryContainer else surfaceVar)
                        if (!isSel) setStroke(dp(activity, 1), borderColor)
                        cornerRadius = dp(activity, 999).toFloat()
                    }
                    setPadding(dp(activity, 11), dp(activity, 6), dp(activity, 11), dp(activity, 6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(activity, 8) }
                    setOnClickListener {
                        if (selectedProfile.id != p.id) {
                            selectedProfile = p
                            includeHiddenModels = false
                            rebuildContent()
                        }
                    }
                }
                channelRow.addView(pill)
            }

            val activeId = settingsStore.getActiveLlmProfile().id
            val modelRef = if (selectedProfile.id == activeId) currentModel else selectedProfile.model
            val models = LlmChatClient.defaultModelsForEndpoint(
                endpoint = selectedProfile.endpoint,
                currentModel = modelRef,
                cachedModels = selectedProfile.cachedModels,
                includeHiddenUsstModels = includeHiddenModels
            )

            radioGroup.removeAllViews()
            var checkedBtnId = View.NO_ID
            models.forEachIndexed { idx, modelId ->
                val rb = RadioButton(activity).apply {
                    id = View.generateViewId()
                    text = modelId
                    textSize = 14f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(textPrimary)
                    setPadding(dp(activity, 8), dp(activity, 10), dp(activity, 8), dp(activity, 10))
                    layoutParams = RadioGroup.LayoutParams(
                        RadioGroup.LayoutParams.MATCH_PARENT,
                        RadioGroup.LayoutParams.WRAP_CONTENT
                    )
                    setOnClickListener {
                        settingsStore.setActiveLlmProfile(selectedProfile.id)
                        dialog.dismiss()
                        onSelectChannelAndModel(selectedProfile, modelId)
                    }
                }
                radioGroup.addView(rb)
                if (modelId.equals(modelRef, ignoreCase = true) || (idx == 0 && checkedBtnId == View.NO_ID)) {
                    checkedBtnId = rb.id
                }
            }
            if (checkedBtnId != View.NO_ID) {
                radioGroup.check(checkedBtnId)
            }

            val hiddenCount = if (!includeHiddenModels) {
                LlmChatClient.countHiddenUsstModels(selectedProfile.cachedModels, selectedProfile.endpoint)
            } else 0
            if (hiddenCount > 0) {
                btnShowAll.text = "显示其余 $hiddenCount 个校内模型"
                btnShowAll.visibility = View.VISIBLE
                btnShowAll.setOnClickListener {
                    includeHiddenModels = true
                    rebuildContent()
                }
            } else {
                btnShowAll.visibility = View.GONE
            }
        }

        rebuildContent()
        dialog.show()
    }

    fun buildOnboardingCard(
        context: Context,
        surfaceContainerHigh: Int,
        primaryColor: Int,
        textPrimary: Int,
        descriptionText: String,
        onLaunchWizard: () -> Unit
    ): MaterialCardView {
        val card = MaterialCardView(context).apply {
            setCardBackgroundColor(surfaceContainerHigh)
            radius = dp(context, 12).toFloat()
            cardElevation = 0f
            strokeColor = primaryColor
            strokeWidth = dp(context, 1)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 6))
            }
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
        }
        body.addView(TextView(context).apply {
            text = descriptionText
            textSize = 12.5f
            setTextColor(textPrimary)
        })
        body.addView(MaterialButton(context).apply {
            text = "一键登录上理 AI 自动配置"
            textSize = 13f
            icon = ContextCompat.getDrawable(context, R.drawable.ic_ai_sparkle)
            iconSize = dp(context, 16)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 8) }
            setOnClickListener { onLaunchWizard() }
        })
        card.addView(body)
        return card
    }

    private fun toHexColor(colorInt: Int): String = String.format("#%06X", 0xFFFFFF and colorInt)

    fun buildThemeJson(context: Context): JSONObject = JSONObject()
        .put("bg", toHexColor(ContextCompat.getColor(context, R.color.surface)))
        .put("surfaceVar", toHexColor(ContextCompat.getColor(context, R.color.surface_variant)))
        .put("surfaceContainer", toHexColor(ContextCompat.getColor(context, R.color.surface_container)))
        .put("codeBg", toHexColor(ContextCompat.getColor(context, R.color.surface_variant)))
        .put("primary", toHexColor(ContextCompat.getColor(context, R.color.primary)))
        .put("primaryContainer", toHexColor(ContextCompat.getColor(context, R.color.primary_container)))
        .put("onPrimaryContainer", toHexColor(ContextCompat.getColor(context, R.color.on_primary_container)))
        .put("text", toHexColor(ContextCompat.getColor(context, R.color.text_primary)))
        .put("textMuted", toHexColor(ContextCompat.getColor(context, R.color.text_secondary)))
        .put("border", toHexColor(ContextCompat.getColor(context, R.color.border)))

    @SuppressLint("SetJavaScriptEnabled")
    fun configureChatWebView(
        webView: WebView,
        surfaceColor: Int,
        bridge: ChatActions,
        onPageReady: () -> Unit
    ) {
        webView.apply {
            setBackgroundColor(surfaceColor)
            isVerticalScrollBarEnabled = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.textZoom = 100
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            addJavascriptInterface(bridge, "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    onPageReady()
                }
            }
            loadUrl(VIEWER_ASSET_URL)
        }
    }

    fun buildSendStopButton(
        context: Context,
        primaryColor: Int,
        onPrimary: Int,
        onClick: () -> Unit
    ): ImageButton = ImageButton(context).apply {
        imageTintList = ColorStateList.valueOf(onPrimary)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(context, 7), dp(context, 7), dp(context, 7), dp(context, 7))
        contentDescription = "发送"
        background = GradientDrawable().apply {
            setColor(primaryColor)
            shape = GradientDrawable.OVAL
        }
        layoutParams = LinearLayout.LayoutParams(dp(context, 34), dp(context, 34))
        setOnClickListener { onClick() }
    }

    fun updateSendStopButton(btn: ImageButton, isStreaming: Boolean) {
        val ctx = btn.context
        if (isStreaming) {
            btn.setImageResource(R.drawable.ic_ai_stop)
            val p = dp(ctx, 8)
            btn.setPadding(p, p, p, p)
            btn.contentDescription = "停止生成"
        } else {
            btn.setImageResource(R.drawable.ic_ai_arrow_up)
            val p = dp(ctx, 7)
            btn.setPadding(p, p, p, p)
            btn.contentDescription = "发送"
        }
    }
}

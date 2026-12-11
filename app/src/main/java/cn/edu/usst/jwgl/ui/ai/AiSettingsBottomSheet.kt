package cn.edu.usst.jwgl.ui.ai

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.R
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.llm.LlmChatClient
import cn.edu.usst.livemedia.llm.UsstAiKeyWizardActivity
import cn.edu.usst.livemedia.model.LlmProfile
import cn.edu.usst.livemedia.subtitle.TranscriptPolisher
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch

class AiSettingsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        private const val TAG = "AiSettingsBottomSheet"
        internal var onDismissCallback: (() -> Unit)? = null

        fun show(fragmentManager: FragmentManager, onSavedOrDismissed: (() -> Unit)? = null) {
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            onDismissCallback = onSavedOrDismissed
            AiSettingsBottomSheet().show(fragmentManager, TAG)
        }
    }

    private lateinit var settingsStore: AsrSettingsStore
    private lateinit var channelChipRow: LinearLayout
    private lateinit var etProfileName: EditText
    private lateinit var spinnerPreset: Spinner
    private lateinit var etEndpoint: EditText
    private lateinit var etModel: EditText
    private lateinit var etApiKey: EditText
    private lateinit var etExtraPrompt: EditText
    private lateinit var btnDeleteProfile: MaterialButton
    private lateinit var tvStatus: TextView

    private var selectedPresetIdx = 0
    private var editingProfileId: String = ""
    private var isNewProfileDraft = false
    private var editingCachedModels: List<String> = emptyList()
    private var lastAutoProfileName: String = ""
    private var suppressPresetCallback = false

    private val wizardLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            reloadActiveFromStore()
            onDismissCallback?.invoke()
            Toast.makeText(requireContext(), "上理免费 AI Key 同步成功", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onStart() {
        super.onStart()
        val sheet = dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        if (sheet != null) {
            val surface = ContextCompat.getColor(requireContext(), R.color.surface)
            ViewCompat.setBackgroundTintList(sheet, ColorStateList.valueOf(surface))
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        settingsStore = AsrSettingsStore(ctx)

        val surfaceColor = ContextCompat.getColor(ctx, R.color.surface)
        val surfaceVar = ContextCompat.getColor(ctx, R.color.surface_container_high)
        val primaryColor = ContextCompat.getColor(ctx, R.color.primary)
        val textPrimary = ContextCompat.getColor(ctx, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(ctx, R.color.text_secondary)
        val borderColor = ContextCompat.getColor(ctx, R.color.border)

        val scroll = ScrollView(ctx).apply {
            setBackgroundColor(surfaceColor)
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }
        scroll.addView(root)

        val tvTitle = TextView(ctx).apply {
            text = "AI 大模型与多渠道配置"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        val tvSub = TextView(ctx).apply {
            text = "可同时保存学校渠道、DeepSeek 官方与中转站等多套接入配置，并在对话中随时切换"
            textSize = 12.5f
            setTextColor(textSecondary)
            setPadding(0, dp(4), 0, dp(12))
        }
        root.addView(tvTitle)
        root.addView(tvSub)

        // Hero Auto-Wizard Card
        val heroCard = MaterialCardView(ctx).apply {
            setCardBackgroundColor(surfaceVar)
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeColor = primaryColor
            strokeWidth = dp(1)
        }
        val heroBody = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val tvHeroDesc = TextView(ctx).apply {
            text = "学校 ai.usst.edu.cn 对在校师生免费不限额开放（DeepSeek-V4 / glm-4.6 支持 1M 上下文），登录后可自动同步个人 Key："
            textSize = 12.5f
            setTextColor(textPrimary)
        }
        val btnWizard = MaterialButton(ctx).apply {
            text = "登录 ai.usst.edu.cn 一键自动获取 Key"
            textSize = 13.5f
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_ai_sparkle)
            iconSize = dp(16)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                wizardLauncher.launch(UsstAiKeyWizardActivity.createIntent(ctx))
            }
        }
        heroBody.addView(tvHeroDesc)
        heroBody.addView(btnWizard)
        heroCard.addView(heroBody)
        root.addView(heroCard)

        fun addLabel(label: String) {
            root.addView(TextView(ctx).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textSecondary)
                setPadding(0, dp(12), 0, dp(4))
            })
        }

        fun makeEditText(hintStr: String, password: Boolean = false): EditText = EditText(ctx).apply {
            hint = hintStr
            textSize = 13.5f
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            setBackgroundColor(surfaceVar)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT
            }
        }

        addLabel("已保存接入渠道（点击快速切换）")
        val chipScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
        }
        channelChipRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        chipScroll.addView(channelChipRow)
        root.addView(chipScroll)

        addLabel("渠道名称（如：上理免费渠道 / DeepSeek 官方 / 中转站）")
        etProfileName = makeEditText("例：中转站 / DeepSeek 官方")
        root.addView(etProfileName)

        addLabel("服务商预设")
        spinnerPreset = Spinner(ctx).apply {
            setBackgroundColor(surfaceVar)
            minimumHeight = dp(44)
        }
        val presets = AsrSettingsStore.LLM_PRESETS
        spinnerPreset.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, presets.map { it.label }).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        root.addView(spinnerPreset)

        addLabel("接口地址 (Chat Completions Endpoint)")
        etEndpoint = makeEditText("https://ai.usst.edu.cn/api/chat/completions")
        root.addView(etEndpoint)

        addLabel("模型名称 (Model)")
        val modelRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        etModel = makeEditText(LlmChatClient.USST_DEFAULT_MODEL_ID).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnFetchModels = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "拉取模型"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        modelRow.addView(etModel)
        modelRow.addView(btnFetchModels)
        root.addView(modelRow)

        addLabel("API Key (校内平台可上方自动获取，本机 Ollama/vLLM 可留空)")
        etApiKey = makeEditText("sk-...", password = true)
        root.addView(etApiKey)

        addLabel("全局学习/润色补充要求（选填）")
        etExtraPrompt = makeEditText("如：解答推导尽量写清每一步原因")
        root.addView(etExtraPrompt)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val btnTest = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "测试连接"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val btnSave = MaterialButton(ctx).apply {
            text = "保存并启用"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnTest)
        btnRow.addView(btnSave)
        root.addView(btnRow)

        btnDeleteProfile = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "删除此渠道配置"
            textSize = 12.5f
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener { confirmDeleteEditingProfile() }
        }
        root.addView(btnDeleteProfile)

        tvStatus = TextView(ctx).apply {
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(tvStatus)

        root.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(10)
            }
            setBackgroundColor(borderColor)
        })
        root.addView(TextView(ctx).apply {
            text = "安全提示：各渠道 Key 均仅以 AES256-GCM 加密保存在本地设备，供个人学习使用，请勿外泄。"
            textSize = 11.5f
            setTextColor(textSecondary)
            setPadding(0, dp(6), 0, 0)
        })

        reloadActiveFromStore()

        spinnerPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressPresetCallback || position == selectedPresetIdx) return
                selectedPresetIdx = position
                val p = presets[position]
                val curName = etProfileName.text?.toString()?.trim().orEmpty()
                if (curName.isEmpty() || curName == lastAutoProfileName) {
                    val nextAuto = AsrSettingsStore.defaultProfileName(p.id, p.endpoint)
                    lastAutoProfileName = nextAuto
                    etProfileName.setText(nextAuto)
                }
                etEndpoint.setText(p.endpoint)
                etModel.setText(p.model)
                editingCachedModels = emptyList()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnFetchModels.setOnClickListener {
            val built = buildFromForm() ?: return@setOnClickListener
            btnFetchModels.isEnabled = false
            tvStatus.text = "正在拉取可用模型..."
            viewLifecycleOwner.lifecycleScope.launch {
                val res = LlmChatClient.fetchAvailableModels(built.toLlmSettings())
                btnFetchModels.isEnabled = true
                res.onSuccess { list ->
                    if (list.isEmpty()) {
                        tvStatus.text = "✔ 接口可通，但未返回模型列表，请手动填写"
                        return@onSuccess
                    }
                    editingCachedModels = list
                    showFetchedModelChoiceDialog(built, list, includeAll = false)
                }.onFailure { err ->
                    tvStatus.text = "✘ ${err.message ?: "拉取失败"}"
                }
            }
        }

        btnTest.setOnClickListener {
            val built = buildFromForm() ?: return@setOnClickListener
            val saved = settingsStore.saveLlmProfile(built, activate = true)
            editingProfileId = saved.id
            isNewProfileDraft = false
            renderChannelChips()
            btnTest.isEnabled = false
            tvStatus.text = "正在测试连接..."
            viewLifecycleOwner.lifecycleScope.launch {
                val res = TranscriptPolisher.testConnection(saved.toLlmSettings())
                btnTest.isEnabled = true
                tvStatus.text = res.fold(
                    onSuccess = {
                        onDismissCallback?.invoke()
                        "✔ $it ([${saved.name}] ${saved.model})"
                    },
                    onFailure = { "✘ ${it.message ?: "连接失败"}" }
                )
            }
        }

        btnSave.setOnClickListener {
            val built = buildFromForm() ?: return@setOnClickListener
            val saved = settingsStore.saveLlmProfile(built, activate = true)
            editingProfileId = saved.id
            isNewProfileDraft = false
            renderChannelChips()
            tvStatus.text = "✔ 已切换并保存：${saved.name} (${saved.model})"
            onDismissCallback?.invoke()
            Toast.makeText(ctx, "已启用渠道：${saved.name}", Toast.LENGTH_SHORT).show()
            dismissAllowingStateLoss()
        }

        return scroll
    }

    private fun showFetchedModelChoiceDialog(
        built: LlmProfile,
        rawList: List<String>,
        includeAll: Boolean
    ) {
        val ctx = context ?: return
        val selectable = LlmChatClient.filterSelectableModels(
            rawIds = rawList,
            endpoint = built.endpoint,
            includeHiddenUsstModels = includeAll
        )
        val hiddenCount = if (!includeAll) {
            LlmChatClient.countHiddenUsstModels(rawList, built.endpoint)
        } else 0
        tvStatus.text = if (hiddenCount > 0) {
            "✔ 已优先筛选 ${selectable.size} 个常用 1M 模型（另有 $hiddenCount 个已默认隐藏）"
        } else {
            "✔ 获取到 ${selectable.size} 个可用模型"
        }
        val arr = selectable.toTypedArray()
        val curIdx = arr.indexOfFirst { it.equals(built.model, ignoreCase = true) }.coerceAtLeast(0)
        val builder = AlertDialog.Builder(ctx)
            .setTitle("选择默认模型 (${selectable.size} 个)")
            .setSingleChoiceItems(LlmChatClient.createModelChoiceAdapter(ctx, arr), curIdx) { d, which ->
                etModel.setText(arr[which])
                d.dismiss()
            }
            .setNegativeButton("取消", null)
        if (hiddenCount > 0) {
            builder.setNeutralButton("显示全部 (${rawList.size})") { _, _ ->
                showFetchedModelChoiceDialog(built, rawList, includeAll = true)
            }
        }
        builder.show()
    }

    private fun renderChannelChips() {
        val ctx = context ?: return
        val profiles = settingsStore.loadLlmProfiles()
        val activeId = settingsStore.getActiveLlmProfile().id
        val surfaceVar = ContextCompat.getColor(ctx, R.color.surface_variant)
        val primaryContainer = ContextCompat.getColor(ctx, R.color.primary_container)
        val onPrimaryContainer = ContextCompat.getColor(ctx, R.color.on_primary_container)
        val textPrimary = ContextCompat.getColor(ctx, R.color.text_primary)
        val primaryColor = ContextCompat.getColor(ctx, R.color.primary)
        val borderColor = ContextCompat.getColor(ctx, R.color.border)

        channelChipRow.removeAllViews()
        for (p in profiles) {
            val isSelected = !isNewProfileDraft && p.id == editingProfileId
            val isActive = p.id == activeId
            val chip = TextView(ctx).apply {
                text = if (isActive) "● ${p.name}" else p.name
                textSize = 12.5f
                setTypeface(null, if (isSelected || isActive) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isSelected) onPrimaryContainer else textPrimary)
                background = GradientDrawable().apply {
                    setColor(if (isSelected) primaryContainer else surfaceVar)
                    if (!isSelected) setStroke(dp(1), borderColor)
                    cornerRadius = dp(999).toFloat()
                }
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    settingsStore.setActiveLlmProfile(p.id)
                    loadProfileIntoForm(p)
                    onDismissCallback?.invoke()
                }
            }
            channelChipRow.addView(chip)
        }

        val addChip = TextView(ctx).apply {
            text = "+ 新增渠道"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(primaryColor)
            background = GradientDrawable().apply {
                setColor(if (isNewProfileDraft) primaryContainer else surfaceVar)
                setStroke(dp(1), primaryColor)
                cornerRadius = dp(999).toFloat()
            }
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { startNewProfileDraft() }
        }
        channelChipRow.addView(addChip)

        btnDeleteProfile.visibility = if (!isNewProfileDraft && profiles.size > 1) View.VISIBLE else View.GONE
    }

    private fun startNewProfileDraft() {
        val presets = AsrSettingsStore.LLM_PRESETS
        val relayIdx = presets.indexOfFirst { it.id == "custom-relay" }.coerceAtLeast(0)
        val preset = presets[relayIdx]
        isNewProfileDraft = true
        editingProfileId = "profile_${System.currentTimeMillis()}"
        editingCachedModels = emptyList()
        lastAutoProfileName = AsrSettingsStore.defaultProfileName(preset.id, preset.endpoint)

        suppressPresetCallback = true
        selectedPresetIdx = relayIdx
        spinnerPreset.setSelection(relayIdx, false)
        suppressPresetCallback = false

        etProfileName.setText(lastAutoProfileName)
        etEndpoint.setText(preset.endpoint)
        etModel.setText(preset.model)
        etApiKey.setText("")
        tvStatus.text = "正在新建渠道：可从上方预设选择 DeepSeek 官方或填写中转站地址后保存"
        renderChannelChips()
    }

    private fun confirmDeleteEditingProfile() {
        val ctx = context ?: return
        val name = etProfileName.text?.toString()?.trim().orEmpty().ifBlank { "当前渠道" }
        AlertDialog.Builder(ctx)
            .setTitle("删除渠道配置")
            .setMessage("确定删除「$name」及其 API Key？删除后将自动切换至其他已保存渠道。")
            .setPositiveButton("删除") { _, _ ->
                if (settingsStore.deleteLlmProfile(editingProfileId)) {
                    reloadActiveFromStore()
                    onDismissCallback?.invoke()
                    Toast.makeText(ctx, "已删除渠道：$name", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun reloadActiveFromStore() {
        val active = settingsStore.getActiveLlmProfile()
        loadProfileIntoForm(active)
    }

    private fun loadProfileIntoForm(profile: LlmProfile) {
        val presets = AsrSettingsStore.LLM_PRESETS
        isNewProfileDraft = false
        editingProfileId = profile.id
        editingCachedModels = profile.cachedModels

        val idx = presets.indexOfFirst { it.id == profile.presetId }.coerceAtLeast(0)
        suppressPresetCallback = true
        selectedPresetIdx = idx
        spinnerPreset.setSelection(idx, false)
        suppressPresetCallback = false

        lastAutoProfileName = AsrSettingsStore.defaultProfileName(profile.presetId, profile.endpoint)
        etProfileName.setText(profile.name)
        etEndpoint.setText(profile.endpoint)
        etModel.setText(profile.model)
        etApiKey.setText(profile.apiKey)
        etExtraPrompt.setText(profile.extraPrompt)

        val curValid = EndpointSecurityValidator.validate(
            TranscriptPolisher.normalizeChatCompletionsEndpoint(profile.endpoint)
        ).let { it.isValid && (it.isPrivateOrLoopback || profile.apiKey.isNotBlank()) }
        tvStatus.text = if (curValid) {
            "✔ 当前已启用：[${profile.name}] ${profile.model} (${LlmChatClient.maskApiKey(profile.apiKey)})"
        } else {
            "当前渠道尚未填写有效 Key，可点击上方按钮 1 分钟免费获取或手动填写"
        }
        renderChannelChips()
    }

    private fun buildFromForm(): LlmProfile? {
        val preset = AsrSettingsStore.LLM_PRESETS[selectedPresetIdx]
        val normalized = TranscriptPolisher.normalizeChatCompletionsEndpoint(etEndpoint.text?.toString())
        val check = EndpointSecurityValidator.validate(normalized)
        if (!check.isValid) {
            tvStatus.text = check.errorMessage
            return null
        }
        val endpointChanged = !check.normalizedUrl.equals(
            settingsStore.loadLlmProfiles().firstOrNull { it.id == editingProfileId }?.endpoint.orEmpty(),
            ignoreCase = true
        )
        val rawName = etProfileName.text?.toString()?.trim().orEmpty()
        return LlmProfile(
            id = editingProfileId.ifBlank { "profile_${System.currentTimeMillis()}" },
            name = rawName.ifBlank { AsrSettingsStore.defaultProfileName(preset.id, check.normalizedUrl) },
            presetId = preset.id,
            endpoint = check.normalizedUrl,
            model = etModel.text?.toString()?.trim().orEmpty().ifBlank { preset.model },
            apiKey = etApiKey.text?.toString()?.trim().orEmpty(),
            extraPrompt = etExtraPrompt.text?.toString()?.trim().orEmpty(),
            cachedModels = if (endpointChanged) emptyList() else editingCachedModels
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        onDismissCallback?.invoke()
        onDismissCallback = null
    }
}

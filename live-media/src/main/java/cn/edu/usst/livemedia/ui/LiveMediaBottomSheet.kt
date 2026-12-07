package cn.edu.usst.livemedia.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import cn.edu.usst.livemedia.R as LiveMediaR
import cn.edu.usst.livemedia.api.LiveMediaController
import cn.edu.usst.livemedia.player.LivePlaybackSessionHub
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.databinding.LiveMediaBottomSheetBinding
import cn.edu.usst.livemedia.model.AsrMode
import cn.edu.usst.livemedia.model.AsrSettings
import cn.edu.usst.livemedia.model.ExportKind
import cn.edu.usst.livemedia.model.ExportStatus
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.SubtitleJobMode
import cn.edu.usst.livemedia.subtitle.TranscriptPolisher
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch

class LiveMediaBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "LiveMediaBottomSheet"
        internal var activeControllerRef: LiveMediaController? = null

        fun newInstance(controller: LiveMediaController): LiveMediaBottomSheet {
            activeControllerRef = controller
            return LiveMediaBottomSheet()
        }
    }

    private var _binding: LiveMediaBottomSheetBinding? = null
    private val binding get() = _binding!!
    private val controller: LiveMediaController? get() = activeControllerRef

    private lateinit var streamAdapter: StreamListAdapter
    private lateinit var transcriptAdapter: TranscriptAdapter
    private var searchQuery = ""
    private var selectedPresetIdx = 0
    private var selectedLlmPresetIdx = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = LiveMediaBottomSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val sheet = dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        if (sheet != null) {
            val surfaceColor = ContextCompat.getColor(requireContext(), LiveMediaR.color.live_media_surface)
            ViewCompat.setBackgroundTintList(sheet, ColorStateList.valueOf(surfaceColor))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctrl = controller
        if (ctrl == null) {
            dismissAllowingStateLoss()
            return
        }

        setupAdapters(ctrl)
        setupTabs()
        setupTopActions(ctrl)
        setupSubtitleActions(ctrl)
        setupSettingsPane(ctrl)
        observeFlows(ctrl)
    }

    private fun setupAdapters(ctrl: LiveMediaController) {
        streamAdapter = StreamListAdapter(
            onPrimaryExportClick = { stream ->
                when (stream.kind) {
                    MediaKind.FLV -> ctrl.startExport(stream, ExportKind.FLV)
                    MediaKind.HLS -> ctrl.startExport(stream, ExportKind.HLS)
                    else -> ctrl.startExport(stream, ExportKind.MP4)
                }
            },
            onAudioOnlyClick = { stream -> ctrl.startExport(stream, ExportKind.M4A) },
            onAlignSubtitleClick = { stream ->
                if (stream.kind == MediaKind.FLV) {
                    ctrl.startLiveSubtitles(stream)
                } else {
                    ctrl.startOfflineAlignedSubtitles(stream)
                }
                binding.tabLayout.getTabAt(1)?.select()
            }
        )
        binding.rvStreams.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = streamAdapter
        }

        transcriptAdapter = TranscriptAdapter { cue ->
            ctrl.seekVideoToSeconds(cue.startMs / 1000.0)
        }
        binding.rvTranscript.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = transcriptAdapter
        }
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                binding.panelExport.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                binding.panelSubtitle.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
                binding.panelSettings.visibility = if (tab.position == 2) View.VISIBLE else View.GONE
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun setupTopActions(ctrl: LiveMediaController) {
        binding.switchWatermark.setOnCheckedChangeListener { _, isChecked ->
            ctrl.setWatermarkRemovalEnabled(isChecked)
        }
        binding.switchOverlay.setOnCheckedChangeListener { _, isChecked ->
            ctrl.setOverlayVisible(isChecked)
        }
        binding.btnResniff.setOnClickListener {
            ctrl.requestPageResniff()
            Toast.makeText(requireContext(), "已触发页面流嗅探扫描", Toast.LENGTH_SHORT).show()
        }
        binding.btnCancelExport.setOnClickListener {
            ctrl.stopOrCancelExport()
        }
        binding.btnOpenNativePlayer.setOnClickListener {
            ctrl.openNativePlayer(requireContext())
            dismissAllowingStateLoss()
        }
        binding.btnToggleGlobalOverlay.setOnClickListener {
            ctrl.toggleGlobalSubtitleOverlay(requireContext())
        }
    }

    private fun setupSubtitleActions(ctrl: LiveMediaController) {
        binding.btnStartSubAction.setOnClickListener {
            ctrl.togglePrimarySubtitleAction()
        }
        binding.btnPolishSub.setOnClickListener {
            if (ctrl.subtitleCues.value.isEmpty()) {
                Toast.makeText(requireContext(), "请先生成或加载字幕", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!ctrl.polishCurrentSubtitles()) {
                binding.tvLlmStatus.text = "请先填写大模型 Endpoint 与 API Key"
                binding.tabLayout.getTabAt(2)?.select()
                Toast.makeText(requireContext(), "请先配置大模型接口", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnStopOrClearSub.setOnClickListener {
            val mode = ctrl.subtitleJobState.value.mode
            if (mode == SubtitleJobMode.LIVE_STREAMING ||
                mode == SubtitleJobMode.OFFLINE_GENERATING ||
                mode == SubtitleJobMode.TIMED_REPLAY
            ) {
                ctrl.stopSubtitlesOnly()
            } else {
                ctrl.clearAllSubtitles()
            }
        }
        binding.btnImportPlatformSub.setOnClickListener {
            val count = ctrl.importFirstPlatformCaption()
            Toast.makeText(
                requireContext(),
                if (count > 0) "已导入并同步 $count 条平台字幕" else "未解析到可用字幕文本",
                Toast.LENGTH_SHORT
            ).show()
        }
        binding.sliderFontSize.value = ctrl.overlayStyle.value.fontSizeSp
        binding.sliderFontSize.addOnChangeListener { _, value, fromUser ->
            if (fromUser) ctrl.setOverlayFontSize(value)
        }
        binding.etTranscriptSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                refreshTranscriptList(ctrl)
            }

            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnExportSrt.setOnClickListener { exportTranscript(ctrl, "srt") }
        binding.btnExportVtt.setOnClickListener { exportTranscript(ctrl, "vtt") }
        binding.btnExportTxt.setOnClickListener { exportTranscript(ctrl, "txt") }
        binding.btnExportMd.setOnClickListener { exportTranscript(ctrl, "md") }
    }

    private fun exportTranscript(ctrl: LiveMediaController, format: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = ctrl.exportTranscript(format)
            res.onSuccess { msg ->
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(requireContext(), err.message ?: "导出失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupSettingsPane(ctrl: LiveMediaController) {
        val presets = AsrSettingsStore.PRESETS
        val labels = presets.map { it.label }
        val spinnerAdapter = ArrayAdapter(
            requireContext(),
            LiveMediaR.layout.live_media_spinner_item,
            labels
        ).apply {
            setDropDownViewResource(LiveMediaR.layout.live_media_spinner_dropdown_item)
        }
        binding.spinnerPreset.adapter = spinnerAdapter

        val current = ctrl.loadAsrSettings()
        val presetIndex = presets.indexOfFirst { it.id == current.presetId }.coerceAtLeast(0)
        selectedPresetIdx = presetIndex
        binding.spinnerPreset.setSelection(presetIndex, false)
        binding.etAsrEndpoint.setText(current.endpoint)
        binding.etAsrModel.setText(current.model)
        binding.etAsrApiKey.setText(current.apiKey)
        binding.etAsrHotwords.setText(current.hotwords)
        binding.tvSettingsStatus.text = "当前生效地址：${current.endpoint}"

        binding.spinnerPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == selectedPresetIdx) return
                selectedPresetIdx = position
                val preset = presets[position]
                binding.etAsrEndpoint.setText(preset.endpoint)
                binding.etAsrModel.setText(preset.model)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnSaveAsr.setOnClickListener {
            val built = buildAsrSettingsFromForm() ?: return@setOnClickListener
            ctrl.saveAsrSettings(built)
            binding.tvSettingsStatus.text = "已保存：${built.mode.displayName}"
            Toast.makeText(requireContext(), "识别引擎配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestAsr.setOnClickListener {
            val built = buildAsrSettingsFromForm() ?: return@setOnClickListener
            ctrl.saveAsrSettings(built)
            binding.tvSettingsStatus.text = "正在测试连接..."
            binding.btnTestAsr.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val res = ctrl.testAsrConnection(built)
                binding.btnTestAsr.isEnabled = true
                binding.tvSettingsStatus.text = res.fold(
                    onSuccess = { "✔ $it" },
                    onFailure = { "✘ ${it.message ?: "连接失败"}" }
                )
            }
        }

        val llmPresets = AsrSettingsStore.LLM_PRESETS
        val llmAdapter = ArrayAdapter(
            requireContext(),
            LiveMediaR.layout.live_media_spinner_item,
            llmPresets.map { it.label }
        ).apply {
            setDropDownViewResource(LiveMediaR.layout.live_media_spinner_dropdown_item)
        }
        binding.spinnerLlmPreset.adapter = llmAdapter

        val curLlm = ctrl.loadLlmSettings()
        val llmIdx = llmPresets.indexOfFirst { it.id == curLlm.presetId }.coerceAtLeast(0)
        selectedLlmPresetIdx = llmIdx
        binding.spinnerLlmPreset.setSelection(llmIdx, false)
        binding.etLlmEndpoint.setText(curLlm.endpoint)
        binding.etLlmModel.setText(curLlm.model)
        binding.etLlmApiKey.setText(curLlm.apiKey)
        binding.etLlmExtraPrompt.setText(curLlm.extraPrompt)
        binding.tvLlmStatus.text = "当前 LLM 地址：${curLlm.endpoint}"

        binding.spinnerLlmPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == selectedLlmPresetIdx) return
                selectedLlmPresetIdx = position
                val preset = llmPresets[position]
                binding.etLlmEndpoint.setText(preset.endpoint)
                binding.etLlmModel.setText(preset.model)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnSaveLlm.setOnClickListener {
            val built = buildLlmSettingsFromForm() ?: return@setOnClickListener
            ctrl.saveLlmSettings(built)
            binding.tvLlmStatus.text = "✔ 已保存：${built.model}"
            Toast.makeText(requireContext(), "LLM 配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestLlm.setOnClickListener {
            val built = buildLlmSettingsFromForm() ?: return@setOnClickListener
            ctrl.saveLlmSettings(built)
            binding.tvLlmStatus.text = "正在测试 LLM 连接..."
            binding.btnTestLlm.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val res = ctrl.testLlmConnection(built)
                binding.btnTestLlm.isEnabled = true
                binding.tvLlmStatus.text = res.fold(
                    onSuccess = { "✔ $it" },
                    onFailure = { "✘ ${it.message ?: "LLM 连接失败"}" }
                )
            }
        }
    }

    private fun buildLlmSettingsFromForm(): LlmSettings? {
        val preset = AsrSettingsStore.LLM_PRESETS[selectedLlmPresetIdx]
        val endpointRaw = binding.etLlmEndpoint.text?.toString()?.trim().orEmpty()
        val normalized = TranscriptPolisher.normalizeChatCompletionsEndpoint(endpointRaw)
        val model = binding.etLlmModel.text?.toString()?.trim().orEmpty()
        val apiKey = binding.etLlmApiKey.text?.toString()?.trim().orEmpty()
        val extraPrompt = binding.etLlmExtraPrompt.text?.toString()?.trim().orEmpty()
        val check = EndpointSecurityValidator.validate(normalized)
        if (!check.isValid) {
            binding.tvLlmStatus.text = check.errorMessage
            return null
        }
        return LlmSettings(
            presetId = preset.id,
            endpoint = check.normalizedUrl,
            model = model.ifBlank { preset.model },
            apiKey = apiKey,
            extraPrompt = extraPrompt
        )
    }

    private fun buildAsrSettingsFromForm(): AsrSettings? {
        val preset = AsrSettingsStore.PRESETS[selectedPresetIdx]
        val endpoint = binding.etAsrEndpoint.text?.toString()?.trim().orEmpty()
        val model = binding.etAsrModel.text?.toString()?.trim().orEmpty()
        val apiKey = binding.etAsrApiKey.text?.toString()?.trim().orEmpty()
        val hotwords = binding.etAsrHotwords.text?.toString()?.trim().orEmpty()
        val check = EndpointSecurityValidator.validate(endpoint)
        if (!check.isValid) {
            binding.tvSettingsStatus.text = check.errorMessage
            return null
        }
        val inferredMode = if (check.normalizedUrl.startsWith("ws", ignoreCase = true) &&
            preset.mode == AsrMode.DASHSCOPE_REALTIME
        ) {
            AsrMode.DASHSCOPE_REALTIME
        } else if (check.normalizedUrl.contains("dashscope", ignoreCase = true) &&
            check.normalizedUrl.startsWith("ws", ignoreCase = true)
        ) {
            AsrMode.DASHSCOPE_REALTIME
        } else {
            AsrMode.OPENAI_COMPATIBLE
        }
        return AsrSettings(
            mode = inferredMode,
            presetId = preset.id,
            endpoint = check.normalizedUrl,
            model = model,
            apiKey = apiKey,
            hotwords = hotwords
        )
    }

    private fun observeFlows(ctrl: LiveMediaController) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ctrl.sessionSnapshot.collect { snap ->
                        binding.tvCourseTitle.text = snap.courseTitle.ifBlank { "课程直录播助手" }
                        binding.tvPageModeBadge.text = when (snap.pageMode) {
                            "live" -> "直播"
                            "vod" -> "点播"
                            else -> "浏览中"
                        }
                        if (binding.switchWatermark.isChecked != snap.watermarkRemovalEnabled) {
                            binding.switchWatermark.isChecked = snap.watermarkRemovalEnabled
                        }
                        streamAdapter.submitList(snap.streams)
                        binding.layoutNativePlayerEntry.visibility = if (snap.streams.isEmpty()) View.GONE else View.VISIBLE
                        binding.tvStreamsEmpty.visibility = if (snap.streams.isEmpty()) View.VISIBLE else View.GONE
                        binding.rvStreams.visibility = if (snap.streams.isEmpty()) View.GONE else View.VISIBLE
                        binding.btnImportPlatformSub.visibility =
                            if (snap.platformCaptions.isNotEmpty()) View.VISIBLE else View.GONE
                    }
                }

                launch {
                    ctrl.exportState.collect { st ->
                        val show = st.status != ExportStatus.IDLE
                        binding.cardExportProgress.visibility = if (show) View.VISIBLE else View.GONE
                        binding.tvExportStatus.text = st.detailMessage
                        binding.btnCancelExport.visibility =
                            if (st.status == ExportStatus.RUNNING) View.VISIBLE else View.GONE
                        if (st.status == ExportStatus.RUNNING) {
                            val pct = st.progressPercent
                            binding.progressExport.isIndeterminate = (pct == null)
                            if (pct != null) binding.progressExport.progress = pct
                        } else {
                            binding.progressExport.isIndeterminate = false
                            binding.progressExport.progress = if (st.status == ExportStatus.COMPLETED) 100 else 0
                        }
                    }
                }

                launch {
                    ctrl.subtitleJobState.collect { st ->
                        binding.tvSubJobStatus.text = st.statusText
                        val running = st.mode == SubtitleJobMode.OFFLINE_GENERATING ||
                            st.mode == SubtitleJobMode.LIVE_STREAMING ||
                            st.mode == SubtitleJobMode.TIMED_REPLAY
                        binding.btnStopOrClearSub.text = if (running) "停止" else "清空"

                        binding.btnStartSubAction.text = when (st.mode) {
                            SubtitleJobMode.TIMED_REPLAY -> "正在同步播放对齐字幕"
                            SubtitleJobMode.LIVE_STREAMING -> "正在直播实时识别"
                            SubtitleJobMode.OFFLINE_GENERATING -> "正在生成对齐字幕..."
                            else -> if (ctrl.subtitleCues.value.isNotEmpty()) "开启对齐字幕（复用已生成）" else "一键生成字幕 / 开启实时字幕"
                        }
                        binding.progressSubJob.visibility =
                            if (st.mode == SubtitleJobMode.OFFLINE_GENERATING || st.mode == SubtitleJobMode.LLM_POLISHING) View.VISIBLE else View.GONE
                        st.progressPercent?.let { binding.progressSubJob.progress = it }
                        binding.btnPolishSub.text =
                            if (st.mode == SubtitleJobMode.LLM_POLISHING) "停止润色" else "✨ 润色"
                    }
                }

                launch {
                    ctrl.subtitleCues.collect {
                        refreshTranscriptList(ctrl)
                    }
                }

                launch {
                    ctrl.activeCueId.collect { id ->
                        transcriptAdapter.highlightedCueId = id
                    }
                }

                launch {
                    ctrl.overlayStyle.collect { style ->
                        if (binding.switchOverlay.isChecked != style.visible) {
                            binding.switchOverlay.isChecked = style.visible
                        }
                    }
                }

                launch {
                    LivePlaybackSessionHub.globalOverlayRunning.collect { running ->
                        binding.btnToggleGlobalOverlay.text = if (running) "🌐 关闭浮窗" else "🌐 全局浮窗"
                    }
                }
            }
        }
    }

    private fun refreshTranscriptList(ctrl: LiveMediaController) {
        val all = ctrl.subtitleCues.value
        val filtered = if (searchQuery.isBlank()) {
            all
        } else {
            all.filter { it.text.contains(searchQuery, ignoreCase = true) }
        }
        transcriptAdapter.submitList(filtered)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

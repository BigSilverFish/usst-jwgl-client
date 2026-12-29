package cn.edu.usst.livemedia.player

import cn.edu.usst.livemedia.ui.FontScaleActivity

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.livemedia.R
import cn.edu.usst.livemedia.asr.AsrEngine
import cn.edu.usst.livemedia.asr.AsrSettingsStore
import cn.edu.usst.livemedia.asr.DashScopeRealtimeAsrEngine
import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import cn.edu.usst.livemedia.asr.OpenAiCompatibleAsrEngine
import cn.edu.usst.livemedia.asr.RealtimeAsrListener
import cn.edu.usst.livemedia.databinding.LiveMediaActivityPlayerBinding
import cn.edu.usst.livemedia.export.LiveExportRepository
import cn.edu.usst.livemedia.export.LiveExportService
import cn.edu.usst.livemedia.export.MediaBucket
import cn.edu.usst.livemedia.export.MediaStoreSaver
import cn.edu.usst.livemedia.llm.UsstAiKeyWizardActivity
import cn.edu.usst.livemedia.model.AsrMode
import cn.edu.usst.livemedia.model.AsrSettings
import cn.edu.usst.livemedia.model.ExportKind
import cn.edu.usst.livemedia.model.ExportStatus
import cn.edu.usst.livemedia.model.LlmSettings
import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.MediaStream
import cn.edu.usst.livemedia.model.SubtitleJobMode
import cn.edu.usst.livemedia.model.TranscriptCue
import cn.edu.usst.livemedia.model.buildLiveExportBaseName
import cn.edu.usst.livemedia.model.buildLiveExportFilename
import cn.edu.usst.livemedia.subtitle.FlvAudioDemuxer
import cn.edu.usst.livemedia.subtitle.LectureNotesGenerator
import cn.edu.usst.livemedia.subtitle.LectureNotesMeta
import cn.edu.usst.livemedia.subtitle.OfflineAlignedTranscriber
import cn.edu.usst.livemedia.subtitle.SubtitleCacheStore
import cn.edu.usst.livemedia.subtitle.SubtitleExporter
import cn.edu.usst.livemedia.subtitle.TranscriptMeta
import cn.edu.usst.livemedia.subtitle.TranscriptPolisher
import cn.edu.usst.livemedia.subtitle.TranscriptSanitizer
import cn.edu.usst.livemedia.ui.StreamListAdapter
import cn.edu.usst.livemedia.ui.TranscriptAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@OptIn(UnstableApi::class)
class LiveNativePlayerActivity : FontScaleActivity() {

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, LiveNativePlayerActivity::class.java)
            context.startActivity(intent)
        }
    }

    private lateinit var binding: LiveMediaActivityPlayerBinding
    private lateinit var settingsStore: AsrSettingsStore
    private lateinit var cacheStore: SubtitleCacheStore
    private lateinit var transcriptAdapter: TranscriptAdapter
    private lateinit var transcriptLayoutManager: LinearLayoutManager
    private lateinit var episodeAdapter: EpisodeAdapter
    private lateinit var streamAdapter: StreamListAdapter

    private var exoPlayer: ExoPlayer? = null
    private var okHttpClient: OkHttpClient? = null
    private var payload: LivePlayerLaunchPayload? = null
    private var trackOptions: List<PlayableTrackOption> = emptyList()
    private var activeOptionIndex: Int = 0
    private var currentSpeed = 1.0f
    private var speedBeforeLongPress = 1.0f
    private var isLongPressSpeedActive = false
    private var isLandscape = false
    private var isInPip = false
    private var fullscreenOverlayEnabled = true
    private var stayOnWebOnClose = false
    private var closeNotified = false
    private var awaitingEpisodeSwitch = false
    private var selectedEpisodeTitle: String = ""
    private var mergedFallbackAttemptedForOptionId: String? = null
    private var selectedPresetIdx = 0
    private var selectedLlmPresetIdx = 0
    private var statusBarTopInsetPx = 0
    private var controlsVisible = true
    private var playPauseIconShowsPause: Boolean? = null
    private var isUserScrubbingSeekBar = false
    private val controlsHideRunnable = Runnable { setControlsVisible(false, autoHide = false) }

    private var allCues: List<TranscriptCue> = emptyList()
    private var pendingLlmAction: (() -> Unit)? = null
    private val aiWizardLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            refreshLlmSettingsViews()
            val retry = pendingLlmAction
            pendingLlmAction = null
            retry?.invoke()
        } else if (result.resultCode == UsstAiKeyWizardActivity.RESULT_MANUAL_CONFIG) {
            pendingLlmAction = null
            binding.tabPlayerPanel.getTabAt(3)?.select()
        } else {
            pendingLlmAction = null
        }
    }
    private var prePolishCues: List<TranscriptCue>? = null
    private var interimLiveText: String = ""
    private var activeJobMode: SubtitleJobMode = SubtitleJobMode.IDLE
    private var activeSubtitleJob: Job? = null
    private var activePolishJob: Job? = null
    private var activeNotesJob: Job? = null
    private var activeLiveAsrEngine: AsrEngine? = null
    private var clockSyncJob: Job? = null
    private var searchQuery: String = ""
    private var lastManualScrollMs = 0L
    private var lastAutoCenteredIdx = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LiveMediaActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settingsStore = AsrSettingsStore(applicationContext)
        cacheStore = SubtitleCacheStore(applicationContext)

        payload = LivePlaybackSessionHub.launchPayload.value
        val p = payload
        if (p == null || p.streams.isEmpty()) {
            Toast.makeText(this, "未检测到可播放的课程流", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        trackOptions = MultiTrackStreamComposer.buildPlayableOptions(p.streams)
        if (trackOptions.isEmpty()) {
            Toast.makeText(this, "当前流类型暂不支持原生播放", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        activeOptionIndex = resolveInitialOptionIndex(p, trackOptions)
        binding.tvPlayerTitle.text = p.courseTitle.ifBlank { "原生课程播放器" }

        setupWindowInsetsAndBack()
        setupTabsAndAdapters(p)
        setupControls()
        setupSettingsPane()
        setupGestures()
        setupHubCallbacks()
        initPlayer(p)
        restoreInitialSubtitles(p)
        observeSessionHubFlows(p)
        applyLayoutForOrientation(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        startClockSyncLoop()
    }

    private fun setupWindowInsetsAndBack() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        applySystemBarAppearance(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val top = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            statusBarTopInsetPx = top
            if (!isLandscape && !isInPip) {
                binding.statusBarSpacer.visibility = View.VISIBLE
                binding.statusBarSpacer.layoutParams = binding.statusBarSpacer.layoutParams.apply {
                    height = top
                }
            }
            binding.panelPortraitTranscript.setPadding(0, 0, 0, bottom)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isLandscape) {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    stayOnWebOnClose = false
                    finish()
                }
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun applySystemBarAppearance(landscape: Boolean) {
        val isDarkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        window.statusBarColor = Color.BLACK
        controller.isAppearanceLightStatusBars = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (landscape) {
            binding.root.setBackgroundColor(Color.BLACK)
            window.navigationBarColor = Color.BLACK
            controller.isAppearanceLightNavigationBars = false
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            binding.root.setBackgroundColor(ContextCompat.getColor(this, R.color.live_media_surface))
            window.navigationBarColor = if (!isDarkMode && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                Color.parseColor("#55000000")
            } else {
                Color.TRANSPARENT
            }
            controller.isAppearanceLightNavigationBars = !isDarkMode
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isLandscape && !isInPip) {
            applySystemBarAppearance(landscape = true)
        }
    }

    private fun resolveInitialOptionIndex(
        p: LivePlayerLaunchPayload,
        options: List<PlayableTrackOption>
    ): Int {
        val mergedIdx = options.indexOfFirst { it is PlayableTrackOption.Merged }
        if (mergedIdx >= 0 && p.preferredStreamKey == null) return mergedIdx
        val key = p.preferredStreamKey ?: return 0
        return options.indexOfFirst { opt ->
            opt is PlayableTrackOption.Single && opt.stream.normalizedKey == key
        }.takeIf { it >= 0 } ?: 0
    }

    private fun setupTabsAndAdapters(p: LivePlayerLaunchPayload) {
        binding.tabPlayerPanel.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                binding.playerTabSubtitle.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                binding.playerTabEpisodes.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
                binding.playerTabExport.visibility = if (tab.position == 2) View.VISIBLE else View.GONE
                binding.playerTabSettings.visibility = if (tab.position == 3) View.VISIBLE else View.GONE
            }

            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
        })

        // Tab 0: Transcript
        transcriptLayoutManager = LinearLayoutManager(this)
        transcriptAdapter = TranscriptAdapter { cue ->
            exoPlayer?.seekTo(cue.startMs)
            exoPlayer?.play()
        }
        binding.rvPlayerTranscript.layoutManager = transcriptLayoutManager
        binding.rvPlayerTranscript.adapter = transcriptAdapter
        binding.rvPlayerTranscript.itemAnimator = null
        binding.rvPlayerTranscript.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    lastManualScrollMs = SystemClock.elapsedRealtime()
                }
            }
        })
        binding.etPlayerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                refreshTranscriptAdapter()
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        // Tab 1: Episodes
        episodeAdapter = EpisodeAdapter { ep ->
            if (ep.isActive && !awaitingEpisodeSwitch) {
                Toast.makeText(this, "当前正在播放该选集", Toast.LENGTH_SHORT).show()
                return@EpisodeAdapter
            }
            awaitingEpisodeSwitch = true
            selectedEpisodeTitle = ep.title
            binding.tvPlayerSubStatus.text = "正在切换选集：${ep.title}..."
            Toast.makeText(this, "正在切换至：${ep.title}", Toast.LENGTH_SHORT).show()
            LivePlaybackSessionHub.requestSelectEpisode(ep.index)
        }
        binding.rvPlayerEpisodes.layoutManager = LinearLayoutManager(this)
        binding.rvPlayerEpisodes.adapter = episodeAdapter

        // Tab 2: Export streams
        streamAdapter = StreamListAdapter(
            onPrimaryExportClick = { stream ->
                val kind = when (stream.kind) {
                    MediaKind.FLV -> ExportKind.FLV
                    MediaKind.HLS -> ExportKind.HLS
                    else -> ExportKind.MP4
                }
                startExportFromPlayer(p, stream, kind)
            },
            onAudioOnlyClick = { stream -> startExportFromPlayer(p, stream, ExportKind.M4A) },
            onAlignSubtitleClick = { stream ->
                if (stream.kind == MediaKind.FLV) {
                    startLiveFlvSubtitles(stream)
                } else {
                    startOfflineAlignedGeneration(stream)
                }
                binding.tabPlayerPanel.getTabAt(0)?.select()
            }
        )
        binding.rvPlayerStreams.layoutManager = LinearLayoutManager(this)
        binding.rvPlayerStreams.adapter = streamAdapter
        streamAdapter.submitList(p.streams)
    }

    private fun resolveActiveEpisodeLabel(): String =
        LivePlaybackSessionHub.episodes.value.firstOrNull { it.isActive }?.title?.takeIf { it.isNotBlank() }
            ?: selectedEpisodeTitle.takeIf { it.isNotBlank() }
            ?: LivePlaybackSessionHub.episodeLabel.value.takeIf { it.isNotBlank() }
            ?: payload?.episodeLabel?.takeIf { it.isNotBlank() }
            ?: LivePlaybackSessionHub.episodes.value.singleOrNull()?.title.orEmpty()

    private fun startExportFromPlayer(p: LivePlayerLaunchPayload, stream: MediaStream, kind: ExportKind) {
        val curTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
        val base = buildLiveExportBaseName(curTitle, "USST_Course", resolveActiveEpisodeLabel())
        LiveExportService.startExport(
            context = applicationContext,
            url = stream.fullUrl,
            title = "${base}_${stream.viewName.substringBefore(" (")}",
            kind = kind,
            cookie = p.cookie,
            referer = p.pageUrl.ifBlank { "https://live.usst.edu.cn/" }
        )
        Toast.makeText(this, "已加入后台导出队列", Toast.LENGTH_SHORT).show()
    }

    private fun setupControls() {
        binding.btnPlayerBack.setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        binding.btnPlayerWebMode.setOnClickListener {
            stayOnWebOnClose = true
            finish()
        }
        val trackPickerAction = View.OnClickListener { showTrackPickerDialog() }
        binding.btnPlayerTrack.setOnClickListener(trackPickerAction)
        binding.btnPlayerTrackBottom.setOnClickListener(trackPickerAction)

        binding.btnPlayerSpeed.setOnClickListener { showSpeedDialog() }
        binding.btnPlayerFullscreen.setOnClickListener {
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        binding.btnPlayerMore.setOnClickListener { view -> showPlayerMoreMenu(view) }

        binding.btnPlayerPlayPause.setOnClickListener {
            val p = exoPlayer ?: return@setOnClickListener
            if (p.isPlaying) {
                p.pause()
                updatePlayPauseIcon(false)
                setControlsVisible(true, autoHide = false)
            } else {
                p.play()
                updatePlayPauseIcon(true)
                setControlsVisible(true, autoHide = true)
            }
        }
        binding.btnPlayerRewind10.setOnClickListener {
            val p = exoPlayer ?: return@setOnClickListener
            val target = (p.currentPosition - 10_000L).coerceAtLeast(0L)
            p.seekTo(target)
            scheduleAutoHideControls()
        }
        binding.btnPlayerForward10.setOnClickListener {
            val p = exoPlayer ?: return@setOnClickListener
            val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: Long.MAX_VALUE
            val target = (p.currentPosition + 10_000L).coerceAtMost(dur)
            p.seekTo(target)
            scheduleAutoHideControls()
        }

        binding.seekBarPlayer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserScrubbingSeekBar = true
                binding.playerControlsOverlay.removeCallbacks(controlsHideRunnable)
            }

            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dur = exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: return
                val previewMs = (dur * progress.toLong()) / 1000L
                binding.tvPlayerTime.text =
                    "${SubtitleExporter.formatClockTime(previewMs)} / ${SubtitleExporter.formatClockTime(dur)}"
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserScrubbingSeekBar = false
                val dur = exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                if (dur > 0L && seekBar != null) {
                    val targetMs = (dur * seekBar.progress.toLong()) / 1000L
                    exoPlayer?.seekTo(targetMs)
                }
                scheduleAutoHideControls()
            }
        })

        binding.btnPlayerGlobalBottom.setOnClickListener { toggleGlobalOverlay() }
        binding.btnPlayerSubToggle.setOnClickListener { handlePrimarySubtitleButton() }
        binding.btnPlayerSubPolish.setOnClickListener { handlePolishButton() }
        binding.btnPlayerSubMore.setOnClickListener { view -> showSubMoreMenu(view) }
        binding.btnPlayerCancelExport.setOnClickListener {
            LiveExportService.stopOrCancel(applicationContext, LiveExportRepository.state.value.kind)
        }

        binding.fullscreenSubtitleFloat.apply {
            setGlobalControlsEnabled(false)
            setCompactMode(false)
            onCueClick = { cue -> exoPlayer?.seekTo(cue.startMs) }
            onCloseClick = {
                fullscreenOverlayEnabled = false
                visibility = View.GONE
            }
            onDragDelta = { _, dy ->
                val lp = layoutParams as? FrameLayout.LayoutParams
                if (lp != null) {
                    val maxMargin = (binding.playerContainer.height * 0.7f).toInt().coerceAtLeast(80)
                    lp.bottomMargin = (lp.bottomMargin - dy).coerceIn(12, maxMargin)
                    layoutParams = lp
                }
            }
        }
    }

    private fun setupSettingsPane() {
        binding.switchAutoNativePlayer.isChecked = settingsStore.isAutoNativePlayerEnabled()
        binding.switchAutoNativePlayer.setOnCheckedChangeListener { _, checked ->
            settingsStore.setAutoNativePlayerEnabled(checked)
        }

        val presets = AsrSettingsStore.PRESETS
        val labels = presets.map { it.label }
        val spinnerAdapter = ArrayAdapter(this, R.layout.live_media_spinner_item, labels).apply {
            setDropDownViewResource(R.layout.live_media_spinner_dropdown_item)
        }
        binding.spinnerPlayerPreset.adapter = spinnerAdapter

        val current = settingsStore.loadAsrSettings()
        val presetIdx = presets.indexOfFirst { it.id == current.presetId }.coerceAtLeast(0)
        selectedPresetIdx = presetIdx
        binding.spinnerPlayerPreset.setSelection(presetIdx, false)
        binding.etPlayerAsrEndpoint.setText(current.endpoint)
        binding.etPlayerAsrModel.setText(current.model)
        binding.etPlayerAsrApiKey.setText(current.apiKey)
        binding.etPlayerAsrHotwords.setText(current.hotwords)
        binding.tvPlayerSettingsStatus.text = "当前生效地址：${current.endpoint}"

        binding.spinnerPlayerPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == selectedPresetIdx) return
                selectedPresetIdx = position
                val preset = presets[position]
                binding.etPlayerAsrEndpoint.setText(preset.endpoint)
                binding.etPlayerAsrModel.setText(preset.model)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnPlayerSaveAsr.setOnClickListener {
            val built = buildAsrSettingsFromForm() ?: return@setOnClickListener
            settingsStore.saveAsrSettings(built)
            binding.tvPlayerSettingsStatus.text = "已保存：${built.mode.displayName}"
            Toast.makeText(this, "ASR 配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnPlayerTestAsr.setOnClickListener {
            val built = buildAsrSettingsFromForm() ?: return@setOnClickListener
            settingsStore.saveAsrSettings(built)
            binding.tvPlayerSettingsStatus.text = "正在测试连接..."
            binding.btnPlayerTestAsr.isEnabled = false
            lifecycleScope.launch {
                val res = createAsrEngine(built).testConnection()
                binding.btnPlayerTestAsr.isEnabled = true
                binding.tvPlayerSettingsStatus.text = res.fold(
                    onSuccess = { it },
                    onFailure = { it.message ?: "连接失败" }
                )
            }
        }

        val llmPresets = AsrSettingsStore.LLM_PRESETS
        val llmAdapter = ArrayAdapter(this, R.layout.live_media_spinner_item, llmPresets.map { it.label }).apply {
            setDropDownViewResource(R.layout.live_media_spinner_dropdown_item)
        }
        binding.spinnerPlayerLlmPreset.adapter = llmAdapter
        refreshLlmSettingsViews()

        binding.spinnerPlayerLlmPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == selectedLlmPresetIdx) return
                selectedLlmPresetIdx = position
                val preset = llmPresets[position]
                binding.etPlayerLlmEndpoint.setText(preset.endpoint)
                binding.etPlayerLlmModel.setText(preset.model)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnPlayerSaveLlm.setOnClickListener {
            val built = buildLlmSettingsFromForm() ?: return@setOnClickListener
            settingsStore.saveLlmSettings(built)
            binding.tvPlayerLlmStatus.text = "LLM 配置已保存 (${built.model})"
            Toast.makeText(this, "LLM 配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnPlayerTestLlm.setOnClickListener {
            val built = buildLlmSettingsFromForm() ?: return@setOnClickListener
            settingsStore.saveLlmSettings(built)
            binding.tvPlayerLlmStatus.text = "正在测试 LLM 连接..."
            binding.btnPlayerTestLlm.isEnabled = false
            lifecycleScope.launch {
                val res = TranscriptPolisher.testConnection(built)
                binding.btnPlayerTestLlm.isEnabled = true
                binding.tvPlayerLlmStatus.text = res.fold(
                    onSuccess = { it },
                    onFailure = { it.message ?: "LLM 连接失败" }
                )
            }
        }
    }

    private fun refreshLlmSettingsViews() {
        val llmPresets = AsrSettingsStore.LLM_PRESETS
        val curLlm = settingsStore.loadLlmSettings()
        val llmIdx = llmPresets.indexOfFirst { it.id == curLlm.presetId }.coerceAtLeast(0)
        selectedLlmPresetIdx = llmIdx
        binding.spinnerPlayerLlmPreset.setSelection(llmIdx, false)
        binding.etPlayerLlmEndpoint.setText(curLlm.endpoint)
        binding.etPlayerLlmModel.setText(curLlm.model)
        binding.etPlayerLlmApiKey.setText(curLlm.apiKey)
        binding.etPlayerLlmExtraPrompt.setText(curLlm.extraPrompt)
        binding.tvPlayerLlmStatus.text = if (settingsStore.hasUsableLlmConfig()) {
            "已就绪：${curLlm.model} (${curLlm.endpoint})"
        } else {
            "当前 LLM 地址：${curLlm.endpoint}（待配置 Key）"
        }
    }

    private fun promptConfigureLlmOrRunWizard(hint: String, onConfigured: () -> Unit) {
        binding.tvPlayerLlmStatus.text = hint
        AlertDialog.Builder(this)
            .setTitle("需要配置大模型服务")
            .setMessage("推荐一键登录上海理工大学免费大模型平台 (ai.usst.edu.cn) 自动同步个人 API Key，配好后立即继续。")
            .setPositiveButton("登录上理 AI 自动获取") { _, _ ->
                pendingLlmAction = onConfigured
                aiWizardLauncher.launch(UsstAiKeyWizardActivity.createIntent(this))
            }
            .setNegativeButton("去手动设置") { _, _ ->
                binding.tabPlayerPanel.getTabAt(3)?.select()
            }
            .show()
    }

    private fun buildLlmSettingsFromForm(): LlmSettings? {
        val preset = AsrSettingsStore.LLM_PRESETS[selectedLlmPresetIdx]
        val endpointRaw = binding.etPlayerLlmEndpoint.text?.toString()?.trim().orEmpty()
        val normalized = TranscriptPolisher.normalizeChatCompletionsEndpoint(endpointRaw)
        val model = binding.etPlayerLlmModel.text?.toString()?.trim().orEmpty()
        val apiKey = binding.etPlayerLlmApiKey.text?.toString()?.trim().orEmpty()
        val extraPrompt = binding.etPlayerLlmExtraPrompt.text?.toString()?.trim().orEmpty()
        val check = EndpointSecurityValidator.validate(normalized)
        if (!check.isValid) {
            binding.tvPlayerLlmStatus.text = check.errorMessage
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
        val endpoint = binding.etPlayerAsrEndpoint.text?.toString()?.trim().orEmpty()
        val model = binding.etPlayerAsrModel.text?.toString()?.trim().orEmpty()
        val apiKey = binding.etPlayerAsrApiKey.text?.toString()?.trim().orEmpty()
        val hotwords = binding.etPlayerAsrHotwords.text?.toString()?.trim().orEmpty()
        val check = EndpointSecurityValidator.validate(endpoint)
        if (!check.isValid) {
            binding.tvPlayerSettingsStatus.text = check.errorMessage
            return null
        }
        val inferredMode = if (check.normalizedUrl.startsWith("ws", ignoreCase = true) &&
            (preset.mode == AsrMode.DASHSCOPE_REALTIME || check.normalizedUrl.contains("dashscope", ignoreCase = true))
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

    private fun createAsrEngine(settings: AsrSettings): AsrEngine = when (settings.mode) {
        AsrMode.DASHSCOPE_REALTIME -> DashScopeRealtimeAsrEngine(settings)
        else -> OpenAiCompatibleAsrEngine(settings)
    }

    private fun observeSessionHubFlows(p: LivePlayerLaunchPayload) {
        lifecycleScope.launch {
            LivePlaybackSessionHub.globalOverlayRunning.collect { running ->
                binding.btnPlayerGlobalBottom.text = if (running) "关浮窗" else "浮窗"
            }
        }

        lifecycleScope.launch {
            LivePlaybackSessionHub.courseTitle.collect { title ->
                if (title.isNotBlank()) binding.tvPlayerTitle.text = title
            }
        }

        lifecycleScope.launch {
            LivePlaybackSessionHub.episodes.collect { eps ->
                eps.firstOrNull { it.isActive }?.title?.takeIf { it.isNotBlank() }?.let {
                    selectedEpisodeTitle = it
                }
                episodeAdapter.submitList(eps)
                val hasEps = eps.isNotEmpty()
                binding.tvPlayerEpisodesEmpty.visibility = if (hasEps) View.GONE else View.VISIBLE
                binding.rvPlayerEpisodes.visibility = if (hasEps) View.VISIBLE else View.GONE
            }
        }

        lifecycleScope.launch {
            LivePlaybackSessionHub.liveStreams.collect { streams ->
                streamAdapter.submitList(streams)
                binding.tvPlayerStreamsEmpty.visibility = if (streams.isEmpty()) View.VISIBLE else View.GONE
                binding.rvPlayerStreams.visibility = if (streams.isEmpty()) View.GONE else View.VISIBLE
                if (streams.isEmpty()) return@collect

                val newOptions = MultiTrackStreamComposer.buildPlayableOptions(streams)
                if (newOptions.isEmpty()) return@collect

                if (awaitingEpisodeSwitch) {
                    awaitingEpisodeSwitch = false
                    mergedFallbackAttemptedForOptionId = null
                    trackOptions = newOptions
                    val bestIdx = newOptions.indexOfFirst { it is PlayableTrackOption.Merged }.takeIf { it >= 0 } ?: 0
                    allCues = emptyList()
                    interimLiveText = ""
                    refreshTranscriptAdapter()
                    loadOptionIntoPlayer(bestIdx, buildHeaders(p), seekToMs = 0L, autoPlay = true)
                    val audioKey = newOptions[bestIdx].primaryAudioStream.normalizedKey
                    val title = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
                    val cached = cacheStore.findCues(audioKey, title)
                    if (!cached.isNullOrEmpty()) {
                        allCues = cached
                        refreshTranscriptAdapter()
                        binding.tvPlayerSubStatus.text = "已加载本集缓存字幕 (${cached.size} 条)"
                    } else {
                        binding.tvPlayerSubStatus.text = "已切换选集，可点「一键对齐字幕」生成字幕"
                    }
                    return@collect
                }

                val oldActiveId = trackOptions.getOrNull(activeOptionIndex)?.id
                val hadMerged = trackOptions.any { it is PlayableTrackOption.Merged }
                val hasNewMerged = newOptions.any { it is PlayableTrackOption.Merged }
                trackOptions = newOptions
                if (!hadMerged && hasNewMerged && exoPlayer != null) {
                    // Auto-upgrade to PPT + Teacher merged stream as soon as both views finish sniffing!
                    val mergedIdx = newOptions.indexOfFirst { it is PlayableTrackOption.Merged }
                    val curPos = exoPlayer?.currentPosition ?: 0L
                    val playing = exoPlayer?.playWhenReady ?: true
                    loadOptionIntoPlayer(mergedIdx, buildHeaders(p), seekToMs = curPos, autoPlay = playing)
                    Toast.makeText(this@LiveNativePlayerActivity, "已自动切换至 PPT 画面 + 教师声音合流", Toast.LENGTH_SHORT).show()
                } else {
                    val preserved = newOptions.indexOfFirst { it.id == oldActiveId }
                    if (preserved >= 0) {
                        activeOptionIndex = preserved
                        updateActiveTrackLabels(newOptions[preserved])
                    } else {
                        trackOptions.getOrNull(activeOptionIndex)?.let(::updateActiveTrackLabels)
                    }
                }
            }
        }

        lifecycleScope.launch {
            LiveExportRepository.state.collect { st ->
                val show = st.status != ExportStatus.IDLE
                binding.cardPlayerExportProgress.visibility = if (show) View.VISIBLE else View.GONE
                binding.tvPlayerExportStatus.text = st.detailMessage
                binding.btnPlayerCancelExport.visibility =
                    if (st.status == ExportStatus.RUNNING) View.VISIBLE else View.GONE
                if (st.status == ExportStatus.RUNNING) {
                    val pct = st.progressPercent
                    binding.progressPlayerExport.isIndeterminate = (pct == null)
                    if (pct != null) binding.progressPlayerExport.progress = pct
                } else {
                    binding.progressPlayerExport.isIndeterminate = false
                    binding.progressPlayerExport.progress = if (st.status == ExportStatus.COMPLETED) 100 else 0
                }
            }
        }
    }

    private fun setupHubCallbacks() {
        LivePlaybackSessionHub.onSeekRequested = { posMs ->
            runOnUiThread {
                exoPlayer?.seekTo(posMs)
                if (exoPlayer?.isPlaying == false) exoPlayer?.play()
            }
        }
        LivePlaybackSessionHub.onTogglePlayPause = {
            runOnUiThread {
                val p = exoPlayer ?: return@runOnUiThread
                if (p.isPlaying) p.pause() else p.play()
            }
        }
    }

    private fun initPlayer(p: LivePlayerLaunchPayload) {
        val headers = buildHeaders(p)
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        okHttpClient = client

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { exoPlayer = it }
        binding.playerView.player = player
        setControlsVisible(true, autoHide = true)

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon(isPlaying)
                if (isPlaying) {
                    scheduleAutoHideControls()
                } else if (controlsVisible) {
                    binding.playerControlsOverlay.removeCallbacks(controlsHideRunnable)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e("LiveNativePlayer", "ExoPlayer playback error: ${error.errorCodeName}", error)
                val opt = trackOptions.getOrNull(activeOptionIndex)
                if (opt is PlayableTrackOption.Merged && mergedFallbackAttemptedForOptionId != opt.id) {
                    val fallbackIdx = MultiTrackStreamComposer.findMergedFallbackIndex(trackOptions, opt)
                    if (fallbackIdx >= 0) {
                        mergedFallbackAttemptedForOptionId = opt.id
                        val resumePos = player.currentPosition.coerceAtLeast(0L)
                        Toast.makeText(
                            this@LiveNativePlayerActivity,
                            "合流播放异常，已自动切换至教师单机位",
                            Toast.LENGTH_SHORT
                        ).show()
                        loadOptionIntoPlayer(fallbackIdx, headers, seekToMs = resumePos, autoPlay = true)
                        return
                    }
                }
                Toast.makeText(
                    this@LiveNativePlayerActivity,
                    "播放器出错: ${error.errorCodeName} (${error.localizedMessage ?: "请尝试切换机位"})",
                    Toast.LENGTH_LONG
                ).show()
            }
        })

        loadOptionIntoPlayer(activeOptionIndex, headers, seekToMs = p.initialPositionMs, autoPlay = true)
    }

    private fun buildMediaSourceForStream(stream: MediaStream, headers: Map<String, String>): MediaSource {
        val client = okHttpClient ?: OkHttpClient()
        val dataSourceFactory = OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers)
        val mediaItem = MediaItem.fromUri(Uri.parse(stream.fullUrl))
        return if (stream.kind == MediaKind.HLS || stream.fullUrl.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(dataSourceFactory, DefaultExtractorsFactory())
                .createMediaSource(mediaItem)
        }
    }

    private fun updateActiveTrackLabels(opt: PlayableTrackOption) {
        val chipText = if (opt is PlayableTrackOption.Merged) {
            val vPart = if (opt.videoStream.viewNum == 5 || opt.videoStream.viewName.contains("PPT", ignoreCase = true)) {
                "PPT"
            } else {
                opt.videoStream.viewName.substringBefore(" (").trim()
            }
            val aPart = if (opt.audioStream.viewNum == 1 || opt.audioStream.viewNum == 2 || opt.audioStream.viewName.contains("教师")) {
                "教师"
            } else {
                opt.audioStream.viewName.substringBefore(" (").trim()
            }
            "$vPart+$aPart"
        } else {
            opt.label
        }
        binding.btnPlayerTrack.text = chipText
        binding.tvPlayerCurrentTrackLabel.text = "当前：${opt.label}"
    }

    private fun loadOptionIntoPlayer(
        optionIdx: Int,
        headers: Map<String, String>,
        seekToMs: Long,
        autoPlay: Boolean
    ) {
        val player = exoPlayer ?: return
        val opt = trackOptions.getOrNull(optionIdx) ?: return
        activeOptionIndex = optionIdx
        updateActiveTrackLabels(opt)

        val source: MediaSource = when (opt) {
            is PlayableTrackOption.Single -> buildMediaSourceForStream(opt.stream, headers)
            is PlayableTrackOption.Merged -> {
                val vidSrc = FilteringMediaSource(
                    buildMediaSourceForStream(opt.videoStream, headers),
                    C.TRACK_TYPE_VIDEO
                )
                val audSrc = FilteringMediaSource(
                    buildMediaSourceForStream(opt.audioStream, headers),
                    C.TRACK_TYPE_AUDIO
                )
                MergingMediaSource(true, vidSrc, audSrc)
            }
        }

        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .build()

        player.setMediaSource(source)
        if (seekToMs > 0L) player.seekTo(seekToMs)
        player.playbackParameters = PlaybackParameters(currentSpeed)
        player.playWhenReady = autoPlay
        player.prepare()
        updateSubtitleActionUi()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        var dragMode = 0
        var downX = 0f
        var downY = 0f
        var startBrightness = 0.5f
        var startVolume = 0
        var startPosMs = 0L
        var targetSeekMs = -1L

        val audioManager = getSystemService(AudioManager::class.java)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible, autoHide = true)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = exoPlayer ?: return true
                if (p.isPlaying) {
                    p.pause()
                    updatePlayPauseIcon(false)
                    showGestureHint("已暂停")
                } else {
                    p.play()
                    updatePlayPauseIcon(true)
                    showGestureHint("继续播放")
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = exoPlayer ?: return
                if (!p.isPlaying) return
                speedBeforeLongPress = currentSpeed
                isLongPressSpeedActive = true
                p.playbackParameters = PlaybackParameters(2.0f)
                showGestureHint("2.0x 倍速播放中", autoHide = false)
            }
        })

        binding.touchGestureOverlay.setOnTouchListener { v, event ->
            val width = v.width.coerceAtLeast(1)
            val height = v.height.coerceAtLeast(1)
            detector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = 0
                    targetSeekMs = -1L
                    downX = event.x
                    downY = event.y
                    startBrightness = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    startPosMs = exoPlayer?.currentPosition ?: 0L
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isLongPressSpeedActive) return@setOnTouchListener true
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (dragMode == 0 && (abs(dx) > 28f || abs(dy) > 28f)) {
                        dragMode = when {
                            abs(dx) > abs(dy) -> 3
                            downX < width * 0.5f -> 1
                            else -> 2
                        }
                    }

                    when (dragMode) {
                        1 -> {
                            val delta = -dy / height
                            val next = (startBrightness + delta).coerceIn(0.05f, 1.0f)
                            val lp = window.attributes
                            lp.screenBrightness = next
                            window.attributes = lp
                            showGestureHint("亮度 ${(next * 100).toInt()}%", autoHide = false)
                        }

                        2 -> {
                            val deltaVol = ((-dy / height) * maxVol).toInt()
                            val nextVol = (startVolume + deltaVol).coerceIn(0, maxVol)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                            val pct = (nextVol * 100) / maxVol
                            showGestureHint("音量 $pct%", autoHide = false)
                        }

                        3 -> {
                            val dur = exoPlayer?.duration ?: C.TIME_UNSET
                            if (dur > 0L && dur != C.TIME_UNSET) {
                                val deltaMs = ((dx / width) * 90_000f).toLong()
                                targetSeekMs = (startPosMs + deltaMs).coerceIn(0L, dur)
                                val deltaSec = deltaMs / 1000L
                                val sign = if (deltaSec >= 0) "+" else ""
                                showGestureHint(
                                    "${SubtitleExporter.formatClockTime(targetSeekMs)} (${sign}${deltaSec}s)",
                                    autoHide = false
                                )
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isLongPressSpeedActive) {
                        isLongPressSpeedActive = false
                        exoPlayer?.playbackParameters = PlaybackParameters(speedBeforeLongPress)
                        binding.tvGestureHint.visibility = View.GONE
                    } else if (dragMode == 3 && targetSeekMs >= 0L) {
                        exoPlayer?.seekTo(targetSeekMs)
                        binding.tvGestureHint.visibility = View.GONE
                    } else if (dragMode != 0) {
                        binding.tvGestureHint.visibility = View.GONE
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun showGestureHint(text: String, autoHide: Boolean = true) {
        binding.tvGestureHint.text = text
        binding.tvGestureHint.visibility = View.VISIBLE
        if (autoHide) {
            binding.tvGestureHint.removeCallbacks(hideGestureRunnable)
            binding.tvGestureHint.postDelayed(hideGestureRunnable, 900L)
        }
    }

    private val hideGestureRunnable = Runnable {
        binding.tvGestureHint.visibility = View.GONE
    }

    private fun restoreInitialSubtitles(p: LivePlayerLaunchPayload) {
        val primaryStream = trackOptions[activeOptionIndex].primaryAudioStream
        val initial = p.initialCues.ifEmpty {
            cacheStore.findCues(primaryStream.normalizedKey, p.courseTitle) ?: emptyList()
        }
        allCues = initial
        refreshTranscriptAdapter()
        updateSubtitleActionUi()
        if (initial.isNotEmpty()) {
            binding.tvPlayerSubStatus.text = "已同步对齐字幕 (${initial.size} 条 · 点击任意句精准跳转)"
        }
    }

    private fun handlePrimarySubtitleButton() {
        if (activeJobMode == SubtitleJobMode.LLM_POLISHING || activeJobMode == SubtitleJobMode.NOTES_GENERATING) {
            Toast.makeText(this, "正在 AI 处理中，请先停止当前任务", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeJobMode == SubtitleJobMode.OFFLINE_GENERATING || activeJobMode == SubtitleJobMode.LIVE_STREAMING) {
            activeSubtitleJob?.cancel()
            activeSubtitleJob = null
            lifecycleScope.launch(Dispatchers.IO) { runCatching { activeLiveAsrEngine?.stopRealtimeSession() } }
            activeLiveAsrEngine = null
            activeJobMode = SubtitleJobMode.IDLE
            updateSubtitleActionUi()
            binding.tvPlayerSubStatus.text = "已停止识别"
            return
        }

        prePolishCues = null
        val audioStream = trackOptions[activeOptionIndex].primaryAudioStream
        if (audioStream.kind == MediaKind.FLV) {
            startLiveFlvSubtitles(audioStream)
        } else {
            startOfflineAlignedGeneration(audioStream)
        }
    }

    private fun handlePolishButton() {
        if (activeJobMode == SubtitleJobMode.NOTES_GENERATING) {
            activeNotesJob?.cancel()
            activeNotesJob = null
            activeJobMode = if (allCues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
            binding.progressPlayerSub.visibility = View.GONE
            binding.tvPlayerSubStatus.text = "已停止生成课堂讲义"
            updateSubtitleActionUi()
            return
        }
        if (activeJobMode == SubtitleJobMode.LLM_POLISHING) {
            activePolishJob?.cancel()
            activePolishJob = null
            activeJobMode = if (allCues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
            binding.progressPlayerSub.visibility = View.GONE
            binding.tvPlayerSubStatus.text = "已停止 AI 润色（保留当前 ${allCues.size} 条字幕）"
            updateSubtitleActionUi()
            return
        }
        if (activeJobMode == SubtitleJobMode.OFFLINE_GENERATING || activeJobMode == SubtitleJobMode.LIVE_STREAMING) {
            Toast.makeText(this, "请先等待或停止当前语音识别", Toast.LENGTH_SHORT).show()
            return
        }
        if (allCues.isEmpty()) {
            Toast.makeText(this, "请先生成或加载字幕", Toast.LENGTH_SHORT).show()
            return
        }
        val p = payload ?: return
        val llm = settingsStore.loadLlmSettings()
        val normalizedUrl = TranscriptPolisher.normalizeChatCompletionsEndpoint(llm.endpoint)
        val check = EndpointSecurityValidator.validate(normalizedUrl)
        if (!check.isValid || (!check.isPrivateOrLoopback && llm.apiKey.isBlank())) {
            val hint = check.errorMessage ?: "请先填写大模型 API Key（或切换为本机 Ollama/vLLM）"
            promptConfigureLlmOrRunWizard(hint) { handlePolishButton() }
            return
        }

        if (prePolishCues == null) {
            prePolishCues = allCues.toList()
        }
        val sourceCues = allCues.toList()
        val asr = settingsStore.loadAsrSettings()
        val courseTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
        val audioStream = trackOptions.getOrNull(activeOptionIndex)?.primaryAudioStream

        activeJobMode = SubtitleJobMode.LLM_POLISHING
        updateSubtitleActionUi()
        binding.progressPlayerSub.visibility = View.VISIBLE
        binding.progressPlayerSub.progress = 0

        activePolishJob = lifecycleScope.launch {
            try {
                val res = TranscriptPolisher.polishCues(
                    cues = sourceCues,
                    settings = llm.copy(endpoint = check.normalizedUrl),
                    courseTitle = courseTitle,
                    hotwords = asr.hotwords,
                    onPartialCues = { partial ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            allCues = partial
                            refreshTranscriptAdapter()
                        }
                    }
                ) { prog ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        binding.tvPlayerSubStatus.text = prog.message
                        prog.percent?.let { binding.progressPlayerSub.progress = it }
                    }
                }
                allCues = res.cues
                if (audioStream != null && res.cues.isNotEmpty()) {
                    cacheStore.saveCues(audioStream.normalizedKey, courseTitle, res.cues)
                }
                refreshTranscriptAdapter()
                activeJobMode = if (res.cues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
                binding.tvPlayerSubStatus.text = buildString {
                    append("AI 润色完成（修正 ${res.modifiedCount} 条 · 清理 ${res.droppedCount} 条杂音")
                    if (res.failedBatches > 0) append(" · ${res.failedBatches} 批保留原文")
                    append("）")
                }
            } catch (_: CancellationException) {
                activeJobMode = if (allCues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
            } catch (t: Throwable) {
                activeJobMode = SubtitleJobMode.ERROR
                binding.tvPlayerSubStatus.text = t.message ?: "AI 润色失败"
            } finally {
                binding.progressPlayerSub.visibility = View.GONE
                updateSubtitleActionUi()
            }
        }
    }

    private fun startOfflineAlignedGeneration(audioStream: MediaStream) {
        val p = payload ?: return
        val settings = settingsStore.loadAsrSettings()
        val engine = createAsrEngine(settings)

        activeJobMode = SubtitleJobMode.OFFLINE_GENERATING
        updateSubtitleActionUi()
        binding.progressPlayerSub.visibility = View.VISIBLE
        binding.progressPlayerSub.progress = 0

        val courseTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
        activeSubtitleJob = lifecycleScope.launch {
            try {
                val res = OfflineAlignedTranscriber.transcribeVodStream(
                    cacheDir = applicationContext.cacheDir,
                    streamUrl = audioStream.fullUrl,
                    headers = buildHeaders(p),
                    asrEngine = engine,
                    concurrency = settings.concurrency,
                    courseTitle = courseTitle,
                    hotwords = settings.hotwords,
                    onPartialCues = { partial ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            allCues = partial
                            refreshTranscriptAdapter()
                        }
                    }
                ) { prog ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        binding.tvPlayerSubStatus.text = prog.message
                        prog.percent?.let { binding.progressPlayerSub.progress = it }
                    }
                }
                allCues = res.cues
                val courseTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
                cacheStore.saveCues(audioStream.normalizedKey, courseTitle, res.cues)
                refreshTranscriptAdapter()
                activeJobMode = SubtitleJobMode.TIMED_REPLAY
                binding.tvPlayerSubStatus.text = "对齐字幕已就绪 (${res.cues.size} 条 · 自动同步滚动中)"
            } catch (_: CancellationException) {
                activeJobMode = SubtitleJobMode.IDLE
            } catch (t: Throwable) {
                activeJobMode = SubtitleJobMode.ERROR
                binding.tvPlayerSubStatus.text = t.message ?: "生成对齐字幕失败"
            } finally {
                binding.progressPlayerSub.visibility = View.GONE
                updateSubtitleActionUi()
            }
        }
    }

    private fun startLiveFlvSubtitles(audioStream: MediaStream) {
        val p = payload ?: return
        val settings = settingsStore.loadAsrSettings()
        val engine = createAsrEngine(settings)
        activeLiveAsrEngine = engine
        activeJobMode = SubtitleJobMode.LIVE_STREAMING
        updateSubtitleActionUi()
        binding.tvPlayerSubStatus.text = "正在启动直播实时字幕 (${engine.displayName})..."

        activeSubtitleJob = lifecycleScope.launch(Dispatchers.IO) {
            var decoder: FlvAudioDemuxer.LiveAacDecoderSession? = null
            try {
                engine.startRealtimeSession(object : RealtimeAsrListener {
                    override fun onStatus(status: String) {
                        runOnUiThread { binding.tvPlayerSubStatus.text = status }
                    }

                    override fun onInterim(text: String, startMs: Long) {
                        interimLiveText = text
                    }

                    override fun onFinal(cue: TranscriptCue) {
                        interimLiveText = ""
                        allCues = allCues + cue
                        runOnUiThread { refreshTranscriptAdapter() }
                    }

                    override fun onError(message: String) {
                        runOnUiThread { binding.tvPlayerSubStatus.text = message }
                    }
                })

                val reqBuilder = Request.Builder().url(audioStream.fullUrl)
                buildHeaders(p).forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }

                decoder = FlvAudioDemuxer.LiveAacDecoderSession { pcm -> engine.pushPcm16(pcm) }
                val demuxer = FlvAudioDemuxer()
                val streamHttp = okHttpClient ?: OkHttpClient()
                streamHttp.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("连接直播音轨失败 (HTTP ${resp.code})")
                    val input = resp.body?.byteStream() ?: throw IOException("直播流为空")
                    demuxer.readAudioTags(input, shouldStop = { !isActive }) { tag ->
                        decoder.feedTag(tag)
                    }
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                runOnUiThread { binding.tvPlayerSubStatus.text = t.message ?: "直播实时字幕中断" }
            } finally {
                runCatching { decoder?.close() }
                runCatching { engine.stopRealtimeSession() }
                activeLiveAsrEngine = null
                activeJobMode = SubtitleJobMode.IDLE
                runOnUiThread { updateSubtitleActionUi() }
            }
        }
    }

    private fun startClockSyncLoop() {
        clockSyncJob?.cancel()
        clockSyncJob = lifecycleScope.launch {
            while (isActive) {
                val p = exoPlayer
                val posMs = p?.currentPosition ?: 0L
                val durMs = p?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                val isPlaying = p?.isPlaying ?: false
                if (!isUserScrubbingSeekBar) {
                    val durStr = if (durMs > 0L) SubtitleExporter.formatClockTime(durMs) else "--:--"
                    binding.tvPlayerTime.text = "${SubtitleExporter.formatClockTime(posMs)} / $durStr"
                    binding.seekBarPlayer.isEnabled = durMs > 0L
                    if (durMs > 0L) {
                        binding.seekBarPlayer.progress = ((posMs * 1000L) / durMs).toInt().coerceIn(0, 1000)
                    }
                }
                updatePlayPauseIcon(isPlaying)
                val isLive = trackOptions.getOrNull(activeOptionIndex)?.primaryAudioStream?.kind == MediaKind.FLV
                val badge = if (isLive) "LIVE" else "SRT"

                val activeIdx = if (isLive && activeJobMode == SubtitleJobMode.LIVE_STREAMING) {
                    if (allCues.isNotEmpty()) allCues.lastIndex else -1
                } else {
                    MultiTrackStreamComposer.findActiveCueIndex(allCues, posMs)
                }

                val activeId = allCues.getOrNull(activeIdx)?.id
                if (transcriptAdapter.highlightedCueId != activeId) {
                    transcriptAdapter.highlightedCueId = activeId
                }
                if (activeIdx >= 0 &&
                    activeIdx != lastAutoCenteredIdx &&
                    searchQuery.isBlank() &&
                    !isLandscape &&
                    !isInPip &&
                    binding.playerTabSubtitle.visibility == View.VISIBLE
                ) {
                    val elapsedSinceDrag = SystemClock.elapsedRealtime() - lastManualScrollMs
                    if (elapsedSinceDrag > 4000L) {
                        lastAutoCenteredIdx = activeIdx
                        smoothCenterTranscript(activeIdx)
                    }
                }

                val state = SubtitleOverlayState(
                    cues = allCues,
                    activeCueIndex = activeIdx,
                    interimText = interimLiveText,
                    badge = badge,
                    isPlaying = isPlaying,
                    title = LivePlaybackSessionHub.courseTitle.value.ifBlank { payload?.courseTitle.orEmpty() },
                    visible = (isLandscape && fullscreenOverlayEnabled && !isInPip) || LivePlaybackSessionHub.globalOverlayRunning.value
                )
                LivePlaybackSessionHub.updateOverlayState { state }
                if (isLandscape && fullscreenOverlayEnabled && !isInPip) {
                    binding.fullscreenSubtitleFloat.visibility = View.VISIBLE
                    binding.fullscreenSubtitleFloat.updateState(state)
                } else {
                    binding.fullscreenSubtitleFloat.visibility = View.GONE
                }

                delay(150L)
            }
        }
    }

    private fun smoothCenterTranscript(pos: Int) {
        if (pos < 0 || pos >= transcriptAdapter.itemCount) return
        val scroller = object : LinearSmoothScroller(this) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                boxStart: Int,
                boxEnd: Int,
                snapPreference: Int
            ): Int = (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)
        }
        scroller.targetPosition = pos
        transcriptLayoutManager.startSmoothScroll(scroller)
    }

    private fun refreshTranscriptAdapter() {
        val list = if (searchQuery.isBlank()) allCues else allCues.filter {
            it.text.contains(searchQuery, ignoreCase = true)
        }
        transcriptAdapter.submitList(list)
        val hasItems = allCues.isNotEmpty()
        binding.tvPlayerTranscriptEmpty.visibility = if (hasItems) View.GONE else View.VISIBLE
        binding.rvPlayerTranscript.visibility = if (hasItems) View.VISIBLE else View.GONE
    }

    private fun updateSubtitleActionUi() {
        val audioStream = trackOptions.getOrNull(activeOptionIndex)?.primaryAudioStream
        val isLive = audioStream?.kind == MediaKind.FLV
        binding.btnPlayerSubToggle.text = when (activeJobMode) {
            SubtitleJobMode.OFFLINE_GENERATING -> "停止生成"
            SubtitleJobMode.LIVE_STREAMING -> "停止实时"
            else -> when {
                isLive -> "实时字幕"
                allCues.isNotEmpty() -> "重新对齐"
                else -> "一键对齐"
            }
        }
        binding.btnPlayerSubPolish.text = when (activeJobMode) {
            SubtitleJobMode.LLM_POLISHING -> "停止润色"
            SubtitleJobMode.NOTES_GENERATING -> "停止讲义"
            else -> "润色"
        }
    }

    private fun showTrackPickerDialog() {
        val labels = trackOptions.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择机位 / 音视频合流")
            .setSingleChoiceItems(labels, activeOptionIndex) { dialog, which ->
                dialog.dismiss()
                if (which != activeOptionIndex) {
                    val p = payload ?: return@setSingleChoiceItems
                    val pos = exoPlayer?.currentPosition ?: 0L
                    val playWhenReady = exoPlayer?.playWhenReady ?: true
                    loadOptionIntoPlayer(which, buildHeaders(p), seekToMs = pos, autoPlay = playWhenReady)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f)
        val labels = speeds.map { "${it}x" }.toTypedArray()
        val checked = speeds.indexOfFirst { abs(it - currentSpeed) < 0.05f }.coerceAtLeast(1)
        AlertDialog.Builder(this)
            .setTitle("播放倍速")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                currentSpeed = speeds[which]
                binding.btnPlayerSpeed.text = "${currentSpeed}x"
                exoPlayer?.playbackParameters = PlaybackParameters(currentSpeed)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setControlsVisible(visible: Boolean, autoHide: Boolean = true) {
        controlsVisible = visible
        binding.playerControlsOverlay.removeCallbacks(controlsHideRunnable)
        binding.playerControlsOverlay.visibility = if (visible && !isInPip) View.VISIBLE else View.GONE
        if (visible && autoHide) {
            scheduleAutoHideControls()
        }
    }

    private fun scheduleAutoHideControls() {
        binding.playerControlsOverlay.removeCallbacks(controlsHideRunnable)
        if (controlsVisible && exoPlayer?.isPlaying == true && !isUserScrubbingSeekBar && !isInPip) {
            binding.playerControlsOverlay.postDelayed(controlsHideRunnable, 4000L)
        }
    }

    private fun showPlayerMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "画中画 (PiP)")
        val floatTitle = if (LivePlaybackSessionHub.globalOverlayRunning.value) "关闭跨应用全局浮窗" else "开启跨应用全局浮窗"
        popup.menu.add(0, 2, 1, floatTitle)
        val subTitle = if (fullscreenOverlayEnabled) "隐藏横屏滚动字幕" else "显示横屏滚动字幕"
        popup.menu.add(0, 3, 2, subTitle)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> enterPipModeCompat()
                2 -> toggleGlobalOverlay()
                3 -> {
                    fullscreenOverlayEnabled = !fullscreenOverlayEnabled
                    Toast.makeText(
                        this,
                        if (fullscreenOverlayEnabled) "横屏时将显示滚动字幕" else "已隐藏横屏滚动字幕",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            true
        }
        popup.show()
    }

    private fun showSubMoreMenu(anchor: View) {
        val stream = trackOptions.getOrNull(activeOptionIndex)?.primaryAudioStream
        val cachedNotes = cacheStore.findLectureNotes(stream?.normalizedKey)
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "导出 .SRT 外挂字幕")
        popup.menu.add(0, 2, 1, "导出 .VTT 网页字幕")
        popup.menu.add(0, 3, 2, "导出 .TXT 纯文本时间轴")
        popup.menu.add(0, 4, 3, "导出 .MD Markdown 笔记")
        popup.menu.add(
            0,
            8,
            4,
            if (activeJobMode == SubtitleJobMode.NOTES_GENERATING) "停止生成讲义" else "生成 AI 课堂讲义 (.md)"
        )
        if (cachedNotes != null) {
            popup.menu.add(0, 9, 5, "查看已缓存讲义")
        }
        popup.menu.add(0, 6, 6, "AI 润色纠错")
        if (prePolishCues != null) {
            popup.menu.add(0, 7, 7, "还原润色前原文")
        }
        popup.menu.add(0, 5, 8, "清空当前课程字幕")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> exportTranscriptToFile("srt")
                2 -> exportTranscriptToFile("vtt")
                3 -> exportTranscriptToFile("txt")
                4 -> exportTranscriptToFile("md")
                8 -> handleGenerateLectureNotes()
                9 -> cachedNotes?.let { showLectureNotesPreviewDialog(it) }
                6 -> handlePolishButton()
                7 -> {
                    val orig = prePolishCues
                    if (orig != null && orig.isNotEmpty()) {
                        allCues = orig
                        prePolishCues = null
                        val courseTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { payload?.courseTitle.orEmpty() }
                        if (stream != null) cacheStore.saveCues(stream.normalizedKey, courseTitle, orig)
                        refreshTranscriptAdapter()
                        binding.tvPlayerSubStatus.text = "已还原润色前原文 (${orig.size} 条)"
                        updateSubtitleActionUi()
                    }
                }
                5 -> {
                    allCues = emptyList()
                    prePolishCues = null
                    interimLiveText = ""
                    cacheStore.removeCues(stream?.normalizedKey)
                    refreshTranscriptAdapter()
                    binding.tvPlayerSubStatus.text = "已清空当前课程字幕缓存"
                    updateSubtitleActionUi()
                }
            }
            true
        }
        popup.show()
    }

    private fun handleGenerateLectureNotes() {
        if (activeJobMode == SubtitleJobMode.NOTES_GENERATING) {
            activeNotesJob?.cancel()
            activeNotesJob = null
            activeJobMode = if (allCues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
            binding.progressPlayerSub.visibility = View.GONE
            binding.tvPlayerSubStatus.text = "已停止生成课堂讲义"
            updateSubtitleActionUi()
            return
        }
        if (activeJobMode == SubtitleJobMode.OFFLINE_GENERATING ||
            activeJobMode == SubtitleJobMode.LIVE_STREAMING ||
            activeJobMode == SubtitleJobMode.LLM_POLISHING
        ) {
            Toast.makeText(this, "请先等待或停止当前识别/润色任务", Toast.LENGTH_SHORT).show()
            return
        }
        if (allCues.isEmpty()) {
            Toast.makeText(this, "请先生成或加载逐字稿", Toast.LENGTH_SHORT).show()
            return
        }
        val p = payload ?: return
        val llm = settingsStore.loadLlmSettings()
        val normalizedUrl = TranscriptPolisher.normalizeChatCompletionsEndpoint(llm.endpoint)
        val check = EndpointSecurityValidator.validate(normalizedUrl)
        if (!check.isValid || (!check.isPrivateOrLoopback && llm.apiKey.isBlank())) {
            val hint = check.errorMessage ?: "请先填写大模型 API Key（或切换为本机 Ollama/vLLM）"
            promptConfigureLlmOrRunWizard(hint) { handleGenerateLectureNotes() }
            return
        }

        val sourceCues = allCues.toList()
        val asr = settingsStore.loadAsrSettings()
        val courseTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
        val activeEpisode = resolveActiveEpisodeLabel()
        val rawDurMs = exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: sourceCues.lastOrNull()?.endMs
            ?: 0L
        val durationStr = if (rawDurMs > 0L) SubtitleExporter.formatClockTime(rawDurMs) else ""
        val audioStream = trackOptions.getOrNull(activeOptionIndex)?.primaryAudioStream

        activeJobMode = SubtitleJobMode.NOTES_GENERATING
        updateSubtitleActionUi()
        binding.progressPlayerSub.visibility = View.VISIBLE
        binding.progressPlayerSub.isIndeterminate = true

        activeNotesJob = lifecycleScope.launch {
            try {
                val res = LectureNotesGenerator.generateNotes(
                    cues = sourceCues,
                    settings = llm.copy(endpoint = check.normalizedUrl),
                    meta = LectureNotesMeta(
                        courseTitle = courseTitle,
                        episode = activeEpisode,
                        teacher = p.teacher,
                        classroom = p.classroom,
                        duration = durationStr,
                        model = llm.model,
                        cueCount = sourceCues.size
                    ),
                    hotwords = asr.hotwords
                ) { prog ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        binding.tvPlayerSubStatus.text = prog.message
                    }
                }
                if (audioStream != null) {
                    cacheStore.saveLectureNotes(audioStream.normalizedKey, res.markdown)
                }
                activeJobMode = if (allCues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
                binding.tvPlayerSubStatus.text = "AI 课堂讲义已就绪 (${res.charCount} 字)"
                showLectureNotesPreviewDialog(res.markdown)
            } catch (_: CancellationException) {
                activeJobMode = if (allCues.isNotEmpty()) SubtitleJobMode.TIMED_REPLAY else SubtitleJobMode.IDLE
            } catch (t: Throwable) {
                activeJobMode = SubtitleJobMode.ERROR
                binding.tvPlayerSubStatus.text = t.message ?: "生成课堂讲义失败"
                Toast.makeText(this@LiveNativePlayerActivity, t.message ?: "生成课堂讲义失败", Toast.LENGTH_LONG).show()
            } finally {
                binding.progressPlayerSub.isIndeterminate = false
                binding.progressPlayerSub.visibility = View.GONE
                updateSubtitleActionUi()
            }
        }
    }

    private fun showLectureNotesPreviewDialog(markdown: String) {
        if (isFinishing || isDestroyed) return
        val density = resources.displayMetrics.density
        val padPx = (16 * density).toInt()
        val linkColor = ContextCompat.getColor(this, R.color.live_media_primary)
        val textColor = ContextCompat.getColor(this, R.color.live_media_text_primary)

        val spannable = SpannableStringBuilder(markdown)
        var dialogRef: AlertDialog? = null
        val tsRegex = Regex("""\[(\d{1,2}:\d{2}(?::\d{2})?)\]""")
        for (match in tsRegex.findAll(markdown)) {
            val clockStr = match.groupValues[1]
            val targetMs = SubtitleExporter.parseClockStringToMs(clockStr) ?: continue
            spannable.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        exoPlayer?.seekTo(targetMs)
                        if (exoPlayer?.isPlaying == false) exoPlayer?.play()
                        dialogRef?.dismiss()
                        Toast.makeText(this@LiveNativePlayerActivity, "已跳转至 $clockStr", Toast.LENGTH_SHORT).show()
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.color = linkColor
                        ds.isUnderlineText = true
                    }
                },
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        val tv = TextView(this).apply {
            text = spannable
            setTextColor(textColor)
            textSize = 13.5f
            setLineSpacing(0f, 1.35f)
            setPadding(padPx, padPx, padPx, padPx)
            setTextIsSelectable(true)
            movementMethod = LinkMovementMethod.getInstance()
        }
        val scrollView = ScrollView(this).apply {
            addView(
                tv,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        dialogRef = AlertDialog.Builder(this)
            .setTitle("AI 课堂讲义 (点击时间可跳看视频)")
            .setView(scrollView)
            .setPositiveButton("导出 .MD") { _, _ ->
                exportLectureNotesToFile(markdown)
            }
            .setNeutralButton("复制全文") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("lecture_notes", markdown))
                Toast.makeText(this, "讲义已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .create()
        dialogRef.show()
    }

    private fun exportLectureNotesToFile(markdown: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val p = payload!!
                val rawTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
                val name = buildLiveExportFilename(rawTitle, "课程笔记", "课堂讲义", "md", resolveActiveEpisodeLabel())
                val target = MediaStoreSaver.openTarget(applicationContext, MediaBucket.DOCUMENT, name, "text/markdown")
                target.outputStream.write(markdown.toByteArray(Charsets.UTF_8))
                target.commit().displayPath
            }
            withContext(Dispatchers.Main) {
                res.onSuccess { path -> Toast.makeText(this@LiveNativePlayerActivity, "讲义已保存至 $path", Toast.LENGTH_LONG).show() }
                    .onFailure { err -> Toast.makeText(this@LiveNativePlayerActivity, err.message ?: "导出失败", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun exportTranscriptToFile(fmt: String) {
        if (allCues.isEmpty()) {
            Toast.makeText(this, "请先生成或加载字幕", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val p = payload!!
                val rawTitle = LivePlaybackSessionHub.courseTitle.value.ifBlank { p.courseTitle }
                val activeEpisode = resolveActiveEpisodeLabel()
                val title = TranscriptSanitizer.cleanExportTitle(rawTitle).ifBlank { "课程逐字稿" }
                val meta = TranscriptMeta(
                    title = title,
                    episode = activeEpisode,
                    teacher = p.teacher,
                    classroom = p.classroom,
                    exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
                )
                val body = when (fmt) {
                    "vtt" -> SubtitleExporter.exportToVtt(allCues)
                    "txt" -> SubtitleExporter.exportToTxt(allCues, meta)
                    "md" -> SubtitleExporter.exportToMarkdown(allCues, meta)
                    else -> SubtitleExporter.exportToSrt(allCues)
                }
                val suffix = if (fmt.equals("md", ignoreCase = true)) "课堂笔记" else "字幕"
                val name = buildLiveExportFilename(rawTitle, "课程逐字稿", suffix, fmt, activeEpisode)
                val mime = when (fmt.lowercase(Locale.ROOT)) {
                    "md" -> "text/markdown"
                    "vtt" -> "text/vtt"
                    else -> "text/plain"
                }
                val target = MediaStoreSaver.openTarget(applicationContext, MediaBucket.DOCUMENT, name, mime)
                target.outputStream.write(body.toByteArray(Charsets.UTF_8))
                target.commit().displayPath
            }
            withContext(Dispatchers.Main) {
                res.onSuccess { path -> Toast.makeText(this@LiveNativePlayerActivity, "已保存至 $path", Toast.LENGTH_LONG).show() }
                    .onFailure { err -> Toast.makeText(this@LiveNativePlayerActivity, err.message ?: "导出失败", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun toggleGlobalOverlay() {
        if (LivePlaybackSessionHub.globalOverlayRunning.value) {
            GlobalSubtitleOverlayService.stop(this)
            Toast.makeText(this, "已关闭全局滚动字幕浮窗", Toast.LENGTH_SHORT).show()
            return
        }
        if (!GlobalSubtitleOverlayService.canDrawOverlays(this)) {
            GlobalSubtitleOverlayService.openOverlayPermissionSettings(this)
            return
        }
        GlobalSubtitleOverlayService.start(this)
        Toast.makeText(this, "已开启全局滚动字幕（切到笔记/微信可悬浮看字幕并后台听课）", Toast.LENGTH_LONG).show()
    }

    private fun enterPipModeCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } else {
            Toast.makeText(this, "当前系统版本不支持画中画，请使用「全局浮窗」后台听课", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            exoPlayer?.isPlaying == true &&
            !LivePlaybackSessionHub.globalOverlayRunning.value
        ) {
            enterPipModeCompat()
        }
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        if (playPauseIconShowsPause == isPlaying) return
        playPauseIconShowsPause = isPlaying
        binding.btnPlayerPlayPause.setImageResource(
            if (isPlaying) R.drawable.live_media_ic_pause else R.drawable.live_media_ic_play_arrow
        )
        binding.btnPlayerPlayPause.contentDescription = if (isPlaying) "暂停" else "播放"
    }

    private fun pausePlaybackForStop() {
        exoPlayer?.let { player ->
            player.playWhenReady = false
            player.pause()
        }
        if (::binding.isInitialized) {
            updatePlayPauseIcon(false)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val wasInPip = isInPip
        isInPip = isInPictureInPictureMode
        if (wasInPip && !isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            pausePlaybackForStop()
        }
        binding.statusBarSpacer.visibility = if (isInPip || isLandscape) View.GONE else View.VISIBLE
        binding.panelPortraitTranscript.visibility = if (isInPip || isLandscape) View.GONE else View.VISIBLE
        setControlsVisible(!isInPip, autoHide = true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayoutForOrientation(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun applyLayoutForOrientation(landscape: Boolean) {
        isLandscape = landscape
        val lp = binding.playerContainer.layoutParams
        if (landscape) {
            binding.statusBarSpacer.visibility = View.GONE
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            binding.panelPortraitTranscript.visibility = View.GONE
        } else {
            binding.statusBarSpacer.visibility = if (isInPip) View.GONE else View.VISIBLE
            if (statusBarTopInsetPx > 0) {
                binding.statusBarSpacer.layoutParams = binding.statusBarSpacer.layoutParams.apply {
                    height = statusBarTopInsetPx
                }
            }
            val screenWidth = resources.displayMetrics.widthPixels
            lp.height = (screenWidth * 9) / 16
            binding.panelPortraitTranscript.visibility = if (isInPip) View.GONE else View.VISIBLE
            binding.fullscreenSubtitleFloat.visibility = View.GONE
        }
        applySystemBarAppearance(landscape)
        binding.playerContainer.layoutParams = lp
    }

    private fun buildHeaders(p: LivePlayerLaunchPayload): Map<String, String> = buildMap {
        if (p.cookie.isNotBlank()) put("Cookie", p.cookie)
        put("Referer", p.pageUrl.ifBlank { "https://live.usst.edu.cn/" })
        put("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
    }

    override fun onResume() {
        super.onResume()
        LivePlaybackSessionHub.setNativePlayerActive(true)
    }

    override fun onStop() {
        super.onStop()
        // While PiP is visible on screen, Android stays in STARTED (onPause only, not onStop).
        // Reaching onStop() while isInPip==true means PiP was dismissed/closed or hidden,
        // so playback must pause immediately. Only keep background audio when GlobalSubtitleOverlayService
        // is explicitly running outside PiP.
        val keepBackgroundAudio = !isInPip && LivePlaybackSessionHub.globalOverlayRunning.value
        if (!keepBackgroundAudio && !isChangingConfigurations) {
            pausePlaybackForStop()
        }
    }

    private fun notifyCloseOnce() {
        if (closeNotified || isChangingConfigurations) return
        closeNotified = true
        LivePlaybackSessionHub.setNativePlayerActive(false)
        LivePlaybackSessionHub.notifyNativePlayerClosed(stayOnWebOnClose)
    }

    override fun finish() {
        notifyCloseOnce()
        super.finish()
    }

    override fun onDestroy() {
        notifyCloseOnce()
        clockSyncJob?.cancel()
        activeSubtitleJob?.cancel()
        activePolishJob?.cancel()
        activeNotesJob?.cancel()
        binding.playerControlsOverlay.removeCallbacks(controlsHideRunnable)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { activeLiveAsrEngine?.stopRealtimeSession() } }
        LivePlaybackSessionHub.onSeekRequested = null
        LivePlaybackSessionHub.onTogglePlayPause = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }
}

package cn.edu.usst.jwgl.ui.tronclass

import android.app.Activity.RESULT_OK
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.ChaoXingPreferences
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.local.TronClassDataCacheManager
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.model.ChaoXingActiveItem
import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.ChaoXingWork
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.model.TronClassTodo
import cn.edu.usst.jwgl.data.model.UnifiedActiveRollcall
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedCourse
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import cn.edu.usst.jwgl.data.network.ChaoXingClient
import cn.edu.usst.jwgl.data.network.ChaoXingRequestGuard
import cn.edu.usst.jwgl.data.network.RollcallVerificationState
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.databinding.LayoutPageTronclassBinding
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.ui.common.MotionHelper
import cn.edu.usst.jwgl.ui.scanner.MlKitScannerActivity
import cn.edu.usst.jwgl.util.AppAuthExpiredException
import cn.edu.usst.jwgl.util.ChaoXingRiskControlException
import cn.edu.usst.jwgl.util.RollcallNotificationHelper
import cn.edu.usst.jwgl.util.getFriendlyErrorMessage
import cn.edu.usst.jwgl.worker.RollcallMonitorScheduler
import cn.edu.usst.jwgl.worker.TronClassDdlScheduler
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import eightbitlab.com.blurview.RenderEffectBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object TronClassHomePerfHelper {
    data class SemesterChipsSignature(
        val semesterCodes: List<String>,
        val hasOther: Boolean
    )

    fun shouldRebuildLayoutManagers(
        appliedTabletLandscape: Boolean?,
        targetTabletLandscape: Boolean,
        allAttached: Boolean
    ): Boolean = !allAttached || appliedTabletLandscape != targetTabletLandscape

    fun shouldThrottleSilentRollcall(
        lastCheckAtMs: Long,
        nowMs: Long,
        minIntervalMs: Long = 3_000L
    ): Boolean = lastCheckAtMs > 0L && (nowMs - lastCheckAtMs) < minIntervalMs
}

/**
 * 一网畅学 (TronClass) 独立功能主页面 Fragment
 * 集中管理课堂在读课程、待办作业测验、全智能签到分流（雷达/口令/扫码）、二级页面导航与离线秒开缓存。
 */
class TronClassFragment : Fragment() {

    private var _binding: LayoutPageTronclassBinding? = null
    internal val binding get() = _binding!!

    internal val tronClassClient by lazy { TronClassClient(requireContext()) }
    internal val chaoXingClient by lazy { ChaoXingClient(requireContext()) }
    private val chaoXingDetailClient by lazy { cn.edu.usst.jwgl.data.network.ChaoXingCourseDetailClient(requireContext()) }
    private lateinit var tronClassTodoAdapter: TronClassTodoAdapter
    private lateinit var tronClassBulletinAdapter: TronClassBulletinAdapter
    private lateinit var tronClassCourseAdapter: TronClassCourseAdapter

    internal var allTronClassCourses: List<TronClassCourse> = emptyList()
    private var allTronClassBulletins: List<TronClassBulletin> = emptyList()
    internal var allUnifiedCourses: List<UnifiedCourse> = emptyList()
    private var allUnifiedTodos: List<UnifiedTodo> = emptyList()
    private var allUnifiedBulletins: List<UnifiedBulletin> = emptyList()
    internal var isDualPlatformMode: Boolean = false
    private var pendingEnableDualPlatformAfterLogin: Boolean = false
    private var currentPlatformFilter: LearningPlatform? = LearningPlatform.TRONCLASS
    private var currentSelectedSemester: String? = null
    private var tronClassCourseSearchQuery: String = ""
    internal var tronClassActiveRollcalls: List<TronClassRollcall> = emptyList()
    internal var allUnifiedActiveRollcalls: List<UnifiedActiveRollcall> = emptyList()
    private val signedRollcallKeys = mutableSetOf<String>()
    private val latestRollcallMyStatus = mutableMapOf<String, String>()
    internal var cachedChaoXingCourses: List<ChaoXingCourse> = emptyList()
    private var loadDataJob: kotlinx.coroutines.Job? = null
    private var localCacheJob: kotlinx.coroutines.Job? = null
    private var silentRollcallJob: kotlinx.coroutines.Job? = null
    private var unverifiedRecheckJob: kotlinx.coroutines.Job? = null
    private var unverifiedRecheckKey: String? = null
    private var dualTodosRefreshJob: kotlinx.coroutines.Job? = null
    private var initialLoadJob: kotlinx.coroutines.Job? = null
    private var heroCourseResolveJob: kotlinx.coroutines.Job? = null
    private var heroMinuteTickerJob: kotlinx.coroutines.Job? = null
    private var currentHeroCourseStatus: cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus =
        cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.NoTerm
    private var appliedTabletLandscapeLayout: Boolean? = null
    private var lastSemesterChipsSignature: TronClassHomePerfHelper.SemesterChipsSignature? = null
    private var lastHeaderHeightPx: Int = 0
    private var isHeaderBlurActive: Boolean = true
    private var isTronClassLoggedInCached: Boolean? = null
    private var isChaoXingLoggedInCached: Boolean = false
    private var lastRollcallCheckAtMs: Long = 0L
    private var isAutoAuthenticatingTronClass = false
    internal var pendingChaoXingQrCourseId: String? = null
    internal var pendingChaoXingQrClassId: String? = null
    internal var pendingChaoXingQrActiveId: Long = 0L
    internal var pendingChaoXingQrCourseName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            pendingChaoXingQrCourseId = it.getString("pending_cx_qr_course_id")
            pendingChaoXingQrClassId = it.getString("pending_cx_qr_class_id")
            pendingChaoXingQrActiveId = it.getLong("pending_cx_qr_active_id", 0L)
            pendingChaoXingQrCourseName = it.getString("pending_cx_qr_course_name")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pending_cx_qr_course_id", pendingChaoXingQrCourseId)
        outState.putString("pending_cx_qr_class_id", pendingChaoXingQrClassId)
        outState.putLong("pending_cx_qr_active_id", pendingChaoXingQrActiveId)
        outState.putString("pending_cx_qr_course_name", pendingChaoXingQrCourseName)
    }

    // 授权登录 Launcher
    private val tronClassLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        isAutoAuthenticatingTronClass = false
        if (res.resultCode == RESULT_OK) {
            isTronClassLoggedInCached = true
            updateTronClassUserHeader()
            loadTronClassData(forceRefresh = true)
        } else {
            updateTronClassUserHeader()
        }
    }

    // 超星学习通登录 Launcher
    private val chaoXingLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            isChaoXingLoggedInCached = true
            updateTronClassUserHeader()
            context?.let { ChaoXingRequestGuard.clearCooldown(it) }
            if (pendingEnableDualPlatformAfterLogin) {
                pendingEnableDualPlatformAfterLogin = false
                applyDualPlatformMode(enabled = true, triggerRefresh = true)
            } else {
                loadTronClassData(forceRefresh = true)
            }
        } else {
            updateTronClassUserHeader()
            pendingEnableDualPlatformAfterLogin = false
        }
    }

    // 超星学习通内置网页签到 Launcher
    internal val chaoXingWebSignLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        rollcallCoordinator.handleChaoXingWebSignResult(result.data)
    }

    // Google ML Kit 扫码 Launcher
    internal val tronClassMlKitScannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val rawContents = result.data?.getStringExtra(MlKitScannerActivity.EXTRA_SCAN_RESULT) ?: ""
            if (rawContents.isNotBlank()) {
                handleScannedQrResult(rawContents)
            } else {
                clearPendingChaoXingQrTarget()
            }
        } else {
            clearPendingChaoXingQrTarget()
        }
    }

    companion object {
        private const val TAG = "TronClassFragment"
        private var instanceRef: java.lang.ref.WeakReference<TronClassFragment>? = null

        fun newInstance(): TronClassFragment = TronClassFragment()

        fun onRollcallCompleted(effectiveId: Long) {
            instanceRef?.get()?.markRollcallCompleted(effectiveId)
        }

        fun refreshRollcallCardState() {
            instanceRef?.get()?.let { frag ->
                frag.activity?.runOnUiThread {
                    if (frag._binding != null) {
                        frag.updateHeroCardAndSignButtonState()
                    }
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = LayoutPageTronclassBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        instanceRef = java.lang.ref.WeakReference(this)

        binding.layoutTronclass.visibility = View.VISIBLE

        setupWindowInsets()
        setupBlurView()
        setupAdapters()
        setupCourseSearch()
        setupButtons()
        setupBackStackListener()
        applyAdaptiveLayout()

        // 初始化双平台融合/纯畅课模式
        isDualPlatformMode = TronClassPreferences.getInstance(requireContext()).isDualPlatformModeEnabled()
        currentPlatformFilter = if (isDualPlatformMode) null else LearningPlatform.TRONCLASS
        updatePlatformModeButtonState()

        // 🚀 0ms 秒开：异步线程统一完成账号校验、存储预热与本地持久化缓存加载，再触发网络刷新
        startInitialCacheAndSync()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyAdaptiveLayout()
        checkAndRefreshHeaderSpacing()
    }

    fun onTabSelected() {
        syncDrawerButtonVisibility()
        checkAndRefreshHeaderSpacing()
        refreshDualPlatformTodosFromCacheAsync()
    }

    override fun onResume() {
        super.onResume()
        refreshDualPlatformTodosFromCacheAsync()
        applyAdaptiveLayout()
        checkAndRefreshHeaderSpacing()
        refreshHeroCourseStatusAsync()
        startHeroMinuteTicker()
        val ctx = context ?: return
        val tcLogged = isTronClassLoggedInCached
            ?: TronClassPreferences.getInstance(ctx).getSessionMetaFast()?.isLoggedIn
            ?: false
        if (tcLogged && !TronClassHomePerfHelper.shouldThrottleSilentRollcall(
                lastRollcallCheckAtMs,
                System.currentTimeMillis()
            )
        ) {
            refreshActiveRollcallsSilently()
        }
    }

    override fun onPause() {
        super.onPause()
        heroMinuteTickerJob?.cancel()
        heroMinuteTickerJob = null
    }

    private fun startHeroMinuteTicker() {
        heroMinuteTickerJob?.cancel()
        heroMinuteTickerJob = viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000L)
                if (!isAdded || _binding == null) break
                refreshHeroCourseStatusAsync()
            }
        }
    }

    private fun refreshHeroCourseStatusAsync() {
        val ctx = context?.applicationContext ?: return
        heroCourseResolveJob?.cancel()
        heroCourseResolveJob = viewLifecycleOwner.lifecycleScope.launch {
            val status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                cn.edu.usst.jwgl.data.wakeup.NextCourseResolver.resolve(ctx)
            }
            if (!isAdded || _binding == null) return@launch
            currentHeroCourseStatus = status
            updateHeroCardAndSignButtonState()
        }
    }

    private fun refreshActiveRollcallsSilently() {
        val ctx = context ?: return
        val requestAccount = AuthPreferences.currentStudentId(ctx)
        lastRollcallCheckAtMs = System.currentTimeMillis()
        silentRollcallJob?.cancel()
        silentRollcallJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val res = tronClassClient.fetchOngoingRollcalls(requestAccount)
                if (AuthPreferences.currentStudentId(ctx) != requestAccount) return@launch
                if (res.isSuccess) {
                    val ongoing = res.getOrDefault(emptyList())
                    reconcileOngoingRollcallsWithLocalStore(ctx, requestAccount, ongoing)
                    if (ongoing != tronClassActiveRollcalls) {
                        tronClassActiveRollcalls = ongoing
                        val nonTc = allUnifiedActiveRollcalls.filter { it.platform != LearningPlatform.TRONCLASS }
                        val newTc = ongoing.map { tc ->
                            UnifiedActiveRollcall(
                                unifiedId = "tc_${tc.getEffectiveId()}",
                                platform = LearningPlatform.TRONCLASS,
                                courseName = tc.courseName ?: "课堂教学",
                                typeDisplayName = tc.getTypeDisplayName(),
                                effectiveId = tc.getEffectiveId(),
                                rawTronClassRollcall = tc
                            )
                        }
                        allUnifiedActiveRollcalls = nonTc + newTc
                        updateHeroCardAndSignButtonState()
                        renderUnifiedData()
                    } else if (ongoing.isNotEmpty()) {
                        updateHeroCardAndSignButtonState()
                        renderUnifiedData()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Silent rollcall check failed: ${e.message}")
            }
        }
    }

    private fun reconcileOngoingRollcallsWithLocalStore(
        ctx: Context,
        account: String,
        ongoing: List<TronClassRollcall>
    ) {
        if (account.isBlank() || ongoing.isEmpty()) return
        val store = cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx)
        for (tc in ongoing) {
            val rid = tc.getEffectiveId()
            if (rid <= 0L) continue
            val key = "$account|$rid"
            if (tc.isConfirmedAttendance()) {
                store.record(account, rid, "confirmed")
                signedRollcallKeys.add(key)
                latestRollcallMyStatus.remove(key)
            } else if (tc.isExplicitlyAbsent()) {
                // Only invalidates polluted/stale "confirmed"; preserves pending "unknown" until server confirms/rejects.
                store.invalidateConfirmed(account, rid)
                signedRollcallKeys.remove(key)
                latestRollcallMyStatus.remove(key)
            }
        }
    }

    fun markRollcallCompleted(effectiveId: Long) {
        val act = activity ?: return
        val currentStudentId = AuthPreferences.currentStudentId(act)
        RollcallNotificationHelper.cancelRollcallNotification(act, effectiveId)
        act.runOnUiThread {
            if (currentStudentId.isNotBlank() && effectiveId > 0L) {
                signedRollcallKeys.add("$currentStudentId|$effectiveId")
                latestRollcallMyStatus.remove("$currentStudentId|$effectiveId")
            }
            updateHeroCardAndSignButtonState()
            loadTronClassData(forceRefresh = true, silent = true)
        }
    }

    fun checkAndRefreshHeaderSpacing() {
        binding.llTronClassHeaderContainer.post {
            val b = _binding ?: return@post
            val h = b.llTronClassHeaderContainer.height
            if (h > 0) updateHeaderSpacing(h)
        }
    }

    private fun setupWindowInsets() {
        val density = resources.displayMetrics.density
        val mainAct = activity as? MainActivity
        val statusTopPad = mainAct?.getStatusTopPad() ?: (32 * density).toInt()

        binding.llTronClassHeaderContainer.setPadding(
            binding.llTronClassHeaderContainer.paddingLeft,
            statusTopPad,
            binding.llTronClassHeaderContainer.paddingRight,
            binding.llTronClassHeaderContainer.paddingBottom
        )

        // 动态监听 Header 布局尺寸变化，延迟到当前 layout 完成后同步避让高度
        binding.llTronClassHeaderContainer.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val h = bottom - top
            val oldH = oldBottom - oldTop
            if (h > 0 && h != oldH && h != lastHeaderHeightPx) {
                v.post {
                    if (_binding != null && h != lastHeaderHeightPx) {
                        updateHeaderSpacing(h)
                    }
                }
            }
        }

        binding.llTronClassHeaderContainer.post {
            val b = _binding ?: return@post
            val h = b.llTronClassHeaderContainer.height
            if (h > 0) updateHeaderSpacing(h)
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val b = _binding ?: return@setOnApplyWindowInsetsListener insets
            val bottomInset = mainAct?.getBottomInset() ?: 0
            val isBottomBar = mainAct?.isBottomBarModeActive() ?: false
            val navPad = if (isBottomBar) MainActivity.bottomBarHeightPx else bottomInset
            val bottomPad = navPad + (12 * density).toInt()

            b.rvTronClassTodos.setPadding(
                b.rvTronClassTodos.paddingLeft,
                b.rvTronClassTodos.paddingTop,
                b.rvTronClassTodos.paddingRight,
                bottomPad
            )
            b.rvTronClassBulletins.setPadding(
                b.rvTronClassBulletins.paddingLeft,
                b.rvTronClassBulletins.paddingTop,
                b.rvTronClassBulletins.paddingRight,
                bottomPad
            )
            b.rvTronClassCourses.setPadding(
                b.rvTronClassCourses.paddingLeft,
                b.rvTronClassCourses.paddingTop,
                b.rvTronClassCourses.paddingRight,
                bottomPad
            )
            insets
        }
    }

    private fun updateHeaderSpacing(headerHeight: Int) {
        if (headerHeight <= 0 || headerHeight == lastHeaderHeightPx || _binding == null) return
        lastHeaderHeightPx = headerHeight
        val b = _binding ?: return
        val params = b.viewTronClassHeaderSpacing.layoutParams
        if (params.height != headerHeight) {
            params.height = headerHeight
            b.viewTronClassHeaderSpacing.layoutParams = params
            b.viewTronClassHeaderSpacing.requestLayout()
        }
        if (b.collapsingToolbarTronClass.minimumHeight != headerHeight) {
            b.collapsingToolbarTronClass.minimumHeight = headerHeight
        }
        val density = resources.displayMetrics.density
        b.swipeRefreshTronClass.setProgressViewOffset(
            false,
            headerHeight,
            headerHeight + (56 * density).toInt()
        )
    }

    private fun setupBlurView() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.blurViewTronClass.post {
                val b = _binding ?: return@post
                val act = activity ?: return@post
                val decorView = act.window.decorView
                val rootView = decorView.findViewById<ViewGroup>(android.R.id.content) ?: (decorView as ViewGroup)
                val windowBackground = decorView.background
                try {
                    b.blurViewTronClass.setupWith(rootView, RenderEffectBlur())
                        .setFrameClearDrawable(windowBackground)
                        .setBlurRadius(20f)
                        .setBlurAutoUpdate(isHeaderBlurActive)
                } catch (_: Exception) {}
            }
        }
    }

    fun setHeaderBlurAutoUpdate(enabled: Boolean) {
        isHeaderBlurActive = enabled
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && _binding != null) {
            try {
                binding.blurViewTronClass.setBlurAutoUpdate(enabled)
            } catch (_: Exception) {}
        }
    }

    /**
     * 更新汉堡包侧边栏按钮可见性
     */
    fun updateDrawerButtonVisibility(visible: Boolean) {
        _binding?.btnOpenDrawerTronClass?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /**
     * 根据当前导航模式与布局同步侧栏按钮显示状态
     */
    fun syncDrawerButtonVisibility() {
        applyAdaptiveLayout()
    }

    internal fun applyAdaptiveLayout() {
        val b = _binding ?: return
        val mainAct = activity as? MainActivity
        val isBottomBar = mainAct?.isBottomBarModeActive() ?: false
        val isGuest = mainAct?.isGuestModeActive() ?: false
        val isTabletLandscape = mainAct?.isTabletLandscapeModeActive() ?: (
                resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                        && resources.configuration.screenWidthDp >= 600
        )

        b.btnOpenDrawerTronClass.visibility = if (isBottomBar || isGuest || isTabletLandscape) View.GONE else View.VISIBLE

        val allAttached = b.rvTronClassTodos.layoutManager != null &&
            b.rvTronClassBulletins.layoutManager != null &&
            b.rvTronClassCourses.layoutManager != null
        if (!TronClassHomePerfHelper.shouldRebuildLayoutManagers(appliedTabletLandscapeLayout, isTabletLandscape, allAttached)) {
            return
        }
        appliedTabletLandscapeLayout = isTabletLandscape

        if (isTabletLandscape) {
            b.rvTronClassTodos.layoutManager = GridLayoutManager(requireContext(), 2)
            b.rvTronClassBulletins.layoutManager = GridLayoutManager(requireContext(), 2)
            b.rvTronClassCourses.layoutManager = GridLayoutManager(requireContext(), 2)
        } else {
            b.rvTronClassTodos.layoutManager = LinearLayoutManager(requireContext())
            b.rvTronClassBulletins.layoutManager = LinearLayoutManager(requireContext())
            b.rvTronClassCourses.layoutManager = LinearLayoutManager(requireContext())
        }
    }

    private fun setupAdapters() {
        tronClassTodoAdapter = TronClassTodoAdapter { todo ->
            openHomework(todo.id, todo.courseId, todo.getCleanTitle(), todo.getCleanCourseName())
        }.apply {
            onChaoXingClickListener = { cxTodo ->
                openChaoXingTodo(cxTodo)
            }
        }
        binding.rvTronClassTodos.setHasFixedSize(true)
        binding.rvTronClassTodos.adapter = tronClassTodoAdapter

        tronClassBulletinAdapter = TronClassBulletinAdapter { bulletin ->
            TronClassBulletinDialogHelper.showBulletinDetailDialog(
                context = requireContext(),
                lifecycleOwner = viewLifecycleOwner,
                client = tronClassClient,
                bulletin = bulletin,
                courseId = bulletin.courseId,
                courseName = bulletin.courseName ?: ""
            )
        }.apply {
            onChaoXingClickListener = { cxBulletin ->
                showChaoXingNoticeDialog(cxBulletin)
            }
        }
        binding.rvTronClassBulletins.setHasFixedSize(true)
        binding.rvTronClassBulletins.adapter = tronClassBulletinAdapter

        tronClassCourseAdapter = TronClassCourseAdapter { course ->
            openCourseDetail(course)
        }.apply {
            onUnifiedClickListener = { course ->
                openCourseDetail(course)
            }
            onCourseLongClickListener = { course ->
                handleCourseLongClick(course)
                true
            }
        }
        binding.rvTronClassCourses.setHasFixedSize(true)
        binding.rvTronClassCourses.adapter = tronClassCourseAdapter

        setupTabLayout()
        setupPlatformFilterPills()
    }

    private fun setupTabLayout() {
        binding.tabLayoutTronClass.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                when (tab?.position) {
                    0 -> {
                        binding.layoutTabTodos.visibility = View.VISIBLE
                        binding.layoutTabBulletins.visibility = View.GONE
                        binding.layoutTabCourses.visibility = View.GONE
                    }
                    1 -> {
                        binding.layoutTabTodos.visibility = View.GONE
                        binding.layoutTabBulletins.visibility = View.VISIBLE
                        binding.layoutTabCourses.visibility = View.GONE
                    }
                    2 -> {
                        binding.layoutTabTodos.visibility = View.GONE
                        binding.layoutTabBulletins.visibility = View.GONE
                        binding.layoutTabCourses.visibility = View.VISIBLE
                    }
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun setupCourseSearch() {
        binding.etTronClassCourseSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                tronClassCourseSearchQuery = s?.toString()?.trim() ?: ""
                binding.btnTronClassCourseSearchClear.visibility =
                    if (tronClassCourseSearchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                renderUnifiedData()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnTronClassCourseSearchClear.setOnClickListener {
            binding.etTronClassCourseSearch.setText("")
        }
    }

    private fun setupPlatformFilterPills() {
        binding.btnFilterAll.setOnClickListener {
            selectPlatformFilter(null)
        }
        binding.btnFilterTronClass.setOnClickListener {
            selectPlatformFilter(LearningPlatform.TRONCLASS)
        }
        binding.btnFilterChaoXing.setOnClickListener {
            if (!isDualPlatformMode) {
                requestEnableDualPlatformMode()
                return@setOnClickListener
            }
            if (!chaoXingClient.isLoggedIn()) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("超星学习通未连接")
                    .setMessage("您尚未绑定超星学习通账号。\n绑定后可实时汇聚超星在修课程、作业测验与课堂签到！\n\n是否立即前往登录绑定？")
                    .setPositiveButton("立即前往绑定") { _, _ ->
                        promptChaoXingLogin()
                    }
                    .setNegativeButton("稍后再说", null)
                    .show()
                return@setOnClickListener
            }
            selectPlatformFilter(LearningPlatform.CHAOXING)
        }
        updatePlatformFilterPillStyles()
    }

    private fun selectPlatformFilter(platform: LearningPlatform?) {
        currentPlatformFilter = platform
        updatePlatformFilterPillStyles()
        renderUnifiedData()
    }

    private fun updatePlatformFilterPillStyles() {
        val b = _binding ?: return
        val activeColor = ContextCompat.getColor(requireContext(), R.color.primary)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        b.btnFilterAll.setTextColor(if (currentPlatformFilter == null) activeColor else inactiveColor)
        b.btnFilterAll.paint.isFakeBoldText = (currentPlatformFilter == null)

        b.btnFilterTronClass.setTextColor(if (currentPlatformFilter == LearningPlatform.TRONCLASS) activeColor else inactiveColor)
        b.btnFilterTronClass.paint.isFakeBoldText = (currentPlatformFilter == LearningPlatform.TRONCLASS)

        b.btnFilterChaoXing.setTextColor(if (currentPlatformFilter == LearningPlatform.CHAOXING) activeColor else inactiveColor)
        b.btnFilterChaoXing.paint.isFakeBoldText = (currentPlatformFilter == LearningPlatform.CHAOXING)
    }

    internal fun renderUnifiedData() {
        val b = _binding ?: return
        val isDual = isDualPlatformMode && isChaoXingLoggedInCached
        val filter = if (isDualPlatformMode) currentPlatformFilter else LearningPlatform.TRONCLASS
        val selectedSem = currentSelectedSemester
        val query = tronClassCourseSearchQuery.trim().lowercase()

        // 1. 待办作业过滤 (过滤已逾期/已截止/已提交)
        val activeAllTodos = allUnifiedTodos.filterNot { it.isOverdue() || it.isLocked || it.isSubmitted }
        val filteredTodos = when (filter) {
            null -> activeAllTodos
            LearningPlatform.TRONCLASS -> activeAllTodos.filter { it.platform.isTronClass }
            LearningPlatform.CHAOXING -> activeAllTodos.filter { it.platform.isChaoXing }
            LearningPlatform.DUAL -> activeAllTodos.filter { it.platform == LearningPlatform.DUAL }
        }
        tronClassTodoAdapter.updateUnifiedData(filteredTodos, multiPlatform = isDual)
        b.tvTronClassTodoBadge.text = "${filteredTodos.size} 项待办"
        updateTodoTabBadge(filteredTodos.size)
        b.tvTronClassEmptyTodos.visibility = if (filteredTodos.isEmpty()) View.VISIBLE else View.GONE
        b.tvTronClassEmptyTodos.text = if (filter == LearningPlatform.CHAOXING && !isChaoXingLoggedInCached) {
            "未绑定超星学习通账号\n点击上方提示绑定后可同步作业"
        } else {
            "暂无待办作业与测验"
        }

        // 2. 公告过滤
        val filteredBulletins = when (filter) {
            null -> allUnifiedBulletins
            LearningPlatform.TRONCLASS -> allUnifiedBulletins.filter { it.platform.isTronClass }
            LearningPlatform.CHAOXING -> allUnifiedBulletins.filter { it.platform.isChaoXing }
            LearningPlatform.DUAL -> allUnifiedBulletins.filter { it.platform == LearningPlatform.DUAL }
        }
        tronClassBulletinAdapter.updateUnifiedData(filteredBulletins, multiPlatform = isDual)
        b.tvTronClassBulletinBadge.text = "${filteredBulletins.size} 条"
        updateBulletinTabBadge(filteredBulletins.size)
        b.tvTronClassEmptyBulletins.visibility = if (filteredBulletins.isEmpty()) View.VISIBLE else View.GONE

        // 3. 课程过滤
        // (a) 平台初筛
        var courses = when (filter) {
            null -> allUnifiedCourses
            LearningPlatform.TRONCLASS -> allUnifiedCourses.filter { it.platform.isTronClass }
            LearningPlatform.CHAOXING -> allUnifiedCourses.filter { it.platform.isChaoXing }
            LearningPlatform.DUAL -> allUnifiedCourses.filter { it.platform == LearningPlatform.DUAL }
        }

        // (b) 学期筛选 (纯畅课未指定学期的课程如先修课归入【其他课程】，不混入当前在读学期)
        val latestSemester = allUnifiedCourses.mapNotNull { it.semesterCode }
            .distinct().sortedDescending().firstOrNull() ?: ""

        if (filter != LearningPlatform.CHAOXING) {
            courses = when (selectedSem) {
                null, "", "ALL" -> courses
                "OTHER" -> courses.filter { it.semesterCode == null }
                else -> courses.filter { c ->
                    c.semesterCode == selectedSem
                }
            }
        }

        // (c) 搜索关键字筛选
        if (query.isNotBlank()) {
            courses = courses.filter { c ->
                c.cleanName.lowercase().contains(query) ||
                        c.name.lowercase().contains(query) ||
                        c.teacherName.lowercase().contains(query) ||
                        (c.courseCode?.lowercase()?.contains(query) == true)
            }
        }

        val enrichedCourses = enrichCoursesWithStatus(courses, activeAllTodos)
        val activeRollcallCourseIds = resolveActiveRollcallCourseIds(enrichedCourses)
        tronClassCourseAdapter.updateUnifiedData(
            enrichedCourses,
            multiPlatform = isDual,
            activeRollcallCourseIds = activeRollcallCourseIds
        )
        b.tvTronClassCourseBadge.text = "${courses.size} 门"
        updateCourseTabBadge(courses.size)
        b.tvTronClassEmptyCourses.visibility = if (courses.isEmpty()) View.VISIBLE else View.GONE

        // 动态更新课程区域标题
        if (query.isNotBlank()) {
            b.tvTronClassCourseSectionTitle.text = "搜索结果 (\"$tronClassCourseSearchQuery\")"
        } else if (filter == LearningPlatform.CHAOXING) {
            b.tvTronClassCourseSectionTitle.text = "超星学习通在修课程"
        } else if (selectedSem == latestSemester) {
            b.tvTronClassCourseSectionTitle.text = "本学期在读课程"
        } else if (selectedSem == "ALL") {
            b.tvTronClassCourseSectionTitle.text = "全部学期课程"
        } else if (selectedSem == "OTHER") {
            b.tvTronClassCourseSectionTitle.text = "其他/拓展课程"
        } else {
            b.tvTronClassCourseSectionTitle.text = "在读课程 ($selectedSem)"
        }
    }

    private fun normalizeCourseMatchKey(raw: String): String {
        return raw.replace(Regex("\\([^)]*\\)|（[^）]*）"), "")
            .replace(Regex("[\\s·•\\-_]"), "")
            .lowercase()
            .trim()
    }

    private fun enrichCoursesWithStatus(
        courses: List<UnifiedCourse>,
        activeTodos: List<UnifiedTodo>
    ): List<UnifiedCourse> {
        if (courses.isEmpty()) return courses
        return courses.map { course ->
            val courseKey = normalizeCourseMatchKey(course.cleanName)
            val tcId = course.rawTronClassCourse?.id?.toString()
            val cxId = course.rawChaoXingCourse?.courseId
            val todoCount = activeTodos.count { todo ->
                val todoCid = todo.originalCourseId.trim()
                val hasValidId = todoCid.isNotEmpty() && todoCid != "0"
                val idMatch = hasValidId && (
                    (todo.platform.isTronClass && tcId != null && tcId == todoCid) ||
                        (todo.platform.isChaoXing && cxId != null && cxId == todoCid)
                    )
                if (idMatch) {
                    true
                } else if (!hasValidId && courseKey.isNotEmpty()) {
                    val todoKey = normalizeCourseMatchKey(todo.cleanCourseName)
                    todoKey.isNotEmpty() && (todoKey == courseKey || todoKey.contains(courseKey) || courseKey.contains(todoKey))
                } else {
                    false
                }
            }
            if (course.uncompletedTodoCount == todoCount) course else course.copy(uncompletedTodoCount = todoCount)
        }
    }

    private fun resolveActiveRollcallCourseIds(courses: List<UnifiedCourse>): Set<String> {
        val ctx = context ?: return emptySet()
        if (courses.isEmpty() || allUnifiedActiveRollcalls.isEmpty()) return emptySet()
        val currentStudentId = AuthPreferences.currentStudentId(ctx)
        val unsignedRollcalls = allUnifiedActiveRollcalls.filter { active ->
            val localConfirmedState = if (currentStudentId.isNotBlank()) {
                val platformKey = if (active.platform.isChaoXing) "chaoxing" else "tronclass"
                cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx, platformKey)
                    .state(currentStudentId, active.effectiveId)
            } else null
            val statsMyStatus = if (currentStudentId.isNotBlank()) {
                latestRollcallMyStatus["$currentStudentId|${active.effectiveId}"]
            } else null
            val cardState = resolveHeroCardState(
                active = active,
                currentStudentId = currentStudentId,
                localConfirmedState = localConfirmedState,
                inMemorySignedKeys = signedRollcallKeys,
                latestStatsMyStatus = statsMyStatus
            )
            cardState != RollcallHeroCardState.NO_ROLLCALL && cardState != RollcallHeroCardState.ACTIVE_SIGNED
        }
        if (unsignedRollcalls.isEmpty()) return emptySet()
        return courses.mapNotNull { course ->
            val tcId = course.rawTronClassCourse?.id
            val cxId = course.rawChaoXingCourse?.courseId
            val courseKey = normalizeCourseMatchKey(course.cleanName)
            val matched = unsignedRollcalls.any { active ->
                val rcTcCourseId = active.rawTronClassRollcall?.courseId
                val rcCxCourseId = active.rawChaoXingSign?.first?.courseId
                when {
                    active.platform.isTronClass && tcId != null && rcTcCourseId != null && rcTcCourseId > 0L && tcId == rcTcCourseId -> true
                    active.platform.isChaoXing && !cxId.isNullOrBlank() && !rcCxCourseId.isNullOrBlank() && cxId == rcCxCourseId -> true
                    courseKey.isNotEmpty() -> {
                        val rcKey = normalizeCourseMatchKey(active.courseName)
                        rcKey.isNotEmpty() && (rcKey == courseKey || rcKey.contains(courseKey) || courseKey.contains(rcKey))
                    }
                    else -> false
                }
            }
            if (matched) course.unifiedId else null
        }.toSet()
    }

    private fun openChaoXingTodo(todo: UnifiedTodo) {
        val cxWork = ChaoXingWork(
            workId = todo.originalTodoId,
            title = todo.cleanTitle,
            courseName = todo.cleanCourseName,
            statusText = "未完成",
            deadline = todo.getFormattedDeadline(),
            taskUrl = todo.detailUrl.orEmpty()
        )
        val matchedCourse = cachedChaoXingCourses.firstOrNull {
            it.courseId == todo.originalCourseId &&
                (todo.originalClassId.isNullOrBlank() || it.classId == todo.originalClassId)
        } ?: cachedChaoXingCourses.firstOrNull {
            it.courseId == todo.originalCourseId
        } ?: todo.originalCourseId.takeIf { it.isNotBlank() && it != "0" }?.let { cid ->
            ChaoXingCourse(
                courseId = cid,
                classId = todo.originalClassId.orEmpty(),
                courseName = todo.cleanCourseName
            )
        }
        openChaoXingHomework(cxWork, matchedCourse)
    }

    private fun showChaoXingCourseDialog(course: UnifiedCourse) {
        openCourseDetail(course)
    }

    private val rollcallCoordinator by lazy { TronClassRollcallUiCoordinator(this) }
    private val courseMgmtDialogs by lazy { TronClassCourseManagementDialogs(this) }

    private fun checkChaoXingCourseSignSingle(course: UnifiedCourse) = rollcallCoordinator.checkChaoXingCourseSignSingle(course)
    fun openChaoXingSignFromAlert(
        courseId: String,
        classId: String,
        activeId: Long,
        courseName: String?,
        signTypeName: String?,
        otherId: Int = -1
    ) = rollcallCoordinator.openChaoXingSignFromAlert(courseId, classId, activeId, courseName, signTypeName, otherId)
    private fun performChaoXingSign(course: ChaoXingCourse, activeItem: ChaoXingActiveItem) = rollcallCoordinator.performChaoXingSign(course, activeItem)
    private fun showChaoXingNoticeDialog(bulletin: UnifiedBulletin) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(bulletin.title)
            .setMessage("【超星通知 · ${bulletin.courseName}】\n发布时间：${bulletin.publishTimeText}\n\n${bulletin.cleanContent}")
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun requestEnableDualPlatformMode() {
        val ctx = context ?: return
        val tcPrefs = TronClassPreferences.getInstance(ctx)
        if (!tcPrefs.isDualPlatformRiskAcknowledged()) {
            showDualPlatformRiskWarningDialog {
                proceedEnableDualPlatformMode()
            }
        } else {
            proceedEnableDualPlatformMode()
        }
    }

    private fun showDualPlatformRiskWarningDialog(onConfirmed: () -> Unit) {
        val ctx = context ?: return
        val density = resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padTop = (12 * density).toInt()
        val padBottom = (4 * density).toInt()

        val headingColor = ContextCompat.getColor(ctx, R.color.text_primary)
        val bodyColor = ContextCompat.getColor(ctx, R.color.text_secondary)
        val message = android.text.SpannableStringBuilder().apply {
            fun appendSection(heading: String, body: String, addGap: Boolean) {
                val hStart = length
                append(heading)
                setSpan(
                    android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    hStart,
                    length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    android.text.style.ForegroundColorSpan(headingColor),
                    hStart,
                    length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                append("\n")
                append(body)
                if (addGap) append("\n\n")
            }
            appendSection(
                "【功能说明】",
                "开启后，课程门户将聚合展示一网畅学与超星学习通的在修课程、待办作业与通知，并支持手动触发学习通课堂签到。",
                addGap = true
            )
            appendSection(
                "【风险提示】",
                "只读课程资料、查看作业内容等风险较低，建议测验在官方客户端完成。",
                addGap = true
            )
            appendSection(
                "【安全建议】",
                "如您仅需使用一网畅学，可保持默认的「纯畅课模式」，该模式下不会向学习通发起任何网络请求。",
                addGap = false
            )
        }

        val tvMessage = android.widget.TextView(ctx).apply {
            text = message
            textSize = 14f
            setTextColor(bodyColor)
            setLineSpacing(0f, 1.3f)
        }

        val contentLayout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padTop, padH, padBottom)
            addView(tvMessage)
        }

        val scrollView = android.widget.ScrollView(ctx).apply {
            isFillViewport = true
            addView(
                contentLayout,
                android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle("开启双平台融合模式 · 风险告知")
            .setView(scrollView)
            .setPositiveButton("确认开启") { _, _ ->
                TronClassPreferences.getInstance(ctx).setDualPlatformRiskAcknowledged(true)
                onConfirmed()
            }
            .setNegativeButton("保持纯畅课模式", null)
            .show()
    }

    private fun proceedEnableDualPlatformMode() {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val logged = withContext(Dispatchers.IO) { chaoXingClient.isLoggedIn() }
            if (_binding == null || !isAdded) return@launch
            isChaoXingLoggedInCached = logged
            if (!logged) {
                MaterialAlertDialogBuilder(ctx)
                    .setTitle("开启双平台融合模式")
                    .setMessage("当前尚未绑定超星学习通账号。\n绑定后可汇聚超星在修课程、待办作业与手动课堂签到。\n\n是否立即授权登录？")
                    .setPositiveButton("立即登录") { _, _ ->
                        pendingEnableDualPlatformAfterLogin = true
                        promptChaoXingLogin()
                    }
                    .setNegativeButton("稍后处理", null)
                    .show()
                return@launch
            }
            applyDualPlatformMode(enabled = true, triggerRefresh = true)
        }
    }

    private fun applyDualPlatformMode(enabled: Boolean, triggerRefresh: Boolean) {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        isDualPlatformMode = enabled
        TronClassPreferences.getInstance(appCtx).setDualPlatformModeEnabled(enabled)
        currentPlatformFilter = if (enabled) null else LearningPlatform.TRONCLASS
        if (!enabled) {
            allUnifiedActiveRollcalls = allUnifiedActiveRollcalls.filter { !it.platform.isChaoXing }
            updateHeroCardAndSignButtonState()
        }
        updatePlatformModeButtonState()
        updateTronClassUserHeader(fastOnly = true)
        loadLocalCacheImmediately(force = true)
        (activity?.lifecycleScope ?: viewLifecycleOwner.lifecycleScope).launch(Dispatchers.IO) {
            try {
                cn.edu.usst.jwgl.widget.WidgetUpdateHelper.updateAllWidgets(appCtx)
            } catch (_: Exception) {}
        }
        if (enabled && triggerRefresh) {
            loadTronClassData(forceRefresh = true, silent = false)
        }
        val modeName = if (enabled) "双平台融合模式" else "纯畅课模式"
        Toast.makeText(ctx, "已切换为$modeName", Toast.LENGTH_SHORT).show()
    }

    private fun updatePlatformModeButtonState() {
        val b = _binding ?: return
        val ctx = context ?: return
        val activeColor = ContextCompat.getColor(ctx, R.color.primary)
        val inactiveColor = ContextCompat.getColor(ctx, R.color.text_secondary)
        if (isDualPlatformMode) {
            b.btnTogglePlatformMode.iconTint = android.content.res.ColorStateList.valueOf(activeColor)
            b.btnTogglePlatformMode.contentDescription = "当前：双平台融合模式（点击切换纯畅课）"
            androidx.appcompat.widget.TooltipCompat.setTooltipText(b.btnTogglePlatformMode, "当前：双平台融合模式（点击切换纯畅课）")
        } else {
            b.btnTogglePlatformMode.iconTint = android.content.res.ColorStateList.valueOf(inactiveColor)
            b.btnTogglePlatformMode.contentDescription = "当前：纯畅课模式（点击开启双平台融合）"
            androidx.appcompat.widget.TooltipCompat.setTooltipText(b.btnTogglePlatformMode, "当前：纯畅课模式（点击开启双平台融合）")
        }
    }

    private fun setupButtons() {
        binding.btnTogglePlatformMode.setOnClickListener {
            if (!isDualPlatformMode) {
                requestEnableDualPlatformMode()
            } else {
                applyDualPlatformMode(enabled = false, triggerRefresh = false)
            }
        }

        binding.btnOpenDrawerTronClass.setOnClickListener {
            (activity as? MainActivity)?.openNavDrawer()
        }

        binding.btnRefreshTronClass.setOnClickListener {
            loadTronClassData(forceRefresh = true)
        }

        binding.btnTronClassDownloads.setOnClickListener {
            openDownloads()
        }

        binding.btnTronClassCacheManager.setOnClickListener {
            val sheet = TronClassCacheBottomSheet.newInstance()
            sheet.setOnCacheClearedListener {
                loadTronClassData(forceRefresh = true)
            }
            sheet.show(parentFragmentManager, TronClassCacheBottomSheet.TAG)
        }

        binding.btnTronClassQuickScan.setOnClickListener {
            triggerSmartRollcall()
        }

        binding.btnTronClassSmartSign.setOnClickListener {
            triggerSmartRollcall()
        }

        binding.cardTronClassHero.setOnClickListener {
            val active = allUnifiedActiveRollcalls.firstOrNull()
            val ctx = context
            val isLoggedIn = isTronClassLoggedInCached == true || cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive
            if (!isLoggedIn || isAutoAuthenticatingTronClass) return@setOnClickListener
            if (active != null && ctx != null) {
                triggerSmartRollcall()
            } else {
                when (val status = currentHeroCourseStatus) {
                    is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.Ongoing -> {
                        openHeroScheduledCourse(status.course.courseName)
                    }
                    is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.UpcomingToday -> {
                        openHeroScheduledCourse(status.course.courseName)
                    }
                    is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.ExamCountdown -> {
                        (activity as? cn.edu.usst.jwgl.ui.MainActivity)
                            ?.switchTab(cn.edu.usst.jwgl.ui.MainActivity.MainTab.EXAM_QUERY)
                    }
                    else -> Unit
                }
            }
        }

        binding.btnTronClassLoginPrompt.setOnClickListener {
            promptTronClassLogin()
        }

        binding.swipeRefreshTronClass.isEnabled = true
        binding.appBarTronClass.isLiftOnScroll = false
        binding.appBarTronClass.background = null
        binding.appBarTronClass.stateListAnimator = null
        binding.appBarTronClass.addOnOffsetChangedListener { _, verticalOffset ->
            binding.swipeRefreshTronClass.isEnabled = (verticalOffset == 0 || binding.swipeRefreshTronClass.isRefreshing)
        }
        binding.swipeRefreshTronClass.setColorSchemeResources(
            R.color.primary,
            R.color.primary_container
        )
        binding.swipeRefreshTronClass.setProgressBackgroundColorSchemeResource(R.color.surface)
        binding.swipeRefreshTronClass.setOnRefreshListener {
            loadTronClassData(forceRefresh = true)
        }

        updateTronClassUserHeader(fastOnly = true)
        updateHeroCardAndSignButtonState()
    }

    private var secondaryHideToken = 0

    private fun setupBackStackListener() {
        childFragmentManager.addOnBackStackChangedListener {
            val count = childFragmentManager.backStackEntryCount
            val container = _binding?.flTronClassSecondaryContainer
            if (count > 0) {
                secondaryHideToken++
                container?.let {
                    it.visibility = View.VISIBLE
                    it.isClickable = true
                    it.isFocusable = true
                }
            } else {
                val token = ++secondaryHideToken
                container?.let {
                    it.isClickable = false
                    it.isFocusable = false
                    if (it.visibility == View.VISIBLE && MotionHelper.areAnimationsEnabled(it.context)) {
                        // 等待最后一个二级 Fragment 的 slide_out_right 退出动画完成再隐藏宿主容器
                        it.postDelayed({
                            if (secondaryHideToken == token && isAdded && childFragmentManager.backStackEntryCount == 0) {
                                _binding?.flTronClassSecondaryContainer?.visibility = View.GONE
                            }
                        }, 240L)
                    } else {
                        it.visibility = View.GONE
                    }
                }
                refreshDualPlatformTodosFromCacheAsync()
            }
        }
    }

    private data class LocalCacheResult(
        val todos: List<UnifiedTodo>,
        val bulletins: List<UnifiedBulletin>,
        val courses: List<UnifiedCourse>,
        val tcCourses: List<TronClassCourse>,
        val cxCourses: List<ChaoXingCourse>,
        val tcLoggedIn: Boolean = false,
        val cxLoggedIn: Boolean = false,
        val accountReset: Boolean = false
    )

    private data class UnifiedHomeSnapshot(
        val todos: List<UnifiedTodo>,
        val bulletins: List<UnifiedBulletin>,
        val courses: List<UnifiedCourse>,
        val cxCourses: List<ChaoXingCourse>
    )

    private fun refreshDualPlatformTodosFromCacheAsync() {
        if (!isDualPlatformMode) return
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val requestAccount = AuthPreferences.currentStudentId(appCtx)
        dualTodosRefreshJob?.cancel()
        dualTodosRefreshJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val cxPrefs = ChaoXingPreferences.getInstance(appCtx)
                val cxLogged = cxPrefs.isLoggedIn(requestAccount)
                val cxCourses = cachedChaoXingCourses.ifEmpty { cxPrefs.getCachedCourses(requestAccount) }
                val cachedCxTodos = ChaoXingClient.enrichTodoCourseNames(cxPrefs.getCachedTodos(requestAccount), cxCourses)
                    .filterNot { it.isOverdue() || it.isLocked || it.isSubmitted }
                if (cachedCxTodos.isEmpty()) {
                    return@withContext cxLogged to null
                }
                val rawTcTodos = TronClassDataCacheManager.getInstance(appCtx)
                    .getCachedTodos(requestAccount)
                    .filterNot { it.isOverdue() || it.isLocked }
                val merged = mutableListOf<UnifiedTodo>()
                merged.addAll(rawTcTodos.map { UnifiedTodo.fromTronClass(it) })
                merged.addAll(cachedCxTodos)
                val deduped = UnifiedTodo.deduplicateTodos(merged).toMutableList()
                deduped.sortBy { it.deadlineMillis ?: Long.MAX_VALUE }
                cxLogged to (deduped as List<UnifiedTodo>)
            }
            if (_binding == null || AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
            isChaoXingLoggedInCached = result.first
            result.second?.let { mergedTodos ->
                allUnifiedTodos = mergedTodos
                renderUnifiedData()
            }
        }
    }

    private suspend fun buildLocalCacheResultIO(
        appCtx: Context,
        requestAccount: String,
        dualMode: Boolean,
        tcLoggedIn: Boolean,
        accountReset: Boolean
    ): LocalCacheResult {
        val cacheMgr = TronClassDataCacheManager.getInstance(appCtx)
        val cxPrefs = ChaoXingPreferences.getInstance(appCtx)
        val cxLogged = if (dualMode) cxPrefs.isLoggedIn(requestAccount) else false

        val cachedTcTodos = cacheMgr.getCachedTodos(requestAccount)
        val cachedTcCourses = cacheMgr.getCachedCourses(requestAccount)
        val cachedTcBulletins = cacheMgr.getCachedHomeBulletins(requestAccount)

        val cachedCxCourses = if (dualMode) cxPrefs.getCachedCourses(requestAccount) else emptyList()
        val cachedCxTodos = if (dualMode) {
            ChaoXingClient.enrichTodoCourseNames(cxPrefs.getCachedTodos(requestAccount), cachedCxCourses)
        } else {
            emptyList()
        }
        val cachedCxNotices = if (dualMode) cxPrefs.getCachedNotices(requestAccount) else emptyList()

        val rawTodos = mutableListOf<UnifiedTodo>()
        rawTodos.addAll(cachedTcTodos.filterNot { it.isOverdue() || it.isLocked }.map { UnifiedTodo.fromTronClass(it) })
        if (dualMode) {
            rawTodos.addAll(cachedCxTodos.filterNot { it.isOverdue() || it.isLocked || it.isSubmitted })
        }
        val todos = UnifiedTodo.deduplicateTodos(rawTodos).toMutableList()
        todos.sortBy { it.deadlineMillis ?: Long.MAX_VALUE }

        val bulletins = mutableListOf<UnifiedBulletin>()
        bulletins.addAll(cachedTcBulletins.map { UnifiedBulletin.fromTronClass(it) })
        if (dualMode) {
            bulletins.addAll(cachedCxNotices)
        }
        bulletins.sortByDescending { it.publishMillis }

        val tcPrefs = TronClassPreferences.getInstance(appCtx)
        val tcCustomMap = tcPrefs.getAllCustomSemesters(requestAccount)
        val manualBindings = tcPrefs.getAllManualBindings(requestAccount)
        val unboundPairs = tcPrefs.getUnboundPairs(requestAccount)
        val courses = if (dualMode && cachedCxCourses.isNotEmpty()) {
            val latestTcSem = cachedTcCourses.mapNotNull { it.extractSemesterCode() }.maxOrNull()
            val customSemMap = cxPrefs.getAllCustomSemesters(requestAccount)
            UnifiedCourse.fuseCourses(
                cachedTcCourses,
                cachedCxCourses,
                fallbackSemesterCode = latestTcSem,
                customSemesterMap = customSemMap,
                tcCustomSemesterMap = tcCustomMap,
                manualBindings = manualBindings,
                unboundPairs = unboundPairs
            )
        } else {
            cachedTcCourses.map {
                UnifiedCourse.fromTronClass(it, customSemesterCode = tcCustomMap[it.id.toString()])
            }
        }

        return LocalCacheResult(
            todos = todos,
            bulletins = bulletins,
            courses = courses,
            tcCourses = cachedTcCourses,
            cxCourses = cachedCxCourses,
            tcLoggedIn = tcLoggedIn,
            cxLoggedIn = cxLogged,
            accountReset = accountReset
        )
    }

    private fun activePortalAccountId(appCtx: Context): String =
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.DEMO_STUDENT_ID
        } else {
            AuthPreferences.currentStudentId(appCtx).trim()
        }

    private fun startInitialCacheAndSync() {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val requestAccount = activePortalAccountId(appCtx)
        initialLoadJob?.cancel()
        initialLoadJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val tcPrefs = TronClassPreferences.getInstance(appCtx)
                val tcMetaBefore = tcPrefs.warmUp(requestAccount)
                val tcUserNo = tcMetaBefore.userNo?.trim()
                var accountReset = false
                if (!cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive &&
                    requestAccount.isNotEmpty() && !tcUserNo.isNullOrEmpty() && !tcUserNo.equals(requestAccount, ignoreCase = true)
                ) {
                    Log.w(TAG, "TronClass account ($tcUserNo) does not match JWGL student ($requestAccount). Resetting session.")
                    tcPrefs.clearSession(requestAccount)
                    TronClassDataCacheManager.getInstance(appCtx).clearAccountDataCache(requestAccount)
                    accountReset = true
                }
                val tcLogged = if (accountReset) {
                    false
                } else {
                    tcMetaBefore.isLoggedIn
                }
                buildLocalCacheResultIO(
                    appCtx = appCtx,
                    requestAccount = requestAccount,
                    dualMode = isDualPlatformMode,
                    tcLoggedIn = tcLogged,
                    accountReset = accountReset
                )
            }
            if (_binding == null || activePortalAccountId(appCtx) != requestAccount) return@launch

            isTronClassLoggedInCached = result.tcLoggedIn
            isChaoXingLoggedInCached = result.cxLoggedIn
            if (result.accountReset) {
                allTronClassBulletins = emptyList()
                lastSemesterChipsSignature = null
            }

            allUnifiedTodos = result.todos
            allUnifiedBulletins = result.bulletins
            allTronClassCourses = result.tcCourses
            cachedChaoXingCourses = result.cxCourses
            allUnifiedCourses = result.courses

            updateTronClassUserHeader(fastOnly = false)
            setupSemesterChips(result.courses)
            renderUnifiedData()
            updateTodoTabBadge(result.todos.size)
            updateBulletinTabBadge(result.bulletins.size)

            if (!result.tcLoggedIn) {
                autoPerformTronClassSsoLogin()
                return@launch
            }

            val hasCache = result.courses.isNotEmpty() || result.todos.isNotEmpty()
            loadTronClassData(forceRefresh = false, silent = hasCache)
        }
    }

    private fun loadLocalCacheImmediately(force: Boolean = false) {
        // 若内存已有数据且非强制重新组装，先直接秒显，实现后续切换 0ms 瞬间显示
        if (!force && (allUnifiedCourses.isNotEmpty() || allUnifiedTodos.isNotEmpty() || allUnifiedBulletins.isNotEmpty())) {
            setupSemesterChips(allUnifiedCourses)
            renderUnifiedData()
            updateTodoTabBadge(allUnifiedTodos.size)
            updateBulletinTabBadge(allUnifiedBulletins.size)
            return
        }

        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val requestAccount = activePortalAccountId(appCtx)
        localCacheJob?.cancel()
        localCacheJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val tcLogged = TronClassPreferences.getInstance(appCtx).isLoggedIn(requestAccount)
                buildLocalCacheResultIO(
                    appCtx = appCtx,
                    requestAccount = requestAccount,
                    dualMode = isDualPlatformMode,
                    tcLoggedIn = tcLogged,
                    accountReset = false
                )
            }
            if (_binding == null || activePortalAccountId(appCtx) != requestAccount) return@launch

            isTronClassLoggedInCached = result.tcLoggedIn
            isChaoXingLoggedInCached = result.cxLoggedIn
            allUnifiedTodos = result.todos
            allUnifiedBulletins = result.bulletins
            allTronClassCourses = result.tcCourses
            cachedChaoXingCourses = result.cxCourses
            allUnifiedCourses = result.courses

            setupSemesterChips(result.courses)
            renderUnifiedData()
            updateTodoTabBadge(result.todos.size)
            updateBulletinTabBadge(result.bulletins.size)
        }
    }

    private fun autoPerformTronClassSsoLogin() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        if (isAutoAuthenticatingTronClass) return
        isAutoAuthenticatingTronClass = true
        updateHeroCardAndSignButtonState()
        promptTronClassLogin()
    }

    fun updateTronClassUserHeader(fastOnly: Boolean = false) {
        val ctx = context ?: return
        if (fastOnly) {
            val meta = TronClassPreferences.getInstance(ctx).getSessionMetaFast()
            isTronClassLoggedInCached = meta?.isLoggedIn
                ?: (DataCacheManager.getInstance(ctx).getFastProfileHint() != null)
        } else {
            isTronClassLoggedInCached = tronClassClient.isLoggedIn()
        }
        updateHeroCardAndSignButtonState()
        refreshHeroCourseStatusAsync()
    }

    fun promptTronClassLogin() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val intent = Intent(requireContext(), TronClassLoginActivity::class.java)
        tronClassLoginLauncher.launch(intent)
    }

    fun promptChaoXingLogin() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) return
        val ctx = context ?: return
        val progress = ProgressDialog(ctx).apply {
            setMessage("正在通过学校统一身份认证 (SSO) 登录学习通...")
            setCancelable(false)
            show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val ssoRes = withContext(Dispatchers.IO) {
                chaoXingClient.loginWithCasSso()
            }
            try {
                progress.dismiss()
            } catch (_: Exception) {}

            if (ssoRes.isSuccess) {
                isChaoXingLoggedInCached = true
                ChaoXingRequestGuard.clearCooldown(ctx)
                Toast.makeText(ctx, "超星学习通登录成功", Toast.LENGTH_SHORT).show()
                if (pendingEnableDualPlatformAfterLogin) {
                    pendingEnableDualPlatformAfterLogin = false
                    applyDualPlatformMode(enabled = true, triggerRefresh = true)
                } else {
                    updateTronClassUserHeader()
                    loadTronClassData(forceRefresh = true)
                }
            } else {
                Log.w(TAG, "Silent CAS SSO failed, launching ChaoXingLoginActivity fallback...", ssoRes.exceptionOrNull())
                val intent = Intent(ctx, ChaoXingLoginActivity::class.java)
                chaoXingLoginLauncher.launch(intent)
            }
        }
    }

    private fun showChaoXingAccountDialog() {
        val info = chaoXingClient.getUserInfo()
        val desc = StringBuilder()
        desc.append("当前超星学习通账号：\n")
        if (info.name.isNotBlank()) desc.append("姓名：${info.name}\n")
        if (info.studentNo.isNotBlank()) desc.append("学号/手机：${info.studentNo}\n")
        if (info.uid.isNotBlank()) desc.append("UID：${info.uid}\n")
        desc.append("\n已与一网畅学深度融合，实时聚合课程、待办作业与课堂签到。")

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("超星学习通账号")
            .setMessage(desc.toString())
            .setPositiveButton("重新登录/换号") { _, _ ->
                promptChaoXingLogin()
            }
            .setNeutralButton("解除绑定") { _, _ ->
                isChaoXingLoggedInCached = false
                ChaoXingPreferences.getInstance(requireContext()).clearSession()
                updateTronClassUserHeader()
                loadTronClassData(forceRefresh = true)
                Toast.makeText(requireContext(), "已解除超星学习通账号绑定", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private suspend fun buildUnifiedSnapshotIO(
        appCtx: Context,
        requestAccount: String,
        dualMode: Boolean,
        tcCourses: List<TronClassCourse>,
        tcBulletins: List<TronClassBulletin>,
        rawTcTodos: List<TronClassTodo>,
        cxCoursesOverride: List<ChaoXingCourse>? = null,
        cxTodosOverride: List<UnifiedTodo>? = null,
        cxNoticesOverride: List<UnifiedBulletin>? = null,
        filterActiveTcTodos: Boolean = true
    ): UnifiedHomeSnapshot {
        val tcPrefs = TronClassPreferences.getInstance(appCtx)
        val tcCustomMap = tcPrefs.getAllCustomSemesters(requestAccount)

        if (!dualMode) {
            val filteredTcTodos = if (filterActiveTcTodos) {
                rawTcTodos.filterNot { it.isOverdue() || it.isLocked }
            } else {
                rawTcTodos
            }
            val uTodos = filteredTcTodos.map { UnifiedTodo.fromTronClass(it) }
            val uBulletins = tcBulletins.map { UnifiedBulletin.fromTronClass(it) }
            val uCourses = tcCourses.map {
                UnifiedCourse.fromTronClass(it, customSemesterCode = tcCustomMap[it.id.toString()])
            }
            return UnifiedHomeSnapshot(uTodos, uBulletins, uCourses, emptyList())
        }

        val cxPrefs = ChaoXingPreferences.getInstance(appCtx)
        val cxCourses = cxCoursesOverride ?: cachedChaoXingCourses.ifEmpty { cxPrefs.getCachedCourses(requestAccount) }
        val cxTodos = cxTodosOverride ?: ChaoXingClient.enrichTodoCourseNames(
            cxPrefs.getCachedTodos(requestAccount),
            cxCourses
        )
        val cxNotices = cxNoticesOverride ?: cxPrefs.getCachedNotices(requestAccount)

        val filteredTcTodos = if (filterActiveTcTodos) {
            rawTcTodos.filterNot { it.isOverdue() || it.isLocked }
        } else {
            rawTcTodos
        }
        val rawUTodos = mutableListOf<UnifiedTodo>()
        rawUTodos.addAll(filteredTcTodos.map { UnifiedTodo.fromTronClass(it) })
        rawUTodos.addAll(cxTodos.filterNot { it.isOverdue() || it.isLocked || it.isSubmitted })
        val uTodos = UnifiedTodo.deduplicateTodos(rawUTodos).toMutableList()
        uTodos.sortBy { it.deadlineMillis ?: Long.MAX_VALUE }

        val uBulletins = mutableListOf<UnifiedBulletin>()
        uBulletins.addAll(tcBulletins.map { UnifiedBulletin.fromTronClass(it) })
        uBulletins.addAll(cxNotices)
        uBulletins.sortByDescending { it.publishMillis }

        val uCourses = if (cxCourses.isNotEmpty()) {
            val latestSemCode = tcCourses.mapNotNull { it.extractSemesterCode() }.maxOrNull()
            val customSemMap = cxPrefs.getAllCustomSemesters(requestAccount)
            val manualBindings = tcPrefs.getAllManualBindings(requestAccount)
            val unboundPairs = tcPrefs.getUnboundPairs(requestAccount)
            UnifiedCourse.fuseCourses(
                tcCourses,
                cxCourses,
                fallbackSemesterCode = latestSemCode,
                customSemesterMap = customSemMap,
                tcCustomSemesterMap = tcCustomMap,
                manualBindings = manualBindings,
                unboundPairs = unboundPairs
            )
        } else {
            tcCourses.map {
                UnifiedCourse.fromTronClass(it, customSemesterCode = tcCustomMap[it.id.toString()])
            }
        }

        return UnifiedHomeSnapshot(uTodos, uBulletins, uCourses, cxCourses)
    }

    fun loadTronClassData(forceRefresh: Boolean, silent: Boolean = false) {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val requestAccount = AuthPreferences.currentStudentId(appCtx)
        lastRollcallCheckAtMs = System.currentTimeMillis()

        if (isTronClassLoggedInCached == false) {
            allTronClassCourses = emptyList()
            allTronClassBulletins = emptyList()
            tronClassActiveRollcalls = emptyList()
            updateTronClassUserHeader(fastOnly = true)
            if (!isDualPlatformMode || !isChaoXingLoggedInCached) {
                allUnifiedCourses = emptyList()
                allUnifiedTodos = emptyList()
                allUnifiedBulletins = emptyList()
                allUnifiedActiveRollcalls = emptyList()
                cachedChaoXingCourses = emptyList()
                renderUnifiedData()
                updateTodoTabBadge(0)
                updateBulletinTabBadge(0)
                updateCourseTabBadge(0)
                binding.swipeRefreshTronClass.isRefreshing = false
                return
            }
        }

        if (!silent) {
            binding.swipeRefreshTronClass.isRefreshing = true
        }

        loadDataJob?.cancel()
        loadDataJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val (tcLogged, cxLogged) = withContext(Dispatchers.IO) {
                    val tcOk = tronClassClient.isLoggedIn()
                    val cxOk = isDualPlatformMode && chaoXingClient.isLoggedIn()
                    tcOk to cxOk
                }
                if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                isTronClassLoggedInCached = tcLogged
                isChaoXingLoggedInCached = cxLogged
                if (!tcLogged) {
                    allTronClassCourses = emptyList()
                    allTronClassBulletins = emptyList()
                    tronClassActiveRollcalls = emptyList()
                    updateTronClassUserHeader(fastOnly = false)
                    if (!isDualPlatformMode || !cxLogged) {
                        allUnifiedCourses = emptyList()
                        allUnifiedTodos = emptyList()
                        allUnifiedBulletins = emptyList()
                        allUnifiedActiveRollcalls = emptyList()
                        cachedChaoXingCourses = emptyList()
                        renderUnifiedData()
                        updateTodoTabBadge(0)
                        updateBulletinTabBadge(0)
                        updateCourseTabBadge(0)
                        return@launch
                    }
                }

                val cacheMgr = TronClassDataCacheManager.getInstance(appCtx)
                val todosDeferred = async { tronClassClient.fetchTodos() }
                val coursesDeferred = async { tronClassClient.fetchMyCourses() }
                val rollcallsDeferred = async { tronClassClient.fetchOngoingRollcalls(requestAccount) }

                val todosRes = todosDeferred.await()
                val coursesRes = coursesDeferred.await()
                val rollcallsRes = rollcallsDeferred.await()

                if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                val b = _binding ?: return@launch

                // 1. 处理待办作业（保存与 DDL 闹钟调度均移至后台线程）
                if (todosRes.isSuccess) {
                    val todos = todosRes.getOrDefault(emptyList())
                    withContext(Dispatchers.IO) {
                        cacheMgr.saveTodos(todos, requestAccount)
                    }
                    (activity?.lifecycleScope ?: viewLifecycleOwner.lifecycleScope).launch(Dispatchers.IO) {
                        try {
                            TronClassDdlScheduler.scheduleFromPreferences(appCtx)
                        } catch (_: Exception) {}
                    }
                } else {
                    val err = todosRes.exceptionOrNull()
                    Log.w(TAG, "Failed to refresh todos: ${err?.message}", err)
                }

                // 2. 处理在读课程
                if (coursesRes.isSuccess) {
                    val courses = coursesRes.getOrDefault(emptyList())
                    if (courses.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            cacheMgr.saveCourses(courses, requestAccount)
                        }
                    }
                    allTronClassCourses = courses
                } else {
                    val err = coursesRes.exceptionOrNull()
                    Log.e(TAG, "Failed to refresh courses: ${err?.message}", err)
                    if (err is AppAuthExpiredException) {
                        Toast.makeText(ctx, err.getFriendlyErrorMessage(), Toast.LENGTH_LONG).show()
                        promptTronClassLogin()
                    } else {
                        val cached = withContext(Dispatchers.IO) { cacheMgr.getCachedCourses(requestAccount) }
                        if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                        if (cached.isNotEmpty()) {
                            allTronClassCourses = cached
                            if (!silent) {
                                Toast.makeText(
                                    ctx,
                                    "网络同步失败，已载入离线课程数据 (${err?.getFriendlyErrorMessage()})",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } else {
                            b.tvTronClassEmptyCourses.visibility = View.VISIBLE
                            b.tvTronClassEmptyCourses.text = "课程获取失败: ${err?.getFriendlyErrorMessage()}\n点击右上角刷新重试"
                        }
                    }
                }

                // 3. 处理正在进行的课堂签到（合并在顶部 Hero 卡片中展示）
                if (rollcallsRes.isSuccess) {
                    tronClassActiveRollcalls = rollcallsRes.getOrDefault(emptyList())
                    reconcileOngoingRollcallsWithLocalStore(ctx, requestAccount, tronClassActiveRollcalls)
                    val nonTcRollcalls = allUnifiedActiveRollcalls.filter { it.platform != LearningPlatform.TRONCLASS }
                    val newTcRollcalls = tronClassActiveRollcalls.map { tc ->
                        UnifiedActiveRollcall(
                            unifiedId = "tc_${tc.getEffectiveId()}",
                            platform = LearningPlatform.TRONCLASS,
                            courseName = tc.courseName ?: "课堂教学",
                            typeDisplayName = tc.getTypeDisplayName(),
                            effectiveId = tc.getEffectiveId(),
                            rawTronClassRollcall = tc
                        )
                    }
                    allUnifiedActiveRollcalls = nonTcRollcalls + newTcRollcalls
                    updateHeroCardAndSignButtonState()
                    renderUnifiedData()
                } else {
                    val err = rollcallsRes.exceptionOrNull()
                    Log.w(TAG, "Failed to fetch rollcalls: ${err?.message}", err)
                }

                // 4. 并发拉取各在读课程公告（聚合、排序与落盘全部在后台完成）
                val targetCourses = if (allTronClassCourses.isNotEmpty()) {
                    val latestSemester = allTronClassCourses.mapNotNull { it.extractSemesterCode() }.distinct().sortedDescending().firstOrNull()
                    if (latestSemester != null) {
                        allTronClassCourses.filter { it.extractSemesterCode() == latestSemester }
                    } else {
                        allTronClassCourses.take(12)
                    }
                } else emptyList()

                if (targetCourses.isNotEmpty()) {
                    try {
                        val aggregated = withContext(Dispatchers.IO) {
                            val bulletinLists = targetCourses.map { c ->
                                async {
                                    val res = tronClassClient.fetchCourseBulletins(c.id)
                                    val list = res.getOrDefault(emptyList())
                                    list.forEach { item ->
                                        item.courseId = c.id
                                        item.courseName = c.getCleanName()
                                    }
                                    list
                                }
                            }.awaitAll()

                            val agg = bulletinLists.flatten()
                                .distinctBy { it.id }
                                .sortedByDescending { it.createdAt ?: "" }
                            if (agg.isNotEmpty()) {
                                cacheMgr.saveHomeBulletins(agg, requestAccount)
                            }
                            agg
                        }
                        if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                        allTronClassBulletins = aggregated
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to refresh home bulletins: ${e.message}", e)
                        val cached = withContext(Dispatchers.IO) { cacheMgr.getCachedHomeBulletins(requestAccount) }
                        if (cached.isNotEmpty()) {
                            allTronClassBulletins = cached
                        }
                    }
                } else {
                    val cached = withContext(Dispatchers.IO) { cacheMgr.getCachedHomeBulletins(requestAccount) }
                    if (cached.isNotEmpty()) {
                        allTronClassBulletins = cached
                    }
                }

                if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch

                // 🚀 平滑数据更新：纯畅课或阶段性融合全部在后台线程完成反序列化、清洗、融合与排序
                val tcCoursesSnapshot = allTronClassCourses
                val tcBulletinsSnapshot = allTronClassBulletins
                val interSnapshot = withContext(Dispatchers.IO) {
                    val rawTcTodos = if (todosRes.isSuccess) {
                        todosRes.getOrDefault(emptyList())
                    } else {
                        cacheMgr.getCachedTodos(requestAccount)
                    }
                    buildUnifiedSnapshotIO(
                        appCtx = appCtx,
                        requestAccount = requestAccount,
                        dualMode = isDualPlatformMode,
                        tcCourses = tcCoursesSnapshot,
                        tcBulletins = tcBulletinsSnapshot,
                        rawTcTodos = rawTcTodos
                    )
                }
                if (_binding == null || AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch

                allUnifiedTodos = interSnapshot.todos
                allUnifiedBulletins = interSnapshot.bulletins
                allUnifiedCourses = interSnapshot.courses

                setupSemesterChips(allUnifiedCourses)
                renderUnifiedData()
                updateTodoTabBadge(allUnifiedTodos.size)
                updateBulletinTabBadge(allUnifiedBulletins.size)

                if (!isDualPlatformMode) {
                    // 纯畅课模式：不请求任何超星接口，直接完成刷新
                    return@launch
                }

                // 5. 节流且顺序拉取超星学习通基础数据（禁止在首页刷新时自动全量扫签到或并发扫全课程作业详情）
                try {
                    val cxAccount = requestAccount
                    val cxGate = withContext(Dispatchers.IO) {
                        val cxPrefs = ChaoXingPreferences.getInstance(appCtx)
                        val cachedCoursesExist = cxPrefs.getCachedCourses(cxAccount).isNotEmpty()
                        val shouldSkip = !forceRefresh &&
                            ChaoXingRequestGuard.isHomeSyncFresh(cxAccount) &&
                            cachedCoursesExist
                        val cxLoggedNow = chaoXingClient.isLoggedIn()
                        Triple(cxLoggedNow, shouldSkip, cxPrefs)
                    }
                    if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                    val cxLoggedNow = cxGate.first
                    val shouldSkipPassiveSync = cxGate.second
                    val cxPrefs = cxGate.third
                    isChaoXingLoggedInCached = cxLoggedNow

                    if (!cxLoggedNow) {
                        // 未绑定超星账号时不在首页自动静默登录，等待用户在双平台模式中主动授权
                        return@launch
                    }

                    if (shouldSkipPassiveSync) {
                        return@launch
                    }

                    val cxEnsure = chaoXingClient.ensureSession(cxAccount, allowSilentLogin = forceRefresh)
                    if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                    if (cxEnsure.isSuccess) {
                        val cxCoursesRes = chaoXingClient.fetchCourses(cxAccount)
                        val cxTodosRes = if (!ChaoXingRequestGuard.isCircuitOpen(appCtx)) {
                            chaoXingClient.fetchTodos(cxAccount, resolveMissingDeadlines = false)
                        } else {
                            Result.failure(Exception("超星学习通处于保护冷却中"))
                        }
                        val cxNoticesRes = if (!ChaoXingRequestGuard.isCircuitOpen(appCtx)) {
                            chaoXingClient.fetchNotices(cxAccount)
                        } else {
                            Result.failure(Exception("超星学习通处于保护冷却中"))
                        }

                        if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch

                        val finalSnapshot = withContext(Dispatchers.IO) {
                            if (cxCoursesRes.isSuccess || cxTodosRes.isSuccess || cxNoticesRes.isSuccess) {
                                ChaoXingRequestGuard.markHomeSyncNow(cxAccount)
                            }

                            val rawCxCourses = cxCoursesRes.getOrNull() ?: emptyList()
                            val cxCourses = if (rawCxCourses.isNotEmpty()) rawCxCourses else {
                                cxPrefs.getCachedCourses(cxAccount).ifEmpty { cachedChaoXingCourses }
                            }

                            val rawCxTodos = cxTodosRes.getOrNull() ?: emptyList()
                            val cxTodos = if (rawCxTodos.isNotEmpty()) rawCxTodos else {
                                cxPrefs.getCachedTodos(cxAccount)
                            }

                            val rawCxNotices = cxNoticesRes.getOrNull() ?: emptyList()
                            val cxNotices = if (rawCxNotices.isNotEmpty()) rawCxNotices else {
                                cxPrefs.getCachedNotices(cxAccount)
                            }

                            val activeMergedCxTodos = ChaoXingClient.enrichTodoCourseNames(
                                UnifiedTodo.deduplicateTodos(cxTodos)
                                    .filterNot { it.isOverdue() || it.isLocked || it.isSubmitted },
                                cxCourses
                            )
                            cxPrefs.saveCachedTodos(activeMergedCxTodos, cxAccount)

                            val rawTcTodos = if (todosRes.isSuccess) todosRes.getOrDefault(emptyList()) else cacheMgr.getCachedTodos(requestAccount)
                            buildUnifiedSnapshotIO(
                                appCtx = appCtx,
                                requestAccount = requestAccount,
                                dualMode = true,
                                tcCourses = tcCoursesSnapshot,
                                tcBulletins = tcBulletinsSnapshot,
                                rawTcTodos = rawTcTodos,
                                cxCoursesOverride = cxCourses,
                                cxTodosOverride = activeMergedCxTodos,
                                cxNoticesOverride = cxNotices,
                                filterActiveTcTodos = true
                            )
                        }
                        if (_binding == null || AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch

                        if (finalSnapshot.cxCourses.isNotEmpty()) {
                            cachedChaoXingCourses = finalSnapshot.cxCourses
                        }

                        val riskErr = listOf(cxCoursesRes, cxTodosRes, cxNoticesRes)
                            .mapNotNull { it.exceptionOrNull() as? ChaoXingRiskControlException }
                            .firstOrNull()
                        if (riskErr != null && !silent) {
                            Toast.makeText(ctx, riskErr.getFriendlyErrorMessage(), Toast.LENGTH_LONG).show()
                        }

                        // 首页刷新仅保留畅课签到，超星签到由用户点击签到或进入课程时手动探测
                        val unifiedRollcalls = tronClassActiveRollcalls.map { tc ->
                            UnifiedActiveRollcall(
                                unifiedId = "tc_${tc.getEffectiveId()}",
                                platform = LearningPlatform.TRONCLASS,
                                courseName = tc.courseName ?: "课堂教学",
                                typeDisplayName = tc.getTypeDisplayName(),
                                effectiveId = tc.getEffectiveId(),
                                rawTronClassRollcall = tc
                            )
                        }
                        allUnifiedActiveRollcalls = unifiedRollcalls
                        updateHeroCardAndSignButtonState()

                        allUnifiedTodos = finalSnapshot.todos
                        allUnifiedCourses = finalSnapshot.courses
                        allUnifiedBulletins = finalSnapshot.bulletins

                        setupSemesterChips(allUnifiedCourses)
                        renderUnifiedData()
                        updateTodoTabBadge(allUnifiedTodos.size)
                        updateBulletinTabBadge(allUnifiedBulletins.size)
                        updateTronClassUserHeader()
                    } else {
                        // 超星会话校验暂时未通过（如临时网络抖动），从本地离线缓存恢复超星数据进行融合，坚决不洗白为纯畅课！
                        val fallbackSnapshot = withContext(Dispatchers.IO) {
                            val cachedCxList = cxPrefs.getCachedCourses(requestAccount).ifEmpty { cachedChaoXingCourses }
                            val rawTcTodos = if (todosRes.isSuccess) todosRes.getOrDefault(emptyList()) else cacheMgr.getCachedTodos(requestAccount)
                            buildUnifiedSnapshotIO(
                                appCtx = appCtx,
                                requestAccount = requestAccount,
                                dualMode = cachedCxList.isNotEmpty(),
                                tcCourses = tcCoursesSnapshot,
                                tcBulletins = tcBulletinsSnapshot,
                                rawTcTodos = rawTcTodos,
                                cxCoursesOverride = cachedCxList
                            )
                        }
                        if (_binding == null || AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch

                        if (fallbackSnapshot.cxCourses.isNotEmpty()) {
                            cachedChaoXingCourses = fallbackSnapshot.cxCourses
                        }
                        allUnifiedCourses = fallbackSnapshot.courses
                        allUnifiedTodos = fallbackSnapshot.todos
                        allUnifiedBulletins = fallbackSnapshot.bulletins
                        allUnifiedActiveRollcalls = tronClassActiveRollcalls.map { tc ->
                            UnifiedActiveRollcall(
                                unifiedId = "tc_${tc.getEffectiveId()}",
                                platform = LearningPlatform.TRONCLASS,
                                courseName = tc.courseName ?: "课堂教学",
                                typeDisplayName = tc.getTypeDisplayName(),
                                effectiveId = tc.getEffectiveId(),
                                rawTronClassRollcall = tc
                            )
                        }
                        updateHeroCardAndSignButtonState()
                        setupSemesterChips(allUnifiedCourses)
                        renderUnifiedData()
                        updateTodoTabBadge(allUnifiedTodos.size)
                        updateBulletinTabBadge(allUnifiedBulletins.size)
                        updateTronClassUserHeader()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "ChaoXing aggregate fetch failed: ${e.message}", e)
                    if (AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                    val errSnapshot = withContext(Dispatchers.IO) {
                        val rawTcTodos = if (todosRes.isSuccess) todosRes.getOrDefault(emptyList()) else cacheMgr.getCachedTodos(requestAccount)
                        buildUnifiedSnapshotIO(
                            appCtx = appCtx,
                            requestAccount = requestAccount,
                            dualMode = false,
                            tcCourses = tcCoursesSnapshot,
                            tcBulletins = tcBulletinsSnapshot,
                            rawTcTodos = rawTcTodos
                        )
                    }
                    if (_binding == null || AuthPreferences.currentStudentId(appCtx) != requestAccount) return@launch
                    allUnifiedTodos = errSnapshot.todos
                    allUnifiedCourses = errSnapshot.courses
                    allUnifiedBulletins = errSnapshot.bulletins
                    allUnifiedActiveRollcalls = tronClassActiveRollcalls.map { tc ->
                        UnifiedActiveRollcall(
                            unifiedId = "tc_${tc.getEffectiveId()}",
                            platform = LearningPlatform.TRONCLASS,
                            courseName = tc.courseName ?: "课堂教学",
                            typeDisplayName = tc.getTypeDisplayName(),
                            effectiveId = tc.getEffectiveId(),
                            rawTronClassRollcall = tc
                        )
                    }
                    updateHeroCardAndSignButtonState()
                    setupSemesterChips(allUnifiedCourses)
                    renderUnifiedData()
                    updateTronClassUserHeader()
                }
            } finally {
                _binding?.swipeRefreshTronClass?.isRefreshing = false
                (activity?.lifecycleScope ?: kotlinx.coroutines.CoroutineScope(Dispatchers.IO)).launch(Dispatchers.IO) {
                    try {
                        cn.edu.usst.jwgl.widget.WidgetUpdateHelper.updateAllWidgets(appCtx)
                    } catch (_: Exception) {}
                }
            }
        }
    }

    fun openBulletinFromWidget(bulletinId: String) {
        val b = _binding ?: return
        b.tabLayoutTronClass.getTabAt(1)?.select()
        val ctx = context ?: return
        val target = allUnifiedBulletins.firstOrNull { it.unifiedId == bulletinId }
            ?: cn.edu.usst.jwgl.widget.WidgetFeedRepository.loadNoticesWithin(ctx, 30)
                .firstOrNull { it.unifiedId == bulletinId }
            ?: return
        if (target.platform == LearningPlatform.CHAOXING) {
            showChaoXingNoticeDialog(target)
        } else {
            target.rawTronClassBulletin?.let { tcBulletin ->
                TronClassBulletinDialogHelper.showBulletinDetailDialog(
                    context = ctx,
                    lifecycleOwner = viewLifecycleOwner,
                    client = tronClassClient,
                    bulletin = tcBulletin,
                    courseId = tcBulletin.courseId,
                    courseName = tcBulletin.courseName ?: target.courseName
                )
            }
        }
    }

    private fun updateTodoTabBadge(count: Int) {
        val b = _binding ?: return
        b.tvTronClassTodoBadge.text = "$count 项待办"
        b.tvTronClassEmptyTodos.visibility = if (count == 0) View.VISIBLE else View.GONE
        b.tabLayoutTronClass.getTabAt(0)?.text = if (count > 0) "作业 ($count)" else "作业"
    }

    private fun updateBulletinTabBadge(count: Int) {
        val b = _binding ?: return
        b.tvTronClassBulletinBadge.text = "$count 条公告"
        b.tvTronClassEmptyBulletins.visibility = if (count == 0) View.VISIBLE else View.GONE
        b.tabLayoutTronClass.getTabAt(1)?.text = if (count > 0) "公告 ($count)" else "公告"
    }

    private fun updateCourseTabBadge(count: Int) {
        val b = _binding ?: return
        b.tvTronClassCourseBadge.text = "$count 门"
        b.tabLayoutTronClass.getTabAt(2)?.text = if (count > 0) "课程 ($count)" else "课程"
    }

    private fun updateChipSelectionStyles(chipGroup: com.google.android.material.chip.ChipGroup) {
        val ctx = context ?: return
        val activeColor = ContextCompat.getColor(ctx, R.color.on_primary)
        val inactiveColor = ContextCompat.getColor(ctx, R.color.text_primary)
        for (i in 0 until chipGroup.childCount) {
            val c = chipGroup.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
            val active = (c.tag as? String) == currentSelectedSemester
            c.isChecked = active
            c.setChipBackgroundColorResource(if (active) R.color.primary else R.color.surface)
            c.setTextColor(if (active) activeColor else inactiveColor)
        }
    }

    internal fun setupSemesterChips(courses: List<UnifiedCourse>) {
        val b = _binding ?: return
        if (courses.isEmpty()) {
            lastSemesterChipsSignature = null
            b.hsvTronClassSemesters.visibility = View.GONE
            b.tvTronClassCourseSectionTitle.text = "本学期在读课程"
            b.tvTronClassCourseBadge.text = "0 门"
            updateCourseTabBadge(0)
            b.tvTronClassEmptyCourses.visibility = View.VISIBLE
            tronClassCourseAdapter.updateUnifiedData(emptyList(), multiPlatform = isChaoXingLoggedInCached)
            return
        }

        b.hsvTronClassSemesters.visibility = View.VISIBLE
        b.tvTronClassEmptyCourses.visibility = View.GONE

        val semesterCodes = courses.mapNotNull { it.semesterCode }
            .distinct()
            .sortedDescending()

        val latestSemester = semesterCodes.firstOrNull() ?: ""
        if (currentSelectedSemester == null || (!semesterCodes.contains(currentSelectedSemester) && currentSelectedSemester != "OTHER" && currentSelectedSemester != "ALL")) {
            currentSelectedSemester = latestSemester
        }

        val otherCount = courses.count { it.semesterCode == null }
        val signature = TronClassHomePerfHelper.SemesterChipsSignature(
            semesterCodes = semesterCodes,
            hasOther = otherCount > 0
        )
        val chipGroup = b.chipGroupTronClassSemesters
        if (signature == lastSemesterChipsSignature && chipGroup.childCount > 0) {
            updateChipSelectionStyles(chipGroup)
            return
        }
        lastSemesterChipsSignature = signature
        chipGroup.removeAllViews()

        fun addFilterChip(targetCode: String, label: String) {
            val chip = com.google.android.material.chip.Chip(requireContext()).apply {
                tag = targetCode
                isCheckable = true
                text = label
                textSize = 12f
                isChecked = (targetCode == currentSelectedSemester)
                setChipBackgroundColorResource(if (isChecked) R.color.primary else R.color.surface)
                setTextColor(ContextCompat.getColor(requireContext(), if (isChecked) R.color.on_primary else R.color.text_primary))
                setOnClickListener {
                    currentSelectedSemester = targetCode
                    renderUnifiedData()
                    updateChipSelectionStyles(chipGroup)
                }
            }
            chipGroup.addView(chip)
        }

        for (code in semesterCodes) {
            val label = if (code == latestSemester) "$code (本学期)" else code
            addFilterChip(code, label)
        }

        // 添加“全部学期” Chip
        addFilterChip("ALL", "全部学期")

        if (otherCount > 0) {
            addFilterChip("OTHER", "其他课程")
        }
    }

    // --- 二级页面分发与返回栈管理 ---

    private fun pushSecondaryFragment(fragment: Fragment, tag: String) {
        val b = _binding ?: return
        secondaryHideToken++
        b.flTronClassSecondaryContainer.apply {
            visibility = View.VISIBLE
            isClickable = true
            isFocusable = true
        }
        val current = childFragmentManager.findFragmentById(R.id.flTronClassSecondaryContainer)
        val tx = childFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.fragment_slide_in_right,
                R.anim.fragment_slide_out_left,
                R.anim.fragment_slide_in_left,
                R.anim.fragment_slide_out_right
            )
        if (current != null) {
            tx.hide(current)
        }
        tx.add(R.id.flTronClassSecondaryContainer, fragment, tag)
        tx.addToBackStack(tag)
        tx.commit()
    }

    fun openCourseDetail(course: UnifiedCourse) {
        pushSecondaryFragment(TronClassCourseDetailFragment.newInstance(course), "course_detail_${course.unifiedId}")
    }

    fun openCourseDetail(course: TronClassCourse) {
        pushSecondaryFragment(TronClassCourseDetailFragment.newInstance(course), "course_detail_${course.id}")
    }

    fun openCourseDetail(courseId: Long, courseName: String) {
        pushSecondaryFragment(TronClassCourseDetailFragment.newInstance(courseId, courseName), "course_detail_$courseId")
    }

    private fun openHeroScheduledCourse(courseName: String) {
        val ctx = context ?: return
        val targetKey = normalizeCourseMatchKey(courseName)
        if (targetKey.isEmpty() || allUnifiedCourses.isEmpty()) {
            Toast.makeText(ctx, "暂未在课程门户中找到「$courseName」", Toast.LENGTH_SHORT).show()
            return
        }
        val exactMatch = allUnifiedCourses
            .filter { normalizeCourseMatchKey(it.cleanName) == targetKey }
            .sortedByDescending { it.semesterCode.orEmpty() }
            .firstOrNull()
        val matched = exactMatch ?: allUnifiedCourses
            .mapNotNull { course ->
                val key = normalizeCourseMatchKey(course.cleanName)
                if (key.isNotEmpty() && (key.contains(targetKey) || targetKey.contains(key))) {
                    course to kotlin.math.abs(key.length - targetKey.length)
                } else null
            }
            .sortedWith(
                compareBy<Pair<UnifiedCourse, Int>> { it.second }
                    .thenByDescending { it.first.semesterCode.orEmpty() }
            )
            .firstOrNull()?.first

        if (matched != null) {
            openCourseDetail(matched)
        } else {
            Toast.makeText(ctx, "暂未在课程门户中找到「$courseName」", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleCourseLongClick(course: UnifiedCourse) = courseMgmtDialogs.handleCourseLongClick(course)
    fun openHomework(activityId: Long, courseId: Long, title: String, courseName: String) {
        pushSecondaryFragment(TronClassHomeworkFragment.newInstance(activityId, courseId, title, courseName), "homework_$activityId")
    }

    fun openChaoXingHomework(work: ChaoXingWork, course: ChaoXingCourse? = null) {
        pushSecondaryFragment(
            TronClassHomeworkFragment.newInstanceForChaoXing(work, course),
            "chaoxing_homework_${work.workId}"
        )
    }

    fun openExam(examId: Long, courseId: Long, title: String, courseName: String) {
        pushSecondaryFragment(TronClassExamFragment.newInstance(examId, courseId, title, courseName), "exam_$examId")
    }

    fun openChaoXingExam(exam: cn.edu.usst.jwgl.data.model.ChaoXingExam, course: cn.edu.usst.jwgl.data.model.ChaoXingCourse? = null) {
        pushSecondaryFragment(TronClassExamFragment.newInstanceForChaoXing(exam, course), "cx_exam_${exam.id}")
    }

    fun openDownloads() {
        pushSecondaryFragment(TronClassDownloadFragment.newInstance(), "downloads")
    }

    fun clearBackStack() {
        secondaryHideToken++
        while (childFragmentManager.backStackEntryCount > 0) {
            childFragmentManager.popBackStackImmediate()
        }
        _binding?.flTronClassSecondaryContainer?.apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
    }

    fun hasBackStack(): Boolean = childFragmentManager.backStackEntryCount > 0

    fun handleBackPressed(): Boolean {
        if (childFragmentManager.backStackEntryCount > 0) {
            childFragmentManager.popBackStack()
            return true
        }
        return false
    }

    // --- 课堂签到调度与交互 ---

    private fun clearPendingChaoXingQrTarget() = rollcallCoordinator.clearPendingChaoXingQrTarget()
    fun startTronClassQrScan() = rollcallCoordinator.startTronClassQrScan()
    private fun handleScannedQrResult(rawContents: String) = rollcallCoordinator.handleScannedQrResult(rawContents)
    fun triggerSmartRollcall() = rollcallCoordinator.triggerSmartRollcall()
    private fun dispatchRollcallByType(rollcall: TronClassRollcall) = rollcallCoordinator.dispatchRollcallByType(rollcall)
    private fun showManualRollcallGuideDialog(designatedId: Long? = null, courseName: String? = null) = rollcallCoordinator.showManualRollcallGuideDialog(designatedId, courseName)
    private fun showTronClassRadarRollcallDialog(designatedRollcallId: Long? = null, courseName: String? = null, classroom: String? = null) = rollcallCoordinator.showTronClassRadarRollcallDialog(designatedRollcallId, courseName, classroom)
    private fun showTronClassNumberRollcallDialog(designatedRollcallId: Long? = null, designatedCourseName: String? = null) = rollcallCoordinator.showTronClassNumberRollcallDialog(designatedRollcallId, designatedCourseName)
    private fun showLiveQrRollcallDialog(rollcallId: Long, courseName: String? = null, classroom: String? = null, chaoXingCourseId: String? = null, chaoXingClassId: String? = null) = rollcallCoordinator.showLiveQrRollcallDialog(rollcallId, courseName, classroom, chaoXingCourseId, chaoXingClassId)
    internal fun updateHeroCardAndSignButtonState() {
        val b = _binding ?: return
        val ctx = context ?: return
        val active = allUnifiedActiveRollcalls.firstOrNull()
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val currentStudentId = AuthPreferences.currentStudentId(ctx)
        val localConfirmedState = if (active != null && currentStudentId.isNotBlank()) {
            val platformKey = if (active.platform.isChaoXing) "chaoxing" else "tronclass"
            cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx, platformKey)
                .state(currentStudentId, active.effectiveId)
        } else null
        val statsMyStatus = if (active != null && currentStudentId.isNotBlank()) {
            latestRollcallMyStatus["$currentStudentId|${active.effectiveId}"]
        } else null
        val cardState = resolveHeroCardState(
            active = active,
            currentStudentId = currentStudentId,
            localConfirmedState = localConfirmedState,
            inMemorySignedKeys = signedRollcallKeys,
            latestStatsMyStatus = statsMyStatus
        )

        // 确保顶部卡片主副文字始终保持纯白高对比度
        b.tvTronClassHeroTitle.setTextColor(Color.WHITE)
        b.tvTronClassHeroSubtitle.setTextColor(Color.parseColor("#E0FFFFFF"))
        b.tvTronClassHeroStatus.setTextColor(Color.parseColor("#D9FFFFFF"))
        b.tvTronClassHeroPlatformPill.visibility = View.GONE

        val isLoggedIn = isTronClassLoggedInCached == true || cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive
        if (isAutoAuthenticatingTronClass) {
            unverifiedRecheckJob?.cancel()
            unverifiedRecheckJob = null
            unverifiedRecheckKey = null
            val redBg = if (isDark) Color.parseColor("#4A151B") else ContextCompat.getColor(ctx, R.color.primary)
            b.cardTronClassHero.setCardBackgroundColor(ColorStateList.valueOf(redBg))
            b.llTronClassHeroStatus.visibility = View.VISIBLE
            b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#B3FFFFFF"))
            b.tvTronClassHeroStatus.text = "课程门户"
            b.tvTronClassHeroTitle.text = "正在同步认证..."
            b.tvTronClassHeroSubtitle.text = "正在通过统一身份认证直连一网畅学..."
            b.btnTronClassSmartSign.visibility = View.GONE
            b.btnTronClassQuickScan.visibility = View.GONE
            b.btnTronClassLoginPrompt.visibility = View.GONE
            return
        }

        if (!isLoggedIn) {
            unverifiedRecheckJob?.cancel()
            unverifiedRecheckJob = null
            unverifiedRecheckKey = null
            val redBg = if (isDark) Color.parseColor("#4A151B") else ContextCompat.getColor(ctx, R.color.primary)
            b.cardTronClassHero.setCardBackgroundColor(ColorStateList.valueOf(redBg))
            b.llTronClassHeroStatus.visibility = View.VISIBLE
            b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#B3FFFFFF"))
            b.tvTronClassHeroStatus.text = "课程门户"
            b.tvTronClassHeroTitle.text = "暂未授权登录"
            b.tvTronClassHeroSubtitle.text = "授权后同步课表状态、作业与课堂签到"
            b.btnTronClassSmartSign.visibility = View.GONE
            b.btnTronClassQuickScan.visibility = View.GONE
            b.btnTronClassLoginPrompt.visibility = View.VISIBLE
            return
        }

        b.btnTronClassLoginPrompt.visibility = View.GONE

        if (active != null && cardState != RollcallHeroCardState.NO_ROLLCALL) {
            if (cardState != RollcallHeroCardState.ACTIVE_UNVERIFIED) {
                unverifiedRecheckJob?.cancel()
                unverifiedRecheckJob = null
                unverifiedRecheckKey = null
            }
            val isSigned = cardState == RollcallHeroCardState.ACTIVE_SIGNED
            val isUnverified = cardState == RollcallHeroCardState.ACTIVE_UNVERIFIED
            // 有签到未签 -> 蓝色；已提交待官方确认 -> 琥珀黄；官方已核实签到成功 -> 绿色
            val cardBg = when (cardState) {
                RollcallHeroCardState.ACTIVE_SIGNED ->
                    if (isDark) Color.parseColor("#1B4D2E") else Color.parseColor("#15803D")
                RollcallHeroCardState.ACTIVE_UNVERIFIED ->
                    if (isDark) Color.parseColor("#78350F") else Color.parseColor("#B45309")
                else ->
                    if (isDark) Color.parseColor("#1E3A5F") else Color.parseColor("#1D4ED8")
            }
            val dotColor = when (cardState) {
                RollcallHeroCardState.ACTIVE_SIGNED -> Color.parseColor("#86EFAC")
                RollcallHeroCardState.ACTIVE_UNVERIFIED -> Color.parseColor("#FDE047")
                else -> Color.parseColor("#93C5FD")
            }
            val statusPrefix = when (cardState) {
                RollcallHeroCardState.ACTIVE_SIGNED -> "已完成签到"
                RollcallHeroCardState.ACTIVE_UNVERIFIED -> "待官方确认"
                else -> "当前签到"
            }
            val showPlatformPill = isDualPlatformMode && isChaoXingLoggedInCached
            val platformName = if (active.platform.isChaoXing) "学习通" else "畅课"

            b.cardTronClassHero.setCardBackgroundColor(ColorStateList.valueOf(cardBg))
            b.btnTronClassSmartSign.visibility = View.VISIBLE
            b.btnTronClassQuickScan.visibility = View.GONE
            b.btnTronClassSmartSign.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
            b.btnTronClassSmartSign.strokeColor = ColorStateList.valueOf(Color.WHITE)
            b.btnTronClassSmartSign.setTextColor(cardBg)
            b.btnTronClassSmartSign.iconTint = ColorStateList.valueOf(cardBg)

            if (active.platform.isChaoXing) {
                val typeName = active.typeDisplayName
                if (isSigned) {
                    b.btnTronClassSmartSign.text = "已签到"
                    b.btnTronClassSmartSign.setIconResource(R.drawable.ic_check_circle)
                } else if (isUnverified) {
                    b.btnTronClassSmartSign.text = "核实状态"
                    b.btnTronClassSmartSign.setIconResource(R.drawable.ic_refresh)
                } else {
                    when (typeName) {
                        "手势签到" -> {
                            b.btnTronClassSmartSign.text = "手势签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_edit)
                        }
                        "拍照签到" -> {
                            b.btnTronClassSmartSign.text = "拍照签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_camera)
                        }
                        "口令签到" -> {
                            b.btnTronClassSmartSign.text = "口令签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_format_size)
                        }
                        "二维码签到" -> {
                            b.btnTronClassSmartSign.text = "扫码签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_camera)
                        }
                        "位置签到" -> {
                            b.btnTronClassSmartSign.text = "位置签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_location)
                        }
                        else -> {
                            b.btnTronClassSmartSign.text = "立即签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_location)
                        }
                    }
                }
            } else {
                val tc = active.rawTronClassRollcall
                if (isSigned) {
                    b.btnTronClassSmartSign.text = "已签到"
                    b.btnTronClassSmartSign.setIconResource(R.drawable.ic_check_circle)
                } else if (isUnverified) {
                    b.btnTronClassSmartSign.text = "核实状态"
                    b.btnTronClassSmartSign.setIconResource(R.drawable.ic_refresh)
                } else {
                    when (tc?.getNormalizedType()) {
                        "radar" -> {
                            b.btnTronClassSmartSign.text = "雷达签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_radar)
                        }
                        "number" -> {
                            b.btnTronClassSmartSign.text = "口令签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_format_size)
                        }
                        "self_registration" -> {
                            b.btnTronClassSmartSign.text = "自主签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_edit)
                        }
                        else -> {
                            b.btnTronClassSmartSign.text = "扫码签到"
                            b.btnTronClassSmartSign.setIconResource(R.drawable.ic_camera)
                        }
                    }
                }
                val activeRollcallId = active.effectiveId
                if (activeRollcallId > 0 && isUnverified && currentStudentId.isNotBlank()) {
                    scheduleAutoRecheckForUnverified(active, currentStudentId)
                }
            }

            // 去掉底部横幅：顶部标签展示状态与平台胶囊，主标题展示签到课程，副标题复用匹配排课的时间/地点
            b.llTronClassHeroStatus.visibility = View.VISIBLE
            b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(dotColor)
            b.tvTronClassHeroStatus.text = statusPrefix
            if (showPlatformPill) {
                b.tvTronClassHeroPlatformPill.visibility = View.VISIBLE
                b.tvTronClassHeroPlatformPill.text = platformName
            } else {
                b.tvTronClassHeroPlatformPill.visibility = View.GONE
            }
            b.tvTronClassHeroTitle.text = active.courseName.ifBlank { "课堂签到" }
            b.tvTronClassHeroSubtitle.text = resolveRollcallSubtitle(
                rollcallCourseName = active.courseName,
                cardState = cardState,
                courseStatus = currentHeroCourseStatus
            )
        } else {
            // 无签到时：默认红底，隐藏卡片内签到按钮，顶栏显示低调扫码兜底图标（方案 A）
            unverifiedRecheckJob?.cancel()
            unverifiedRecheckJob = null
            unverifiedRecheckKey = null
            val redBg = if (isDark) Color.parseColor("#4A151B") else ContextCompat.getColor(ctx, R.color.primary)
            b.cardTronClassHero.setCardBackgroundColor(ColorStateList.valueOf(redBg))
            b.btnTronClassSmartSign.visibility = View.GONE
            b.btnTronClassQuickScan.visibility = View.VISIBLE

            bindHeroCourseStatus(b, currentHeroCourseStatus)
        }
    }

    private fun bindHeroCourseStatus(
        b: cn.edu.usst.jwgl.databinding.LayoutPageTronclassBinding,
        status: cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus
    ) {
        when (status) {
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.Ongoing -> {
                b.llTronClassHeroStatus.visibility = View.VISIBLE
                b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#86EFAC"))
                b.tvTronClassHeroStatus.text = "当前授课中 · 距下课 ${status.remainingMinutes} 分钟"
                b.tvTronClassHeroTitle.text = status.course.courseName
                val room = status.course.room.orEmpty().trim()
                b.tvTronClassHeroSubtitle.text = if (room.isNotBlank()) "${status.timeRange} · $room" else status.timeRange
            }
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.UpcomingToday -> {
                b.llTronClassHeroStatus.visibility = View.VISIBLE
                b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FDE047"))
                val diff = status.minutesUntilStart
                val countdown = if (diff <= 60) "${diff} 分钟后" else "${diff / 60} 小时 ${diff % 60} 分后"
                b.tvTronClassHeroStatus.text = "下一节课 · $countdown"
                b.tvTronClassHeroTitle.text = status.course.courseName
                val room = status.course.room.orEmpty().trim()
                b.tvTronClassHeroSubtitle.text = if (room.isNotBlank()) "${status.timeRange} · $room" else status.timeRange
            }
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.HolidayOff -> {
                b.llTronClassHeroStatus.visibility = View.VISIBLE
                b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEDFA6"))
                b.tvTronClassHeroStatus.text = "节假日放假"
                b.tvTronClassHeroTitle.text = "${status.holidayName} · 放假停课"
                b.tvTronClassHeroSubtitle.text = "已按校历调休规则自动更新"
            }
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.ExamCountdown -> {
                b.llTronClassHeroStatus.visibility = View.VISIBLE
                b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEDFA6"))
                b.tvTronClassHeroStatus.text = "下一门考试 · ${status.countdownText}"
                b.tvTronClassHeroTitle.text = status.exam.courseName.ifBlank { "期末考试" }
                val parts = mutableListOf<String>()
                if (status.dateLabel.isNotBlank()) parts.add("${status.dateLabel} ${status.timeRange}")
                if (status.location.isNotBlank()) parts.add(status.location)
                if (status.seatNumber.isNotBlank()) parts.add("座位 ${status.seatNumber}")
                b.tvTronClassHeroSubtitle.text = parts.joinToString(" · ").ifBlank { "点击查看考试日程" }
            }
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.SemesterCountdown -> {
                b.llTronClassHeroStatus.visibility = View.VISIBLE
                b.viewTronClassHeroDot.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FFDAD8"))
                b.tvTronClassHeroStatus.text = "假期中 · 开学倒计时"
                b.tvTronClassHeroTitle.text = "距开学还有 ${status.daysUntil} 天"
                b.tvTronClassHeroSubtitle.text = "下学期开学时间：${status.targetDateDisplay}"
            }
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.AllPassedToday -> {
                b.llTronClassHeroStatus.visibility = View.GONE
                b.tvTronClassHeroTitle.text = "今日课程已结束"
                b.tvTronClassHeroSubtitle.text = "共 ${status.completedCount} 门课已上完 · 留意下方待办作业"
            }
            cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.NoClassToday -> {
                b.llTronClassHeroStatus.visibility = View.GONE
                b.tvTronClassHeroTitle.text = "今日无课"
                b.tvTronClassHeroSubtitle.text = "今天暂无排课安排 · 可前往自习或复习"
            }
            cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.NoTerm -> {
                b.llTronClassHeroStatus.visibility = View.GONE
                b.tvTronClassHeroTitle.text = "今日无课"
                b.tvTronClassHeroSubtitle.text = "暂未检测到当前学期排课"
            }
        }
    }

    private fun resolveRollcallSubtitle(
        rollcallCourseName: String,
        cardState: RollcallHeroCardState,
        courseStatus: cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus
    ): String {
        if (cardState == RollcallHeroCardState.ACTIVE_UNVERIFIED) {
            return "已提交签到，点击右侧按钮复核状态"
        }
        val cleanRoll = rollcallCourseName.replace(Regex("\\([^)]*\\)|（[^）]*）"), "").trim()
        val matched = when (courseStatus) {
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.Ongoing -> {
                val cleanSched = courseStatus.course.courseName.replace(Regex("\\([^)]*\\)|（[^）]*）"), "").trim()
                if (cleanRoll.isNotEmpty() && cleanSched.isNotEmpty() &&
                    (cleanRoll.contains(cleanSched) || cleanSched.contains(cleanRoll))
                ) {
                    val room = courseStatus.course.room.orEmpty().trim()
                    if (room.isNotBlank()) "${courseStatus.timeRange} · $room" else courseStatus.timeRange
                } else null
            }
            is cn.edu.usst.jwgl.data.wakeup.HeroCourseStatus.UpcomingToday -> {
                val cleanSched = courseStatus.course.courseName.replace(Regex("\\([^)]*\\)|（[^）]*）"), "").trim()
                if (cleanRoll.isNotEmpty() && cleanSched.isNotEmpty() &&
                    (cleanRoll.contains(cleanSched) || cleanSched.contains(cleanRoll))
                ) {
                    val room = courseStatus.course.room.orEmpty().trim()
                    if (room.isNotBlank()) "${courseStatus.timeRange} · $room" else courseStatus.timeRange
                } else null
            }
            else -> null
        }
        return matched ?: when (cardState) {
            RollcallHeroCardState.ACTIVE_SIGNED -> "官方已确认本次签到"
            else -> "点击右侧按钮完成课堂签到"
        }
    }

    private fun scheduleAutoRecheckForUnverified(active: UnifiedActiveRollcall, studentId: String) {
        val key = "$studentId|${active.effectiveId}"
        if (unverifiedRecheckJob?.isActive == true && unverifiedRecheckKey == key) return
        unverifiedRecheckJob?.cancel()
        unverifiedRecheckKey = key
        unverifiedRecheckJob = viewLifecycleOwner.lifecycleScope.launch {
            val delaysMs = listOf(3_000L, 5_000L, 8_000L, 10_000L)
            for (waitMs in delaysMs) {
                kotlinx.coroutines.delay(waitMs)
                val ctx = context ?: return@launch
                if (_binding == null || !isAdded ||
                    AuthPreferences.currentStudentId(ctx) != studentId ||
                    allUnifiedActiveRollcalls.firstOrNull()?.effectiveId != active.effectiveId
                ) {
                    return@launch
                }
                val state = tronClassClient.verifyRollcallAttendance(
                    rollcallId = active.effectiveId,
                    studentId = studentId,
                    expectedAccount = studentId,
                    courseIdHint = active.rawTronClassRollcall?.courseId ?: 0L
                )
                if (_binding == null || !isAdded ||
                    AuthPreferences.currentStudentId(ctx) != studentId ||
                    allUnifiedActiveRollcalls.firstOrNull()?.effectiveId != active.effectiveId
                ) {
                    return@launch
                }
                when (state) {
                    RollcallVerificationState.CONFIRMED -> {
                        cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx)
                            .record(studentId, active.effectiveId, "confirmed")
                        signedRollcallKeys.add(key)
                        latestRollcallMyStatus.remove(key)
                        updateHeroCardAndSignButtonState()
                        return@launch
                    }
                    RollcallVerificationState.NOT_CONFIRMED -> {
                        signedRollcallKeys.remove(key)
                        latestRollcallMyStatus.remove(key)
                        cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx)
                            .releaseUnconfirmedToRejected(studentId, active.effectiveId)
                        updateHeroCardAndSignButtonState()
                        return@launch
                    }
                    RollcallVerificationState.UNAVAILABLE -> Unit
                }
            }
        }
    }

    internal fun verifyUnverifiedRollcallNow(active: UnifiedActiveRollcall) {
        val ctx = context ?: return
        val currentStudentId = AuthPreferences.currentStudentId(ctx)
        if (currentStudentId.isBlank() || active.effectiveId <= 0L) return
        val progress = ProgressDialog(ctx).apply {
            setMessage("正在向畅课官方核实签到状态...")
            setCancelable(false)
            show()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val state = try {
                tronClassClient.verifyRollcallAttendance(
                    rollcallId = active.effectiveId,
                    studentId = currentStudentId,
                    expectedAccount = currentStudentId,
                    courseIdHint = active.rawTronClassRollcall?.courseId ?: 0L
                )
            } finally {
                progress.dismiss()
            }
            if (_binding == null || !isAdded || AuthPreferences.currentStudentId(ctx) != currentStudentId) {
                return@launch
            }
            val key = "$currentStudentId|${active.effectiveId}"
            when (state) {
                RollcallVerificationState.CONFIRMED -> {
                    cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx)
                        .record(currentStudentId, active.effectiveId, "confirmed")
                    signedRollcallKeys.add(key)
                    latestRollcallMyStatus.remove(key)
                    updateHeroCardAndSignButtonState()
                    Toast.makeText(ctx, "官方记录已确认签到成功", Toast.LENGTH_SHORT).show()
                }
                RollcallVerificationState.NOT_CONFIRMED -> {
                    signedRollcallKeys.remove(key)
                    latestRollcallMyStatus.remove(key)
                    cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx)
                        .releaseUnconfirmedToRejected(currentStudentId, active.effectiveId)
                    updateHeroCardAndSignButtonState()
                    Toast.makeText(ctx, "官方显示尚未签上，已解锁重新签到", Toast.LENGTH_SHORT).show()
                    active.rawTronClassRollcall?.let { rollcallCoordinator.dispatchRollcallByType(it) }
                }
                RollcallVerificationState.UNAVAILABLE -> {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("暂无法从官方核实")
                        .setMessage("本活动已提交过签到请求，但当前课程暂不允许查询个人出勤或网络异常，请前往畅课官方页面确认是否已签上。")
                        .setPositiveButton("再次核实") { _, _ ->
                            verifyUnverifiedRollcallNow(active)
                        }
                        .apply {
                            active.rawTronClassRollcall?.let { tc ->
                                setNeutralButton("确认官方未签，强制重签") { _, _ ->
                                    signedRollcallKeys.remove(key)
                                    latestRollcallMyStatus.remove(key)
                                    cn.edu.usst.jwgl.data.local.RollcallSubmissionStore(ctx)
                                        .releaseUnconfirmedToRejected(currentStudentId, active.effectiveId)
                                    updateHeroCardAndSignButtonState()
                                    rollcallCoordinator.dispatchRollcallByType(tc)
                                }
                            }
                        }
                        .setNegativeButton("稍后", null)
                        .show()
                }
            }
        }
    }

    private fun updateSmartSignButtonState() {
        updateHeroCardAndSignButtonState()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        unverifiedRecheckJob?.cancel()
        unverifiedRecheckJob = null
        unverifiedRecheckKey = null
        initialLoadJob?.cancel()
        dualTodosRefreshJob?.cancel()
        heroCourseResolveJob?.cancel()
        heroMinuteTickerJob?.cancel()
        appliedTabletLandscapeLayout = null
        lastSemesterChipsSignature = null
        if (instanceRef?.get() == this) {
            instanceRef = null
        }
        _binding = null
    }
}
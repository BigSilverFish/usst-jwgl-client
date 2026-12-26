package cn.edu.usst.jwgl.ui.sandbox

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.local.SandboxPlanManager
import cn.edu.usst.jwgl.data.model.AuthoritativeSelectionCatalog
import cn.edu.usst.jwgl.data.model.CachedSelectionPreviewSnapshot
import cn.edu.usst.jwgl.data.model.CategorizedPlanCourses
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.model.SandboxAuditReport
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.network.CourseCatalogService
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.data.network.LappClient
import cn.edu.usst.jwgl.data.remote.RemoteConfigManager
import cn.edu.usst.jwgl.data.remote.SandboxRulesManager
import cn.edu.usst.jwgl.data.sandbox.LiveSelectionStatusResolver
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import cn.edu.usst.jwgl.data.sandbox.SelectionChannelStateResolver
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.ui.common.MotionHelper
import cn.edu.usst.jwgl.util.SemesterHelper
import cn.edu.usst.jwgl.util.TabletLayoutHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class SandboxFragment : Fragment() {

    private var llSandboxModeContainer: LinearLayout? = null
    private var containerLiveMode: FrameLayout? = null
    private var llHeader: LinearLayout? = null
    private var headerTitleRow: LinearLayout? = null
    private var btnNav: ImageView? = null
    private var btnSwitchPlan: LinearLayout? = null
    private var tvActivePlanName: TextView? = null
    private var btnRefresh: ImageView? = null
    private var tvContextMeta: TextView? = null
    private var tabLayout: TabLayout? = null
    private var viewPager: ViewPager2? = null
    private var llBottomBar: LinearLayout? = null
    private var tvSummaryLine: TextView? = null
    private var btnSubmitPreview: MaterialButton? = null

    private lateinit var planManager: SandboxPlanManager

    data class PendingSchoolSearchRequest(
        val keyword: String = "",
        val moduleName: String? = null,
        val switchingPreset: SandboxEntry? = null,
        val moduleId: String? = null,
        val targetCategory: SandboxCourseCategory? = null
    )

    private var pendingSchoolSearchRequest: PendingSchoolSearchRequest? = null
    private var lastNavInsetBottom: Int = 0
    private var isDetailModeActive: Boolean = false
    private var tabLayoutMediator: TabLayoutMediator? = null
    private var pendingDetailTabOnReady: Int = -1
    private var liveMutatedSinceOpen: Boolean = false

    var targetSemesterCode: String = ""
        private set
    private var targetXnm: String = SemesterHelper.getCurrentSemester().first
    private var targetXqm: String = SemesterHelper.getCurrentSemester().second
    private var targetXnSpan: String = "${targetXnm}-${(targetXnm.toIntOrNull() ?: java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)) + 1}"
    private var targetXqNum: String = if (targetXqm == "3") "1" else "2"

    var studentProfile: StudentProfile? = null
        private set
    var studentMajorCode: String = ""
        private set
    var sandboxRules: SandboxRulesConfig = SandboxRulesConfig.empty()
        private set
    var activePlan: SandboxPlan = SandboxPlan(name = "主选方案", semesterCode = "")
        private set
    var allSchoolCourses: List<MergedSchoolCourse> = emptyList()
        private set
    var fullPlanBundle: CachedFullPlanBundle? = null
        private set
    var categorizedPlanCourses: CategorizedPlanCourses? = null
        private set
    var liveSelectionContext: SelectionContext? = null
        private set
    var authoritativeCatalog: AuthoritativeSelectionCatalog? = null
        private set
    var previewSnapshot: CachedSelectionPreviewSnapshot? = null
        private set
    var currentLiveSelectedCourses: List<SelectedCourseItem> = emptyList()
        private set
    var isLiveOfflineSnapshot: Boolean = false
        private set
    var isLoadingData: Boolean = false
        private set

    private var boundStudentId: String = ""
    private var needsReloadForStudentChange: Boolean = false
    private var loadDataJob: Job? = null
    private var liveProbeJob: Job? = null
    private var authCatalogSyncJob: Job? = null
    private var snapshotClassPrefetchJob: Job? = null
    private var selectedPresetFallbackJob: Job? = null
    private var remoteRulesSyncJob: Job? = null
    private var pendingLiveJumpFilter: LiveSelectionFragment.PendingJumpFilter? = null
    private var inferredCampus: String = ""
    private var latestPresetEntries: List<SandboxEntry> = emptyList()
    private var fallbackSelectedCourses: List<SelectedCourseItem> = emptyList()
    private var presetFromStandardTimetable: Boolean = false
    private var hasAuthoritativeEmptyPresets: Boolean = false
    private var isTargetNextSemester: Boolean = true
    private var pendingOpenLiveOnReady: Boolean = false
    private var pendingLiveInitContext: SelectionContext? = null

    private fun resolveActiveStudentId(appCtx: android.content.Context): String =
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.DEMO_STUDENT_ID
        } else {
            AuthPreferences.currentStudentId(appCtx).trim()
        }

    private fun effectiveBoundStudentId(): String? = boundStudentId.takeIf { it.isNotBlank() }

    private fun cancelAllAccountJobs() {
        loadDataJob?.cancel()
        loadDataJob = null
        liveProbeJob?.cancel()
        liveProbeJob = null
        authCatalogSyncJob?.cancel()
        authCatalogSyncJob = null
        snapshotClassPrefetchJob?.cancel()
        snapshotClassPrefetchJob = null
        selectedPresetFallbackJob?.cancel()
        selectedPresetFallbackJob = null
        remoteRulesSyncJob?.cancel()
        remoteRulesSyncJob = null
    }

    private fun checkAndHandleAccountChangeIfNeeded(reloadIfChanged: Boolean): Boolean {
        val appCtx = context?.applicationContext ?: return false
        val currentSid = resolveActiveStudentId(appCtx)
        if (currentSid == boundStudentId) return false
        resetForStudentChange(currentSid, reloadImmediately = reloadIfChanged)
        return true
    }

    fun resetForStudentChange(newStudentId: String? = null, reloadImmediately: Boolean = false) {
        cancelAllAccountJobs()
        val appCtx = context?.applicationContext
        val resolvedSid = newStudentId?.trim()?.takeIf { it.isNotEmpty() }
            ?: appCtx?.let { resolveActiveStudentId(it) }.orEmpty()
        boundStudentId = resolvedSid
        CourseSelectionService.clearClassesCache()

        studentProfile = null
        studentMajorCode = ""
        fullPlanBundle = null
        categorizedPlanCourses = null
        liveSelectionContext = null
        authoritativeCatalog = null
        previewSnapshot = null
        currentLiveSelectedCourses = emptyList()
        isLiveOfflineSnapshot = false
        pendingLiveJumpFilter = null
        inferredCampus = ""
        latestPresetEntries = emptyList()
        fallbackSelectedCourses = emptyList()
        presetFromStandardTimetable = false
        hasAuthoritativeEmptyPresets = false
        liveMutatedSinceOpen = false
        pendingSchoolSearchRequest = null
        pendingOpenLiveOnReady = false
        pendingLiveInitContext = null
        isLoadingData = false
        isDetailModeActive = false

        if (isAdded) {
            (childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment)?.let { liveFrag ->
                childFragmentManager.beginTransaction()
                    .remove(liveFrag)
                    .commitAllowingStateLoss()
            }
        }
        llSandboxModeContainer?.visibility = View.GONE
        containerLiveMode?.visibility = View.VISIBLE

        if (view != null && isAdded) {
            if (targetSemesterCode.isBlank()) {
                initDefaultTargetSemester()
            } else {
                applyTargetSemester(targetXnm, targetXqm)
            }
            ensureLivePrimaryMounted(forceReload = false)
            renderLiveChannelBanner(null)
            updateBannerAndSummary()
            notifyChildFragments()
            if (reloadImmediately || (isResumed && isVisible)) {
                needsReloadForStudentChange = false
                loadAllSandboxData(forceRefresh = false)
            } else {
                needsReloadForStudentChange = true
            }
        } else {
            needsReloadForStudentChange = true
        }
    }

    fun onTabSelected() {
        val switched = checkAndHandleAccountChangeIfNeeded(reloadIfChanged = true)
        if (!switched && needsReloadForStudentChange) {
            needsReloadForStudentChange = false
            loadAllSandboxData(forceRefresh = false)
        }
        applyBottomBarInsetPadding()
        (childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment)
            ?.applyBottomBarInsetPadding()
    }

    companion object {
        fun newInstance(): SandboxFragment = SandboxFragment()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        planManager = SandboxPlanManager(ctx)
        SandboxRulesManager.init(ctx)
        sandboxRules = SandboxRulesManager.getRules(ctx)

        llSandboxModeContainer = view.findViewById(R.id.llSandboxModeContainer)
        containerLiveMode = view.findViewById(R.id.containerSandboxLiveMode)
        llHeader = view.findViewById(R.id.llSandboxHeader)
        headerTitleRow = view.findViewById(R.id.headerSandboxTitleRow)
        btnNav = view.findViewById(R.id.btnSandboxNav)
        btnSwitchPlan = view.findViewById(R.id.btnSwitchPlan)
        tvActivePlanName = view.findViewById(R.id.tvActivePlanName)
        btnRefresh = view.findViewById(R.id.btnRefreshSandboxData)
        view.findViewById<ImageView>(R.id.btnSelectionDiagnosticLog)?.setOnClickListener {
            cn.edu.usst.jwgl.ui.common.SelectionDiagnosticLogDialog.show(requireContext())
        }
        tvContextMeta = view.findViewById(R.id.tvSandboxContextMeta)
        tabLayout = view.findViewById(R.id.tabLayoutSandbox)
        viewPager = view.findViewById(R.id.vpSandbox)
        llBottomBar = view.findViewById(R.id.llSandboxBottomBar)
        tvSummaryLine = view.findViewById(R.id.tvSandboxSummaryLine)
        btnSubmitPreview = view.findViewById(R.id.btnOpenSubmitPreview)

        boundStudentId = resolveActiveStudentId(ctx.applicationContext)
        initDefaultTargetSemester()
        setupWindowInsets()
        setupNavigationButton()
        setupViewPager()
        setupHeaderActions()

        if (pendingOpenLiveOnReady && pendingLiveInitContext != null) {
            liveSelectionContext = pendingLiveInitContext
        }
        pendingOpenLiveOnReady = false
        pendingLiveInitContext = null
        val pendingDetail = pendingDetailTabOnReady
        pendingDetailTabOnReady = -1
        if (pendingDetail >= 0) {
            openSelectionDetailMode(pendingDetail)
        } else {
            isDetailModeActive = false
            llSandboxModeContainer?.visibility = View.GONE
            containerLiveMode?.visibility = View.VISIBLE
            ensureLivePrimaryMounted(forceReload = false)
        }

        loadAllSandboxData(forceRefresh = false)
    }

    override fun onDestroyView() {
        tabLayoutMediator?.detach()
        tabLayoutMediator = null
        super.onDestroyView()
    }

    private fun initDefaultTargetSemester() {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            isTargetNextSemester = true
            applyTargetSemester(
                cn.edu.usst.jwgl.data.demo.DemoDataFactory.DEMO_TARGET_YEAR,
                cn.edu.usst.jwgl.data.demo.DemoDataFactory.DEMO_TARGET_XQM
            )
            return
        }
        val curSem = SemesterHelper.getCurrentSemester()
        val currentWeek = RemoteConfigManager.getCurrentWeek()
        val (autoXnm, autoXqm, isNext) = SandboxRuleEngine.resolveAutoTargetSemester(
            currentWeek = currentWeek,
            currentSemester = curSem,
            rules = sandboxRules
        )
        isTargetNextSemester = isNext
        applyTargetSemester(autoXnm, autoXqm)
    }

    private fun applyTargetSemester(xnm: String, xqm: String) {
        targetXnm = xnm
        targetXqm = xqm
        val fallbackYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val startYear = xnm.toIntOrNull() ?: fallbackYear
        targetXnSpan = "$startYear-${startYear + 1}"
        targetXqNum = if (xqm == "3") "1" else "2"
        targetSemesterCode = "$targetXnSpan-$targetXqNum"
        fallbackSelectedCourses = emptyList()
        presetFromStandardTimetable = false
        hasAuthoritativeEmptyPresets = false
        val sid = effectiveBoundStudentId()
        activePlan = planManager.getOrCreateActivePlan(targetSemesterCode, studentId = sid)
        authoritativeCatalog = planManager.getAuthoritativeCatalog(targetSemesterCode, studentId = sid)
        previewSnapshot = planManager.getPreviewSnapshot(targetSemesterCode, studentId = sid)
            ?.takeIf { it.isValidFor(targetSemesterCode) }
        if (authoritativeCatalog?.isNotEmpty != true && previewSnapshot != null) {
            authoritativeCatalog = buildCatalogFromSnapshot(previewSnapshot!!)
        }
    }

    private fun setupWindowInsets() {
        val density = resources.displayMetrics.density
        val mainAct = activity as? MainActivity
        val statusTopPad = mainAct?.getStatusTopPad() ?: (32 * density).toInt()
        headerTitleRow?.setPadding(
            headerTitleRow?.paddingLeft ?: 0,
            statusTopPad,
            headerTitleRow?.paddingRight ?: 0,
            (4 * density).toInt()
        )
        applyBottomBarInsetPadding()

        ViewCompat.setOnApplyWindowInsetsListener(requireView()) { _, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            lastNavInsetBottom = navBars.bottom
            val pad = statusBars.top + (4 * density).toInt()
            headerTitleRow?.setPadding(
                headerTitleRow?.paddingLeft ?: 0,
                pad,
                headerTitleRow?.paddingRight ?: 0,
                (4 * density).toInt()
            )
            applyBottomBarInsetPadding()
            insets
        }
    }

    fun applyBottomBarInsetPadding() {
        val b = llBottomBar ?: return
        val density = resources.displayMetrics.density
        val mainAct = activity as? MainActivity
        // 主 App 底部导航栏已在选课沙盘内隐藏，此处仅需预留系统手势/导航栏安全高度
        val safeNavBottom = maxOf(lastNavInsetBottom, mainAct?.getBottomInset() ?: 0)
        val extraBottom = (safeNavBottom + (4 * density).toInt()).coerceAtLeast((8 * density).toInt())
        b.setPadding(b.paddingLeft, b.paddingTop, b.paddingRight, extraBottom)
    }

    private fun setupNavigationButton() {
        btnNav?.visibility = View.VISIBLE
        btnNav?.setImageResource(R.drawable.ic_arrow_back)
        btnNav?.setOnClickListener {
            closeSelectionDetailMode()
        }
    }

    private fun setupViewPager() {
        val pager = viewPager ?: return
        val tabs = tabLayout ?: return

        tabLayoutMediator?.detach()
        tabLayoutMediator = null

        val count = 3
        pager.offscreenPageLimit = count - 1
        pager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = count
            override fun createFragment(position: Int): Fragment = when (position) {
                0 -> SandboxListFragment()
                1 -> SandboxPreviewFragment()
                else -> SandboxGapFragment()
            }
        }
        val titles = arrayOf("课程清单", "预选课表", "学分缺口")
        tabLayoutMediator = TabLayoutMediator(tabs, pager) { tab, pos -> tab.text = titles[pos] }.also {
            it.attach()
        }
    }

    private fun setupHeaderActions() {
        btnSwitchPlan?.setOnClickListener {
            SandboxPlanDialog.show(
                context = requireContext(),
                semesterCode = targetSemesterCode,
                currentPlan = activePlan,
                presetEntries = latestPresetEntries,
                planManager = planManager
            ) { newPlan ->
                if (checkAndHandleAccountChangeIfNeeded(reloadIfChanged = true)) return@show
                activePlan = newPlan
                if (latestPresetEntries.isNotEmpty() || hasAuthoritativeEmptyPresets) {
                    planManager.syncPresetCourses(
                        plan = activePlan,
                        latestPresets = latestPresetEntries,
                        studentId = effectiveBoundStudentId(),
                        allowClearAll = hasAuthoritativeEmptyPresets
                    )
                }
                rebuildCategorizedPlan()
                updateBannerAndSummary()
                notifyChildFragments()
            }
        }

        btnRefresh?.setOnClickListener {
            loadAllSandboxData(forceRefresh = true)
            (childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment)
                ?.loadLiveSelectionData(forceRefreshContext = true)
        }

        btnSubmitPreview?.setOnClickListener {
            val state = SelectionChannelStateResolver.resolveChannelState(liveSelectionContext, rules = sandboxRules)
            if (state == SelectionChannelState.OPEN_SELECTABLE || state == SelectionChannelState.PREVIEW_ONLY || state == SelectionChannelState.DROP_ONLY) {
                closeSelectionDetailMode()
            } else {
                (activity as? MainActivity)?.openCourseSelectionWeb()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (checkAndHandleAccountChangeIfNeeded(reloadIfChanged = isVisible)) {
            return
        }
        if (!isLoadingData && targetSemesterCode.isNotBlank()) {
            val latest = planManager.loadPlans(targetSemesterCode, effectiveBoundStudentId())
                .firstOrNull { it.id == activePlan.id }
            if (latest != null) {
                activePlan = latest
                rebuildCategorizedPlan()
                updateBannerAndSummary()
                notifyChildFragments()
            }
        }
    }

    fun getEffectiveCampus(): String =
        activePlan.campusOverride?.takeIf { it.isNotBlank() } ?: inferredCampus

    fun getTargetStudyTerm(): Int =
        SandboxRuleEngine.computeStudyTermOrder(studentProfile?.grade, targetSemesterCode)

    fun loadAllSandboxData(forceRefresh: Boolean) {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val sid = resolveActiveStudentId(appCtx)
        boundStudentId = sid
        needsReloadForStudentChange = false
        isLoadingData = true
        updateBannerAndSummary()
        notifyChildFragments()

        // 后台异步轻探测教务自主选课通道是否开放，不阻塞沙盘主体加载
        probeLiveSelectionStateAsync(appCtx, forceSyncCatalog = forceRefresh)
        // 远端沙盘规则后台静默热更新，避免镜像超时阻塞首屏加载
        syncRemoteRulesAsync(appCtx)

        loadDataJob?.cancel()
        loadDataJob = viewLifecycleOwner.lifecycleScope.launch {
            sandboxRules = SandboxRulesManager.getRules(appCtx)
            val cache = DataCacheManager.getInstance(appCtx)

            val profileDeferred = async(Dispatchers.IO) {
                val cached = cache.getProfile(sid)
                if (!forceRefresh && cached != null && cached.grade.isNotBlank() && cached.studentCategory.isNotBlank()) {
                    cached
                } else {
                    try {
                        JwglClient.fetchStudentProfile(sid, appCtx).also {
                            if (sid.isBlank() || resolveActiveStudentId(appCtx) == sid) {
                                cache.saveProfile(it, sid)
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        cached
                    }
                }
            }

            val targetTimetableDeferred = async(Dispatchers.IO) {
                if (!forceRefresh) {
                    val cached = cache.getTimetable(targetXnm, targetXqm, sid)
                    if (cached != null && (cached.campusName.isNotBlank() || cached.courses.any { it.jxbId.isNotBlank() })) {
                        return@async (cached to false)
                    }
                }
                val fetchedResult = JwglClient.fetchTimetable(targetXnm, targetXqm, appCtx)
                val fetched = fetchedResult.getOrNull()
                if (fetched != null) {
                    val normalized = cn.edu.usst.jwgl.data.local.GsonSafeNormalizer.normalizeTimetable(fetched)
                    if (sid.isBlank() || resolveActiveStudentId(appCtx) == sid) {
                        cache.saveTimetable(targetXnm, targetXqm, normalized, sid)
                    }
                    (normalized to true)
                } else {
                    (cache.getTimetable(targetXnm, targetXqm, sid) to false)
                }
            }

            val currentTimetableDeferred = async(Dispatchers.IO) {
                val (curXnm, curXqm) = SemesterHelper.getCurrentSemester()
                if (curXnm == targetXnm && curXqm == targetXqm) {
                    return@async null
                }
                val cached = cache.getTimetable(curXnm, curXqm, sid)
                if (!forceRefresh && cached != null && (cached.campusName.isNotBlank() || cached.courses.any { it.campusName.isNotBlank() })) {
                    return@async cached
                }
                val fetched = JwglClient.fetchTimetableStandard(curXnm, curXqm, appCtx).getOrNull()
                    ?.takeIf { it.courses.isNotEmpty() || it.campusName.isNotBlank() || it.majorCode.isNotBlank() }
                    ?: JwglClient.fetchTimetableFast(curXnm, curXqm, appCtx).getOrNull()
                if (fetched != null) {
                    val normalized = cn.edu.usst.jwgl.data.local.GsonSafeNormalizer.normalizeTimetable(fetched)
                    if (sid.isBlank() || resolveActiveStudentId(appCtx) == sid) {
                        cache.saveTimetable(curXnm, curXqm, normalized, sid)
                    }
                    normalized
                } else {
                    cached
                }
            }

            val schoolDeferred = async(Dispatchers.IO) {
                val items = LappClient.getOrFetchFullSchoolSchedule(appCtx, targetXnSpan, targetXqNum, forceRefresh)
                    .getOrNull()
                    ?: LappClient.getFullSchoolScheduleCached(appCtx, targetXnSpan, targetXqNum)?.second
                    ?: emptyList()
                MergedSchoolCourse.fromLappItems(items)
            }

            val planBundleDeferred = async(Dispatchers.IO) {
                SandboxRuleEngine.fetchFullAcademicPlan(
                    context = appCtx,
                    forceRefresh = forceRefresh,
                    rules = sandboxRules
                ).getOrNull()
            }

            studentProfile = profileDeferred.await()
            val (targetTb, targetTbFetchedOnline) = targetTimetableDeferred.await()
            val realCurTb: TimetableData? = currentTimetableDeferred.await()
            val curTb: TimetableData? = realCurTb ?: targetTb
            allSchoolCourses = schoolDeferred.await()
            var loadedBundle = planBundleDeferred.await()
            val (curXnmForSup, curXqmForSup) = SemesterHelper.getCurrentSemester()
            val curTermKeyForSup = "${curXnmForSup}_${curXqmForSup}"
            if (loadedBundle != null && loadedBundle.supplementedTerm != curTermKeyForSup) {
                val supCurTb = realCurTb ?: if (curXnmForSup == targetXnm && curXqmForSup == targetXqm) targetTb else null
                val supRes = withContext(Dispatchers.IO) {
                    val outcome = cn.edu.usst.jwgl.data.academic.AcademicInProgressSupplementer.supplementProgressWithCurrentTimetable(
                        context = appCtx,
                        progress = loadedBundle!!.progress,
                        flatCourses = loadedBundle!!.flatCourses,
                        studentGrade = studentProfile?.grade.orEmpty(),
                        currentTimetableOverride = supCurTb,
                        verifyUnloadedLeafOnline = false
                    )
                    val refreshed = loadedBundle!!.copy(
                        progress = outcome.progress,
                        flatCourses = outcome.flatCourses,
                        supplementedTerm = curTermKeyForSup
                    )
                    if (sid.isBlank() || resolveActiveStudentId(appCtx) == sid) {
                        cache.saveAcademicProgress(refreshed.progress, sid.ifBlank { null })
                        planManager.saveFullAcademicPlan(refreshed, sid.ifBlank { null })
                    }
                    refreshed
                }
                loadedBundle = supRes
            }
            fullPlanBundle = loadedBundle

            if (!isAdded || view == null || (sid.isNotBlank() && resolveActiveStudentId(appCtx) != sid)) {
                return@launch
            }

            studentMajorCode = SandboxRuleEngine.resolveStudentMajorCode(
                profile = studentProfile,
                targetTimetable = targetTb,
                currentTimetable = curTb,
                liveSelectionContext = liveSelectionContext
            )
            inferredCampus = SandboxRuleEngine.resolveStudentCampus(targetTb, curTb)
            val stdPresets = SandboxRuleEngine.groupPresetTimetableEntries(targetTb)
            presetFromStandardTimetable = stdPresets.isNotEmpty()
            val snapshotSelected = previewSnapshot
                ?.takeIf { it.isValidFor(targetSemesterCode) }
                ?.selectedCourses
                .orEmpty()
            val effectiveSelectedFallback = when {
                fallbackSelectedCourses.isNotEmpty() -> fallbackSelectedCourses
                snapshotSelected.isNotEmpty() -> snapshotSelected
                else -> emptyList()
            }
            latestPresetEntries = when {
                presetFromStandardTimetable -> stdPresets
                effectiveSelectedFallback.isNotEmpty() -> SandboxRuleEngine.buildPresetEntriesFromSelectedCourses(
                    selectedCourses = effectiveSelectedFallback,
                    schoolCourses = allSchoolCourses,
                    fallbackCampus = inferredCampus
                )
                else -> emptyList()
            }
            if (inferredCampus.isBlank() && latestPresetEntries.isNotEmpty()) {
                inferredCampus = SandboxRuleEngine.inferCampusFromEntries(latestPresetEntries)
            }
            val scopedSid = sid.ifBlank { null }
            activePlan = planManager.getOrCreateActivePlan(targetSemesterCode, studentId = scopedSid)
            val sameSemesterLiveOpen = liveSelectionContext != null &&
                liveSelectionContext!!.categories.isNotEmpty() &&
                liveSelectionContext!!.xkxnm == targetXnm &&
                liveSelectionContext!!.xkxqm == targetXqm
            val canClearStalePresets = targetTbFetchedOnline &&
                !presetFromStandardTimetable &&
                effectiveSelectedFallback.isEmpty() &&
                !sameSemesterLiveOpen
            hasAuthoritativeEmptyPresets = canClearStalePresets
            if (latestPresetEntries.isNotEmpty() || canClearStalePresets) {
                planManager.syncPresetCourses(
                    plan = activePlan,
                    latestPresets = latestPresetEntries,
                    studentId = scopedSid,
                    allowClearAll = canClearStalePresets
                )
            }

            rebuildCategorizedPlan()
            isLoadingData = false
            updateBannerAndSummary()
            notifyChildFragments()

            val activeSelCtx = liveSelectionContext
            if (!presetFromStandardTimetable &&
                activeSelCtx != null &&
                activeSelCtx.xkxnm == targetXnm &&
                activeSelCtx.xkxqm == targetXqm
            ) {
                syncSelectedPresetsFallbackAsync(appCtx, activeSelCtx, force = forceRefresh)
            }

            if (forceRefresh) {
                val safeCtx = context ?: return@launch
                Toast.makeText(
                    safeCtx,
                    "已刷新：全校 ${allSchoolCourses.size} 个教学班 · 底图 ${latestPresetEntries.size} 门",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun rebuildCategorizedPlan() {
        val bundle = fullPlanBundle ?: run {
            categorizedPlanCourses = null
            return
        }
        categorizedPlanCourses = SandboxRuleEngine.categorizePlanCourses(
            bundle = bundle,
            targetSemesterCode = targetSemesterCode,
            studentProfile = studentProfile,
            rules = sandboxRules,
            plan = activePlan,
            schoolCourses = allSchoolCourses,
            authoritativeCatalog = authoritativeCatalog
        )
    }

    fun hasLiveOrSnapshotPreview(): Boolean {
        if (liveSelectionContext?.categories?.isNotEmpty() == true) return true
        return targetSemesterCode.isNotBlank() &&
            previewSnapshot?.isValidFor(targetSemesterCode) == true
    }

    private fun buildCatalogFromSnapshot(snap: CachedSelectionPreviewSnapshot): AuthoritativeSelectionCatalog? {
        if (!snap.isUsable) return null
        val tabById = snap.categories.associateBy { it.id }
        val tabMap = linkedMapOf<SelectionCategoryTab, List<SelectionCourse>>()
        snap.coursesByTab.forEach { (tabId, list) ->
            val tab = tabById[tabId] ?: return@forEach
            tabMap[tab] = list
        }
        if (tabMap.isEmpty()) return null
        return SandboxRuleEngine.buildAuthoritativeCatalog(
            semesterCode = targetSemesterCode.ifBlank { snap.semesterCode },
            roundName = snap.roundName,
            tabCourses = tabMap,
            nowMs = snap.savedAt
        )
    }

    fun onPlanMutated() {
        if (checkAndHandleAccountChangeIfNeeded(reloadIfChanged = true)) return
        planManager.savePlan(activePlan, effectiveBoundStudentId())
        rebuildCategorizedPlan()
        updateBannerAndSummary()
        notifyChildFragments()
    }

    fun consumePendingSchoolSearchRequest(): PendingSchoolSearchRequest? {
        val req = pendingSchoolSearchRequest
        pendingSchoolSearchRequest = null
        return req
    }

    fun openSchoolSearch(
        keyword: String = "",
        moduleName: String? = null,
        switchingPreset: SandboxEntry? = null,
        moduleId: String? = null,
        targetCategory: SandboxCourseCategory? = null
    ) {
        val preferredTab = when (targetCategory) {
            SandboxCourseCategory.GENERAL_EDUCATION -> "通识"
            SandboxCourseCategory.PHYSICAL_EDUCATION -> "体育"
            SandboxCourseCategory.RETAKE_STANDALONE -> "重修"
            SandboxCourseCategory.MAJOR_FOUNDATION -> "主修"
            else -> null
        }
        openLiveSelectionWithFilter(
            keyword = keyword,
            preferredTabName = preferredTab,
            attributionFilter = moduleName
        )
    }

    fun openSwitchModeForPreset(presetEntry: SandboxEntry) {
        jumpToSwitchOrSearchInLive(presetEntry.kcdm, presetEntry.kcmc)
    }

    fun jumpToSwitchOrSearchInLive(courseId: String, courseName: String) {
        openLiveSelectionWithFilter(keyword = courseId.ifBlank { courseName })
    }

    fun jumpFromGapToLiveSelection(gap: ModuleGapProgress) {
        val targetCat = SandboxRuleEngine.resolveCategoryForGapModule(
            moduleId = gap.category.id,
            moduleName = gap.category.name,
            displayTitle = gap.displayTitle,
            bundle = fullPlanBundle,
            rules = sandboxRules
        )
        val preferredTab = when (targetCat) {
            SandboxCourseCategory.GENERAL_EDUCATION -> "通识"
            SandboxCourseCategory.PHYSICAL_EDUCATION -> "体育"
            SandboxCourseCategory.RETAKE_STANDALONE -> "重修"
            else -> "主修"
        }
        val moduleHint = gap.category.name.ifBlank { gap.displayTitle }
            .removePrefix("通识-")
            .removePrefix("通识·")
            .trim()
        val mergedFilter = if (targetCat == SandboxCourseCategory.GENERAL_EDUCATION) {
            SandboxRuleEngine.resolveMergedGeneralFilterForGap(gap, sandboxRules)
        } else {
            null
        }
        openLiveSelectionWithFilter(
            keyword = "",
            preferredTabName = preferredTab,
            attributionFilter = if (targetCat == SandboxCourseCategory.GENERAL_EDUCATION) (mergedFilter ?: moduleHint) else null
        )
    }

    fun updateLiveSelectedCourses(selected: List<SelectedCourseItem>, isOfflineSnapshot: Boolean) {
        currentLiveSelectedCourses = selected
        isLiveOfflineSnapshot = isOfflineSnapshot
        if (selected.isNotEmpty()) {
            fallbackSelectedCourses = selected
        }
        updateBannerAndSummary()
        notifyChildFragments()
    }

    fun effectiveLiveSelectedCourses(): List<SelectedCourseItem> {
        return currentLiveSelectedCourses.ifEmpty { fallbackSelectedCourses }
    }

    fun canDropLiveCourseNow(): Boolean {
        if (isLiveOfflineSnapshot) return false
        val selCtx = liveSelectionContext ?: return false
        if (selCtx.categories.isEmpty()) return false
        val state = SelectionChannelStateResolver.resolveChannelState(selCtx, rules = sandboxRules)
        return state == SelectionChannelState.OPEN_SELECTABLE || state == SelectionChannelState.DROP_ONLY
    }

    fun requestDropLiveSelectedCourse(item: SelectedCourseItem, onComplete: (() -> Unit)? = null) {
        val ctx = context ?: run {
            onComplete?.invoke()
            return
        }
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            onComplete?.invoke()
            Toast.makeText(
                ctx,
                "当前为演示预览阶段，不支持实盘选/退/换课；可在选课预览中点击其他教学班「预换」自主安排",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!canDropLiveCourseNow()) {
            onComplete?.invoke()
            Toast.makeText(ctx, "当前非开放退选时段，暂不可退选", Toast.LENGTH_SHORT).show()
            return
        }
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val res = CourseSelectionService.dropCourse(item, appCtx)
            onComplete?.invoke()
            if (!isAdded) return@launch
            res.onSuccess { op ->
                Toast.makeText(requireContext(), op.message, Toast.LENGTH_LONG).show()
                if (op.isSuccess) {
                    liveMutatedSinceOpen = true
                    val updatedList = effectiveLiveSelectedCourses().filterNot {
                        (item.jxbId.isNotBlank() && it.jxbId == item.jxbId) ||
                            (item.courseId.isNotBlank() && it.courseId == item.courseId && it.className == item.className)
                    }
                    updateLiveSelectedCourses(updatedList, isOfflineSnapshot = false)
                    (childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment)
                        ?.refreshAfterExternalMutation()
                }
            }.onFailure { err ->
                Toast.makeText(requireContext(), "退选失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun probeLiveSelectionStateAsync(
        appCtx: android.content.Context,
        forceSyncCatalog: Boolean = false
    ) {
        val sid = resolveActiveStudentId(appCtx)
        liveProbeJob?.cancel()
        liveProbeJob = viewLifecycleOwner.lifecycleScope.launch {
            val probed = withContext(Dispatchers.IO) {
                try {
                    CourseSelectionService.fetchSelectionContext(appCtx).getOrNull()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
            }
            if (!isAdded || view == null || (sid.isNotBlank() && resolveActiveStudentId(appCtx) != sid)) {
                return@launch
            }
            updateLiveSelectionContext(probed, forceSyncCatalog = forceSyncCatalog)
        }
    }

    fun updateLiveSelectionContext(
        selCtx: SelectionContext?,
        forceSyncCatalog: Boolean = false
    ) {
        liveSelectionContext = selCtx
        if (studentMajorCode.isBlank()) {
            studentMajorCode = SandboxRuleEngine.resolveStudentMajorCode(
                profile = studentProfile,
                liveSelectionContext = selCtx
            )
        }
        val ctx = context ?: return
        (activity as? MainActivity)?.onSandboxSelectionContextUpdated(selCtx)
        val state = renderLiveChannelBanner(selCtx)
        if (selCtx != null &&
            selCtx.categories.isNotEmpty() &&
            selCtx.xkxnm == targetXnm &&
            selCtx.xkxqm == targetXqm &&
            !presetFromStandardTimetable
        ) {
            syncSelectedPresetsFallbackAsync(ctx.applicationContext, selCtx, force = forceSyncCatalog)
        }
        if (selCtx != null && (state == SelectionChannelState.PREVIEW_ONLY || state == SelectionChannelState.DROP_ONLY || state == SelectionChannelState.OPEN_SELECTABLE)) {
            syncAuthoritativeCatalogAsync(ctx.applicationContext, selCtx, force = forceSyncCatalog)
        }
    }

    private fun syncRemoteRulesAsync(appCtx: android.content.Context) {
        remoteRulesSyncJob?.cancel()
        remoteRulesSyncJob = viewLifecycleOwner.lifecycleScope.launch {
            val fetched = withContext(Dispatchers.IO) {
                try {
                    SandboxRulesManager.fetchRules(appCtx).getOrNull()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
            }
            if (!isAdded || view == null || fetched == null || fetched == sandboxRules) return@launch
            sandboxRules = fetched
            rebuildCategorizedPlan()
            updateBannerAndSummary()
            notifyChildFragments()
        }
    }

    private fun syncSelectedPresetsFallbackAsync(
        appCtx: android.content.Context,
        selCtx: SelectionContext,
        force: Boolean = false
    ) {
        if (selCtx.xkxnm != targetXnm || selCtx.xkxqm != targetXqm || presetFromStandardTimetable) return
        if (!force && fallbackSelectedCourses.isNotEmpty() && latestPresetEntries.isNotEmpty()) return
        if (selectedPresetFallbackJob?.isActive == true && !force) return
        val sid = resolveActiveStudentId(appCtx)
        selectedPresetFallbackJob?.cancel()
        selectedPresetFallbackJob = viewLifecycleOwner.lifecycleScope.launch {
            val selectedRes = withContext(Dispatchers.IO) {
                try {
                    CourseSelectionService.querySelectedCourses(
                        selectionContext = selCtx,
                        context = appCtx
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            if (!isAdded || view == null || presetFromStandardTimetable) return@launch
            if (sid.isNotBlank() && resolveActiveStudentId(appCtx) != sid) return@launch
            if (selCtx.xkxnm != targetXnm || selCtx.xkxqm != targetXqm || selectedRes.isFailure) return@launch
            val selected = selectedRes.getOrNull().orEmpty()
            fallbackSelectedCourses = selected
            val scopedSid = sid.ifBlank { null }
            if (selected.isEmpty()) {
                latestPresetEntries = emptyList()
                hasAuthoritativeEmptyPresets = true
                if (targetSemesterCode.isNotBlank()) {
                    activePlan = planManager.getOrCreateActivePlan(targetSemesterCode, studentId = scopedSid)
                    if (planManager.syncPresetCourses(activePlan, emptyList(), scopedSid, allowClearAll = true)) {
                        rebuildCategorizedPlan()
                        updateBannerAndSummary()
                        notifyChildFragments()
                    }
                }
                return@launch
            }
            val generated = SandboxRuleEngine.buildPresetEntriesFromSelectedCourses(
                selectedCourses = selected,
                schoolCourses = allSchoolCourses,
                fallbackCampus = inferredCampus
            )
            if (generated.isEmpty()) return@launch
            latestPresetEntries = generated
            hasAuthoritativeEmptyPresets = false
            if (inferredCampus.isBlank()) {
                inferredCampus = SandboxRuleEngine.inferCampusFromEntries(generated)
            }
            if (targetSemesterCode.isNotBlank()) {
                activePlan = planManager.getOrCreateActivePlan(targetSemesterCode, studentId = scopedSid)
                planManager.syncPresetCourses(activePlan, generated, scopedSid)
                planManager.savePlan(activePlan, scopedSid)
                recordSnapshotSelectedCourses(selected)
                rebuildCategorizedPlan()
                updateBannerAndSummary()
                notifyChildFragments()
            }
        }
    }

    private fun renderLiveChannelBanner(selCtx: SelectionContext?): SelectionChannelState {
        val state = SelectionChannelStateResolver.resolveChannelState(selCtx, rules = sandboxRules)
        updateBannerAndSummary()
        return state
    }

    private fun cacheGeneralAffiliationsFromCourses(
        tab: SelectionCategoryTab,
        courses: List<SelectionCourse>,
        appCtx: android.content.Context?
    ) {
        val isGeneralTab = tab.id == "10" || tab.name.contains("通识")
        if (!isGeneralTab || appCtx == null) return
        courses.forEach { c ->
            val aff = c.courseTypeName.trim()
            if (aff.isNotEmpty() && aff != "通识课程") {
                CourseCatalogService.cacheAffiliation(c.courseId, aff, c.courseName, appCtx)
            }
        }
    }

    fun ingestTabCoursesIntoCatalog(tab: SelectionCategoryTab, courses: List<SelectionCourse>) {
        val ctx = context?.applicationContext ?: return
        if (checkAndHandleAccountChangeIfNeeded(reloadIfChanged = true)) return
        if (courses.isEmpty() || targetSemesterCode.isBlank()) return
        val round = liveSelectionContext?.roundName.orEmpty()
        val merged = SandboxRuleEngine.mergeTabIntoAuthoritativeCatalog(
            existing = authoritativeCatalog,
            semesterCode = targetSemesterCode,
            roundName = round,
            tab = tab,
            courses = courses
        )
        authoritativeCatalog = merged
        val sid = effectiveBoundStudentId()
        planManager.saveAuthoritativeCatalog(targetSemesterCode, merged, sid)
        cacheGeneralAffiliationsFromCourses(tab, courses, ctx)

        val selCtx = liveSelectionContext
        if (selCtx != null && selCtx.categories.isNotEmpty()) {
            val existingCoursesByTab = previewSnapshot?.coursesByTab.orEmpty().toMutableMap()
            existingCoursesByTab[tab.id] = courses
            val updatedSnap = (previewSnapshot ?: CachedSelectionPreviewSnapshot(semesterCode = targetSemesterCode)).copy(
                semesterCode = targetSemesterCode,
                xkxnm = selCtx.xkxnm,
                xkxqm = selCtx.xkxqm,
                roundName = selCtx.roundName,
                timeRange = selCtx.timeRange,
                savedAt = System.currentTimeMillis(),
                categories = selCtx.categories,
                colleges = selCtx.collegeOptions,
                attributions = selCtx.affiliationOptions,
                coursesByTab = existingCoursesByTab
            )
            previewSnapshot = updatedSnap
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                planManager.savePreviewSnapshot(updatedSnap, sid)
            }
        }
        rebuildCategorizedPlan()
        updateBannerAndSummary()
        notifyChildFragments()
    }

    fun recordSnapshotSelectedCourses(selected: List<SelectedCourseItem>) {
        val appCtx = context?.applicationContext ?: return
        val sid = resolveActiveStudentId(appCtx)
        val snap = previewSnapshot?.takeIf { it.isValidFor(targetSemesterCode) } ?: return
        if (snap.selectedCourses == selected) return
        val updated = snap.copy(selectedCourses = selected)
        previewSnapshot = updated
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            if (sid.isBlank() || resolveActiveStudentId(appCtx) == sid) {
                planManager.savePreviewSnapshot(updated, sid.ifBlank { null })
            }
        }
    }

    fun recordSnapshotClasses(courseUniqueId: String, classes: List<TeachingClass>) {
        val appCtx = context?.applicationContext ?: return
        if (courseUniqueId.isBlank() || classes.isEmpty() || targetSemesterCode.isBlank()) return
        val sid = resolveActiveStudentId(appCtx)
        val currentSnap = previewSnapshot?.takeIf { it.isValidFor(targetSemesterCode) }
        if (currentSnap != null) {
            val stripped = classes.map { tc -> if (tc.doJxbId.isNotEmpty()) tc.copy(doJxbId = "") else tc }
            val merged = currentSnap.classesByCourseId.toMutableMap()
            merged[courseUniqueId] = stripped
            previewSnapshot = currentSnap.copy(classesByCourseId = merged)
        }
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            if (sid.isBlank() || resolveActiveStudentId(appCtx) == sid) {
                planManager.mergeSnapshotClasses(targetSemesterCode, courseUniqueId, classes, sid.ifBlank { null })
            }
        }
    }

    private fun syncAuthoritativeCatalogAsync(
        appCtx: android.content.Context,
        selCtx: SelectionContext,
        force: Boolean = false
    ) {
        val cached = authoritativeCatalog
        val freshWindowMs = 30L * 60 * 1000
        val snapshotTabIds = previewSnapshot?.categories?.map { it.id }.orEmpty()
        val liveTabIds = selCtx.categories.map { it.id }
        if (!force &&
            cached != null &&
            cached.isNotEmpty &&
            cached.semesterCode == targetSemesterCode &&
            cached.roundName == selCtx.roundName &&
            previewSnapshot?.isValidFor(targetSemesterCode) == true &&
            snapshotTabIds == liveTabIds &&
            (System.currentTimeMillis() - cached.updatedAt) < freshWindowMs
        ) {
            return
        }
        if (authCatalogSyncJob?.isActive == true && !force) return
        val sid = resolveActiveStudentId(appCtx)
        authCatalogSyncJob?.cancel()
        authCatalogSyncJob = viewLifecycleOwner.lifecycleScope.launch {
            val map = withContext(Dispatchers.IO) {
                val collected = linkedMapOf<SelectionCategoryTab, List<SelectionCourse>>()
                for (tab in selCtx.categories) {
                    val res = CourseSelectionService.queryAllCoursesInTab(
                        tab = tab,
                        selectionContext = selCtx,
                        pageSize = 100,
                        maxPages = 10,
                        context = appCtx
                    )
                    val list = res.getOrNull().orEmpty()
                    if (list.isNotEmpty()) {
                        collected[tab] = list
                        cacheGeneralAffiliationsFromCourses(tab, list, appCtx)
                    }
                }
                collected
            }
            if (!isAdded || view == null || map.isEmpty()) return@launch
            if (sid.isNotBlank() && resolveActiveStudentId(appCtx) != sid) return@launch
            val nowMs = System.currentTimeMillis()
            val built = SandboxRuleEngine.buildAuthoritativeCatalog(
                semesterCode = targetSemesterCode,
                roundName = selCtx.roundName,
                tabCourses = map,
                nowMs = nowMs
            )
            authoritativeCatalog = built
            val scopedSid = sid.ifBlank { null }
            planManager.saveAuthoritativeCatalog(targetSemesterCode, built, scopedSid)

            val prevSnap = previewSnapshot?.takeIf { it.semesterCode == targetSemesterCode }
            val selectedSnapshot = fallbackSelectedCourses.ifEmpty { prevSnap?.selectedCourses.orEmpty() }
            val snapshot = CachedSelectionPreviewSnapshot(
                semesterCode = targetSemesterCode,
                xkxnm = selCtx.xkxnm,
                xkxqm = selCtx.xkxqm,
                roundName = selCtx.roundName,
                timeRange = selCtx.timeRange,
                savedAt = nowMs,
                categories = selCtx.categories,
                colleges = selCtx.collegeOptions,
                attributions = selCtx.affiliationOptions,
                coursesByTab = map.entries.associate { (tab, courses) -> tab.id to courses },
                classesByCourseId = prevSnap?.classesByCourseId.orEmpty(),
                selectedCourses = selectedSnapshot
            )
            previewSnapshot = snapshot
            withContext(Dispatchers.IO) {
                planManager.savePreviewSnapshot(snapshot, scopedSid)
            }

            rebuildCategorizedPlan()
            updateBannerAndSummary()
            renderLiveChannelBanner(selCtx)
            notifyChildFragments()
            prefetchPrioritySnapshotClassesAsync(appCtx, selCtx, map, sid)
        }
    }

    private fun prefetchPrioritySnapshotClassesAsync(
        appCtx: android.content.Context,
        selCtx: SelectionContext,
        tabCourses: Map<SelectionCategoryTab, List<SelectionCourse>>,
        sid: String
    ) {
        if (snapshotClassPrefetchJob?.isActive == true) return
        val semCode = targetSemesterCode
        val existingClasses = previewSnapshot?.classesByCourseId.orEmpty()
        val planCodes = categorizedPlanCourses?.let { cat ->
            (cat.plannedForTerm + cat.retakeOrMissed).mapNotNull { it.course.code.takeIf(String::isNotBlank) }.toSet()
        }.orEmpty()

        val targets = mutableListOf<Pair<SelectionCategoryTab, SelectionCourse>>()
        val seenIds = HashSet<String>()

        for ((tab, list) in tabCourses) {
            val isMajorTab = !tab.name.contains("通识") && !tab.name.contains("体育") && !tab.name.contains("重修")
            val isPeTab = tab.id == "05" || tab.name.contains("体育")
            val isPriorityTab = isMajorTab || isPeTab
            for (c in list) {
                if (c.courseUniqueId.isBlank() || c.courseUniqueId in existingClasses) continue
                if (!isPriorityTab && c.courseId !in planCodes) continue
                if (seenIds.add(c.courseUniqueId)) {
                    targets.add(tab to c)
                }
            }
        }
        val cappedTargets = targets.take(45)
        if (cappedTargets.isEmpty()) return

        snapshotClassPrefetchJob = viewLifecycleOwner.lifecycleScope.launch {
            val collectedUpdates = withContext(Dispatchers.IO) {
                val semaphore = Semaphore(2)
                val pairs = coroutineScope {
                    cappedTargets.map { (tab, course) ->
                        async {
                            semaphore.withPermit {
                                val res = CourseSelectionService.queryTeachingClasses(
                                    tab = tab,
                                    selectionContext = selCtx,
                                    course = course,
                                    context = appCtx,
                                    forceRefresh = false
                                ).getOrNull()
                                if (!res.isNullOrEmpty()) course.courseUniqueId to res else null
                            }
                        }
                    }.awaitAll()
                }
                val map = linkedMapOf<String, List<TeachingClass>>()
                pairs.forEach { p ->
                    if (p != null) map[p.first] = p.second
                }
                map
            }
            if (!isAdded || view == null || collectedUpdates.isEmpty()) return@launch
            if (sid.isNotBlank() && resolveActiveStudentId(appCtx) != sid) return@launch
            val mergedSnap = withContext(Dispatchers.IO) {
                planManager.mergeSnapshotClassesBatch(semCode, collectedUpdates, sid.ifBlank { null })
            }
            if (mergedSnap != null && isAdded && (sid.isBlank() || resolveActiveStudentId(appCtx) == sid)) {
                previewSnapshot = mergedSnap
            }
        }
    }

    fun getSandboxSectionKeys(): Set<String> {
        val keys = HashSet<String>()
        activePlan.entries.forEach { entry ->
            if (entry.status != EntryStatus.DROPPED && entry.status != EntryStatus.REPLACED_OUT) {
                if (entry.jxbId.isNotBlank()) keys.add(entry.jxbId)
                if (entry.bjdm.isNotBlank()) keys.add(entry.bjdm)
            }
        }
        return keys
    }

    fun findMatchingSandboxEntry(course: SelectionCourse, section: TeachingClass): SandboxEntry? {
        return activePlan.entries.firstOrNull { entry ->
            entry.status != EntryStatus.DROPPED &&
                entry.status != EntryStatus.REPLACED_OUT &&
                entry.actionType != EntryActionType.PRESET_KEEP &&
                LiveSelectionStatusResolver.matchesTeachingClass(entry, section, course)
        }
    }

    fun isSelectionSectionInSandbox(section: TeachingClass): Boolean {
        val keys = getSandboxSectionKeys()
        return (section.jxbId.isNotBlank() && section.jxbId in keys) ||
            (section.className.isNotBlank() && section.className in keys)
    }

    fun isSelectionSectionInSandbox(course: SelectionCourse, section: TeachingClass): Boolean =
        findMatchingSandboxEntry(course, section) != null

    fun bindExpandedClassesToSandboxPlan(
        course: SelectionCourse,
        tab: SelectionCategoryTab,
        classes: List<TeachingClass>
    ) {
        if (classes.isEmpty()) return
        var anyUpdated = false
        for (idx in activePlan.entries.indices) {
            val entry = activePlan.entries[idx]
            if (entry.status == EntryStatus.DROPPED ||
                entry.status == EntryStatus.REPLACED_OUT ||
                entry.actionType == EntryActionType.PRESET_KEEP
            ) {
                continue
            }
            if (!LiveSelectionStatusResolver.matchesCourse(entry, course)) continue
            val needsBind = entry.jxbId.isBlank() ||
                entry.kchId.isBlank() ||
                entry.categoryId.isBlank() ||
                (entry.bjdm.isBlank() && classes.any { it.className.isNotBlank() })
            if (!needsBind) continue

            val matchedList = classes.filter {
                LiveSelectionStatusResolver.matchesTeachingClass(entry, it, course)
            }
            if (matchedList.size != 1) continue
            val tc = matchedList.first()
            val updated = entry.copy(
                jxbId = entry.jxbId.ifBlank { tc.jxbId },
                kchId = course.courseUniqueId.ifBlank { entry.kchId },
                categoryId = tab.id.ifBlank { entry.categoryId },
                bjdm = entry.bjdm.ifBlank { tc.className },
                capacity = if (tc.capacity > 0) tc.capacity else entry.capacity,
                selectedCount = if (tc.capacity > 0) tc.selectedCount else entry.selectedCount
            ).apply {
                status = entry.status
                submitResult = entry.submitResult
            }
            if (updated != entry) {
                activePlan.entries[idx] = updated
                anyUpdated = true
            }
        }
        if (anyUpdated) {
            planManager.savePlan(activePlan, effectiveBoundStudentId())
            (childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment)
                ?.refreshSandboxPlanState()
        }
    }

    fun addSelectionCourseToSandbox(
        course: SelectionCourse,
        section: TeachingClass,
        tab: SelectionCategoryTab
    ): Boolean {
        if (isSelectionSectionInSandbox(course, section)) return false
        val nextPriority = (activePlan.pendingActionEntries().maxOfOrNull { it.priority } ?: 0) + 1
        val leafCategories = SandboxRuleEngine.collectLeafCreditCategories(
            fullPlanBundle?.progress?.categories.orEmpty()
        )
        val matchedNodeId = SandboxRuleEngine.matchGapModuleForCourse(
            kcdm = course.courseId,
            kcmc = course.courseName,
            subModule = course.attribution.ifBlank { course.courseTypeName }.ifBlank { tab.name },
            academicCourses = fullPlanBundle?.flatCourses.orEmpty(),
            leafCategories = leafCategories,
            coursesByCategory = fullPlanBundle?.progress?.coursesByCategory.orEmpty(),
            rules = sandboxRules,
            college = section.collegeName.ifBlank { course.collegeName },
            tabId = tab.id,
            tabName = tab.name
        )?.id.orEmpty()
        val preset = activePlan.entries.firstOrNull {
            it.actionType == EntryActionType.PRESET_KEEP &&
                it.status != EntryStatus.DROPPED &&
                course.courseId.isNotBlank() &&
                it.kcdm == course.courseId
        }
        if (preset != null) {
            val targetId = preset.jxbId.ifBlank { preset.effectiveKey }
            activePlan.entries.removeAll {
                it.actionType == EntryActionType.SWITCH &&
                    (it.replaceTargetJxbId == targetId || it.replaceTargetBjdm == preset.bjdm)
            }
            preset.status = EntryStatus.REPLACED_OUT
            activePlan.entries.add(
                SandboxEntry.fromSelectionCourse(
                    course = course,
                    section = section,
                    tab = tab,
                    actionType = EntryActionType.SWITCH,
                    replaceTargetJxbId = targetId,
                    replaceTargetBjdm = preset.bjdm,
                    replaceTargetCourseName = preset.kcmc,
                    priority = nextPriority,
                    categoryNodeId = matchedNodeId
                )
            )
        } else {
            val existingSameCourseAdds = activePlan.entries.filter {
                it.status != EntryStatus.DROPPED &&
                    it.status != EntryStatus.REPLACED_OUT &&
                    it.actionType == EntryActionType.ADD &&
                    LiveSelectionStatusResolver.matchesCourse(it, course)
            }
            val inheritedPriority = existingSameCourseAdds.minOfOrNull { it.priority } ?: nextPriority
            if (existingSameCourseAdds.isNotEmpty()) {
                val removeIds = existingSameCourseAdds.map { it.id }.toSet()
                activePlan.entries.removeAll { it.id in removeIds }
            }
            activePlan.entries.add(
                SandboxEntry.fromSelectionCourse(
                    course = course,
                    section = section,
                    tab = tab,
                    actionType = EntryActionType.ADD,
                    priority = inheritedPriority,
                    categoryNodeId = matchedNodeId
                )
            )
        }
        onPlanMutated()
        return true
    }

    fun removeSelectionCourseFromSandbox(section: TeachingClass): Boolean {
        val existing = activePlan.entries.firstOrNull {
            it.status != EntryStatus.DROPPED &&
                it.status != EntryStatus.REPLACED_OUT &&
                it.actionType != EntryActionType.PRESET_KEEP &&
                ((section.jxbId.isNotBlank() && it.jxbId == section.jxbId) ||
                    (section.className.isNotBlank() && it.bjdm == section.className))
        } ?: return false
        if (existing.actionType == EntryActionType.SWITCH) {
            SandboxRuleEngine.revertPresetSwitch(activePlan, existing)
        } else {
            activePlan.entries.removeAll { it.id == existing.id }
        }
        onPlanMutated()
        return true
    }

    fun removeSelectionCourseFromSandbox(course: SelectionCourse, section: TeachingClass): Boolean {
        val existing = findMatchingSandboxEntry(course, section) ?: return false
        if (existing.actionType == EntryActionType.SWITCH) {
            SandboxRuleEngine.revertPresetSwitch(activePlan, existing)
        } else {
            activePlan.entries.removeAll { it.id == existing.id }
        }
        onPlanMutated()
        return true
    }

    fun consumePendingLiveJumpFilter(): LiveSelectionFragment.PendingJumpFilter? {
        val pending = pendingLiveJumpFilter
        pendingLiveJumpFilter = null
        return pending
    }

    fun openLiveSelectionWithFilter(
        keyword: String = "",
        preferredTabId: String? = null,
        preferredTabName: String? = null,
        attributionFilter: String? = null
    ) {
        val filter = LiveSelectionFragment.PendingJumpFilter(
            keyword = keyword,
            preferredTabId = preferredTabId,
            preferredTabName = preferredTabName,
            attributionFilter = attributionFilter
        )
        pendingLiveJumpFilter = filter
        isDetailModeActive = false
        switchSandboxModeContainers(showLive = true, animate = true)
        ensureLivePrimaryMounted(forceReload = false)
        val liveFrag = childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment
        if (liveFrag != null && liveFrag.view != null) {
            pendingLiveJumpFilter = null
            liveFrag.applyJumpFilter(filter)
        }
    }

    private fun ensureLivePrimaryMounted(forceReload: Boolean) {
        if (!isAdded || view == null) return
        val existing = childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment
        if (existing == null) {
            if (!childFragmentManager.isStateSaved) {
                childFragmentManager.beginTransaction()
                    .replace(R.id.containerSandboxLiveMode, LiveSelectionFragment.newInstance(), "LiveSelectionFragment")
                    .commitNowAllowingStateLoss()
            } else {
                childFragmentManager.beginTransaction()
                    .replace(R.id.containerSandboxLiveMode, LiveSelectionFragment.newInstance(), "LiveSelectionFragment")
                    .commitAllowingStateLoss()
            }
        } else if (forceReload) {
            existing.loadLiveSelectionData(forceRefreshContext = false)
        }
    }

    fun openLiveSelectionMode(initialContext: SelectionContext? = null) {
        if (initialContext != null) {
            liveSelectionContext = initialContext
        }
        if (view == null || llSandboxModeContainer == null) {
            pendingOpenLiveOnReady = true
            pendingLiveInitContext = initialContext
            return
        }
        isDetailModeActive = false
        switchSandboxModeContainers(showLive = true, animate = true)
        ensureLivePrimaryMounted(forceReload = true)
    }

    fun requestOpenSelectionDetailTab(tabIndex: Int) {
        if (view == null || llSandboxModeContainer == null) {
            pendingDetailTabOnReady = tabIndex
            return
        }
        openSelectionDetailMode(tabIndex)
    }

    fun openSelectionDetailMode(initialTab: Int = 0) {
        if (view == null || llSandboxModeContainer == null) return
        val maxIdx = ((viewPager?.adapter?.itemCount ?: 3) - 1).coerceAtLeast(0)
        isDetailModeActive = true
        switchSandboxModeContainers(showLive = false, animate = true)
        viewPager?.setCurrentItem(initialTab.coerceIn(0, maxIdx), false)
        applyBottomBarInsetPadding()
        updateBannerAndSummary()
        notifyChildFragments()
    }

    private fun switchSandboxModeContainers(showLive: Boolean, animate: Boolean) {
        val live = containerLiveMode ?: return
        val detail = llSandboxModeContainer ?: return
        val incoming = if (showLive) live else detail
        val outgoing = if (showLive) detail else live
        val shouldAnimate = animate &&
            outgoing.isLaidOut &&
            outgoing.visibility == View.VISIBLE &&
            incoming.visibility != View.VISIBLE
        if (shouldAnimate) {
            MotionHelper.transitionContainers(
                outgoing = outgoing,
                incoming = incoming,
                style = if (showLive) MotionHelper.TransitionStyle.SLIDE_BACK else MotionHelper.TransitionStyle.SLIDE_FORWARD
            )
        } else {
            MotionHelper.resetAndHide(outgoing)
            MotionHelper.resetAndShow(incoming)
        }
    }

    fun closeSelectionDetailMode() {
        isDetailModeActive = false
        llSandboxModeContainer?.visibility = View.GONE
        containerLiveMode?.visibility = View.VISIBLE
        val liveFrag = childFragmentManager.findFragmentByTag("LiveSelectionFragment") as? LiveSelectionFragment
        if (liveMutatedSinceOpen) {
            liveMutatedSinceOpen = false
            liveFrag?.refreshAfterExternalMutation()
        } else {
            liveFrag?.refreshSandboxPlanState()
        }
    }

    fun showSandboxHome() {
        pendingOpenLiveOnReady = false
        pendingLiveInitContext = null
        closeSelectionDetailMode()
    }

    fun closeLiveSelectionMode() {
        val act = activity as? MainActivity ?: return
        if (act.isBottomBarModeActive()) {
            act.switchTab(MainActivity.MainTab.MORE_FEATURES)
        } else {
            act.openNavDrawer()
        }
    }

    fun onLiveSelectionMutated() {
        liveMutatedSinceOpen = true
    }

    fun handleBackPressed(): Boolean {
        if (isDetailModeActive) {
            closeSelectionDetailMode()
            return true
        }
        return false
    }

    private fun updateBannerAndSummary() {
        val ctx = context
        tvActivePlanName?.text = activePlan.name
        val (maxCredits, _) = SandboxRuleEngine.resolveCreditLimit(studentProfile, studentMajorCode, sandboxRules)
        val roundPart = liveSelectionContext?.roundName?.takeIf { it.isNotBlank() }
            ?: previewSnapshot?.roundName?.takeIf { it.isNotBlank() }
            ?: "选课规划"
        val limitPart = if (maxCredits != null) " · 上限 ${"%.0f".format(maxCredits)} 分" else ""
        tvContextMeta?.text = "$roundPart · $targetSemesterCode$limitPart"

        val summary = LiveSelectionStatusResolver.computeSelectionSummary(
            selectedCourses = effectiveLiveSelectedCourses(),
            planEntries = activePlan.entries,
            maxCredits = maxCredits
        )
        val maxText = if (summary.maxCredits != null) "/${"%.0f".format(summary.maxCredits)}" else ""
        tvSummaryLine?.text = buildString {
            append("预计 ${"%.1f".format(summary.projectedTotalCredits)}${maxText}分")
            append(" · 预选 ${summary.preselectCount}")
            if (summary.preswitchCount > 0) append(" · 预换 ${summary.preswitchCount}")
        }
        if (ctx != null) {
            tvSummaryLine?.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (summary.isOverCreditLimit) R.color.grade_red_text else R.color.text_primary
                )
            )
            val state = SelectionChannelStateResolver.resolveChannelState(liveSelectionContext, rules = sandboxRules)
            btnSubmitPreview?.visibility = View.VISIBLE
            btnSubmitPreview?.text = when (state) {
                SelectionChannelState.PREVIEW_ONLY -> "返回选课预览"
                SelectionChannelState.OPEN_SELECTABLE,
                SelectionChannelState.DROP_ONLY -> "返回手动选课"
                else -> "官方选课网页"
            }
        }
    }

    private fun notifyChildFragments() {
        childFragmentManager.fragments.forEach { frag ->
            when (frag) {
                is SandboxPreviewFragment -> frag.refreshFromHost()
                is SandboxListFragment -> frag.refreshFromHost()
                is SandboxGapFragment -> frag.refreshFromHost()
                is LiveSelectionFragment -> frag.refreshSandboxPlanState()
            }
        }
    }
}

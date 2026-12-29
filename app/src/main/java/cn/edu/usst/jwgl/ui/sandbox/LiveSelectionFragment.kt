package cn.edu.usst.jwgl.ui.sandbox

import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.model.CachedSelectionPreviewSnapshot
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.SelectionFilterCriteria
import cn.edu.usst.jwgl.data.model.SelectionFilterOption
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.network.CourseCatalogService
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import cn.edu.usst.jwgl.data.sandbox.LiveSelectionStatusResolver
import cn.edu.usst.jwgl.data.sandbox.ClassSwitchGuard
import cn.edu.usst.jwgl.data.sandbox.ManualClassSwitchExecutor
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import cn.edu.usst.jwgl.data.sandbox.SelectionChannelStateResolver
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.util.TabletLayoutHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/**
 * 实时自主选课模式（独立隔离于沙盘规划草案，直连 N253512 实时查余量、选课、退选与安全换班）
 */
class LiveSelectionFragment : Fragment() {

    private var headerRow: LinearLayout? = null
    private var btnBackToSandbox: ImageView? = null
    private var tvRoundMeta: TextView? = null
    private var btnRefresh: ImageView? = null
    private var etKeyword: EditText? = null
    private var btnClearKeyword: ImageView? = null
    private var chipSeatsOnly: TextView? = null
    private var btnToggleFilters: LinearLayout? = null
    private var tvFilterLabel: TextView? = null
    private var ivFilterChevron: ImageView? = null
    private var cgFilters: ChipGroup? = null
    private var chipCollege: Chip? = null
    private var chipWeekday: Chip? = null
    private var chipTimeSlot: Chip? = null
    private var chipReset: Chip? = null
    private var tabCategories: TabLayout? = null
    private var hsvSubModules: HorizontalScrollView? = null
    private var cgSubModules: ChipGroup? = null
    private var srlCourses: SwipeRefreshLayout? = null
    private var rvCourses: RecyclerView? = null
    private var llLoading: LinearLayout? = null
    private var llEmpty: LinearLayout? = null
    private var tvEmptyTitle: TextView? = null
    private var tvEmptyDesc: TextView? = null
    private var btnEmptyRetry: MaterialButton? = null
    private var btnEmptyReturn: MaterialButton? = null
    private var llBottomBar: LinearLayout? = null
    private var tvBottomCredits: TextView? = null
    private var tvBottomCounts: TextView? = null
    private var btnOpenDetails: MaterialButton? = null

    private lateinit var courseAdapter: LiveSelectionCourseAdapter
    private var selectionContext: SelectionContext? = null
    private var selectedCourses: List<SelectedCourseItem> = emptyList()
    private val tabCoursesCache = mutableMapOf<String, List<SelectionCourse>>()
    private var serverFilteredCourses: List<SelectionCourse>? = null
    private var filterCriteria = SelectionFilterCriteria()
    private var filtersExpanded = false
    private var isOfflineSnapshotMode = false
    private var activeSnapshot: CachedSelectionPreviewSnapshot? = null
    private var pendingJumpFilter: PendingJumpFilter? = null
    private var pendingSubModuleHint: String? = null
    private var lastNavInsetBottom: Int = 0

    data class PendingJumpFilter(
        val keyword: String = "",
        val preferredTabId: String? = null,
        val preferredTabName: String? = null,
        val attributionFilter: String? = null
    )

    private val searchHandler = Handler(Looper.getMainLooper())
    private val searchRunnable = Runnable { refreshVisibleList() }
    private var isProgrammaticTabBuild = false
    private var suppressSubModuleSelection = false
    private var prefetchJob: Job? = null
    private var serverFilterJob: Job? = null

    companion object {
        fun newInstance(): LiveSelectionFragment = LiveSelectionFragment()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox_live, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        headerRow = view.findViewById(R.id.headerLiveSelectionRow)
        btnBackToSandbox = view.findViewById(R.id.btnLiveBackToSandbox)
        tvRoundMeta = view.findViewById(R.id.tvLiveRoundMeta)
        btnRefresh = view.findViewById(R.id.btnRefreshLiveContext)
        etKeyword = view.findViewById(R.id.etLiveKeyword)
        btnClearKeyword = view.findViewById(R.id.btnClearLiveKeyword)
        chipSeatsOnly = view.findViewById(R.id.chipLiveSeatsOnly)
        btnToggleFilters = view.findViewById(R.id.btnToggleLiveFilters)
        tvFilterLabel = view.findViewById(R.id.tvLiveFilterLabel)
        ivFilterChevron = view.findViewById(R.id.ivLiveFilterChevron)
        cgFilters = view.findViewById(R.id.cgLiveFilters)
        chipCollege = view.findViewById(R.id.chipLiveCollege)
        chipWeekday = view.findViewById(R.id.chipLiveWeekday)
        chipTimeSlot = view.findViewById(R.id.chipLiveTimeSlot)
        chipReset = view.findViewById(R.id.chipLiveReset)
        tabCategories = view.findViewById(R.id.tabLayoutLiveCategories)
        hsvSubModules = view.findViewById(R.id.hsvLiveSubModules)
        cgSubModules = view.findViewById(R.id.cgLiveSubModules)
        srlCourses = view.findViewById(R.id.srlLiveCourses)
        rvCourses = view.findViewById(R.id.rvLiveCourses)
        llLoading = view.findViewById(R.id.llLiveLoading)
        llEmpty = view.findViewById(R.id.llLiveEmpty)
        tvEmptyTitle = view.findViewById(R.id.tvLiveEmptyTitle)
        tvEmptyDesc = view.findViewById(R.id.tvLiveEmptyDesc)
        btnEmptyRetry = view.findViewById(R.id.btnLiveEmptyRetry)
        btnEmptyReturn = view.findViewById(R.id.btnLiveEmptyReturn)
        llBottomBar = view.findViewById(R.id.llLiveBottomBar)
        tvBottomCredits = view.findViewById(R.id.tvLiveBottomCredits)
        tvBottomCounts = view.findViewById(R.id.tvLiveBottomCounts)
        btnOpenDetails = view.findViewById(R.id.btnLiveOpenDetails)

        setupWindowInsets(view)
        setupNavigationButton()
        setupAdapter()
        setupListeners()
        updateFilterBadges()
        updateBottomSummaryBar()
        pendingJumpFilter = (parentFragment as? SandboxFragment)?.consumePendingLiveJumpFilter()
        loadLiveSelectionData(forceRefreshContext = false)
    }

    override fun onDestroyView() {
        searchHandler.removeCallbacks(searchRunnable)
        prefetchJob?.cancel()
        prefetchJob = null
        serverFilterJob?.cancel()
        serverFilterJob = null
        super.onDestroyView()
    }

    private fun setupWindowInsets(root: View) {
        val density = resources.displayMetrics.density
        val mainAct = activity as? MainActivity
        val statusTopPad = mainAct?.getStatusTopPad() ?: (32 * density).toInt()
        headerRow?.setPadding(
            headerRow?.paddingLeft ?: 0,
            statusTopPad,
            headerRow?.paddingRight ?: 0,
            (6 * density).toInt()
        )
        applyBottomBarInsetPadding()
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            lastNavInsetBottom = navBars.bottom
            headerRow?.setPadding(
                headerRow?.paddingLeft ?: 0,
                statusBars.top + (4 * density).toInt(),
                headerRow?.paddingRight ?: 0,
                (6 * density).toInt()
            )
            rvCourses?.setPadding(
                rvCourses?.paddingLeft ?: 0,
                rvCourses?.paddingTop ?: 0,
                rvCourses?.paddingRight ?: 0,
                (16 * density).toInt()
            )
            applyBottomBarInsetPadding()
            insets
        }
    }

    fun applyBottomBarInsetPadding() {
        val bar = llBottomBar ?: return
        val density = resources.displayMetrics.density
        val mainAct = activity as? MainActivity
        val safeNavBottom = maxOf(lastNavInsetBottom, mainAct?.getBottomInset() ?: 0)
        val extraBottom = (safeNavBottom + (4 * density).toInt()).coerceAtLeast((8 * density).toInt())
        bar.setPadding(bar.paddingLeft, bar.paddingTop, bar.paddingRight, extraBottom)
    }

    private fun setupNavigationButton() {
        val mainAct = activity as? MainActivity
        val isPad = TabletLayoutHelper.isTabletLandscape(requireContext())
        if (isPad) {
            btnBackToSandbox?.visibility = View.GONE
        } else {
            btnBackToSandbox?.visibility = View.VISIBLE
            val isBottomMode = mainAct?.isBottomBarModeActive() ?: true
            btnBackToSandbox?.setImageResource(if (isBottomMode) R.drawable.ic_arrow_back else R.drawable.ic_menu)
        }
    }

    private fun setupAdapter() {
        courseAdapter = LiveSelectionCourseAdapter(
            onFetchClasses = { course, force, callback ->
                fetchClassesForCourse(course, force, callback)
            },
            onSelectClass = { course, tc -> confirmAndSelect(course, tc) },
            onDropClass = { course, _, selected -> confirmAndDrop(course, selected) },
            onSwitchClass = { course, newTc, oldSelected -> confirmAndSafeSwitch(course, newTc, oldSelected) },
            onAddToSandbox = { course, tc -> handleAddToSandboxFromPreview(course, tc) }
        )
        courseAdapter.onVisibleCountChanged = { count ->
            if (isAdded && selectionContext?.categories?.isNotEmpty() == true && llLoading?.visibility != View.VISIBLE) {
                if (count == 0) {
                    showEmptyState("未找到匹配开课", "可缩短关键词、关闭余量筛选或下拉刷新当前分类")
                } else {
                    llEmpty?.visibility = View.GONE
                    srlCourses?.visibility = View.VISIBLE
                }
            }
        }
        rvCourses?.layoutManager = LinearLayoutManager(requireContext())
        rvCourses?.adapter = courseAdapter
    }

    private fun setupListeners() {
        btnBackToSandbox?.setOnClickListener {
            val act = activity as? MainActivity ?: return@setOnClickListener
            if (act.isBottomBarModeActive()) {
                act.switchTab(MainActivity.MainTab.MORE_FEATURES)
            } else {
                act.openNavDrawer()
            }
        }
        btnEmptyReturn?.setOnClickListener {
            (activity as? MainActivity)?.switchTab(MainActivity.MainTab.COURSE_SEARCH)
        }
        btnEmptyRetry?.setOnClickListener {
            loadLiveSelectionData(forceRefreshContext = true)
        }
        btnRefresh?.setOnClickListener {
            loadLiveSelectionData(forceRefreshContext = true)
        }
        btnOpenDetails?.setOnClickListener {
            (parentFragment as? SandboxFragment)?.openSelectionDetailMode(initialTab = 0)
        }
        srlCourses?.setOnRefreshListener {
            if (isOfflineSnapshotMode) {
                loadLiveSelectionData(forceRefreshContext = true)
            } else {
                val tab = currentCategoryTab()
                if (tab != null) {
                    loadTabCourses(tab, forceRefresh = true)
                } else {
                    loadLiveSelectionData(forceRefreshContext = true)
                }
            }
        }

        etKeyword?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                btnClearKeyword?.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                searchHandler.removeCallbacks(searchRunnable)
                searchHandler.postDelayed(searchRunnable, 150L)
            }
        })
        etKeyword?.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchHandler.removeCallbacks(searchRunnable)
                val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                refreshVisibleList()
                true
            } else false
        }
        btnClearKeyword?.setOnClickListener {
            etKeyword?.setText("")
            refreshVisibleList()
        }

        chipSeatsOnly?.setOnClickListener {
            filterCriteria = filterCriteria.copy(onlyAvailableSeats = !filterCriteria.onlyAvailableSeats)
            updateFilterBadges()
            triggerPrefetchIfClassFilterActive()
            refreshVisibleList()
        }

        btnToggleFilters?.setOnClickListener {
            filtersExpanded = !filtersExpanded
            cgFilters?.visibility = if (filtersExpanded) View.VISIBLE else View.GONE
            updateFilterBadges()
        }

        chipCollege?.setOnClickListener { showCollegePicker() }
        chipCollege?.setOnCloseIconClickListener { showCollegePicker() }

        val openWeekdayPicker = {
            val days = listOf("全部星期" to "", "周一" to "周一", "周二" to "周二", "周三" to "周三", "周四" to "周四", "周五" to "周五", "周六" to "周六", "周日" to "周日")
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("按星期筛选")
                .setItems(days.map { it.first }.toTypedArray()) { _, which ->
                    val valStr = days[which].second
                    filterCriteria = filterCriteria.copy(weekday = valStr)
                    chipWeekday?.text = if (valStr.isEmpty()) "星期: 全部" else valStr
                    updateFilterBadges()
                    triggerPrefetchIfClassFilterActive()
                    refreshVisibleList()
                }
                .show()
        }
        chipWeekday?.setOnClickListener { openWeekdayPicker() }
        chipWeekday?.setOnCloseIconClickListener { openWeekdayPicker() }

        val openTimeSlotPicker = {
            val slots = listOf("全部时段" to "", "上午" to "上午", "下午" to "下午", "晚上" to "晚上", "第1-2节" to "第1-2节", "第3-5节" to "第3-5节", "第6-8节" to "第6-8节", "第11-13节" to "第11-13节")
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("按时段筛选")
                .setItems(slots.map { it.first }.toTypedArray()) { _, which ->
                    val valStr = slots[which].second
                    filterCriteria = filterCriteria.copy(timeSlot = valStr)
                    chipTimeSlot?.text = if (valStr.isEmpty()) "时段: 全部" else valStr
                    updateFilterBadges()
                    triggerPrefetchIfClassFilterActive()
                    refreshVisibleList()
                }
                .show()
        }
        chipTimeSlot?.setOnClickListener { openTimeSlotPicker() }
        chipTimeSlot?.setOnCloseIconClickListener { openTimeSlotPicker() }

        chipReset?.setOnClickListener {
            serverFilterJob?.cancel()
            serverFilteredCourses = null
            pendingSubModuleHint = null
            filterCriteria = SelectionFilterCriteria()
            chipCollege?.text = "学院: 全部"
            chipWeekday?.text = "星期: 全部"
            chipTimeSlot?.text = "时段: 全部"
            currentCategoryTab()?.let { rebuildSubModuleChips(it, tabCoursesCache[it.id].orEmpty()) }
            updateFilterBadges()
            refreshVisibleList()
        }

        tabCategories?.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                if (isProgrammaticTabBuild) return
                val cat = selectionContext?.categories?.getOrNull(tab?.position ?: -1) ?: return
                serverFilterJob?.cancel()
                serverFilteredCourses = null
                pendingSubModuleHint = null
                filterCriteria = filterCriteria.copy(nature = "", attribution = "")
                updateFilterBadges()
                val cached = tabCoursesCache[cat.id]
                if (cached != null) {
                    rebuildSubModuleChips(cat, cached)
                    refreshVisibleList()
                    maybeFetchServerFilteredFallback()
                } else {
                    hsvSubModules?.visibility = View.GONE
                    loadTabCourses(cat, forceRefresh = false)
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    fun loadLiveSelectionData(forceRefreshContext: Boolean) {
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val host = parentFragment as? SandboxFragment

        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            srlCourses?.isEnabled = true
        }
        llLoading?.visibility = View.VISIBLE
        llEmpty?.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val cachedCtx = if (!forceRefreshContext) host?.liveSelectionContext else null
            val ctxRes = if (cachedCtx != null && cachedCtx.categories.isNotEmpty()) {
                Result.success(cachedCtx)
            } else {
                CourseSelectionService.fetchSelectionContext(appCtx)
            }

            if (!isAdded) return@launch
            llLoading?.visibility = View.GONE
            srlCourses?.isRefreshing = false

            if (ctxRes.isFailure) {
                val fallbackSnap = host?.previewSnapshot?.takeIf { it.isValidFor(host.targetSemesterCode) }
                if (fallbackSnap != null) {
                    enterOfflineSnapshotMode(fallbackSnap, reasonNote = "实时连接异常，点右上角重试")
                    return@launch
                }
                tvRoundMeta?.text = "未连接或登录失效"
                showEmptyState(
                    "暂无法进入实时选课",
                    ctxRes.exceptionOrNull()?.message ?: "教务选课入口未开放或会话异常"
                )
                return@launch
            }

            val selCtx = ctxRes.getOrThrow()
            selectionContext = selCtx
            host?.updateLiveSelectionContext(selCtx)

            if (selCtx.categories.isEmpty()) {
                val fallbackSnap = host?.previewSnapshot?.takeIf { it.isValidFor(host.targetSemesterCode) }
                if (fallbackSnap != null) {
                    enterOfflineSnapshotMode(fallbackSnap, reasonNote = "预览已关，仅可查看与预选")
                    return@launch
                }
                tvRoundMeta?.text = selCtx.roundName.ifBlank { "当前非选课期" }
                host?.updateLiveSelectedCourses(emptyList(), isOfflineSnapshot = false)
                updateBottomSummaryBar()
                showEmptyState(
                    "选课预览通道暂未开放",
                    "当前未到选课预览或正式选课时间（${selCtx.roundName.ifBlank { "未开放" }}）。\n教务开放预览后将自动同步可选池；底部「查看详情」仍可随时查看学分缺口与历史方案。"
                )
                return@launch
            }

            isOfflineSnapshotMode = false
            activeSnapshot = null

            val channelState = SelectionChannelStateResolver.resolveChannelState(selCtx, rules = host?.sandboxRules)
            val roundText = selCtx.roundName.ifBlank { "自主选课" }
            val rangeText = if (selCtx.timeRange.isNotBlank()) " · ${selCtx.timeRange}" else ""
            val modePrefix = when (channelState) {
                SelectionChannelState.PREVIEW_ONLY -> "预览只读 · "
                SelectionChannelState.DROP_ONLY -> "只退不选 · "
                else -> ""
            }
            tvRoundMeta?.text = "$modePrefix$roundText$rangeText"

            buildCategoryTabs(selCtx.categories)
            if (forceRefreshContext) {
                tabCoursesCache.clear()
                CourseSelectionService.clearClassesCache()
                courseAdapter.invalidateAndCollapseAll()
            }

            val guard = ClassSwitchGuard.forAccount(appCtx, AuthPreferences.currentStudentId(appCtx), selCtx)
            val (selectedResult, recovery) = withContext(Dispatchers.IO) {
                guard.readSelected { CourseSelectionService.querySelectedCourses(selCtx, context = appCtx) }
            }
            if (!isAdded) return@launch
            if (recovery != null) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("核对上次换班结果")
                    .setMessage(recovery)
                    .setPositiveButton("知道了") { _, _ -> if (selectedResult.isSuccess) guard.acknowledge() }
                    .show()
            }
            selectedCourses = selectedResult.getOrDefault(emptyList())
            host?.recordSnapshotSelectedCourses(selectedCourses)
            host?.updateLiveSelectedCourses(selectedCourses, isOfflineSnapshot = false)
            updateBottomSummaryBar()

            val jump = pendingJumpFilter
            pendingJumpFilter = null
            if (jump != null) {
                applyJumpFilter(jump)
            } else {
                val activeTab = currentCategoryTab() ?: selCtx.categories.first()
                loadTabCourses(activeTab, forceRefresh = forceRefreshContext)
            }
        }
    }

    private fun buildCategoryTabs(categories: List<SelectionCategoryTab>) {
        val tabs = tabCategories ?: return
        isProgrammaticTabBuild = true
        tabs.removeAllTabs()
        categories.forEach { cat ->
            tabs.addTab(tabs.newTab().setText(cat.name))
        }
        tabs.getTabAt(0)?.select()
        isProgrammaticTabBuild = false
    }

    private fun currentCategoryTab(): SelectionCategoryTab? {
        val cats = selectionContext?.categories ?: return null
        val pos = tabCategories?.selectedTabPosition ?: 0
        return cats.getOrNull(pos) ?: cats.firstOrNull()
    }

    private fun enterOfflineSnapshotMode(
        snap: CachedSelectionPreviewSnapshot,
        reasonNote: String = "预览已关，仅可查看与预选"
    ) {
        isOfflineSnapshotMode = true
        activeSnapshot = snap
        selectionContext = snap.toOfflineSelectionContext()
        selectedCourses = snap.selectedCourses
        serverFilteredCourses = null
        tabCoursesCache.clear()
        snap.coursesByTab.forEach { (tabId, list) ->
            tabCoursesCache[tabId] = enrichCoursesFromHost(list)
        }
        val stamp = SelectionChannelStateResolver.formatShortDateTime(snap.savedAt)
        tvRoundMeta?.text = "离线快照 · 采自 $stamp（$reasonNote）"
        (parentFragment as? SandboxFragment)?.updateLiveSelectedCourses(selectedCourses, isOfflineSnapshot = true)
        updateBottomSummaryBar()
        buildCategoryTabs(snap.categories)

        val jump = pendingJumpFilter
        pendingJumpFilter = null
        if (jump != null) {
            applyJumpFilter(jump)
        } else {
            val activeTab = currentCategoryTab() ?: snap.categories.firstOrNull() ?: return
            val cachedList = tabCoursesCache[activeTab.id].orEmpty()
            rebuildSubModuleChips(activeTab, cachedList)
            refreshVisibleList()
        }
    }

    fun applyJumpFilter(filter: PendingJumpFilter) {
        if (!isAdded || view == null || selectionContext?.categories?.isEmpty() != false) {
            pendingJumpFilter = filter
            return
        }
        val cats = selectionContext?.categories.orEmpty()
        var targetIndex = -1
        if (!filter.preferredTabId.isNullOrBlank()) {
            targetIndex = cats.indexOfFirst { it.id == filter.preferredTabId }
        }
        if (targetIndex < 0 && !filter.preferredTabName.isNullOrBlank()) {
            val hint = filter.preferredTabName.trim()
            targetIndex = when {
                hint.contains("主修") -> cats.indexOfFirst {
                    !it.name.contains("通识") && !it.name.contains("体育") && !it.name.contains("重修")
                }
                else -> cats.indexOfFirst { it.name.contains(hint, ignoreCase = true) }
            }
        }
        if (targetIndex < 0) {
            targetIndex = (tabCategories?.selectedTabPosition ?: 0).coerceIn(0, (cats.size - 1).coerceAtLeast(0))
        }
        val targetTab = cats.getOrNull(targetIndex) ?: return

        isProgrammaticTabBuild = true
        tabCategories?.getTabAt(targetIndex)?.select()
        isProgrammaticTabBuild = false

        serverFilterJob?.cancel()
        serverFilteredCourses = null

        etKeyword?.setText(filter.keyword)
        etKeyword?.setSelection(filter.keyword.length)
        btnClearKeyword?.visibility = if (filter.keyword.isNotEmpty()) View.VISIBLE else View.GONE

        val attrRaw = filter.attributionFilter?.trim().orEmpty()
        pendingSubModuleHint = attrRaw.takeIf { it.isNotEmpty() }

        filterCriteria = filterCriteria.copy(
            nature = "",
            attribution = ""
        )
        updateFilterBadges()

        val cachedList = tabCoursesCache[targetTab.id]
        if (cachedList != null) {
            rebuildSubModuleChips(targetTab, cachedList)
            refreshVisibleList()
            maybeFetchServerFilteredFallback()
        } else if (!isOfflineSnapshotMode) {
            hsvSubModules?.visibility = View.GONE
            loadTabCourses(targetTab, forceRefresh = false)
        } else {
            rebuildSubModuleChips(targetTab, emptyList())
            refreshVisibleList()
        }
    }

    private fun loadTabCourses(tab: SelectionCategoryTab, forceRefresh: Boolean) {
        val selCtx = selectionContext ?: return
        val ctx = context ?: return
        val appCtx = ctx.applicationContext

        if (isOfflineSnapshotMode) {
            llLoading?.visibility = View.GONE
            srlCourses?.isRefreshing = false
            val list = tabCoursesCache[tab.id].orEmpty()
            rebuildSubModuleChips(tab, list)
            refreshVisibleList()
            return
        }

        if (!forceRefresh && tabCoursesCache.containsKey(tab.id)) {
            refreshVisibleList()
            return
        }

        if (srlCourses?.isRefreshing != true) {
            llLoading?.visibility = View.VISIBLE
        }
        llEmpty?.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val res = CourseSelectionService.queryAllCoursesInTab(tab, selCtx, pageSize = 100, maxPages = 10, context = appCtx)
            if (!isAdded) return@launch
            llLoading?.visibility = View.GONE
            srlCourses?.isRefreshing = false

            res.onSuccess { list ->
                val enriched = enrichCoursesFromHost(list)
                tabCoursesCache[tab.id] = enriched
                serverFilteredCourses = null
                (parentFragment as? SandboxFragment)?.ingestTabCoursesIntoCatalog(tab, enriched)
                rebuildSubModuleChips(tab, enriched)
                if (filterCriteria.isClassLevelActive()) {
                    prefetchClassesForList(tab, selCtx, enriched)
                }
                refreshVisibleList()
                maybeFetchServerFilteredFallback()
            }.onFailure { err ->
                showEmptyState("拉取分类课程失败", err.message ?: "请检查网络或刷新重试")
            }
        }
    }

    private fun fetchClassesForCourse(
        course: SelectionCourse,
        forceRefresh: Boolean,
        callback: (List<TeachingClass>?, String?) -> Unit
    ) {
        if (isOfflineSnapshotMode) {
            val host = parentFragment as? SandboxFragment
            val fromSnap = activeSnapshot?.classesByCourseId?.get(course.courseUniqueId)
                ?.takeIf { it.isNotEmpty() }
                ?: CourseSelectionService.getCachedClasses(course.courseUniqueId)?.takeIf { it.isNotEmpty() }
            if (fromSnap != null) {
                callback(fromSnap, null)
                return
            }
            val synthesized = SandboxRuleEngine.synthesizeClassesFromSchoolCourses(
                course = course,
                schoolCourses = host?.allSchoolCourses.orEmpty()
            )
            if (synthesized.isNotEmpty()) {
                callback(synthesized, null)
            } else {
                callback(null, "离线快照暂未缓存该课程教学班（预览重开或正式开选后自动更新）")
            }
            return
        }

        val selCtx = selectionContext ?: return callback(null, "未初始化选课上下文")
        val tab = selCtx.categories.firstOrNull { it.id == course.categoryCode }
            ?: currentCategoryTab()
            ?: return callback(null, "未定位到分类")
        val appCtx = (context ?: return).applicationContext

        viewLifecycleOwner.lifecycleScope.launch {
            val res = CourseSelectionService.queryTeachingClasses(tab, selCtx, course, appCtx, forceRefresh)
            if (!isAdded) return@launch
            res.onSuccess { classes ->
                if (course.collegeName.isBlank()) {
                    val tcCollege = classes.firstOrNull { it.collegeName.isNotBlank() }?.collegeName.orEmpty()
                    if (tcCollege.isNotBlank()) {
                        updateCachedCourseCollege(course.courseUniqueId, tcCollege)
                    }
                }
                val host = parentFragment as? SandboxFragment
                host?.recordSnapshotClasses(course.courseUniqueId, classes)
                host?.bindExpandedClassesToSandboxPlan(course, tab, classes)
                callback(classes, null)
            }.onFailure { callback(null, it.message) }
        }
    }

    private fun triggerPrefetchIfClassFilterActive() {
        if (!filterCriteria.isClassLevelActive()) return
        val selCtx = selectionContext ?: return
        val tab = currentCategoryTab() ?: return
        val courses = tabCoursesCache[tab.id].orEmpty()
        if (courses.isNotEmpty()) {
            prefetchClassesForList(tab, selCtx, courses)
        }
    }

    private fun prefetchClassesForList(
        tab: SelectionCategoryTab,
        selCtx: SelectionContext,
        courses: List<SelectionCourse>
    ) {
        if (isOfflineSnapshotMode) return
        val appCtx = (context ?: return).applicationContext
        val kw = etKeyword?.text?.toString()?.trim().orEmpty()
        val targets = courses.filter { c ->
            val cached = CourseSelectionService.getCachedClasses(c.courseUniqueId)
            val kwMatch = kw.isEmpty() ||
                c.courseName.contains(kw, ignoreCase = true) ||
                c.courseId.contains(kw, ignoreCase = true)
            kwMatch &&
                filterCriteria.matchesCourse(c, cached) &&
                cached == null
        }
        if (targets.isEmpty()) return
        prefetchJob?.cancel()
        prefetchJob = viewLifecycleOwner.lifecycleScope.launch {
            CourseSelectionService.prefetchTeachingClasses(tab, selCtx, targets, appCtx) {
                searchHandler.post { if (isAdded) refreshVisibleList() }
            }
        }
    }

    private fun confirmAndSelect(course: SelectionCourse, tc: TeachingClass) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            Toast.makeText(
                requireContext(),
                "当前为演示预览阶段，不支持实盘选/退/换课；可点击其他教学班的「预选/预换」自主安排，并在「查看详情」查看模拟课表与学分缺口",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (isOfflineSnapshotMode) {
            Toast.makeText(requireContext(), "当前为离线预览快照，请待正式开选后实时提交", Toast.LENGTH_SHORT).show()
            return
        }
        val selCtx = selectionContext ?: return
        val tab = selCtx.categories.firstOrNull { it.id == course.categoryCode } ?: currentCategoryTab() ?: return
        val clsName = tc.getFormattedClassCode()
        val host = parentFragment as? SandboxFragment
        val hostRules = host?.sandboxRules ?: cn.edu.usst.jwgl.data.model.SandboxRulesConfig.empty()
        val channelState = SelectionChannelStateResolver.resolveChannelState(selCtx, rules = hostRules)
        val sameCourseSelected = selectedCourses.firstOrNull {
            (course.courseId.isNotBlank() && it.courseId == course.courseId) ||
                (course.courseUniqueId.isNotBlank() && it.courseUniqueId == course.courseUniqueId)
        }
        val (maxCredits, _) = SandboxRuleEngine.resolveCreditLimit(
            host?.studentProfile,
            host?.studentMajorCode.orEmpty(),
            hostRules
        )
        val candCredit = tc.credit.takeIf { it > 0.0 } ?: course.credit
        val replacedKeys = sameCourseSelected?.let { s ->
            setOfNotNull(
                s.courseId.trim().takeIf(String::isNotEmpty),
                s.courseName.trim().lowercase().takeIf(String::isNotEmpty)
            )
        }.orEmpty()
        val creditCheck = SandboxRuleEngine.evaluateSelectionCreditExcess(
            candidateCode = course.courseId,
            candidateName = course.courseName,
            candidateCredits = candCredit,
            candidateSubModule = course.attribution.ifBlank { course.courseTypeName }.ifBlank { tab.name },
            candidateCollege = tc.collegeName.ifBlank { course.collegeName },
            candidateTabId = tab.id,
            candidateTabName = tab.name,
            currentTotalCredits = selectedCourses.sumOf { it.credit },
            maxCredits = maxCredits,
            isSameCourseSwitch = sameCourseSelected != null,
            replacedCourseCredits = sameCourseSelected?.credit ?: 0.0,
            replacedCourseKeys = replacedKeys,
            bundle = host?.fullPlanBundle,
            existingPlanEntries = emptyList(),
            existingSelectedCourses = selectedCourses,
            authoritativeCatalog = host?.authoritativeCatalog,
            rules = hostRules,
            studentGrade = host?.studentProfile?.grade.orEmpty()
        )
        if (creditCheck.isTotalCreditBlocked && creditCheck.maxCredits != null) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("超过学分上限，无法选课")
                .setMessage(
                    "当前已选 ${"%.1f".format(creditCheck.currentTotalCredits)} 分，选择《${course.courseName}》（${"%.1f".format(candCredit)} 分）后将达 ${"%.1f".format(creditCheck.projectedTotalCredits)} 分，超过每学期上限 ${"%.1f".format(creditCheck.maxCredits)} 分。\n\n系统已强行拦截本次提交，请先退选部分课程后再试。"
                )
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val extra = buildString {
            creditCheck.moduleExcess?.let { mw ->
                append("\n\n⚠️ ${mw.formatSummary()}")
            }
            if (!tc.hasSeatData) append("\n当前余量未知，是否仍向教务系统尝试提交？")
            else if (tc.remainingCapacity <= 0) append("\n⚠️ 当前显示余量为 0，是否仍向教务系统尝试提交？")
            if (channelState == SelectionChannelState.DROP_ONLY) {
                append("\n⚠️ 当前可能处于「只退不选」时段（退选可用，新增选课可能被教务拦截），是否仍试选？")
            }
        }
        val dialogTitle = if (creditCheck.moduleExcess != null) {
            "确认实时选课（模块学分超选提醒）"
        } else {
            "确认实时选课"
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(dialogTitle)
            .setMessage("向教务系统提交选择：【${course.courseName}】$clsName（${tc.teacherInfo}）$extra")
            .setPositiveButton("确定选课") { _, _ ->
                executeLiveSelect(tab, selCtx, course, tc)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executeLiveSelect(
        tab: SelectionCategoryTab,
        selCtx: SelectionContext,
        course: SelectionCourse,
        tc: TeachingClass
    ) {
        val appCtx = (context ?: return).applicationContext
        srlCourses?.isRefreshing = true
        viewLifecycleOwner.lifecycleScope.launch {
            val startMs = System.currentTimeMillis()
            val res = CourseSelectionService.selectCourse(tab, selCtx, course, tc, appCtx)
            val costMs = System.currentTimeMillis() - startMs
            cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                appCtx,
                "MANUAL",
                "手动选课 《${course.courseName}》(${course.courseId}) ${tc.getFormattedClassCode()} costMs=$costMs ok=${res.getOrNull()?.isSuccess == true} msg=${res.getOrNull()?.message ?: res.exceptionOrNull()?.message ?: ""}"
            )
            if (!isAdded) return@launch
            srlCourses?.isRefreshing = false
            res.onSuccess { op ->
                Toast.makeText(requireContext(), op.message, Toast.LENGTH_SHORT).show()
                if (op.isSuccess) {
                    onLiveMutationSuccess(course, tab, selCtx)
                } else {
                    refreshSingleCourseClasses(tab, selCtx, course)
                }
            }.onFailure { err ->
                Toast.makeText(requireContext(), "选课异常：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmAndDrop(course: SelectionCourse?, selected: SelectedCourseItem) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            Toast.makeText(
                requireContext(),
                "当前为演示预览阶段，不支持实盘选/退/换课；可点击其他教学班的「预选/预换」自主安排，并在「查看详情」查看模拟课表与学分缺口",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (isOfflineSnapshotMode) {
            Toast.makeText(requireContext(), "当前为离线预览快照，请待正式开选后实时退选", Toast.LENGTH_SHORT).show()
            return
        }
        val selCtx = selectionContext ?: return
        val tab = course?.let { selCtx.categories.firstOrNull { c -> c.id == it.categoryCode } } ?: currentCategoryTab()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("确认实时退选")
            .setMessage("确定退选【${selected.courseName}】(${selected.className.ifBlank { selected.courseId }}) 吗？")
            .setPositiveButton("确定退选") { _, _ ->
                executeLiveDrop(selected, course, tab, selCtx)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executeLiveDrop(
        selected: SelectedCourseItem,
        course: SelectionCourse?,
        tab: SelectionCategoryTab?,
        selCtx: SelectionContext,
        onComplete: (() -> Unit)? = null
    ) {
        val appCtx = (context ?: return).applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val startMs = System.currentTimeMillis()
            val res = CourseSelectionService.dropCourse(selected, appCtx)
            val costMs = System.currentTimeMillis() - startMs
            cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                appCtx,
                "MANUAL",
                "手动退选 《${selected.courseName}》(${selected.courseId}) costMs=$costMs ok=${res.getOrNull()?.isSuccess == true} msg=${res.getOrNull()?.message ?: res.exceptionOrNull()?.message ?: ""}"
            )
            onComplete?.invoke()
            if (!isAdded) return@launch
            res.onSuccess { op ->
                Toast.makeText(requireContext(), op.message, Toast.LENGTH_SHORT).show()
                if (op.isSuccess) {
                    refreshSelectedCoursesOnly()
                    if (course != null && tab != null) {
                        refreshSingleCourseClasses(tab, selCtx, course)
                    }
                    (parentFragment as? SandboxFragment)?.onLiveSelectionMutated()
                }
            }.onFailure { err ->
                Toast.makeText(requireContext(), "退选失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmAndSafeSwitch(
        course: SelectionCourse,
        newTc: TeachingClass,
        oldSelected: SelectedCourseItem
    ) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            Toast.makeText(
                requireContext(),
                "当前为演示预览阶段，不支持实盘选/退/换课；可点击其他教学班的「预选/预换」自主安排，并在「查看详情」查看模拟课表与学分缺口",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (isOfflineSnapshotMode) {
            Toast.makeText(requireContext(), "当前为离线预览快照，请待正式开选后实时换班", Toast.LENGTH_SHORT).show()
            return
        }
        val selCtx = selectionContext ?: return
        val tab = selCtx.categories.firstOrNull { it.id == course.categoryCode } ?: currentCategoryTab() ?: return
        if (!newTc.hasSeatData || newTc.remainingCapacity <= 0) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(if (newTc.hasSeatData) "目标新班已满员" else "目标班余量未知")
                .setMessage("无法确认目标班有余量，未退选原班。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }

        val owner = AuthPreferences.currentStudentId(requireContext())
        val rules = (parentFragment as? SandboxFragment)?.sandboxRules
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("确认换班")
            .setMessage(
                "退【${oldSelected.className.ifBlank { oldSelected.courseName }}】 ➔ 抢【${newTc.getFormattedClassCode()}】（余量 ${newTc.remainingCapacity}/${newTc.capacity}）\n\n" +
                    "将刷新目标班余量，确认有余量后先退原班再选新班。失败时会尝试选回原班，但无法保证保留原名额。"
            )
            .setPositiveButton("确认换班") { _, _ ->
                val appCtx = (context ?: return@setPositiveButton).applicationContext
                if (SelectionChannelStateResolver.resolveChannelState(selCtx, rules = rules) != SelectionChannelState.OPEN_SELECTABLE) {
                    Toast.makeText(appCtx, "当前不支持选入新班，未退选原班", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                srlCourses?.isRefreshing = true
                viewLifecycleOwner.lifecycleScope.launch {
                    val startMs = System.currentTimeMillis()
                    val result = try {
                        ManualClassSwitchExecutor.switchClass(appCtx, owner, oldSelected, tab, selCtx, course, newTc.jxbId)
                    } finally {
                        if (view != null) srlCourses?.isRefreshing = false
                    }
                    if (!isAdded || AuthPreferences.currentStudentId(appCtx) != owner) return@launch
                    val costMs = System.currentTimeMillis() - startMs
                    cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                        appCtx,
                        "MANUAL",
                        "手动换班 《${course.courseName}》(${course.courseId}) -> ${newTc.getFormattedClassCode()} costMs=$costMs status=${result.outcomeStatus} msg=${result.message}"
                    )
                    if (result.isHighAlertRollbackFailure) {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle("⚠️ 高危告警：请立即手动抢回")
                            .setMessage(result.message)
                            .setPositiveButton("知道了", null)
                            .show()
                    } else {
                        Toast.makeText(requireContext(), result.message, Toast.LENGTH_LONG).show()
                    }
                    if (result.outcomeStatus == EntryStatus.SUCCESS) {
                        onLiveMutationSuccess(course, tab, selCtx)
                    } else {
                        refreshSelectedCoursesOnly()
                        refreshSingleCourseClasses(tab, selCtx, course)
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun onLiveMutationSuccess(course: SelectionCourse, tab: SelectionCategoryTab, selCtx: SelectionContext) {
        refreshSelectedCoursesOnly()
        refreshSingleCourseClasses(tab, selCtx, course)
        (parentFragment as? SandboxFragment)?.onLiveSelectionMutated()
    }

    private fun refreshSingleCourseClasses(tab: SelectionCategoryTab, selCtx: SelectionContext, course: SelectionCourse) {
        val appCtx = (context ?: return).applicationContext
        CourseSelectionService.removeCachedClasses(course.courseUniqueId)
        viewLifecycleOwner.lifecycleScope.launch {
            val fresh = CourseSelectionService.queryTeachingClasses(tab, selCtx, course, appCtx, forceRefresh = true).getOrNull()
            if (isAdded && fresh != null) {
                courseAdapter.refreshCourseClasses(course.courseUniqueId, fresh)
            }
        }
    }

    private fun refreshSelectedCoursesOnly(onDone: (() -> Unit)? = null) {
        val selCtx = selectionContext ?: run {
            onDone?.invoke()
            return
        }
        val appCtx = (context ?: return).applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val freshSelected = CourseSelectionService.querySelectedCourses(selCtx, context = appCtx).getOrNull()
            onDone?.invoke()
            if (!isAdded || freshSelected == null) return@launch
            selectedCourses = freshSelected
            (parentFragment as? SandboxFragment)?.updateLiveSelectedCourses(freshSelected, isOfflineSnapshot = isOfflineSnapshotMode)
            updateBottomSummaryBar()
            courseAdapter.updateSelected(freshSelected)
        }
    }

    fun refreshAfterExternalMutation() {
        if (!isAdded || view == null) return
        val host = parentFragment as? SandboxFragment
        if (host != null && host.currentLiveSelectedCourses.isNotEmpty()) {
            selectedCourses = host.currentLiveSelectedCourses
        }
        if (::courseAdapter.isInitialized) {
            courseAdapter.updateSelected(selectedCourses)
            courseAdapter.updateSandboxEntries(host?.activePlan?.entries?.toList().orEmpty())
        }
        updateBottomSummaryBar()
        if (!isOfflineSnapshotMode && selectionContext?.categories?.isNotEmpty() == true) {
            refreshSelectedCoursesOnly()
        }
    }

    private fun handleAddToSandboxFromPreview(course: SelectionCourse, tc: TeachingClass) {
        val host = parentFragment as? SandboxFragment ?: return
        val selCtx = selectionContext ?: return
        if (host.isSelectionSectionInSandbox(course, tc)) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("从沙盘移出")
                .setMessage("《${course.courseName}》(${tc.getFormattedClassCode()}) 已在当前沙盘方案中，是否移出？")
                .setPositiveButton("移出") { _, _ ->
                    if (host.removeSelectionCourseFromSandbox(course, tc)) {
                        courseAdapter.updateSandboxEntries(host.activePlan.entries.toList())
                        currentCategoryTab()?.let { rebuildSubModuleChips(it, tabCoursesCache[it.id].orEmpty()) }
                        updateBottomSummaryBar()
                        Toast.makeText(requireContext(), "已从沙盘移出《${course.courseName}》", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("保留", null)
                .show()
            return
        }

        val tab = selCtx.categories.firstOrNull { it.id == course.categoryCode } ?: currentCategoryTab() ?: return
        val previewEntry = SandboxEntry.fromSelectionCourse(course, tc, tab)
        val warnings = mutableListOf<String>()
        val replacedSameCourseEntries = host.activePlan.entries.filter { e ->
            e.status != EntryStatus.DROPPED &&
                e.status != EntryStatus.REPLACED_OUT &&
                LiveSelectionStatusResolver.matchesCourse(e, course)
        }
        val excludeIds = replacedSameCourseEntries.map { it.id }.toSet()
        val replacedCredits = replacedSameCourseEntries.sumOf { it.xf }

        if (previewEntry.slots.isNotEmpty()) {
            val conflicts = SandboxRuleEngine.findSandboxConflicts(
                candidateSlots = previewEntry.slots,
                excludeEntryIds = excludeIds,
                planEntries = host.activePlan.entries,
                candidateIsShortSemester = SandboxRuleEngine.isShortSemesterEntry(previewEntry)
            )
            conflicts.forEach { warnings.add("• ${it.formatSummary()}") }
        }
        val (maxCredits, _) = SandboxRuleEngine.resolveCreditLimit(
            host.studentProfile,
            host.studentMajorCode,
            host.sandboxRules
        )
        val replacedKeys = replacedSameCourseEntries.flatMap { e ->
            listOfNotNull(
                e.kcdm.trim().takeIf(String::isNotEmpty),
                e.kcmc.trim().lowercase().takeIf(String::isNotEmpty)
            )
        }.toSet()
        val creditCheck = SandboxRuleEngine.evaluateSelectionCreditExcess(
            candidateCode = course.courseId,
            candidateName = course.courseName,
            candidateCredits = previewEntry.xf,
            candidateSubModule = course.attribution.ifBlank { course.courseTypeName }.ifBlank { tab.name },
            candidateCollege = tc.collegeName.ifBlank { course.collegeName },
            candidateTabId = tab.id,
            candidateTabName = tab.name,
            currentTotalCredits = host.activePlan.activeNonReplacedCredits(),
            maxCredits = maxCredits,
            isSameCourseSwitch = replacedSameCourseEntries.isNotEmpty(),
            replacedCourseCredits = replacedCredits,
            replacedCourseKeys = replacedKeys,
            bundle = host.fullPlanBundle,
            existingPlanEntries = host.activePlan.entries,
            existingSelectedCourses = selectedCourses,
            authoritativeCatalog = host.authoritativeCatalog,
            rules = host.sandboxRules,
            studentGrade = host.studentProfile?.grade.orEmpty()
        )
        if (creditCheck.isTotalCreditBlocked && creditCheck.maxCredits != null) {
            warnings.add("• 加入后总学分将达 ${"%.1f".format(creditCheck.projectedTotalCredits)} 分（超过上限 ${"%.1f".format(creditCheck.maxCredits)} 分，正式提交将被强行拦截）")
        }
        creditCheck.moduleExcess?.let { mw ->
            warnings.add("• ${mw.formatSummary()}")
        }

        val doAdd = {
            if (host.addSelectionCourseToSandbox(course, tc, tab)) {
                courseAdapter.updateSandboxEntries(host.activePlan.entries.toList())
                currentCategoryTab()?.let { rebuildSubModuleChips(it, tabCoursesCache[it.id].orEmpty()) }
                updateBottomSummaryBar()
                Toast.makeText(
                    requireContext(),
                    "已加入沙盘并预绑定《${course.courseName}》",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        if (warnings.isNotEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("沙盘冲突 / 学分提醒")
                .setMessage(warnings.joinToString("\n") + "\n\n是否仍将该教学班加入沙盘？")
                .setPositiveButton("仍要加入") { _, _ -> doAdd() }
                .setNegativeButton("取消", null)
                .show()
        } else {
            doAdd()
        }
    }

    private fun refreshVisibleList() {
        if (!isAdded || view == null) return
        val tab = currentCategoryTab() ?: return
        val list = serverFilteredCourses ?: tabCoursesCache[tab.id].orEmpty()
        val kw = etKeyword?.text?.toString().orEmpty()
        val host = parentFragment as? SandboxFragment
        val channelState = SelectionChannelStateResolver.resolveChannelState(
            selectionContext,
            rules = host?.sandboxRules
        )
        val sandboxEntries = host?.activePlan?.entries?.toList().orEmpty()
        courseAdapter.submitState(
            courses = list,
            selected = selectedCourses,
            criteria = filterCriteria,
            keyword = kw,
            channelState = channelState,
            isOfflineSnapshot = isOfflineSnapshotMode,
            sandboxEntries = sandboxEntries
        )
        updateBottomSummaryBar()
    }

    fun refreshSandboxPlanState() {
        if (!isAdded || !::courseAdapter.isInitialized) return
        val host = parentFragment as? SandboxFragment
        courseAdapter.updateSandboxEntries(host?.activePlan?.entries?.toList().orEmpty())
        updateBottomSummaryBar()
    }

    private fun enrichCoursesFromHost(courses: List<SelectionCourse>): List<SelectionCourse> {
        val host = parentFragment as? SandboxFragment
        val schoolCollegeByCode = mutableMapOf<String, String>()
        host?.allSchoolCourses?.forEach { sc ->
            val col = sc.xy.trim()
            if (sc.kcdm.isNotBlank() && col.isNotEmpty() && !schoolCollegeByCode.containsKey(sc.kcdm)) {
                schoolCollegeByCode[sc.kcdm] = col
            }
        }
        return courses.map { c ->
            val newCollege = c.collegeName.ifBlank { schoolCollegeByCode[c.courseId].orEmpty() }
            val catalogAff = CourseCatalogService.getAffiliation(c.courseId, c.courseName)
            val newAttr = c.attribution.ifBlank { catalogAff }
            if (newCollege != c.collegeName || newAttr != c.attribution) {
                c.copy(collegeName = newCollege, attribution = newAttr)
            } else {
                c
            }
        }
    }

    private fun updateCachedCourseCollege(courseUniqueId: String, collegeName: String) {
        if (collegeName.isBlank()) return
        var updatedAny = false
        tabCoursesCache.keys.toList().forEach { tabId ->
            val list = tabCoursesCache[tabId] ?: return@forEach
            val idx = list.indexOfFirst { it.courseUniqueId == courseUniqueId && it.collegeName.isBlank() }
            if (idx >= 0) {
                val copy = list.toMutableList()
                copy[idx] = copy[idx].copy(collegeName = collegeName)
                tabCoursesCache[tabId] = copy
                updatedAny = true
            }
        }
        if (updatedAny && filterCriteria.college.isNotBlank()) {
            refreshVisibleList()
        }
    }

    private fun showCollegePicker() {
        val tab = currentCategoryTab()
        val curCourses = tab?.let { tabCoursesCache[it.id].orEmpty() }.orEmpty()
        val tabCounts = linkedMapOf<String, Int>()
        curCourses.forEach { c ->
            val col = c.collegeName.trim()
            if (col.isNotEmpty()) {
                tabCounts[col] = (tabCounts[col] ?: 0) + 1
            }
        }

        val orderedNames = linkedSetOf<String>()
        tabCounts.entries.sortedByDescending { it.value }.forEach { orderedNames.add(it.key) }
        selectionContext?.collegeOptions.orEmpty().forEach { opt ->
            if (opt.name.isNotBlank()) orderedNames.add(opt.name.trim())
        }
        val host = parentFragment as? SandboxFragment
        host?.allSchoolCourses.orEmpty().forEach { sc ->
            val xy = sc.xy.trim()
            if (xy.isNotEmpty()) orderedNames.add(xy)
        }

        val options = mutableListOf("" to "全部学院")
        orderedNames.forEach { name ->
            val cnt = tabCounts[name]
            val label = if (cnt != null && cnt > 0) "$name ($cnt)" else name
            options.add(name to label)
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("按开课学院筛选")
            .setItems(options.map { it.second }.toTypedArray()) { _, which ->
                val picked = options[which].first
                serverFilterJob?.cancel()
                serverFilteredCourses = null
                filterCriteria = filterCriteria.copy(college = picked)
                chipCollege?.text = if (picked.isEmpty()) "学院: 全部" else ellipsizeChip(picked)
                updateFilterBadges()
                refreshVisibleList()
                maybeFetchServerFilteredFallback()
            }
            .show()
    }

    private fun maybeFetchServerFilteredFallback() {
        if (isOfflineSnapshotMode) return
        val selCtx = selectionContext ?: return
        val tab = currentCategoryTab() ?: return
        val collegeFilter = filterCriteria.college.trim()
        val attrFilter = filterCriteria.attribution.trim()
        if (collegeFilter.isEmpty() && attrFilter.isEmpty()) return

        val baseList = tabCoursesCache[tab.id].orEmpty()
        val hasLocalMatch = baseList.any { c ->
            val cached = CourseSelectionService.getCachedClasses(c.courseUniqueId)
            filterCriteria.matchesCourse(c, cached)
        }
        if (hasLocalMatch) return

        val kkxyCode = selCtx.collegeOptions.firstOrNull {
            it.name.equals(collegeFilter, ignoreCase = true)
        }?.code.orEmpty()
        val kcgsCode = selCtx.affiliationOptions.firstOrNull {
            it.name.equals(attrFilter, ignoreCase = true)
        }?.code.orEmpty()
        if (kkxyCode.isEmpty() && kcgsCode.isEmpty()) return

        val appCtx = (context ?: return).applicationContext
        serverFilterJob?.cancel()
        serverFilterJob = viewLifecycleOwner.lifecycleScope.launch {
            srlCourses?.isRefreshing = true
            val res = CourseSelectionService.queryAllCoursesInTab(
                tab = tab,
                selectionContext = selCtx,
                pageSize = 100,
                maxPages = 5,
                context = appCtx,
                kkxyCode = kkxyCode,
                kcgsCode = kcgsCode
            )
            if (!isAdded) return@launch
            srlCourses?.isRefreshing = false
            res.onSuccess { fetched ->
                if (fetched.isNotEmpty()) {
                    val patched = enrichCoursesFromHost(fetched).map { c ->
                        c.copy(
                            collegeName = c.collegeName.ifBlank { collegeFilter },
                            attribution = c.attribution.ifBlank { attrFilter }
                        )
                    }
                    serverFilteredCourses = patched
                    refreshVisibleList()
                }
            }
        }
    }

    private fun ellipsizeChip(raw: String): String {
        val cleaned = raw.trim()
        return if (cleaned.length <= 7) cleaned else "${cleaned.take(6)}…"
    }

    private fun rebuildSubModuleChips(tab: SelectionCategoryTab, courses: List<SelectionCourse>) {
        val group = cgSubModules ?: return
        val hsv = hsvSubModules ?: return
        val ctx = context ?: return
        val counts = linkedMapOf<String, Int>()
        courses.forEach { c ->
            val t = c.courseTypeName.trim()
            if (t.isNotEmpty()) {
                counts[t] = (counts[t] ?: 0) + 1
            }
        }
        if (counts.size < 2) {
            hsv.visibility = View.GONE
            return
        }

        val host = parentFragment as? SandboxFragment
        val hostRules = host?.sandboxRules ?: cn.edu.usst.jwgl.data.model.SandboxRulesConfig.empty()
        val gapList = if (host?.fullPlanBundle != null) {
            SandboxRuleEngine.computeModuleGapProgress(
                plan = host.activePlan,
                bundle = host.fullPlanBundle,
                authoritativeCatalog = host.authoritativeCatalog,
                rules = hostRules,
                studentGrade = host.studentProfile?.grade.orEmpty()
            )
        } else {
            emptyList()
        }
        val isGeneralTab = tab.id == "10" || tab.name.contains("通识")

        val sortedModules = counts.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { entry ->
                val gap = SandboxRuleEngine.findGapForModuleName(entry.key, gapList, hostRules)
                gap != null && !gap.isSatisfied
            }.thenByDescending { entry ->
                SandboxRuleEngine.findGapForModuleName(entry.key, gapList, hostRules) != null
            }.thenByDescending { it.value }
        )

        val hint = pendingSubModuleHint?.trim().orEmpty()
        if (hint.isNotEmpty()) {
            val rules = hostRules
            if (hint.contains("|")) {
                pendingSubModuleHint = null
                filterCriteria = filterCriteria.copy(nature = "", attribution = hint)
            } else {
                val matchedMod = sortedModules.firstOrNull { (modName, _) ->
                    val shortName = if (isGeneralTab) {
                        SandboxRuleEngine.shortenGeneralModuleLabel(modName, rules).ifBlank { modName }
                    } else {
                        modName
                    }
                    modName.equals(hint, ignoreCase = true) ||
                        shortName.equals(hint, ignoreCase = true) ||
                        modName.contains(hint, ignoreCase = true) ||
                        hint.contains(modName, ignoreCase = true) ||
                        hint.contains(shortName, ignoreCase = true)
                }?.key
                pendingSubModuleHint = null
                if (matchedMod != null) {
                    filterCriteria = filterCriteria.copy(nature = matchedMod, attribution = "")
                } else {
                    filterCriteria = filterCriteria.copy(nature = "", attribution = hint)
                }
            }
        }

        val currentNature = filterCriteria.nature.trim()
        val keepNature = sortedModules.any { it.key.equals(currentNature, ignoreCase = true) }
        if (!keepNature && currentNature.isNotEmpty()) {
            filterCriteria = filterCriteria.copy(nature = "")
        }

        val inflater = LayoutInflater.from(ctx)
        suppressSubModuleSelection = true
        group.removeAllViews()

        val allChip = (inflater.inflate(R.layout.item_sandbox_category_chip, group, false) as Chip).apply {
            id = View.generateViewId()
            text = "全部 (${courses.size})"
            isChecked = filterCriteria.nature.isEmpty()
            setOnCheckedChangeListener { _, isChecked ->
                if (!suppressSubModuleSelection && isChecked) {
                    filterCriteria = filterCriteria.copy(nature = "")
                    triggerPrefetchIfClassFilterActive()
                    refreshVisibleList()
                }
            }
        }
        group.addView(allChip)

        sortedModules.forEach { (modName, count) ->
            val shortName = if (isGeneralTab) {
                SandboxRuleEngine.shortenGeneralModuleLabel(
                    modName,
                    host?.sandboxRules ?: cn.edu.usst.jwgl.data.model.SandboxRulesConfig.empty()
                ).ifBlank { modName }
            } else {
                modName
            }
            val gap = SandboxRuleEngine.findGapForModuleName(modName, gapList, hostRules)
            val labelText = when {
                gap != null && !gap.isSatisfied -> "$shortName · 缺${"%.1f".format(gap.remainingGapCredits)}分"
                gap != null && gap.isOverSelected -> "$shortName · 超${"%.1f".format(gap.excessCredits)}分"
                gap != null -> "$shortName · 缺口已满"
                else -> "$shortName ($count)"
            }
            val chip = (inflater.inflate(R.layout.item_sandbox_category_chip, group, false) as Chip).apply {
                id = View.generateViewId()
                text = labelText
                isChecked = filterCriteria.nature.equals(modName, ignoreCase = true)
                setOnCheckedChangeListener { _, isChecked ->
                    if (!suppressSubModuleSelection && isChecked) {
                        filterCriteria = filterCriteria.copy(nature = modName)
                        triggerPrefetchIfClassFilterActive()
                        refreshVisibleList()
                    }
                }
            }
            group.addView(chip)
        }
        suppressSubModuleSelection = false
        hsv.visibility = View.VISIBLE
    }

    private fun updateBottomSummaryBar() {
        val ctx = context ?: return
        val host = parentFragment as? SandboxFragment
        val (maxCredits, _) = if (host != null) {
            SandboxRuleEngine.resolveCreditLimit(host.studentProfile, host.studentMajorCode, host.sandboxRules)
        } else {
            null to ""
        }
        val summary = LiveSelectionStatusResolver.computeSelectionSummary(
            selectedCourses = selectedCourses,
            planEntries = host?.activePlan?.entries.orEmpty(),
            maxCredits = maxCredits
        )

        val creditText = buildString {
            append("已选 ${"%.1f".format(summary.selectedCredits)}")
            if (summary.preselectCredits > 0.0) {
                append(" + 预选 ${"%.1f".format(summary.preselectCredits)}")
            }
            append(" 分")
            if (summary.isOverCreditLimit && summary.maxCredits != null) {
                append(" · 超上限 ${"%.0f".format(summary.maxCredits)}")
            }
        }
        tvBottomCredits?.text = creditText
        tvBottomCredits?.setTextColor(
            ContextCompat.getColor(
                ctx,
                if (summary.isOverCreditLimit) R.color.grade_red_text else R.color.text_primary
            )
        )

        val countParts = mutableListOf("已选 ${summary.selectedCount} 门")
        if (summary.preselectCount > 0) countParts.add("预选 ${summary.preselectCount} 门")
        if (summary.preswitchCount > 0) countParts.add("预换 ${summary.preswitchCount} 门")
        if (summary.preselectCount == 0 && summary.preswitchCount == 0) {
            countParts.add("暂无预选")
        }
        tvBottomCounts?.text = countParts.joinToString(" · ")
    }

    private fun updateFilterBadges() {
        val ctx = context ?: return
        if (filterCriteria.onlyAvailableSeats) {
            chipSeatsOnly?.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.primary_container))
            chipSeatsOnly?.setTextColor(ContextCompat.getColor(ctx, R.color.on_primary_container))
        } else {
            chipSeatsOnly?.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_container))
            chipSeatsOnly?.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        }
        val extraCount = (if (filterCriteria.college.isNotEmpty()) 1 else 0) +
            (if (filterCriteria.weekday.isNotEmpty()) 1 else 0) +
            (if (filterCriteria.timeSlot.isNotEmpty()) 1 else 0)
        tvFilterLabel?.text = if (extraCount > 0) "筛选·$extraCount" else "筛选"
        ivFilterChevron?.rotation = if (filtersExpanded) 180f else 0f
    }

    private fun showEmptyState(title: String, desc: String) {
        srlCourses?.visibility = View.GONE
        llLoading?.visibility = View.GONE
        llEmpty?.visibility = View.VISIBLE
        tvEmptyTitle?.text = title
        tvEmptyDesc?.text = desc
    }
}

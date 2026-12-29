package cn.edu.usst.jwgl.ui.grades

import android.graphics.Typeface
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.GradeDocumentType
import cn.edu.usst.jwgl.data.model.GradeReport
import cn.edu.usst.jwgl.data.model.RankingDataSource
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.databinding.LayoutPageGradesBinding
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.data.academic.AcademicInProgressSupplementer
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.ui.common.MotionHelper
import cn.edu.usst.jwgl.ui.adapter.AcademicCourseAdapter
import cn.edu.usst.jwgl.ui.adapter.CourseGradeAdapter
import cn.edu.usst.jwgl.util.AppException
import cn.edu.usst.jwgl.util.SemesterHelper
import cn.edu.usst.jwgl.util.TabletLayoutHelper
import cn.edu.usst.jwgl.util.getFriendlyErrorMessage
import cn.edu.usst.jwgl.util.RankingPdfParser
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import eightbitlab.com.blurview.RenderEffectBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 学业成绩与绩点总览独立 Fragment
 *
 * 职责：
 * 1. 成绩数据离线秒开缓存渲染与全量联网拉取
 * 2. 学分/均分/绩点核心卡片与学期筛选
 * 3. 历年学期绩点主从列表（平板横屏）与单双栏自适应切换
 * 4. 学业专业排位查询与草稿弹窗展示
 * 5. WindowInsets 顶部状态栏避让与毛玻璃 BlurView 联动
 */
class GradesFragment : Fragment() {

    private var _binding: LayoutPageGradesBinding? = null
    val binding get() = _binding!!

    private val gradeAdapter = CourseGradeAdapter()
    internal val academicCourseAdapter = AcademicCourseAdapter()
    private val portraitGradesAdapter = PortraitGradesAdapter()
    private var gradeReport: GradeReport? = null
    internal var academicProgress: AcademicProgress? = null
    private var gradeUpdateTime: Long = 0L
    private var academicUpdateTime: Long = 0L
    internal var selectedGradeSemesterTitle: String = ""
    internal var selectedCategoryId: String = ""
    internal var isCreditNodeMode: Boolean = false
    private var lastHeaderHeightPx: Int = 0
    private var lastBottomPaddingPx: Int = 0
    private var isHeaderBlurActive: Boolean = true
    internal var lastMasterReport: GradeReport? = null
    internal var lastMasterProgress: AcademicProgress? = null
    internal val categoryCoursesMap = mutableMapOf<String, List<AcademicCourse>>()
    internal val categoryLoadingSet = mutableSetOf<String>()
    internal var inProgressCreditsByNodeId: Map<String, Double> = emptyMap()
    private var supplementJob: Job? = null
    private var lastSupplementedKey: String = ""
    private var secondaryHideToken: Int = 0
    private data class MasterRowHolder(
        val itemKey: String,
        val card: com.google.android.material.card.MaterialCardView,
        val tvTitle: TextView,
        val tvBadge: TextView
    )
    private val masterRowHolders = mutableListOf<MasterRowHolder>()
    internal var isTabletLandscapeMode: Boolean = false
    private var gridSpacingDecoration: RecyclerView.ItemDecoration? = null
    private var appliedSpanCount: Int = -1
    private var appliedUsesConcatHeader: Boolean? = null

    internal val cacheManager by lazy {
        DataCacheManager.getInstance(requireContext())
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = LayoutPageGradesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        initViews()
        initBlurHeader()
        applyWindowInsets()
        setupSecondaryBackStackListener()
        showOrLoadGrades()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        gridSpacingDecoration?.let { binding.rvGrades.removeItemDecoration(it) }
        gridSpacingDecoration = null
        appliedSpanCount = -1
        appliedUsesConcatHeader = null
        _binding = null
    }

    private fun initViews() {
        // RecyclerView 基础配置（Adapter 与 LayoutManager 由随后的 updateTabletLandscapeMode 一次性绑定）
        binding.rvGrades.itemAnimator = null
        binding.rvGrades.setHasFixedSize(true)
        binding.rvGrades.recycledViewPool.setMaxRecycledViews(PortraitGradesAdapter.VIEW_TYPE_COURSE, 12)

        // 下拉刷新
        binding.swipeRefreshGrades.setColorSchemeResources(R.color.primary)
        binding.swipeRefreshGrades.setOnChildScrollUpCallback { _, _ ->
            when {
                isTabletLandscapeMode ->
                    binding.scrollGradesLeft.canScrollVertically(-1) ||
                        binding.rvGrades.canScrollVertically(-1)
                isCreditNodeMode ->
                    binding.scrollGrades.canScrollVertically(-1)
                else ->
                    binding.rvGrades.canScrollVertically(-1)
            }
        }
        binding.swipeRefreshGrades.setOnRefreshListener {
            if (isCreditNodeMode) {
                loadAcademicProgress(isManual = true)
            } else {
                loadGrades(isManual = true)
            }
        }

        // 模式切换圆形按键: 按学期 <-> 按学分节点
        binding.btnToggleGradeMode.setOnClickListener {
            switchGradeMode(creditNodeMode = !isCreditNodeMode)
        }
        updateModeToggleStyles()

        // 顶栏操作按钮
        binding.btnRefreshGrades.setOnClickListener {
            if (isCreditNodeMode) {
                loadAcademicProgress(isManual = true)
            } else {
                loadGrades(isManual = true)
            }
        }

        binding.btnSelectGradeSemester.setOnClickListener {
            if (isCreditNodeMode) {
                showCreditCategoryPicker()
            } else {
                showGradeSemesterPicker()
            }
        }

        binding.btnQueryRanking.setOnClickListener {
            queryAndShowRanking()
        }

        binding.btnDownloadGradeReports.setOnClickListener {
            (activity as? MainActivity)?.switchTab(MainActivity.MainTab.GRADE_REPORTS)
        }

        binding.btnOpenDrawerGrades.setOnClickListener {
            val act = activity as? MainActivity ?: return@setOnClickListener
            if (act.isGradesFoldedIntoMoreActive()) {
                act.switchTab(MainActivity.MainTab.MORE_FEATURES)
            } else {
                act.openNavDrawer()
            }
        }

        // 动态计算毛玻璃 Header 高度并避让（延迟到当前 layout 完成后再更新，避免 layout 期间非法 requestLayout）
        binding.llGradesHeaderContainer.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val h = bottom - top
            val oldH = oldBottom - oldTop
            if (h > 0 && h != oldH && h != lastHeaderHeightPx) {
                v.post {
                    if (_binding != null && h != lastHeaderHeightPx) {
                        updateGradesHeaderSpacing(h)
                    }
                }
            }
        }
        binding.llGradesHeaderContainer.post {
            if (_binding != null) {
                val h = binding.llGradesHeaderContainer.height
                if (h > 0 && h != lastHeaderHeightPx) updateGradesHeaderSpacing(h)
            }
        }

        if (lastBottomPaddingPx == 0) {
            (activity as? MainActivity)?.let { act ->
                lastBottomPaddingPx = if (act.isBottomBarModeActive()) MainActivity.bottomBarHeightPx else act.getBottomInset()
            }
        }

        // 同步当前的平板/方向布局与导航侧栏按键状态
        val initialLandscape = (activity as? MainActivity)?.isTabletLandscapeMode ?: false
        updateTabletLandscapeMode(initialLandscape)
        syncDrawerButtonVisibility()
    }

    override fun onResume() {
        super.onResume()
        syncDrawerButtonVisibility()
    }

    private fun initBlurHeader() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.blurViewGradesHeader.post {
                val b = _binding ?: return@post
                val decorView = activity?.window?.decorView?.findViewById<ViewGroup>(android.R.id.content) ?: return@post
                try {
                    b.blurViewGradesHeader.setupWith(decorView, RenderEffectBlur())
                        .setBlurRadius(16f)
                        .setBlurAutoUpdate(isHeaderBlurActive)
                } catch (_: Exception) {}
            }
        }
    }

    fun setHeaderBlurAutoUpdate(enabled: Boolean) {
        isHeaderBlurActive = enabled
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && _binding != null) {
            try {
                binding.blurViewGradesHeader.setBlurAutoUpdate(enabled)
            } catch (_: Exception) {}
        }
    }

    private fun applyWindowInsets() {
        val density = resources.displayMetrics.density
        val initialTop = (activity as? MainActivity)?.getStatusTopPad()
        if (initialTop != null && initialTop > 0) {
            binding.headerGrades.setPadding(
                binding.headerGrades.paddingLeft,
                initialTop,
                binding.headerGrades.paddingRight,
                binding.headerGrades.paddingBottom
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val targetTop = statusBarInsets.top + (8 * density).toInt()
            if (binding.headerGrades.paddingTop != targetTop) {
                binding.headerGrades.setPadding(
                    binding.headerGrades.paddingLeft,
                    targetTop,
                    binding.headerGrades.paddingRight,
                    binding.headerGrades.paddingBottom
                )
            }
            insets
        }
    }

    private fun updateGradesHeaderSpacing(headerHeightPx: Int) {
        if (headerHeightPx <= 0 || _binding == null) return
        if (lastHeaderHeightPx == headerHeightPx) return
        lastHeaderHeightPx = headerHeightPx
        applyPanePaddings()
        val density = resources.displayMetrics.density
        binding.swipeRefreshGrades.setProgressViewOffset(
            false,
            headerHeightPx,
            headerHeightPx + (56 * density).toInt()
        )
    }

    internal val expandedCategoryIds = mutableSetOf<String>()

    private fun usesPortraitGradesRecycler(): Boolean = !isTabletLandscapeMode && !isCreditNodeMode

    private fun updateOverviewCards(state: GradesOverviewState, updatePortraitAdapter: Boolean = true) {
        if (updatePortraitAdapter) {
            portraitGradesAdapter.submitOverview(state)
        }
        if (_binding == null) return
        binding.tvCreditsTitle.text = state.creditsTitle
        binding.tvCumulativeCredits.text = state.creditsValue
        binding.tvAvgScoreTitle.text = state.avgScoreTitle
        binding.tvCumulativeAvgScore.text = state.avgScoreValue
        binding.tvGpaTitle.text = state.gpaTitle
        binding.tvCumulativeGpa.text = state.gpaValue

        binding.includeCreditOverview.tvCreditsTitle.text = state.creditsTitle
        binding.includeCreditOverview.tvCumulativeCredits.text = state.creditsValue
        binding.includeCreditOverview.tvAvgScoreTitle.text = state.avgScoreTitle
        binding.includeCreditOverview.tvCumulativeAvgScore.text = state.avgScoreValue
        binding.includeCreditOverview.tvGpaTitle.text = state.gpaTitle
        binding.includeCreditOverview.tvCumulativeGpa.text = state.gpaValue
    }

    private fun switchGradeMode(creditNodeMode: Boolean) {
        if (isCreditNodeMode == creditNodeMode) return
        isCreditNodeMode = creditNodeMode
        updateModeToggleStyles()

        if (isCreditNodeMode) {
            binding.tvSemesterMasterHeader.text = "培养方案学分节点 · 点击筛选"
            updateCreditNodeVisibility(animate = true)
            showOrLoadAcademicProgress()
        } else {
            binding.tvSemesterMasterHeader.text = "历年学期绩点总览 · 点击筛选"
            updateCreditNodeVisibility(animate = true)
            showOrLoadGrades()
        }
    }

    internal fun updateCreditNodeVisibility(animate: Boolean = false) {
        if (_binding == null) return
        when {
            isTabletLandscapeMode -> {
                MotionHelper.resetAndHide(binding.scrollGrades)
                MotionHelper.resetAndShow(binding.llGradesBody)
                binding.scrollGradesLeft.visibility = View.VISIBLE
                val targetAdapter = if (isCreditNodeMode) academicCourseAdapter else gradeAdapter
                val adapterChanged = binding.rvGrades.adapter !== targetAdapter
                if (adapterChanged) {
                    binding.rvGrades.adapter = targetAdapter
                }
                binding.rvGrades.visibility = View.VISIBLE
                if (animate && adapterChanged) {
                    MotionHelper.animateContentSwap(binding.rvGrades)
                }
            }
            isCreditNodeMode -> {
                binding.llAcademicTreeContainer.visibility = View.VISIBLE
                if (animate && binding.llGradesBody.isLaidOut && binding.llGradesBody.visibility == View.VISIBLE) {
                    MotionHelper.transitionContainers(
                        outgoing = binding.llGradesBody,
                        incoming = binding.scrollGrades,
                        style = MotionHelper.TransitionStyle.FADE_THROUGH
                    )
                } else {
                    MotionHelper.resetAndHide(binding.llGradesBody)
                    MotionHelper.resetAndShow(binding.scrollGrades)
                }
            }
            else -> {
                binding.scrollGradesLeft.visibility = View.GONE
                if (binding.rvGrades.adapter !== portraitGradesAdapter) {
                    binding.rvGrades.adapter = portraitGradesAdapter
                }
                binding.rvGrades.visibility = View.VISIBLE
                if (animate && binding.scrollGrades.isLaidOut && binding.scrollGrades.visibility == View.VISIBLE) {
                    MotionHelper.transitionContainers(
                        outgoing = binding.scrollGrades,
                        incoming = binding.llGradesBody,
                        style = MotionHelper.TransitionStyle.FADE_THROUGH
                    )
                } else {
                    MotionHelper.resetAndHide(binding.scrollGrades)
                    MotionHelper.resetAndShow(binding.llGradesBody)
                }
            }
        }
        updateRecyclerViewLayoutManager(getOptimalSpanCount())
        applyPanePaddings()
    }

    private fun updateModeToggleStyles() {
        if (_binding == null) return
        val ctx = requireContext()
        if (isCreditNodeMode) {
            // 当前为学分节点视图，按键高亮提示点击可切回学期成绩
            binding.btnToggleGradeMode.setIconResource(R.drawable.ic_nav_grades)
            binding.btnToggleGradeMode.contentDescription = "当前为学分节点视图，点击切换为按学期成绩"
            binding.btnToggleGradeMode.iconTint = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(ctx, R.color.primary)
            )
        } else {
            // 当前为学期成绩视图，按键提示点击可切换到树状学分节点
            binding.btnToggleGradeMode.setIconResource(R.drawable.ic_account_tree)
            binding.btnToggleGradeMode.contentDescription = "当前为学期成绩视图，点击切换为学分节点"
            binding.btnToggleGradeMode.iconTint = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(ctx, R.color.text_secondary)
            )
        }
    }
    private fun applyPanePaddings() {
        if (_binding == null) return
        val density = resources.displayMetrics.density
        val horizontalPad = (16 * density).toInt()
        val topPad = (if (lastHeaderHeightPx > 0) lastHeaderHeightPx else (115 * density).toInt()) + (12 * density).toInt()
        val bottomPad = lastBottomPaddingPx + (16 * density).toInt()

        when {
            isTabletLandscapeMode -> {
                binding.flGradesSwipeContainer.setPadding(horizontalPad, 0, horizontalPad, 0)
                binding.scrollGradesLeft.setPadding(0, topPad, 0, bottomPad)
                binding.rvGrades.setPadding(0, topPad, 0, bottomPad)
            }
            isCreditNodeMode -> {
                binding.flGradesSwipeContainer.setPadding(0, 0, 0, 0)
                binding.viewGradesHeaderSpacing.visibility = View.VISIBLE
                if (lastHeaderHeightPx > 0 && binding.viewGradesHeaderSpacing.layoutParams.height != lastHeaderHeightPx) {
                    binding.viewGradesHeaderSpacing.layoutParams.height = lastHeaderHeightPx
                    binding.viewGradesHeaderSpacing.requestLayout()
                }
                binding.scrollGrades.setPadding(horizontalPad, (12 * density).toInt(), horizontalPad, lastBottomPaddingPx)
                binding.scrollGradesLeft.setPadding(0, 0, 0, 0)
            }
            else -> {
                binding.flGradesSwipeContainer.setPadding(0, 0, 0, 0)
                binding.scrollGradesLeft.setPadding(0, 0, 0, 0)
                binding.rvGrades.setPadding(horizontalPad, topPad, horizontalPad, bottomPad)
            }
        }
    }

    /**
     * 加载缓存学业情况或联网拉取
     */
    fun showOrLoadAcademicProgress() {
        val inMemory = academicProgress ?: cacheManager.getAcademicProgressFromMemoryFast()?.let { fast ->
            fast.progress?.also {
                academicProgress = it
                academicUpdateTime = fast.updateTime
                if (it.coursesByCategory.isNotEmpty()) {
                    categoryCoursesMap.putAll(it.coursesByCategory.filterValues { list -> list.isNotEmpty() })
                }
            }
        }
        if (inMemory != null) {
            displayAcademicProgress(inMemory)
            if (academicUpdateTime > 0L) {
                binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(academicUpdateTime)
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    val updateTime = withContext(Dispatchers.IO) { cacheManager.getAcademicProgressUpdateTime() }
                    if (_binding == null) return@launch
                    academicUpdateTime = updateTime
                    binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(updateTime)
                }
            }
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val cachedBundle = withContext(Dispatchers.IO) {
                cacheManager.getAcademicProgressWithTime()
            }
            if (_binding == null) return@launch
            val cached = cachedBundle.progress
            if (cached != null) {
                academicProgress = cached
                academicUpdateTime = cachedBundle.updateTime
                if (cached.coursesByCategory.isNotEmpty()) {
                    categoryCoursesMap.putAll(cached.coursesByCategory.filterValues { it.isNotEmpty() })
                }
                displayAcademicProgress(cached)
                binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(cachedBundle.updateTime)
            } else {
                loadAcademicProgress(isManual = false)
            }
        }
    }

    /**
     * 联网刷新学业情况
     */
    fun loadAcademicProgress(isManual: Boolean = false) {
        if (_binding == null) return

        if (isManual) {
            categoryCoursesMap.clear()
            lastSupplementedKey = ""
            binding.swipeRefreshGrades.isRefreshing = true
        } else if (academicProgress == null) {
            binding.gradesProgressBar.visibility = View.VISIBLE
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val result = JwglClient.fetchAcademicProgress(context = requireContext())
            if (_binding == null) return@launch

            binding.gradesProgressBar.visibility = View.GONE
            binding.swipeRefreshGrades.isRefreshing = false

            result.onSuccess { progress ->
                val validCoursesMap = categoryCoursesMap.filterValues { it.isNotEmpty() }
                val fullProgress = progress.copy(coursesByCategory = validCoursesMap)
                academicProgress = fullProgress
                academicUpdateTime = fullProgress.updatedAt
                withContext(Dispatchers.IO) {
                    cacheManager.saveAcademicProgress(fullProgress)
                }
                if (_binding == null) return@onSuccess
                displayAcademicProgress(fullProgress)
                val updateTime = System.currentTimeMillis()
                binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(updateTime)
                if (isManual && isAdded) {
                    Toast.makeText(requireContext(), "学分节点已联网刷新", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { error ->
                if (!isAdded) return@launch
                val reason = error.getFriendlyErrorMessage("未知网络异常")
                Toast.makeText(requireContext(), "学分节点刷新失败: $reason", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun displayAcademicProgress(progress: AcademicProgress) {
        inProgressCreditsByNodeId = AcademicInProgressSupplementer.computeInProgressCreditsByNodeTree(progress)
        updateAcademicUI(progress)
        triggerAcademicInProgressSupplement(progress)
    }

    private fun triggerAcademicInProgressSupplement(progress: AcademicProgress) {
        val ctx = context ?: return
        val (curXnm, curXqm) = SemesterHelper.getCurrentSemester()
        val sid = AuthPreferences.currentStudentId(ctx)
        val supKey = "${sid}_${progress.updatedAt}_${curXnm}_${curXqm}"
        if (supKey == lastSupplementedKey || supplementJob?.isActive == true) return
        lastSupplementedKey = supKey
        val appCtx = ctx.applicationContext

        supplementJob = viewLifecycleOwner.lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val profile = cacheManager.getProfile(sid.ifBlank { null })
                AcademicInProgressSupplementer.supplementProgressWithCurrentTimetable(
                    context = appCtx,
                    progress = progress,
                    flatCourses = progress.coursesByCategory.values.flatten(),
                    studentGrade = profile?.grade.orEmpty(),
                    verifyUnloadedLeafOnline = true
                )
            }
            if (_binding == null || !isAdded) return@launch
            if (AuthPreferences.currentStudentId(appCtx) != sid) return@launch
            if (outcome.changed) {
                val updated = outcome.progress.copy(updatedAt = progress.updatedAt)
                academicProgress = updated
                categoryCoursesMap.clear()
                categoryCoursesMap.putAll(updated.coursesByCategory.filterValues { it.isNotEmpty() })
                inProgressCreditsByNodeId = AcademicInProgressSupplementer.computeInProgressCreditsByNodeTree(updated)
                withContext(Dispatchers.IO) {
                    cacheManager.saveAcademicProgress(updated, sid.ifBlank { null })
                }
                if (_binding != null && isCreditNodeMode) {
                    updateAcademicUI(updated)
                }
            }
        }
    }

    internal fun updateAcademicUI(progress: AcademicProgress) {
        if (_binding == null) return

        updateOverviewCards(
            GradesOverviewState(
                creditsTitle = "方案要求学分",
                creditsValue = String.format("%.1f", progress.required),
                avgScoreTitle = "已修读学分",
                avgScoreValue = String.format("%.1f", progress.earned),
                gpaTitle = "尚缺学分",
                gpaValue = String.format("%.1f", progress.missing)
            )
        )

        updateCreditNodeVisibility()

        if (isTabletLandscapeMode) {
            val flattenedCategories = flattenCreditCategories(progress.categories)
            if (selectedCategoryId.isEmpty() && flattenedCategories.isNotEmpty()) {
                selectedCategoryId = flattenedCategories.first().id
            }

            val currentCat = flattenedCategories.find { it.id == selectedCategoryId }
            binding.tvGradeSemester.text = currentCat?.name ?: "全部分类"

            if (currentCat != null) {
                loadCategoryCourses(currentCat.id)
            } else {
                academicCourseAdapter.submitList(emptyList())
                binding.tvGradesCountSummary.text = "共 0 门课程"
            }

            populateCreditNodeMasterList(progress)
        } else {
            binding.tvGradeSemester.text = if (progress.majorName.isNotEmpty()) progress.majorName else "培养方案学分"
            val totalCourses = categoryCoursesMap.values.sumOf { it.size }
            binding.tvGradesCountSummary.text = "共 ${progress.categories.size} 个模块"
            renderAcademicTree(progress)
        }
    }

    /**
     * 手机竖屏模式：一级一级可展开/折叠的培养方案树状图
     */
    internal val treeNodeViewsMap = mutableMapOf<String, LinearLayout>()

    internal val bindingOrNull get() = _binding
    private val treeRenderer by lazy { AcademicCreditTreeRenderer(this) }
    private val masterPaneBinder by lazy { GradesMasterPaneBinder(this) }

    private fun renderAcademicTree(progress: AcademicProgress) = treeRenderer.renderAcademicTree(progress)
    internal fun flattenCreditCategories(categories: List<CreditCategory>): List<CreditCategory> = treeRenderer.flattenCreditCategories(categories)
    internal fun loadCategoryCourses(categoryId: String) = treeRenderer.loadCategoryCourses(categoryId)
    fun showCreditCategoryPicker() {
        val progress = academicProgress ?: return
        val list = flattenCreditCategories(progress.categories)
        if (list.isEmpty()) {
            if (isAdded) Toast.makeText(requireContext(), "暂无学分节点数据", Toast.LENGTH_SHORT).show()
            return
        }

        val names = list.map { "${it.name} (${String.format("%.1f", it.earned)}/${String.format("%.1f", it.required)})" }
        val checkedIndex = list.indexOfFirst { it.id == selectedCategoryId }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择培养方案节点")
            .setSingleChoiceItems(names.toTypedArray(), checkedIndex) { dialog, which ->
                selectedCategoryId = list[which].id
                updateAcademicUI(progress)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    /**
     * 加载缓存成绩或发起网络拉取
     */
    fun showOrLoadGrades() {
        val inMemory = gradeReport ?: cacheManager.getGradesFromMemoryFast()?.let { fast ->
            fast.report?.also {
                gradeReport = it
                gradeUpdateTime = fast.updateTime
            }
        }
        if (inMemory != null) {
            displayGrades(inMemory)
            if (gradeUpdateTime > 0L) {
                binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(gradeUpdateTime)
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    val updateTime = withContext(Dispatchers.IO) { cacheManager.getGradesUpdateTime() }
                    if (_binding == null) return@launch
                    gradeUpdateTime = updateTime
                    binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(updateTime)
                }
            }
            return
        }

        portraitGradesAdapter.showPlaceholderIfEmpty()

        viewLifecycleOwner.lifecycleScope.launch {
            val cachedBundle = withContext(Dispatchers.IO) {
                cacheManager.getGradesWithTime()
            }
            if (_binding == null) return@launch
            val cached = cachedBundle.report
            if (cached != null) {
                gradeReport = cached
                gradeUpdateTime = cachedBundle.updateTime
                displayGrades(cached)
                binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(cachedBundle.updateTime)
            } else {
                loadGrades(isManual = false)
            }
        }
    }

    /**
     * 联网刷新成绩
     */
    fun loadGrades(isManual: Boolean = false) {
        if (_binding == null) return

        if (isManual) {
            binding.swipeRefreshGrades.isRefreshing = true
        } else if (gradeReport == null) {
            binding.gradesProgressBar.visibility = View.VISIBLE
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val result = JwglClient.fetchGrades(context = requireContext())
            if (_binding == null) return@launch

            binding.gradesProgressBar.visibility = View.GONE
            binding.swipeRefreshGrades.isRefreshing = false

            result.onSuccess { report ->
                gradeReport = report
                withContext(Dispatchers.IO) {
                    cacheManager.saveGrades(report)
                }
                if (_binding == null) return@onSuccess
                val updateTime = System.currentTimeMillis()
                gradeUpdateTime = updateTime
                displayGrades(report)
                binding.tvGradesSyncTime.text = cacheManager.formatUpdateTime(updateTime)
                if (isManual && isAdded) {
                    Toast.makeText(requireContext(), "成绩单已联网刷新", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { error ->
                if (!isAdded) return@launch
                val reason = error.getFriendlyErrorMessage("未知网络异常")
                Toast.makeText(requireContext(), "成绩联网刷新失败: $reason", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun displayGrades(report: GradeReport) {
        updateGradesUI(report)
    }

    internal fun updateGradesUI(report: GradeReport) {
        if (_binding == null) return
        updateCreditNodeVisibility()

        if (selectedGradeSemesterTitle.isEmpty()) {
            binding.tvGradeSemester.text = "全部学期"
            val overviewState = GradesOverviewState(
                creditsTitle = "累计修读学分",
                creditsValue = String.format("%.1f", report.totalCredits),
                avgScoreTitle = "加权平均分",
                avgScoreValue = String.format("%.2f", report.cumulativeWeightedScore),
                gpaTitle = "平均学分绩点",
                gpaValue = String.format("%.2f", report.cumulativeGpa)
            )
            updateOverviewCards(overviewState, updatePortraitAdapter = false)

            val allCourses = report.semesters.flatMap { it.courses }
            portraitGradesAdapter.submit(overviewState, allCourses)
            gradeAdapter.submitList(allCourses) {
                if (_binding != null && isTabletLandscapeMode) {
                    binding.rvGrades.scrollToPosition(0)
                }
            }
            binding.tvGradesCountSummary.text = "共 ${allCourses.size} 门课程"
        } else {
            val sem = report.semesters.find { it.semesterTitle == selectedGradeSemesterTitle }
            if (sem != null) {
                binding.tvGradeSemester.text = formatSemesterTitle(sem.semesterTitle)
                val overviewState = GradesOverviewState(
                    creditsTitle = "学期修读学分",
                    creditsValue = String.format("%.1f", sem.totalCredits),
                    avgScoreTitle = "学期加权均分",
                    avgScoreValue = String.format("%.2f", sem.weightedAverageScore),
                    gpaTitle = "学期学分绩点",
                    gpaValue = String.format("%.2f", sem.weightedGpa)
                )
                updateOverviewCards(overviewState, updatePortraitAdapter = false)

                portraitGradesAdapter.submit(overviewState, sem.courses)
                gradeAdapter.submitList(sem.courses) {
                    if (_binding != null && isTabletLandscapeMode) {
                        binding.rvGrades.scrollToPosition(0)
                    }
                }
                binding.tvGradesCountSummary.text = "本学期 ${sem.courses.size} 门课程"
            } else {
                selectedGradeSemesterTitle = ""
                updateGradesUI(report)
                return
            }
        }

        if (isTabletLandscapeMode) {
            populateGradesSemesterMasterList(report)
        }
    }

    /**
     * 弹出学期筛选对话框
     */
    fun showGradeSemesterPicker() {
        val report = gradeReport ?: return
        val semesters = report.semesters
        if (semesters.isEmpty()) {
            if (isAdded) Toast.makeText(requireContext(), "暂无学期成绩数据", Toast.LENGTH_SHORT).show()
            return
        }

        val options = mutableListOf<String>()
        options.add("全部学期 (汇总)")
        for (sem in semesters) {
            options.add(sem.semesterTitle)
        }

        val checkedIndex = if (selectedGradeSemesterTitle.isEmpty()) {
            0
        } else {
            val idx = semesters.indexOfFirst { it.semesterTitle == selectedGradeSemesterTitle }
            if (idx >= 0) idx + 1 else 0
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择成绩学期")
            .setSingleChoiceItems(options.toTypedArray(), checkedIndex) { dialog, which ->
                if (which == 0) {
                    selectedGradeSemesterTitle = ""
                } else {
                    selectedGradeSemesterTitle = semesters[which - 1].semesterTitle
                }
                updateGradesUI(report)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .safeShow()
    }

    /**
     * 由外部或 Intent 指定学期标题进行快速筛选
     */
    fun filterSemester(gradeSem: String) {
        val report = gradeReport
        selectedGradeSemesterTitle = when (gradeSem) {
            "ALL" -> ""
            "FIRST" -> report?.semesters?.firstOrNull()?.semesterTitle ?: ""
            else -> report?.semesters?.find { it.semesterTitle.contains(gradeSem) }?.semesterTitle ?: gradeSem
        }
        report?.let { updateGradesUI(it) }
    }

    /**
     * 根据当前屏幕可用宽度与平板横屏状态，自适应计算最优分栏数
     */
    private fun getOptimalSpanCount(): Int {
        val screenWidthDp = resources.configuration.screenWidthDp
        return if (isTabletLandscapeMode) {
            // 平板横屏：常驻左侧栏(265dp) + 内容内边距(32dp) + 左侧总览/学期主面板(~260-290dp)
            // 右侧课程列表可用宽度约为 (screenWidthDp - 587dp)
            // 小尺寸平板(如 Nexus 9, screenWidthDp=1024dp)右侧可用约 437dp：
            // 若分 2 列则单卡片仅 213dp，且全屏形成 3 栏极度拥挤；自适应为 1 列时卡片宽 437dp，舒展大方
            // 中大尺寸平板(>= 1200dp)右侧可用 >= 600dp，分 2 列
            // 超大平板或桌面模式(>= 1600dp)分 3 列
            when {
                screenWidthDp >= 1600 -> 3
                screenWidthDp >= 1200 -> 2
                else -> 1
            }
        } else {
            // 竖屏或手机模式（垂直堆叠布局，无常驻侧栏与主从面板）：
            // 手机(<600dp)采用单列；平板竖屏(>=600dp)分 2 列；大屏竖屏(>=900dp)分 3 列
            when {
                screenWidthDp >= 900 -> 3
                screenWidthDp >= 600 -> 2
                else -> 1
            }
        }
    }

    /**
     * 根据计算出的最优分栏数动态更新 RecyclerView 的 LayoutManager 与间距装饰
     */
    private fun updateRecyclerViewLayoutManager(spanCount: Int) {
        val useConcat = usesPortraitGradesRecycler()
        if (!GradesLayoutPerfHelper.shouldRebuildLayoutManager(
                appliedSpanCount = appliedSpanCount,
                targetSpanCount = spanCount,
                appliedConcatHeader = appliedUsesConcatHeader,
                targetConcatHeader = useConcat,
                hasLayoutManager = binding.rvGrades.layoutManager != null
            )
        ) {
            return
        }
        appliedSpanCount = spanCount
        appliedUsesConcatHeader = useConcat

        val density = resources.displayMetrics.density
        val spacingPx = (10 * density).toInt()

        gridSpacingDecoration?.let { binding.rvGrades.removeItemDecoration(it) }

        if (spanCount <= 1) {
            binding.rvGrades.layoutManager = LinearLayoutManager(requireContext())
            gridSpacingDecoration = null
        } else {
            val glm = GridLayoutManager(requireContext(), spanCount)
            if (useConcat) {
                glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        return GradesLayoutPerfHelper.spanSizeForPosition(
                            position = position,
                            spanCount = spanCount,
                            hasHeader = true
                        )
                    }
                }
            }
            binding.rvGrades.layoutManager = glm
            val decoration = object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: RecyclerView,
                    state: RecyclerView.State
                ) {
                    val position = parent.getChildAdapterPosition(view)
                    if (position == RecyclerView.NO_POSITION) return
                    val column = GradesLayoutPerfHelper.gridColumnForPosition(
                        position = position,
                        spanCount = spanCount,
                        hasHeader = useConcat
                    )
                    if (column < 0) return
                    outRect.left = column * spacingPx / spanCount
                    outRect.right = spacingPx - (column + 1) * spacingPx / spanCount
                }
            }
            binding.rvGrades.addItemDecoration(decoration)
            gridSpacingDecoration = decoration
        }
    }

    /**
     * 切换平板横竖屏双栏/单栏模式
     */
    fun updateTabletLandscapeMode(isTabletLandscape: Boolean) {
        isTabletLandscapeMode = isTabletLandscape
        if (_binding == null) return

        val density = resources.displayMetrics.density
        val screenWidthDp = resources.configuration.screenWidthDp

        if (isTabletLandscape) {
            val leftPaneWidthDp = if (screenWidthDp < 960) 260 else 290
            binding.scrollGradesLeft.layoutParams = LinearLayout.LayoutParams(
                (leftPaneWidthDp * density).toInt(),
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply {
                marginEnd = (18 * density).toInt()
            }
            binding.scrollGradesLeft.isNestedScrollingEnabled = true
            binding.cardGradesSemesterMaster.visibility = View.VISIBLE
            binding.ivGradeSemesterDropdown.visibility = View.GONE
            binding.btnSelectGradeSemester.isClickable = false
            binding.btnSelectGradeSemester.isFocusable = false

            updateCreditNodeVisibility()
            if (isCreditNodeMode) {
                academicProgress?.let { populateCreditNodeMasterList(it) }
            } else {
                gradeReport?.let { populateGradesSemesterMasterList(it) }
            }
        } else {
            binding.cardGradesSemesterMaster.visibility = View.GONE
            binding.ivGradeSemesterDropdown.visibility = View.VISIBLE
            binding.btnSelectGradeSemester.isClickable = true
            binding.btnSelectGradeSemester.isFocusable = true

            updateCreditNodeVisibility()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isTabletLandscape = (activity as? MainActivity)?.isTabletLandscapeModeActive()
            ?: TabletLayoutHelper.isTabletLandscape(requireContext(), newConfig)
        updateTabletLandscapeMode(isTabletLandscape)
    }

    /**
     * 适配底部导航栏 Padding 避让
     */
    fun applyBottomPadding(bottomPaddingPx: Int) {
        lastBottomPaddingPx = bottomPaddingPx
        if (_binding == null) return
        applyPanePaddings()
    }

    /**
     * 根据当前导航模式与布局同步左上角返回 / 侧栏按钮状态
     */
    fun syncDrawerButtonVisibility() {
        if (_binding == null) return
        val act = activity as? MainActivity
        val foldedInMore = act?.isGradesFoldedIntoMoreActive() == true
        val showDrawerBtn = act != null &&
            !act.isBottomBarModeActive() &&
            !act.isGuestModeActive() &&
            !act.isTabletLandscapeModeActive()
        when {
            foldedInMore -> {
                binding.btnOpenDrawerGrades.setImageResource(R.drawable.ic_arrow_back)
                binding.btnOpenDrawerGrades.contentDescription = "返回更多功能"
                binding.btnOpenDrawerGrades.visibility = View.VISIBLE
            }
            showDrawerBtn -> {
                binding.btnOpenDrawerGrades.setImageResource(R.drawable.ic_menu)
                binding.btnOpenDrawerGrades.contentDescription = "打开侧栏"
                binding.btnOpenDrawerGrades.visibility = View.VISIBLE
            }
            else -> {
                binding.btnOpenDrawerGrades.visibility = View.GONE
            }
        }
    }

    /**
     * 更新汉堡包侧边栏按纽可见性
     */
    fun updateDrawerButtonVisibility(visible: Boolean) {
        if (_binding == null) return
        binding.btnOpenDrawerGrades.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /**
     * 平板横屏左侧主从学期选择卡片填充
     */
    private fun populateGradesSemesterMasterList(report: GradeReport) = masterPaneBinder.populateGradesSemesterMasterList(report)
    internal fun updateMasterRowSelectionStyles() = masterPaneBinder.updateMasterRowSelectionStyles()
    private fun populateCreditNodeMasterList(progress: AcademicProgress) = masterPaneBinder.populateCreditNodeMasterList(progress)
    private fun queryAndShowRanking() {
        if (!isAdded) return
        val isDemo = cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive
        val studentId = if (isDemo) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.DEMO_STUDENT_ID
        } else {
            AuthPreferences(requireContext()).getStudentId()
        }

        if (studentId.isEmpty()) {
            Toast.makeText(requireContext(), "未检测到学号，请重新登录", Toast.LENGTH_SHORT).show()
            return
        }

        val cached = cacheManager.getRankingHistory(studentId)
        val hasCache = cached != null && cached.snapshots.isNotEmpty()

        if (isDemo && hasCache) {
            showOrUpdateRankingSheet(cached!!, isRefreshing = false, studentId = studentId)
            return
        }

        if (hasCache) {
            val sheet = showOrUpdateRankingSheet(cached!!, isRefreshing = true, studentId = studentId)
            refreshRankingInBackground(studentId = studentId, existingSheet = sheet, existingCache = cached, progressDialog = null)
        } else {
            val progressDialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle("正在查询排名")
                .setMessage("正在向教务系统请求历年排名统计，请稍候...")
                .setCancelable(false)
                .create()
            progressDialog.show()
            refreshRankingInBackground(studentId = studentId, existingSheet = null, existingCache = null, progressDialog = progressDialog)
        }
    }

    private fun refreshRankingInBackground(
        studentId: String,
        existingSheet: RankingHostDialog?,
        existingCache: RankingHistoryReport?,
        progressDialog: androidx.appcompat.app.AlertDialog?
    ) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = fetchRankingWithPdfFallback(studentId)
                progressDialog?.dismiss()

                if (!isAdded) return@launch

                result.onSuccess { freshReport ->
                    val shouldOverwriteCache = freshReport.source != RankingDataSource.PDF_FALLBACK ||
                        existingCache == null ||
                        existingCache.source == RankingDataSource.PDF_FALLBACK

                    if (shouldOverwriteCache) {
                        cacheManager.saveRankingHistory(freshReport, studentId)
                    }

                    // 避免瞬态故障降级 PDF 覆盖已有历年接口缓存
                    val displayReport = if (!shouldOverwriteCache && existingCache != null) {
                        Toast.makeText(requireContext(), "统计接口暂不可用，已保留本地历年数据", Toast.LENGTH_SHORT).show()
                        existingCache
                    } else {
                        freshReport
                    }

                    val activeSheet = findActiveRankingHost() ?: existingSheet
                    if (activeSheet != null && activeSheet.isOverlayAdded) {
                        activeSheet.updateReport(displayReport, refreshing = false)
                    } else {
                        showOrUpdateRankingSheet(displayReport, isRefreshing = false, studentId = studentId)
                    }
                }.onFailure { error ->
                    val activeSheet = findActiveRankingHost() ?: existingSheet
                    if (activeSheet != null && activeSheet.isOverlayAdded) {
                        activeSheet.setRefreshing(false)
                        Toast.makeText(requireContext(), error.getFriendlyErrorMessage("刷新失败，已显示本地缓存"), Toast.LENGTH_SHORT).show()
                    } else {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle("查询失败")
                            .setMessage("未能获取排名数据：${error.message ?: "网络连接异常"}")
                            .setPositiveButton("确定", null)
                            .safeShow()
                    }
                }
            } catch (e: Exception) {
                progressDialog?.dismiss()
                if (isAdded) {
                    val activeSheet = findActiveRankingHost() ?: existingSheet
                    activeSheet?.setRefreshing(false)
                    Toast.makeText(requireContext(), e.getFriendlyErrorMessage("排名查询失败，请稍后重试"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * 优先通过历年成绩排名统计接口（N309110）获取结构化 JSON；
     * 若接口异常或暂无记录，则静默降级至下载官方排名证明 PDF 并本地解析。
     */
    private suspend fun fetchRankingWithPdfFallback(studentId: String): Result<RankingHistoryReport> {
        val ctx = context ?: return Result.failure(IllegalStateException("页面已销毁"))

        // 不在请求前从 WebView 反向覆盖 Cookie，避免陈旧 JSESSIONID 污染 JwglClient 现有会话导致 HTTP 901
        val apiResult = JwglClient.fetchRankingHistory(ctx)
        if (apiResult.isSuccess) {
            return apiResult
        }

        val apiError = apiResult.exceptionOrNull()
        Log.w("GradesFragment", "cjpmtj ranking API failed, falling back to PDF parser: ${apiError?.message}")

        val tempFile = File(ctx.cacheDir, "temp_ranking_${System.currentTimeMillis()}.pdf")
        return try {
            val dlResult = JwglClient.downloadGradeDocument(
                context = ctx,
                docType = GradeDocumentType.RANKING_CERTIFICATE,
                destinationFile = tempFile,
                studentId = studentId
            )
            if (dlResult.isFailure) {
                return Result.failure(apiError ?: dlResult.exceptionOrNull() ?: IllegalStateException("网络连接异常"))
            }

            val downloadedFile = dlResult.getOrNull() ?: tempFile
            val profile = cacheManager.getProfile()
            val parseResult = withContext(Dispatchers.Default) {
                RankingPdfParser.parse(downloadedFile, profile)
            }
            parseResult.map { info -> RankingHistoryReport.fromPdfInfo(info) }
        } finally {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Exception) {}
        }
    }

    private fun setupSecondaryBackStackListener() {
        childFragmentManager.addOnBackStackChangedListener {
            val count = childFragmentManager.backStackEntryCount
            val b = _binding
            if (count > 0) {
                secondaryHideToken++
                b?.flGradesSecondaryContainer?.apply {
                    visibility = View.VISIBLE
                    isClickable = true
                    isFocusable = true
                }
                b?.swipeRefreshGrades?.isEnabled = false
            } else {
                val token = ++secondaryHideToken
                b?.swipeRefreshGrades?.isEnabled = true
                val container = b?.flGradesSecondaryContainer
                if (container != null && container.visibility == View.VISIBLE) {
                    container.isClickable = false
                    container.isFocusable = false
                    container.postDelayed({
                        if (secondaryHideToken == token && isAdded && childFragmentManager.backStackEntryCount == 0) {
                            _binding?.flGradesSecondaryContainer?.visibility = View.GONE
                        }
                    }, 240L)
                }
            }
            (activity as? MainActivity)?.syncBottomNavVisibility()
        }
    }

    fun hasBackStack(): Boolean = isAdded && childFragmentManager.backStackEntryCount > 0

    fun handleBackPressed(): Boolean {
        if (!isAdded) return false
        val rankingFrag = childFragmentManager.findFragmentByTag(RankingFragment.TAG) as? RankingFragment
        if (rankingFrag != null && rankingFrag.isAdded && rankingFrag.handleBackPressed()) {
            return true
        }
        if (childFragmentManager.backStackEntryCount > 0) {
            childFragmentManager.popBackStack()
            return true
        }
        return false
    }

    fun clearBackStack() {
        if (!isAdded) return
        secondaryHideToken++
        while (childFragmentManager.backStackEntryCount > 0) {
            childFragmentManager.popBackStackImmediate()
        }
        _binding?.flGradesSecondaryContainer?.apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        _binding?.swipeRefreshGrades?.isEnabled = true
        (activity as? MainActivity)?.syncBottomNavVisibility()
    }

    internal fun closeRankingPage() {
        if (isAdded && childFragmentManager.backStackEntryCount > 0) {
            childFragmentManager.popBackStack()
        }
    }

    internal fun refreshRankingFromPage(host: RankingHostDialog) {
        if (!isAdded) return
        val isDemo = cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive
        val studentId = if (isDemo) {
            cn.edu.usst.jwgl.data.demo.DemoModeManager.DEMO_STUDENT_ID
        } else {
            AuthPreferences(requireContext()).getStudentId()
        }
        if (studentId.isEmpty()) {
            host.setRefreshing(false)
            Toast.makeText(requireContext(), "未检测到学号，请重新登录", Toast.LENGTH_SHORT).show()
            return
        }
        refreshRankingInBackground(
            studentId = studentId,
            existingSheet = host,
            existingCache = cacheManager.getRankingHistory(studentId),
            progressDialog = null
        )
    }

    internal fun openGradeReportsFromRanking() {
        (activity as? MainActivity)?.switchTab(MainActivity.MainTab.GRADE_REPORTS)
    }

    private fun findActiveRankingHost(): RankingHostDialog? {
        return childFragmentManager.findFragmentByTag(RankingFragment.TAG) as? RankingHostDialog
    }

    private fun showOrUpdateRankingSheet(
        report: RankingHistoryReport,
        isRefreshing: Boolean,
        studentId: String
    ): RankingHostDialog {
        val existingFragment = childFragmentManager.findFragmentByTag(RankingFragment.TAG) as? RankingFragment
        val host: RankingHostDialog = existingFragment
            ?: RankingFragment.newInstance(report, isRefreshing)

        host.onRefreshRequested = {
            if (isAdded) {
                refreshRankingInBackground(
                    studentId = studentId,
                    existingSheet = host,
                    existingCache = cacheManager.getRankingHistory(studentId),
                    progressDialog = null
                )
            }
        }
        host.onOpenCertificateRequested = {
            openGradeReportsFromRanking()
        }

        if (existingFragment != null && existingFragment.isAdded) {
            host.updateReport(report, isRefreshing)
        } else {
            try {
                _binding?.flGradesSecondaryContainer?.apply {
                    visibility = View.VISIBLE
                    isClickable = true
                    isFocusable = true
                }
                _binding?.swipeRefreshGrades?.isEnabled = false
                childFragmentManager.beginTransaction()
                    .setCustomAnimations(
                        R.anim.fragment_slide_in_right,
                        R.anim.fragment_slide_out_left,
                        R.anim.fragment_slide_in_left,
                        R.anim.fragment_slide_out_right
                    )
                    .replace(R.id.flGradesSecondaryContainer, host as RankingFragment, RankingFragment.TAG)
                    .addToBackStack(RankingFragment.TAG)
                    .commitAllowingStateLoss()
                (activity as? MainActivity)?.syncBottomNavVisibility()
            } catch (e: Exception) {
                Log.e("GradesFragment", "Failed to open RankingFragment", e)
            }
        }
        return host
    }

    internal fun formatSemesterTitle(title: String): String {
        val singleLine = title.replace("\r\n", " ").replace("\n", " ").replace(Regex("\\s+"), " ").trim()
        val regex = Regex("(\\d{4}-\\d{4}学年)\\s*(第.+?学期)")
        return if (regex.containsMatchIn(singleLine)) {
            singleLine.replace(regex, "$1 $2")
        } else {
            singleLine.replace("学年", "学年 ")
        }
    }

    private fun MaterialAlertDialogBuilder.safeShow() {
        val act = activity ?: return
        if (!act.isFinishing && !act.isDestroyed && isAdded) {
            try {
                show()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    companion object {
        fun newInstance(): GradesFragment = GradesFragment()
    }
}
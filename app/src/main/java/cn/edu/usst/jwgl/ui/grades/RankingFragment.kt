package cn.edu.usst.jwgl.ui.grades

import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.remote.PostgradStatsManager
import cn.edu.usst.jwgl.databinding.FragmentRankingPhoneBinding
import cn.edu.usst.jwgl.databinding.FragmentRankingTabletBinding
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.util.TabletLayoutHelper
import kotlinx.coroutines.launch

/**
 * 统一二级页面：学业排名统计（手机端单栏全屏页 / 平板横屏双栏页）。
 * 托管在 [GradesFragment] 的 `flGradesSecondaryContainer` 中，统一由 [RankingViewController] 渲染。
 */
class RankingFragment : Fragment(), RankingHostDialog {

    private var rootContainer: FrameLayout? = null
    private var phoneBinding: FragmentRankingPhoneBinding? = null
    private var tabletBinding: FragmentRankingTabletBinding? = null
    private var currentIsTabletMode: Boolean = false

    private val controller by lazy {
        RankingViewController(
            contextProvider = { context },
            defaultHistoryExpanded = false,
            onDismiss = {
                (parentFragment as? GradesFragment)?.closeRankingPage()
                    ?: parentFragmentManager.popBackStack()
            },
            onRefresh = {
                val callback = onRefreshRequested
                if (callback != null) {
                    callback.invoke()
                } else {
                    (parentFragment as? GradesFragment)?.refreshRankingFromPage(this)
                }
            },
            onOpenCertificate = {
                val callback = onOpenCertificateRequested
                if (callback != null) {
                    callback.invoke()
                } else {
                    (parentFragment as? GradesFragment)?.openGradeReportsFromRanking()
                }
            }
        )
    }

    override val isOverlayAdded: Boolean
        get() = isAdded

    override var onRefreshRequested: (() -> Unit)? = null
    override var onOpenCertificateRequested: (() -> Unit)? = null

    companion object {
        const val TAG = "RankingFragment"
        private const val ARG_REPORT = "arg_ranking_report"
        private const val ARG_REFRESHING = "arg_ranking_refreshing"

        fun newInstance(
            report: RankingHistoryReport,
            isRefreshing: Boolean = false
        ): RankingFragment {
            return RankingFragment().apply {
                arguments = Bundle().apply {
                    putSerializable(ARG_REPORT, report)
                    putBoolean(ARG_REFRESHING, isRefreshing)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val argReport = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arguments?.getSerializable(ARG_REPORT, RankingHistoryReport::class.java)
        } else {
            arguments?.getSerializable(ARG_REPORT) as? RankingHistoryReport
        }
        val refreshing = arguments?.getBoolean(ARG_REFRESHING, false) ?: false
        if (argReport != null) {
            controller.initState(argReport, refreshing)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val frame = FrameLayout(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(ContextCompat.getColor(context, R.color.background))
            isClickable = true
            isFocusable = true
        }
        rootContainer = frame
        inflateAndAttach(inflater, frame, TabletLayoutHelper.isTabletLandscape(requireContext()))
        return frame
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ViewCompat.requestApplyInsets(view)

        viewLifecycleOwner.lifecycleScope.launch {
            val updated = PostgradStatsManager.fetchStatsIfStale(requireContext())
            if (updated && isAdded) {
                controller.updatePostgradStats(PostgradStatsManager.getStats(requireContext()))
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val frame = rootContainer ?: return
        val ctx = context ?: return
        val shouldBeTablet = TabletLayoutHelper.isTabletLandscape(ctx, newConfig)
        if (shouldBeTablet != currentIsTabletMode) {
            controller.detach()
            phoneBinding = null
            tabletBinding = null
            frame.removeAllViews()
            inflateAndAttach(LayoutInflater.from(ctx), frame, shouldBeTablet)
            ViewCompat.requestApplyInsets(frame)
        }
    }

    private fun inflateAndAttach(
        inflater: LayoutInflater,
        frame: FrameLayout,
        useTablet: Boolean
    ) {
        currentIsTabletMode = useTablet
        val density = resources.displayMetrics.density
        val mainAct = activity as? MainActivity
        val fallbackTopPad = mainAct?.getStatusTopPad() ?: (32 * density).toInt()

        if (useTablet) {
            val b = FragmentRankingTabletBinding.inflate(inflater, frame, true)
            tabletBinding = b
            val headerPadH = (20 * density).toInt()
            val headerPadV = (12 * density).toInt()
            val bodyPadH = (24 * density).toInt()
            val bodyPadV = (18 * density).toInt()

            b.llTabletRankingHeader.setPadding(headerPadH, fallbackTopPad, headerPadH, headerPadV)
            ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                val bottomInset = maxOf(bars.bottom, ime.bottom)
                b.llTabletRankingHeader.setPadding(
                    headerPadH + bars.left,
                    headerPadV + bars.top,
                    headerPadH + bars.right,
                    headerPadV
                )
                b.llTabletRankingBody.setPadding(
                    bodyPadH + bars.left,
                    bodyPadV,
                    bodyPadH + bars.right,
                    bodyPadV + bottomInset
                )
                insets
            }

            controller.attach(
                RankingViewRefs(
                    tvRankingPageTitle = b.tvRankingPageTitle,
                    llRankingHeaderActions = null,
                    tvRankingSourceBadge = b.tvRankingSourceBadge,
                    tvRankingMajorGrade = b.tvRankingMajorGrade,
                    btnRankingRefresh = b.btnRankingRefresh,
                    btnRankingClose = b.btnRankingClose,
                    llMetricToggle = b.llMetricToggle,
                    tabRankingGpa = b.tabRankingGpa,
                    tabRankingWeighted = b.tabRankingWeighted,
                    tvHeroRankLabel = b.tvHeroRankLabel,
                    llDeltaBadge = b.llDeltaBadge,
                    ivDeltaIcon = b.ivDeltaIcon,
                    tvDeltaText = b.tvDeltaText,
                    tvRankingNum = b.tvRankingNum,
                    tvRankingTotal = b.tvRankingTotal,
                    llHeroScoreBlock = b.llHeroScoreBlock,
                    tvHeroScoreLabel = b.tvHeroScoreLabel,
                    tvHeroScoreValue = b.tvHeroScoreValue,
                    tvRankingPercentile = b.tvRankingPercentile,
                    barRankingPercentile = b.barRankingPercentile,
                    viewScopeDivider = b.viewScopeDivider,
                    llScopeStrip = b.llScopeStrip,
                    tvScopeClass = b.tvScopeClass,
                    tvScopeCollege = b.tvScopeCollege,
                    viewPostgradScopeDivider = b.viewPostgradScopeDivider,
                    llScopePostgrad = b.llScopePostgrad,
                    tvScopePostgradLabel = b.tvScopePostgradLabel,
                    tvScopePostgrad = b.tvScopePostgrad,
                    cardRankingTrend = b.cardRankingTrend,
                    btnChartModePct = b.btnChartModePct,
                    btnChartModeValue = b.btnChartModeValue,
                    rankingTrendChart = b.rankingTrendChart,
                    tvSelectedSnapshotHint = b.tvSelectedSnapshotHint,
                    tvChartAxisHint = b.tvChartAxisHint,
                    tvHistoryToggleTitle = b.tvHistoryToggleTitle,
                    llHistoryToggleRow = null,
                    ivHistoryChevron = null,
                    llHistoryListContainer = b.llHistoryListContainer,
                    tvPdfFallbackHint = b.tvPdfFallbackHint,
                    progressRankingSync = b.progressRankingSync,
                    tvRankingFooterTime = b.tvRankingFooterTime,
                    btnRankingCertificate = b.btnRankingCertificate,
                    cardHistorySection = b.cardHistorySection,
                    postgradPanel = b.includePostgradPanel,
                    postgradPanelHost = b.includePostgradPanel.llPostgradDetailPanel,
                    rankingMainGroup = null,
                    rightTrendGroup = b.llTabletRightTrendGroup,
                    scrollContainer = null,
                    isTabletMode = true
                )
            )
        } else {
            val b = FragmentRankingPhoneBinding.inflate(inflater, frame, true)
            phoneBinding = b
            val headerPadH = (12 * density).toInt()
            val headerPadV = (10 * density).toInt()
            val contentPadH = (16 * density).toInt()
            val contentPadTop = (14 * density).toInt()
            val contentPadBottom = (24 * density).toInt()
            val pgPadTop = (12 * density).toInt()
            val pgPadBottom = (12 * density).toInt()

            b.llRankingHeader.setPadding(headerPadH, fallbackTopPad, headerPadH, headerPadV)
            ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                val bottomInsetWithIme = maxOf(bars.bottom, ime.bottom)
                b.llRankingHeader.setPadding(
                    headerPadH + bars.left,
                    headerPadV + bars.top,
                    headerPadH + bars.right,
                    headerPadV
                )
                b.llRankingMainContent.setPadding(
                    contentPadH,
                    contentPadTop,
                    contentPadH,
                    contentPadBottom + bars.bottom
                )
                b.llPhonePostgradHost.setPadding(
                    contentPadH + bars.left,
                    pgPadTop,
                    contentPadH + bars.right,
                    pgPadBottom + bottomInsetWithIme
                )
                insets
            }

            controller.attach(
                RankingViewRefs(
                    tvRankingPageTitle = b.tvRankingPageTitle,
                    llRankingHeaderActions = b.llRankingHeaderActions,
                    tvRankingSourceBadge = b.tvRankingSourceBadge,
                    tvRankingMajorGrade = b.tvRankingMajorGrade,
                    btnRankingRefresh = b.btnRankingRefresh,
                    btnRankingClose = b.btnRankingClose,
                    llMetricToggle = b.llMetricToggle,
                    tabRankingGpa = b.tabRankingGpa,
                    tabRankingWeighted = b.tabRankingWeighted,
                    tvHeroRankLabel = b.tvHeroRankLabel,
                    llDeltaBadge = b.llDeltaBadge,
                    ivDeltaIcon = b.ivDeltaIcon,
                    tvDeltaText = b.tvDeltaText,
                    tvRankingNum = b.tvRankingNum,
                    tvRankingTotal = b.tvRankingTotal,
                    llHeroScoreBlock = b.llHeroScoreBlock,
                    tvHeroScoreLabel = b.tvHeroScoreLabel,
                    tvHeroScoreValue = b.tvHeroScoreValue,
                    tvRankingPercentile = b.tvRankingPercentile,
                    barRankingPercentile = b.barRankingPercentile,
                    viewScopeDivider = b.viewScopeDivider,
                    llScopeStrip = b.llScopeStrip,
                    tvScopeClass = b.tvScopeClass,
                    tvScopeCollege = b.tvScopeCollege,
                    viewPostgradScopeDivider = b.viewPostgradScopeDivider,
                    llScopePostgrad = b.llScopePostgrad,
                    tvScopePostgradLabel = b.tvScopePostgradLabel,
                    tvScopePostgrad = b.tvScopePostgrad,
                    cardRankingTrend = b.cardRankingTrend,
                    btnChartModePct = b.btnChartModePct,
                    btnChartModeValue = b.btnChartModeValue,
                    rankingTrendChart = b.rankingTrendChart,
                    tvSelectedSnapshotHint = b.tvSelectedSnapshotHint,
                    tvChartAxisHint = b.tvChartAxisHint,
                    tvHistoryToggleTitle = b.tvHistoryToggleTitle,
                    llHistoryToggleRow = b.llHistoryToggleRow,
                    ivHistoryChevron = b.ivHistoryChevron,
                    llHistoryListContainer = b.llHistoryListContainer,
                    tvPdfFallbackHint = b.tvPdfFallbackHint,
                    progressRankingSync = b.progressRankingSync,
                    tvRankingFooterTime = b.tvRankingFooterTime,
                    btnRankingCertificate = b.btnRankingCertificate,
                    cardHistorySection = null,
                    postgradPanel = b.includePostgradPanel,
                    postgradPanelHost = b.llPhonePostgradHost,
                    rankingMainGroup = b.scrollRankingSheet,
                    rightTrendGroup = null,
                    scrollContainer = b.scrollRankingSheet,
                    isTabletMode = false
                )
            )
        }
    }

    fun handleBackPressed(): Boolean = controller.handleBackPressed()

    override fun onDestroyView() {
        controller.detach()
        phoneBinding = null
        tabletBinding = null
        rootContainer = null
        super.onDestroyView()
    }

    override fun updateReport(newReport: RankingHistoryReport, refreshing: Boolean) {
        arguments?.putSerializable(ARG_REPORT, newReport)
        arguments?.putBoolean(ARG_REFRESHING, refreshing)
        controller.updateReport(newReport, refreshing)
    }

    override fun setRefreshing(refreshing: Boolean) {
        arguments?.putBoolean(ARG_REFRESHING, refreshing)
        controller.setRefreshing(refreshing)
    }
}

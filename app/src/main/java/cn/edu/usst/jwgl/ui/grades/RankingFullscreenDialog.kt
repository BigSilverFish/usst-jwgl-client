package cn.edu.usst.jwgl.ui.grades

import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.databinding.DialogRankingTabletBinding

/**
 * 平板横屏专属：全屏双栏学业排名统计页面。
 * 复用 [RankingViewController]，与手机端底部弹窗保持状态与交互一致。
 */
class RankingFullscreenDialog : DialogFragment(), RankingHostDialog {

    private var _binding: DialogRankingTabletBinding? = null
    private val binding get() = _binding!!

    private val controller = RankingViewController(
        contextProvider = { context },
        defaultHistoryExpanded = true,
        onDismiss = { dismissAllowingStateLoss() },
        onRefresh = { onRefreshRequested?.invoke() },
        onOpenCertificate = { onOpenCertificateRequested?.invoke() }
    )

    override val isOverlayAdded: Boolean
        get() = isAdded

    override var onRefreshRequested: (() -> Unit)? = null
    override var onOpenCertificateRequested: (() -> Unit)? = null

    companion object {
        const val TAG = "RankingFullscreenDialog"
        private const val ARG_REPORT = "arg_ranking_report"
        private const val ARG_REFRESHING = "arg_ranking_refreshing"

        fun newInstance(
            report: RankingHistoryReport,
            isRefreshing: Boolean = false
        ): RankingFullscreenDialog {
            return RankingFullscreenDialog().apply {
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
        setStyle(STYLE_NO_TITLE, R.style.Theme_UsstJwgl)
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
        _binding = DialogRankingTabletBinding.inflate(inflater, container, false)
        return binding.root
    }

    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Activity)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            val isDarkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = if (!isDarkMode && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                Color.parseColor("#55000000")
            } else {
                Color.TRANSPARENT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                isNavigationBarContrastEnforced = false
            }
            val insetsController = WindowCompat.getInsetsController(this, decorView)
            insetsController.isAppearanceLightStatusBars = !isDarkMode
            insetsController.isAppearanceLightNavigationBars = !isDarkMode
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val density = resources.displayMetrics.density
        val headerBasePadH = (20 * density).toInt()
        val headerBasePadV = (12 * density).toInt()
        val bodyBasePadH = (24 * density).toInt()
        val bodyBasePadV = (18 * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.llTabletRankingHeader.setPadding(
                headerBasePadH + bars.left,
                headerBasePadV + bars.top,
                headerBasePadH + bars.right,
                headerBasePadV
            )
            binding.llTabletRankingBody.setPadding(
                bodyBasePadH + bars.left,
                bodyBasePadV,
                bodyBasePadH + bars.right,
                bodyBasePadV + bars.bottom
            )
            insets
        }

        val b = binding
        controller.attach(
            RankingViewRefs(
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
                progressRankingPercentile = b.progressRankingPercentile,
                viewScopeDivider = b.viewScopeDivider,
                llScopeStrip = b.llScopeStrip,
                tvScopeClass = b.tvScopeClass,
                tvScopeCollege = b.tvScopeCollege,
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
                btnRankingConfirm = null,
                cardHistorySection = b.cardHistorySection
            )
        )
    }

    override fun onDestroyView() {
        controller.detach()
        super.onDestroyView()
        _binding = null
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

package cn.edu.usst.jwgl.ui.grades

import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.databinding.DialogRankingBottomSheetBinding
import cn.edu.usst.jwgl.util.TabletLayoutHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * 手机端（及平板竖屏）：学业排名统计底部面板。
 * 渲染逻辑由 [RankingViewController] 统一托管，与平板横屏全屏页面保持一致。
 */
class RankingBottomSheetDialog : BottomSheetDialogFragment(), RankingHostDialog {

    private var _binding: DialogRankingBottomSheetBinding? = null
    private val binding get() = _binding!!

    private val controller = RankingViewController(
        contextProvider = { context },
        defaultHistoryExpanded = false,
        onDismiss = { dismissAllowingStateLoss() },
        onRefresh = { onRefreshRequested?.invoke() },
        onOpenCertificate = { onOpenCertificateRequested?.invoke() }
    )

    override val isOverlayAdded: Boolean
        get() = isAdded

    override var onRefreshRequested: (() -> Unit)? = null
    override var onOpenCertificateRequested: (() -> Unit)? = null

    companion object {
        const val TAG = "RankingBottomSheetDialog"
        private const val ARG_REPORT = "arg_ranking_report"
        private const val ARG_REFRESHING = "arg_ranking_refreshing"

        fun newInstance(
            report: RankingHistoryReport,
            isRefreshing: Boolean = false
        ): RankingBottomSheetDialog {
            return RankingBottomSheetDialog().apply {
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
        _binding = DialogRankingBottomSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundResource(android.R.color.transparent)
        TabletLayoutHelper.setupBottomSheetForLargeScreen(dialog, requireContext())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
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
                llHistoryToggleRow = b.llHistoryToggleRow,
                ivHistoryChevron = b.ivHistoryChevron,
                llHistoryListContainer = b.llHistoryListContainer,
                tvPdfFallbackHint = b.tvPdfFallbackHint,
                progressRankingSync = b.progressRankingSync,
                tvRankingFooterTime = b.tvRankingFooterTime,
                btnRankingCertificate = b.btnRankingCertificate,
                btnRankingConfirm = b.btnRankingConfirm,
                cardHistorySection = null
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

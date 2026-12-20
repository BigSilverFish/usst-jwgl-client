package cn.edu.usst.jwgl.ui.grades

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.MajorChangeType
import cn.edu.usst.jwgl.data.model.RankingDataSource
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.model.RankingMajorChangeClassifier
import cn.edu.usst.jwgl.data.model.RankingMetric
import cn.edu.usst.jwgl.data.model.RankingSnapshot
import cn.edu.usst.jwgl.databinding.DialogRankingBottomSheetBinding
import cn.edu.usst.jwgl.ui.view.RankingTrendChartView
import cn.edu.usst.jwgl.util.TabletLayoutHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.util.Locale
import kotlin.math.abs

/**
 * 方案 A：学业排名统计底部面板
 * - 支持 加权绩点 (GPA) / 加权平均分 双口径切换
 * - 展示 专业 / 班级 / 学院 三级排名（不含算术平均分）
 * - 支持原生 Canvas 历年变化折线图（排位% / 数值）及大类分流分割标注
 * - 支持展开历年快照明细、手动刷新、直达红章证明页
 */
class RankingBottomSheetDialog : BottomSheetDialogFragment() {

    private var _binding: DialogRankingBottomSheetBinding? = null
    private val binding get() = _binding!!

    private var report: RankingHistoryReport = RankingHistoryReport()
    private var selectedMetric: RankingMetric = RankingMetric.GPA
    private var chartMode: RankingTrendChartView.ChartMode = RankingTrendChartView.ChartMode.PERCENTILE
    private var selectedIndex: Int = 0
    private var historyExpanded: Boolean = false
    private var isRefreshing: Boolean = false

    var onRefreshRequested: (() -> Unit)? = null
    var onOpenCertificateRequested: (() -> Unit)? = null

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
        if (argReport != null) {
            report = argReport
            selectedIndex = (report.snapshots.size - 1).coerceAtLeast(0)
        }
        isRefreshing = arguments?.getBoolean(ARG_REFRESHING, false) ?: false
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
        setupListeners()
        render()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun updateReport(newReport: RankingHistoryReport, refreshing: Boolean = false) {
        val wasAtLatest = report.snapshots.isEmpty() || selectedIndex >= report.snapshots.lastIndex
        report = newReport
        isRefreshing = refreshing
        selectedIndex = if (wasAtLatest) {
            (newReport.snapshots.size - 1).coerceAtLeast(0)
        } else {
            selectedIndex.coerceIn(0, (newReport.snapshots.size - 1).coerceAtLeast(0))
        }
        if (selectedMetric == RankingMetric.WEIGHTED_SCORE && !newReport.hasWeightedScoreData) {
            selectedMetric = RankingMetric.GPA
        }
        arguments?.putSerializable(ARG_REPORT, newReport)
        arguments?.putBoolean(ARG_REFRESHING, refreshing)
        if (_binding != null) render()
    }

    fun setRefreshing(refreshing: Boolean) {
        isRefreshing = refreshing
        arguments?.putBoolean(ARG_REFRESHING, refreshing)
        if (_binding != null) renderSyncState()
    }

    private fun setupListeners() {
        binding.btnRankingClose.setOnClickListener { dismiss() }
        binding.btnRankingConfirm.setOnClickListener { dismiss() }

        binding.btnRankingCertificate.setOnClickListener {
            dismiss()
            onOpenCertificateRequested?.invoke()
        }

        binding.btnRankingRefresh.setOnClickListener {
            if (!isRefreshing) {
                setRefreshing(true)
                onRefreshRequested?.invoke()
            }
        }

        binding.tabRankingGpa.setOnClickListener {
            if (selectedMetric != RankingMetric.GPA) {
                selectedMetric = RankingMetric.GPA
                render()
            }
        }

        binding.tabRankingWeighted.setOnClickListener {
            if (selectedMetric != RankingMetric.WEIGHTED_SCORE && report.hasWeightedScoreData) {
                selectedMetric = RankingMetric.WEIGHTED_SCORE
                render()
            }
        }

        binding.btnChartModePct.setOnClickListener {
            if (chartMode != RankingTrendChartView.ChartMode.PERCENTILE) {
                chartMode = RankingTrendChartView.ChartMode.PERCENTILE
                renderTrendSection()
            }
        }

        binding.btnChartModeValue.setOnClickListener {
            if (chartMode != RankingTrendChartView.ChartMode.VALUE) {
                chartMode = RankingTrendChartView.ChartMode.VALUE
                renderTrendSection()
            }
        }

        binding.rankingTrendChart.setOnPointSelectedListener { index ->
            if (index in report.snapshots.indices) {
                selectedIndex = index
                render()
            }
        }

        binding.llHistoryToggleRow.setOnClickListener {
            historyExpanded = !historyExpanded
            renderHistoryList()
        }
    }

    private fun render() {
        val b = _binding ?: return
        val ctx = context ?: return
        val snapshots = report.snapshots
        if (snapshots.isEmpty()) {
            dismissAllowingStateLoss()
            return
        }

        val safeIdx = selectedIndex.coerceIn(0, snapshots.lastIndex)
        selectedIndex = safeIdx
        val current = snapshots[safeIdx]
        val previous = if (safeIdx > 0) snapshots[safeIdx - 1] else null

        val isPdfOnly = report.source == RankingDataSource.PDF_FALLBACK
        val hasWeighted = report.hasWeightedScoreData
        if (!hasWeighted) selectedMetric = RankingMetric.GPA

        // 1. Header & source badge（正常官方接口结果隐藏多余胶囊，仅在临时/降级来源时提示）
        b.tvRankingMajorGrade.text = current.majorAndGrade
        when (report.source) {
            RankingDataSource.OFFICIAL_API -> {
                b.tvRankingSourceBadge.visibility = View.GONE
            }
            RankingDataSource.TEMP_API -> {
                b.tvRankingSourceBadge.visibility = View.VISIBLE
                b.tvRankingSourceBadge.text = "临时查看"
                b.tvRankingSourceBadge.background = createPillDrawable(ContextCompat.getColor(ctx, R.color.grade_orange_bg))
                b.tvRankingSourceBadge.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))
            }
            RankingDataSource.PDF_FALLBACK -> {
                b.tvRankingSourceBadge.visibility = View.VISIBLE
                b.tvRankingSourceBadge.text = "证明解析"
                b.tvRankingSourceBadge.background = createPillDrawable(ContextCompat.getColor(ctx, R.color.surface_container))
                b.tvRankingSourceBadge.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
        }

        // 2. Metric toggle
        b.llMetricToggle.visibility = if (isPdfOnly || !hasWeighted) View.GONE else View.VISIBLE
        val isGpa = selectedMetric == RankingMetric.GPA
        styleToggleTab(b.tabRankingGpa, isGpa)
        styleToggleTab(b.tabRankingWeighted, !isGpa)

        // 3. Hero card
        b.tvHeroRankLabel.text = "专业排名"
        val majorRank = current.majorRank(selectedMetric)
        val majorTotal = current.majorTotal
        b.tvRankingNum.text = if (majorRank > 0) majorRank.toString() else "--"
        b.tvRankingTotal.text = if (majorTotal > 0) "/ $majorTotal" else ""

        if (isPdfOnly) {
            b.llHeroScoreBlock.visibility = View.GONE
        } else {
            b.llHeroScoreBlock.visibility = View.VISIBLE
            b.tvHeroScoreLabel.text = if (isGpa) "加权绩点 (GPA)" else "加权平均分"
            b.tvHeroScoreValue.text = current.scoreDisplayText(selectedMetric)
        }

        // Delta badge with vector icon (no unicode arrows)
        bindDeltaBadge(current, previous, isPdfOnly)

        // Percentile bar
        val pct = current.majorPct(selectedMetric)
        if (pct != null && pct.isFinite()) {
            val pctText = if (isPdfOnly) {
                String.format(Locale.US, "前 %.0f%%", pct)
            } else {
                String.format(Locale.US, "前 %.2f%%", pct)
            }
            b.tvRankingPercentile.text = pctText
            b.progressRankingPercentile.setProgressCompat((pct * 10.0).toInt().coerceIn(0, 1000), true)
        } else {
            b.tvRankingPercentile.text = "--"
            b.progressRankingPercentile.setProgressCompat(0, false)
        }

        // 3-scope strip (Major / Class / College)
        if (isPdfOnly) {
            b.viewScopeDivider.visibility = View.GONE
            b.llThreeScopeStrip.visibility = View.GONE
        } else {
            b.viewScopeDivider.visibility = View.VISIBLE
            b.llThreeScopeStrip.visibility = View.VISIBLE

            val classRank = current.classRank(selectedMetric)
            val collegeRank = current.collegeRank(selectedMetric)
            b.tvScopeMajor.text = formatRatio(majorRank, majorTotal)
            b.tvScopeClass.text = formatRatio(classRank, current.classTotal)
            b.tvScopeCollege.text = formatRatio(collegeRank, current.collegeTotal)
        }

        // 4. Trend chart & 5. History details
        if (isPdfOnly) {
            b.cardRankingTrend.visibility = View.GONE
            b.llHistoryToggleRow.visibility = View.GONE
            b.llHistoryListContainer.visibility = View.GONE
            b.tvPdfFallbackHint.visibility = View.VISIBLE
        } else {
            b.cardRankingTrend.visibility = View.VISIBLE
            b.llHistoryToggleRow.visibility = View.VISIBLE
            b.tvPdfFallbackHint.visibility = View.GONE
            renderTrendSection()
            renderHistoryList()
        }

        // 6. Footer timestamp & sync state
        renderSyncState()
    }

    private fun renderTrendSection() {
        val b = _binding ?: return
        val current = report.snapshots.getOrNull(selectedIndex) ?: return
        val isPct = chartMode == RankingTrendChartView.ChartMode.PERCENTILE
        styleToggleTab(b.btnChartModePct, isPct)
        styleToggleTab(b.btnChartModeValue, !isPct)

        b.rankingTrendChart.setData(
            snapshots = report.snapshots,
            metric = selectedMetric,
            chartMode = chartMode,
            selectedIndex = selectedIndex
        )
        val majorShort = current.major.removeSuffix("专业").trim().ifEmpty { "未知专业" }
        b.tvSelectedSnapshotHint.text = "${current.displayDate} · $majorShort"
        b.tvChartAxisHint.text = if (isPct) "越靠上排位越前" else "数值越高"
    }

    private fun renderHistoryList() {
        val b = _binding ?: return
        val ctx = context ?: return
        val snapshots = report.snapshots
        b.tvHistoryToggleTitle.text = "查看全部 ${snapshots.size} 次历年快照明细"
        b.ivHistoryChevron.animate().rotation(if (historyExpanded) 180f else 0f).setDuration(160).start()

        if (!historyExpanded) {
            b.llHistoryListContainer.visibility = View.GONE
            return
        }

        b.llHistoryListContainer.visibility = View.VISIBLE
        b.llHistoryListContainer.removeAllViews()

        val inflater = LayoutInflater.from(ctx)
        val isGpa = selectedMetric == RankingMetric.GPA

        for (i in snapshots.indices.reversed()) {
            val snap = snapshots[i]
            val itemView = inflater.inflate(R.layout.item_ranking_snapshot, b.llHistoryListContainer, false)
            val root = itemView.findViewById<LinearLayout>(R.id.rootSnapshotItem)
            val tvDate = itemView.findViewById<TextView>(R.id.tvSnapshotDate)
            val tvMajor = itemView.findViewById<TextView>(R.id.tvSnapshotMajor)
            val tvSubMeta = itemView.findViewById<TextView>(R.id.tvSnapshotSubMeta)
            val tvRank = itemView.findViewById<TextView>(R.id.tvSnapshotRank)

            val isSelected = i == selectedIndex
            val bgColor = ContextCompat.getColor(
                ctx,
                if (isSelected) R.color.primary_container else R.color.surface_variant
            )
            val primaryText = ContextCompat.getColor(
                ctx,
                if (isSelected) R.color.on_primary_container else R.color.text_primary
            )
            val secondaryText = ContextCompat.getColor(
                ctx,
                if (isSelected) R.color.on_primary_container else R.color.text_secondary
            )

            root.background = createRoundedDrawable(bgColor, 13f)
            tvDate.text = snap.displayDate
            tvDate.setTextColor(primaryText)
            tvMajor.text = snap.major.removeSuffix("专业").trim()
            tvMajor.setTextColor(secondaryText)

            val scoreLabel = if (isGpa) "GPA" else "加权"
            val scoreVal = snap.scoreDisplayText(selectedMetric)
            val pctVal = snap.majorPct(selectedMetric)
            val pctStr = if (pctVal != null) String.format(Locale.US, " · 前 %.2f%%", pctVal) else ""
            tvSubMeta.text = "$scoreLabel $scoreVal$pctStr"
            tvSubMeta.setTextColor(secondaryText)

            tvRank.text = formatRatio(snap.majorRank(selectedMetric), snap.majorTotal)
            tvRank.setTextColor(primaryText)

            root.setOnClickListener {
                selectedIndex = i
                render()
            }

            b.llHistoryListContainer.addView(itemView)
        }
    }

    private fun bindDeltaBadge(
        current: RankingSnapshot,
        previous: RankingSnapshot?,
        isPdfOnly: Boolean
    ) {
        val b = _binding ?: return
        val ctx = context ?: return

        if (isPdfOnly) {
            b.llDeltaBadge.visibility = View.GONE
            return
        }
        b.llDeltaBadge.visibility = View.VISIBLE

        val bgColor: Int
        val fgColor: Int
        val iconRes: Int?
        val text: String

        val majorChange = RankingMajorChangeClassifier.classify(previous, current)
        when {
            previous == null -> {
                bgColor = ContextCompat.getColor(ctx, R.color.surface_container)
                fgColor = ContextCompat.getColor(ctx, R.color.text_secondary)
                iconRes = null
                text = "首次统计"
            }
            majorChange == MajorChangeType.STREAMING -> {
                bgColor = ContextCompat.getColor(ctx, R.color.grade_orange_bg)
                fgColor = ContextCompat.getColor(ctx, R.color.grade_orange_text)
                iconRes = null
                text = majorChange.badgeText
            }
            majorChange == MajorChangeType.TRANSFER -> {
                bgColor = ContextCompat.getColor(ctx, R.color.grade_blue_bg)
                fgColor = ContextCompat.getColor(ctx, R.color.grade_blue_text)
                iconRes = null
                text = majorChange.badgeText
            }
            else -> {
                val prevRank = previous.majorRank(selectedMetric)
                val curRank = current.majorRank(selectedMetric)
                if (prevRank <= 0 || curRank <= 0) {
                    b.llDeltaBadge.visibility = View.GONE
                    return
                }
                val diff = prevRank - curRank // > 0 代表名次上升（数字变小）
                when {
                    diff > 0 -> {
                        bgColor = ContextCompat.getColor(ctx, R.color.grade_green_bg)
                        fgColor = ContextCompat.getColor(ctx, R.color.grade_green_text)
                        iconRes = R.drawable.ic_trending_up
                        text = "较上次上涨${diff}名"
                    }
                    diff < 0 -> {
                        bgColor = ContextCompat.getColor(ctx, R.color.grade_red_bg)
                        fgColor = ContextCompat.getColor(ctx, R.color.grade_red_text)
                        iconRes = R.drawable.ic_trending_down
                        text = "较上次下跌${abs(diff)}名"
                    }
                    else -> {
                        bgColor = ContextCompat.getColor(ctx, R.color.surface_container)
                        fgColor = ContextCompat.getColor(ctx, R.color.text_secondary)
                        iconRes = R.drawable.ic_trending_flat
                        text = "较上次持平"
                    }
                }
            }
        }

        b.llDeltaBadge.background = createPillDrawable(bgColor)
        b.tvDeltaText.setTextColor(fgColor)
        b.tvDeltaText.text = text

        if (iconRes != null) {
            b.ivDeltaIcon.visibility = View.VISIBLE
            b.ivDeltaIcon.setImageResource(iconRes)
            ImageViewCompat.setImageTintList(b.ivDeltaIcon, ColorStateList.valueOf(fgColor))
        } else {
            b.ivDeltaIcon.visibility = View.GONE
        }
    }

    private fun renderSyncState() {
        val b = _binding ?: return
        val current = report.snapshots.getOrNull(selectedIndex)
        if (isRefreshing) {
            b.progressRankingSync.visibility = View.VISIBLE
            b.tvRankingFooterTime.text = "正在同步最新统计..."
            b.btnRankingRefresh.isEnabled = false
            b.btnRankingRefresh.alpha = 0.5f
        } else {
            b.progressRankingSync.visibility = View.GONE
            b.tvRankingFooterTime.text = if (current != null) {
                "统计于 ${current.displayTime}"
            } else {
                ""
            }
            b.btnRankingRefresh.isEnabled = true
            b.btnRankingRefresh.alpha = 1f
        }
    }

    private fun styleToggleTab(tab: TextView, selected: Boolean) {
        val ctx = context ?: return
        if (selected) {
            tab.setBackgroundResource(R.drawable.bg_ranking_toggle_selected)
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.primary))
        } else {
            tab.background = null
            tab.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        }
    }

    private fun formatRatio(rank: Int, total: Int): String {
        return if (rank > 0 && total > 0) "$rank / $total" else "--"
    }

    private fun createPillDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(100f)
    }

    private fun createRoundedDrawable(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(radiusDp)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

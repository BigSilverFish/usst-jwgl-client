package cn.edu.usst.jwgl.ui.grades

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import cn.edu.usst.jwgl.ui.view.RankingTrendChartView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale
import kotlin.math.abs

/**
 * 排名展示容器统一契约（手机端 BottomSheet 与平板横屏全屏 DialogFragment 共用）。
 */
interface RankingHostDialog {
    val isOverlayAdded: Boolean
    var onRefreshRequested: (() -> Unit)?
    var onOpenCertificateRequested: (() -> Unit)?
    fun updateReport(newReport: RankingHistoryReport, refreshing: Boolean = false)
    fun setRefreshing(refreshing: Boolean)
}

/**
 * 手机端与平板端共享的排名视图引用集合。
 */
data class RankingViewRefs(
    val tvRankingSourceBadge: TextView,
    val tvRankingMajorGrade: TextView,
    val btnRankingRefresh: ImageButton,
    val btnRankingClose: View,
    val llMetricToggle: View,
    val tabRankingGpa: TextView,
    val tabRankingWeighted: TextView,
    val tvHeroRankLabel: TextView,
    val llDeltaBadge: LinearLayout,
    val ivDeltaIcon: ImageView,
    val tvDeltaText: TextView,
    val tvRankingNum: TextView,
    val tvRankingTotal: TextView,
    val llHeroScoreBlock: View,
    val tvHeroScoreLabel: TextView,
    val tvHeroScoreValue: TextView,
    val tvRankingPercentile: TextView,
    val progressRankingPercentile: LinearProgressIndicator,
    val viewScopeDivider: View,
    val llScopeStrip: View,
    val tvScopeClass: TextView,
    val tvScopeCollege: TextView,
    val cardRankingTrend: View,
    val btnChartModePct: TextView,
    val btnChartModeValue: TextView,
    val rankingTrendChart: RankingTrendChartView,
    val tvSelectedSnapshotHint: TextView,
    val tvChartAxisHint: TextView,
    val tvHistoryToggleTitle: TextView,
    val llHistoryToggleRow: View? = null,
    val ivHistoryChevron: ImageView? = null,
    val llHistoryListContainer: LinearLayout,
    val tvPdfFallbackHint: TextView,
    val progressRankingSync: ProgressBar,
    val tvRankingFooterTime: TextView,
    val btnRankingCertificate: MaterialButton,
    val btnRankingConfirm: View? = null,
    val cardHistorySection: View? = null
)

/**
 * 手机底栏弹窗与平板横屏全屏双栏共用的排名状态与渲染控制器。
 */
class RankingViewController(
    private val contextProvider: () -> Context?,
    private val defaultHistoryExpanded: Boolean,
    private val onDismiss: () -> Unit,
    private val onRefresh: () -> Unit,
    private val onOpenCertificate: () -> Unit
) {
    private var refs: RankingViewRefs? = null
    private var report: RankingHistoryReport = RankingHistoryReport()
    private var selectedMetric: RankingMetric = RankingMetric.GPA
    private var chartMode: RankingTrendChartView.ChartMode = RankingTrendChartView.ChartMode.PERCENTILE
    private var selectedIndex: Int = 0
    private var historyExpanded: Boolean = defaultHistoryExpanded
    private var isRefreshing: Boolean = false

    fun initState(initialReport: RankingHistoryReport, initialRefreshing: Boolean) {
        report = initialReport
        selectedIndex = (initialReport.snapshots.size - 1).coerceAtLeast(0)
        isRefreshing = initialRefreshing
    }

    fun attach(viewRefs: RankingViewRefs) {
        refs = viewRefs
        setupListeners(viewRefs)
        render()
    }

    fun detach() {
        refs = null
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
        if (refs != null) render()
    }

    fun setRefreshing(refreshing: Boolean) {
        isRefreshing = refreshing
        if (refs != null) renderSyncState()
    }

    private fun setupListeners(r: RankingViewRefs) {
        r.btnRankingClose.setOnClickListener { onDismiss() }
        r.btnRankingConfirm?.setOnClickListener { onDismiss() }

        r.btnRankingCertificate.setOnClickListener {
            onDismiss()
            onOpenCertificate()
        }

        r.btnRankingRefresh.setOnClickListener {
            if (!isRefreshing) {
                setRefreshing(true)
                onRefresh()
            }
        }

        r.tabRankingGpa.setOnClickListener {
            if (selectedMetric != RankingMetric.GPA) {
                selectedMetric = RankingMetric.GPA
                render()
            }
        }

        r.tabRankingWeighted.setOnClickListener {
            if (selectedMetric != RankingMetric.WEIGHTED_SCORE && report.hasWeightedScoreData) {
                selectedMetric = RankingMetric.WEIGHTED_SCORE
                render()
            }
        }

        r.btnChartModePct.setOnClickListener {
            if (chartMode != RankingTrendChartView.ChartMode.PERCENTILE) {
                chartMode = RankingTrendChartView.ChartMode.PERCENTILE
                renderTrendSection()
            }
        }

        r.btnChartModeValue.setOnClickListener {
            if (chartMode != RankingTrendChartView.ChartMode.VALUE) {
                chartMode = RankingTrendChartView.ChartMode.VALUE
                renderTrendSection()
            }
        }

        r.rankingTrendChart.setOnPointSelectedListener { index ->
            if (index in report.snapshots.indices) {
                selectedIndex = index
                render()
            }
        }

        r.llHistoryToggleRow?.setOnClickListener {
            historyExpanded = !historyExpanded
            renderHistoryList()
        }
    }

    private fun render() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val snapshots = report.snapshots
        if (snapshots.isEmpty()) {
            onDismiss()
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
        r.tvRankingMajorGrade.text = current.majorAndGrade
        when (report.source) {
            RankingDataSource.OFFICIAL_API -> {
                r.tvRankingSourceBadge.visibility = View.GONE
            }
            RankingDataSource.TEMP_API -> {
                r.tvRankingSourceBadge.visibility = View.VISIBLE
                r.tvRankingSourceBadge.text = "临时查看"
                r.tvRankingSourceBadge.background = createPillDrawable(ctx, ContextCompat.getColor(ctx, R.color.grade_orange_bg))
                r.tvRankingSourceBadge.setTextColor(ContextCompat.getColor(ctx, R.color.grade_orange_text))
            }
            RankingDataSource.PDF_FALLBACK -> {
                r.tvRankingSourceBadge.visibility = View.VISIBLE
                r.tvRankingSourceBadge.text = "证明解析"
                r.tvRankingSourceBadge.background = createPillDrawable(ctx, ContextCompat.getColor(ctx, R.color.surface_container))
                r.tvRankingSourceBadge.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
        }

        // 2. Metric toggle
        r.llMetricToggle.visibility = if (isPdfOnly || !hasWeighted) View.GONE else View.VISIBLE
        val isGpa = selectedMetric == RankingMetric.GPA
        styleToggleTab(ctx, r.tabRankingGpa, isGpa)
        styleToggleTab(ctx, r.tabRankingWeighted, !isGpa)

        // 3. Hero card
        r.tvHeroRankLabel.text = "专业排名"
        val majorRank = current.majorRank(selectedMetric)
        val majorTotal = current.majorTotal
        r.tvRankingNum.text = if (majorRank > 0) majorRank.toString() else "--"
        r.tvRankingTotal.text = if (majorTotal > 0) "/ $majorTotal" else ""

        if (isPdfOnly) {
            r.llHeroScoreBlock.visibility = View.GONE
        } else {
            r.llHeroScoreBlock.visibility = View.VISIBLE
            r.tvHeroScoreLabel.text = if (isGpa) "加权绩点 (GPA)" else "加权平均分"
            r.tvHeroScoreValue.text = current.scoreDisplayText(selectedMetric)
        }

        bindDeltaBadge(ctx, r, current, previous, isPdfOnly)

        val pct = current.majorPct(selectedMetric)
        if (pct != null && pct.isFinite()) {
            val pctText = if (isPdfOnly) {
                String.format(Locale.US, "前 %.0f%%", pct)
            } else {
                String.format(Locale.US, "前 %.2f%%", pct)
            }
            r.tvRankingPercentile.text = pctText
            r.progressRankingPercentile.setProgressCompat((pct * 10.0).toInt().coerceIn(0, 1000), true)
        } else {
            r.tvRankingPercentile.text = "--"
            r.progressRankingPercentile.setProgressCompat(0, false)
        }

        if (isPdfOnly) {
            r.viewScopeDivider.visibility = View.GONE
            r.llScopeStrip.visibility = View.GONE
        } else {
            r.viewScopeDivider.visibility = View.VISIBLE
            r.llScopeStrip.visibility = View.VISIBLE
            r.tvScopeClass.text = formatRatio(current.classRank(selectedMetric), current.classTotal)
            r.tvScopeCollege.text = formatRatio(current.collegeRank(selectedMetric), current.collegeTotal)
        }

        // 4. Trend chart & 5. History details
        if (isPdfOnly) {
            r.cardRankingTrend.visibility = View.GONE
            r.cardHistorySection?.visibility = View.GONE
            r.llHistoryToggleRow?.visibility = View.GONE
            r.llHistoryListContainer.visibility = View.GONE
            r.tvPdfFallbackHint.visibility = View.VISIBLE
        } else {
            r.cardRankingTrend.visibility = View.VISIBLE
            r.cardHistorySection?.visibility = View.VISIBLE
            r.llHistoryToggleRow?.visibility = View.VISIBLE
            r.tvPdfFallbackHint.visibility = View.GONE
            renderTrendSection()
            renderHistoryList()
        }

        // 6. Footer timestamp & sync state
        renderSyncState()
    }

    private fun renderTrendSection() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val current = report.snapshots.getOrNull(selectedIndex) ?: return
        val isPct = chartMode == RankingTrendChartView.ChartMode.PERCENTILE
        styleToggleTab(ctx, r.btnChartModePct, isPct)
        styleToggleTab(ctx, r.btnChartModeValue, !isPct)

        r.rankingTrendChart.setData(
            snapshots = report.snapshots,
            metric = selectedMetric,
            chartMode = chartMode,
            selectedIndex = selectedIndex
        )
        val majorShort = current.major.removeSuffix("专业").trim().ifEmpty { "未知专业" }
        r.tvSelectedSnapshotHint.text = "${current.displayDate} · $majorShort"
        r.tvChartAxisHint.text = if (isPct) "越靠上排位越前" else "数值越高"
    }

    private fun renderHistoryList() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val snapshots = report.snapshots
        val alwaysExpanded = r.llHistoryToggleRow == null
        r.tvHistoryToggleTitle.text = if (alwaysExpanded) {
            "历年快照明细 · 共 ${snapshots.size} 次"
        } else {
            "查看全部 ${snapshots.size} 次历年快照明细"
        }
        r.ivHistoryChevron?.animate()?.rotation(if (historyExpanded) 180f else 0f)?.setDuration(160)?.start()

        if (!alwaysExpanded && !historyExpanded) {
            r.llHistoryListContainer.visibility = View.GONE
            return
        }

        r.llHistoryListContainer.visibility = View.VISIBLE
        r.llHistoryListContainer.removeAllViews()

        val inflater = LayoutInflater.from(ctx)
        val isGpa = selectedMetric == RankingMetric.GPA

        for (i in snapshots.indices.reversed()) {
            val snap = snapshots[i]
            val itemView = inflater.inflate(R.layout.item_ranking_snapshot, r.llHistoryListContainer, false)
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

            root.background = createRoundedDrawable(ctx, bgColor, 13f)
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

            r.llHistoryListContainer.addView(itemView)
        }
    }

    private fun bindDeltaBadge(
        ctx: Context,
        r: RankingViewRefs,
        current: RankingSnapshot,
        previous: RankingSnapshot?,
        isPdfOnly: Boolean
    ) {
        if (isPdfOnly) {
            r.llDeltaBadge.visibility = View.GONE
            return
        }
        r.llDeltaBadge.visibility = View.VISIBLE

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
                    r.llDeltaBadge.visibility = View.GONE
                    return
                }
                val diff = prevRank - curRank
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

        r.llDeltaBadge.background = createPillDrawable(ctx, bgColor)
        r.tvDeltaText.setTextColor(fgColor)
        r.tvDeltaText.text = text

        if (iconRes != null) {
            r.ivDeltaIcon.visibility = View.VISIBLE
            r.ivDeltaIcon.setImageResource(iconRes)
            ImageViewCompat.setImageTintList(r.ivDeltaIcon, ColorStateList.valueOf(fgColor))
        } else {
            r.ivDeltaIcon.visibility = View.GONE
        }
    }

    private fun renderSyncState() {
        val r = refs ?: return
        val current = report.snapshots.getOrNull(selectedIndex)
        if (isRefreshing) {
            r.progressRankingSync.visibility = View.VISIBLE
            r.tvRankingFooterTime.text = "正在同步最新统计..."
            r.btnRankingRefresh.isEnabled = false
            r.btnRankingRefresh.alpha = 0.5f
        } else {
            r.progressRankingSync.visibility = View.GONE
            r.tvRankingFooterTime.text = if (current != null) {
                "统计于 ${current.displayTime}"
            } else {
                ""
            }
            r.btnRankingRefresh.isEnabled = true
            r.btnRankingRefresh.alpha = 1f
        }
    }

    private fun styleToggleTab(ctx: Context, tab: TextView, selected: Boolean) {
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

    private fun createPillDrawable(ctx: Context, color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(ctx, 100f)
    }

    private fun createRoundedDrawable(ctx: Context, color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(ctx, radiusDp)
    }

    private fun dp(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)
}

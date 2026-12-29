package cn.edu.usst.jwgl.ui.grades

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.MajorChangeType
import cn.edu.usst.jwgl.data.model.PostgradExemptStats
import cn.edu.usst.jwgl.data.model.PostgradMajorEntry
import cn.edu.usst.jwgl.data.model.RankingDataSource
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.model.RankingMajorChangeClassifier
import cn.edu.usst.jwgl.data.model.RankingMetric
import cn.edu.usst.jwgl.data.model.RankingSnapshot
import cn.edu.usst.jwgl.data.remote.PostgradStatsManager
import cn.edu.usst.jwgl.databinding.LayoutRankingPostgradPanelBinding
import cn.edu.usst.jwgl.ui.view.RankingPercentileBarView
import cn.edu.usst.jwgl.ui.view.RankingTrendChartView
import com.google.android.material.button.MaterialButton
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 排名展示容器统一契约（二级页面 RankingFragment 对外暴露）。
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
    val tvRankingPageTitle: TextView? = null,
    val llRankingHeaderActions: View? = null,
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
    val barRankingPercentile: RankingPercentileBarView,
    val viewScopeDivider: View,
    val llScopeStrip: View,
    val tvScopeClass: TextView,
    val tvScopeCollege: TextView,
    val viewPostgradScopeDivider: View,
    val llScopePostgrad: View,
    val tvScopePostgradLabel: TextView,
    val tvScopePostgrad: TextView,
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
    val cardHistorySection: View? = null,
    val postgradPanel: LayoutRankingPostgradPanelBinding,
    val postgradPanelHost: View,
    val rankingMainGroup: View? = null,
    val rightTrendGroup: View? = null,
    val scrollContainer: NestedScrollView? = null,
    val isTabletMode: Boolean = false
)

/**
 * 手机单栏二级页与平板横屏双栏二级页共用的排名状态与渲染控制器。
 * - 方案 A：进度条叠加 2dp 绿色细刻度；底栏三格严格对齐：`班级排名 ｜ 学院排名 ｜ 27届保研线 ›`
 * - 当前排位进入本专业保研参考线内时，主卡排名数字（xx / yy）与第三格数值同步变为绿色
 * - 点击第三格打开「保研参考」对标卡 + 全校 67 专业检索列表（手机端页内全高切换，平板端右侧切换）
 */
class RankingViewController(
    private val contextProvider: () -> Context?,
    defaultHistoryExpanded: Boolean,
    private val onDismiss: () -> Unit,
    private val onRefresh: () -> Unit,
    private val onOpenCertificate: () -> Unit
) {
    private enum class PostgradSort(val label: String) {
        LATEST_RATE("27届↓"),
        PREV_RATE("26届↓"),
        DIFF_PP("涨幅↓")
    }

    private companion object {
        const val ALL_COLLEGES = "全部"
    }

    private var refs: RankingViewRefs? = null
    private var report: RankingHistoryReport = RankingHistoryReport()
    private var postgradStats: PostgradExemptStats = PostgradExemptStats.empty()
    private var selectedMetric: RankingMetric = RankingMetric.GPA
    private var chartMode: RankingTrendChartView.ChartMode = RankingTrendChartView.ChartMode.PERCENTILE
    private var selectedIndex: Int = 0
    private var historyExpanded: Boolean = defaultHistoryExpanded
    private var postgradPanelOpen: Boolean = false
    private var isRefreshing: Boolean = false

    private var searchQuery: String = ""
    private var selectedCollege: String = ALL_COLLEGES
    private var sortMode: PostgradSort = PostgradSort.LATEST_RATE
    private var collegeChipsRendered: Boolean = false
    private var majorAdapter: PostgradMajorAdapter? = null
    private var searchWatcher: TextWatcher? = null

    val isPostgradPanelOpen: Boolean
        get() = postgradPanelOpen

    fun initState(initialReport: RankingHistoryReport, initialRefreshing: Boolean) {
        report = initialReport
        selectedIndex = (initialReport.snapshots.size - 1).coerceAtLeast(0)
        isRefreshing = initialRefreshing
    }

    fun attach(viewRefs: RankingViewRefs) {
        refs = viewRefs
        val ctx = contextProvider()
        if (ctx != null) {
            postgradStats = PostgradStatsManager.getStats(ctx)
        }
        collegeChipsRendered = false

        val adapter = PostgradMajorAdapter()
        majorAdapter = adapter
        val panel = viewRefs.postgradPanel
        if (ctx != null) {
            panel.rvPostgradMajors.layoutManager = LinearLayoutManager(ctx)
            panel.rvPostgradMajors.adapter = adapter
        }

        panel.llPostgradTopBar.visibility = if (viewRefs.isTabletMode) View.VISIBLE else View.GONE
        panel.tvBackFromPostgrad.text = "返回趋势"

        if (panel.etPostgradSearch.text?.toString().orEmpty() != searchQuery) {
            panel.etPostgradSearch.setText(searchQuery)
        }

        setupListeners(viewRefs)
        render()
    }

    fun detach() {
        val currentRefs = refs
        val watcher = searchWatcher
        if (currentRefs != null && watcher != null) {
            currentRefs.postgradPanel.etPostgradSearch.removeTextChangedListener(watcher)
        }
        searchWatcher = null
        majorAdapter = null
        refs = null
    }

    fun handleBackPressed(): Boolean {
        if (!postgradPanelOpen) return false
        closePostgradPanel()
        return true
    }

    fun updatePostgradStats(newStats: PostgradExemptStats) {
        if (newStats.dataVersion > postgradStats.dataVersion || postgradStats.majors.isEmpty()) {
            postgradStats = newStats
            collegeChipsRendered = false
            if (refs != null) render()
        }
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

    private fun closePostgradPanel() {
        postgradPanelOpen = false
        hideSearchKeyboard()
        renderPanelVisibility()
    }

    private fun hideSearchKeyboard() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val et = r.postgradPanel.etPostgradSearch
        et.clearFocus()
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(et.windowToken, 0)
    }

    private fun setupListeners(r: RankingViewRefs) {
        r.btnRankingClose.setOnClickListener {
            if (!handleBackPressed()) {
                hideSearchKeyboard()
                onDismiss()
            }
        }

        r.btnRankingCertificate.setOnClickListener {
            hideSearchKeyboard()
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

        r.llScopePostgrad.setOnClickListener {
            if (postgradStats.majors.isNotEmpty()) {
                val nextOpen = if (r.isTabletMode) !postgradPanelOpen else true
                if (nextOpen) {
                    postgradPanelOpen = true
                    renderPanelVisibility()
                    renderPostgradDetailPanel()
                } else {
                    closePostgradPanel()
                }
            }
        }

        val panel = r.postgradPanel
        panel.btnBackFromPostgrad.setOnClickListener {
            closePostgradPanel()
        }

        panel.btnPostgradSort.setOnClickListener {
            val modes = PostgradSort.entries
            sortMode = modes[(sortMode.ordinal + 1) % modes.size]
            panel.btnPostgradSort.text = sortMode.label
            renderMajorList()
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty()
                renderMajorList()
            }
        }
        searchWatcher = watcher
        panel.etPostgradSearch.addTextChangedListener(watcher)
    }

    private fun renderHeaderMeta(ctx: Context, r: RankingViewRefs, current: RankingSnapshot?) {
        r.tvRankingPageTitle?.text = "学业排名统计"
        r.llRankingHeaderActions?.visibility = View.VISIBLE
        r.tvRankingMajorGrade.text = current?.majorAndGrade.orEmpty()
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
    }

    private fun renderPanelVisibility() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val current = report.snapshots.getOrNull(selectedIndex)

        if (postgradPanelOpen && postgradStats.majors.isNotEmpty()) {
            r.postgradPanelHost.visibility = View.VISIBLE
            r.postgradPanel.llPostgradDetailPanel.visibility = View.VISIBLE
            r.rankingMainGroup?.visibility = View.GONE
            r.rightTrendGroup?.visibility = View.GONE
            r.scrollContainer?.scrollTo(0, 0)
            if (!r.isTabletMode) {
                r.tvRankingPageTitle?.text = "历届保研参考"
                r.tvRankingSourceBadge.visibility = View.GONE
                r.tvRankingMajorGrade.text = "上海理工大学 · ${postgradStats.majors.size}个本科专业"
                r.llRankingHeaderActions?.visibility = View.GONE
            } else {
                renderHeaderMeta(ctx, r, current)
            }
        } else {
            postgradPanelOpen = false
            r.postgradPanelHost.visibility = View.GONE
            r.rankingMainGroup?.visibility = View.VISIBLE
            r.rightTrendGroup?.visibility = View.VISIBLE
            renderHeaderMeta(ctx, r, current)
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

        // 1. Header & source badge
        renderHeaderMeta(ctx, r, current)

        // 2. Metric toggle
        r.llMetricToggle.visibility = if (isPdfOnly || !hasWeighted) View.GONE else View.VISIBLE
        val isGpa = selectedMetric == RankingMetric.GPA
        styleToggleTab(ctx, r.tabRankingGpa, isGpa)
        styleToggleTab(ctx, r.tabRankingWeighted, !isGpa)

        // 3. Postgrad match & Hero card
        val matchedPair = if (postgradStats.majors.isNotEmpty()) {
            postgradStats.findMajor(current.majorCode, current.college, current.major)
        } else null
        val matchedEntry = matchedPair?.second
        val refRate: Double? = when {
            matchedEntry != null -> matchedEntry.latestRatePct
            postgradStats.latestSchoolTotal != null -> postgradStats.latestSchoolTotal?.ratePct
            else -> null
        }

        val majorRank = current.majorRank(selectedMetric)
        val majorTotal = current.majorTotal
        val pct = current.majorPct(selectedMetric)
        val inPostgradLine = matchedEntry != null &&
            refRate != null &&
            refRate > 0.0 &&
            pct != null &&
            pct.isFinite() &&
            pct <= refRate

        r.tvHeroRankLabel.text = "专业排名"
        r.tvRankingNum.text = if (majorRank > 0) majorRank.toString() else "--"
        r.tvRankingTotal.text = if (majorTotal > 0) "/ $majorTotal" else ""

        // 进入保研参考线内时，主卡排名数字（xx / yy）同步变为绿色
        val heroRankColor = ContextCompat.getColor(
            ctx,
            if (inPostgradLine) R.color.ranking_postgrad_green else R.color.primary
        )
        r.tvRankingNum.setTextColor(heroRankColor)
        r.tvRankingTotal.setTextColor(heroRankColor)

        if (isPdfOnly) {
            r.llHeroScoreBlock.visibility = View.GONE
        } else {
            r.llHeroScoreBlock.visibility = View.VISIBLE
            r.tvHeroScoreLabel.text = if (isGpa) "加权绩点 (GPA)" else "加权平均分"
            r.tvHeroScoreValue.text = current.scoreDisplayText(selectedMetric)
        }

        bindDeltaBadge(ctx, r, current, previous, isPdfOnly)

        if (pct != null && pct.isFinite()) {
            val pctText = if (isPdfOnly) {
                String.format(Locale.US, "前 %.0f%%", pct)
            } else {
                String.format(Locale.US, "前 %.2f%%", pct)
            }
            r.tvRankingPercentile.text = pctText
        } else {
            r.tvRankingPercentile.text = "--"
        }
        r.barRankingPercentile.setValues(
            currentPct = pct,
            refPct = refRate?.takeIf { it > 0.0 },
            showRefZone = false,
            haloColorRes = R.color.surface
        )

        if (isPdfOnly) {
            r.viewScopeDivider.visibility = View.GONE
            r.llScopeStrip.visibility = View.GONE
        } else {
            r.viewScopeDivider.visibility = View.VISIBLE
            r.llScopeStrip.visibility = View.VISIBLE
            r.tvScopeClass.text = formatRatio(current.classRank(selectedMetric), current.classTotal)
            r.tvScopeCollege.text = formatRatio(current.collegeRank(selectedMetric), current.collegeTotal)

            val hasPostgradData = postgradStats.majors.isNotEmpty() && refRate != null
            r.viewPostgradScopeDivider.visibility = if (hasPostgradData) View.VISIBLE else View.GONE
            r.llScopePostgrad.visibility = if (hasPostgradData) View.VISIBLE else View.GONE
            if (hasPostgradData) {
                val safeRef = refRate!!
                r.tvScopePostgradLabel.text = if (matchedEntry != null) {
                    "${postgradStats.latestCohortShortLabel}保研线"
                } else {
                    "全校保研线"
                }
                r.tvScopePostgrad.text = if (safeRef > 0.0) {
                    String.format(Locale.US, "前 %.1f%%", safeRef)
                } else {
                    "无名额"
                }
                r.tvScopePostgrad.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (inPostgradLine) R.color.ranking_postgrad_green else R.color.text_primary
                    )
                )
            }
        }

        // 4. Trend chart & 5. History details
        if (isPdfOnly) {
            postgradPanelOpen = false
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

        if (postgradPanelOpen) {
            renderPostgradDetailPanel()
        }

        renderPanelVisibility()
        renderSyncState()
    }

    private fun renderPostgradDetailPanel() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val p = r.postgradPanel
        val current = report.snapshots.getOrNull(selectedIndex) ?: return
        val pct = current.majorPct(selectedMetric)
        val majorRank = current.majorRank(selectedMetric)
        val majorTotal = current.majorTotal

        val matchedPair = postgradStats.findMajor(current.majorCode, current.college, current.major)
        val matchedCode = matchedPair?.first
        val matchedEntry = matchedPair?.second

        val latestCohortLabel = postgradStats.latestCohortShortLabel
        val prevCohortLabel = postgradStats.previousCohortShortLabel
        val schoolLatest = postgradStats.latestSchoolTotal
        val schoolPrev = postgradStats.previousSchoolTotal

        p.tvPgCol1Label.text = "${latestCohortLabel}保研率"
        p.tvPgCol2Label.text = "${prevCohortLabel}保研率"

        val refRate = when {
            matchedEntry != null -> matchedEntry.latestRatePct
            schoolLatest != null -> schoolLatest.ratePct
            else -> 0.0
        }

        if (matchedEntry != null && matchedCode != null) {
            p.tvPgCardTitle.text = "${matchedEntry.name} · $matchedCode"
            val latestRec = matchedEntry.latestRecord
            val prevRec = matchedEntry.previousRecord
            val cutoffRank = if (majorTotal > 0 && refRate > 0.0) {
                ((majorTotal * refRate) / 100.0).roundToInt().coerceAtLeast(1)
            } else 0

            val inLine = refRate > 0.0 && pct != null && pct <= refRate
            when {
                refRate <= 0.0 -> {
                    p.tvPgCardStatus.text = "${latestCohortLabel}无推免名额"
                    p.tvPgCardStatus.setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
                }
                inLine -> {
                    p.tvPgCardStatus.text = "参考线内"
                    p.tvPgCardStatus.setTextColor(ContextCompat.getColor(ctx, R.color.ranking_postgrad_green))
                }
                else -> {
                    val gap = (majorRank - cutoffRank).coerceAtLeast(1)
                    p.tvPgCardStatus.text = "距参考线约差 ${gap} 名"
                    p.tvPgCardStatus.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
            }

            p.tvPgCol1Val.text = String.format(Locale.US, "%.2f%%", matchedEntry.latestRatePct)
            p.tvPgCol1Sub.text = if (latestRec != null) "${latestRec.exempt}/${latestRec.students}人" else "--"

            if (prevRec != null) {
                p.tvPgCol2Val.text = String.format(Locale.US, "%.2f%%", prevRec.ratePct)
                p.tvPgCol2Sub.text = "${prevRec.exempt}/${prevRec.students}人"
            } else {
                p.tvPgCol2Val.text = "未开设"
                p.tvPgCol2Sub.text = "首届统计"
            }

            p.tvPgCol3Label.text = "折算参考"
            p.tvPgCol3Val.text = if (cutoffRank > 0) "约前${cutoffRank}名" else "--"
            val diffPp = matchedEntry.diffPp
            p.tvPgCol3Sub.text = if (diffPp != null) {
                val sign = if (diffPp > 0) "+" else ""
                String.format(Locale.US, "同比 %s%.2f%%", sign, diffPp)
            } else {
                "暂无上届"
            }
        } else {
            p.tvPgCardTitle.text = "全校整体参考"
            p.tvPgCardStatus.text = "未分流 · 全校参考"
            p.tvPgCardStatus.setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))

            p.tvPgCol1Val.text = schoolLatest?.let { String.format(Locale.US, "%.2f%%", it.ratePct) } ?: "--"
            p.tvPgCol1Sub.text = schoolLatest?.let { "${it.exempt}/${it.students}" } ?: "--"

            p.tvPgCol2Val.text = schoolPrev?.let { String.format(Locale.US, "%.2f%%", it.ratePct) } ?: "--"
            p.tvPgCol2Sub.text = schoolPrev?.let { "${it.exempt}/${it.students}" } ?: "--"

            p.tvPgCol3Label.text = "同比变化"
            if (schoolLatest != null && schoolPrev != null) {
                val diff = schoolLatest.ratePct - schoolPrev.ratePct
                val sign = if (diff > 0) "+" else ""
                p.tvPgCol3Val.text = String.format(Locale.US, "%s%.2f%%", sign, diff)
            } else {
                p.tvPgCol3Val.text = "--"
            }
            p.tvPgCol3Sub.text = "较${prevCohortLabel}百分点"
        }

        p.barPostgradRuler.setValues(
            currentPct = pct,
            refPct = refRate.takeIf { it > 0.0 },
            showRefZone = true,
            haloColorRes = R.color.surface
        )
        p.tvPgRulerLeft.text = if (refRate > 0.0) {
            String.format(Locale.US, "%s线 %.1f%%", latestCohortLabel, refRate)
        } else {
            "${latestCohortLabel}无名额"
        }
        p.tvPgRulerRight.text = if (pct != null && pct.isFinite()) {
            String.format(Locale.US, "当前前 %.2f%%", pct)
        } else {
            "--"
        }

        p.tvPostgradSchoolSummary.text = if (schoolLatest != null && schoolPrev != null) {
            String.format(
                Locale.US,
                "全校 %s %.2f%% (%d/%d) · %s %.2f%% · 仅供参考",
                latestCohortLabel,
                schoolLatest.ratePct,
                schoolLatest.exempt,
                schoolLatest.students,
                prevCohortLabel,
                schoolPrev.ratePct
            )
        } else {
            "仅作历届推免参考，实际名额以学院通知为准"
        }

        p.btnPostgradSort.text = sortMode.label
        renderCollegeChips()
        renderMajorList()
    }

    private fun renderCollegeChips() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val container = r.postgradPanel.llCollegeFilterChips
        if (collegeChipsRendered && container.childCount > 0) {
            updateCollegeChipStyles()
            return
        }

        container.removeAllViews()
        val colleges = listOf(ALL_COLLEGES) + postgradStats.majors.values.map { it.college }.distinct()
        for (college in colleges) {
            val label = if (college == ALL_COLLEGES) ALL_COLLEGES else (PostgradMajorEntry.COLLEGE_SHORT_MAP[college] ?: college)
            val chip = TextView(ctx).apply {
                tag = college
                text = label
                textSize = 11.5f
                setPadding(dpInt(ctx, 11f), dpInt(ctx, 5f), dpInt(ctx, 11f), dpInt(ctx, 5f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dpInt(ctx, 6f)
                }
                setOnClickListener {
                    if (selectedCollege != college) {
                        selectedCollege = college
                        updateCollegeChipStyles()
                        renderMajorList()
                    }
                }
            }
            container.addView(chip)
        }
        collegeChipsRendered = true
        updateCollegeChipStyles()
    }

    private fun updateCollegeChipStyles() {
        val r = refs ?: return
        val ctx = contextProvider() ?: return
        val container = r.postgradPanel.llCollegeFilterChips
        val activeBg = ContextCompat.getColor(ctx, R.color.primary)
        val activeFg = ContextCompat.getColor(ctx, R.color.on_primary)
        val normalBg = ContextCompat.getColor(ctx, R.color.surface_variant)
        val normalFg = ContextCompat.getColor(ctx, R.color.text_secondary)

        for (i in 0 until container.childCount) {
            val chip = container.getChildAt(i) as? TextView ?: continue
            val isSelected = chip.tag == selectedCollege
            chip.background = createPillDrawable(ctx, if (isSelected) activeBg else normalBg)
            chip.setTextColor(if (isSelected) activeFg else normalFg)
            chip.paint.isFakeBoldText = isSelected
        }
    }

    private fun renderMajorList() {
        val r = refs ?: return
        val adapter = majorAdapter ?: return
        val current = report.snapshots.getOrNull(selectedIndex)
        val currentCode = if (current != null) {
            postgradStats.findMajor(current.majorCode, current.college, current.major)?.first
        } else null

        val q = searchQuery.trim().lowercase(Locale.getDefault())
        val filtered = postgradStats.majors.entries.filter { (code, entry) ->
            if (selectedCollege != ALL_COLLEGES && entry.college != selectedCollege) return@filter false
            if (q.isEmpty()) return@filter true
            entry.name.lowercase(Locale.getDefault()).contains(q) ||
                code.contains(q) ||
                entry.college.lowercase(Locale.getDefault()).contains(q)
        }

        val sorted = when (sortMode) {
            PostgradSort.LATEST_RATE -> filtered.sortedByDescending { it.value.latestRatePct }
            PostgradSort.PREV_RATE -> filtered.sortedByDescending { it.value.previousRatePct ?: -1.0 }
            PostgradSort.DIFF_PP -> filtered.sortedByDescending { it.value.diffPp ?: -999.0 }
        }

        adapter.submitList(
            items = sorted.map { it.key to it.value },
            currentMajorCode = currentCode,
            prevCohortLabel = postgradStats.previousCohortShortLabel
        )
        r.postgradPanel.rvPostgradMajors.visibility = if (sorted.isEmpty()) View.GONE else View.VISIBLE
        r.postgradPanel.tvPostgradEmptyHint.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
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

    private fun dpInt(ctx: Context, v: Float): Int = dp(ctx, v).toInt()

    private inner class PostgradMajorAdapter : RecyclerView.Adapter<PostgradMajorAdapter.VH>() {
        private var items: List<Pair<String, PostgradMajorEntry>> = emptyList()
        private var currentMajorCode: String? = null
        private var prevCohortLabel: String = "26届"

        @SuppressLint("NotifyDataSetChanged")
        fun submitList(
            items: List<Pair<String, PostgradMajorEntry>>,
            currentMajorCode: String?,
            prevCohortLabel: String
        ) {
            this.items = items
            this.currentMajorCode = currentMajorCode
            this.prevCohortLabel = prevCohortLabel
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_postgrad_major, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ctx = holder.itemView.context
            val (code, entry) = items[position]
            val isMine = code == currentMajorCode

            val bgColor = ContextCompat.getColor(
                ctx,
                if (isMine) R.color.primary_container else R.color.surface
            )
            val titleColor = ContextCompat.getColor(
                ctx,
                if (isMine) R.color.on_primary_container else R.color.text_primary
            )
            val metaColor = ContextCompat.getColor(
                ctx,
                if (isMine) R.color.on_primary_container else R.color.text_tertiary
            )
            val rateColor = ContextCompat.getColor(
                ctx,
                if (isMine) R.color.on_primary_container else R.color.primary
            )

            holder.root.background = createRoundedDrawable(ctx, bgColor, 12f)
            holder.tvName.text = entry.name
            holder.tvName.setTextColor(titleColor)
            holder.tvCode.text = code
            holder.tvCode.setTextColor(metaColor)

            val prevRate = entry.previousRatePct
            val diffPp = entry.diffPp
            val prevText = if (prevRate != null) {
                String.format(Locale.US, "%s %.2f%%", prevCohortLabel, prevRate)
            } else {
                "${prevCohortLabel} 未开设"
            }
            val diffText = if (diffPp != null) {
                val sign = if (diffPp > 0) "+" else ""
                String.format(Locale.US, "%s%.2f%%", sign, diffPp)
            } else {
                "新开"
            }
            holder.tvMeta.text = "${entry.collegeShortName} · $prevText · $diffText"
            holder.tvMeta.setTextColor(metaColor)

            holder.tvRate.text = String.format(Locale.US, "%.2f%%", entry.latestRatePct)
            holder.tvRate.setTextColor(rateColor)

            val latest = entry.latestRecord
            holder.tvRatio.text = if (latest != null) "${latest.exempt}/${latest.students}" else "--"
            holder.tvRatio.setTextColor(metaColor)
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val root: LinearLayout = view.findViewById(R.id.rootPostgradMajorItem)
            val tvName: TextView = view.findViewById(R.id.tvPostgradMajorName)
            val tvCode: TextView = view.findViewById(R.id.tvPostgradMajorCode)
            val tvMeta: TextView = view.findViewById(R.id.tvPostgradMajorMeta)
            val tvRate: TextView = view.findViewById(R.id.tvPostgradMajorRate)
            val tvRatio: TextView = view.findViewById(R.id.tvPostgradMajorRatio)
        }
    }
}

package cn.edu.usst.jwgl.ui.sandbox

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine

/**
 * 选课详情 - Tab 3：「学分缺口」独立整页视图
 * 展示培养方案各模块三色分段进度（已修 / 在修 / 拟选 / 超选），点击可选模块直接跳转回选课主页面定位该模块。
 */
class SandboxGapFragment : Fragment() {

    private var scrollPage: NestedScrollView? = null
    private var llContent: LinearLayout? = null
    private var llEmpty: LinearLayout? = null
    private var tvEmptyTitle: TextView? = null
    private var tvEmptyDesc: TextView? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox_gap, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        scrollPage = view.findViewById(R.id.scrollGapPage)
        llContent = view.findViewById(R.id.llGapPageContent)
        llEmpty = view.findViewById(R.id.llGapPageEmpty)
        tvEmptyTitle = view.findViewById(R.id.tvGapPageEmptyTitle)
        tvEmptyDesc = view.findViewById(R.id.tvGapPageEmptyDesc)
        refreshFromHost()
    }

    fun refreshFromHost() {
        if (!isAdded || view == null) return
        val host = parentFragment as? SandboxFragment ?: return
        val ctx = context ?: return
        val content = llContent ?: return
        val bundle = host.fullPlanBundle

        if (bundle == null || bundle.progress.categories.isEmpty()) {
            scrollPage?.visibility = View.GONE
            llEmpty?.visibility = View.VISIBLE
            tvEmptyTitle?.text = if (host.isLoadingData) "正在同步培养方案学分进度..." else "暂未获取到培养方案学分缺口"
            tvEmptyDesc?.text = if (host.isLoadingData) {
                "拉取完成后将自动计算各通识与专业模块剩余缺口。"
            } else {
                "请确认教务登录状态，点击右上角刷新按钮重新同步学业情况。"
            }
            return
        }

        val progressList = SandboxRuleEngine.computeModuleGapProgress(
            plan = host.activePlan,
            bundle = bundle,
            authoritativeCatalog = host.authoritativeCatalog,
            rules = host.sandboxRules,
            studentGrade = host.studentProfile?.grade.orEmpty()
        )
        if (progressList.isEmpty()) {
            scrollPage?.visibility = View.GONE
            llEmpty?.visibility = View.VISIBLE
            tvEmptyTitle?.text = "暂无待核算学分模块"
            tvEmptyDesc?.text = "当前培养计划未解析出可展示的学分模块。"
            return
        }

        llEmpty?.visibility = View.GONE
        scrollPage?.visibility = View.VISIBLE
        content.removeAllViews()

        val density = ctx.resources.displayMetrics.density
        val satisfiedCount = progressList.count { it.isSatisfied && !it.isOverSelected }
        val overCount = progressList.count { it.isOverSelected }
        val remainingCount = progressList.count { !it.isSatisfied }
        val totalInProg = progressList.sumOf { it.inProgressCredits }
        val totalSandbox = progressList.sumOf { it.sandboxAddedCredits }

        // 顶部汇总卡片 + 三色图例
        val summaryCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_badge_rounded)
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface))
            setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        val titleParts = mutableListOf("共 ${progressList.size} 项学分模块")
        if (remainingCount > 0) titleParts.add("仍缺 $remainingCount 项")
        if (satisfiedCount > 0) titleParts.add("已满 $satisfiedCount 项")
        if (overCount > 0) titleParts.add("超选 $overCount 项")

        summaryCard.addView(TextView(ctx).apply {
            text = titleParts.joinToString(" · ")
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        })
        summaryCard.addView(TextView(ctx).apply {
            text = "已计入在修 ${"%.1f".format(totalInProg)} 分 + 沙盘拟选 ${"%.1f".format(totalSandbox)} 分 · 点击可选模块直达选课"
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            setPadding(0, (3 * density).toInt(), 0, (6 * density).toInt())
        })
        summaryCard.addView(SandboxGapCardViewHelper.createLegendRow(ctx))
        content.addView(summaryCard)

        val remainingSelectable = progressList.filter { it.isSelectablePool && !it.isSatisfied }
        val satisfiedSelectable = progressList.filter { it.isSelectablePool && it.isSatisfied }
        val fixedModules = progressList.filter { !it.isSelectablePool }

        fun addSection(header: String, items: List<ModuleGapProgress>, clickable: Boolean) {
            if (items.isEmpty()) return
            content.addView(TextView(ctx).apply {
                text = header
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                setPadding((4 * density).toInt(), (6 * density).toInt(), (4 * density).toInt(), (6 * density).toInt())
            })
            for (gap in items) {
                content.addView(
                    SandboxGapCardViewHelper.createGapCardView(
                        ctx = ctx,
                        gap = gap,
                        cardBgColorRes = R.color.surface,
                        onClick = if (clickable) {
                            { host.jumpFromGapToLiveSelection(gap) }
                        } else {
                            null
                        }
                    )
                )
            }
        }

        addSection("仍缺学分（点击直接去选课）", remainingSelectable, clickable = true)
        addSection("已满足模块", satisfiedSelectable, clickable = true)
        addSection("固定 / 实践类模块", fixedModules, clickable = false)
    }
}

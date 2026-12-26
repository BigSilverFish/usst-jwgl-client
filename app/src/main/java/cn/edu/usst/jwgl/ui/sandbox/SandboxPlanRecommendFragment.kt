package cn.edu.usst.jwgl.ui.sandbox

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.CategorizedPlanCourses
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.ModuleGapProgress
import cn.edu.usst.jwgl.data.model.PlanCourseViewItem
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine

class SandboxPlanRecommendFragment : Fragment() {

    private var rvPlan: RecyclerView? = null
    private var llLoading: LinearLayout? = null
    private var llEmpty: LinearLayout? = null

    private lateinit var planAdapter: SandboxPlanBrowseAdapter
    private var deferredExpanded = false
    private var gapsExpanded = false
    private var currentGapProgress: List<ModuleGapProgress> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox_plan, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rvPlan = view.findViewById(R.id.rvSandboxPlan)
        llLoading = view.findViewById(R.id.llPlanLoading)
        llEmpty = view.findViewById(R.id.llPlanEmpty)

        planAdapter = SandboxPlanBrowseAdapter(
            onPickSections = { item -> onPlanCourseClicked(item) },
            onGapModuleClick = { module -> onGapModuleClicked(module) },
            onToggleDeferred = {
                deferredExpanded = !deferredExpanded
                refreshFromHost()
            },
            onToggleGaps = {
                gapsExpanded = !gapsExpanded
                refreshFromHost()
            }
        )

        rvPlan?.layoutManager = LinearLayoutManager(requireContext())
        rvPlan?.adapter = planAdapter
        refreshFromHost()
    }

    private fun onPlanCourseClicked(item: PlanCourseViewItem) {
        val host = parentFragment as? SandboxFragment ?: return
        if (host.hasLiveOrSnapshotPreview()) {
            val authMod = host.authoritativeCatalog?.lookup(item.course.code, item.course.name)
            host.openLiveSelectionWithFilter(
                keyword = item.course.code.ifBlank { item.course.name },
                preferredTabId = authMod?.tabId,
                preferredTabName = authMod?.tabName
            )
            return
        }
        val preset = host.activePlan.entries.firstOrNull {
            it.actionType == EntryActionType.PRESET_KEEP &&
                it.status != EntryStatus.DROPPED &&
                item.course.code.isNotBlank() &&
                it.kcdm == item.course.code
        }
        if (preset != null) {
            host.openSwitchModeForPreset(preset)
        } else {
            host.openSchoolSearch(
                keyword = item.course.code.ifBlank { item.course.name },
                moduleName = null,
                switchingPreset = null
            )
        }
    }

    private fun onGapModuleClicked(module: CreditCategory) {
        val host = parentFragment as? SandboxFragment ?: return
        val matched = currentGapProgress.firstOrNull { it.category.id == module.id }
        val title = matched?.displayTitle ?: module.name
        val targetCat = SandboxRuleEngine.resolveCategoryForGapModule(
            moduleId = module.id,
            moduleName = module.name,
            displayTitle = title,
            bundle = host.fullPlanBundle,
            rules = host.sandboxRules
        )
        if (host.hasLiveOrSnapshotPreview()) {
            val tabHint = when (targetCat) {
                SandboxCourseCategory.GENERAL_EDUCATION -> "通识"
                SandboxCourseCategory.PHYSICAL_EDUCATION -> "体育"
                SandboxCourseCategory.MAJOR_FOUNDATION -> "主修"
                SandboxCourseCategory.RETAKE_STANDALONE -> "重修"
                else -> null
            }
            val attrFilter = if (targetCat == SandboxCourseCategory.GENERAL_EDUCATION) {
                module.name.trim().takeIf { it.isNotEmpty() && !it.contains("通识") }
            } else {
                null
            }
            host.openLiveSelectionWithFilter(
                keyword = "",
                preferredTabId = null,
                preferredTabName = tabHint,
                attributionFilter = attrFilter
            )
            return
        }
        host.openSchoolSearch(
            keyword = "",
            moduleName = title,
            switchingPreset = null,
            moduleId = module.id,
            targetCategory = targetCat
        )
    }

    fun refreshFromHost() {
        if (!isAdded || view == null) return
        val host = parentFragment as? SandboxFragment ?: return

        if (host.isLoadingData && host.fullPlanBundle == null) {
            llLoading?.visibility = View.VISIBLE
            llEmpty?.visibility = View.GONE
            rvPlan?.visibility = View.GONE
            return
        }
        llLoading?.visibility = View.GONE

        val categorized = host.categorizedPlanCourses ?: CategorizedPlanCourses()
        val hasAny = categorized.plannedForTerm.isNotEmpty() ||
            categorized.retakeOrMissed.isNotEmpty() ||
            categorized.gapModules.isNotEmpty() ||
            categorized.deferredOrOther.isNotEmpty()

        if (!hasAny) {
            rvPlan?.visibility = View.GONE
            llEmpty?.visibility = View.VISIBLE
        } else {
            llEmpty?.visibility = View.GONE
            rvPlan?.visibility = View.VISIBLE
            val gapProgress = SandboxRuleEngine.computeModuleGapProgress(
                plan = host.activePlan,
                bundle = host.fullPlanBundle,
                authoritativeCatalog = host.authoritativeCatalog,
                rules = host.sandboxRules,
                studentGrade = host.studentProfile?.grade.orEmpty()
            )
            currentGapProgress = gapProgress
            planAdapter.submitCategorized(categorized, deferredExpanded, gapProgress, gapsExpanded)
        }
    }
}

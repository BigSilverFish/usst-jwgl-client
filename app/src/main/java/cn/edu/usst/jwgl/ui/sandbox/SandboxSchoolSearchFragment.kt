package cn.edu.usst.jwgl.ui.sandbox

import android.content.Context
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
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.CandidatePlanRelation
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.GeneralSubModulePreset
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxAuditReport
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SchoolCourseClassification
import cn.edu.usst.jwgl.data.network.CourseCatalogService
import cn.edu.usst.jwgl.data.network.LappClient
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SandboxSchoolSearchFragment : Fragment() {

    private var bannerSwitchMode: LinearLayout? = null
    private var tvSwitchModeHint: TextView? = null
    private var btnCancelSwitchMode: TextView? = null
    private var etKeyword: EditText? = null
    private var btnClearKeyword: ImageView? = null
    private var btnToggleFilters: LinearLayout? = null
    private var ivFilterIcon: ImageView? = null
    private var tvFilterToggleLabel: TextView? = null
    private var bannerModuleFilter: LinearLayout? = null
    private var tvModuleFilterHint: TextView? = null
    private var btnClearModuleFilter: TextView? = null
    private var cgSchoolCategories: ChipGroup? = null
    private var hsvGeneralSubModules: HorizontalScrollView? = null
    private var cgGeneralSubModules: ChipGroup? = null
    private var llFilterDrawer: LinearLayout? = null
    private var chipMyCampus: Chip? = null
    private var chipHideTaken: Chip? = null
    private var chipNoConflict: Chip? = null
    private var chipInLivePool: Chip? = null
    private var chipDay: Chip? = null
    private var chipSection: Chip? = null
    private var chipResetFilters: Chip? = null
    private var rvSchool: RecyclerView? = null
    private var llLoading: LinearLayout? = null
    private var llEmpty: LinearLayout? = null
    private var tvEmptyTitle: TextView? = null
    private var tvEmptyDesc: TextView? = null

    private lateinit var schoolAdapter: SandboxSchoolCourseAdapter
    private val searchHandler = Handler(Looper.getMainLooper())
    private val searchRunnable = Runnable { refreshFromHost() }

    private var filtersExpanded = false
    private var selectedDay = -1
    private var selectedSection = "-1"
    private var selectedCategory: SandboxCourseCategory = SandboxCourseCategory.ALL
    private var pendingModuleFilter: String? = null
    private var pendingModuleId: String? = null
    private var switchingPresetEntry: SandboxEntry? = null
    private var displayLimit: Int = 150
    private var suppressTextWatcher = false
    private var suppressChipSelection = false
    private var userTouchedInLivePoolChip = false
    private var lastVisibleCategories: List<SandboxCourseCategory> = emptyList()
    private var lastSubModulePresets: List<GeneralSubModulePreset> = emptyList()
    private val categoryChipMap = linkedMapOf<SandboxCourseCategory, Chip>()
    private val generalSubModuleChips = mutableListOf<Pair<String?, Chip>>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox_school, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bannerSwitchMode = view.findViewById(R.id.bannerSwitchMode)
        tvSwitchModeHint = view.findViewById(R.id.tvSwitchModeHint)
        btnCancelSwitchMode = view.findViewById(R.id.btnCancelSwitchMode)
        etKeyword = view.findViewById(R.id.etSandboxKeyword)
        btnClearKeyword = view.findViewById(R.id.btnClearKeyword)
        btnToggleFilters = view.findViewById(R.id.btnToggleFilters)
        ivFilterIcon = view.findViewById(R.id.ivFilterIcon)
        tvFilterToggleLabel = view.findViewById(R.id.tvFilterToggleLabel)
        bannerModuleFilter = view.findViewById(R.id.bannerModuleFilter)
        tvModuleFilterHint = view.findViewById(R.id.tvModuleFilterHint)
        btnClearModuleFilter = view.findViewById(R.id.btnClearModuleFilter)
        cgSchoolCategories = view.findViewById(R.id.cgSchoolCategories)
        hsvGeneralSubModules = view.findViewById(R.id.hsvGeneralSubModules)
        cgGeneralSubModules = view.findViewById(R.id.cgGeneralSubModules)
        llFilterDrawer = view.findViewById(R.id.llFilterDrawer)
        chipMyCampus = view.findViewById(R.id.chipFilterMyCampus)
        chipHideTaken = view.findViewById(R.id.chipFilterHideTaken)
        chipNoConflict = view.findViewById(R.id.chipFilterNoConflict)
        chipInLivePool = view.findViewById(R.id.chipFilterInLivePool)
        chipDay = view.findViewById(R.id.chipFilterDay)
        chipSection = view.findViewById(R.id.chipFilterSection)
        chipResetFilters = view.findViewById(R.id.chipResetFilters)
        rvSchool = view.findViewById(R.id.rvSandboxSchool)
        llLoading = view.findViewById(R.id.llSchoolLoading)
        llEmpty = view.findViewById(R.id.llSchoolEmpty)
        tvEmptyTitle = view.findViewById(R.id.tvSchoolEmptyTitle)
        tvEmptyDesc = view.findViewById(R.id.tvSchoolEmptyDesc)

        schoolAdapter = SandboxSchoolCourseAdapter(
            onAddClicked = { course, audit -> handleCourseAction(course, audit) },
            onLoadMore = {
                displayLimit += 150
                refreshFromHost(resetDisplayLimit = false)
            }
        )

        rvSchool?.layoutManager = LinearLayoutManager(requireContext())
        rvSchool?.adapter = schoolAdapter

        setupGeneralSubModuleChips((parentFragment as? SandboxFragment)?.sandboxRules?.categoryRules?.generalSubmodulePresets.orEmpty())
        setupControls()
        consumeHostPendingIntent()
        updateFilterIndicator()
        refreshFromHost()
    }

    override fun onDestroyView() {
        searchHandler.removeCallbacks(searchRunnable)
        super.onDestroyView()
    }

    private fun setupControls() {
        btnCancelSwitchMode?.setOnClickListener {
            clearSwitchModeInternal()
            suppressTextWatcher = true
            etKeyword?.setText("")
            suppressTextWatcher = false
            btnClearKeyword?.visibility = View.GONE
            refreshFromHost()
        }

        btnClearModuleFilter?.setOnClickListener {
            pendingModuleFilter = null
            pendingModuleId = null
            updateFilterIndicator()
            refreshFromHost()
        }

        etKeyword?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val hasText = !s.isNullOrEmpty()
                btnClearKeyword?.visibility = if (hasText) View.VISIBLE else View.GONE
                if (suppressTextWatcher) return
                searchHandler.removeCallbacks(searchRunnable)
                searchHandler.postDelayed(searchRunnable, 150L)
            }
        })

        etKeyword?.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchHandler.removeCallbacks(searchRunnable)
                val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                refreshFromHost()
                true
            } else {
                false
            }
        }

        btnClearKeyword?.setOnClickListener {
            searchHandler.removeCallbacks(searchRunnable)
            etKeyword?.setText("")
            pendingModuleFilter = null
            pendingModuleId = null
            updateFilterIndicator()
            refreshFromHost()
        }

        btnToggleFilters?.setOnClickListener {
            filtersExpanded = !filtersExpanded
            llFilterDrawer?.visibility = if (filtersExpanded) View.VISIBLE else View.GONE
            updateFilterIndicator()
        }

        chipMyCampus?.setOnCheckedChangeListener { _, _ ->
            updateFilterIndicator()
            refreshFromHost()
        }
        chipHideTaken?.setOnCheckedChangeListener { _, _ ->
            updateFilterIndicator()
            refreshFromHost()
        }
        chipNoConflict?.setOnCheckedChangeListener { _, _ ->
            updateFilterIndicator()
            refreshFromHost()
        }
        chipInLivePool?.setOnCheckedChangeListener { _, _ ->
            if (!suppressChipSelection) {
                userTouchedInLivePoolChip = true
            }
            updateFilterIndicator()
            refreshFromHost()
        }

        chipDay?.setOnClickListener {
            val days = listOf("全部星期" to -1, "周一" to 1, "周二" to 2, "周三" to 3, "周四" to 4, "周五" to 5, "周六" to 6, "周日" to 7)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("按星期筛选")
                .setItems(days.map { it.first }.toTypedArray()) { _, which ->
                    selectedDay = days[which].second
                    chipDay?.text = if (selectedDay == -1) "星期: 全部 ▼" else "${days[which].first} ▼"
                    updateFilterIndicator()
                    refreshFromHost()
                }
                .show()
        }

        chipSection?.setOnClickListener {
            val sections = listOf(
                "全部时段" to "-1",
                "1-2节" to "1-2",
                "3-5节" to "3-5",
                "6-7节" to "6-7",
                "8-10节" to "8-10",
                "11-13节" to "11-13"
            )
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("按时段筛选")
                .setItems(sections.map { it.first }.toTypedArray()) { _, which ->
                    selectedSection = sections[which].second
                    chipSection?.text = if (selectedSection == "-1") "时段: 全部 ▼" else "${sections[which].first} ▼"
                    updateFilterIndicator()
                    refreshFromHost()
                }
                .show()
        }

        chipResetFilters?.setOnClickListener {
            chipMyCampus?.isChecked = true
            chipHideTaken?.isChecked = true
            chipNoConflict?.isChecked = false
            userTouchedInLivePoolChip = false
            chipInLivePool?.isChecked = false
            selectedDay = -1
            selectedSection = "-1"
            selectedCategory = SandboxCourseCategory.ALL
            pendingModuleFilter = null
            pendingModuleId = null
            chipDay?.text = "星期: 全部 ▼"
            chipSection?.text = "时段: 全部 ▼"
            syncGeneralSubModuleSelection()
            updateFilterIndicator()
            refreshFromHost()
        }
    }

    private fun setupGeneralSubModuleChips(presets: List<GeneralSubModulePreset>) {
        if (presets == lastSubModulePresets && generalSubModuleChips.isNotEmpty()) {
            syncGeneralSubModuleSelection()
            return
        }
        lastSubModulePresets = presets
        val group = cgGeneralSubModules ?: return
        val inflater = LayoutInflater.from(requireContext())
        suppressChipSelection = true
        group.removeAllViews()
        generalSubModuleChips.clear()

        presets.forEach { preset ->
            val filterVal = preset.filter?.takeIf { it.isNotBlank() }
            val chip = (inflater.inflate(R.layout.item_sandbox_category_chip, group, false) as Chip).apply {
                id = View.generateViewId()
                text = preset.label
                setOnCheckedChangeListener { _, isChecked ->
                    if (!suppressChipSelection && isChecked) {
                        pendingModuleFilter = filterVal
                        pendingModuleId = null
                        updateFilterIndicator()
                        refreshFromHost()
                    }
                }
            }
            group.addView(chip)
            generalSubModuleChips.add(filterVal to chip)
        }
        suppressChipSelection = false
        syncGeneralSubModuleSelection()
    }

    private fun refreshGeneralSubModuleGapBadges(host: SandboxFragment) {
        val gapList = if (host.fullPlanBundle != null) {
            SandboxRuleEngine.computeModuleGapProgress(
                host.activePlan,
                host.fullPlanBundle,
                host.authoritativeCatalog,
                host.sandboxRules,
                studentGrade = host.studentProfile?.grade.orEmpty()
            )
        } else {
            emptyList()
        }
        val presets = lastSubModulePresets
        generalSubModuleChips.forEachIndexed { idx, (filterKey, chip) ->
            val baseLabel = presets.getOrNull(idx)?.label ?: return@forEachIndexed
            if (filterKey.isNullOrBlank()) {
                chip.text = baseLabel
                return@forEachIndexed
            }
            val gap = filterKey.split("|")
                .mapNotNull { tk -> SandboxRuleEngine.findGapForModuleName(tk, gapList, host.sandboxRules) }
                .firstOrNull()
            chip.text = when {
                gap != null && !gap.isSatisfied -> "$baseLabel · 缺${"%.1f".format(gap.remainingGapCredits)}分"
                gap != null -> "$baseLabel · 已满"
                else -> baseLabel
            }
        }
    }

    private fun syncGeneralSubModuleSelection() {
        val mod = pendingModuleFilter
        val matchedPair = if (mod.isNullOrBlank()) {
            generalSubModuleChips.firstOrNull { it.first == null }
        } else {
            generalSubModuleChips.firstOrNull { (key, _) ->
                key != null && (key.equals(mod, ignoreCase = true) ||
                    key.split("|").any { tk -> mod.contains(tk, ignoreCase = true) })
            }
        }
        suppressChipSelection = true
        if (matchedPair != null) {
            matchedPair.second.isChecked = true
        } else {
            cgGeneralSubModules?.clearCheck()
        }
        suppressChipSelection = false
    }

    private fun syncCategoryChips(host: SandboxFragment) {
        val presets = host.sandboxRules.categoryRules?.generalSubmodulePresets.orEmpty()
        setupGeneralSubModuleChips(presets)
        refreshGeneralSubModuleGapBadges(host)
        val hasLivePool = host.authoritativeCatalog?.isNotEmpty == true
        chipInLivePool?.visibility = if (hasLivePool) View.VISIBLE else View.GONE
        if (hasLivePool && !userTouchedInLivePoolChip && chipInLivePool?.isChecked != true) {
            suppressChipSelection = true
            chipInLivePool?.isChecked = true
            suppressChipSelection = false
            updateFilterIndicator()
        }
        val group = cgSchoolCategories ?: return
        val visible = SandboxRuleEngine.getVisibleSearchCategories(
            studyTerm = host.getTargetStudyTerm(),
            allSchoolCourses = host.allSchoolCourses,
            academicCourses = host.fullPlanBundle?.flatCourses.orEmpty(),
            rules = host.sandboxRules,
            authoritativeCatalog = host.authoritativeCatalog
        )
        if (selectedCategory !in visible) {
            selectedCategory = SandboxCourseCategory.ALL
            pendingModuleFilter = null
            pendingModuleId = null
        }

        if (visible != lastVisibleCategories) {
            lastVisibleCategories = visible
            val inflater = LayoutInflater.from(requireContext())
            suppressChipSelection = true
            group.removeAllViews()
            categoryChipMap.clear()
            visible.forEach { cat ->
                val chip = (inflater.inflate(R.layout.item_sandbox_category_chip, group, false) as Chip).apply {
                    id = View.generateViewId()
                    text = cat.displayName
                    setOnCheckedChangeListener { _, isChecked ->
                        if (!suppressChipSelection && isChecked && selectedCategory != cat) {
                            selectedCategory = cat
                            pendingModuleId = null
                            pendingModuleFilter = null
                            updateFilterIndicator()
                            refreshFromHost()
                        }
                    }
                }
                group.addView(chip)
                categoryChipMap[cat] = chip
            }
            suppressChipSelection = false
        }

        suppressChipSelection = true
        categoryChipMap[selectedCategory]?.isChecked = true
        suppressChipSelection = false
        hsvGeneralSubModules?.visibility =
            if (selectedCategory == SandboxCourseCategory.GENERAL_EDUCATION) View.VISIBLE else View.GONE
        syncGeneralSubModuleSelection()
    }

    fun applySearchRequest(
        keyword: String = "",
        moduleName: String? = null,
        switchingPreset: SandboxEntry? = null,
        moduleId: String? = null,
        targetCategory: SandboxCourseCategory? = null
    ) {
        if (!isAdded || view == null) return
        searchHandler.removeCallbacks(searchRunnable)
        switchingPresetEntry = switchingPreset
        if (switchingPreset != null) {
            bannerSwitchMode?.visibility = View.VISIBLE
            tvSwitchModeHint?.text = "正为《${switchingPreset.kcmc}》选择换班（原: ${switchingPreset.bjdm.ifBlank { switchingPreset.lsmc }}）"
            selectedCategory = SandboxCourseCategory.ALL
        } else {
            clearSwitchModeInternal()
        }

        if (!moduleName.isNullOrBlank() || !moduleId.isNullOrBlank()) {
            val host = parentFragment as? SandboxFragment
            selectedCategory = targetCategory ?: SandboxRuleEngine.resolveCategoryForGapModule(
                moduleId = moduleId.orEmpty(),
                moduleName = moduleName.orEmpty(),
                displayTitle = moduleName.orEmpty(),
                bundle = host?.fullPlanBundle,
                rules = host?.sandboxRules ?: SandboxRulesConfig.empty()
            )
        }
        pendingModuleFilter = moduleName
        pendingModuleId = moduleId
        suppressTextWatcher = true
        etKeyword?.setText(keyword)
        etKeyword?.setSelection(keyword.length)
        suppressTextWatcher = false
        btnClearKeyword?.visibility = if (keyword.isNotEmpty()) View.VISIBLE else View.GONE
        syncGeneralSubModuleSelection()
        updateFilterIndicator()
        refreshFromHost()
    }

    private fun consumeHostPendingIntent() {
        val host = parentFragment as? SandboxFragment ?: return
        val req = host.consumePendingSchoolSearchRequest() ?: return
        applySearchRequest(req.keyword, req.moduleName, req.switchingPreset, req.moduleId, req.targetCategory)
    }

    private fun clearSwitchModeInternal() {
        switchingPresetEntry = null
        bannerSwitchMode?.visibility = View.GONE
    }

    private fun updateFilterIndicator() {
        val ctx = context ?: return
        val activeCount = (if (chipMyCampus?.isChecked == true) 1 else 0) +
            (if (chipHideTaken?.isChecked == true) 1 else 0) +
            (if (chipNoConflict?.isChecked == true) 1 else 0) +
            (if (chipInLivePool?.visibility == View.VISIBLE && chipInLivePool?.isChecked == true) 1 else 0) +
            (if (selectedDay > 0) 1 else 0) +
            (if (selectedSection != "-1") 1 else 0)
        val arrow = if (filtersExpanded) "▴" else "▾"
        tvFilterToggleLabel?.text = if (activeCount > 0) "筛选·$activeCount $arrow" else "筛选 $arrow"

        val highlight = filtersExpanded ||
            chipNoConflict?.isChecked == true ||
            (chipInLivePool?.visibility == View.VISIBLE && chipInLivePool?.isChecked == true) ||
            selectedDay > 0 ||
            selectedSection != "-1"
        val tintCol = ContextCompat.getColor(ctx, if (highlight) R.color.primary else R.color.text_primary)
        tvFilterToggleLabel?.setTextColor(tintCol)
        ivFilterIcon?.setColorFilter(
            ContextCompat.getColor(ctx, if (highlight) R.color.primary else R.color.text_secondary)
        )

        val mod = pendingModuleFilter
        val subchipMatched = selectedCategory == SandboxCourseCategory.GENERAL_EDUCATION &&
            !mod.isNullOrBlank() &&
            generalSubModuleChips.any { (key, _) ->
                key != null && (key.equals(mod, ignoreCase = true) ||
                    key.split("|").any { tk -> mod.contains(tk, ignoreCase = true) })
            }
        if (!mod.isNullOrBlank() && !subchipMatched) {
            bannerModuleFilter?.visibility = View.VISIBLE
            tvModuleFilterHint?.text = "缺口模块筛选：$mod"
        } else {
            bannerModuleFilter?.visibility = View.GONE
        }
    }

    fun refreshFromHost(resetDisplayLimit: Boolean = true) {
        if (!isAdded || view == null) return
        if (resetDisplayLimit) {
            displayLimit = 150
        }
        consumeHostPendingIntent()
        val host = parentFragment as? SandboxFragment ?: return
        syncCategoryChips(host)

        if (host.isLoadingData && host.allSchoolCourses.isEmpty()) {
            llLoading?.visibility = View.VISIBLE
            llEmpty?.visibility = View.GONE
            rvSchool?.visibility = View.GONE
            return
        }
        llLoading?.visibility = View.GONE

        val filtered = filterSchoolCourses(host)
        if (filtered.isEmpty()) {
            rvSchool?.visibility = View.GONE
            llEmpty?.visibility = View.VISIBLE
            tvEmptyTitle?.text = when {
                host.allSchoolCourses.isEmpty() -> "未获取到目标学期全校课表"
                selectedCategory == SandboxCourseCategory.RETAKE_STANDALONE -> "未找到匹配的单开重修班"
                selectedCategory != SandboxCourseCategory.ALL -> "「${selectedCategory.displayName}」下暂无匹配教学班"
                else -> "未找到匹配教学班"
            }
            tvEmptyDesc?.text = if (host.allSchoolCourses.isEmpty()) {
                "请点击右上角刷新同步全校课表"
            } else {
                "可尝试切换分类、缩短关键词，或点「筛选」放宽校区/冲突条件"
            }
        } else {
            llEmpty?.visibility = View.GONE
            rvSchool?.visibility = View.VISIBLE
            schoolAdapter.submitState(
                courses = filtered.take(displayLimit),
                plan = host.activePlan,
                profile = host.studentProfile,
                studentMajorCode = host.studentMajorCode,
                effectiveCampus = host.getEffectiveCampus(),
                studyTerm = host.getTargetStudyTerm(),
                rules = host.sandboxRules,
                academicCourses = host.fullPlanBundle?.flatCourses.orEmpty(),
                switchingPresetEntry = switchingPresetEntry,
                authoritativeCatalog = host.authoritativeCatalog,
                totalAvailableCount = filtered.size
            )
        }
    }

    private fun filterSchoolCourses(host: SandboxFragment): List<MergedSchoolCourse> {
        val kw = etKeyword?.text?.toString()?.trim().orEmpty()
        val onlyMyCampus = chipMyCampus?.isChecked == true
        val hideTaken = chipHideTaken?.isChecked == true
        val hideConflict = chipNoConflict?.isChecked == true
        val effectiveCampus = host.getEffectiveCampus()
        val modFilter = pendingModuleFilter
        val modId = pendingModuleId
        val moduleCodes = if (!modId.isNullOrBlank()) {
            SandboxRuleEngine.getCourseCodesForGapModule(modId, modFilter.orEmpty(), host.fullPlanBundle)
        } else {
            emptySet()
        }
        val planIndex = SandboxRuleEngine.buildPlanClassificationIndex(
            host.fullPlanBundle?.flatCourses.orEmpty()
        )
        val plannedTermCodes = host.categorizedPlanCourses?.plannedForTerm
            ?.mapNotNull { it.course.code.takeIf(String::isNotBlank) }
            ?.toSet()
            .orEmpty()

        val matchedPairs = host.allSchoolCourses.asSequence()
            .filter { c ->
                if (kw.isBlank() && modFilter.isNullOrBlank() && c.isGraduate) false else true
            }
            .filter { c ->
                if (hideTaken &&
                    switchingPresetEntry == null &&
                    selectedCategory != SandboxCourseCategory.RETAKE_STANDALONE &&
                    SandboxRuleEngine.isAlreadyTakenOrInProgress(c, planIndex)
                ) {
                    false
                } else {
                    true
                }
            }
            .filter { c ->
                if (chipInLivePool?.visibility == View.VISIBLE && chipInLivePool?.isChecked == true) {
                    host.authoritativeCatalog?.lookup(c.kcdm, c.kcmc) != null
                } else {
                    true
                }
            }
            .map { c ->
                c to SandboxRuleEngine.classifySchoolCourse(
                    c, host.studentProfile, planIndex, host.sandboxRules, host.authoritativeCatalog
                )
            }
            .filter { (_, cls) ->
                selectedCategory == SandboxCourseCategory.ALL || cls.category == selectedCategory
            }
            .filter { (c, cls) ->
                if (modFilter.isNullOrBlank() && moduleCodes.isEmpty()) true
                else {
                    val codeHit = moduleCodes.isNotEmpty() && c.kcdm.trim() in moduleCodes
                    val tokens = modFilter.orEmpty().split("|").map { it.trim() }.filter { it.isNotEmpty() }
                    val aff = cls.subModule.ifBlank {
                        CourseCatalogService.getAffiliation(c.kcdm, c.kcmc)
                            .ifBlank { CourseCatalogService.heuristicAffiliation(c.kcdm, c.kcmc) }
                    }
                    if (selectedCategory == SandboxCourseCategory.GENERAL_EDUCATION) {
                        codeHit || tokens.any { tk ->
                            aff.contains(tk, ignoreCase = true) ||
                                (aff.isNotBlank() && tk.contains(aff, ignoreCase = true)) ||
                                (moduleCodes.isEmpty() && c.kcmc.contains(tk, ignoreCase = true))
                        }
                    } else if (moduleCodes.isNotEmpty()) {
                        codeHit
                    } else {
                        tokens.any { tk ->
                            aff.contains(tk, ignoreCase = true) ||
                                (aff.isNotBlank() && tk.contains(aff, ignoreCase = true))
                        }
                    }
                }
            }
            .filter { (c, _) ->
                if (kw.isBlank()) true
                else {
                    val normKw = LappClient.normalizeKeyword(kw)
                    LappClient.normalizeKeyword(c.kcmc).contains(normKw) ||
                        c.kcdm.contains(kw, ignoreCase = true) ||
                        c.bjmc.contains(kw, ignoreCase = true) ||
                        c.bjdm.contains(kw, ignoreCase = true) ||
                        c.lsmc.contains(kw, ignoreCase = true)
                }
            }
            .filter { (c, _) ->
                if (selectedDay <= 0) true else c.slots.any { it.zj == selectedDay }
            }
            .filter { (c, _) ->
                if (selectedSection == "-1") true
                else c.rawItems.any { LappClient.matchesSection(it, selectedSection) }
            }
            .filter { (c, _) ->
                if (!onlyMyCampus || switchingPresetEntry != null) true
                else SandboxRuleEngine.isSameCampusArea(effectiveCampus, SandboxRuleEngine.inferCourseCampus(c))
            }
            .filter { (c, _) ->
                if (!hideConflict) true
                else !SandboxRuleEngine.shouldHideByConflictFilter(c, host.activePlan, switchingPresetEntry)
            }
            .filter { (c, _) ->
                val sw = switchingPresetEntry
                if (sw == null) true
                else c.bjmc != sw.bjdm && c.bjdm != sw.bjdm
            }
            .toList()

        return when (selectedCategory) {
            SandboxCourseCategory.RETAKE_STANDALONE -> matchedPairs
                .sortedWith(compareByDescending<Pair<MergedSchoolCourse, SchoolCourseClassification>> { it.second.isPersonalFailedCourse })
                .map { it.first }
            SandboxCourseCategory.MAJOR_FOUNDATION -> matchedPairs
                .sortedWith(
                    compareByDescending<Pair<MergedSchoolCourse, SchoolCourseClassification>> { it.first.kcdm in plannedTermCodes }
                        .thenByDescending { it.second.isPersonalFailedCourse }
                )
                .map { it.first }
            else -> if (kw.isNotBlank()) {
                matchedPairs
                    .sortedWith(
                        compareByDescending<Pair<MergedSchoolCourse, SchoolCourseClassification>> {
                            it.first.kcdm.isNotBlank() && it.first.kcdm in planIndex.byCode
                        }.thenBy {
                            it.first.kcdm !in planIndex.byCode && it.first.kcmc.trim() in planIndex.byName
                        }
                    )
                    .map { it.first }
            } else {
                matchedPairs.map { it.first }
            }
        }
    }

    private fun handleCourseAction(course: MergedSchoolCourse, audit: SandboxAuditReport) {
        val host = parentFragment as? SandboxFragment ?: return

        when (audit.relation) {
            CandidatePlanRelation.EXACT_ACTIVE -> {
                val existing = host.activePlan.entries.firstOrNull { it.id == audit.exactEntryId } ?: return
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("移出已选教学班")
                    .setMessage("当前《${course.kcmc}》(${course.bjmc.ifBlank { course.lsmc }}) 已在方案中，是否移出？")
                    .setPositiveButton("移出") { _, _ ->
                        if (existing.actionType == EntryActionType.SWITCH) {
                            SandboxRuleEngine.revertPresetSwitch(host.activePlan, existing)
                            Toast.makeText(requireContext(), "已撤销换班并恢复原预置班", Toast.LENGTH_SHORT).show()
                        } else {
                            host.activePlan.entries.removeAll { it.id == existing.id }
                            Toast.makeText(requireContext(), "已移出《${course.kcmc}》", Toast.LENGTH_SHORT).show()
                        }
                        host.onPlanMutated()
                    }
                    .setNegativeButton("保留", null)
                    .show()
                return
            }
            CandidatePlanRelation.PRESET_REPLACED_OUT -> {
                val orig = host.activePlan.entries.firstOrNull { it.id == audit.exactEntryId } ?: return
                SandboxRuleEngine.revertPresetSwitch(host.activePlan, orig)
                host.onPlanMutated()
                Toast.makeText(requireContext(), "已恢复原预置班《${course.kcmc}》", Toast.LENGTH_SHORT).show()
                return
            }
            CandidatePlanRelation.PRESET_EXACT_KEEP -> {
                Toast.makeText(requireContext(), "该班是官方预置保底原班，如需改选请点击同课其他班", Toast.LENGTH_SHORT).show()
                return
            }
            else -> Unit
        }

        val presetToSwitch = switchingPresetEntry
            ?: if (audit.relation == CandidatePlanRelation.PRESET_OTHER_SECTION) {
                host.activePlan.entries.firstOrNull { it.id == audit.presetTargetEntryId }
            } else {
                null
            }

        val actionTitle = if (presetToSwitch != null) "确认模拟换选《${course.kcmc}》" else "加入沙盘提示"
        val positiveText = if (presetToSwitch != null) "仍然换选" else "仍然加入"

        fun commitEntry() {
            if (presetToSwitch != null) {
                SandboxRuleEngine.applyPresetSwitch(
                    plan = host.activePlan,
                    presetEntry = presetToSwitch,
                    newCandidate = course,
                    inferredCampus = audit.inferredCampus
                )
                clearSwitchModeInternal()
                Toast.makeText(requireContext(), "已模拟换选至 ${course.bjmc.ifBlank { course.lsmc }}", Toast.LENGTH_SHORT).show()
            } else {
                val auth = host.authoritativeCatalog?.lookup(course.kcdm, course.kcmc)
                val leafCategories = SandboxRuleEngine.collectLeafCreditCategories(
                    host.fullPlanBundle?.progress?.categories.orEmpty()
                )
                val categoryNodeId = SandboxRuleEngine.matchGapModuleForCourse(
                    kcdm = course.kcdm,
                    kcmc = course.kcmc,
                    subModule = auth?.subModule.orEmpty(),
                    academicCourses = host.fullPlanBundle?.flatCourses.orEmpty(),
                    leafCategories = leafCategories,
                    coursesByCategory = host.fullPlanBundle?.progress?.coursesByCategory.orEmpty(),
                    rules = host.sandboxRules,
                    college = course.xy,
                    tabId = auth?.tabId.orEmpty(),
                    tabName = auth?.tabName.orEmpty()
                )?.id.orEmpty()
                val nextPriority = (host.activePlan.pendingActionEntries().maxOfOrNull { it.priority } ?: 0) + 1
                val entry = SandboxEntry.fromMergedSchoolCourse(
                    course = course,
                    categoryNodeId = categoryNodeId,
                    inferredCampus = audit.inferredCampus,
                    actionType = EntryActionType.ADD,
                    isFuzzyIntent = audit.isFuzzyPeCandidate,
                    priority = nextPriority,
                    kchId = auth?.kchId.orEmpty(),
                    categoryId = auth?.tabId.orEmpty()
                )
                host.activePlan.entries.add(entry)
                val msg = if (audit.isFuzzyPeCandidate) "已加入体育意向占位《${course.kcmc}》" else "已加入沙盘《${course.kcmc}》"
                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
            }
            host.onPlanMutated()
        }

        val blockingOrWarn = audit.conflicts.isNotEmpty() || audit.warnings.any { it.level == cn.edu.usst.jwgl.data.model.WarningLevel.WARN }
        val authForExcess = host.authoritativeCatalog?.lookup(course.kcdm, course.kcmc)
        val (maxCreditsForExcess, _) = SandboxRuleEngine.resolveCreditLimit(
            host.studentProfile,
            host.studentMajorCode,
            host.sandboxRules
        )
        val replacedKeysForExcess = presetToSwitch?.let { p ->
            setOfNotNull(
                p.kcdm.trim().takeIf(String::isNotEmpty),
                p.kcmc.trim().lowercase().takeIf(String::isNotEmpty)
            )
        }.orEmpty()
        val excessCheck = SandboxRuleEngine.evaluateSelectionCreditExcess(
            candidateCode = course.kcdm,
            candidateName = course.kcmc,
            candidateCredits = course.xf.toDoubleOrNull() ?: 0.0,
            candidateSubModule = authForExcess?.subModule.orEmpty(),
            candidateCollege = course.xy,
            candidateTabId = authForExcess?.tabId.orEmpty(),
            candidateTabName = authForExcess?.tabName.orEmpty(),
            currentTotalCredits = host.activePlan.activeNonReplacedCredits(),
            maxCredits = maxCreditsForExcess,
            isSameCourseSwitch = presetToSwitch != null,
            replacedCourseCredits = presetToSwitch?.xf ?: 0.0,
            replacedCourseKeys = replacedKeysForExcess,
            bundle = host.fullPlanBundle,
            existingPlanEntries = host.activePlan.entries,
            existingSelectedCourses = host.effectiveLiveSelectedCourses(),
            authoritativeCatalog = host.authoritativeCatalog,
            rules = host.sandboxRules,
            studentGrade = host.studentProfile?.grade.orEmpty()
        )
        if (blockingOrWarn || presetToSwitch != null || excessCheck.moduleExcess != null || excessCheck.isTotalCreditBlocked) {
            val msgLines = mutableListOf<String>()
            audit.conflicts.forEach { msgLines.add("• ${it.formatSummary()}") }
            audit.warnings.forEach { msgLines.add("• ${it.message}") }
            if (excessCheck.isTotalCreditBlocked && excessCheck.maxCredits != null &&
                msgLines.none { it.contains("超过每学期上限") }
            ) {
                msgLines.add("• 加入后总学分将达 ${"%.1f".format(excessCheck.projectedTotalCredits)} 分（超过上限 ${"%.1f".format(excessCheck.maxCredits)} 分，正式提交将被强行拦截）")
            }
            excessCheck.moduleExcess?.let { mw ->
                msgLines.add("• ${mw.formatSummary()}")
            }
            if (presetToSwitch != null) {
                msgLines.add("• 模拟换班提交时将先退原预置班再抢选此新班。")
            }
            if (msgLines.isEmpty()) {
                commitEntry()
            } else {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(actionTitle)
                    .setMessage(msgLines.joinToString("\n"))
                    .setPositiveButton(positiveText) { _, _ -> commitEntry() }
                    .setNegativeButton("取消", null)
                    .show()
            }
        } else {
            commitEntry()
        }
    }
}

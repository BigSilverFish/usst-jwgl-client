package cn.edu.usst.jwgl.ui.settings

import cn.edu.usst.jwgl.util.RollcallAlertMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSettingsListBuilderTest {

    private fun baseState(
        isArchiveExpanded: Boolean = false,
        isGuestMode: Boolean = false,
        isTabletLandscape: Boolean = false,
        isBottomBarMode: Boolean = false,
        isCourseReminderEnabled: Boolean = true,
        isExamReminderEnabled: Boolean = true,
        isDdl24hEnabled: Boolean = true,
        isDdlUrgentEnabled: Boolean = true,
        isRollcallMonitorEnabled: Boolean = false,
        isChaoXingMonitorEnabled: Boolean = false,
        isChaoXingLoggedIn: Boolean = false,
        isChaoXingCircuitOpen: Boolean = false,
        missingDiagnosticCount: Int = 0
    ): ProfileSettingsState {
        return ProfileSettingsState(
            studentName = "张三",
            studentId = "2235060101",
            roleBadge = "本科生 · 在读",
            college = "光电信息与计算机工程学院",
            major = "计算机科学与技术",
            className = "计算机2201",
            gradeDisplay = "2022级 (4年制)",
            gender = "男",
            englishLevel = "英语提高班",
            isArchiveExpanded = isArchiveExpanded,
            isGuestMode = isGuestMode,
            isTabletLandscape = isTabletLandscape,
            isBottomBarMode = isBottomBarMode,
            darkModeLabel = "跟随系统",
            phoneNavModeLabel = if (isBottomBarMode) "底栏模式" else "侧栏模式",
            isDoubleTapDrawerEnabled = true,
            isDrawerProfileHeaderEnabled = true,
            timetableFontSizeLabel = "标准",
            isDayPartDividersEnabled = true,
            isCourseReminderEnabled = isCourseReminderEnabled,
            courseAdvanceLabel = "15 分钟",
            isExamReminderEnabled = isExamReminderEnabled,
            examAdvanceLabel = "30 分钟",
            isDdl24hEnabled = isDdl24hEnabled,
            isDdlUrgentEnabled = isDdlUrgentEnabled,
            ddlUrgentHours = 2,
            isRollcallMonitorEnabled = isRollcallMonitorEnabled,
            isChaoXingMonitorEnabled = isChaoXingMonitorEnabled,
            isChaoXingLoggedIn = isChaoXingLoggedIn,
            isChaoXingCircuitOpen = isChaoXingCircuitOpen,
            rollcallAlertMode = RollcallAlertMode.POPUP,
            hasOverlayPermission = true,
            isPowerfulReminderEnabled = true,
            missingDiagnosticCount = missingDiagnosticCount,
            appVersionLabel = "v1.3.1",
            semesterSummary = "2026-2027-1 · 第 1 周 2026-09-07"
        )
    }

    private fun List<SettingsRowModel>.ids(): Set<SettingsItemId> = mapNotNull {
        when (it) {
            is SettingsRowModel.ProfileCardRow -> it.id
            is SettingsRowModel.ActionRow -> it.id
            is SettingsRowModel.SwitchRow -> it.id
            is SettingsRowModel.DangerButtonRow -> it.id
            is SettingsRowModel.SectionHeaderRow -> null
        }
    }.toSet()

    @Test
    fun `phone drawer mode shows drawer-specific options and profile card`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(isTabletLandscape = false, isBottomBarMode = false, isGuestMode = false)
        )
        val ids = rows.ids()
        assertTrue(SettingsItemId.PROFILE_CARD in ids)
        assertTrue(SettingsItemId.PHONE_NAV_MODE in ids)
        assertFalse(SettingsItemId.FOLD_GRADES_INTO_MORE in ids)
        assertTrue(SettingsItemId.DOUBLE_TAP_DRAWER in ids)
        assertTrue(SettingsItemId.DRAWER_PROFILE_HEADER in ids)
        assertTrue(SettingsItemId.TIMETABLE_FONT_SIZE in ids)
        assertTrue(SettingsItemId.FONT_SCALE_POLICY in ids)
        assertTrue(SettingsItemId.DEFAULT_START_TAB in ids)
        assertTrue(SettingsItemId.LOGOUT in ids)
    }

    @Test
    fun `default start tab row visibility and label`() {
        val phoneRows = ProfileSettingsListBuilder.build(
            baseState(isGuestMode = false, isTabletLandscape = false)
                .copy(defaultStartTabLabel = "成绩查询")
        )
        val row = phoneRows.filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.DEFAULT_START_TAB }
        assertEquals("开屏默认页面", row.title)
        assertEquals("成绩查询", row.valueText)

        val tabletIds = ProfileSettingsListBuilder.build(
            baseState(isGuestMode = false, isTabletLandscape = true)
        ).ids()
        assertTrue(SettingsItemId.DEFAULT_START_TAB in tabletIds)

        val guestIds = ProfileSettingsListBuilder.build(
            baseState(isGuestMode = true, isTabletLandscape = false)
        ).ids()
        assertFalse(SettingsItemId.DEFAULT_START_TAB in guestIds)
    }

    @Test
    fun `font scale policy row exposes selected mode label`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState().copy(fontScaleModeLabel = "标准固定")
        )
        val policyRow = rows.filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.FONT_SCALE_POLICY }
        assertEquals("标准固定", policyRow.valueText)
        assertEquals("界面字体缩放", policyRow.title)
    }

    @Test
    fun `phone bottom bar mode hides drawer-only toggles and exposes fold grades switch`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(isTabletLandscape = false, isBottomBarMode = true, isGuestMode = false)
        )
        val ids = rows.ids()
        assertTrue(SettingsItemId.PHONE_NAV_MODE in ids)
        assertTrue(SettingsItemId.FOLD_GRADES_INTO_MORE in ids)
        assertFalse(SettingsItemId.DOUBLE_TAP_DRAWER in ids)
        assertFalse(SettingsItemId.DRAWER_PROFILE_HEADER in ids)
        assertTrue(SettingsItemId.TIMETABLE_FONT_SIZE in ids)

        val navRowDefault = rows.filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.PHONE_NAV_MODE }
        assertEquals("底部五栏导航", navRowDefault.subtitle)

        val foldRowDefault = rows.filterIsInstance<SettingsRowModel.SwitchRow>()
            .single { it.id == SettingsItemId.FOLD_GRADES_INTO_MORE }
        assertFalse(foldRowDefault.isChecked)

        val foldedRows = ProfileSettingsListBuilder.build(
            baseState(isTabletLandscape = false, isBottomBarMode = true, isGuestMode = false)
                .copy(isGradesFoldedIntoMoreEnabled = true)
        )
        val navRowFolded = foldedRows.filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.PHONE_NAV_MODE }
        assertEquals("底部四栏导航", navRowFolded.subtitle)
    }

    @Test
    fun `tablet landscape omits phone profile card, nav mode, and bottom logout`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(isTabletLandscape = true, isBottomBarMode = false, isGuestMode = false)
        )
        val ids = rows.ids()
        assertFalse(SettingsItemId.PROFILE_CARD in ids)
        assertFalse(SettingsItemId.PHONE_NAV_MODE in ids)
        assertFalse(SettingsItemId.FOLD_GRADES_INTO_MORE in ids)
        assertFalse(SettingsItemId.DOUBLE_TAP_DRAWER in ids)
        assertTrue(SettingsItemId.DRAWER_PROFILE_HEADER in ids)
        assertFalse(SettingsItemId.LOGOUT in ids)
    }

    @Test
    fun `guest mode hides navigation controls`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(isGuestMode = true, isTabletLandscape = false)
        )
        val ids = rows.ids()
        assertFalse(SettingsItemId.PHONE_NAV_MODE in ids)
        assertFalse(SettingsItemId.FOLD_GRADES_INTO_MORE in ids)
        assertFalse(SettingsItemId.DOUBLE_TAP_DRAWER in ids)
        assertFalse(SettingsItemId.DRAWER_PROFILE_HEADER in ids)

        val profileCard = rows.filterIsInstance<SettingsRowModel.ProfileCardRow>().single()
        assertEquals("张", profileCard.avatarInitial)
        assertEquals("英语提高班", profileCard.englishLevel)
    }

    @Test
    fun `rollcall monitor off folds subitems`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(isRollcallMonitorEnabled = false)
        )
        val ids = rows.ids()
        assertTrue(SettingsItemId.ROLLCALL_MONITOR in ids)
        assertFalse(SettingsItemId.ROLLCALL_CHAOXING in ids)
        assertFalse(SettingsItemId.ROLLCALL_ALERT_MODE in ids)
    }

    @Test
    fun `rollcall monitor on expands chaoxing and alert mode`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(
                isRollcallMonitorEnabled = true,
                isChaoXingMonitorEnabled = true,
                isChaoXingLoggedIn = false
            )
        )
        val ids = rows.ids()
        assertTrue(SettingsItemId.ROLLCALL_CHAOXING in ids)
        assertTrue(SettingsItemId.ROLLCALL_ALERT_MODE in ids)

        val cxRow = rows.filterIsInstance<SettingsRowModel.SwitchRow>()
            .first { it.id == SettingsItemId.ROLLCALL_CHAOXING }
        assertEquals("未登录", cxRow.statusBadgeText)
        assertEquals(StatusTone.WARNING, cxRow.statusBadgeTone)
    }

    @Test
    fun `chaoxing circuit open shows danger badge`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(
                isRollcallMonitorEnabled = true,
                isChaoXingMonitorEnabled = true,
                isChaoXingCircuitOpen = true
            )
        )
        val cxRow = rows.filterIsInstance<SettingsRowModel.SwitchRow>()
            .first { it.id == SettingsItemId.ROLLCALL_CHAOXING }
        assertEquals("风控冷却中", cxRow.statusBadgeText)
        assertEquals(StatusTone.DANGER, cxRow.statusBadgeTone)
    }

    @Test
    fun `parameter chips appear only when corresponding switch is enabled`() {
        val enabledRows = ProfileSettingsListBuilder.build(
            baseState(
                isCourseReminderEnabled = true,
                isExamReminderEnabled = true,
                isDdlUrgentEnabled = true,
                isRollcallMonitorEnabled = true
            )
        ).filterIsInstance<SettingsRowModel.SwitchRow>().associateBy { it.id }

        assertEquals("提前 15 分钟", enabledRows[SettingsItemId.COURSE_REMINDER]?.paramChipText)
        assertEquals("提前 30 分钟", enabledRows[SettingsItemId.EXAM_REMINDER]?.paramChipText)
        assertEquals("提前 2 小时", enabledRows[SettingsItemId.DDL_URGENT]?.paramChipText)

        val disabledRows = ProfileSettingsListBuilder.build(
            baseState(
                isCourseReminderEnabled = false,
                isExamReminderEnabled = false,
                isDdlUrgentEnabled = false,
                isRollcallMonitorEnabled = true
            )
        ).filterIsInstance<SettingsRowModel.SwitchRow>().associateBy { it.id }

        assertNull(disabledRows[SettingsItemId.COURSE_REMINDER]?.paramChipText)
        assertNull(disabledRows[SettingsItemId.EXAM_REMINDER]?.paramChipText)
        assertNull(disabledRows[SettingsItemId.DDL_URGENT]?.paramChipText)
    }

    @Test
    fun `diagnostic health badge reflects missing permission count`() {
        val okRow = ProfileSettingsListBuilder.build(baseState(missingDiagnosticCount = 0))
            .filterIsInstance<SettingsRowModel.ActionRow>()
            .first { it.id == SettingsItemId.NOTIFICATION_DIAGNOSTIC }
        assertEquals("状态正常", okRow.badgeText)
        assertEquals(StatusTone.SUCCESS, okRow.badgeTone)

        val warnRow = ProfileSettingsListBuilder.build(baseState(missingDiagnosticCount = 2))
            .filterIsInstance<SettingsRowModel.ActionRow>()
            .first { it.id == SettingsItemId.NOTIFICATION_DIAGNOSTIC }
        assertEquals("2 项待优化", warnRow.badgeText)
        assertEquals(StatusTone.WARNING, warnRow.badgeTone)
    }

    @Test
    fun `every section has contiguous valid group positions`() {
        val rows = ProfileSettingsListBuilder.build(
            baseState(isRollcallMonitorEnabled = false)
        )
        // Collect slices between SectionHeaderRow and non-item rows
        val groups = mutableListOf<List<GroupPosition>>()
        var current = mutableListOf<GroupPosition>()
        for (row in rows) {
            when (row) {
                is SettingsRowModel.SectionHeaderRow -> {
                    if (current.isNotEmpty()) {
                        groups += current
                        current = mutableListOf()
                    }
                }
                is SettingsRowModel.ActionRow -> current += row.position
                is SettingsRowModel.SwitchRow -> current += row.position
                else -> {
                    if (current.isNotEmpty()) {
                        groups += current
                        current = mutableListOf()
                    }
                }
            }
        }
        if (current.isNotEmpty()) groups += current

        assertEquals(6, groups.size)
        for (g in groups) {
            if (g.size == 1) {
                assertEquals(listOf(GroupPosition.SINGLE), g)
            } else {
                assertEquals(GroupPosition.TOP, g.first())
                assertEquals(GroupPosition.BOTTOM, g.last())
                for (i in 1 until g.lastIndex) {
                    assertEquals(GroupPosition.MIDDLE, g[i])
                }
            }
        }
    }

    @Test
    fun `formatFontSizeLabel maps heights accurately`() {
        assertEquals("紧凑", ProfileSettingsListBuilder.formatFontSizeLabel(48))
        assertEquals("标准", ProfileSettingsListBuilder.formatFontSizeLabel(56))
        assertEquals("宽松", ProfileSettingsListBuilder.formatFontSizeLabel(64))
        assertEquals("大号", ProfileSettingsListBuilder.formatFontSizeLabel(72))
        assertEquals("标准", ProfileSettingsListBuilder.formatFontSizeLabel(null))
        assertEquals("标准", ProfileSettingsListBuilder.formatFontSizeLabel(99))
    }

    @Test
    fun `rollcall diagnostic log row reflects log count`() {
        val emptyRow = ProfileSettingsListBuilder.build(baseState())
            .filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.ROLLCALL_DIAGNOSTIC_LOG }
        assertEquals("暂无", emptyRow.valueText)

        val populatedRow = ProfileSettingsListBuilder.build(
            baseState().copy(rollcallDiagnosticLogCount = 7)
        )
            .filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.ROLLCALL_DIAGNOSTIC_LOG }
        assertEquals("7 条", populatedRow.valueText)
    }

    @Test
    fun `ai assistant row reflects configured state`() {
        val unconfigured = ProfileSettingsListBuilder.build(baseState())
            .filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.AI_LLM_CONFIG }
        assertNull(unconfigured.valueText)
        assertEquals("去配置", unconfigured.badgeText)
        assertEquals(StatusTone.WARNING, unconfigured.badgeTone)
        assertTrue(unconfigured.subtitle!!.contains("ai.usst.edu.cn"))

        val configured = ProfileSettingsListBuilder.build(
            baseState().copy(isAiConfigured = true, aiModelLabel = "DeepSeek-V4-Flash")
        )
            .filterIsInstance<SettingsRowModel.ActionRow>()
            .single { it.id == SettingsItemId.AI_LLM_CONFIG }
        assertNull(configured.valueText)
        assertEquals("已就绪", configured.badgeText)
        assertEquals(StatusTone.SUCCESS, configured.badgeTone)
        assertTrue(configured.subtitle!!.contains("DeepSeek-V4-Flash"))
    }
}

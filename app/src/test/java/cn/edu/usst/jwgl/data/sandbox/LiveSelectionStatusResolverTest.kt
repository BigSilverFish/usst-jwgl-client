package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionChannelState
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSelectionStatusResolverTest {

    private fun makeCourse(
        courseId: String = "12003610",
        courseUniqueId: String = "KCH_ALG",
        courseName: String = "算法设计与分析"
    ) = SelectionCourse(
        courseId = courseId,
        courseUniqueId = courseUniqueId,
        courseName = courseName,
        credit = 3.0,
        hours = "48",
        categoryCode = "01",
        courseTypeName = "学科基础课程",
        selectedCount = 20
    )

    private fun makeSelected(
        courseId: String = "12003610",
        courseUniqueId: String = "KCH_ALG",
        courseName: String = "算法设计与分析",
        jxbId: String = "JXB_OLD",
        className: String = "(2026-2027-2)-12003610-01"
    ) = SelectedCourseItem(
        courseId = courseId,
        courseUniqueId = courseUniqueId,
        courseName = courseName,
        jxbId = jxbId,
        doJxbId = "DO_OLD",
        className = className,
        teacherInfo = "1001/张老师/教授",
        scheduleTime = "周一第1-2节{1-16周}",
        location = "一教101",
        credit = 3.0,
        xkxnm = "2026",
        xkxqm = "12"
    )

    private fun makeClass(
        jxbId: String,
        className: String
    ) = TeachingClass(
        jxbId = jxbId,
        doJxbId = "DO_$jxbId",
        className = className,
        jxbbh = className.substringAfterLast('-'),
        teacherInfo = "1002/李老师/副教授",
        scheduleTime = "周三第3-4节{1-16周}",
        location = "一教202",
        campus = "军工路校区",
        capacity = 60,
        selectedCount = 40,
        remainingCapacity = 20,
        credit = 3.0,
        collegeName = "光电学院",
        teachingMode = "中文教学"
    )

    private fun makeEntry(
        kcmc: String = "算法设计与分析",
        kcdm: String = "12003610",
        bjdm: String = "(2026-2027-2)-12003610-02",
        jxbId: String = "JXB_NEW",
        kchId: String = "KCH_ALG",
        actionType: EntryActionType = EntryActionType.ADD,
        status: EntryStatus = EntryStatus.PENDING
    ) = SandboxEntry(
        kcmc = kcmc,
        kcdm = kcdm,
        bjdm = bjdm,
        jxbId = jxbId,
        kchId = kchId,
        actionType = actionType,
        status = status
    )

    @Test
    fun `course with no selection and no sandbox entry returns NONE`() {
        val status = LiveSelectionStatusResolver.resolveCourseStatus(
            course = makeCourse(),
            selectedCourses = emptyList(),
            sandboxEntries = emptyList()
        )
        assertEquals(LiveCourseVisualStatus.NONE, status)
    }

    @Test
    fun `course in selectedCourses only returns SELECTED`() {
        val status = LiveSelectionStatusResolver.resolveCourseStatus(
            course = makeCourse(),
            selectedCourses = listOf(makeSelected()),
            sandboxEntries = emptyList()
        )
        assertEquals(LiveCourseVisualStatus.SELECTED, status)
    }

    @Test
    fun `course with active ADD entry matched by kcdm or bjdm without jxbId returns PRESELECTED`() {
        val byCode = makeEntry(jxbId = "", bjdm = "(2026-2027-2)-12003610-02", actionType = EntryActionType.ADD)
        assertEquals(
            LiveCourseVisualStatus.PRESELECTED,
            LiveSelectionStatusResolver.resolveCourseStatus(
                course = makeCourse(),
                selectedCourses = emptyList(),
                sandboxEntries = listOf(byCode)
            )
        )

        val byNameOnly = makeEntry(
            kcdm = "",
            kchId = "",
            jxbId = "",
            bjdm = "(2026-2027-2)-12003610-02",
            kcmc = "算法设计与分析",
            actionType = EntryActionType.ADD
        )
        assertEquals(
            LiveCourseVisualStatus.PRESELECTED,
            LiveSelectionStatusResolver.resolveCourseStatus(
                course = makeCourse(),
                selectedCourses = emptyList(),
                sandboxEntries = listOf(byNameOnly)
            )
        )
    }

    @Test
    fun `course with both selected class and pending SWITCH entry returns PRESWITCH`() {
        val status = LiveSelectionStatusResolver.resolveCourseStatus(
            course = makeCourse(),
            selectedCourses = listOf(makeSelected(jxbId = "JXB_OLD", className = "(2026-2027-2)-12003610-01")),
            sandboxEntries = listOf(
                makeEntry(jxbId = "JXB_NEW", bjdm = "(2026-2027-2)-12003610-02", actionType = EntryActionType.SWITCH)
            )
        )
        assertEquals(LiveCourseVisualStatus.PRESWITCH, status)
    }

    @Test
    fun `course whose SWITCH is already realized or SUCCESS reverts to SELECTED`() {
        val realized = LiveSelectionStatusResolver.resolveCourseStatus(
            course = makeCourse(),
            selectedCourses = listOf(makeSelected(jxbId = "JXB_NEW", className = "(2026-2027-2)-12003610-02")),
            sandboxEntries = listOf(
                makeEntry(jxbId = "JXB_NEW", bjdm = "(2026-2027-2)-12003610-02", actionType = EntryActionType.SWITCH)
            )
        )
        assertEquals(LiveCourseVisualStatus.SELECTED, realized)

        val markedSuccess = LiveSelectionStatusResolver.resolveCourseStatus(
            course = makeCourse(),
            selectedCourses = listOf(makeSelected(jxbId = "JXB_OLD", className = "(2026-2027-2)-12003610-01")),
            sandboxEntries = listOf(
                makeEntry(
                    jxbId = "JXB_NEW",
                    bjdm = "(2026-2027-2)-12003610-02",
                    actionType = EntryActionType.SWITCH,
                    status = EntryStatus.SUCCESS
                )
            )
        )
        assertEquals(LiveCourseVisualStatus.SELECTED, markedSuccess)
    }

    @Test
    fun `course whose ADD entry is later selected upgrades to SELECTED`() {
        val status = LiveSelectionStatusResolver.resolveCourseStatus(
            course = makeCourse(),
            selectedCourses = listOf(makeSelected(jxbId = "JXB_NEW", className = "(2026-2027-2)-12003610-02")),
            sandboxEntries = listOf(
                makeEntry(jxbId = "JXB_NEW", bjdm = "(2026-2027-2)-12003610-02", actionType = EntryActionType.ADD)
            )
        )
        assertEquals(LiveCourseVisualStatus.SELECTED, status)
    }

    @Test
    fun `dropped replacedOut and presetKeep entries do not trigger PRESELECTED or PRESWITCH`() {
        val entries = listOf(
            makeEntry(actionType = EntryActionType.ADD, status = EntryStatus.DROPPED),
            makeEntry(actionType = EntryActionType.SWITCH, status = EntryStatus.REPLACED_OUT),
            makeEntry(actionType = EntryActionType.PRESET_KEEP, status = EntryStatus.PENDING)
        )
        assertEquals(
            LiveCourseVisualStatus.NONE,
            LiveSelectionStatusResolver.resolveCourseStatus(
                course = makeCourse(),
                selectedCourses = emptyList(),
                sandboxEntries = entries
            )
        )
    }

    @Test
    fun `resolveClassStatus distinguishes SELECTED PRESWITCH PRESELECTED and NONE`() {
        val course = makeCourse()
        val oldSelected = makeSelected(jxbId = "JXB_OLD", className = "(2026-2027-2)-12003610-01")
        val tcOld = makeClass(jxbId = "JXB_OLD", className = "(2026-2027-2)-12003610-01")
        val tcSwitchTarget = makeClass(jxbId = "JXB_SW", className = "(2026-2027-2)-12003610-02")
        val tcAddTarget = makeClass(jxbId = "JXB_ADD", className = "(2026-2027-2)-12003610-03")
        val tcSibling = makeClass(jxbId = "JXB_OTHER", className = "(2026-2027-2)-12003610-04")

        val entries = listOf(
            makeEntry(jxbId = "JXB_SW", bjdm = "(2026-2027-2)-12003610-02", actionType = EntryActionType.SWITCH),
            makeEntry(jxbId = "", bjdm = "(2026-2027-2)-12003610-03", actionType = EntryActionType.ADD)
        )

        assertEquals(
            LiveClassVisualStatus.SELECTED,
            LiveSelectionStatusResolver.resolveClassStatus(tcOld, course, listOf(oldSelected), entries)
        )
        assertEquals(
            LiveClassVisualStatus.PRESWITCH,
            LiveSelectionStatusResolver.resolveClassStatus(tcSwitchTarget, course, listOf(oldSelected), entries)
        )
        assertEquals(
            LiveClassVisualStatus.PRESELECTED,
            LiveSelectionStatusResolver.resolveClassStatus(tcAddTarget, course, listOf(oldSelected), entries)
        )
        assertEquals(
            LiveClassVisualStatus.NONE,
            LiveSelectionStatusResolver.resolveClassStatus(tcSibling, course, listOf(oldSelected), entries)
        )
    }

    @Test
    fun `matches real-world distributed computing entry from school schedule when server omits jxbmc`() {
        val course = SelectionCourse(
            courseId = "12004544",
            courseUniqueId = "12004544",
            courseName = "分布式计算",
            credit = 2.0,
            hours = "32",
            categoryCode = "01",
            courseTypeName = "专业课程",
            selectedCount = 0
        )
        val entryFromSchool = SandboxEntry(
            kcmc = "分布式计算",
            kcdm = "12004544",
            bjdm = "(2026-2027-2)-12004544-01",
            lsmc = "李锐",
            location = "一教246",
            slots = listOf(SandboxSlot(zj = 4, jc = 6, jccd = 2, jsdd = "一教246", qsz = 1, jsz = 16)),
            jxbId = "",
            kchId = "12004544",
            actionType = EntryActionType.ADD
        )
        val serverTcNoName = TeachingClass(
            jxbId = "5E41C2567266BBD1E0630100007F5B95",
            doJxbId = "5E41C2567266BBD1E0630100007F5B95",
            className = "",
            jxbbh = "",
            teacherInfo = "03672/李锐/讲师",
            scheduleTime = "星期四第6-7节{1-16周}",
            location = "一教246",
            campus = "军工路校区",
            capacity = 70,
            selectedCount = 0,
            remainingCapacity = 70,
            credit = 2.0,
            collegeName = "光电信息与计算机工程学院",
            teachingMode = "--"
        )
        val otherTcNoName = serverTcNoName.copy(
            jxbId = "OTHER_JXB_ID",
            doJxbId = "OTHER_JXB_ID",
            teacherInfo = "09999/王老师/副教授",
            scheduleTime = "星期二第3-4节{1-16周}",
            location = "一教102"
        )

        assertTrue(LiveSelectionStatusResolver.matchesTeachingClass(entryFromSchool, serverTcNoName, course))
        assertFalse(LiveSelectionStatusResolver.matchesTeachingClass(entryFromSchool, otherTcNoName, course))
        assertEquals(
            LiveClassVisualStatus.PRESELECTED,
            LiveSelectionStatusResolver.resolveClassStatus(serverTcNoName, course, emptyList(), listOf(entryFromSchool))
        )
        assertEquals(
            LiveClassVisualStatus.NONE,
            LiveSelectionStatusResolver.resolveClassStatus(otherTcNoName, course, emptyList(), listOf(entryFromSchool))
        )
    }

    @Test
    fun `match score compensates missing server jxbmc and prioritizes bound jxbId`() {
        val tab = SelectionCategoryTab("01", "学科基础专业课程", "XKKZ_01", "1", "2024", "1208")
        val course = SelectionCourse("12004544", "12004544", "分布式计算", 2.0, "32", "01", "专业课程", 0)
        val entryUnbound = SandboxEntry(
            kcmc = "分布式计算",
            kcdm = "12004544",
            bjdm = "(2026-2027-2)-12004544-01",
            lsmc = "李锐",
            location = "一教246",
            slots = listOf(SandboxSlot(zj = 4, jc = 6, jccd = 2, jsdd = "一教246", qsz = 1, jsz = 16)),
            jxbId = ""
        )
        val serverTcNoName = TeachingClass(
            jxbId = "5E41C2567266BBD1E0630100007F5B95",
            doJxbId = "5E41C2567266BBD1E0630100007F5B95",
            className = "",
            jxbbh = "",
            teacherInfo = "03672/李锐/讲师",
            scheduleTime = "星期四第6-7节{1-16周}",
            location = "一教246",
            campus = "军工路校区",
            capacity = 70,
            selectedCount = 0,
            remainingCapacity = 70,
            credit = 2.0,
            collegeName = "光电信息与计算机工程学院",
            teachingMode = "--"
        )
        val scoreUnbound = SandboxRuleEngine.calculateTeachingClassMatchScore(entryUnbound, serverTcNoName)
        assertTrue("Expected score >= 80 but was $scoreUnbound", scoreUnbound >= 80)

        val entryBound = entryUnbound.copy(jxbId = "5E41C2567266BBD1E0630100007F5B95")
        val scoreBound = SandboxRuleEngine.calculateTeachingClassMatchScore(entryBound, serverTcNoName)
        assertEquals(100, scoreBound)

        val wrongTeacherOnly = serverTcNoName.copy(
            jxbId = "WRONG_1",
            scheduleTime = "星期一第1-2节{1-16周}",
            location = "三教303"
        )
        assertTrue(SandboxRuleEngine.calculateTeachingClassMatchScore(entryUnbound, wrongTeacherOnly) < 75)
    }

    @Test
    fun `CourseSelectionService jxbName cache stores and retrieves trimmed mappings`() {
        CourseSelectionService.cacheJxbName("  5E41C2567266BBD1E0630100007F5B95  ", "  (2026-2027-2)-12004544-01  ")
        assertEquals(
            "(2026-2027-2)-12004544-01",
            CourseSelectionService.getCachedJxbName("5E41C2567266BBD1E0630100007F5B95")
        )
        assertEquals("", CourseSelectionService.getCachedJxbName("NON_EXISTENT_ID"))
    }

    @Test
    fun `parseCategoryTabsFromHtml parses empty args 4-arg calls and missing first onclick`() {
        val indexParams = mapOf(
            "njdm_id" to "2024",
            "zyh_id" to "1208",
            "firstKklxdm" to "01",
            "firstKklxmc" to "学科基础专业课程",
            "firstXkkzId" to "62571B7F517AE326E0630100007F894E",
            "firstNjdmId" to "2024",
            "firstZyhId" to "1208",
            "firstXkkzXh" to ""
        )

        val htmlEmptyArgs = """
            <ul class="nav nav-tabs">
                <li class="active">
                    <a href="javascript:void(0);" onclick="queryCourse(this,'01','62571B7F517AE326E0630100007F894E','2024','1208','')">学科基础专业课程</a>
                </li>
                <li>
                    <a href="javascript:void(0);" onclick="queryCourse(this,'10','778899AABBCC','','','')">通识课程</a>
                </li>
            </ul>
        """.trimIndent()
        val tabs1 = CourseSelectionService.parseCategoryTabsFromHtml(htmlEmptyArgs, indexParams)
        assertEquals(listOf("01", "10"), tabs1.map { it.id })
        assertEquals("学科基础专业课程", tabs1[0].name)
        assertEquals("通识课程", tabs1[1].name)
        assertEquals("2024", tabs1[1].grade)
        assertEquals("1208", tabs1[1].major)

        val htmlFourArgs = """
            <a onclick="queryCourse(this,'01','62571B7F517AE326E0630100007F894E','2024','1208')">学科基础专业课程</a>
            <a onclick="queryCourse(this,'10','XKKZ_GEN','2024','1208')">通识课程</a>
        """.trimIndent()
        val tabs2 = CourseSelectionService.parseCategoryTabsFromHtml(htmlFourArgs, indexParams)
        assertEquals(listOf("01", "10"), tabs2.map { it.id })

        val htmlNoFirstOnclick = """
            <ul class="nav nav-tabs">
                <li class="active"><a>学科基础专业课程</a></li>
                <li><a onclick="queryCourse(this,'10','XKKZ_GEN','','','')">通识课程</a></li>
            </ul>
        """.trimIndent()
        val tabs3 = CourseSelectionService.parseCategoryTabsFromHtml(htmlNoFirstOnclick, indexParams)
        assertEquals(listOf("01", "10"), tabs3.map { it.id })
        assertEquals("62571B7F517AE326E0630100007F894E", tabs3[0].xkkzId)
    }

    @Test
    fun `computeSelectionSummary aggregates credits and counts without double counting switches`() {
        val selected = listOf(
            makeSelected(courseId = "12003540", courseUniqueId = "KCH_1", courseName = "软件协同设计A", jxbId = "J1", className = "C1"),
            makeSelected(courseId = "12003610", courseUniqueId = "KCH_2", courseName = "算法设计与分析", jxbId = "J2", className = "C2")
        )
        val entries = listOf(
            makeEntry(kcmc = "软件协同设计A", kcdm = "12003540", jxbId = "J1", kchId = "KCH_1", actionType = EntryActionType.PRESET_KEEP).copy(xf = 3.0),
            makeEntry(kcmc = "算法设计与分析", kcdm = "12003610", jxbId = "J2", kchId = "KCH_2", actionType = EntryActionType.PRESET_KEEP, status = EntryStatus.REPLACED_OUT).copy(xf = 3.0),
            makeEntry(kcmc = "算法设计与分析", kcdm = "12003610", jxbId = "J2_NEW", kchId = "KCH_2", actionType = EntryActionType.SWITCH).copy(xf = 3.0),
            makeEntry(kcmc = "分布式计算", kcdm = "12004544", jxbId = "J3", kchId = "KCH_3", actionType = EntryActionType.ADD).copy(xf = 2.0),
            makeEntry(kcmc = "信息安全原理及应用", kcdm = "12004564", jxbId = "J4", kchId = "KCH_4", actionType = EntryActionType.ADD).copy(xf = 3.0),
            // 已经实选的课程若沙盘还残留 ADD，不应重复计入预选
            makeEntry(kcmc = "软件协同设计A", kcdm = "12003540", jxbId = "J1", kchId = "KCH_1", actionType = EntryActionType.ADD).copy(xf = 3.0)
        )

        val summary = LiveSelectionStatusResolver.computeSelectionSummary(
            selectedCourses = selected,
            planEntries = entries,
            maxCredits = 36.0
        )
        assertEquals(2, summary.selectedCount)
        assertEquals(6.0, summary.selectedCredits, 0.001)
        assertEquals(2, summary.preselectCount)
        assertEquals(5.0, summary.preselectCredits, 0.001)
        assertEquals(1, summary.preswitchCount)
        assertEquals(11.0, summary.projectedTotalCredits, 0.001)
        assertFalse(summary.isOverCreditLimit)

        val overLimit = LiveSelectionStatusResolver.computeSelectionSummary(
            selectedCourses = selected,
            planEntries = entries,
            maxCredits = 10.0
        )
        assertTrue(overLimit.isOverCreditLimit)

        // 无实时已选时回退使用 PRESET_KEEP
        val fallbackSummary = LiveSelectionStatusResolver.computeSelectionSummary(
            selectedCourses = emptyList(),
            planEntries = entries,
            maxCredits = 36.0
        )
        assertEquals(2, fallbackSummary.selectedCount)
        assertEquals(6.0, fallbackSummary.selectedCredits, 0.001)
    }

    @Test
    fun `resolveClassSmartAction maps all channel states and capacity`() {
        val course = makeCourse()
        val otherSel = makeSelected(jxbId = "JXB_OTHER", className = "(2026-2027-2)-12003610-01")
        val tcAvailable = makeClass(jxbId = "JXB_AVAIL", className = "(2026-2027-2)-12003610-02").copy(remainingCapacity = 5)
        val tcFull = makeClass(jxbId = "JXB_FULL", className = "(2026-2027-2)-12003610-03").copy(remainingCapacity = 0)

        // 1. 当前已选班 -> 退选
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.DROP, "退选"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcAvailable, SelectionChannelState.OPEN_SELECTABLE, false,
                exactSelected = otherSel, selectedForCourse = otherSel, classStatus = LiveClassVisualStatus.SELECTED
            )
        )

        // 2. 预览期 -> 预选 / 预换
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESELECT, "预选"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcAvailable, SelectionChannelState.PREVIEW_ONLY, false,
                exactSelected = null, selectedForCourse = null, classStatus = LiveClassVisualStatus.NONE
            )
        )
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESWITCH, "预换"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcAvailable, SelectionChannelState.PREVIEW_ONLY, false,
                exactSelected = null, selectedForCourse = otherSel, classStatus = LiveClassVisualStatus.NONE
            )
        )
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESELECT, "预选"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcFull, SelectionChannelState.PREVIEW_ONLY, false,
                exactSelected = null, selectedForCourse = null, classStatus = LiveClassVisualStatus.NONE
            )
        )

        // 3. 夜间 DROP_ONLY -> 预选
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.SANDBOX_PRESELECT, "预选"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcAvailable, SelectionChannelState.DROP_ONLY, false,
                exactSelected = null, selectedForCourse = null, classStatus = LiveClassVisualStatus.NONE
            )
        )

        // 4. 可选期 + 满员 -> 试选 / 换选
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.LIVE_TRY_SELECT, "试选"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcFull, SelectionChannelState.OPEN_SELECTABLE, false,
                exactSelected = null, selectedForCourse = null, classStatus = LiveClassVisualStatus.NONE
            )
        )

        // 5. 可选期 + 有余量 -> 选课 / 换选
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.LIVE_SELECT, "选课"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcAvailable, SelectionChannelState.OPEN_SELECTABLE, false,
                exactSelected = null, selectedForCourse = null, classStatus = LiveClassVisualStatus.NONE
            )
        )
        assertEquals(
            LiveClassSmartAction(LiveClassSmartActionType.LIVE_SWITCH, "换选"),
            LiveSelectionStatusResolver.resolveClassSmartAction(
                course, tcAvailable, SelectionChannelState.OPEN_SELECTABLE, false,
                exactSelected = null, selectedForCourse = otherSel, classStatus = LiveClassVisualStatus.NONE
            )
        )
    }
}

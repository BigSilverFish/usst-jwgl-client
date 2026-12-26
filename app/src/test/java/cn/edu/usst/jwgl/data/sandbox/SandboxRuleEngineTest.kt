package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.local.CachedFullPlanBundle
import cn.edu.usst.jwgl.data.local.GsonSafeNormalizer
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.AppConfig
import cn.edu.usst.jwgl.data.model.CandidatePlanRelation
import cn.edu.usst.jwgl.data.model.CourseItem
import cn.edu.usst.jwgl.data.model.CourseTimeSlot
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxCourseCategory
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.data.network.JwglTimetableParser
import cn.edu.usst.jwgl.data.remote.SandboxRulesManager
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SandboxRuleEngineTest {

    private fun loadTestRules(): SandboxRulesConfig {
        val file = listOf(File("sandbox_rules.json"), File("../sandbox_rules.json")).first { it.exists() }
        return SandboxRulesManager.parseAndMerge(file.readText(Charsets.UTF_8), null)
    }

    @Test
    fun testParseAcademicCoursesSplitsTakenAndSuggestedTerms() {
        val json = """
            [
                {
                    "KCMC": "习近平新时代中国特色社会主义思想概论",
                    "KCH": "27000110",
                    "XF": "3.0",
                    "XDZT": "3",
                    "JYXDXNM": "2025",
                    "JYXDXQM": "12",
                    "KCXZMC": "通识必修"
                },
                {
                    "KCMC": "高等数学A(1)",
                    "KCH": "11001010",
                    "XF": "5.5",
                    "XDZT": "4",
                    "CJ": "88",
                    "XNMC": "2024-2025",
                    "XQMMC": "1",
                    "JYXDXNMC": "2024-2025",
                    "JYXDXQMC": "1",
                    "KCXZMC": "学科基础"
                }
            ]
        """.trimIndent()

        val list = JwglClient.parseAcademicCourses(json, categoryId = "CAT1", categoryName = "思政类")
        assertEquals(2, list.size)

        assertEquals("2025-2026-2", list[0].suggestedSemester)
        assertEquals("通识必修", list[0].courseNature)
        assertEquals("CAT1", list[0].categoryId)
        assertTrue(list[0].isNotStarted)

        assertEquals("2024-2025 1", list[1].term)
        assertEquals("2024-2025-1", list[1].suggestedSemester)
        assertTrue(list[1].isPassed)
    }

    @Test
    fun testParseStandardTimetableExtractsCampusAndSelectionAnchors() {
        val body = """
            {
                "xsxx": {
                    "XM": "测试同学",
                    "BJMC": "计算机2401班",
                    "XNMC": "2026-2027",
                    "XQMMC": "2",
                    "NJDM_ID": "2024",
                    "ZYH_ID": "1208"
                },
                "kbList": [
                    {
                        "kcmc": "软件协同设计A",
                        "kch": "12003540",
                        "kch_id": "KCH_UID_1",
                        "jxb_id": "JXB_ID_01",
                        "jxbmc": "(2026-2027-2)-12003540-01",
                        "kklxdm": "01",
                        "xm": "张老师",
                        "cdmc": "一教133",
                        "xqh_id": "1",
                        "xqmc": "军工路校区",
                        "xqj": "2",
                        "jcs": "3-5",
                        "zcd": "1-16周",
                        "xf": "3.0",
                        "kcxz": "专业核心"
                    }
                ],
                "sjkList": []
            }
        """.trimIndent()

        val data = JwglTimetableParser.parseStandardTimetableJson(body, xnm = "2026", xqm = "12", currentWeek = 1)
        assertEquals("1", data.campusId)
        assertEquals("军工路校区", data.campusName)
        assertEquals("2024", data.gradeCode)
        assertEquals("1208", data.majorCode)
        assertEquals(1, data.courses.size)
        val c = data.courses[0]
        assertEquals("JXB_ID_01", c.jxbId)
        assertEquals("KCH_UID_1", c.kchId)
        assertEquals("01", c.kklxdm)
        assertEquals("军工路校区", c.campusName)
    }

    @Test
    fun testComputeStudyTermAndCampusCompatibility() {
        assertEquals(6, SandboxRuleEngine.computeStudyTermOrder("2024", "2026-2027-2"))
        assertEquals(2, SandboxRuleEngine.computeStudyTermOrder("2026级", "2026-2027-2"))
        assertEquals(1, SandboxRuleEngine.computeStudyTermOrder("2026", "2026-2027-1"))

        val nextTb = TimetableData("2026", "12", "next", "", "", emptyList(), campusName = "军工路校区")
        val curTb = TimetableData("2026", "3", "cur", "", "", emptyList(), campusName = "军工路1100号")
        assertEquals("军工路校区", SandboxRuleEngine.resolveStudentCampus(nextTb, curTb))

        assertTrue(SandboxRuleEngine.isSameCampusArea("军工路校区", "军工路516号(本部)"))
        assertTrue(SandboxRuleEngine.isSameCampusArea("军工路校区", "")) // 地点待定默认放行
        assertFalse(SandboxRuleEngine.isSameCampusArea("军工路校区", "复兴路校区"))
    }

    @Test
    fun testCategorizePlanOverridesWrongPublicTermAndUsesEnglishTrack() {
        val rules = loadTestRules()
        val freshman = StudentProfile(grade = "2026", studentCategory = "英语提高班", gender = "男")

        val courses = listOf(
            AcademicCourse(
                name = "马克思主义基本原理",
                code = "27000100",
                credits = 3.0,
                status = "notStarted",
                suggestedSemester = "2026-2027-2", // N105515 错标成大一下
                courseNature = "通识必修"
            ),
            AcademicCourse(
                name = "思想道德与法治",
                code = "27000010",
                credits = 3.0,
                status = "notStarted",
                suggestedSemester = "2026-2027-2",
                courseNature = "通识必修"
            ),
            AcademicCourse(
                name = "大学英语(2)",
                code = "15004960",
                credits = 3.0,
                status = "passed", // 提高班已通过(2)
                suggestedSemester = "2026-2027-1"
            ),
            AcademicCourse(
                name = "交互实用英语",
                code = "15004970",
                credits = 3.0,
                status = "notStarted",
                suggestedSemester = "2026-2027-1" // N105515 错标成大一上
            ),
            AcademicCourse(
                name = "数据结构",
                code = "12002010",
                credits = 4.0,
                status = "failed",
                suggestedSemester = "2026-2027-1"
            )
        )

        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                majorName = "测试专业",
                categories = listOf(CreditCategory(id = "G1", name = "艺术修养与审美体验", earned = 0.0, required = 2.0))
            ),
            flatCourses = courses,
            updatedAt = 1L
        )
        val plan = SandboxPlan(name = "主选", semesterCode = "2026-2027-2")

        val categorized = SandboxRuleEngine.categorizePlanCourses(
            bundle = bundle,
            targetSemesterCode = "2026-2027-2",
            studentProfile = freshman,
            rules = rules,
            plan = plan,
            schoolCourses = emptyList()
        )

        // 大一下(studyTerm=2)时：马原应被推迟，思想道德与法治+交互实用英语进入推荐，数据结构进重修，大学英语(2)计入已修过滤
        assertTrue(categorized.plannedForTerm.any { it.course.name == "思想道德与法治" })
        assertTrue(categorized.plannedForTerm.any { it.course.name == "交互实用英语" })
        assertTrue(categorized.deferredOrOther.any { it.course.name == "马克思主义基本原理" })
        assertTrue(categorized.retakeOrMissed.any { it.course.name == "数据结构" })
        assertEquals(1, categorized.filteredOutCount)
        assertEquals(1, categorized.gapModules.size)
    }

    @Test
    fun testPresetSwitchConflictDependencyAndSubmitPreview() {
        val presetCourse = SandboxEntry(
            id = "preset_1",
            kcmc = "软件协同设计A",
            kcdm = "12003540",
            bjdm = "(2026-2027-2)-12003540-01",
            xf = 3.0,
            lsmc = "张老师",
            slots = listOf(SandboxSlot(zj = 2, jc = 3, jccd = 3, jsdd = "一教133", qsz = 1, jsz = 16)),
            jxbId = "JXB_OLD",
            actionType = EntryActionType.PRESET_KEEP,
            status = EntryStatus.PENDING
        )
        val plan = SandboxPlan(
            name = "主选方案",
            semesterCode = "2026-2027-2",
            entries = mutableListOf(presetCourse)
        )

        val altMerged = makeMergedCourse(
            kcdm = "12003540",
            kcmc = "软件协同设计A",
            bjmc = "(2026-2027-2)-12003540-02",
            lsmc = "李老师",
            zj = 4, jc = 8, jccd = 3, jsdd = "一教205"
        )
        val switchEntry = SandboxRuleEngine.applyPresetSwitch(plan, presetCourse, altMerged, "军工路516号(本部)")
        assertEquals(EntryStatus.REPLACED_OUT, presetCourse.status)
        assertEquals(EntryActionType.SWITCH, switchEntry.actionType)
        assertEquals("JXB_OLD", switchEntry.replaceTargetJxbId)

        // 在原时段(周二3-5节)新增一门课，仅触发 isConditionalRelease 而不算阻塞冲突
        val addInReleasedSlot = SandboxEntry(
            id = "add_1",
            kcmc = "电影鉴赏",
            kcdm = "32001100",
            bjdm = "(2026-2027-2)-32001100-01",
            xf = 2.0,
            lsmc = "王老师",
            slots = listOf(SandboxSlot(zj = 2, jc = 3, jccd = 2, jsdd = "综合楼A101", qsz = 1, jsz = 16)),
            actionType = EntryActionType.ADD
        )
        val conflicts = SandboxRuleEngine.findSandboxConflicts(addInReleasedSlot.slots, setOf("add_1"), plan.entries)
        assertEquals(1, conflicts.size)
        assertTrue(conflicts[0].isConditionalRelease)

        plan.entries.add(addInReleasedSlot)
        val preview = SandboxRuleEngine.buildSubmitPreview(plan)
        assertEquals(1, preview.safeAddTasks.size)
        assertEquals(1, preview.riskSwitchTasks.size)
        assertEquals(0, preview.presetKeepCount)
        assertTrue(preview.conditionalDependencyNotes.any { it.contains("电影鉴赏") && it.contains("软件协同设计A") })

        // 撤销换班应恢复原预置班为 PENDING 并移除 SWITCH 条目
        SandboxRuleEngine.revertPresetSwitch(plan, switchEntry)
        assertEquals(EntryStatus.PENDING, presetCourse.status)
        assertFalse(plan.entries.any { it.actionType == EntryActionType.SWITCH })
    }

    @Test
    fun testTeachingClassMatchScoreAndPeFuzzyIntent() {
        val entry = SandboxEntry(
            kcmc = "大学英语(2)",
            kcdm = "15004960",
            bjdm = "(2026-2027-2)-15004960-15",
            lsmc = "黄苏敏",
            location = "一教201",
            slots = listOf(SandboxSlot(zj = 4, jc = 3, jccd = 3, jsdd = "一教201"))
        )
        val exact = TeachingClass(
            jxbId = "J1", doJxbId = "DO_J1",
            className = "(2026-2027-2)-15004960-15",
            jxbbh = "15",
            teacherInfo = "05081/黄苏敏/讲师",
            scheduleTime = "周四3-5节{1-16周}",
            location = "一教201",
            campus = "军工路校区",
            capacity = 60, selectedCount = 40, remainingCapacity = 20,
            credit = 3.0, collegeName = "外语学院", teachingMode = "讲授"
        )
        assertEquals(100, SandboxRuleEngine.calculateTeachingClassMatchScore(entry, exact))

        val peCourse = makeMergedCourse(
            kcdm = "31100020",
            kcmc = "大学体育(4)",
            bjmc = "(2026-2027-2)-31100020-05",
            lsmc = "周教练",
            zj = 3, jc = 6, jccd = 2, jsdd = ""
        )
        assertTrue(SandboxRuleEngine.isAmbiguousPhysicalEdCourse(peCourse, loadTestRules()))
    }

    @Test
    fun testAppConfigSandboxRulesDeserialization() {
        val json = """
            {
              "sandbox_rules": {
                "public_term_overrides": {
                  "override_plan_term": true,
                  "rules": [
                    { "courses": ["马克思主义基本原理"], "min_study_term": 3, "note": "大二起可选" }
                  ]
                },
                "english_tracks": {
                  "override_plan_term": true,
                  "by_category": {
                    "英语提高班": { "1": ["大学英语(2)"] }
                  }
                }
              }
            }
        """.trimIndent()
        val cfg = Gson().fromJson(json, AppConfig::class.java)
        assertNotNull(cfg.sandboxRules)
        assertEquals(3, cfg.sandboxRules!!.publicTermOverrides!!.rules!![0].minStudyTerm)
        assertEquals(listOf("大学英语(2)"), cfg.sandboxRules!!.englishTracks!!.byCategory!!["英语提高班"]!!["1"])
    }

    @Test
    fun testLegacyGsonDeserializationNormalizedForSandbox() {
        val gson = Gson()
        // 模拟旧版缓存中缺失 campusName / jxbId / kchId / kklxdm 等新增字段的 TimetableData JSON
        val legacyTimetableJson = """
            {
              "academicYear": "2026-2027",
              "semester": "2",
              "semesterTitle": "2026-2027学年 第2学期",
              "studentName": "老版本缓存同学",
              "className": "计算机2401",
              "courses": [
                {
                  "id": "c1",
                  "name": "高等数学A(2)",
                  "teacher": "李老师",
                  "classroom": "一教202",
                  "dayOfWeek": 1,
                  "startSection": 1,
                  "step": 2,
                  "rawSections": "1-2",
                  "rawWeeks": "1-16周"
                }
              ]
            }
        """.trimIndent()
        val rawTb = gson.fromJson(legacyTimetableJson, TimetableData::class.java)
        val normalizedTb = GsonSafeNormalizer.normalizeTimetable(rawTb)

        // 归一化后访问所有 String / List 属性均不应因 Gson null 引发 NPE
        assertFalse(normalizedTb.campusName.isNotBlank())
        assertEquals("", normalizedTb.courses[0].jxbId)
        assertTrue(normalizedTb.courses[0].weeks.isEmpty())

        val campus = SandboxRuleEngine.resolveStudentCampus(normalizedTb, normalizedTb)
        assertEquals("军工路516号(本部)", campus)
        val presets = SandboxRuleEngine.groupPresetTimetableEntries(normalizedTb)
        assertEquals(1, presets.size)
        assertEquals("高等数学A(2)", presets[0].kcmc)

        // 模拟旧版缓存缺失 grade / studentCategory 的 StudentProfile
        val rawProfile = gson.fromJson("""{"studentId":"24001","name":"测试"}""", StudentProfile::class.java)
        val normalizedProfile = GsonSafeNormalizer.normalizeProfile(rawProfile)
        assertEquals("", normalizedProfile.grade)
        assertEquals("", normalizedProfile.studentCategory)
        assertEquals("在读", normalizedProfile.status)

        // 模拟部分或缺失 sandbox_rules 时按字段合并继承基线配置
        val baselineRules = loadTestRules()
        val fallbackRules = GsonSafeNormalizer.normalizeSandboxRules(
            gson.fromJson("{}", SandboxRulesConfig::class.java),
            baselineRules
        )
        assertTrue(fallbackRules.publicTermOverrides?.rules?.isNotEmpty() == true)
        assertTrue(fallbackRules.englishTracks?.byCategory?.isNotEmpty() == true)
    }

    @Test
    fun testAuditExcludesExactSelfAndIdentifiesPresetRelations() {
        val sec01 = makeMergedCourse(
            kcdm = "12004511",
            kcmc = "嵌入式系统软件开发技术",
            bjmc = "(2026-2027-2)-12004511-01",
            lsmc = "佟国香",
            zj = 5, jc = 3, jccd = 3, jsdd = "一教400"
        )
        val sec02 = makeMergedCourse(
            kcdm = "12004511",
            kcmc = "嵌入式系统软件开发技术",
            bjmc = "(2026-2027-2)-12004511-02",
            lsmc = "张老师",
            zj = 5, jc = 3, jccd = 3, jsdd = "一教401"
        )
        val rules = loadTestRules()
        val addedEntry = SandboxEntry.fromMergedSchoolCourse(sec01, inferredCampus = "军工路516号(本部)")
        val planWithAdded = SandboxPlan(name = "测试", semesterCode = "2026-2027-2", entries = mutableListOf(addedEntry))

        // 1. 已经在方案中的同一教学班，不得报时间冲突或同代码重复，也不应被“隐藏冲突”过滤掉
        val selfAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = sec01,
            plan = planWithAdded,
            studentProfile = null,
            effectiveCampus = "军工路校区",
            studyTerm = 6,
            rules = rules
        )
        assertEquals(CandidatePlanRelation.EXACT_ACTIVE, selfAudit.relation)
        assertTrue(selfAudit.conflicts.isEmpty())
        assertTrue(selfAudit.warnings.isEmpty())
        assertFalse(SandboxRuleEngine.shouldHideByConflictFilter(sec01, planWithAdded))

        // 2. 同代码另一教学班(-02)应标为 SAME_CODE_OTHER_ACTIVE 并给出同代码提示
        val otherSecAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = sec02,
            plan = planWithAdded,
            studentProfile = null,
            effectiveCampus = "军工路校区",
            studyTerm = 6,
            rules = rules
        )
        assertEquals(CandidatePlanRelation.SAME_CODE_OTHER_ACTIVE, otherSecAudit.relation)
        assertTrue(otherSecAudit.warnings.any { it.code == "DUPLICATE_COURSE" })

        // 3. 官方预置原班应识别为 PRESET_EXACT_KEEP（不自冲突），其他班应识别为 PRESET_OTHER_SECTION
        val presetEntry = SandboxEntry.fromMergedSchoolCourse(
            sec01,
            actionType = EntryActionType.PRESET_KEEP,
            inferredCampus = "军工路516号(本部)"
        )
        val planWithPreset = SandboxPlan(name = "测试", semesterCode = "2026-2027-2", entries = mutableListOf(presetEntry))

        val presetSelfAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = sec01,
            plan = planWithPreset,
            studentProfile = null,
            effectiveCampus = "军工路校区",
            studyTerm = 6,
            rules = rules
        )
        assertEquals(CandidatePlanRelation.PRESET_EXACT_KEEP, presetSelfAudit.relation)
        assertTrue(presetSelfAudit.conflicts.isEmpty())

        val presetAltAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = sec02,
            plan = planWithPreset,
            studentProfile = null,
            effectiveCampus = "军工路校区",
            studyTerm = 6,
            rules = rules
        )
        assertEquals(CandidatePlanRelation.PRESET_OTHER_SECTION, presetAltAudit.relation)
    }

    @Test
    fun testClassifySchoolCourseAndVisibleCategoriesGating() {
        val retakeCourse = makeMergedCourse(
            kcdm = "12101000",
            kcmc = "数字电子技术基础",
            bjmc = "单开重修班(2026-2027-1)-12101000-04",
            lsmc = "李老师",
            zj = 2,
            jc = 6,
            jccd = 2,
            jsdd = "一教201",
            xy = "光电学院"
        )
        val peCourse = makeMergedCourse(
            kcdm = "31100020",
            kcmc = "大学体育(4)",
            bjmc = "(2026-2027-2)-31100020-05",
            lsmc = "周教练",
            zj = 3,
            jc = 6,
            jccd = 2,
            jsdd = "",
            xy = "体育教学部"
        )
        val majorCourse = makeMergedCourse(
            kcdm = "11001010",
            kcmc = "高等数学A(1)",
            bjmc = "(2026-2027-2)-11001010-01",
            lsmc = "王老师",
            zj = 1,
            jc = 1,
            jccd = 2,
            jsdd = "二教101",
            xy = "理学院"
        )
        val generalCourse = makeMergedCourse(
            kcdm = "32005510",
            kcmc = "中外电影艺术赏析",
            bjmc = "(2026-2027-2)-32005510-01",
            lsmc = "陈老师",
            zj = 4,
            jc = 11,
            jccd = 2,
            jsdd = "三教202",
            xy = "版艺学院"
        )
        val externalMajorCourse = makeMergedCourse(
            kcdm = "14009999",
            kcmc = "控制工程物理基础",
            bjmc = "(2026-2027-2)-14009999-01",
            lsmc = "赵老师",
            zj = 5,
            jc = 3,
            jccd = 2,
            jsdd = "五教301",
            xy = "能源与动力工程学院"
        )
        val graduateCourse = makeMergedCourse(
            kcdm = "32000010",
            kcmc = "工程伦理(研)",
            bjmc = "32000010-26271-军工路01班",
            lsmc = "刘老师",
            zj = 5,
            jc = 8,
            jccd = 2,
            jsdd = "卓越楼",
            xy = "研究生院"
        )

        val rules = loadTestRules()

        // 单开重修班不应被误判为研究生课程
        assertTrue(SandboxRuleEngine.isRetakeClass(retakeCourse, rules))
        assertFalse(retakeCourse.isGraduate)
        assertTrue(graduateCourse.isGraduate)
        assertFalse(SandboxRuleEngine.isRetakeClass(graduateCourse, rules))

        val academicCourses = listOf(
            AcademicCourse(
                name = "数字电子技术基础",
                code = "12101000",
                credits = 3.0,
                term = "",
                score = "45",
                status = "failed",
                courseNature = "学科基础",
                categoryName = "学科基础课"
            ),
            AcademicCourse(
                name = "高等数学A(1)",
                code = "11001010",
                credits = 5.5,
                term = "",
                score = "",
                status = "notStarted",
                courseNature = "学科基础",
                categoryName = "学科基础课程"
            )
        )
        val planIndex = SandboxRuleEngine.buildPlanClassificationIndex(academicCourses)
        val profile = StudentProfile(studentId = "24350101", college = "光电信息与计算机工程学院", grade = "2024")

        val retakeCls = SandboxRuleEngine.classifySchoolCourse(retakeCourse, profile, planIndex, rules)
        assertEquals(SandboxCourseCategory.RETAKE_STANDALONE, retakeCls.category)
        assertTrue(retakeCls.isPersonalFailedCourse)

        val peCls = SandboxRuleEngine.classifySchoolCourse(peCourse, profile, planIndex, rules)
        assertEquals(SandboxCourseCategory.PHYSICAL_EDUCATION, peCls.category)

        val majorCls = SandboxRuleEngine.classifySchoolCourse(majorCourse, profile, planIndex, rules)
        assertEquals(SandboxCourseCategory.MAJOR_FOUNDATION, majorCls.category)

        val generalCls = SandboxRuleEngine.classifySchoolCourse(generalCourse, profile, planIndex, rules)
        assertEquals(SandboxCourseCategory.GENERAL_EDUCATION, generalCls.category)

        // 外学院未进培养方案的工科课程，不得被启发式词条误分到“通识课程”
        val externalCls = SandboxRuleEngine.classifySchoolCourse(externalMajorCourse, profile, planIndex, rules)
        assertEquals(SandboxCourseCategory.OTHER, externalCls.category)

        // 展示门控校验：大二看到体育，大三隐藏体育（无体育挂科）；重修班存在时才显示单开重修班
        val sophomoreWithRetake = SandboxRuleEngine.getVisibleSearchCategories(
            studyTerm = 3,
            allSchoolCourses = listOf(retakeCourse, peCourse, majorCourse, generalCourse),
            academicCourses = academicCourses,
            rules = rules
        )
        assertTrue(sophomoreWithRetake.contains(SandboxCourseCategory.PHYSICAL_EDUCATION))
        assertTrue(sophomoreWithRetake.contains(SandboxCourseCategory.RETAKE_STANDALONE))

        val juniorNoRetake = SandboxRuleEngine.getVisibleSearchCategories(
            studyTerm = 6,
            allSchoolCourses = listOf(peCourse, majorCourse, generalCourse),
            academicCourses = academicCourses,
            rules = rules
        )
        assertFalse(juniorNoRetake.contains(SandboxCourseCategory.PHYSICAL_EDUCATION))
        assertFalse(juniorNoRetake.contains(SandboxCourseCategory.RETAKE_STANDALONE))
    }

    @Test
    fun `same name different code uses authoritative N105515 plan code validation`() {
        val ac15005000 = AcademicCourse(
            name = "学术英语听说",
            code = "15005000",
            credits = 1.0,
            term = "",
            score = "",
            status = "notStarted",
            suggestedSemester = "2026-2027-2",
            courseNature = "通识必修",
            categoryName = "公共基础课"
        )
        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(categories = emptyList()),
            flatCourses = listOf(ac15005000),
            updatedAt = 0L
        )
        val oldVersion = makeMergedCourse(
            kcdm = "15005000", kcmc = "学术英语听说", bjmc = "(2026-2027-2)-15005000-01",
            lsmc = "李老师", zj = 2, jc = 3, jccd = 2, jsdd = "一教102"
        )
        val newVersion26 = makeMergedCourse(
            kcdm = "15004580", kcmc = "学术英语听说", bjmc = "(2026-2027-2)-15004580-01",
            lsmc = "王老师", zj = 2, jc = 6, jccd = 2, jsdd = "一教202"
        )
        val rules = loadTestRules()
        val profile = StudentProfile(studentId = "24350101", grade = "2024")
        val plan = SandboxPlan(name = "方案", semesterCode = "2026-2027-2")

        // 1. 若本学期仅 15004580 开班，15005000 未开班：培养方案推荐列表绝不应把 15004580 串号挂到 15005000 下面
        val categorized = SandboxRuleEngine.categorizePlanCourses(
            bundle = bundle,
            targetSemesterCode = "2026-2027-2",
            studentProfile = profile,
            rules = rules,
            plan = plan,
            schoolCourses = listOf(newVersion26)
        )
        val allItems = categorized.plannedForTerm + categorized.retakeOrMissed + categorized.deferredOrOther
        val englishPlanItem = allItems.firstOrNull { it.course.code == "15005000" }
        assertNotNull(englishPlanItem)
        assertTrue(englishPlanItem!!.matchedSections.isEmpty())
        assertEquals(0, englishPlanItem.availableSectionCount)

        // 2. 全校检索审计：15004580 应弹出 PLAN_CODE_MISMATCH，而 15005000 不弹出
        val mismatchAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = newVersion26,
            plan = plan,
            studentProfile = profile,
            effectiveCampus = "军工路校区",
            studyTerm = 4,
            rules = rules,
            academicCourses = listOf(ac15005000)
        )
        assertTrue(mismatchAudit.warnings.any { it.code == "PLAN_CODE_MISMATCH" })

        val matchAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = oldVersion,
            plan = plan,
            studentProfile = profile,
            effectiveCampus = "军工路校区",
            studyTerm = 4,
            rules = rules,
            academicCourses = listOf(ac15005000)
        )
        assertFalse(matchAudit.warnings.any { it.code == "PLAN_CODE_MISMATCH" })
    }

    @Test
    fun `authoritativeCatalog overrides heuristic classification and preserves retake badge`() {
        val rules = loadTestRules()
        val profile = StudentProfile(studentId = "24350101", college = "光电信息与计算机工程学院", grade = "2024")
        val planIndex = SandboxRuleEngine.buildPlanClassificationIndex(emptyList())

        val externalCourse = makeMergedCourse(
            kcdm = "99001234",
            kcmc = "专题讨论",
            bjmc = "(2026-2027-2)-99001234-01",
            lsmc = "陈老师",
            zj = 3, jc = 8, jccd = 2, jsdd = "一教302",
            xy = "能源与动力工程学院"
        )
        // 无权威目录时因非本学院且无启发关键词会落到 OTHER
        val fallbackCls = SandboxRuleEngine.classifySchoolCourse(externalCourse, profile, planIndex, rules)
        assertEquals(SandboxCourseCategory.OTHER, fallbackCls.category)
        assertFalse(fallbackCls.isAuthoritative)

        // 构建预览权威目录（把该课划入 通识-全球视野与文明对话）
        val genTab = cn.edu.usst.jwgl.data.model.SelectionCategoryTab("10", "通识课程", "XKKZ_10", "2", "2024", "1208")
        val catalog = SandboxRuleEngine.buildAuthoritativeCatalog(
            semesterCode = "2026-2027-2",
            roundName = "预览第一轮",
            tabCourses = mapOf(
                genTab to listOf(
                    cn.edu.usst.jwgl.data.model.SelectionCourse(
                        courseId = "99001234",
                        courseUniqueId = "KCH_99001234",
                        courseName = "专题讨论",
                        credit = 2.0,
                        hours = "32",
                        categoryCode = "10",
                        courseTypeName = "全球视野与文明对话",
                        selectedCount = 12
                    )
                )
            )
        )
        val authCls = SandboxRuleEngine.classifySchoolCourse(externalCourse, profile, planIndex, rules, catalog)
        assertEquals(SandboxCourseCategory.GENERAL_EDUCATION, authCls.category)
        assertEquals("通识·全球视野", authCls.badgeLabel)
        assertTrue(authCls.isAuthoritative)

        // 单开重修班班级仍然优先保留 RETAKE_STANDALONE
        val retakeSection = externalCourse.copy(
            classKey = "单开重修班(2026-2027-2)-99001234-01",
            bjmc = "单开重修班(2026-2027-2)-99001234-01",
            bjdm = "单开重修班(2026-2027-2)-99001234-01"
        )
        val retakeCls = SandboxRuleEngine.classifySchoolCourse(retakeSection, profile, planIndex, rules, catalog)
        assertEquals(SandboxCourseCategory.RETAKE_STANDALONE, retakeCls.category)
    }

    @Test
    fun `computeModuleGapProgress and matchGapModuleForCourse track remaining gap satisfied and overSelected`() {
        val modGlobal = CreditCategory(id = "NODE_GLOBAL", name = "全球视野与文明对话", earned = 0.0, required = 2.0, passed = false)
        val modArt = CreditCategory(id = "NODE_ART", name = "艺术修养与审美体验", earned = 1.0, required = 2.0, passed = false)
        val modSci = CreditCategory(id = "NODE_SCI", name = "科学探索与持续发展", earned = 0.0, required = 2.0, passed = false)
        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                categories = listOf(
                    CreditCategory(id = "ROOT_GEN", name = "通识选修", earned = 1.0, required = 6.0, passed = false, children = listOf(modGlobal, modArt, modSci))
                )
            ),
            flatCourses = emptyList(),
            updatedAt = 0L
        )
        val genTab = cn.edu.usst.jwgl.data.model.SelectionCategoryTab("10", "通识课程", "XKKZ_10", "2", "2024", "1208")
        val catalog = SandboxRuleEngine.buildAuthoritativeCatalog(
            semesterCode = "2026-2027-2",
            roundName = "预览第一轮",
            tabCourses = mapOf(
                genTab to listOf(
                    cn.edu.usst.jwgl.data.model.SelectionCourse("990001", "K1", "跨文化专题", 2.0, "32", "10", "全球视野与文明对话", 10),
                    cn.edu.usst.jwgl.data.model.SelectionCourse("990002", "K2", "美学导论", 2.0, "32", "10", "艺术修养与审美体验", 10)
                )
            )
        )

        val plan = SandboxPlan(
            name = "缺口验证方案",
            semesterCode = "2026-2027-2",
            entries = mutableListOf(
                SandboxEntry(id = "e1", kcmc = "跨文化专题", kcdm = "990001", xf = 2.0, actionType = EntryActionType.ADD),
                SandboxEntry(id = "e2", kcmc = "美学导论", kcdm = "990002", xf = 2.0, categoryNodeId = "NODE_ART", actionType = EntryActionType.ADD),
                SandboxEntry(id = "p_keep", kcmc = "已预置科学", kcdm = "990003", xf = 2.0, categoryNodeId = "NODE_SCI", actionType = EntryActionType.PRESET_KEEP)
            )
        )

        val progress = SandboxRuleEngine.computeModuleGapProgress(plan, bundle, catalog)
        val globalProg = progress.first { it.category.id == "NODE_GLOBAL" }
        assertTrue(globalProg.isSatisfied)
        assertFalse(globalProg.isOverSelected)
        assertEquals(2.0, globalProg.sandboxAddedCredits, 0.01)

        val artProg = progress.first { it.category.id == "NODE_ART" }
        assertTrue(artProg.isSatisfied)
        assertTrue(artProg.isOverSelected)
        assertEquals(1.0, artProg.excessCredits, 0.01)

        // PRESET_KEEP 不应错误当作“拟新增”抵扣未完成学分（因为预置已修/待考情况另算；仍保持 missing=2.0）
        val sciProg = progress.first { it.category.id == "NODE_SCI" }
        assertFalse(sciProg.isSatisfied)
        assertEquals(2.0, sciProg.remainingGapCredits, 0.01)

        val found = SandboxRuleEngine.findGapForModuleName("通识-科学探索", progress)
        assertNotNull(found)
        assertEquals("NODE_SCI", found!!.category.id)
    }

    @Test
    fun `inProgress credits reduce module credit gaps, prevent double counting, and hide satisfied untouched modules`() {
        val modGlobal = CreditCategory(id = "NODE_GLOBAL", name = "全球视野与文明对话", earned = 0.0, required = 4.0, passed = false)
        val modArt = CreditCategory(id = "NODE_ART", name = "艺术修养与审美体验", earned = 0.0, required = 2.0, passed = false)
        val modSci = CreditCategory(id = "NODE_SCI", name = "科学探索与持续发展", earned = 0.0, required = 2.0, passed = false)

        val inProgGlobal = AcademicCourse(
            name = "国际关系专题", code = "32008001", credits = 2.0,
            status = "inProgress", categoryId = "NODE_GLOBAL", categoryName = "全球视野与文明对话"
        )
        val inProgArt = AcademicCourse(
            name = "西方美术史", code = "32008002", credits = 2.0,
            status = "inProgress", categoryId = "NODE_ART", categoryName = "艺术修养与审美体验"
        )
        val inProgSci = AcademicCourse(
            name = "现代物理漫谈", code = "32008003", credits = 2.0,
            status = "inProgress", categoryId = "NODE_SCI", categoryName = "科学探索与持续发展"
        )

        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                categories = listOf(
                    CreditCategory(id = "ROOT_GEN", name = "通识选修", earned = 0.0, required = 8.0, passed = false, children = listOf(modGlobal, modArt, modSci))
                ),
                coursesByCategory = mapOf(
                    "NODE_GLOBAL" to listOf(inProgGlobal),
                    "NODE_ART" to listOf(inProgArt),
                    "NODE_SCI" to listOf(inProgSci)
                )
            ),
            flatCourses = listOf(inProgGlobal, inProgArt, inProgSci),
            updatedAt = 0L
        )

        // 1. 方案推荐里的缺口模块：艺术(2/2)与科学(2/2)已被在修完全覆盖，应不再列为缺口；仅剩全球(required=4, inProgress=2)
        val rules = loadTestRules()
        val categorized = SandboxRuleEngine.categorizePlanCourses(
            bundle = bundle,
            targetSemesterCode = "2026-2027-2",
            studentProfile = StudentProfile(studentId = "24350101", grade = "2024"),
            rules = rules,
            plan = SandboxPlan(name = "方案", semesterCode = "2026-2027-2"),
            schoolCourses = emptyList()
        )
        assertEquals(listOf("NODE_GLOBAL"), categorized.gapModules.map { it.id })

        // 2. 沙盘拟选：
        // - 为全球加一门 2.0 分新课 + 重复放入已在修的 32008001（不应重复计算 sandboxAddedCredits） -> 刚好满足 4.0 分！
        // - 为艺术（已由在修满足）不小心再加一门 2.0 分新课 -> 仍应出现并标为超选 2.0 分
        // - 科学未改动（已由在修满足且无新增） -> 不再显示在缺口列表中
        val plan = SandboxPlan(
            name = "在修抵扣验证",
            semesterCode = "2026-2027-2",
            entries = mutableListOf(
                SandboxEntry(id = "add_g1", kcmc = "跨文化对话", kcdm = "32009001", xf = 2.0, categoryNodeId = "NODE_GLOBAL", actionType = EntryActionType.ADD),
                SandboxEntry(id = "dup_g_inprog", kcmc = "国际关系专题", kcdm = "32008001", xf = 2.0, categoryNodeId = "NODE_GLOBAL", actionType = EntryActionType.ADD),
                SandboxEntry(id = "over_art", kcmc = "音乐鉴赏", kcdm = "32009002", xf = 2.0, categoryNodeId = "NODE_ART", actionType = EntryActionType.ADD)
            )
        )
        val progress = SandboxRuleEngine.computeModuleGapProgress(plan, bundle)
        assertTrue(progress.none { it.category.id == "NODE_SCI" })

        val globalProg = progress.first { it.category.id == "NODE_GLOBAL" }
        assertEquals(2.0, globalProg.inProgressCredits, 0.01)
        assertEquals(2.0, globalProg.effectiveMissingCredits, 0.01)
        assertEquals(2.0, globalProg.sandboxAddedCredits, 0.01)
        assertTrue(globalProg.isSatisfied)
        assertFalse(globalProg.isOverSelected)

        val artProg = progress.first { it.category.id == "NODE_ART" }
        assertEquals(2.0, artProg.inProgressCredits, 0.01)
        assertEquals(0.0, artProg.effectiveMissingCredits, 0.01)
        assertTrue(artProg.isOverSelected)
        assertEquals(2.0, artProg.excessCredits, 0.01)
    }

    @Test
    fun `gap displayTitle adds parent context and prioritizes selectable elective pools ahead of practice required`() {
        val practiceReq = CreditCategory(id = "PRAC", name = "实践必修", earned = 2.0, required = 23.0, passed = false)
        val mod2 = CreditCategory(id = "ELEC_2", name = "选修模块2", earned = 0.0, required = 4.0, passed = false)
        val genGlobal = CreditCategory(id = "GEN_GLOBAL", name = "全球视野与文明对话", earned = 0.0, required = 2.0, passed = false)
        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                categories = listOf(
                    CreditCategory(id = "ROOT_PRAC", name = "集中实践教学环节", earned = 2.0, required = 23.0, passed = false, children = listOf(practiceReq)),
                    CreditCategory(id = "ROOT_MAJ", name = "专业选修", earned = 0.0, required = 4.0, passed = false, children = listOf(mod2)),
                    CreditCategory(id = "ROOT_GEN", name = "通识教育选修", earned = 0.0, required = 2.0, passed = false, children = listOf(genGlobal))
                )
            ),
            flatCourses = emptyList(),
            updatedAt = 0L
        )
        val progress = SandboxRuleEngine.computeModuleGapProgress(
            plan = SandboxPlan(name = "方案", semesterCode = "2026-2027-2"),
            bundle = bundle
        )
        // 可选修池应全部排在 实践必修 前面（即使实践必修缺 21 分更多）
        assertEquals(listOf("ELEC_2", "GEN_GLOBAL", "PRAC"), progress.map { it.category.id })

        val elecProg = progress.first { it.category.id == "ELEC_2" }
        assertEquals("专业选修 · 选修模块2", elecProg.displayTitle)
        assertTrue(elecProg.isSelectablePool)

        val globalProg = progress.first { it.category.id == "GEN_GLOBAL" }
        assertEquals("全球视野与文明对话", globalProg.displayTitle)
        assertTrue(globalProg.isSelectablePool)

        val pracProg = progress.first { it.category.id == "PRAC" }
        assertFalse(pracProg.isSelectablePool)
    }

    @Test
    fun `resolveStudentCampus prefers specific room subcampus and isAlreadyTakenOrInProgress matches taken states`() {
        val nextTb = TimetableData(
            academicYear = "2026", semester = "12", semesterTitle = "next",
            studentName = "", className = "",
            courses = listOf(
                CourseItem("c1", "数据结构", "张老师", "一教101", 1, 1, 2, "1-2", listOf(1..16).flatten(), "1-16周")
            ),
            campusName = "军工路校区"
        )
        val curTb = TimetableData(
            academicYear = "2026", semester = "3", semesterTitle = "cur",
            studentName = "", className = "",
            courses = listOf(
                CourseItem("c2", "高数", "李老师", "勤学楼101", 2, 1, 2, "1-2", listOf(1..16).flatten(), "1-16周")
            ),
            campusName = "军工路校区"
        )
        // 即便课表 xqmc 写的是笼统的 "军工路校区"，也能从实际教室一教101精确定位为 "军工路516号(本部)"，从而拦截 1100 号课程
        val resolved = SandboxRuleEngine.resolveStudentCampus(nextTb, curTb)
        assertEquals("军工路516号(本部)", resolved)
        assertFalse(SandboxRuleEngine.isSameCampusArea(resolved, "军工路1100号"))
        assertTrue(SandboxRuleEngine.isSameCampusArea(resolved, "军工路516号(本部)"))

        val courses = listOf(
            AcademicCourse(name = "马克思主义基本原理", code = "39000086", status = "passed"),
            AcademicCourse(name = "思想道德与法治", code = "39000083", status = "inProgress"),
            AcademicCourse(name = "大学英语(3)", code = "15004970", status = "substituted"),
            AcademicCourse(name = "形式与政策（Ⅱ）", code = "39000020", status = "notStarted"),
            AcademicCourse(name = "数字电路", code = "12101000", status = "failed")
        )
        val planIndex = SandboxRuleEngine.buildPlanClassificationIndex(courses)

        assertTrue(
            SandboxRuleEngine.isAlreadyTakenOrInProgress(
                makeMergedCourse("39000086", "马克思主义基本原理", "(2026-2027-2)-39000086-23", "伍抱一", 3, 11, 3, ""),
                planIndex
            )
        )
        assertTrue(
            SandboxRuleEngine.isAlreadyTakenOrInProgress(
                makeMergedCourse("39000083", "思想道德与法治", "(2026-2027-2)-39000083-05", "刘科", 3, 11, 3, ""),
                planIndex
            )
        )
        assertTrue(
            SandboxRuleEngine.isAlreadyTakenOrInProgress(
                makeMergedCourse("99999999", "大学英语(3)", "(2026-2027-2)-99999999-01", "王老师", 1, 1, 2, ""),
                planIndex
            )
        )
        assertFalse(
            SandboxRuleEngine.isAlreadyTakenOrInProgress(
                makeMergedCourse("39000020", "形式与政策（Ⅱ）", "(2026-2027-2)-39000020-40", "闫旭", 3, 6, 2, "勤学楼101"),
                planIndex
            )
        )
        assertFalse(
            SandboxRuleEngine.isAlreadyTakenOrInProgress(
                makeMergedCourse("12101000", "数字电路", "(2026-2027-2)-12101000-01", "李老师", 2, 6, 2, "一教201"),
                planIndex
            )
        )
    }

    @Test
    fun `gap module routing distinguishes major vs general vs pe and marks parent practice nodes non-selectable`() {
        val rules = loadTestRules()
        val pracChild = CreditCategory(id = "PRAC_MED", name = "医电", earned = 0.0, required = 8.0, passed = false)
        val majorCompChild = CreditCategory(id = "MAJ_COMP", name = "专业综合", earned = 0.0, required = 12.0, passed = false)
        val majCourse = AcademicCourse(name = "医学信号处理综合实验", code = "12008801", credits = 3.0, status = "notStarted", categoryId = "MAJ_COMP", categoryName = "专业综合")
        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                categories = listOf(
                    CreditCategory(id = "ROOT_PRAC", name = "实践必修", earned = 0.0, required = 8.0, passed = false, children = listOf(pracChild)),
                    CreditCategory(id = "ROOT_MAJ", name = "专业课程", earned = 0.0, required = 12.0, passed = false, children = listOf(majorCompChild))
                ),
                coursesByCategory = mapOf("MAJ_COMP" to listOf(majCourse))
            ),
            flatCourses = listOf(majCourse),
            updatedAt = 0L
        )

        // 1. 父节点含“实践必修”的“实践必修 · 医电”应判定为固定/实践(isSelectablePool=false)，且排在专业综合选修池后面
        val progress = SandboxRuleEngine.computeModuleGapProgress(SandboxPlan(name = "p", semesterCode = "2026-2027-2"), bundle)
        assertEquals(listOf("MAJ_COMP", "PRAC_MED"), progress.map { it.category.id })
        assertFalse(progress.first { it.category.id == "PRAC_MED" }.isSelectablePool)
        assertTrue(progress.first { it.category.id == "MAJ_COMP" }.isSelectablePool)

        // 2. 分类路由：不再一律跳通识
        assertEquals(
            SandboxCourseCategory.MAJOR_FOUNDATION,
            SandboxRuleEngine.resolveCategoryForGapModule("MAJ_COMP", "专业综合", "专业课程 · 专业综合", bundle, rules)
        )
        assertEquals(
            SandboxCourseCategory.MAJOR_FOUNDATION,
            SandboxRuleEngine.resolveCategoryForGapModule("CORE_MED", "医电", "核心课程 · 医电", bundle, rules)
        )
        assertEquals(
            SandboxCourseCategory.GENERAL_EDUCATION,
            SandboxRuleEngine.resolveCategoryForGapModule("GEN_SZ", "通识-思政类01", "通识-思政类01", bundle, rules)
        )
        assertEquals(
            SandboxCourseCategory.GENERAL_EDUCATION,
            SandboxRuleEngine.resolveCategoryForGapModule("GEN_GL", "全球视野与文明对话", "全球视野与文明对话", bundle, rules)
        )
        assertEquals(
            SandboxCourseCategory.PHYSICAL_EDUCATION,
            SandboxRuleEngine.resolveCategoryForGapModule("GEN_PE", "通识-军体类", "通识-军体类", bundle, rules)
        )

        // 3. 节点精准代码提取
        val codes = SandboxRuleEngine.getCourseCodesForGapModule("MAJ_COMP", "专业综合", bundle)
        assertEquals(setOf("12008801"), codes)
    }

    @Test
    fun `english track audit skips second-language courses, timeSlot matches overlap, and config controls nonSelectable`() {
        val rules = loadTestRules()
        val profile = StudentProfile(studentId = "24350101", grade = "2024", studentCategory = "英语提高班")
        val plan = SandboxPlan(name = "p", semesterCode = "2026-2027-2")

        // 1. 外语学院开设德语/法语不应触发 ENGLISH_TRACK_MISMATCH，大学英语(1) 应触发
        val germanCourse = makeMergedCourse(
            kcdm = "15009901", kcmc = "大学德语(1)", bjmc = "(2026-2027-2)-15009901-01",
            lsmc = "施老师", zj = 1, jc = 6, jccd = 2, jsdd = "一教101", xy = "外语学院"
        )
        val germanAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = germanCourse, plan = plan, studentProfile = profile,
            effectiveCampus = "军工路516号(本部)", studyTerm = 4, rules = rules
        )
        assertFalse(germanAudit.warnings.any { it.code == "ENGLISH_TRACK_MISMATCH" })

        val wrongEnglish = makeMergedCourse(
            kcdm = "15004950", kcmc = "大学英语(1)", bjmc = "(2026-2027-2)-15004950-01",
            lsmc = "张老师", zj = 2, jc = 3, jccd = 3, jsdd = "一教201", xy = "外语学院"
        )
        val engAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = wrongEnglish, plan = plan, studentProfile = profile,
            effectiveCampus = "军工路516号(本部)", studyTerm = 4, rules = rules
        )
        assertTrue(engAudit.warnings.any { it.code == "ENGLISH_TRACK_MISMATCH" })

        // 2. 节次区间重叠：第3-5节 应命中周三第1-4节、第8-10节不应被第3-5节误命中
        val filter35 = cn.edu.usst.jwgl.data.model.SelectionFilterCriteria(timeSlot = "第3-5节")
        val span14 = TeachingClass(
            "J1", "D1", "C1", "01", "老师", "周三第1-4节{1-16周}",
            "一教101", "军工路", 50, 10, 40, 2.0, "学院", "讲授"
        )
        val span810 = TeachingClass(
            "J2", "D2", "C2", "02", "老师", "周三第8-10节{1-16周}",
            "一教101", "军工路", 50, 10, 40, 2.0, "学院", "讲授"
        )
        assertTrue(filter35.matchesClass(span14))
        assertFalse(filter35.matchesClass(span810))

        // 3. sandbox_rules.json non_selectable_keywords 可动态配置不可选环节关键字
        val customCat = rules.categoryRules!!.copy(nonSelectableKeywords = listOf("暑期海外"))
        val customRules = rules.copy(categoryRules = customCat)
        val customNode = CreditCategory(id = "ABROAD", name = "暑期海外访学", earned = 0.0, required = 2.0, passed = false)
        val bundle = CachedFullPlanBundle(AcademicProgress(categories = listOf(customNode)), emptyList(), 0L)
        val prog = SandboxRuleEngine.computeModuleGapProgress(plan, bundle, rules = customRules)
        assertFalse(prog.first().isSelectablePool)
    }

    @Test
    fun `parseFromSelectionSchedule handles html br tags across multiple slots and rooms`() {
        val slots = SandboxSlot.parseFromSelectionSchedule(
            scheduleTime = "星期一第1-2节{1-16周}<br/>星期三第3-4节{1-16周}",
            location = "一教201<br/>二教105"
        )
        assertEquals(2, slots.size)
        assertEquals(1, slots[0].zj)
        assertEquals(1, slots[0].jc)
        assertEquals(2, slots[0].jccd)
        assertEquals("一教201", slots[0].jsdd)

        assertEquals(3, slots[1].zj)
        assertEquals(3, slots[1].jc)
        assertEquals(2, slots[1].jccd)
        assertEquals("二教105", slots[1].jsdd)
    }

    @Test
    fun `buildPresetEntriesFromSelectedCourses enriches slots and campus from school schedule`() {
        val selected = listOf(
            cn.edu.usst.jwgl.data.model.SelectedCourseItem(
                courseId = "12004511",
                courseUniqueId = "KCH_4511",
                courseName = "嵌入式系统软件开发技术",
                jxbId = "JXB_4511_01",
                doJxbId = "DO_4511_01",
                className = "(2026-2027-2)-12004511-01",
                teacherInfo = "1001/佟国香/教授",
                scheduleTime = "",
                location = "",
                credit = 3.0,
                xkxnm = "2026",
                xkxqm = "12"
            )
        )
        val schoolCourse = makeMergedCourse(
            kcdm = "12004511",
            kcmc = "嵌入式系统软件开发技术",
            bjmc = "(2026-2027-2)-12004511-01",
            lsmc = "佟国香",
            zj = 5,
            jc = 3,
            jccd = 3,
            jsdd = "一教400",
            xy = "光电信息与计算机工程学院"
        )
        val presets = SandboxRuleEngine.buildPresetEntriesFromSelectedCourses(
            selectedCourses = selected,
            schoolCourses = listOf(schoolCourse),
            fallbackCampus = ""
        )
        assertEquals(1, presets.size)
        val entry = presets.first()
        assertEquals(cn.edu.usst.jwgl.data.model.EntrySource.PRESET_TIMETABLE, entry.source)
        assertEquals(EntryActionType.PRESET_KEEP, entry.actionType)
        assertEquals(EntryStatus.PENDING, entry.status)
        assertEquals(1, entry.slots.size)
        assertEquals("一教400", entry.location)
        assertEquals("光电信息与计算机工程学院", entry.xy)
        assertEquals("必修", entry.kclx)
        assertTrue(entry.campusName.contains("516") || entry.campusName.contains("本部"))
        val inferred = SandboxRuleEngine.inferCampusFromEntries(presets)
        assertEquals("军工路516号(本部)", inferred)
    }

    @Test
    fun `sandbox_rules english_tracks match exact 4-term sequences for regular advanced and honors`() {
        val rules = loadTestRules()
        val byCat = rules.englishTracks?.byCategory.orEmpty()

        val regular = byCat["英语普通班"].orEmpty()
        assertEquals(listOf("大学英语(1)"), regular["1"])
        assertEquals(listOf("大学英语(2)"), regular["2"])
        assertEquals(listOf("交互实用英语"), regular["3"])
        assertEquals(listOf("交互综合英语"), regular["4"])

        val advanced = byCat["英语提高班"].orEmpty()
        assertEquals(listOf("大学英语(2)"), advanced["1"])
        assertEquals(listOf("交互实用英语"), advanced["2"])
        assertEquals(listOf("交互综合英语"), advanced["3"])
        assertEquals(listOf("学术英语读写"), advanced["4"])

        val honors = byCat["英语卓越班"].orEmpty()
        assertEquals(listOf("交互综合英语"), honors["1"])
        assertEquals(listOf("学术英语读写"), honors["2"])
        assertEquals(listOf("学术英语听说"), honors["3"])
        assertEquals(listOf("跨文化交际"), honors["4"])
    }

    @Test
    fun `parseFromSelectionSchedule supports parentheses spaces short-semester tokens and avoids fabricating 1-16 weeks`() {
        val parenSlot = SandboxSlot.parseFromSelectionSchedule("星期一第1-6节(19周)").single()
        assertEquals(listOf(19), parenSlot.effectiveWeeks())

        val spacedBraceSlot = SandboxSlot.parseFromSelectionSchedule("星期一第1-6节 {20周}").single()
        assertEquals(listOf(20), spacedBraceSlot.effectiveWeeks())

        val shortRangeSlot = SandboxSlot.parseFromSelectionSchedule("星期一第1-6节{短1-2周}").single()
        assertEquals(listOf(19, 20), shortRangeSlot.effectiveWeeks())

        val shortLabelSlot = SandboxSlot.parseFromSelectionSchedule("星期一第1-6节{短学期}").single()
        assertEquals(listOf(19, 20), shortLabelSlot.effectiveWeeks())

        val noWeeksSlot = SandboxSlot.parseFromSelectionSchedule("星期一第1-6节").single()
        assertTrue(noWeeksSlot.effectiveWeeks().isEmpty())

        // LappCourseItem 带中文/短学期标记周次也应准确解析
        val lappShort = LappCourseItem(kcmc = "电子实习A", zc = "短1-2周", qsz = 1, jsz = 16)
        assertEquals(listOf(19, 20), lappShort.weekList)
    }

    @Test
    fun `short-semester preset courses never conflict with long-semester 1-16 week courses`() {
        // 1. 短学期通过 20周 / (2026-2027-3) 班号 / 全校课表 20周 纠正后，均不与 1-16 周长学期课程冲突
        val selected = listOf(
            cn.edu.usst.jwgl.data.model.SelectedCourseItem(
                courseId = "13000100",
                courseUniqueId = "KCH_PRAC1",
                courseName = "工程认识实习",
                jxbId = "JXB_PRAC1",
                doJxbId = "DO_PRAC1",
                className = "(2026-2027-3)-13000100-01",
                teacherInfo = "张老师",
                scheduleTime = "星期一第1-6节{1-2周};星期三第1-2节{1-2周}",
                location = "实训中心",
                credit = 1.0,
                xkxnm = "2026",
                xkxqm = "12"
            ),
            cn.edu.usst.jwgl.data.model.SelectedCourseItem(
                courseId = "12000900",
                courseUniqueId = "KCH_PRAC2",
                courseName = "电子实习A",
                jxbId = "JXB_PRAC2",
                doJxbId = "DO_PRAC2",
                className = "(2026-2027-2)-12000900-01",
                teacherInfo = "李老师",
                scheduleTime = "星期一第1-6节;星期三第1-2节",
                location = "电工电子中心",
                credit = 1.0,
                xkxnm = "2026",
                xkxqm = "12"
            ),
            cn.edu.usst.jwgl.data.model.SelectedCourseItem(
                courseId = "12000862",
                courseUniqueId = "KCH_CTRL",
                courseName = "自动控制原理",
                jxbId = "JXB_CTRL",
                doJxbId = "DO_CTRL",
                className = "(2026-2027-2)-12000862-02",
                teacherInfo = "宋燕",
                scheduleTime = "星期一第3-5节{1-16周}",
                location = "一教432",
                credit = 3.0,
                xkxnm = "2026",
                xkxqm = "12"
            )
        )
        val elecSchoolItem = LappCourseItem(
            bjdm = "(2026-2027-2)-12000900-01",
            bjmc = "(2026-2027-2)-12000900-01",
            kcdm = "12000900",
            kcmc = "电子实习A",
            lsmc = "李老师",
            zj = 1,
            jc = 1,
            jccd = 6,
            jsdd = "电工电子中心",
            qsz = 19,
            jsz = 20,
            zc = "19-20",
            xn = "2026-2027",
            xq = "3"
        )
        val elecSchoolCourse = MergedSchoolCourse(
            classKey = elecSchoolItem.bjdm,
            kcmc = "电子实习A",
            kcdm = "12000900",
            kclx = "实践",
            xf = "1.0",
            xs = "32",
            xy = "光电学院",
            lsmc = "李老师",
            lsgh = "",
            lszc = "",
            bjmc = elecSchoolItem.bjmc,
            bjdm = elecSchoolItem.bjdm,
            xn = "2026-2027",
            xq = "3",
            slots = listOf(
                CourseTimeSlot(
                    zj = 1, jc = 1, jccd = 6,
                    classTimeBegin = "", classTimeEnd = "",
                    jsdd = "电工电子中心", jsbh = "", qsz = 19, jsz = 20, zc = "19-20",
                    weekList = listOf(19, 20), rawItem = elecSchoolItem
                )
            ),
            rawItems = listOf(elecSchoolItem)
        )
        val presetEntries = SandboxRuleEngine.buildPresetEntriesFromSelectedCourses(
            selectedCourses = selected,
            schoolCourses = listOf(elecSchoolCourse)
        )
        val plan = SandboxPlan(name = "p", semesterCode = "2026-2027-2", entries = presetEntries.toMutableList())

        // 长学期 周三 1-2 节《跨文化交际》不应与任何短学期实习冲突
        val crossCulture = makeMergedCourse(
            kcdm = "15004650",
            kcmc = "跨文化交际",
            bjmc = "(2026-2027-2)-15004650-04",
            lsmc = "黄凤秋",
            zj = 3,
            jc = 1,
            jccd = 2,
            jsdd = "一教101"
        )
        val ccAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = crossCulture,
            plan = plan,
            studentProfile = null,
            effectiveCampus = "军工路516号(本部)",
            studyTerm = 4,
            rules = SandboxRulesConfig.empty()
        )
        assertTrue(ccAudit.conflicts.isEmpty())

        // 长学期 周一 3-4 节《交互综合英语》：只应与长学期《自动控制原理》冲突，不应与两门短学期实习冲突
        val interactiveEng = makeMergedCourse(
            kcdm = "15004980",
            kcmc = "交互综合英语",
            bjmc = "(2026-2027-2)-15004980-16",
            lsmc = "乔晓虹",
            zj = 1,
            jc = 3,
            jccd = 2,
            jsdd = "一教202"
        )
        val engAudit = SandboxRuleEngine.auditCandidateCourse(
            candidate = interactiveEng,
            plan = plan,
            studentProfile = null,
            effectiveCampus = "军工路516号(本部)",
            studyTerm = 4,
            rules = SandboxRulesConfig.empty()
        )
        assertEquals(listOf("自动控制原理"), engAudit.conflicts.map { it.conflictCourseName })
    }

    @Test
    fun `parseFromSelectionSchedule splits comma-separated multi-range sections preserving week token`() {
        val slots = SandboxSlot.parseFromSelectionSchedule(
            scheduleTime = "星期一第1-4,6-9节{20周}<br/>星期三第1-4,6-9节{20周}",
            location = "一教201<br/>一教201"
        )
        assertEquals(4, slots.size)
        assertEquals(listOf(1 to 1..4, 1 to 6..9, 3 to 1..4, 3 to 6..9), slots.map { it.zj to (it.jc..it.endSection) })
        assertTrue(slots.all { it.effectiveWeeks() == listOf(20) })
        assertTrue(slots.all { it.jsdd == "一教201" })
    }

    @Test
    fun `selection filter matches college and course attribution and parses official filter HTML`() {
        val html = """
            <div class="tj-row">
                <label>开课学院：</label>
                <a name="kkxy_list" data-value="12">光电信息与计算机工程学院</a>
                <a name="kkxy_list" data-value="06">外语学院</a>
                <a name="kkxy_list" href="javascript:void(0)">更多</a>
            </div>
            <div class="tj-row">
                <label>课程归属：</label>
                <ul id="kcgs_list_ul">
                    <li><a id="kcgs_list_01" data-value="GS01">人文经典与文化传承</a></li>
                    <li><a id="kcgs_list_02" data-value="GS02">通识-综合素养类</a></li>
                </ul>
            </div>
        """.trimIndent()
        val (colleges, affs) = cn.edu.usst.jwgl.data.network.CourseSelectionService.parseOfficialFilterOptions(html)
        assertEquals(listOf("12" to "光电信息与计算机工程学院", "06" to "外语学院"), colleges.map { it.code to it.name })
        assertEquals(listOf("GS01" to "人文经典与文化传承", "GS02" to "通识-综合素养类"), affs.map { it.code to it.name })

        val optoCourse = cn.edu.usst.jwgl.data.model.SelectionCourse(
            courseId = "12004511", courseUniqueId = "K1", courseName = "嵌入式系统",
            credit = 3.0, hours = "48", categoryCode = "01", courseTypeName = "专业课程",
            selectedCount = 10, collegeName = "光电信息与计算机工程学院", attribution = ""
        )
        val missingCollegeCourse = cn.edu.usst.jwgl.data.model.SelectionCourse(
            courseId = "15004980", courseUniqueId = "K2", courseName = "交互综合英语",
            credit = 1.0, hours = "16", categoryCode = "10", courseTypeName = "通识-英语类",
            selectedCount = 20, collegeName = "", attribution = "通识-英语类"
        )
        val foreignClass = listOf(
            TeachingClass("J1", "D1", "C1", "01", "乔老师", "周一1-2节", "一教", "军工路", 40, 20, 20, 1.0, "外语学院", "中文")
        )

        val collegeCriteria = cn.edu.usst.jwgl.data.model.SelectionFilterCriteria(college = "光电信息与计算机工程")
        assertTrue(collegeCriteria.matchesCourse(optoCourse, null))
        assertFalse(collegeCriteria.matchesCourse(missingCollegeCourse, foreignClass))

        val attrCriteria = cn.edu.usst.jwgl.data.model.SelectionFilterCriteria(attribution = "通识-英语类")
        assertFalse(attrCriteria.matchesCourse(optoCourse, null))
        assertTrue(attrCriteria.matchesCourse(missingCollegeCourse, foreignClass))
    }

    @Test
    fun `PE course matches military-pe 02 instead of 01 and overrides stale categoryNodeId in saved plans`() {
        val rules = loadTestRules()
        val jt01 = CreditCategory(id = "NODE_JT01", name = "通识-军体类01", earned = 2.0, required = 2.5, passed = false)
        val jt02 = CreditCategory(id = "NODE_JT02", name = "通识-军体类02", earned = 2.0, required = 4.0, passed = false)
        val milTheory = AcademicCourse(
            name = "军事理论", code = "30000010", credits = 2.0,
            status = "passed", categoryId = "NODE_JT01", categoryName = "通识-军体类01"
        )
        val milSkill = AcademicCourse(
            name = "军事技能", code = "30000020", credits = 0.5,
            status = "notStarted", categoryId = "NODE_JT01", categoryName = "通识-军体类01"
        )
        val pe3 = AcademicCourse(
            name = "大学体育(3)", code = "31100030", credits = 1.0,
            status = "inProgress", categoryId = "NODE_JT02", categoryName = "通识-军体类02"
        )
        val pe4 = AcademicCourse(
            name = "大学体育(4)", code = "31100040", credits = 1.0,
            status = "notStarted", categoryId = "NODE_JT02", categoryName = "通识-军体类02"
        )
        val bundle = CachedFullPlanBundle(
            progress = AcademicProgress(
                categories = listOf(
                    CreditCategory(
                        id = "ROOT_GEN", name = "通识教育必修",
                        earned = 4.0, required = 6.5, passed = false,
                        children = listOf(jt01, jt02)
                    )
                ),
                coursesByCategory = mapOf(
                    "NODE_JT01" to listOf(milTheory, milSkill),
                    "NODE_JT02" to listOf(pe3, pe4)
                )
            ),
            flatCourses = listOf(milTheory, milSkill, pe3, pe4),
            updatedAt = 0L
        )

        // 1. 即使 NODE_JT01 排在前面且旧方案里存了错误的 categoryNodeId="NODE_JT01"，羽毛球（体育分项）也必须纠正归入 NODE_JT02
        val savedPlan = SandboxPlan(
            name = "旧方案",
            semesterCode = "2026-2027-2",
            entries = mutableListOf(
                SandboxEntry(
                    id = "pe_badminton",
                    kcmc = "羽毛球",
                    kcdm = "31100999",
                    kclx = "专业课程",
                    xf = 1.0,
                    xy = "体育教学部",
                    categoryNodeId = "NODE_JT01",
                    categoryId = "05",
                    actionType = EntryActionType.ADD
                )
            )
        )
        val progress = SandboxRuleEngine.computeModuleGapProgress(savedPlan, bundle, rules = rules)
        val jt01Prog = progress.first { it.category.id == "NODE_JT01" }
        val jt02Prog = progress.first { it.category.id == "NODE_JT02" }
        assertEquals(0.0, jt01Prog.sandboxAddedCredits, 0.01)
        assertEquals(0.5, jt01Prog.remainingGapCredits, 0.01)
        assertFalse(jt01Prog.isOverSelected)
        assertEquals(1.0, jt02Prog.sandboxAddedCredits, 0.01)
        assertEquals(0.0, jt02Prog.remainingGapCredits, 0.01)
        assertTrue(jt02Prog.isSatisfied)

        // 2. coursesByCategory 与 flatCourses 为空时的兜底匹配：体育 -> 02，军事 -> 01
        val emptyLeaves = listOf(jt01, jt02)
        assertEquals(
            "NODE_JT02",
            SandboxRuleEngine.matchGapModuleForCourse(
                kcdm = "31100999", kcmc = "乒乓球", subModule = "通识-军体类",
                academicCourses = emptyList(), leafCategories = emptyLeaves, rules = rules
            )?.id
        )
        assertEquals(
            "NODE_JT01",
            SandboxRuleEngine.matchGapModuleForCourse(
                kcdm = "30000010", kcmc = "军事理论", subModule = "通识-军体类",
                academicCourses = emptyList(), leafCategories = emptyLeaves, rules = rules
            )?.id
        )

        // 3. 若 军体类02 已修满(passed=true)，仅剩 军体类01 未完成，带旧 categoryNodeId="NODE_JT01" 的体育课也不得回落到 军体类01
        val jt02Passed = jt02.copy(earned = 4.0, passed = true)
        val bundlePePassed = CachedFullPlanBundle(
            progress = AcademicProgress(
                categories = listOf(
                    CreditCategory(
                        id = "ROOT_GEN", name = "通识教育必修",
                        earned = 6.0, required = 6.5, passed = false,
                        children = listOf(jt01, jt02Passed)
                    )
                ),
                coursesByCategory = mapOf(
                    "NODE_JT01" to listOf(milTheory, milSkill),
                    "NODE_JT02" to listOf(pe3, pe4)
                )
            ),
            flatCourses = listOf(milTheory, milSkill, pe3, pe4),
            updatedAt = 0L
        )
        val progressPePassed = SandboxRuleEngine.computeModuleGapProgress(savedPlan, bundlePePassed, rules = rules)
        val jt01Only = progressPePassed.first { it.category.id == "NODE_JT01" }
        assertEquals(0.0, jt01Only.sandboxAddedCredits, 0.01)
        assertEquals(0.5, jt01Only.remainingGapCredits, 0.01)
        assertFalse(jt01Only.isOverSelected)

        // 4. resolveCategoryForGapModule：02->体育，01->通识，未编号通识-军体类->体育
        assertEquals(
            SandboxCourseCategory.PHYSICAL_EDUCATION,
            SandboxRuleEngine.resolveCategoryForGapModule("NODE_JT02", "通识-军体类02", "通识-军体类02", bundle, rules)
        )
        assertEquals(
            SandboxCourseCategory.GENERAL_EDUCATION,
            SandboxRuleEngine.resolveCategoryForGapModule("NODE_JT01", "通识-军体类01", "通识-军体类01", bundle, rules)
        )
        assertEquals(
            SandboxCourseCategory.PHYSICAL_EDUCATION,
            SandboxRuleEngine.resolveCategoryForGapModule("GEN_PE", "通识-军体类", "通识-军体类", null, rules)
        )

        // 5. findGapForModuleName：体育分项命中 02 而非 01，军事命中 01 而非 02
        assertEquals("NODE_JT02", SandboxRuleEngine.findGapForModuleName("体育分项", progress)?.category?.id)
        assertEquals("NODE_JT01", SandboxRuleEngine.findGapForModuleName("军事理论", progress)?.category?.id)
    }

    private fun makeMergedCourse(
        kcdm: String,
        kcmc: String,
        bjmc: String,
        lsmc: String,
        zj: Int,
        jc: Int,
        jccd: Int,
        jsdd: String,
        xy: String = "学院"
    ): MergedSchoolCourse {
        val item = LappCourseItem(
            bjdm = bjmc, bjmc = bjmc, kcdm = kcdm, kcmc = kcmc,
            lsmc = lsmc, zj = zj, jc = jc, jccd = jccd, jsdd = jsdd,
            qsz = 1, jsz = 16, xf = "3.0", xy = xy
        )
        return MergedSchoolCourse(
            classKey = bjmc, kcmc = kcmc, kcdm = kcdm, kclx = "必修", xf = "3.0",
            xs = "3", xy = xy, lsmc = lsmc, lsgh = "", lszc = "",
            bjmc = bjmc, bjdm = bjmc, xn = "2026-2027", xq = "2",
            slots = listOf(
                CourseTimeSlot(
                    zj = zj, jc = jc, jccd = jccd,
                    classTimeBegin = "", classTimeEnd = "",
                    jsdd = jsdd, jsbh = "", qsz = 1, jsz = 16, zc = "1-16",
                    weekList = (1..16).toList(), rawItem = item
                )
            ),
            rawItems = listOf(item)
        )
    }
}

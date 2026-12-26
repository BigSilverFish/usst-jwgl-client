package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxRulesConfig
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.remote.SandboxRulesManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SandboxRulesManagerTest {

    private fun readRootSandboxRulesJson(): String {
        val candidates = listOf(
            File("sandbox_rules.json"),
            File("../sandbox_rules.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate root sandbox_rules.json from ${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    private fun makeCourse(kcdm: String, kcmc: String, xf: String): MergedSchoolCourse {
        val item = LappCourseItem(
            bjdm = "(2026-2027-2)-$kcdm-01",
            bjmc = "(2026-2027-2)-$kcdm-01",
            kcdm = kcdm,
            kcmc = kcmc,
            xf = xf,
            lsmc = "测试教师",
            zj = 1,
            jc = 1,
            jccd = 2,
            jsdd = "一教101",
            qsz = 1,
            jsz = 16
        )
        return MergedSchoolCourse(
            classKey = item.bjdm,
            kcmc = kcmc,
            kcdm = kcdm,
            kclx = "必修",
            xf = xf,
            xs = "3",
            xy = "光电信息与计算机工程学院",
            lsmc = "测试教师",
            lsgh = "",
            lszc = "",
            bjmc = item.bjmc,
            bjdm = item.bjdm,
            xn = "2026-2027",
            xq = "2",
            slots = emptyList(),
            rawItems = listOf(item)
        )
    }

    @Test
    fun `root sandbox_rules json deserializes all externalized sections cleanly`() {
        val rules = SandboxRulesManager.parseAndMerge(readRootSandboxRulesJson(), null)

        assertEquals(6, rules.targetSemester?.currentSemesterMaxWeek)
        assertEquals(false, rules.targetSemester?.allowManualSwitch)
        assertEquals(36.0, rules.creditLimit?.defaultMaxCredits ?: 0.0, 0.001)
        assertTrue(rules.campusChoices.orEmpty().contains("军工路校区"))
        assertEquals(4, rules.categoryRules?.peVisibleMaxStudyTerm)
        assertTrue(rules.categoryRules?.retakeClassKeywords.orEmpty().contains("单开重修班"))
        assertEquals(11, rules.categoryRules?.generalSubmodulePresets.orEmpty().size)
        assertTrue(rules.publicTermOverrides?.rules.orEmpty().isNotEmpty())
        assertTrue(rules.englishTracks?.byCategory.orEmpty().containsKey("英语提高班"))
        assertEquals(1, rules.categoryRules?.mergedGeneralModuleAliases.orEmpty().size)
        val alias = rules.categoryRules!!.mergedGeneralModuleAliases!!.first()
        assertEquals("其他", alias.targetLeafKeyword)
        assertEquals(2025, alias.minGrade)
        assertTrue(alias.sourceModules.contains("人文经典与文化传承"))
        assertTrue(alias.sourceModules.contains("全球视野与文明对话"))
        assertTrue(alias.sourceModules.contains("科学探索与持续发展"))
        assertEquals(1, rules.categoryRules?.specialInProgressCourseMappings.orEmpty().size)
        val ethicsMap = rules.categoryRules!!.specialInProgressCourseMappings!!.first()
        assertTrue(ethicsMap.courseCodes.contains("39850000"))
        assertEquals("科学与工程伦理", ethicsMap.targetAffiliation)
        assertEquals(1.0, ethicsMap.defaultCredits, 0.001)
    }

    @Test
    fun `partial remote override merges without wiping baseline categories or english tracks`() {
        val partialOverride = """
            {
              "credit_limit": {
                "special_major_rules": [
                  {
                    "major_codes": ["1501"],
                    "major_names": ["电子信息科学与技术（中外合作）"],
                    "max_credits": null,
                    "note": "中德特定专业豁免"
                  },
                  {
                    "major_codes": ["1502"],
                    "max_credits": 45.0,
                    "note": "特殊高学分上限"
                  }
                ]
              }
            }
        """.trimIndent()

        val merged = SandboxRulesManager.parseAndMerge(readRootSandboxRulesJson(), partialOverride)
        assertEquals(36.0, merged.creditLimit?.defaultMaxCredits ?: 0.0, 0.001)
        assertEquals(2, merged.creditLimit?.specialMajorRules.orEmpty().size)
        assertNull(merged.creditLimit?.specialMajorRules!![0].maxCredits)
        assertEquals(45.0, merged.creditLimit?.specialMajorRules!![1].maxCredits ?: 0.0, 0.001)
        assertEquals(6, merged.targetSemester?.currentSemesterMaxWeek)
        assertEquals(11, merged.categoryRules?.generalSubmodulePresets.orEmpty().size)
        assertTrue(merged.englishTracks?.byCategory.orEmpty().isNotEmpty())
    }

    @Test
    fun `student profile extracts major code and clean name accurately`() {
        val p1 = StudentProfile(major = "计算机科学与技术(1208)")
        assertEquals("1208", p1.extractMajorCode())
        assertEquals("计算机科学与技术", p1.cleanMajorName())

        val p2 = StudentProfile(major = "机械设计制造及其自动化（1501）")
        assertEquals("1501", p2.extractMajorCode())
        assertEquals("机械设计制造及其自动化", p2.cleanMajorName())
    }

    @Test
    fun `resolveAutoTargetSemester locks weeks 1 to 6 current and weeks 7 to 20 next`() {
        val rules = SandboxRulesManager.parseAndMerge(readRootSandboxRulesJson(), null)
        val curSem = Pair("2026", "3") // 2026-2027-1

        val w1 = SandboxRuleEngine.resolveAutoTargetSemester(1, curSem, rules)
        assertEquals(Triple("2026", "3", false), w1)

        val w6 = SandboxRuleEngine.resolveAutoTargetSemester(6, curSem, rules)
        assertEquals(Triple("2026", "3", false), w6)

        val w7 = SandboxRuleEngine.resolveAutoTargetSemester(7, curSem, rules)
        assertEquals(Triple("2026", "12", true), w7)

        val w20 = SandboxRuleEngine.resolveAutoTargetSemester(20, curSem, rules)
        assertEquals(Triple("2026", "12", true), w20)
    }

    @Test
    fun `credit limit enforces 36 default and matches special major codes without broad college exemption`() {
        val partialOverride = """
            {
              "credit_limit": {
                "special_major_rules": [
                  { "major_codes": ["1501"], "max_credits": null, "note": "特殊合作专业豁免" },
                  { "major_codes": ["1502"], "max_credits": 45.0, "note": "高上限专业" }
                ]
              }
            }
        """.trimIndent()
        val rules: SandboxRulesConfig = SandboxRulesManager.parseAndMerge(readRootSandboxRulesJson(), partialOverride)

        val base32Plan = SandboxPlan(
            id = "p1",
            name = "主选",
            semesterCode = "2026-2027-2",
            entries = mutableListOf(
                SandboxEntry(id = "e1", kcmc = "已选汇总课", kcdm = "10000001", xf = 32.0)
            )
        )
        val cand2Credits = makeCourse("10000002", "普通选修", "2.0") // projected = 34.0
        val cand5Credits = makeCourse("10000003", "核心必修", "5.0") // projected = 37.0
        val cand10Credits = makeCourse("10000004", "联合大课", "10.0") // projected = 42.0
        val cand14Credits = makeCourse("10000005", "超重模块", "14.0") // projected = 46.0

        // 1. 普通专业 (1208) 34分不警告，37分触发36.0上限警告
        val csProfile = StudentProfile(college = "光电信息与计算机工程学院", major = "计算机科学与技术(1208)")
        val cs34 = SandboxRuleEngine.auditCandidateCourse(cand2Credits, base32Plan, csProfile, "军工路校区", 6, rules, studentMajorCode = "1208")
        assertFalse(cs34.warnings.any { it.code == "CREDIT_LIMIT" })
        val cs37 = SandboxRuleEngine.auditCandidateCourse(cand5Credits, base32Plan, csProfile, "军工路校区", 6, rules, studentMajorCode = "1208")
        val csWarn = cs37.warnings.firstOrNull { it.code == "CREDIT_LIMIT" }
        assertTrue(csWarn != null && csWarn.message.contains("36.0"))

        // 2. 同为中德学院但不属于 1501/1502 豁免名单的专业 (1509) 仍受 36 分约束
        val nonExemptSino = StudentProfile(college = "中德学院", major = "国际经济与贸易(1509)")
        val nonExemptAudit = SandboxRuleEngine.auditCandidateCourse(cand5Credits, base32Plan, nonExemptSino, "军工路校区", 6, rules)
        assertTrue(nonExemptAudit.warnings.any { it.code == "CREDIT_LIMIT" })

        // 3. 精确命中豁免专业代码 1501 -> 42分完全不警告
        val exemptSino = StudentProfile(college = "中德学院", major = "电子信息科学与技术(1501)")
        val exemptAudit = SandboxRuleEngine.auditCandidateCourse(cand10Credits, base32Plan, exemptSino, "军工路校区", 6, rules)
        assertFalse(exemptAudit.warnings.any { it.code == "CREDIT_LIMIT" })

        // 4. 精确命中自定义上限专业 1502 (45.0) -> 42分通过，46分警告
        val cap45Profile = StudentProfile(college = "中德学院", major = "机械设计制造及其自动化(1502)")
        val cap45Pass = SandboxRuleEngine.auditCandidateCourse(cand10Credits, base32Plan, cap45Profile, "军工路校区", 6, rules)
        assertFalse(cap45Pass.warnings.any { it.code == "CREDIT_LIMIT" })
        val cap45Warn = SandboxRuleEngine.auditCandidateCourse(cand14Credits, base32Plan, cap45Profile, "军工路校区", 6, rules)
        assertTrue(cap45Warn.warnings.any { it.code == "CREDIT_LIMIT" && it.message.contains("45.0") })
    }

    @Test
    fun `root sandbox_rules json parses staggered selection windows and preserves baseline on partial override`() {
        val merged: SandboxRulesConfig = SandboxRulesManager.parseAndMerge(
            readRootSandboxRulesJson(),
            """{ "credit_limit": { "default_max_credits": 38.0 } }"""
        )
        val windows = merged.selectionWindows.orEmpty()
        assertEquals(3, windows.size)
        assertEquals("<=2023", windows[0].gradeStartTimes.keys.first())
        assertEquals("2026-12-21 12:30", windows[0].gradeStartTimes["<=2023"])
        assertEquals("2026-12-22 12:30", windows[1].gradeStartTimes["2024"])
        assertEquals("2026-12-23 12:30", windows[2].startTime)
    }
}

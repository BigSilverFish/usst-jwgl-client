package cn.edu.usst.jwgl.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class PostgradStatsManagerTest {

    private fun loadRootJson(): String {
        val candidates = listOf(
            File("postgrad_exempt_stats.json"),
            File("../postgrad_exempt_stats.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate postgrad_exempt_stats.json from ${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun parseRootJson_validatesCountsMerged1109AndSingleCohortMajors() {
        val stats = PostgradStatsManager.parse(loadRootJson())
        assertNotNull(stats)
        stats!!

        assertEquals(202701, stats.dataVersion)
        assertEquals(2027, stats.latestCohort)
        assertEquals("27届", stats.latestCohortShortLabel)
        assertEquals("26届", stats.previousCohortShortLabel)
        assertEquals(67, stats.majors.size)

        val school27 = stats.latestSchoolTotal!!
        val school26 = stats.previousSchoolTotal!!
        assertEquals(518, school27.exempt)
        assertEquals(3882, school27.students)
        assertEquals(400, school26.exempt)
        assertEquals(3888, school26.students)

        // Merged 1109 four directions
        val ep = stats.majors["1109"]!!
        assertEquals(2, ep.records.size)
        assertEquals(48, ep.latestRecord!!.exempt)
        assertEquals(255, ep.latestRecord!!.students)
        assertEquals(18.8235, ep.latestRatePct, 0.01)
        assertEquals(29, ep.previousRecord!!.exempt)
        assertEquals(243, ep.previousRecord!!.students)
        assertEquals(11.9341, ep.previousRatePct!!, 0.01)

        // New majors without 2026 cohort
        val es = stats.majors["1206"]!!
        assertEquals(1, es.records.size)
        assertNull(es.previousRecord)
        assertNull(es.diffPp)

        val pkg = stats.majors["2041"]!!
        assertEquals(1, pkg.records.size)
        assertEquals(0.0, pkg.latestRatePct, 0.001)
    }

    @Test
    fun findMajor_matchesByCodeSuffixAndCollegeNameAndRejectsFreshmanBroad() {
        val stats = PostgradStatsManager.parse(loadRootJson())!!

        // 1. Exact 4-digit ZYH_ID
        val byCode = stats.findMajor("1208", "", "")
        assertEquals("1208", byCode?.first)

        // 2. Trailing code inside majorName
        val bySuffix = stats.findMajor("", "光电信息与计算机工程学院", "计算机科学与技术(1208)")
        assertEquals("1208", bySuffix?.first)

        // 3. Disambiguate same major across colleges
        val me = stats.findMajor("", "机械工程学院", "机械设计制造及其自动化")
        val sbc = stats.findMajor("", "中英国际学院", "机械设计制造及其自动化(中英合作)")
        val cd = stats.findMajor("", "中德国际学院", "机械设计制造及其自动化(中德合作)")
        assertEquals("1401", me?.first)
        assertEquals("2402", sbc?.first)
        assertEquals("2302", cd?.first)

        // 4. Freshman broad category should not match any major
        val freshman = stats.findMajor("", "基础学院", "工科试验班(智能化制造类)")
        assertNull(freshman)
    }

    @Test
    fun pickEffective_preventsVersionDowngrade() {
        val baseline = PostgradStatsManager.parse(loadRootJson())!!
        val older = baseline.copy(dataVersion = baseline.dataVersion - 1)
        val same = baseline.copy(dataVersion = baseline.dataVersion)
        val newer = baseline.copy(dataVersion = baseline.dataVersion + 1, latestCohort = 2028)

        assertEquals(baseline.dataVersion, PostgradStatsManager.pickEffective(baseline, null).dataVersion)
        assertEquals(baseline.dataVersion, PostgradStatsManager.pickEffective(baseline, older).dataVersion)
        assertEquals(baseline.dataVersion, PostgradStatsManager.pickEffective(baseline, same).dataVersion)
        assertEquals(newer.dataVersion, PostgradStatsManager.pickEffective(baseline, newer).dataVersion)
        assertEquals(2028, PostgradStatsManager.pickEffective(baseline, newer).latestCohort)
    }
}

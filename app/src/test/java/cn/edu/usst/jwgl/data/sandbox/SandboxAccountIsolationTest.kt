package cn.edu.usst.jwgl.data.sandbox

import cn.edu.usst.jwgl.data.local.SandboxPlanManager
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.network.CourseSelectionService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxAccountIsolationTest {

    @After
    fun tearDown() {
        CourseSelectionService.clearClassesCache()
    }

    @Test
    fun `formatAccountPrefix isolates distinct accounts and falls back on blank`() {
        val prefixA = SandboxPlanManager.formatAccountPrefix("24350101")
        val prefixB = SandboxPlanManager.formatAccountPrefix(" 23350999 ")

        assertEquals("24350101_", prefixA)
        assertEquals("23350999_", prefixB)
        assertNotEquals(prefixA, prefixB)

        assertEquals("default_", SandboxPlanManager.formatAccountPrefix(""))
        assertEquals("default_", SandboxPlanManager.formatAccountPrefix("   "))
        assertEquals("default_", SandboxPlanManager.formatAccountPrefix(null))
    }

    @Test
    fun `clearClassesCache removes cached sections on account switch`() {
        val courseId = "12080010"
        val classes = listOf(
            TeachingClass(
                jxbId = "JXB_001",
                doJxbId = "DO_001",
                className = "(2026-2027-2)-12080010-01",
                teacherInfo = "10001/张老师/教授",
                scheduleTime = "周一1-2节{1-16周}",
                location = "一教101",
                campus = "军工路516号(本部)",
                capacity = 60,
                selectedCount = 20,
                remainingCapacity = 40,
                credit = 3.0,
                collegeName = "光电信息与计算机工程学院",
                teachingMode = "中文教学"
            )
        )

        CourseSelectionService.cacheClasses(courseId, classes)
        assertNotNull(CourseSelectionService.getCachedClasses(courseId))
        assertEquals(1, CourseSelectionService.getCachedClasses(courseId)?.size)

        CourseSelectionService.clearClassesCache()
        assertNull(CourseSelectionService.getCachedClasses(courseId))
    }

    @Test
    fun `reconcilePresetEntries clears stale presets only when authoritative empty is confirmed`() {
        val stalePreset = SandboxEntry(
            id = "p1",
            jxbId = "JXB_OLD_PRESET",
            kcdm = "11000010",
            kcmc = "模拟电子技术",
            actionType = EntryActionType.PRESET_KEEP
        )
        val userAdd = SandboxEntry(
            id = "a1",
            jxbId = "JXB_USER_ADD",
            kcdm = "12080020",
            kcmc = "分布式计算",
            actionType = EntryActionType.ADD
        )
        val userSwitch = SandboxEntry(
            id = "s1",
            jxbId = "JXB_USER_SWITCH",
            kcdm = "12080030",
            kcmc = "算法设计与分析",
            actionType = EntryActionType.SWITCH
        )
        val entries = mutableListOf(stalePreset, userAdd, userSwitch)

        // 断网/失败时不清理现有预置底图
        val skipped = SandboxPlanManager.reconcilePresetEntries(entries, emptyList(), allowClearAll = false)
        assertFalse(skipped)
        assertEquals(3, entries.size)

        // 在线确认本账号官方预置为 0 门时，清除残留旧底图，但保留用户自己的预选/换班条目
        val cleared = SandboxPlanManager.reconcilePresetEntries(entries, emptyList(), allowClearAll = true)
        assertTrue(cleared)
        assertEquals(listOf("a1", "s1"), entries.map { it.id })
    }
}

package cn.edu.usst.jwgl.ui.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DayColumnOverlapTest {

    private data class Slot(
        val id: String,
        val start: Int,
        val step: Int
    )

    @Test
    fun `empty list returns empty placements`() {
        val placements = computeOverlapColumns(
            items = emptyList<Slot>(),
            startNodeOf = { it.start },
            stepOf = { it.step },
            tieBreakerOf = { it.id }
        )
        assertTrue(placements.isEmpty())
    }

    @Test
    fun `non overlapping slots each occupy full column`() {
        val slots = listOf(
            Slot("A", start = 1, step = 2),
            Slot("B", start = 3, step = 2),
            Slot("C", start = 6, step = 3)
        )
        val placements = computeOverlapColumns(
            items = slots,
            startNodeOf = { it.start },
            stepOf = { it.step },
            tieBreakerOf = { it.id }
        )
        assertEquals(3, placements.size)
        for (p in placements) {
            assertEquals(0, p.colIndex)
            assertEquals(1, p.totalCols)
        }
    }

    @Test
    fun `two overlapping slots split into two distinct columns`() {
        val slots = listOf(
            Slot("A", start = 1, step = 3),
            Slot("B", start = 2, step = 2)
        )
        val placements = computeOverlapColumns(
            items = slots,
            startNodeOf = { it.start },
            stepOf = { it.step },
            tieBreakerOf = { it.id }
        )
        assertEquals(2, placements.size)
        assertTrue(placements.all { it.totalCols == 2 })
        assertEquals(setOf(0, 1), placements.map { it.colIndex }.toSet())
    }

    @Test
    fun `three course chain reuses column zero for non overlapping tail`() {
        val slots = listOf(
            Slot("A", start = 1, step = 2), // 1..2
            Slot("B", start = 2, step = 3), // 2..4
            Slot("C", start = 3, step = 3)  // 3..5
        )
        val byId = computeOverlapColumns(
            items = slots,
            startNodeOf = { it.start },
            stepOf = { it.step },
            tieBreakerOf = { it.id }
        ).associateBy { it.item.id }

        assertEquals(2, byId.getValue("A").totalCols)
        assertEquals(2, byId.getValue("B").totalCols)
        assertEquals(2, byId.getValue("C").totalCols)
        assertEquals(0, byId.getValue("A").colIndex)
        assertEquals(1, byId.getValue("B").colIndex)
        assertEquals(0, byId.getValue("C").colIndex)
    }
}

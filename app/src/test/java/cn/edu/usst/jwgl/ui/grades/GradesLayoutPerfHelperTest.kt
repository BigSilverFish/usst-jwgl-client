package cn.edu.usst.jwgl.ui.grades

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GradesLayoutPerfHelperTest {

    @Test
    fun shouldRebuildLayoutManager_skipsWhenConfigUnchangedAndAttached() {
        assertTrue(GradesLayoutPerfHelper.shouldRebuildLayoutManager(-1, 1, null, true, false))
        assertTrue(GradesLayoutPerfHelper.shouldRebuildLayoutManager(1, 1, true, true, false))
        assertFalse(GradesLayoutPerfHelper.shouldRebuildLayoutManager(1, 1, true, true, true))
        assertTrue(GradesLayoutPerfHelper.shouldRebuildLayoutManager(1, 2, true, true, true))
        assertTrue(GradesLayoutPerfHelper.shouldRebuildLayoutManager(1, 1, true, false, true))
    }

    @Test
    fun spanSizeForPosition_givesFullSpanToHeaderAndFooterOnlyInConcatMode() {
        // totalCount = 1 (header) + 4 (courses) + 1 (footer) = 6
        assertEquals(2, GradesLayoutPerfHelper.spanSizeForPosition(0, 6, 2, hasHeaderAndFooter = true))
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(1, 6, 2, hasHeaderAndFooter = true))
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(4, 6, 2, hasHeaderAndFooter = true))
        assertEquals(2, GradesLayoutPerfHelper.spanSizeForPosition(5, 6, 2, hasHeaderAndFooter = true))

        // Tablet landscape (no header/footer) always spans 1
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(0, 4, 2, hasHeaderAndFooter = false))
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(3, 4, 2, hasHeaderAndFooter = false))
    }

    @Test
    fun gridColumnForPosition_skipsHeaderFooterAndOffsetsBodyColumns() {
        // Portrait concat mode with 2 columns: pos 0 = header (-1), pos 1..4 = body, pos 5 = footer (-1)
        assertEquals(-1, GradesLayoutPerfHelper.gridColumnForPosition(0, 6, 2, hasHeaderAndFooter = true))
        assertEquals(0, GradesLayoutPerfHelper.gridColumnForPosition(1, 6, 2, hasHeaderAndFooter = true))
        assertEquals(1, GradesLayoutPerfHelper.gridColumnForPosition(2, 6, 2, hasHeaderAndFooter = true))
        assertEquals(0, GradesLayoutPerfHelper.gridColumnForPosition(3, 6, 2, hasHeaderAndFooter = true))
        assertEquals(-1, GradesLayoutPerfHelper.gridColumnForPosition(5, 6, 2, hasHeaderAndFooter = true))

        // Landscape mode (no header/footer)
        assertEquals(0, GradesLayoutPerfHelper.gridColumnForPosition(0, 4, 2, hasHeaderAndFooter = false))
        assertEquals(1, GradesLayoutPerfHelper.gridColumnForPosition(1, 4, 2, hasHeaderAndFooter = false))
    }
}

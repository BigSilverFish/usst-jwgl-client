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
    fun spanSizeForPosition_givesFullSpanOnlyToHeaderInPortraitMode() {
        // Portrait mode: pos 0 = header, pos 1..4 = courses (no footer watermark)
        assertEquals(2, GradesLayoutPerfHelper.spanSizeForPosition(0, 2, hasHeader = true))
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(1, 2, hasHeader = true))
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(4, 2, hasHeader = true))

        // Tablet landscape (no header) always spans 1
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(0, 2, hasHeader = false))
        assertEquals(1, GradesLayoutPerfHelper.spanSizeForPosition(3, 2, hasHeader = false))
    }

    @Test
    fun gridColumnForPosition_skipsHeaderAndOffsetsBodyColumns() {
        // Portrait mode with 2 columns: pos 0 = header (-1), pos 1..4 = body columns
        assertEquals(-1, GradesLayoutPerfHelper.gridColumnForPosition(0, 2, hasHeader = true))
        assertEquals(0, GradesLayoutPerfHelper.gridColumnForPosition(1, 2, hasHeader = true))
        assertEquals(1, GradesLayoutPerfHelper.gridColumnForPosition(2, 2, hasHeader = true))
        assertEquals(0, GradesLayoutPerfHelper.gridColumnForPosition(3, 2, hasHeader = true))
        assertEquals(1, GradesLayoutPerfHelper.gridColumnForPosition(4, 2, hasHeader = true))

        // Landscape mode (no header)
        assertEquals(0, GradesLayoutPerfHelper.gridColumnForPosition(0, 2, hasHeader = false))
        assertEquals(1, GradesLayoutPerfHelper.gridColumnForPosition(1, 2, hasHeader = false))
    }
}

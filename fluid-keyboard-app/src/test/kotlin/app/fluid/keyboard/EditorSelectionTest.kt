package app.fluid.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSelectionTest {
    @Test
    fun selectedRangeIsRecognized() {
        assertTrue(EditorSelection.hasSelection(2, 7))
        assertTrue(EditorSelection.hasSelection(7, 2))
    }

    @Test
    fun collapsedOrUnknownRangeIsNotASelection() {
        assertFalse(EditorSelection.hasSelection(4, 4))
        assertFalse(EditorSelection.hasSelection(-1, -1))
        assertFalse(EditorSelection.hasSelection(4, -1))
    }
}

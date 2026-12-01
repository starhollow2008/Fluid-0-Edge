package app.fluid.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun wordAtCursorSelectsWholeWord() {
        assertEquals(-1 to 2, EditorWordSelection.range("one t", "wo three"))
        assertEquals(0 to 5, EditorWordSelection.range("", "hello world"))
        assertEquals(-5 to 0, EditorWordSelection.range("hello", " world"))
    }

    @Test
    fun wordSelectionDoesNotCrossWhitespaceOrPunctuation() {
        assertEquals(0 to 4, EditorWordSelection.range(" ", "word! next"))
        assertNull(EditorWordSelection.range(" ", " "))
    }

    @Test
    fun apostrophesAndUnderscoresStayInsideWords() {
        assertEquals(-3 to 2, EditorWordSelection.range("don", "'t stop"))
        assertEquals(-2 to 4, EditorWordSelection.range("my", "_var next"))
    }
}

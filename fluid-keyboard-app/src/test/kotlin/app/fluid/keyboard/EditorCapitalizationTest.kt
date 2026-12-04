package app.fluid.keyboard

import android.text.InputType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorCapitalizationTest {
    @Test
    fun `sentence mode shifts at sentence boundaries but not after ordinary spaces`() {
        val flags = EditorCapitalization.flags(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        )
        assertTrue(EditorCapitalization.shouldShift(flags, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertFalse(EditorCapitalization.shouldShift(flags, 0))
    }

    @Test
    fun `sentence mode accepts OEM cursor caps responses using the word flag`() {
        val flags = EditorCapitalization.flags(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        )
        // Some Android editor implementations report CAP_WORDS at a sentence boundary.
        assertTrue(EditorCapitalization.shouldShift(flags, InputType.TYPE_TEXT_FLAG_CAP_WORDS))
    }

    @Test
    fun `word mode follows the editor cursor caps mode`() {
        val flags = EditorCapitalization.flags(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
        )
        assertTrue(EditorCapitalization.shouldShift(flags, InputType.TYPE_TEXT_FLAG_CAP_WORDS))
        assertFalse(EditorCapitalization.shouldShift(flags, 0))
    }

    @Test
    fun `character mode stays shifted while editors without caps flags do not`() {
        val allCaps = EditorCapitalization.flags(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS,
        )
        assertTrue(EditorCapitalization.shouldShift(allCaps, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS))
        assertFalse(EditorCapitalization.shouldShift(EditorCapitalization.flags(InputType.TYPE_CLASS_TEXT), 0))
    }
}

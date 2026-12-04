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
        assertFalse(
            "An OEM CAP_WORDS response must not capitalize after an ordinary space in sentence mode",
            EditorCapitalization.shouldShift(flags, InputType.TYPE_TEXT_FLAG_CAP_WORDS, false),
        )
    }

    @Test
    fun `sentence mode ignores OEM word flags unless a local sentence boundary is pending`() {
        val flags = EditorCapitalization.flags(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        )
        // Some OEM editors return CAP_WORDS even after ordinary spaces. Only our locally
        // observed sentence boundary may override that response.
        assertFalse(EditorCapitalization.shouldShift(flags, InputType.TYPE_TEXT_FLAG_CAP_WORDS))
        assertTrue(EditorCapitalization.shouldShift(flags, 0, sentenceStartPending = true))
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
        assertTrue(EditorCapitalization.shouldShift(allCaps, 0))
        assertFalse(EditorCapitalization.shouldShift(EditorCapitalization.flags(InputType.TYPE_CLASS_TEXT), 0))
    }
}

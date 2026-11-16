package app.fluid.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPrivacyPolicyTest {
    @Test
    fun `ordinary text editor is not marked sensitive`() {
        assertFalse(
            EditorPrivacyPolicy.isSensitive(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                EditorInfo.IME_ACTION_DONE,
            ),
        )
    }

    @Test
    fun `password variants are sensitive regardless of personalized learning flag`() {
        val passwordVariations = listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )
        passwordVariations.forEach { variation ->
            assertTrue(
                EditorPrivacyPolicy.isSensitive(
                    InputType.TYPE_CLASS_TEXT or variation,
                    EditorInfo.IME_ACTION_DONE,
                ),
            )
        }
        assertTrue(
            EditorPrivacyPolicy.isSensitive(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                EditorInfo.IME_ACTION_DONE,
            ),
        )
    }

    @Test
    fun `editor can explicitly disable personalized learning without password variation`() {
        assertTrue(
            EditorPrivacyPolicy.isSensitive(
                InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            ),
        )
    }

    @Test
    fun `non password numeric and phone fields are not automatically sensitive`() {
        assertFalse(
            EditorPrivacyPolicy.isSensitive(
                InputType.TYPE_CLASS_NUMBER,
                EditorInfo.IME_ACTION_DONE,
            ),
        )
        assertFalse(
            EditorPrivacyPolicy.isSensitive(
                InputType.TYPE_CLASS_PHONE,
                EditorInfo.IME_ACTION_DONE,
            ),
        )
    }
}

package app.fluid.keyboard

import android.view.textservice.SuggestionsInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryLearningPolicyTest {
    @Test
    fun `only dictionary-confirmed words may enter personal learning`() {
        assertTrue(
            DictionaryLearningPolicy.isInDictionary(
                SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY,
            ),
        )
        assertFalse(DictionaryLearningPolicy.isInDictionary(0))
        assertFalse(
            DictionaryLearningPolicy.isInDictionary(
                SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO,
            ),
        )
    }
}

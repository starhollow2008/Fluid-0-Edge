package app.fluid.keyboard

import android.view.textservice.SuggestionsInfo

/** Only accept words explicitly recognized by the active Android spell-checker dictionary. */
internal object DictionaryLearningPolicy {
    fun isInDictionary(attributes: Int): Boolean =
        attributes and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0
}

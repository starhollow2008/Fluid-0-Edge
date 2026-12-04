package app.fluid.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSuggestionEngineTest {
    private val engine = LocalSuggestionEngine()

    private fun learned(word: String, frequency: Int) = LearnedWord(
        word = word,
        frequency = frequency,
        updatedAtEpochMillis = 1L,
    )

    @Test
    fun `english prefix returns bounded local completions`() {
        val suggestions = engine.suggest(
            composing = "hel",
            previousWord = null,
            localeTag = "en_US",
        )

        assertEquals(
            listOf("hello", "help"),
            suggestions.map(KeyboardSuggestion::text),
        )
        assertTrue(suggestions.all { it.kind == SuggestionKind.COMPLETION })
        assertTrue(suggestions.size <= 3)
    }

    @Test
    fun `spanish prefix returns accented local completions`() {
        val suggestions = engine.suggest(
            composing = "buen",
            previousWord = null,
            localeTag = "es_ES",
        )

        assertEquals(listOf("bueno", "buenas", "buenos"), suggestions.map(KeyboardSuggestion::text))
    }

    @Test
    fun `english next word candidates use only the last session word`() {
        val suggestions = engine.suggest(
            composing = "",
            previousWord = "I",
            localeTag = "en-US",
        )

        assertEquals(
            listOf("am", "have", "want"),
            suggestions.map(KeyboardSuggestion::text),
        )
        assertTrue(suggestions.all { it.kind == SuggestionKind.NEXT_WORD })
    }

    @Test
    fun `spanish next word candidates follow selected language`() {
        val suggestions = engine.suggest(
            composing = "",
            previousWord = "yo",
            localeTag = "es-ES",
        )

        assertEquals(
            listOf("soy", "tengo", "quiero"),
            suggestions.map(KeyboardSuggestion::text),
        )
    }

    @Test
    fun `learned vocabulary contributes only when personalization is enabled`() {
        val learned = listOf(learned("fluid", 50), learned("fluent", 2))
        val enabled = engine.suggest(
            composing = "flu",
            previousWord = null,
            localeTag = "en-US",
            learnedWords = learned,
            personalizationEnabled = true,
        )
        val disabled = engine.suggest(
            composing = "flu",
            previousWord = null,
            localeTag = "en-US",
            learnedWords = learned,
            personalizationEnabled = false,
        )

        assertEquals("fluid", enabled.first().text)
        assertTrue(disabled.none { it.text == "fluent" })
    }

    @Test
    fun `learned word frequency ranks next word suggestions when no phrase is known`() {
        val learned = listOf(learned("foobar", 2), learned("fluid", 30))
        val suggestions = engine.suggest(
            composing = "",
            previousWord = "unmapped",
            localeTag = "en-US",
            learnedWords = learned,
            personalizationEnabled = true,
        )

        assertEquals(listOf("fluid", "foobar"), suggestions.map(KeyboardSuggestion::text))
    }

    @Test
    fun `single transposition is offered as a correction but never applied automatically`() {
        val typed = "teh"
        val suggestions = engine.suggest(
            composing = typed,
            previousWord = null,
            localeTag = "en-US",
        )

        assertEquals("teh", typed)
        assertEquals("the", suggestions.first().text)
        assertEquals(SuggestionKind.CORRECTION, suggestions.first().kind)
    }

    @Test
    fun `sensitive fields suppress all candidates even with personalized words`() {
        val suggestions = engine.suggest(
            composing = "flu",
            previousWord = "i",
            localeTag = "en-US",
            learnedWords = listOf(learned("fluid", 10)),
            personalizationEnabled = true,
            sensitiveEditor = true,
        )

        assertTrue(suggestions.isEmpty())
    }

    @Test
    fun `unknown locale falls back to english without throwing`() {
        val suggestions = engine.suggest(
            composing = "hel",
            previousWord = null,
            localeTag = "fr-FR",
        )

        assertEquals(listOf("hello", "help"), suggestions.map(KeyboardSuggestion::text))
    }

    @Test
    fun `non lexical input does not leak into prediction candidates`() {
        listOf("https://example.com", "user_name", "12345").forEach { value ->
            assertTrue(
                engine.suggest(
                    composing = value,
                    previousWord = null,
                    localeTag = "en-US",
                ).isEmpty(),
            )
        }
    }
}

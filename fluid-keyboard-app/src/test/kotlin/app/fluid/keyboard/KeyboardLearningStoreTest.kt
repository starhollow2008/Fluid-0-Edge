package app.fluid.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardLearningStoreTest {
    private class MemoryPreferences : LearningPreferenceStore {
        override val lock: Any = Any()
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override fun get(key: String): String? = strings[key]
        override fun put(key: String, value: String) {
            strings[key] = value
        }
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun putBoolean(key: String, value: Boolean) {
            booleans[key] = value
        }
    }

    @Test
    fun `learning is disabled by default and cannot store words until enabled`() {
        val store = PreferencesKeyboardLearningStore(MemoryPreferences())
        assertFalse(store.isEnabled())
        assertFalse(store.remember("fluid", sensitiveEditor = false))
        assertTrue(store.list().isEmpty())

        store.setEnabled(true)
        assertTrue(store.remember("fluid", sensitiveEditor = false))
        assertTrue("One-off words must stay pending", store.list().isEmpty())
        assertTrue(store.remember("fluid", sensitiveEditor = false))
        assertEquals(listOf("fluid"), store.list().map(LearnedWord::word))
    }

    @Test
    fun `sensitive editors never add words even when personalization is enabled`() {
        val store = PreferencesKeyboardLearningStore(MemoryPreferences())
        store.setEnabled(true)

        assertFalse(store.remember("password", sensitiveEditor = true))
        assertTrue(store.list().isEmpty())
        assertTrue(store.remember("ordinary", sensitiveEditor = false))
        assertTrue(store.list().isEmpty())
        assertTrue(store.remember("ordinary", sensitiveEditor = false))
        assertFalse(store.remember("secret", sensitiveEditor = true))
        assertEquals(listOf("ordinary"), store.list().map(LearnedWord::word))
    }

    @Test
    fun `learning stores only normalized individual words and rejects identifiers`() {
        val store = PreferencesKeyboardLearningStore(MemoryPreferences())
        store.setEnabled(true)

        assertTrue(store.remember("  FÉSHI  ", sensitiveEditor = false))
        assertTrue(store.list().isEmpty())
        assertTrue(store.remember("  FÉSHI  ", sensitiveEditor = false))
        assertEquals("féshi", store.list().single().word)
        assertFalse(store.remember("https://example.com", sensitiveEditor = false))
        assertFalse(store.remember("user_name", sensitiveEditor = false))
        assertFalse(store.remember("123456", sensitiveEditor = false))
        assertFalse(store.remember("x", sensitiveEditor = false))
    }

    @Test
    fun `frequency is bounded and persisted across store recreation`() {
        val preferences = MemoryPreferences()
        val first = PreferencesKeyboardLearningStore(preferences, clock = { 42L })
        first.setEnabled(true)
        repeat(5) { assertTrue(first.remember("hello", sensitiveEditor = false)) }

        val restored = PreferencesKeyboardLearningStore(preferences, clock = { 99L })
        val word = restored.list().single()
        assertEquals("hello", word.word)
        assertEquals(5, word.frequency)
        assertEquals(42L, word.updatedAtEpochMillis)
    }

    @Test
    fun `disabling pauses future learning without deleting words and clear removes them`() {
        val store = PreferencesKeyboardLearningStore(MemoryPreferences())
        store.setEnabled(true)
        assertTrue(store.remember("hello", sensitiveEditor = false))
        assertTrue(store.remember("hello", sensitiveEditor = false))

        store.setEnabled(false)
        assertFalse(store.remember("world", sensitiveEditor = false))
        assertEquals(listOf("hello"), store.list().map(LearnedWord::word))
        assertEquals(1, store.clear())
        assertTrue(store.list().isEmpty())
        assertFalse(store.remove("hello"))
    }

    @Test
    fun `lexicon rejects malformed serialized data without throwing`() {
        val preferences = MemoryPreferences()
        preferences.put("learned_words", "future-version\nnot-valid")
        val store = PreferencesKeyboardLearningStore(preferences)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `word capacity remains bounded`() {
        val store = PreferencesKeyboardLearningStore(MemoryPreferences())
        store.setEnabled(true)

        fun alphabetic(index: Int): String {
            var value = index
            val result = StringBuilder()
            do {
                result.append(('a'.code + value % 26).toChar())
                value = value / 26 - 1
            } while (value >= 0)
            return result.reverse().toString()
        }

        repeat(512) { index ->
            val word = "word" + alphabetic(index)
            assertTrue(store.remember(word, sensitiveEditor = false))
            assertTrue(store.remember(word, sensitiveEditor = false))
        }
        assertFalse(store.remember("overflow", sensitiveEditor = false))
        assertEquals(512, store.list().size)
    }

    @Test
    fun `one-off typos stay pending and only repeated committed words enter the lexicon`() {
        val store = PreferencesKeyboardLearningStore(MemoryPreferences())
        store.setEnabled(true)

        assertTrue(store.remember("odbeksosl", sensitiveEditor = false))
        assertTrue(store.list().isEmpty())
        assertTrue(store.remember("fluid", sensitiveEditor = false))
        assertTrue(store.list().isEmpty())
        assertTrue(store.remember("fluid", sensitiveEditor = false))

        assertEquals(listOf("fluid"), store.list().map(LearnedWord::word))
    }
}

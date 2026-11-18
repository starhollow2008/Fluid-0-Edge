package app.fluid.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedSnippetStoreTest {
    private class MemoryPreferences : StringPreferenceStore {
        override val lock: Any = Any()
        private val values = mutableMapOf<String, String>()

        override fun get(key: String): String? = values[key]

        override fun put(key: String, value: String) {
            values[key] = value
        }
    }

    @Test
    fun `explicit pin preserves multiline unicode and survives a new store instance`() {
        val preferences = MemoryPreferences()
        val store = PreferencesPinnedSnippetStore(
            preferences = preferences,
            clock = { 1234L },
            newId = { "snippet-1" },
        )
        val text = "Fluid 🚀\nsecond line\twith tab"

        val pinned = store.add("  Useful text  ", text)

        assertNotNull(pinned)
        assertEquals("Useful text", pinned?.title)
        assertEquals(text, pinned?.text)
        assertEquals(1234L, pinned?.createdAtEpochMillis)

        // A fresh repository over the same app-private preference backend represents process
        // recreation. No clipboard read is involved in loading the pinned list.
        val restored = PreferencesPinnedSnippetStore(
            preferences = preferences,
            clock = { 9999L },
            newId = { "unused" },
        )
        assertEquals(listOf(pinned), restored.list())
    }

    @Test
    fun `rename updates only the title and remove deletes the exact pin`() {
        val preferences = MemoryPreferences()
        val store = PreferencesPinnedSnippetStore(
            preferences = preferences,
            clock = { 1L },
            newId = { "one" },
        )
        val pinned = store.add("Greeting", "Hello!")!!

        assertTrue(store.rename(pinned.id, "  Spanish greeting  "))
        assertEquals("Spanish greeting", store.list().single().title)
        assertEquals("Hello!", store.list().single().text)

        assertFalse(store.rename("missing", "New title"))
        assertFalse(store.rename(pinned.id, "   "))
        assertTrue(store.remove(pinned.id))
        assertTrue(store.list().isEmpty())
        assertFalse(store.remove(pinned.id))
    }

    @Test
    fun `blank title empty text and oversized snippets are rejected`() {
        val store = PreferencesPinnedSnippetStore(
            preferences = MemoryPreferences(),
            newId = { "id" },
        )

        assertNull(store.add("   ", "text"))
        assertNull(store.add("Title", ""))
        assertNull(store.add("Title", "x".repeat(8_193)))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `snippet capacity is bounded and a duplicate identifier is rejected`() {
        val preferences = MemoryPreferences()
        var id = 0
        val store = PreferencesPinnedSnippetStore(
            preferences = preferences,
            newId = { "id-${id++}" },
        )

        repeat(50) { index ->
            assertNotNull(store.add("Pin $index", "Text $index"))
        }
        assertNull(store.add("One too many", "Text"))
        assertEquals(50, store.list().size)

        val duplicateIdStore = PreferencesPinnedSnippetStore(
            preferences = MemoryPreferences(),
            newId = { "same-id" },
        )
        assertNotNull(duplicateIdStore.add("First", "One"))
        assertNull(duplicateIdStore.add("Second", "Two"))
        assertEquals(1, duplicateIdStore.list().size)
    }

    @Test
    fun `unknown format and malformed records fail closed without throwing`() {
        val preferences = MemoryPreferences()
        preferences.put("snippets", "future-format\nnot a valid record")
        val store = PreferencesPinnedSnippetStore(preferences)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `negative clock values are normalized and overlong titles are bounded`() {
        val store = PreferencesPinnedSnippetStore(
            preferences = MemoryPreferences(),
            clock = { -5L },
            newId = { "clock-test" },
        )
        val pinned = store.add("T".repeat(80), "Short note")!!

        assertEquals(48, pinned.title.length)
        assertEquals(0L, pinned.createdAtEpochMillis)
    }
}

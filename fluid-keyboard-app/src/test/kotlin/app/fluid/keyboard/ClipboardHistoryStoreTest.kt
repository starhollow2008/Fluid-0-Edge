package app.fluid.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryStoreTest {
    private class MemoryPreferences : StringPreferenceStore {
        override val lock: Any = Any()
        private val values = mutableMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String) { values[key] = value }
    }

    @Test
    fun `history is disabled by default and ignores items until enabled`() {
        val store = PreferencesClipboardHistoryStore(MemoryPreferences())
        assertFalse(store.isEnabled())
        assertFalse(store.add("private by default"))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `enabled history stores newest first and deduplicates entries`() {
        var now = 10L
        val store = PreferencesClipboardHistoryStore(MemoryPreferences()) { now++ }
        store.setEnabled(true)
        assertTrue(store.add("first"))
        assertTrue(store.add("second"))
        assertFalse(store.add("second"))
        assertEquals(listOf("second", "first"), store.list().map { it.text })
        assertEquals(listOf(11L, 10L), store.list().map { it.capturedAtEpochMillis })
    }

    @Test
    fun `history is bounded and rejects empty or oversized content`() {
        var now = 0L
        val store = PreferencesClipboardHistoryStore(MemoryPreferences()) { now++ }
        store.setEnabled(true)
        assertFalse(store.add(" "))
        assertFalse(store.add("x".repeat(8_193)))
        repeat(25) { assertTrue(store.add("item-$it")) }
        assertEquals(20, store.list().size)
        assertEquals("item-24", store.list().first().text)
    }

    @Test
    fun `disabling history clears stored content and prevents future collection`() {
        val store = PreferencesClipboardHistoryStore(MemoryPreferences())
        store.setEnabled(true)
        assertTrue(store.add("sensitive clipboard item"))
        store.setEnabled(false)
        assertFalse(store.isEnabled())
        assertTrue(store.list().isEmpty())
        assertFalse(store.add("not collected"))
    }

    @Test
    fun `history persists across store instances and can be cleared`() {
        val preferences = MemoryPreferences()
        val first = PreferencesClipboardHistoryStore(preferences) { 123L }
        first.setEnabled(true)
        first.add("Fluid 🚀\nclipboard")
        val restored = PreferencesClipboardHistoryStore(preferences)
        assertEquals("Fluid 🚀\nclipboard", restored.list().single().text)
        restored.clear()
        assertTrue(first.list().isEmpty())
    }
}

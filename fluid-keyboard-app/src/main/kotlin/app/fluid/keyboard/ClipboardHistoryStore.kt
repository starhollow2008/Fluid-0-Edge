package app.fluid.keyboard

import android.content.Context
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64

internal data class ClipboardHistoryEntry(
    val text: String,
    val capturedAtEpochMillis: Long,
)

internal interface ClipboardHistoryStore {
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
    fun list(): List<ClipboardHistoryEntry>
    fun add(text: String): Boolean
    fun clear()
}

internal object ClipboardHistoryPreferences {
    const val PREFERENCES_NAME = "fluid_keyboard_clipboard_history_v1"
    const val KEY_ENABLED = "enabled"
}

/** Local, bounded clipboard history. Collection is opt-in and callers control listener lifetime. */
internal class SharedPreferencesClipboardHistoryStore(
    context: Context,
    clock: () -> Long = System::currentTimeMillis,
) : ClipboardHistoryStore by PreferencesClipboardHistoryStore(
    preferences = SharedPreferencesStringStore(context, ClipboardHistoryPreferences.PREFERENCES_NAME),
    clock = clock,
)

internal class PreferencesClipboardHistoryStore(
    private val preferences: StringPreferenceStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : ClipboardHistoryStore {
    override fun isEnabled(): Boolean = synchronized(preferences.lock) {
        preferences.get(ClipboardHistoryPreferences.KEY_ENABLED) == "true"
    }

    override fun setEnabled(enabled: Boolean) = synchronized(preferences.lock) {
        preferences.put(ClipboardHistoryPreferences.KEY_ENABLED, enabled.toString())
        if (!enabled) preferences.put(KEY_HISTORY, FORMAT_HEADER)
    }

    override fun list(): List<ClipboardHistoryEntry> = synchronized(preferences.lock) {
        decode(preferences.get(KEY_HISTORY).orEmpty())
    }

    override fun add(text: String): Boolean = synchronized(preferences.lock) {
        if (!isEnabled() || text.isBlank() || text.length > MAX_TEXT_CHARACTERS) return@synchronized false
        val current = decode(preferences.get(KEY_HISTORY).orEmpty())
        if (current.firstOrNull()?.text == text) return@synchronized false
        val updated = (listOf(ClipboardHistoryEntry(text, clock().coerceAtLeast(0L))) +
            current.filterNot { it.text == text }).take(MAX_ENTRIES)
        preferences.put(KEY_HISTORY, encode(updated))
        true
    }

    override fun clear() = synchronized(preferences.lock) {
        preferences.put(KEY_HISTORY, FORMAT_HEADER)
    }

    private fun encode(entries: List<ClipboardHistoryEntry>): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        return buildString {
            append(FORMAT_HEADER)
            entries.take(MAX_ENTRIES).forEach { entry ->
                append(entry.capturedAtEpochMillis.coerceAtLeast(0L)).append('\t')
                append(encoder.encodeToString(entry.text.toByteArray(UTF_8))).append('\n')
            }
        }
    }

    private fun decode(serialized: String): List<ClipboardHistoryEntry> {
        if (!serialized.startsWith(FORMAT_HEADER)) return emptyList()
        val decoder = Base64.getUrlDecoder()
        return serialized.lineSequence().drop(1).take(MAX_ENTRIES * 2).mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val fields = line.split('\t', limit = 2)
            if (fields.size != 2) return@mapNotNull null
            runCatching {
                val timestamp = fields[0].toLongOrNull() ?: return@runCatching null
                val text = String(decoder.decode(fields[1]), UTF_8)
                if (timestamp < 0L || text.isBlank() || text.length > MAX_TEXT_CHARACTERS) {
                    return@runCatching null
                }
                ClipboardHistoryEntry(text, timestamp)
            }.getOrNull()
        }.distinctBy(ClipboardHistoryEntry::text).toList()
    }

    private companion object {
        const val KEY_HISTORY = "history"
        const val FORMAT_HEADER = "fluid-clipboard-history-v1\n"
        const val MAX_ENTRIES = 20
        const val MAX_TEXT_CHARACTERS = 8_192
    }
}

package app.fluid.keyboard

import android.content.Context
import android.content.SharedPreferences
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import java.util.UUID

/**
 * A user-pinned text snippet. Content is private to the Keyboard app and is never logged.
 */
internal data class PinnedSnippet(
    val id: String,
    val title: String,
    val text: String,
    val createdAtEpochMillis: Long,
)

internal interface PinnedSnippetStore {
    fun list(): List<PinnedSnippet>
    fun add(title: String, text: String): PinnedSnippet?
    fun rename(id: String, title: String): Boolean
    fun remove(id: String): Boolean
}

/**
 * App-private, bounded storage for explicitly pinned snippets.
 *
 * This is intentionally not clipboard history: the keyboard never observes clipboard changes,
 * polls the clipboard, or copies clipboard content into this store automatically. The caller
 * must pass text to [add] only after an explicit user action.
 */
internal class SharedPreferencesPinnedSnippetStore(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : PinnedSnippetStore {
    private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun list(): List<PinnedSnippet> = synchronized(preferences) {
        decode(preferences.getString(KEY_SNIPPETS, null).orEmpty())
    }

    override fun add(title: String, text: String): PinnedSnippet? = synchronized(preferences) {
        val normalizedTitle = normalizeTitle(title) ?: return@synchronized null
        if (text.isEmpty() || text.length > MAX_TEXT_CHARACTERS) return@synchronized null

        val current = decode(preferences.getString(KEY_SNIPPETS, null).orEmpty())
        if (current.size >= MAX_SNIPPETS) return@synchronized null

        val snippet = PinnedSnippet(
            id = newId().take(MAX_ID_CHARACTERS),
            title = normalizedTitle,
            text = text,
            createdAtEpochMillis = clock().coerceAtLeast(0L),
        )
        if (snippet.id.isBlank() || current.any { it.id == snippet.id }) {
            return@synchronized null
        }

        persist(current + snippet)
        snippet
    }

    override fun rename(id: String, title: String): Boolean = synchronized(preferences) {
        val normalizedTitle = normalizeTitle(title) ?: return@synchronized false
        val current = decode(preferences.getString(KEY_SNIPPETS, null).orEmpty())
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        if (current[index].title == normalizedTitle) return@synchronized true

        val updated = current.toMutableList()
        updated[index] = updated[index].copy(title = normalizedTitle)
        persist(updated)
        true
    }

    override fun remove(id: String): Boolean = synchronized(preferences) {
        val current = decode(preferences.getString(KEY_SNIPPETS, null).orEmpty())
        val updated = current.filterNot { it.id == id }
        if (updated.size == current.size) return@synchronized false
        persist(updated)
        true
    }

    private fun persist(snippets: List<PinnedSnippet>) {
        // A version marker lets future migrations reject unknown formats safely. Each field is
        // base64url encoded so newlines, tabs, emoji and arbitrary UTF-8 text remain intact.
        val serialized = buildString {
            append(FORMAT_HEADER)
            snippets.take(MAX_SNIPPETS).forEach { snippet ->
                append(encodeField(snippet.id))
                append('\t')
                append(snippet.createdAtEpochMillis.coerceAtLeast(0L))
                append('\t')
                append(encodeField(snippet.title))
                append('\t')
                append(encodeField(snippet.text))
                append('\n')
            }
        }
        preferences.edit().putString(KEY_SNIPPETS, serialized).apply()
    }

    private fun decode(serialized: String): List<PinnedSnippet> {
        if (serialized.isEmpty()) return emptyList()
        if (!serialized.startsWith(FORMAT_HEADER)) return emptyList()

        val decoder = Base64.getUrlDecoder()
        return serialized.lineSequence()
            .drop(1)
            .take(MAX_SNIPPETS * 2)
            .mapNotNull { line ->
                if (line.isEmpty()) return@mapNotNull null
                val fields = line.split('\t')
                if (fields.size != 4) return@mapNotNull null

                runCatching {
                    val id = String(decoder.decode(fields[0]), UTF_8)
                    val createdAt = fields[1].toLongOrNull() ?: return@runCatching null
                    val title = String(decoder.decode(fields[2]), UTF_8)
                    val text = String(decoder.decode(fields[3]), UTF_8)
                    val normalizedTitle = normalizeTitle(title) ?: return@runCatching null
                    if (
                        id.isBlank() ||
                        id.length > MAX_ID_CHARACTERS ||
                        createdAt < 0L ||
                        text.isEmpty() ||
                        text.length > MAX_TEXT_CHARACTERS
                    ) {
                        return@runCatching null
                    }
                    PinnedSnippet(id, normalizedTitle, text, createdAt)
                }.getOrNull()
            }
            .distinctBy(PinnedSnippet::id)
            .toList()
    }

    private fun encodeField(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(UTF_8))

    private fun normalizeTitle(title: String): String? =
        title.trim().take(MAX_TITLE_CHARACTERS).takeIf(String::isNotBlank)

    private companion object {
        const val PREFERENCES_NAME = "fluid_keyboard_pinned_snippets_v1"
        const val KEY_SNIPPETS = "snippets"
        const val FORMAT_HEADER = "fluid-pinned-snippets-v1\n"
        const val MAX_SNIPPETS = 50
        const val MAX_TITLE_CHARACTERS = 48
        const val MAX_TEXT_CHARACTERS = 8_192
        const val MAX_ID_CHARACTERS = 128
    }
}

/** A small adapter allows storage behavior to be tested without Android framework stubs. */
internal class PreferencesPinnedSnippetStore(
    private val preferences: StringPreferenceStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : PinnedSnippetStore {
    override fun list(): List<PinnedSnippet> = synchronized(preferences.lock) {
        decode(preferences.get(KEY_SNIPPETS).orEmpty())
    }

    override fun add(title: String, text: String): PinnedSnippet? = synchronized(preferences.lock) {
        val normalizedTitle = normalizeTitle(title) ?: return@synchronized null
        if (text.isEmpty() || text.length > MAX_TEXT_CHARACTERS) return@synchronized null
        val current = decode(preferences.get(KEY_SNIPPETS).orEmpty())
        if (current.size >= MAX_SNIPPETS) return@synchronized null
        val id = newId().take(MAX_ID_CHARACTERS)
        if (id.isBlank() || current.any { it.id == id }) return@synchronized null
        val snippet = PinnedSnippet(id, normalizedTitle, text, clock().coerceAtLeast(0L))
        persist(current + snippet)
        snippet
    }

    override fun rename(id: String, title: String): Boolean = synchronized(preferences.lock) {
        val normalizedTitle = normalizeTitle(title) ?: return@synchronized false
        val current = decode(preferences.get(KEY_SNIPPETS).orEmpty())
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(title = normalizedTitle)
        persist(updated)
        true
    }

    override fun remove(id: String): Boolean = synchronized(preferences.lock) {
        val current = decode(preferences.get(KEY_SNIPPETS).orEmpty())
        val updated = current.filterNot { it.id == id }
        if (updated.size == current.size) return@synchronized false
        persist(updated)
        true
    }

    private fun persist(snippets: List<PinnedSnippet>) {
        preferences.put(KEY_SNIPPETS, buildString {
            append(FORMAT_HEADER)
            snippets.take(MAX_SNIPPETS).forEach { snippet ->
                append(encodeField(snippet.id)).append('\t')
                append(snippet.createdAtEpochMillis.coerceAtLeast(0L)).append('\t')
                append(encodeField(snippet.title)).append('\t')
                append(encodeField(snippet.text)).append('\n')
            }
        })
    }

    private fun decode(serialized: String): List<PinnedSnippet> {
        if (serialized.isEmpty() || !serialized.startsWith(FORMAT_HEADER)) return emptyList()
        val decoder = Base64.getUrlDecoder()
        return serialized.lineSequence().drop(1).take(MAX_SNIPPETS * 2).mapNotNull { line ->
            if (line.isEmpty()) return@mapNotNull null
            val fields = line.split('\t')
            if (fields.size != 4) return@mapNotNull null
            runCatching {
                val id = String(decoder.decode(fields[0]), UTF_8)
                val createdAt = fields[1].toLongOrNull() ?: return@runCatching null
                val title = String(decoder.decode(fields[2]), UTF_8)
                val text = String(decoder.decode(fields[3]), UTF_8)
                val normalizedTitle = normalizeTitle(title) ?: return@runCatching null
                if (id.isBlank() || id.length > MAX_ID_CHARACTERS || createdAt < 0L ||
                    text.isEmpty() || text.length > MAX_TEXT_CHARACTERS
                ) return@runCatching null
                PinnedSnippet(id, normalizedTitle, text, createdAt)
            }.getOrNull()
        }.distinctBy(PinnedSnippet::id).toList()
    }

    private fun encodeField(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(UTF_8))

    private fun normalizeTitle(title: String): String? =
        title.trim().take(MAX_TITLE_CHARACTERS).takeIf(String::isNotBlank)

    private companion object {
        const val KEY_SNIPPETS = "snippets"
        const val FORMAT_HEADER = "fluid-pinned-snippets-v1\n"
        const val MAX_SNIPPETS = 50
        const val MAX_TITLE_CHARACTERS = 48
        const val MAX_TEXT_CHARACTERS = 8_192
        const val MAX_ID_CHARACTERS = 128
    }
}

internal interface StringPreferenceStore {
    val lock: Any
    fun get(key: String): String?
    fun put(key: String, value: String)
}

internal class SharedPreferencesStringStore(
    context: Context,
    private val name: String,
) : StringPreferenceStore {
    private val sharedPreferences = context.applicationContext.getSharedPreferences(
        name,
        Context.MODE_PRIVATE,
    )
    override val lock: Any = sharedPreferences

    override fun get(key: String): String? = sharedPreferences.getString(key, null)

    override fun put(key: String, value: String) {
        sharedPreferences.edit().putString(key, value).apply()
    }
}

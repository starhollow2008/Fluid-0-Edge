package app.fluid.keyboard

import android.content.Context
import java.nio.charset.StandardCharsets.UTF_8
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

private const val KEYBOARD_LEARNING_PREFERENCES_NAME = "fluid_keyboard_learning_v1"

internal data class LearnedWord(
    val word: String,
    val frequency: Int,
    val updatedAtEpochMillis: Long,
)

internal interface KeyboardLearningStore {
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
    fun list(): List<LearnedWord>
    fun remember(word: String, sensitiveEditor: Boolean): Boolean
    fun remove(word: String): Boolean
    fun clear(): Int
}

/**
 * App-private, opt-in vocabulary storage. The caller supplies only one normalized word at a time;
 * raw editor text, surrounding text and clipboard data are never accepted by this API.
 */
internal class PreferencesKeyboardLearningStore(
    private val preferences: LearningPreferenceStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : KeyboardLearningStore {
    override fun isEnabled(): Boolean = synchronized(preferences.lock) {
        preferences.getBoolean(KEY_ENABLED, false)
    }

    override fun setEnabled(enabled: Boolean) {
        synchronized(preferences.lock) {
            preferences.putBoolean(KEY_ENABLED, enabled)
        }
    }

    override fun list(): List<LearnedWord> = synchronized(preferences.lock) {
        // A one-off typo is kept pending, but it is not shown as learned or used for prediction
        // until the same word is deliberately committed again.
        decode(preferences.get(KEY_WORDS).orEmpty())
            .filter { it.frequency >= MIN_CONFIRMED_FREQUENCY }
            .sortedBy(LearnedWord::word)
    }

    override fun remember(word: String, sensitiveEditor: Boolean): Boolean =
        synchronized(preferences.lock) {
            if (sensitiveEditor || !preferences.getBoolean(KEY_ENABLED, false)) {
                return@synchronized false
            }
            val normalized = normalizeWord(word) ?: return@synchronized false
            val current = decode(preferences.get(KEY_WORDS).orEmpty()).toMutableList()
            val existingIndex = current.indexOfFirst { it.word == normalized }
            if (existingIndex >= 0) {
                val old = current[existingIndex]
                current[existingIndex] = old.copy(
                    frequency = (old.frequency + 1).coerceAtMost(MAX_FREQUENCY),
                    updatedAtEpochMillis = clock().coerceAtLeast(0L),
                )
            } else {
                if (current.size >= MAX_WORDS) return@synchronized false
                current += LearnedWord(
                    word = normalized,
                    frequency = 1,
                    updatedAtEpochMillis = clock().coerceAtLeast(0L),
                )
            }
            persist(current)
            true
        }

    override fun remove(word: String): Boolean = synchronized(preferences.lock) {
        val normalized = normalizeWord(word) ?: return@synchronized false
        val current = decode(preferences.get(KEY_WORDS).orEmpty())
        val updated = current.filterNot { it.word == normalized }
        if (updated.size == current.size) return@synchronized false
        persist(updated)
        true
    }

    override fun clear(): Int = synchronized(preferences.lock) {
        val size = decode(preferences.get(KEY_WORDS).orEmpty()).size
        preferences.put(KEY_WORDS, FORMAT_HEADER)
        size
    }

    private fun persist(words: List<LearnedWord>) {
        preferences.put(
            KEY_WORDS,
            buildString {
                append(FORMAT_HEADER)
                words.take(MAX_WORDS).forEach { entry ->
                    append(encode(entry.word)).append('\t')
                    append(entry.frequency.coerceIn(1, MAX_FREQUENCY)).append('\t')
                    append(entry.updatedAtEpochMillis.coerceAtLeast(0L)).append('\n')
                }
            },
        )
    }

    private fun decode(serialized: String): List<LearnedWord> {
        if (!serialized.startsWith(FORMAT_HEADER)) return emptyList()
        val decoder = Base64.getUrlDecoder()
        return serialized.lineSequence()
            .drop(1)
            .take(MAX_WORDS * 2)
            .mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val fields = line.split('\t')
                if (fields.size != 3) return@mapNotNull null
                runCatching {
                    val word = String(decoder.decode(fields[0]), UTF_8)
                    val frequency = fields[1].toIntOrNull() ?: return@runCatching null
                    val updatedAt = fields[2].toLongOrNull() ?: return@runCatching null
                    val normalized = normalizeWord(word) ?: return@runCatching null
                    if (normalized != word || frequency !in 1..MAX_FREQUENCY || updatedAt < 0L) {
                        return@runCatching null
                    }
                    LearnedWord(normalized, frequency, updatedAt)
                }.getOrNull()
            }
            .distinctBy(LearnedWord::word)
            .take(MAX_WORDS)
            .toList()
    }

    private fun normalizeWord(word: String): String? {
        val normalized = Normalizer.normalize(word.trim(), Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
        if (normalized.length !in MIN_WORD_LENGTH..MAX_WORD_LENGTH) return null
        if (!normalized.any(Char::isLetter)) return null
        if (normalized.any { !(it.isLetter() || it == '\'' || it == '’' || it == '-') }) {
            return null
        }
        return normalized
    }

    private fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(UTF_8))

    private companion object {
        const val KEY_ENABLED = "learning_enabled"
        const val KEY_WORDS = "learned_words"
        const val FORMAT_HEADER = "fluid-keyboard-lexicon-v1\n"
        const val MAX_WORDS = 512
        const val MAX_WORD_LENGTH = 64
        const val MIN_WORD_LENGTH = 2
        const val MAX_FREQUENCY = 1_000
        const val MIN_CONFIRMED_FREQUENCY = 2
    }
}

internal interface LearningPreferenceStore {
    val lock: Any
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}

internal class SharedPreferencesLearningPreferenceStore(
    context: Context,
) : LearningPreferenceStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        KEYBOARD_LEARNING_PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override val lock: Any = preferences
    override fun get(key: String): String? = preferences.getString(key, null)
    override fun put(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }
    override fun getBoolean(key: String, default: Boolean): Boolean =
        preferences.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) {
        preferences.edit().putBoolean(key, value).apply()
    }
}

internal class SharedPreferencesKeyboardLearningStore(
    context: Context,
) : KeyboardLearningStore by PreferencesKeyboardLearningStore(
    SharedPreferencesLearningPreferenceStore(context),
)

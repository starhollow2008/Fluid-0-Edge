package app.fluid.keyboard

import android.content.Context

internal interface EmojiRecentsStore {
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
    fun list(): List<String>
    fun add(emoji: String): Boolean
    fun clear()
}

internal class SharedPreferencesEmojiRecentsStore(context: Context) : EmojiRecentsStore {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun isEnabled(): Boolean = preferences.getBoolean(KEY_ENABLED, false)

    override fun setEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) clear()
    }

    override fun list(): List<String> = preferences.getString(KEY_RECENTS, "")
        .orEmpty().split(ENTRY_SEPARATOR).filter(String::isNotBlank).take(MAX_ENTRIES)

    override fun add(emoji: String): Boolean {
        if (!isEnabled() || emoji.isBlank()) return false
        val updated = (listOf(emoji) + list().filterNot { it == emoji }).take(MAX_ENTRIES)
        preferences.edit().putString(KEY_RECENTS, updated.joinToString(ENTRY_SEPARATOR)).apply()
        return true
    }

    override fun clear() {
        preferences.edit().remove(KEY_RECENTS).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "fluid_keyboard_emoji_recents_v1"
        const val KEY_ENABLED = "enabled"
        const val KEY_RECENTS = "recents"
        const val ENTRY_SEPARATOR = "\u001f"
        const val MAX_ENTRIES = 30
    }
}

package app.fluid.launcher

import android.content.Context

internal interface FavoriteStore {
    fun load(): List<String>
    fun save(componentIds: List<String>)
}

internal class SharedPreferencesFavoriteStore(context: Context) : FavoriteStore {
    private val preferences = context.getSharedPreferences(
        "fluid_launcher_preferences",
        Context.MODE_PRIVATE,
    )

    override fun load(): List<String> =
        preferences.getString(KEY_FAVORITES, null)
            ?.split('\n')
            ?.filter(String::isNotBlank)
            .orEmpty()
            .distinct()

    override fun save(componentIds: List<String>) {
        preferences.edit()
            .putString(KEY_FAVORITES, componentIds.distinct().joinToString("\n"))
            .apply()
    }

    private companion object {
        const val KEY_FAVORITES = "favorite_component_ids_v1"
    }
}

internal object FavoriteOrder {
    fun reconcile(saved: List<String>, installed: List<LauncherApp>): List<String> {
        val available = installed.asSequence().map { it.id }.toHashSet()
        return saved.distinct().filter { it in available }
    }

    fun toggle(current: List<String>, componentId: String): List<String> =
        if (componentId in current) current.filterNot { it == componentId }
        else current + componentId

    fun move(current: List<String>, componentId: String, offset: Int): List<String> {
        val from = current.indexOf(componentId)
        if (from < 0) return current
        val to = (from + offset).coerceIn(0, current.lastIndex)
        if (from == to) return current
        return current.toMutableList().also { values ->
            val value = values.removeAt(from)
            values.add(to, value)
        }
    }
}

package app.fluid.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class LauncherSpace(
    val id: String,
    val name: String,
    /** Launchable component IDs that belong in this Space's filtered app index. */
    val includedAppIds: List<String> = emptyList(),
    /** An ordered favorite list scoped to this Space. */
    val favoriteIds: List<String> = emptyList(),
)

enum class LauncherGestureAction {
    NONE,
    FOCUS_SEARCH,
    CLEAR_SEARCH,
    TOGGLE_SPACE_APP_MANAGER,
    TOGGLE_HIDDEN_APPS,
}

data class LauncherGesturePreferences(
    val swipeUp: LauncherGestureAction = LauncherGestureAction.FOCUS_SEARCH,
    val swipeDown: LauncherGestureAction = LauncherGestureAction.CLEAR_SEARCH,
    val hapticsEnabled: Boolean = true,
)

internal interface LauncherCustomizationStore {
    fun loadSpaces(): List<LauncherSpace>
    fun saveSpaces(spaces: List<LauncherSpace>)
    fun loadHiddenAppIds(): Set<String>
    fun saveHiddenAppIds(componentIds: Set<String>)
    fun loadGesturePreferences(): LauncherGesturePreferences
    fun saveGesturePreferences(preferences: LauncherGesturePreferences)
}

/** App-private, versioned preference storage; malformed legacy values fail closed to defaults. */
internal class SharedPreferencesLauncherCustomizationStore(context: Context) :
    LauncherCustomizationStore {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    override fun loadSpaces(): List<LauncherSpace> {
        val raw = preferences.getString(KEY_SPACES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").trim()
                    val name = LauncherSpacePolicy.normalizeSpaceName(item.optString("name"))
                    if (id.isBlank() || name.isBlank()) continue
                    add(
                        LauncherSpace(
                            id = id,
                            name = name,
                            includedAppIds = readStringArray(runCatching { JSONArray(item.optString("apps")) }.getOrNull()),
                            favoriteIds = readStringArray(runCatching { JSONArray(item.optString("favorites")) }.getOrNull()),
                        ),
                    )
                }
            }.distinctBy { it.id }.take(MAX_SPACES)
        }.getOrDefault(emptyList())
    }

    override fun saveSpaces(spaces: List<LauncherSpace>) {
        val array = JSONArray()
        spaces.distinctBy { it.id }.take(MAX_SPACES).forEach { space ->
            val name = LauncherSpacePolicy.normalizeSpaceName(space.name)
            if (space.id.isBlank() || name.isBlank()) return@forEach
            val item = JSONObject()
                .put("id", space.id)
                .put("name", name)
                .put("apps", JSONArray(space.includedAppIds.distinct()).toString())
                .put("favorites", JSONArray(space.favoriteIds.distinct()).toString())
            array.put(item)
        }
        preferences.edit().putString(KEY_SPACES, array.toString()).apply()
    }

    override fun loadHiddenAppIds(): Set<String> =
        readStringArrayFromPreference(KEY_HIDDEN_APPS).toSet()

    override fun saveHiddenAppIds(componentIds: Set<String>) {
        preferences.edit()
            .putString(KEY_HIDDEN_APPS, JSONArray(componentIds.sorted()).toString())
            .apply()
    }

    override fun loadGesturePreferences(): LauncherGesturePreferences {
        fun readAction(key: String, fallback: LauncherGestureAction): LauncherGestureAction =
            runCatching {
                LauncherGestureAction.valueOf(preferences.getString(key, null) ?: fallback.name)
            }.getOrDefault(fallback)

        return LauncherGesturePreferences(
            swipeUp = readAction(KEY_SWIPE_UP, LauncherGestureAction.FOCUS_SEARCH),
            swipeDown = readAction(KEY_SWIPE_DOWN, LauncherGestureAction.CLEAR_SEARCH),
            hapticsEnabled = preferences.getBoolean(KEY_HAPTICS, true),
        )
    }

    override fun saveGesturePreferences(preferences: LauncherGesturePreferences) {
        this.preferences.edit()
            .putString(KEY_SWIPE_UP, preferences.swipeUp.name)
            .putString(KEY_SWIPE_DOWN, preferences.swipeDown.name)
            .putBoolean(KEY_HAPTICS, preferences.hapticsEnabled)
            .apply()
    }

    private fun readStringArrayFromPreference(key: String): List<String> =
        runCatching {
            readStringArray(JSONArray(preferences.getString(key, "[]") ?: "[]"))
        }.getOrDefault(emptyList())

    private fun readStringArray(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                array.optString(index).trim().takeIf(String::isNotBlank)?.let(::add)
            }
        }.distinct()
    }

    private companion object {
        const val PREFERENCES = "fluid_launcher_customization_v1"
        const val KEY_SPACES = "spaces_json_v1"
        const val KEY_HIDDEN_APPS = "hidden_app_ids_json_v1"
        const val KEY_SWIPE_UP = "gesture_swipe_up_v1"
        const val KEY_SWIPE_DOWN = "gesture_swipe_down_v1"
        const val KEY_HAPTICS = "haptics_enabled_v1"
        const val MAX_SPACES = 12
    }
}

internal object LauncherSpacePolicy {
    const val MAX_SPACE_NAME_LENGTH = 28

    fun normalizeSpaceName(rawName: String): String =
        rawName.trim().replace(Regex("\\s+"), " ").take(MAX_SPACE_NAME_LENGTH)

    fun create(
        existing: List<LauncherSpace>,
        id: String,
        rawName: String,
    ): LauncherSpace? {
        val name = normalizeSpaceName(rawName)
        if (id.isBlank() || name.isBlank()) return null
        if (existing.size >= 12) return null
        if (existing.any { it.name.equals(name, ignoreCase = true) }) return null
        return LauncherSpace(id = id, name = name)
    }

    fun reconcile(
        spaces: List<LauncherSpace>,
        installedApps: List<LauncherApp>,
    ): List<LauncherSpace> {
        val installedIds = installedApps.mapTo(hashSetOf()) { it.id }
        return spaces.distinctBy { it.id }.take(12).mapNotNull { space ->
            val name = normalizeSpaceName(space.name)
            if (space.id.isBlank() || name.isBlank()) return@mapNotNull null
            val included = space.includedAppIds.distinct().filter { it in installedIds }
            space.copy(
                name = name,
                includedAppIds = included,
                favoriteIds = space.favoriteIds.distinct().filter { it in included },
            )
        }
    }

    fun visibleApps(
        apps: List<LauncherApp>,
        space: LauncherSpace?,
        hiddenAppIds: Set<String>,
        manageSpaceApps: Boolean,
        manageHiddenApps: Boolean,
    ): List<LauncherApp> {
        if (manageHiddenApps) return apps.filter { it.id in hiddenAppIds }
        val visible = apps.filterNot { it.id in hiddenAppIds }
        return when {
            space == null || manageSpaceApps -> visible
            else -> visible.filter { it.id in space.includedAppIds }
        }
    }

    fun toggleMembership(space: LauncherSpace, appId: String): LauncherSpace {
        val included = if (appId in space.includedAppIds) {
            space.includedAppIds.filterNot { it == appId }
        } else {
            space.includedAppIds + appId
        }
        return space.copy(
            includedAppIds = included,
            favoriteIds = space.favoriteIds.filter { it in included },
        )
    }

    fun toggleFavorite(space: LauncherSpace, appId: String): LauncherSpace {
        val included = if (appId in space.includedAppIds) {
            space.includedAppIds
        } else {
            space.includedAppIds + appId
        }
        val favorites = if (appId in space.favoriteIds) {
            space.favoriteIds.filterNot { it == appId }
        } else {
            space.favoriteIds + appId
        }
        return space.copy(includedAppIds = included, favoriteIds = favorites)
    }

    fun moveFavorite(space: LauncherSpace, appId: String, offset: Int): LauncherSpace =
        space.copy(favoriteIds = FavoriteOrder.move(space.favoriteIds, appId, offset))

    fun toggleHidden(hiddenIds: Set<String>, appId: String): Set<String> =
        if (appId in hiddenIds) hiddenIds - appId else hiddenIds + appId
}

package app.fluid.launcher

import android.content.ComponentName
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.UserHandle

data class LauncherAppShortcut(
    val packageName: String,
    val id: String,
    val label: String,
    val shortLabel: String,
) {
    val stableId: String
        get() = "$packageName/$id"
}

data class LauncherShortcutQueryResult(
    val hostPermissionGranted: Boolean,
    val shortcuts: List<LauncherAppShortcut>,
)

/**
 * Optional Android launcher shortcut bridge. It never requests elevated privileges: when this
 * package is not an authorized shortcut host, the caller receives a clear empty/unavailable state.
 */
internal class LauncherShortcutSource(
    private val launcherApps: LauncherApps?,
    private val user: UserHandle,
) {
    fun query(app: LauncherApp): LauncherShortcutQueryResult {
        val manager = launcherApps ?: return LauncherShortcutQueryResult(false, emptyList())
        val hasPermission = runCatching { manager.hasShortcutHostPermission() }.getOrDefault(false)
        if (!hasPermission) return LauncherShortcutQueryResult(false, emptyList())

        val query = LauncherApps.ShortcutQuery()
            .setPackage(app.packageName)
            .setActivity(ComponentName(app.packageName, app.className))
            .setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
            )
        val shortcuts = runCatching { manager.getShortcuts(query, user).orEmpty() }
            .getOrDefault(emptyList())
            .filterNot { it.isDisabled }
            .mapNotNull { info -> info.toLauncherAppShortcut() }
            .distinctBy { it.stableId }
            .sortedBy { it.label.lowercase() }
        return LauncherShortcutQueryResult(true, shortcuts)
    }

    fun launch(shortcut: LauncherAppShortcut): Boolean {
        val manager = launcherApps ?: return false
        return runCatching {
            manager.startShortcut(
                shortcut.packageName,
                shortcut.id,
                null,
                null,
                user,
            )
        }.isSuccess
    }

    private fun ShortcutInfo.toLauncherAppShortcut(): LauncherAppShortcut? {
        val label = longLabel?.toString()?.trim()
            ?.takeIf(String::isNotBlank)
            ?: shortLabel?.toString()?.trim()?.takeIf(String::isNotBlank)
            ?: return null
        return LauncherAppShortcut(
            packageName = this.`package`,
            id = id,
            label = label,
            shortLabel = shortLabel?.toString()?.trim().orEmpty(),
        )
    }
}

package app.fluid.launcher

import android.content.ComponentName
import android.content.Context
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

enum class LauncherShortcutStatus {
    AVAILABLE,
    HOST_PERMISSION_REQUIRED,
    SERVICE_UNAVAILABLE,
    TEMPORARILY_UNAVAILABLE,
    QUERY_FAILED,
}

data class LauncherShortcutQueryResult(
    val status: LauncherShortcutStatus,
    val shortcuts: List<LauncherAppShortcut>,
)

/** Narrow adapter around Android's shortcut-host APIs, injectable for deterministic tests. */
internal interface LauncherShortcutAccess {
    fun hasShortcutHostPermission(): Boolean

    fun getShortcuts(
        packageName: String,
        activity: ComponentName,
        queryFlags: Int,
        user: UserHandle,
    ): List<ShortcutInfo>?

    fun startShortcut(packageName: String, shortcutId: String, user: UserHandle)
}

private class AndroidLauncherShortcutAccess(
    private val launcherApps: LauncherApps,
) : LauncherShortcutAccess {
    override fun hasShortcutHostPermission(): Boolean =
        launcherApps.hasShortcutHostPermission()

    override fun getShortcuts(
        packageName: String,
        activity: ComponentName,
        queryFlags: Int,
        user: UserHandle,
    ): List<ShortcutInfo>? {
        val query = LauncherApps.ShortcutQuery()
            .setPackage(packageName)
            .setActivity(activity)
            .setQueryFlags(queryFlags)
        return launcherApps.getShortcuts(query, user)
    }

    override fun startShortcut(packageName: String, shortcutId: String, user: UserHandle) {
        launcherApps.startShortcut(packageName, shortcutId, null, null, user)
    }
}

/**
 * Optional Android launcher shortcut bridge. Shortcut metadata is visible only while Android
 * authorizes this package as the current launcher (or active voice interaction service).
 * Losing that access, a locked profile, or a transient query error is kept distinct from an app
 * that genuinely publishes no shortcuts.
 */
internal class LauncherShortcutSource private constructor(
    private val access: LauncherShortcutAccess?,
    private val user: UserHandle,
) {
    constructor(launcherApps: LauncherApps?, user: UserHandle) : this(
        launcherApps?.let(::AndroidLauncherShortcutAccess),
        user,
    )

    fun query(app: LauncherApp): LauncherShortcutQueryResult {
        val manager = access
            ?: return LauncherShortcutQueryResult(
                LauncherShortcutStatus.SERVICE_UNAVAILABLE,
                emptyList(),
            )

        val hasPermission = runCatching { manager.hasShortcutHostPermission() }
            .getOrElse {
                return LauncherShortcutQueryResult(
                    LauncherShortcutStatus.TEMPORARILY_UNAVAILABLE,
                    emptyList(),
                )
            }
        if (!hasPermission) {
            return LauncherShortcutQueryResult(
                LauncherShortcutStatus.HOST_PERMISSION_REQUIRED,
                emptyList(),
            )
        }

        val queryFlags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        val platformShortcuts = runCatching {
            manager.getShortcuts(
                packageName = app.packageName,
                activity = ComponentName(app.packageName, app.className),
                queryFlags = queryFlags,
                user = user,
            ).orEmpty()
        }.getOrElse {
            return LauncherShortcutQueryResult(
                LauncherShortcutStatus.QUERY_FAILED,
                emptyList(),
            )
        }

        val shortcuts = platformShortcuts
            .asSequence()
            .filter { it.isEnabled }
            .mapNotNull { it.toLauncherAppShortcut() }
            .distinctBy { it.stableId }
            .sortedBy { it.label.lowercase() }
            .toList()
        return LauncherShortcutQueryResult(LauncherShortcutStatus.AVAILABLE, shortcuts)
    }

    fun launch(shortcut: LauncherAppShortcut): Boolean {
        val manager = access ?: return false
        return runCatching {
            if (!manager.hasShortcutHostPermission()) return false
            manager.startShortcut(shortcut.packageName, shortcut.id, user)
        }.isSuccess
    }

    private fun ShortcutInfo.toLauncherAppShortcut(): LauncherAppShortcut? {
        val short = shortLabel?.toString()?.trim().orEmpty()
        val label = longLabel?.toString()?.trim()
            ?.takeIf(String::isNotBlank)
            ?: short.takeIf(String::isNotBlank)
            ?: return null
        return LauncherAppShortcut(
            packageName = `package`,
            id = id,
            label = label,
            shortLabel = short,
        )
    }

    companion object {
        internal fun withAccessForTest(
            access: LauncherShortcutAccess,
            user: UserHandle,
        ): LauncherShortcutSource = LauncherShortcutSource(access, user)
    }
}

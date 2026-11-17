package app.fluid.launcher

/** One launchable Android activity. [id] is stable for this installed component. */
data class LauncherApp(
    val id: String,
    val packageName: String,
    val className: String,
    val label: String,
    val isSystemApp: Boolean,
    /** Package install/update revision used to keep stale icon sources out of the render cache. */
    val packageLastUpdateTime: Long = 0L,
) {
    val initial: String
        get() = label.firstOrNull()?.uppercaseChar()?.toString() ?: "#"
}

internal object LauncherAppOrdering {
    fun stableAlphabetical(apps: List<LauncherApp>): List<LauncherApp> =
        apps.distinctBy { it.id }.sortedWith(
            compareBy<LauncherApp> { it.label.trim().lowercase() }
                .thenBy { it.packageName }
                .thenBy { it.className },
        )
}

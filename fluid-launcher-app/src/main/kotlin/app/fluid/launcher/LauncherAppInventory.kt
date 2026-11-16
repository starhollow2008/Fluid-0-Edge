package app.fluid.launcher

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Queries only launchable activities declared by installed packages. This is scoped by the
 * matching <queries> intent in the app manifest; no QUERY_ALL_PACKAGES permission is needed.
 */
internal class LauncherAppInventory(
    private val packageManager: PackageManager,
    private val ownPackageName: String,
) {
    fun load(): List<LauncherApp> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                query,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(query, PackageManager.MATCH_ALL)
        }

        val candidates = resolved.mapNotNull { resolveInfo ->
            val activity = resolveInfo.activityInfo ?: return@mapNotNull null
            val packageName = activity.packageName ?: return@mapNotNull null
            val className = activity.name ?: return@mapNotNull null
            if (packageName == ownPackageName) return@mapNotNull null

            val label = runCatching {
                resolveInfo.loadLabel(packageManager)?.toString()?.trim().orEmpty()
            }.getOrDefault("")
            if (label.isBlank()) return@mapNotNull null

            LauncherApp(
                id = "$packageName/$className",
                packageName = packageName,
                className = className,
                label = label,
                isSystemApp = (activity.applicationInfo.flags and
                    android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0,
            )
        }

        // Some packages publish several MAIN/LAUNCHER activities. Show one stable app entry,
        // preferring the alphabetically first activity label and then its component name.
        return LauncherAppOrdering.stableAlphabetical(candidates)
            .groupBy { it.packageName }
            .values
            .mapNotNull { group -> group.minWithOrNull(
                compareBy<LauncherApp> { it.label.lowercase() }
                    .thenBy { it.className },
            ) }
            .let(LauncherAppOrdering::stableAlphabetical)
    }
}

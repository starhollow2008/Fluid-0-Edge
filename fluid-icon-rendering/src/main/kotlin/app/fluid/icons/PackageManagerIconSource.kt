package app.fluid.icons

import android.content.ComponentName
import android.content.pm.PackageManager

/**
 * Loads the icon Android currently associates with a launchable activity or package.
 *
 * Call from a worker thread: resolving remote package metadata and rasterizing a Drawable can
 * involve disk reads. The returned bitmap is normalized and fingerprinted for cache identity.
 */
class PackageManagerIconSource(
    private val packageManager: PackageManager,
    private val normalizer: DrawableIconNormalizer = DrawableIconNormalizer(),
) {
    fun loadActivityIcon(
        packageName: String,
        className: String,
        requestedSize: Int = 128,
    ): NormalizedIcon? {
        if (packageName.isBlank() || className.isBlank()) return null
        val drawable = try {
            packageManager.getActivityIcon(ComponentName(packageName, className))
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        } catch (_: android.content.res.Resources.NotFoundException) {
            return null
        }
        return runCatching { normalizer.normalize(drawable, requestedSize) }.getOrNull()
    }

    fun loadApplicationIcon(
        packageName: String,
        requestedSize: Int = 128,
    ): NormalizedIcon? {
        if (packageName.isBlank()) return null
        val drawable = try {
            packageManager.getApplicationIcon(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        } catch (_: android.content.res.Resources.NotFoundException) {
            return null
        }
        return runCatching { normalizer.normalize(drawable, requestedSize) }.getOrNull()
    }
}

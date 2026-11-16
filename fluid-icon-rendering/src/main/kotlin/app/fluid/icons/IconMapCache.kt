package app.fluid.icons

import android.graphics.Bitmap
import android.util.LruCache

data class IconMapCacheKey(
    val packageName: String,
    val componentName: String,
    val sourceFingerprint: String,
    val algorithmVersion: Int,
) {
    init {
        require(packageName.isNotBlank())
        require(componentName.isNotBlank())
        require(sourceFingerprint.isNotBlank())
        require(algorithmVersion > 0)
    }
}

/**
 * Small byte-bounded cache for normalized map extraction.
 *
 * Map identity intentionally excludes output size and material preset: one source extraction is
 * reused by every renderer preset and requested raster size until its source fingerprint or map
 * algorithm version changes.
 */
class IconMapCache(
    maximumCacheBytes: Int = DEFAULT_CACHE_BYTES,
) {
    private val lock = Any()
    private var hits = 0L
    private var misses = 0L

    private val cache = object : LruCache<IconMapCacheKey, IconMapExtraction>(maximumCacheBytes) {
        override fun sizeOf(key: IconMapCacheKey, value: IconMapExtraction): Int {
            val maps = value.maps ?: return 1
            return (maps.width.toLong() * maps.height.toLong() * MAP_BYTES_PER_PIXEL)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
                .coerceAtLeast(1)
        }
    }

    init {
        require(maximumCacheBytes in MINIMUM_CACHE_BYTES..MAXIMUM_CACHE_BYTES)
    }

    fun getOrExtract(
        key: IconMapCacheKey,
        source: Bitmap,
        extract: () -> IconMapExtraction,
    ): IconMapExtraction = synchronized(lock) {
        cache.get(key)?.let {
            hits += 1
            return@synchronized it
        }
        misses += 1
        extract().also { cache.put(key, it) }
    }

    fun clear() {
        synchronized(lock) {
            cache.evictAll()
        }
    }

    fun stats(): IconMapCacheStats = synchronized(lock) {
        IconMapCacheStats(
            cacheHits = hits,
            cacheMisses = misses,
            cachedBytes = cache.size(),
            entries = cache.snapshot().size,
        )
    }

    private companion object {
        const val MAP_BYTES_PER_PIXEL = 3
        const val DEFAULT_CACHE_BYTES = 8 * 1024 * 1024
        const val MINIMUM_CACHE_BYTES = 32 * 1024
        const val MAXIMUM_CACHE_BYTES = 64 * 1024 * 1024
    }
}

data class IconMapCacheStats(
    val cacheHits: Long,
    val cacheMisses: Long,
    val cachedBytes: Int,
    val entries: Int,
)

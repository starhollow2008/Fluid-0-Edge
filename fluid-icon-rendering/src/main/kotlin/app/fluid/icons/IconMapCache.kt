package app.fluid.icons

import java.util.concurrent.CompletableFuture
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
    private val inFlight = mutableMapOf<IconMapCacheKey, CompletableFuture<IconMapExtraction>>()
    private var hits = 0L
    private var misses = 0L
    private var generation = 0L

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
        extract: () -> IconMapExtraction,
    ): IconMapExtraction {
        var owner = false
        var ownerGeneration = 0L
        val future: CompletableFuture<IconMapExtraction>
        synchronized(lock) {
            cache.get(key)?.let {
                hits += 1
                return it
            }
            val existing = inFlight[key]
            if (existing != null) {
                hits += 1
                future = existing
            } else {
                misses += 1
                future = CompletableFuture()
                inFlight[key] = future
                ownerGeneration = generation
                owner = true
            }
        }

        if (!owner) return future.get()

        try {
            // Extraction is deliberately outside the global lock so different app icons can
            // progress concurrently. Only requests for this exact identity wait on this future.
            val result = extract()
            synchronized(lock) {
                // A cache clear invalidates writes from work that was already in flight.
                if (ownerGeneration == generation) cache.put(key, result)
                inFlight.remove(key, future)
            }
            future.complete(result)
            return result
        } catch (failure: Throwable) {
            synchronized(lock) {
                inFlight.remove(key, future)
            }
            future.completeExceptionally(failure)
            throw failure
        }
    }

    fun clear() {
        synchronized(lock) {
            generation += 1
            cache.evictAll()
        }
    }

    fun stats(): IconMapCacheStats = synchronized(lock) {
        IconMapCacheStats(
            cacheHits = hits,
            cacheMisses = misses,
            inFlightRequests = inFlight.size,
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
    val inFlightRequests: Int,
    val cachedBytes: Int,
    val entries: Int,
)

package app.fluid.icons

import android.graphics.Bitmap
import android.util.LruCache
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full identity of a generated icon raster.
 *
 * The key deliberately includes package/component identity and every input/version field that
 * can change generated pixels. Changing a source icon, map algorithm, material preset, renderer
 * implementation or output size therefore cannot accidentally reuse stale artwork.
 */
data class IconRenderCacheKey(
    val packageName: String,
    val componentName: String,
    val sourceFingerprint: String,
    val mapAlgorithmVersion: Int,
    val presetId: String,
    val presetVersion: Int,
    val rendererVersion: Int,
    val outputSize: Int,
) {
    init {
        require(packageName.isNotBlank())
        require(componentName.isNotBlank())
        require(sourceFingerprint.isNotBlank())
        require(mapAlgorithmVersion > 0)
        require(presetId.isNotBlank())
        require(presetVersion > 0)
        require(rendererVersion > 0)
        require(outputSize in 16..1024)
    }
}

data class IconRenderOutput(
    /** Cache-owned immutable bitmap; consumers must not mutate or recycle it. */
    val bitmap: Bitmap,
    val usedOriginalFallback: Boolean,
    val fallbackReason: String? = null,
)

class IconRenderRequest internal constructor(
    /** The original source bitmap available immediately while generation is pending. */
    val immediateBitmap: Bitmap,
    private val cancelRequest: () -> Unit,
) {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) cancelRequest()
    }
}

data class IconRenderCacheStats(
    val cacheHits: Long,
    val cacheMisses: Long,
    val inFlightRequests: Int,
    val cachedBytes: Int,
)

/**
 * Bounded LRU output cache plus asynchronous, per-key work deduplication.
 *
 * request() returns the original bitmap synchronously. Transformation runs on a small worker
 * pool; completion is dispatched on the caller's executor. Multiple visible rows requesting the
 * same cache key share one transform. Cancelling a row removes only its callback; shared work is
 * cancelled when the final subscriber disappears.
 */
class IconRenderCache(
    maximumCacheBytes: Int = DEFAULT_CACHE_BYTES,
    workerCount: Int = DEFAULT_WORKERS,
) : Closeable {
    private val lock = Any()
    private val executor: ExecutorService = Executors.newFixedThreadPool(workerCount)
    private val pending = mutableMapOf<IconRenderCacheKey, PendingTask>()
    private var hits = 0L
    private var misses = 0L
    private var closed = false

    private val cache = object : LruCache<IconRenderCacheKey, Bitmap>(maximumCacheBytes) {
        override fun sizeOf(key: IconRenderCacheKey, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    init {
        require(maximumCacheBytes in MINIMUM_CACHE_BYTES..MAXIMUM_CACHE_BYTES)
        require(workerCount in 1..MAXIMUM_WORKERS)
    }

    fun get(key: IconRenderCacheKey): Bitmap? = synchronized(lock) {
        check(!closed) { "Icon render cache is closed." }
        cache.get(key)
    }

    fun request(
        key: IconRenderCacheKey,
        original: Bitmap,
        callbackExecutor: Executor,
        transform: () -> Bitmap?,
        onComplete: (IconRenderOutput) -> Unit,
    ): IconRenderRequest {
        require(!original.isRecycled) { "The original icon bitmap has been recycled." }
        val subscriber = Subscriber(callbackExecutor, onComplete)
        var cached: Bitmap? = null
        var taskToStart: PendingTask? = null

        synchronized(lock) {
            check(!closed) { "Icon render cache is closed." }
            cached = cache.get(key)
            if (cached != null) {
                hits += 1
            } else {
                misses += 1
                val task = pending[key] ?: PendingTask().also {
                    pending[key] = it
                    taskToStart = it
                }
                task.subscribers += subscriber
                if (taskToStart === task) {
                    // Submit under the same lock that installs the task. A fast executor cannot
                    // complete/remove it before its Future reference has been recorded.
                    task.future = executor.submit {
                        render(key, task, original, transform)
                    }
                }
            }
        }

        cached?.let { bitmap ->
            callbackExecutor.execute {
                if (!subscriber.cancelled.get()) {
                    subscriber.callback(IconRenderOutput(bitmap, usedOriginalFallback = false))
                }
            }
        }

        return IconRenderRequest(original) {
            subscriber.cancelled.set(true)
            synchronized(lock) {
                val task = pending[key] ?: return@synchronized
                task.subscribers.remove(subscriber)
                if (task.subscribers.isEmpty()) {
                    pending.remove(key)
                    task.future?.cancel(true)
                }
            }
        }
    }

    fun stats(): IconRenderCacheStats = synchronized(lock) {
        IconRenderCacheStats(
            cacheHits = hits,
            cacheMisses = misses,
            inFlightRequests = pending.size,
            cachedBytes = cache.size(),
        )
    }

    /** Clears cached rasters without interrupting a transform currently being shared. */
    fun clear() {
        synchronized(lock) {
            check(!closed) { "Icon render cache is closed." }
            cache.evictAll()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            pending.values.forEach { task -> task.future?.cancel(true) }
            pending.clear()
            cache.evictAll()
        }
        executor.shutdownNow()
    }

    private fun render(
        key: IconRenderCacheKey,
        task: PendingTask,
        original: Bitmap,
        transform: () -> Bitmap?,
    ) {
        val generated = try {
            transform()?.takeUnless { it.isRecycled }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Exception) {
            null
        }

        val subscribers: List<Subscriber>
        val result = generated ?: original
        val fallback = generated == null

        synchronized(lock) {
            if (pending[key] !== task) {
                // Every subscriber cancelled or the cache was closed while the task ran.
                return
            }
            if (!closed && !fallback) cache.put(key, result)
            subscribers = task.subscribers.toList()
            pending.remove(key)
        }

        val output = IconRenderOutput(
            bitmap = result,
            usedOriginalFallback = fallback,
            fallbackReason = if (fallback) "Icon transformation failed or was cancelled." else null,
        )
        subscribers.forEach { subscriber ->
            if (!subscriber.cancelled.get()) {
                subscriber.executor.execute {
                    if (!subscriber.cancelled.get()) subscriber.callback(output)
                }
            }
        }
    }

    private class PendingTask {
        val subscribers = CopyOnWriteArrayList<Subscriber>()
        @Volatile var future: Future<*>? = null
    }

    private class Subscriber(
        val executor: Executor,
        val callback: (IconRenderOutput) -> Unit,
    ) {
        val cancelled = AtomicBoolean(false)
    }

    private companion object {
        const val DEFAULT_CACHE_BYTES = 24 * 1024 * 1024
        const val MINIMUM_CACHE_BYTES = 64 * 1024
        const val MAXIMUM_CACHE_BYTES = 128 * 1024 * 1024
        const val DEFAULT_WORKERS = 2
        const val MAXIMUM_WORKERS = 4
    }
}

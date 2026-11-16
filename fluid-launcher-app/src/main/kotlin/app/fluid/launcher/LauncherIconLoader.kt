package app.fluid.launcher

import android.content.pm.PackageManager
import android.util.LruCache
import app.fluid.icons.DimensionalIconPipeline
import app.fluid.icons.DimensionalIconPreset
import app.fluid.icons.IconMapCache
import app.fluid.icons.IconRenderCache
import app.fluid.icons.IconRenderOutput
import app.fluid.icons.IconRenderRequest
import app.fluid.icons.NormalizedIcon
import app.fluid.icons.PackageManagerIconSource
import java.io.Closeable
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Loads and renders one launcher's app icon without doing package/drawable work on the UI thread.
 *
 * Only rows composed by LazyColumn request icons, so work is limited to visible and nearby-
 * prefetched rows. Favorites are composed before the alphabetical index and enter the priority
 * queue first. Requests for the same package/component/revision share normalization; the
 * dimensional pipeline then deduplicates map extraction and raster rendering by full cache key.
 */
internal class LauncherIconLoader private constructor(
    private val sourceLoader: (LauncherApp) -> NormalizedIcon?,
    private val callbackExecutor: Executor,
    private val mapCache: IconMapCache,
    private val renderCache: IconRenderCache,
) : Closeable {
    constructor(
        packageManager: PackageManager,
        callbackExecutor: Executor,
    ) : this(
        sourceLoader = sourceFor(packageManager),
        callbackExecutor = callbackExecutor,
        mapCache = IconMapCache(),
        renderCache = IconRenderCache(),
    )

    internal constructor(
        sourceLoader: (LauncherApp) -> NormalizedIcon?,
        callbackExecutor: Executor,
    ) : this(sourceLoader, callbackExecutor, IconMapCache(), IconRenderCache())

    private val pipeline = DimensionalIconPipeline(
        mapCache = mapCache,
        cache = renderCache,
    )
    private val sourceCache = object : LruCache<SourceKey, NormalizedIcon>(MAX_SOURCE_CACHE_BYTES) {
        override fun sizeOf(key: SourceKey, value: NormalizedIcon): Int =
            value.bitmap.allocationByteCount.coerceAtLeast(1)
    }
    private val sourceLoads = ConcurrentHashMap<SourceKey, CompletableFuture<NormalizedIcon?>>()
    private val sequence = AtomicLong()
    private val closed = AtomicBoolean(false)
    private val workers = ThreadPoolExecutor(
        WORKER_COUNT,
        WORKER_COUNT,
        0L,
        TimeUnit.MILLISECONDS,
        PriorityBlockingQueue<Runnable>(),
        ThreadFactory { runnable ->
            Thread(runnable, "FluidLauncherIcon-${sequence.incrementAndGet()}").apply {
                priority = Thread.NORM_PRIORITY - 1
            }
        },
    )

    /**
     * Starts an asynchronous request. The first callback contains the normalized original icon;
     * a later callback replaces it with the dimensional result or the original fallback.
     */
    fun request(
        app: LauncherApp,
        favorite: Boolean,
        onUpdate: (IconRenderOutput) -> Unit,
    ): LauncherIconRequest {
        check(!closed.get()) { "Launcher icon loader is closed." }
        val request = LauncherIconRequest()
        val task = PriorityFutureTask(
            priority = if (favorite) FAVORITE_PRIORITY else VISIBLE_PRIORITY,
            sequence = sequence.incrementAndGet(),
        ) {
            loadAndRender(app, request, onUpdate)
        }
        request.attachSourceTask(task)
        try {
            workers.execute(task)
        } catch (_: RuntimeException) {
            request.cancel()
        }
        return request
    }

    fun stats(): LauncherIconLoaderStats =
        LauncherIconLoaderStats(
            sourceCacheEntries = sourceCache.snapshot().size,
            sourceCacheBytes = sourceCache.size(),
            sourceLoadsInFlight = sourceLoads.size,
            mapCache = mapCache.stats(),
            rasterCache = renderCache.stats(),
        )

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        workers.shutdownNow()
        sourceLoads.values.forEach { it.complete(null) }
        sourceLoads.clear()
        sourceCache.evictAll()
        renderCache.close()
        mapCache.clear()
    }

    private fun loadAndRender(
        app: LauncherApp,
        request: LauncherIconRequest,
        onUpdate: (IconRenderOutput) -> Unit,
    ) {
        val normalized = loadNormalizedSource(app) ?: return
        if (request.isCancelled || closed.get() || Thread.currentThread().isInterrupted) return

        // A changed package update time creates a new source revision even when the app reuses
        // identical pixels. Old package builds therefore cannot be mistaken for the new source.
        val versionedSource = normalized.copy(
            sourceFingerprint = "${app.packageLastUpdateTime}:${normalized.sourceFingerprint}",
        )

        callbackExecutor.execute {
            if (!request.isCancelled && !closed.get()) {
                onUpdate(
                    IconRenderOutput(
                        bitmap = normalized.bitmap,
                        usedOriginalFallback = true,
                        fallbackReason = "Original icon shown while dimensional rendering is pending.",
                    ),
                )
            }
        }
        if (request.isCancelled || closed.get() || Thread.currentThread().isInterrupted) return

        val renderRequest = pipeline.request(
            packageName = app.packageName,
            componentName = app.className,
            normalized = versionedSource,
            preset = DimensionalIconPreset.CERAMIC,
            callbackExecutor = callbackExecutor,
            onComplete = { output ->
                if (!request.isCancelled && !closed.get()) onUpdate(output)
            },
        )
        request.attachRenderRequest(renderRequest)
    }

    private fun loadNormalizedSource(app: LauncherApp): NormalizedIcon? {
        val key = SourceKey(
            appId = app.id,
            packageLastUpdateTime = app.packageLastUpdateTime,
            sourceSize = ICON_SOURCE_SIZE,
        )
        sourceCache.get(key)?.let { return it }

        val created = CompletableFuture<NormalizedIcon?>()
        val existing = sourceLoads.putIfAbsent(key, created)
        if (existing != null) {
            return try {
                existing.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (_: Exception) {
                null
            }
        }

        val loaded = try {
            sourceLoader(app)
        } catch (_: Exception) {
            null
        }
        if (!Thread.currentThread().isInterrupted && loaded != null && !closed.get()) {
            sourceCache.put(key, loaded)
        }
        created.complete(loaded)
        sourceLoads.remove(key, created)
        return loaded
    }

    private data class SourceKey(
        val appId: String,
        val packageLastUpdateTime: Long,
        val sourceSize: Int,
    )

    private class PriorityFutureTask(
        private val priority: Int,
        private val sequence: Long,
        action: () -> Unit,
    ) : java.util.concurrent.FutureTask<Unit>(Callable {
        action()
        Unit
    }), Comparable<PriorityFutureTask> {
        override fun compareTo(other: PriorityFutureTask): Int {
            val byPriority = priority.compareTo(other.priority)
            return if (byPriority != 0) byPriority else sequence.compareTo(other.sequence)
        }
    }

    private companion object {
        fun sourceFor(packageManager: PackageManager): (LauncherApp) -> NormalizedIcon? {
            val source = PackageManagerIconSource(packageManager)
            return { app ->
                source.loadActivityIcon(
                    packageName = app.packageName,
                    className = app.className,
                    requestedSize = ICON_SOURCE_SIZE,
                )
            }
        }

        const val ICON_SOURCE_SIZE = 96
        const val MAX_SOURCE_CACHE_BYTES = 4 * 1024 * 1024
        const val FAVORITE_PRIORITY = 0
        const val VISIBLE_PRIORITY = 10
        const val WORKER_COUNT = 2
    }
}

/** A composition-owned subscription; cancelling detaches from both source and render work. */
internal class LauncherIconRequest {
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var sourceTask: Future<*>? = null

    @Volatile
    private var renderRequest: IconRenderRequest? = null

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        sourceTask?.cancel(true)
        renderRequest?.cancel()
    }

    internal fun attachSourceTask(task: Future<*>) {
        sourceTask = task
        if (isCancelled) task.cancel(true)
    }

    internal fun attachRenderRequest(request: IconRenderRequest) {
        renderRequest = request
        if (isCancelled) request.cancel()
    }
}

internal data class LauncherIconLoaderStats(
    val sourceCacheEntries: Int,
    val sourceCacheBytes: Int,
    val sourceLoadsInFlight: Int,
    val mapCache: app.fluid.icons.IconMapCacheStats,
    val rasterCache: app.fluid.icons.IconRenderCacheStats,
)

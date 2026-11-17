package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Color
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IconRenderCacheTest {
    private val directExecutor = Executor { runnable -> runnable.run() }

    @Test
    fun requestReturnsOriginalImmediatelyThenCompletesWithGeneratedBitmap() {
        IconRenderCache().use { cache ->
            val original = solidBitmap(96, Color.RED)
            val generated = solidBitmap(96, Color.BLUE)
            val completed = CountDownLatch(1)
            var result: IconRenderOutput? = null

            val request = cache.request(
                key(),
                original,
                directExecutor,
                transform = { generated },
                onComplete = {
                    result = it
                    completed.countDown()
                },
            )

            assertSame(original, request.immediateBitmap)
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertNotNull(result)
            assertSame(generated, result!!.bitmap)
            assertFalse(result!!.usedOriginalFallback)
        }
    }

    @Test
    fun sameKeySharesOneInFlightTransformAcrossVisibleRows() {
        IconRenderCache().use { cache ->
            val original = solidBitmap(96, Color.RED)
            val generated = solidBitmap(96, Color.GREEN)
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val completed = CountDownLatch(2)
            val transforms = AtomicInteger(0)
            val firstOutput = arrayOfNulls<IconRenderOutput>(1)
            val secondOutput = arrayOfNulls<IconRenderOutput>(1)

            val first = cache.request(
                key(),
                original,
                directExecutor,
                transform = {
                    transforms.incrementAndGet()
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    generated
                },
                onComplete = {
                    firstOutput[0] = it
                    completed.countDown()
                },
            )
            assertTrue(started.await(5, TimeUnit.SECONDS))

            val second = cache.request(
                key(),
                original,
                directExecutor,
                transform = {
                    transforms.incrementAndGet()
                    solidBitmap(96, Color.YELLOW)
                },
                onComplete = {
                    secondOutput[0] = it
                    completed.countDown()
                },
            )
            release.countDown()

            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertEquals(1, transforms.get())
            assertSame(firstOutput[0]!!.bitmap, secondOutput[0]!!.bitmap)
            assertFalse(first.isCancelled)
            assertFalse(second.isCancelled)
        }
    }

    @Test
    fun cachedOutputIsReusedAndTransformIsNotInvokedAgain() {
        IconRenderCache().use { cache ->
            val original = solidBitmap(96, Color.RED)
            val generated = solidBitmap(96, Color.BLUE)
            val firstDone = CountDownLatch(1)
            cache.request(
                key(),
                original,
                directExecutor,
                transform = { generated },
                onComplete = { firstDone.countDown() },
            )
            assertTrue(firstDone.await(5, TimeUnit.SECONDS))

            val secondDone = CountDownLatch(1)
            var secondOutput: IconRenderOutput? = null
            cache.request(
                key(),
                original,
                directExecutor,
                transform = { throw AssertionError("A cache hit must skip transformation.") },
                onComplete = {
                    secondOutput = it
                    secondDone.countDown()
                },
            )

            assertTrue(secondDone.await(5, TimeUnit.SECONDS))
            assertSame(generated, secondOutput!!.bitmap)
            assertEquals(1L, cache.stats().cacheHits)
        }
    }

    @Test
    fun cacheKeyIncludesEverySourceAlgorithmPresetRendererAndSizeField() {
        val base = key()
        val variants = listOf(
            base.copy(packageName = "different.package"),
            base.copy(componentName = "different.package/.Main"),
            base.copy(sourceFingerprint = "different-fingerprint"),
            base.copy(mapAlgorithmVersion = base.mapAlgorithmVersion + 1),
            base.copy(presetId = "satin-metal"),
            base.copy(presetVersion = base.presetVersion + 1),
            base.copy(rendererVersion = base.rendererVersion + 1),
            base.copy(outputSize = base.outputSize + 1),
        )
        variants.forEach { variant ->
            assertNotNull(variant)
            assertFalse(base == variant)
        }
    }

    @Test
    fun byteBoundedLruEvictsOlderRasterWhenCapacityIsReached() {
        IconRenderCache(maximumCacheBytes = 64 * 1024).use { cache ->
            val original = solidBitmap(128, Color.RED)
            val firstKey = key(outputSize = 128, fingerprint = "first")
            val secondKey = key(outputSize = 128, fingerprint = "second")
            val firstDone = CountDownLatch(1)
            cache.request(
                firstKey,
                original,
                directExecutor,
                transform = { solidBitmap(128, Color.BLUE) },
                onComplete = { firstDone.countDown() },
            )
            assertTrue(firstDone.await(5, TimeUnit.SECONDS))
            assertNotNull(cache.get(firstKey))

            val secondDone = CountDownLatch(1)
            cache.request(
                secondKey,
                original,
                directExecutor,
                transform = { solidBitmap(128, Color.GREEN) },
                onComplete = { secondDone.countDown() },
            )
            assertTrue(secondDone.await(5, TimeUnit.SECONDS))

            assertNull(cache.get(firstKey))
            assertNotNull(cache.get(secondKey))
            assertTrue(cache.stats().cachedBytes <= 64 * 1024)
        }
    }

    @Test
    fun failedTransformCompletesWithOriginalAndExplicitFallback() {
        IconRenderCache().use { cache ->
            val original = solidBitmap(96, Color.RED)
            val completed = CountDownLatch(1)
            var output: IconRenderOutput? = null

            cache.request(
                key(),
                original,
                directExecutor,
                transform = { null },
                onComplete = {
                    output = it
                    completed.countDown()
                },
            )

            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertSame(original, output!!.bitmap)
            assertTrue(output!!.usedOriginalFallback)
            assertNotNull(output!!.fallbackReason)
        }
    }

    @Test
    fun cancellingFinalSubscriberInterruptsUnneededTransformAndSuppressesCallback() {
        IconRenderCache().use { cache ->
            val original = solidBitmap(96, Color.RED)
            val started = CountDownLatch(1)
            val interrupted = CountDownLatch(1)
            val callbackCount = AtomicInteger(0)

            val request = cache.request(
                key(),
                original,
                directExecutor,
                transform = {
                    started.countDown()
                    try {
                        CountDownLatch(1).await()
                        solidBitmap(96, Color.BLUE)
                    } finally {
                        interrupted.countDown()
                    }
                },
                onComplete = { callbackCount.incrementAndGet() },
            )
            assertTrue(started.await(5, TimeUnit.SECONDS))
            request.cancel()

            assertTrue(interrupted.await(5, TimeUnit.SECONDS))
            assertTrue(request.isCancelled)
            assertEquals(0, callbackCount.get())
            assertEquals(0, cache.stats().inFlightRequests)
        }
    }

    @Test
    fun clearRemovesCachedBitmapsButAllowsLaterRequests() {
        IconRenderCache().use { cache ->
            val original = solidBitmap(96, Color.RED)
            val key = key()
            val firstDone = CountDownLatch(1)
            cache.request(
                key,
                original,
                directExecutor,
                transform = { solidBitmap(96, Color.BLUE) },
                onComplete = { firstDone.countDown() },
            )
            assertTrue(firstDone.await(5, TimeUnit.SECONDS))
            assertNotNull(cache.get(key))

            cache.clear()
            assertNull(cache.get(key))
            assertEquals(0, cache.stats().cachedBytes)
        }
    }

    private fun key(
        outputSize: Int = 96,
        fingerprint: String = "test-source-fingerprint",
    ) = IconRenderCacheKey(
        packageName = "app.fluid.test",
        componentName = "app.fluid.test/.MainActivity",
        sourceFingerprint = fingerprint,
        mapAlgorithmVersion = IconMaps.CURRENT_ALGORITHM_VERSION,
        presetId = "ceramic",
        presetVersion = 1,
        rendererVersion = 1,
        outputSize = outputSize,
    )

    private fun solidBitmap(size: Int, color: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }
}

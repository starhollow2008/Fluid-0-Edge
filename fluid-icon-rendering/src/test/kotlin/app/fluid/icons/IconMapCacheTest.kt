package app.fluid.icons

import android.graphics.Bitmap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IconMapCacheTest {
    @Test
    fun sameSourceAndAlgorithmReuseTheMapExtraction() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val cache = IconMapCache()
        val calls = AtomicInteger()
        val key = key()

        val first = cache.getOrExtract(key) {
            calls.incrementAndGet()
            IconMapExtraction(null, "fixture fallback")
        }
        val second = cache.getOrExtract(key) {
            calls.incrementAndGet()
            error("Identical map key should hit the cache.")
        }

        assertSame(first, second)
        assertEquals(1, calls.get())
        assertEquals(1L, cache.stats().cacheMisses)
        assertEquals(1L, cache.stats().cacheHits)
        source.recycle()
    }

    @Test
    fun sourceFingerprintAndAlgorithmVersionInvalidateMapCache() {
        val cache = IconMapCache()
        val calls = AtomicInteger()

        listOf(
            key(fingerprint = "source-a"),
            key(fingerprint = "source-b"),
            key(fingerprint = "source-b", algorithmVersion = 2),
        ).forEach { current ->
            cache.getOrExtract(current) {
                calls.incrementAndGet()
                IconMapExtraction(null, "not renderable fixture")
            }
        }

        assertEquals(3, calls.get())
        assertEquals(3, cache.stats().entries)
    }

    @Test
    fun duplicateConcurrentLookupsShareOneExtraction() {
        val cache = IconMapCache()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val key = key()
        try {
            val first = pool.submit<IconMapExtraction> {
                cache.getOrExtract(key) {
                    calls.incrementAndGet()
                    started.countDown()
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    IconMapExtraction(null, "fixture")
                }
            }
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val second = pool.submit<IconMapExtraction> {
                cache.getOrExtract(key) {
                    calls.incrementAndGet()
                    IconMapExtraction(null, "duplicate must not run")
                }
            }
            release.countDown()
            assertSame(
                first.get(5, java.util.concurrent.TimeUnit.SECONDS),
                second.get(5, java.util.concurrent.TimeUnit.SECONDS),
            )
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun differentSourceKeysCanExtractConcurrently() {
        val cache = IconMapCache()
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit {
                cache.getOrExtract(key(fingerprint = "first")) {
                    started.countDown()
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    IconMapExtraction(null, "first")
                }
            }
            val second = pool.submit {
                cache.getOrExtract(key(fingerprint = "second")) {
                    started.countDown()
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    IconMapExtraction(null, "second")
                }
            }
            assertTrue(
                "Unrelated icon extraction was serialized",
                started.await(5, java.util.concurrent.TimeUnit.SECONDS),
            )
            release.countDown()
            first.get(5, java.util.concurrent.TimeUnit.SECONDS)
            second.get(5, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun clearDuringExtractionPreventsStaleResultFromRepopulatingCache() {
        val cache = IconMapCache()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val pending = pool.submit {
                cache.getOrExtract(key()) {
                    started.countDown()
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    IconMapExtraction(null, "old in-flight value")
                }
            }
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            cache.clear()
            release.countDown()
            pending.get(5, java.util.concurrent.TimeUnit.SECONDS)

            assertEquals(0, cache.stats().entries)
            assertEquals(0, cache.stats().cachedBytes)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun cacheClearDropsMapEntriesAndAllowsRecomputation() {
        val cache = IconMapCache()
        val calls = AtomicInteger()
        val key = key()

        repeat(2) {
            cache.getOrExtract(key) {
                calls.incrementAndGet()
                IconMapExtraction(null, "fixture")
            }
        }
        cache.clear()
        cache.getOrExtract(key) {
            calls.incrementAndGet()
            IconMapExtraction(null, "fixture")
        }

        assertEquals(2, calls.get())
        assertEquals(1, cache.stats().entries)
        assertTrue(cache.stats().cachedBytes > 0)
    }

    private fun key(
        fingerprint: String = "stable-source",
        algorithmVersion: Int = IconMaps.CURRENT_ALGORITHM_VERSION,
    ) = IconMapCacheKey(
        packageName = "app.fluid.sample",
        componentName = "app.fluid.sample/.MainActivity",
        sourceFingerprint = fingerprint,
        algorithmVersion = algorithmVersion,
    )
}

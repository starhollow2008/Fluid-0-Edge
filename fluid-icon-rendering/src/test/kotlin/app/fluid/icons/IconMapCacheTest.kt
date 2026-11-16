package app.fluid.icons

import android.graphics.Bitmap
import java.util.concurrent.atomic.AtomicInteger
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

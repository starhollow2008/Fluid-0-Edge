package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Color
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DimensionalIconPipelineTest {
    private val directExecutor = Executor { runnable -> runnable.run() }

    @Test
    fun normalizedSourceIsReturnedImmediatelyAndRenderedAsynchronously() {
        IconRenderCache().use { cache ->
            val original = sourceIcon()
            val normalized = normalized(original)
            val pipeline = DimensionalIconPipeline(cache = cache)
            val completed = CountDownLatch(1)
            var output: IconRenderOutput? = null

            val request = pipeline.request(
                packageName = "app.fluid.sample",
                componentName = "app.fluid.sample/.MainActivity",
                normalized = normalized,
                preset = DimensionalIconPreset.CERAMIC,
                callbackExecutor = directExecutor,
                onComplete = {
                    output = it
                    completed.countDown()
                },
            )

            assertSame(original, request.immediateBitmap)
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertFalse(output!!.usedOriginalFallback)
            assertTrue(output!!.bitmap.width <= 512)
        }
    }

    @Test
    fun ambiguousSourceUsesOriginalIconAndReportsFallback() {
        IconRenderCache().use { cache ->
            val original = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
            }
            val pipeline = DimensionalIconPipeline(cache = cache)
            val completed = CountDownLatch(1)
            var output: IconRenderOutput? = null

            pipeline.request(
                packageName = "app.fluid.sample",
                componentName = "app.fluid.sample/.OpaqueActivity",
                normalized = normalized(original),
                preset = DimensionalIconPreset.SATIN_METAL,
                callbackExecutor = directExecutor,
                onComplete = {
                    output = it
                    completed.countDown()
                },
            )

            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertTrue(output!!.usedOriginalFallback)
            assertSame(original, output!!.bitmap)
        }
    }

    private fun normalized(bitmap: Bitmap): NormalizedIcon {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val bytes = ByteArray(pixels.size * 4)
        java.nio.ByteBuffer.wrap(bytes).asIntBuffer().put(pixels)
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return NormalizedIcon(
            bitmap = bitmap,
            sourceFingerprint = fingerprint,
            originalWidth = bitmap.width,
            originalHeight = bitmap.height,
            wasDownsampled = false,
        )
    }

    private fun sourceIcon(): Bitmap =
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply {
            val pixels = IntArray(96 * 96) { index ->
                val x = index % 96
                val y = index / 96
                val dx = x - 48f
                val dy = y - 48f
                if (dx * dx + dy * dy <= 32f * 32f) {
                    Color.rgb(40, 125, 220)
                } else {
                    Color.TRANSPARENT
                }
            }
            setPixels(pixels, 0, 96, 0, 0, 96, 96)
        }
}

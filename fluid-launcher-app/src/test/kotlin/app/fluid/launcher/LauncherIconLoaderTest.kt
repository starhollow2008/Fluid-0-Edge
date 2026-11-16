package app.fluid.launcher

import android.graphics.Bitmap
import android.graphics.Color
import app.fluid.icons.NormalizedIcon
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LauncherIconLoaderTest {
    @Test
    fun duplicateRowsShareSourceLoadAndReceiveOriginalBeforeRenderedResult() {
        val sourceStarted = CountDownLatch(1)
        val allowSourceToFinish = CountDownLatch(1)
        val sourceCalls = AtomicInteger()
        val normalized = normalizedIcon()
        val outputs = Collections.synchronizedList(mutableListOf<app.fluid.icons.IconRenderOutput>())
        val completed = CountDownLatch(4)
        val loader = LauncherIconLoader(
            sourceLoader = {
                assertFalse("Icon source must not run on the main thread", Thread.currentThread().name == "main")
                sourceCalls.incrementAndGet()
                sourceStarted.countDown()
                allowSourceToFinish.await(5, TimeUnit.SECONDS)
                normalized
            },
            callbackExecutor = DIRECT_EXECUTOR,
        )
        try {
            val app = app()
            val first = loader.request(app, favorite = true) {
                outputs += it
                completed.countDown()
            }
            assertTrue("First source request did not start", sourceStarted.await(5, TimeUnit.SECONDS))

            val second = loader.request(app, favorite = false) {
                outputs += it
                completed.countDown()
            }
            allowSourceToFinish.countDown()

            assertTrue("Both rows did not receive original and final icon callbacks", completed.await(10, TimeUnit.SECONDS))
            assertEquals("Duplicate rows should normalize the same source only once", 1, sourceCalls.get())
            assertTrue(outputs.count { it.bitmap === normalized.bitmap } >= 2)
            assertTrue("An original icon should be shown while rendering is pending", outputs.any { it.usedOriginalFallback })
            assertEquals(0, loader.stats().sourceLoadsInFlight)

            first.cancel()
            second.cancel()
        } finally {
            allowSourceToFinish.countDown()
            loader.close()
        }
    }

    @Test
    fun changedPackageRevisionDoesNotReuseNormalizedSourceFromPreviousInstall() {
        val sourceCalls = AtomicInteger()
        val callbackCount = AtomicInteger()
        val completed = CountDownLatch(4)
        val normalized = normalizedIcon()
        val loader = LauncherIconLoader(
            sourceLoader = {
                sourceCalls.incrementAndGet()
                normalized.copy(sourceFingerprint = "same-pixels")
            },
            callbackExecutor = DIRECT_EXECUTOR,
        )
        try {
            val original = app(packageLastUpdateTime = 100L)
            val updated = original.copy(packageLastUpdateTime = 200L)

            val first = loader.request(original, favorite = false) {
                callbackCount.incrementAndGet()
                completed.countDown()
            }
            val second = loader.request(updated, favorite = false) {
                callbackCount.incrementAndGet()
                completed.countDown()
            }

            assertTrue("Versioned icon requests did not complete", completed.await(10, TimeUnit.SECONDS))
            assertEquals("Package update revisions must trigger a fresh source lookup", 2, sourceCalls.get())
            assertEquals(4, callbackCount.get())
            first.cancel()
            second.cancel()
        } finally {
            loader.close()
        }
    }

    @Test
    fun cancellingAComposedRowPreventsLateUiCallbacks() {
        val sourceStarted = CountDownLatch(1)
        val allowSourceToFinish = CountDownLatch(1)
        val callbackCount = AtomicInteger()
        val callbackReceived = CountDownLatch(1)
        val loader = LauncherIconLoader(
            sourceLoader = {
                sourceStarted.countDown()
                try {
                    allowSourceToFinish.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                normalizedIcon()
            },
            callbackExecutor = DIRECT_EXECUTOR,
        )
        try {
            val request = loader.request(app(), favorite = false) {
                callbackCount.incrementAndGet()
                callbackReceived.countDown()
            }
            assertTrue("Icon source did not begin", sourceStarted.await(5, TimeUnit.SECONDS))
            request.cancel()
            allowSourceToFinish.countDown()

            assertFalse(
                "Cancelled row must not receive a late icon callback",
                callbackReceived.await(150, TimeUnit.MILLISECONDS),
            )
            assertEquals(0, callbackCount.get())
        } finally {
            allowSourceToFinish.countDown()
            loader.close()
        }
    }

    private fun app(packageLastUpdateTime: Long = 100L) = LauncherApp(
        id = "example.app/example.app.MainActivity",
        packageName = "example.app",
        className = "example.app.MainActivity",
        label = "Example",
        isSystemApp = false,
        packageLastUpdateTime = packageLastUpdateTime,
    )

    private fun normalizedIcon(): NormalizedIcon {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(size * size) { index ->
            val x = index % size
            val y = index / size
            val dx = x - size / 2f
            val dy = y - size / 2f
            if (dx * dx + dy * dy <= 34f * 34f) Color.rgb(45, 125, 220)
            else Color.TRANSPARENT
        }
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
        return NormalizedIcon(
            bitmap = bitmap,
            sourceFingerprint = "test-source-fingerprint",
            originalWidth = size,
            originalHeight = size,
            wasDownsampled = false,
        )
    }

    private companion object {
        val DIRECT_EXECUTOR = Executor { command -> command.run() }
    }
}

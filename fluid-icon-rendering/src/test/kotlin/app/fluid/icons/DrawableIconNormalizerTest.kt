package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import org.robolectric.RuntimeEnvironment
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DrawableIconNormalizerTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun bitmapDrawableNormalizesToBoundedSquareWithStableFingerprint() {
        val source = Bitmap.createBitmap(400, 180, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(235, 70, 55))
        }
        val drawable = BitmapDrawable(context.resources, source)
        val normalizer = DrawableIconNormalizer(defaultSize = 96)

        val first = normalizer.normalize(drawable)
        val second = normalizer.normalize(drawable)

        assertEquals(96, first.bitmap.width)
        assertEquals(96, first.bitmap.height)
        assertEquals(64, first.sourceFingerprint.length)
        assertEquals(first.sourceFingerprint, second.sourceFingerprint)
        assertTrue(first.wasDownsampled)
    }

    @Test
    fun vectorPathDrawableUsesPlatformRasterizationPath() {
        val normalized = DrawableIconNormalizer().normalize(vectorDrawable(), 80)
        assertEquals(80, normalized.bitmap.width)
        assertEquals(80, normalized.bitmap.height)
        assertTrue(normalized.bitmap.hasAlpha())
        assertFalse(normalized.bitmap.isRecycled)
    }

    @Test
    fun adaptiveIconDrawableKeepsItsBackgroundAndForegroundLayers() {
        val foreground = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val adaptive = AdaptiveIconDrawable(
            ColorDrawable(Color.rgb(30, 90, 180)),
            BitmapDrawable(context.resources, foreground),
        )

        val normalized = DrawableIconNormalizer().normalize(adaptive, 96)
        val originalBounds = Rect(1, 2, 23, 24)
        adaptive.bounds = originalBounds

        val normalized = DrawableIconNormalizer().normalize(adaptive, 96)

        assertEquals(96, normalized.bitmap.width)
        assertEquals(96, normalized.bitmap.height)
        assertEquals(originalBounds, adaptive.bounds)
        assertEquals(64, normalized.sourceFingerprint.length)
        assertNotEquals(0L, normalized.bitmap.allocationByteCount.toLong())
    }


    private fun vectorDrawable(): Drawable {
        val xml = """
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                android:width="24dp"
                android:height="24dp"
                android:viewportWidth="24"
                android:viewportHeight="24">
                <path
                    android:fillColor="#FFFF453A"
                    android:pathData="M12,2 L22,20 L2,20 Z" />
                <path
                    android:fillColor="#FFFFFFFF"
                    android:pathData="M11,8 L13,8 L13,14 L11,14 Z M11,16 L13,16 L13,18 L11,18 Z" />
            </vector>
        """.trimIndent()
        val path = Path().apply {
            moveTo(12f, 2f)
            lineTo(22f, 20f)
            lineTo(2f, 20f)
            close()
        }
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 69, 58)
                style = Paint.Style.FILL
            }
            override fun draw(canvas: Canvas) {
                val bounds = bounds
                val scale = minOf(bounds.width() / 24f, bounds.height() / 24f)
                val save = canvas.save()
                canvas.translate(bounds.left + (bounds.width() - 24f * scale) / 2f,
                    bounds.top + (bounds.height() - 24f * scale) / 2f)
                canvas.scale(scale, scale)
                canvas.drawPath(path, paint)
                paint.color = Color.WHITE
                canvas.drawRect(11f, 8f, 13f, 14f, paint)
                canvas.drawRect(11f, 16f, 13f, 18f, paint)
                canvas.restoreToCount(save)
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
                paint.colorFilter = colorFilter
            }
            @Suppress("DEPRECATION")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
            override fun getIntrinsicWidth(): Int = 24
            override fun getIntrinsicHeight(): Int = 24
        }
    }

    @Test
    fun requestedSizeAndInputDimensionBoundsAreEnforced() {
        val normalizer = DrawableIconNormalizer(maximumSize = 128)
        val drawable = ColorDrawable(Color.RED)

        assertEquals(128, normalizer.normalize(drawable, 128).bitmap.width)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            normalizer.normalize(drawable, 129)
        }
    }
}

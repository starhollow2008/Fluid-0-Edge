package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import org.robolectric.RuntimeEnvironment
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun vectorDrawableUsesPlatformRasterizationPath() {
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
        val center = normalized.bitmap.getPixel(48, 48)

        assertEquals(96, normalized.bitmap.width)
        assertEquals(96, normalized.bitmap.height)
        assertTrue(Color.alpha(center) > 0)
        assertEquals(64, normalized.sourceFingerprint.length)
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
        val parser = Xml.newPullParser().apply {
            setInput(StringReader(xml))
        }
        return Drawable.createFromXml(context.resources, parser)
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

package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IconMapExtractorTest {
    @Test
    fun transparentSilhouetteProducesDeterministicBoundedMaps() {
        val source = circleIcon()
        val extractor = IconMapExtractor(maximumInputDimension = 96)

        val first = extractor.extract(source)
        val second = extractor.extract(source)

        assertNotNull(first.maps)
        assertFalse(first.shouldUseOriginal)
        assertEquals(IconSegmentation.SOURCE_ALPHA, first.maps!!.segmentation)
        assertEquals(96, first.maps.width)
        assertEquals(96, first.maps.height)
        assertArrayEquals(first.maps.silhouette, second.maps!!.silhouette)
        assertArrayEquals(first.maps.heightMap, second.maps.heightMap)
        assertArrayEquals(first.maps.depthMap, second.maps.depthMap)
        assertEquals(first.maps.confidence, second.maps.confidence, 0f)
        assertTrue(first.maps.confidence in IconMaps.MIN_RENDER_CONFIDENCE..1f)
    }

    @Test
    fun oversizedSourceIsDownsampledBeforeMapAllocation() {
        val source = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            Canvas(this).drawCircle(
                512f,
                256f,
                180f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.CYAN },
            )
        }

        val extraction = IconMapExtractor(maximumInputDimension = 128).extract(source)
        assertNotNull(extraction.maps)
        assertEquals(128, extraction.maps!!.width)
        assertEquals(64, extraction.maps.height)
        assertEquals(128 * 64, extraction.maps.silhouette.size)
    }

    @Test
    fun ambiguousSolidOpaqueInputUsesOriginalFallback() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }

        val extraction = IconMapExtractor().extract(source)
        assertNull(extraction.maps)
        assertTrue(extraction.shouldUseOriginal)
        assertNotNull(extraction.fallbackReason)
    }

    @Test
    fun recycledSourceIsRejectedWithoutAllocatingMaps() {
        val source = circleIcon()
        source.recycle()

        val extraction = IconMapExtractor().extract(source)
        assertTrue(extraction.shouldUseOriginal)
        assertNotNull(extraction.fallbackReason)
    }

    @Test
    fun outputDimensionsNeverExceedConfiguredBound() {
        val source = circleIcon(size = 128)
        val extraction = IconMapExtractor(maximumInputDimension = 64).extract(source)

        assertNotNull(extraction.maps)
        assertEquals(64, extraction.maps!!.width)
        assertEquals(64, extraction.maps.height)
    }

    private fun circleIcon(size: Int = 96): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            Canvas(this).drawCircle(
                size / 2f,
                size / 2f,
                size * 0.34f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(45, 125, 220) },
            )
        }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoftwareDimensionalIconRendererTest {
    @Test
    fun ceramicAndSatinMetalProduceDifferentStableRasters() {
        val source = createSource()
        val maps = IconMapExtractor().extract(source).maps
        assertNotNull(maps)
        val renderer = SoftwareDimensionalIconRenderer()

        val ceramic = renderer.render(source, maps!!, DimensionalIconPreset.CERAMIC, 96)
        val metal = renderer.render(source, maps, DimensionalIconPreset.SATIN_METAL, 96)
        val ceramicAgain = renderer.render(source, maps, DimensionalIconPreset.CERAMIC, 96)

        assertFalse(ceramic.usedOriginalFallback)
        assertFalse(metal.usedOriginalFallback)
        assertNotEquals(pixelBytes(ceramic.bitmap), pixelBytes(metal.bitmap))
        assertArrayEquals(pixelBytes(ceramic.bitmap), pixelBytes(ceramicAgain.bitmap))
        assertEquals(96, ceramic.bitmap.width)
        assertEquals(96, metal.bitmap.height)
    }

    @Test
    fun lowConfidenceMapsReturnTheOriginalIconFallback() {
        val source = createSource()
        val pixels = source.width * source.height
        val lowConfidence = IconMaps(
            width = source.width,
            height = source.height,
            silhouette = ByteArray(pixels) { 0xff.toByte() },
            heightMap = ByteArray(pixels),
            depthMap = ByteArray(pixels),
            confidence = 0.1f,
            segmentation = IconSegmentation.SOURCE_ALPHA,
        )

        val result = SoftwareDimensionalIconRenderer().render(
            source,
            lowConfidence,
            DimensionalIconPreset.CERAMIC,
            96,
        )
        assertTrue(result.usedOriginalFallback)
        assertNotNull(result.fallbackReason)
        assertArrayEquals(pixelBytes(source), pixelBytes(result.bitmap))
    }

    @Test
    fun mapSourceDimensionMismatchFailsClosedToOriginal() {
        val source = createSource()
        val other = createSource(size = 64)
        val maps = IconMapExtractor().extract(other).maps!!
        val result = SoftwareDimensionalIconRenderer().render(
            source,
            maps,
            DimensionalIconPreset.SATIN_METAL,
            96,
        )

        assertTrue(result.usedOriginalFallback)
        assertTrue(result.fallbackReason!!.contains("dimensions"))
        assertEquals(96, result.bitmap.width)
    }

    @Test
    fun outputSizeOutsideBoundIsRejected() {
        val source = createSource()
        val maps = IconMapExtractor().extract(source).maps!!
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            SoftwareDimensionalIconRenderer(maximumOutputSize = 96).render(
                source,
                maps,
                DimensionalIconPreset.CERAMIC,
                128,
            )
        }
    }

    private fun createSource(size: Int = 96): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(this)
            canvas.drawCircle(
                size / 2f,
                size / 2f,
                size * 0.35f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(250, 70, 35) },
            )
            canvas.drawRect(
                size * 0.40f,
                size * 0.25f,
                size * 0.60f,
                size * 0.75f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE },
            )
        }

    private fun pixelBytes(bitmap: Bitmap): IntArray =
        IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
}

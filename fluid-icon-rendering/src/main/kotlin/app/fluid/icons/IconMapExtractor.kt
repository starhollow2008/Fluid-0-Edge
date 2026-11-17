package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class IconMaps(
    val width: Int,
    val height: Int,
    val silhouette: ByteArray,
    val heightMap: ByteArray,
    val depthMap: ByteArray,
    val confidence: Float,
    val algorithmVersion: Int = CURRENT_ALGORITHM_VERSION,
    val segmentation: IconSegmentation,
) {
    init {
        val expectedSize = width * height
        require(width > 0 && height > 0)
        require(silhouette.size == expectedSize)
        require(heightMap.size == expectedSize)
        require(depthMap.size == expectedSize)
        require(confidence in 0f..1f)
    }

    val isRenderable: Boolean
        get() = confidence >= MIN_RENDER_CONFIDENCE

    fun silhouetteAt(x: Int, y: Int): Int = silhouette[y * width + x].toInt() and 0xff
    fun heightAt(x: Int, y: Int): Int = heightMap[y * width + x].toInt() and 0xff
    fun depthAt(x: Int, y: Int): Int = depthMap[y * width + x].toInt() and 0xff

    companion object {
        const val CURRENT_ALGORITHM_VERSION = 1
        const val MIN_RENDER_CONFIDENCE = 0.52f
    }
}

enum class IconSegmentation {
    SOURCE_ALPHA,
    CORNER_BACKGROUND_ESTIMATE,
}

data class IconMapExtraction(
    val maps: IconMaps?,
    val fallbackReason: String? = null,
) {
    val shouldUseOriginal: Boolean
        get() = maps == null || !maps.isRenderable
}

/**
 * Deterministic bounded map extraction. Transparent source icons use their alpha directly;
 * opaque icons use a conservative corner-background estimate and receive a lower confidence.
 *
 * This creates estimated relief maps for 2D artwork, not recovered physical 3D geometry.
 */
class IconMapExtractor(
    private val maximumInputDimension: Int = 256,
    private val minimumForegroundFraction: Float = 0.015f,
    private val maximumForegroundFraction: Float = 0.985f,
) {
    init {
        require(maximumInputDimension in 16..512)
        require(minimumForegroundFraction in 0f..1f)
        require(maximumForegroundFraction in minimumForegroundFraction..1f)
    }

    fun extract(source: Bitmap): IconMapExtraction {
        if (source.isRecycled) return IconMapExtraction(null, "Source bitmap has been recycled.")
        if (source.width <= 0 || source.height <= 0) {
            return IconMapExtraction(null, "Source bitmap has invalid dimensions.")
        }

        val working = boundedBitmap(source)
        val width = working.width
        val height = working.height
        val count = width * height
        if (count > maximumInputDimension * maximumInputDimension) {
            if (working !== source) working.recycle()
            return IconMapExtraction(null, "Source bitmap exceeds the bounded map size.")
        }

        return try {
            val pixels = IntArray(count)
            working.getPixels(pixels, 0, width, 0, 0, width, height)

            val sourceAlpha = IntArray(count) { index -> Color.alpha(pixels[index]) }
            val alphaRange = (sourceAlpha.maxOrNull() ?: 0) - (sourceAlpha.minOrNull() ?: 0)
            val segmentation = if (sourceAlpha.any { it < 250 } || alphaRange > 8) {
                IconSegmentation.SOURCE_ALPHA
            } else {
                IconSegmentation.CORNER_BACKGROUND_ESTIMATE
            }

            val mask = if (segmentation == IconSegmentation.SOURCE_ALPHA) {
                IntArray(count) { index ->
                    when {
                        sourceAlpha[index] <= 8 -> 0
                        else -> (sourceAlpha[index] * 255 / 255).coerceIn(0, 255)
                    }
                }
            } else {
                estimateOpaqueForeground(pixels, width, height)
            }

            val foreground = mask.count { it > 24 }.toFloat() / count
            if (foreground !in minimumForegroundFraction..maximumForegroundFraction) {
                return IconMapExtraction(null, "Foreground segmentation is too small or fills the full canvas.")
            }

            val luminance = FloatArray(count) { index -> luminance(pixels[index]) }
            val edgeDistance = distanceInsideMask(mask, width, height)
            val maxDistance = edgeDistance.maxOrNull()?.coerceAtLeast(1f) ?: 1f
            val heightMap = ByteArray(count)
            val depthMap = ByteArray(count)
            val silhouette = ByteArray(count)

            var detailTotal = 0f
            for (y in 0 until height) {
                ensureNotInterrupted()
                for (x in 0 until width) {
                    val index = y * width + x
                    val maskValue = mask[index].coerceIn(0, 255)
                    silhouette[index] = maskValue.toByte()
                    if (maskValue <= 8) continue

                    val normalizedDistance = (edgeDistance[index] / maxDistance).coerceIn(0f, 1f)
                    val left = luminance[y * width + max(0, x - 1)]
                    val right = luminance[y * width + min(width - 1, x + 1)]
                    val up = luminance[max(0, y - 1) * width + x]
                    val down = luminance[min(height - 1, y + 1) * width + x]
                    val gradient = hypot(right - left, down - up).coerceIn(0f, 1f)
                    detailTotal += gradient

                    // Conservative height relief keeps silhouette distance dominant and adds
                    // only a small deterministic luminance cue so small glyph details survive.
                    val heightValue = (normalizedDistance * 0.78f +
                        luminance[index] * 0.12f + gradient * 0.10f).coerceIn(0f, 1f)
                    val depthValue = (normalizedDistance * 0.35f + gradient * 0.65f)
                        .coerceIn(0f, 1f)
                    heightMap[index] = (heightValue * 255).toInt().toByte()
                    depthMap[index] = (depthValue * 255).toInt().toByte()
                }
            }

            val cornerUniformity = if (segmentation == IconSegmentation.CORNER_BACKGROUND_ESTIMATE) {
                cornerUniformity(pixels, width, height)
            } else {
                1f
            }
            val detail = (detailTotal / max(1f, foreground * count)).coerceIn(0f, 1f)
            val coverageScore = when {
                foreground in 0.04f..0.82f -> 1f
                foreground in 0.02f..0.94f -> 0.72f
                else -> 0.35f
            }
            val segmentationScore = if (segmentation == IconSegmentation.SOURCE_ALPHA) {
                0.95f
            } else {
                0.25f + cornerUniformity * 0.58f
            }
            val confidence = (segmentationScore * 0.68f +
                coverageScore * 0.22f + detail * 0.10f).coerceIn(0f, 1f)

            val maps = IconMaps(
                width = width,
                height = height,
                silhouette = silhouette,
                heightMap = smooth(heightMap, mask, width, height),
                depthMap = smooth(depthMap, mask, width, height),
                confidence = confidence,
                segmentation = segmentation,
            )
            IconMapExtraction(
                maps = maps,
                fallbackReason = if (maps.isRenderable) null else "Map confidence is below the render threshold.",
            )
        } finally {
            if (working !== source) working.recycle()
        }
    }

    private fun boundedBitmap(source: Bitmap): Bitmap {
        val largest = max(source.width, source.height)
        if (largest <= maximumInputDimension) return source
        val scale = maximumInputDimension.toFloat() / largest
        val scaledWidth = max(1, (source.width * scale).toInt())
        val scaledHeight = max(1, (source.height * scale).toInt())
        return Bitmap.createScaledBitmap(source, scaledWidth, scaledHeight, true)
    }

    private fun estimateOpaqueForeground(pixels: IntArray, width: Int, height: Int): IntArray {
        val corners = listOf(
            pixels[0], pixels[width - 1],
            pixels[(height - 1) * width], pixels[height * width - 1],
        )
        val backgroundRed = corners.map(Color::red).average().toFloat()
        val backgroundGreen = corners.map(Color::green).average().toFloat()
        val backgroundBlue = corners.map(Color::blue).average().toFloat()
        val mask = IntArray(pixels.size)
        for (index in pixels.indices) {
            val pixel = pixels[index]
            val dr = Color.red(pixel) - backgroundRed
            val dg = Color.green(pixel) - backgroundGreen
            val db = Color.blue(pixel) - backgroundBlue
            val distance = hypot(hypot(dr, dg), db)
            val threshold = 30f
            mask[index] = when {
                distance < threshold * 0.55f -> 0
                distance < threshold -> ((distance - threshold * 0.55f) / (threshold * 0.45f) * 255)
                    .toInt().coerceIn(0, 255)
                else -> 255
            }
        }
        return mask
    }

    private fun cornerUniformity(pixels: IntArray, width: Int, height: Int): Float {
        val corners = listOf(
            pixels[0], pixels[width - 1],
            pixels[(height - 1) * width], pixels[height * width - 1],
        )
        var distanceTotal = 0f
        for (left in corners.indices) {
            for (right in left + 1 until corners.size) {
                distanceTotal += colorDistance(corners[left], corners[right])
            }
        }
        val average = distanceTotal / 6f
        return (1f - average / 180f).coerceIn(0f, 1f)
    }

    private fun colorDistance(left: Int, right: Int): Float {
        val dr = Color.red(left) - Color.red(right)
        val dg = Color.green(left) - Color.green(right)
        val db = Color.blue(left) - Color.blue(right)
        return hypot(hypot(dr.toFloat(), dg.toFloat()), db.toFloat())
    }

    private fun luminance(color: Int): Float =
        (Color.red(color) * 0.2126f + Color.green(color) * 0.7152f +
            Color.blue(color) * 0.0722f) / 255f

    private fun distanceInsideMask(mask: IntArray, width: Int, height: Int): FloatArray {
        val infinity = (width + height).toFloat()
        val distance = FloatArray(mask.size) { index ->
            if (mask[index] <= 8) 0f else infinity
        }
        val diagonal = 1.41421356f

        for (y in 0 until height) {
            ensureNotInterrupted()
            for (x in 0 until width) {
            val index = y * width + x
            if (distance[index] == 0f) continue
            var best = distance[index]
            if (x > 0) best = min(best, distance[index - 1] + 1f)
            if (y > 0) best = min(best, distance[index - width] + 1f)
            if (x > 0 && y > 0) best = min(best, distance[index - width - 1] + diagonal)
            if (x < width - 1 && y > 0) best = min(best, distance[index - width + 1] + diagonal)
            distance[index] = best
            }
        }

        for (y in height - 1 downTo 0) {
            ensureNotInterrupted()
            for (x in width - 1 downTo 0) {
            val index = y * width + x
            if (distance[index] == 0f) continue
            var best = distance[index]
            if (x < width - 1) best = min(best, distance[index + 1] + 1f)
            if (y < height - 1) best = min(best, distance[index + width] + 1f)
            if (x < width - 1 && y < height - 1) best = min(best, distance[index + width + 1] + diagonal)
            if (x > 0 && y < height - 1) best = min(best, distance[index + width - 1] + diagonal)
            distance[index] = best
            }
        }
        return distance
    }

    private fun smooth(values: ByteArray, mask: IntArray, width: Int, height: Int): ByteArray {
        val result = ByteArray(values.size)
        for (y in 0 until height) {
            ensureNotInterrupted()
            for (x in 0 until width) {
            val index = y * width + x
            if (mask[index] <= 8) continue
            var sum = 0
            var weight = 0
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until width || ny !in 0 until height) continue
                val neighbour = ny * width + nx
                if (mask[neighbour] <= 8) continue
                val w = if (dx == 0 && dy == 0) 4 else if (dx == 0 || dy == 0) 2 else 1
                sum += (values[neighbour].toInt() and 0xff) * w
                weight += w
            }
            result[index] = if (weight > 0) (sum / weight).toByte() else values[index]
            }
        }
        return result
    }

    private fun ensureNotInterrupted() {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("Icon map extraction was cancelled.")
        }
    }
}

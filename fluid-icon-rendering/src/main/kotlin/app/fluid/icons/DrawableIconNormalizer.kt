package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

data class NormalizedIcon(
    val bitmap: Bitmap,
    val sourceFingerprint: String,
    val originalWidth: Int,
    val originalHeight: Int,
    val wasDownsampled: Boolean,
)

/**
 * Flattens Android app icon Drawables to a canonical square bitmap.
 *
 * Adaptive, bitmap and vector drawables all use the platform Drawable drawing contract. The
 * maximum working dimensions and pixel count are bounded before allocating the output bitmap.
 */
class DrawableIconNormalizer(
    private val defaultSize: Int = 128,
    private val maximumSize: Int = 256,
    private val maximumSourcePixels: Long = 4_194_304L,
) {
    init {
        require(defaultSize in 16..maximumSize)
        require(maximumSize in 16..512)
        require(maximumSourcePixels in 256L..16_777_216L)
    }

    fun normalize(drawable: Drawable, requestedSize: Int = defaultSize): NormalizedIcon {
        require(requestedSize in 16..maximumSize) { "Requested icon size is outside the supported bound." }

        val sourceWidth = drawable.intrinsicWidth.takeIf { it > 0 } ?: defaultSize
        val sourceHeight = drawable.intrinsicHeight.takeIf { it > 0 } ?: defaultSize
        val safeSourceWidth = sourceWidth.coerceAtMost(maximumSize * 8)
        val safeSourceHeight = sourceHeight.coerceAtMost(maximumSize * 8)
        val sourcePixels = safeSourceWidth.toLong() * safeSourceHeight.toLong()
        val sourceTooLarge = sourcePixels > maximumSourcePixels

        // Always draw into a bounded square working bitmap. The Drawable implementation takes
        // care of adaptive icon layers, bitmap scaling and VectorDrawable rasterization.
        val output = Bitmap.createBitmap(requestedSize, requestedSize, Bitmap.Config.ARGB_8888)
        output.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val contentSize = requestedSize * CONTENT_FRACTION
        val left = ((requestedSize - contentSize) / 2f).toInt()
        val top = ((requestedSize - contentSize) / 2f).toInt()
        val target = Rect(left, top, left + contentSize.toInt(), top + contentSize.toInt())

        val drawCopy = drawable.constantState?.newDrawable()?.mutate() ?: drawable.mutate()
        val previousBounds = Rect(drawCopy.bounds)
        try {
            drawCopy.bounds = target
            drawCopy.draw(canvas)
        } finally {
            drawCopy.bounds = previousBounds
        }

        // The fingerprint is over canonical pixels so the same source drawable produces a
        // stable cache identity even when its original intrinsic dimensions differ.
        val fingerprint = fingerprint(output)
        return NormalizedIcon(
            bitmap = output,
            sourceFingerprint = fingerprint,
            originalWidth = sourceWidth,
            originalHeight = sourceHeight,
            wasDownsampled = sourceTooLarge || sourceWidth != requestedSize || sourceHeight != requestedSize,
        )
    }

    private fun fingerprint(bitmap: Bitmap): String {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val buffer = ByteBuffer.allocate(pixels.size * 4)
        pixels.forEach(buffer::putInt)
        return MessageDigest.getInstance("SHA-256")
            .digest(buffer.array())
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    private companion object {
        const val CONTENT_FRACTION = 0.88f
    }
}

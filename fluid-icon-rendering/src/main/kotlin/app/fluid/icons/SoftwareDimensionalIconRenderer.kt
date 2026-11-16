package app.fluid.icons

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class DimensionalIconPreset(
    val extrusionPixels: Int,
    val extrusionX: Int,
    val extrusionY: Int,
    val ambientLight: Float,
    val diffuseLight: Float,
    val specularLight: Float,
    val materialContrast: Float,
    val stripeAmount: Float,
    val tintRed: Float,
    val tintGreen: Float,
    val tintBlue: Float,
) {
    CERAMIC(
        extrusionPixels = 5,
        extrusionX = 1,
        extrusionY = 2,
        ambientLight = 0.80f,
        diffuseLight = 0.28f,
        specularLight = 0.16f,
        materialContrast = 0.12f,
        stripeAmount = 0f,
        tintRed = 1.015f,
        tintGreen = 1.005f,
        tintBlue = 0.985f,
    ),
    SATIN_METAL(
        extrusionPixels = 7,
        extrusionX = 2,
        extrusionY = 1,
        ambientLight = 0.68f,
        diffuseLight = 0.42f,
        specularLight = 0.25f,
        materialContrast = 0.30f,
        stripeAmount = 0.11f,
        tintRed = 0.99f,
        tintGreen = 1.005f,
        tintBlue = 1.025f,
    ),
}

data class IconRenderResult(
    val bitmap: Bitmap,
    val usedOriginalFallback: Boolean,
    val fallbackReason: String? = null,
    val preset: DimensionalIconPreset,
)

/**
 * Deterministic software renderer with a bounded Canvas/bitmap output.
 *
 * Extrusion and directional relief are derived only from the supplied maps. The source RGB
 * channels remain the dominant color source, with restrained per-preset lighting/tint changes.
 */
class SoftwareDimensionalIconRenderer(
    private val minimumConfidence: Float = IconMaps.MIN_RENDER_CONFIDENCE,
    private val maximumOutputSize: Int = 512,
) {
    init {
        require(minimumConfidence in 0f..1f)
        require(maximumOutputSize in 16..1024)
    }

    fun render(
        source: Bitmap,
        maps: IconMaps,
        preset: DimensionalIconPreset,
        outputSize: Int,
    ): IconRenderResult {
        require(outputSize in 16..maximumOutputSize) { "Output size is outside the supported bound." }
        if (source.isRecycled) {
            throw IllegalArgumentException("Source bitmap has been recycled.")
        }

        val fallbackReason = when {
            !maps.isRenderable -> "Estimated map confidence is too low."
            maps.confidence < minimumConfidence -> "Estimated map confidence is below this renderer's threshold."
            maps.width != source.width || maps.height != source.height ->
                "Map dimensions do not match the normalized source icon."
            else -> null
        }
        if (fallbackReason != null) {
            return IconRenderResult(
                bitmap = scaledOriginal(source, outputSize),
                usedOriginalFallback = true,
                fallbackReason = fallbackReason,
                preset = preset,
            )
        }

        val sourcePixels = IntArray(source.width * source.height)
        source.getPixels(sourcePixels, 0, source.width, 0, 0, source.width, source.height)
        val output = IntArray(outputSize * outputSize)

        // Paint a soft directional shadow/extrusion behind the original foreground. A short
        // stepped extrusion is intentional: it remains deterministic across API levels and
        // avoids depending on GPU runtime shader support.
        paintExtrusion(sourcePixels, maps, source.width, source.height, output, outputSize, preset)

        val sourceWidth = source.width
        val sourceHeight = source.height
        for (y in 0 until outputSize) {
            ensureNotInterrupted()
            val sourceY = ((y.toLong() * sourceHeight) / outputSize).toInt().coerceAtMost(sourceHeight - 1)
            for (x in 0 until outputSize) {
                val sourceX = ((x.toLong() * sourceWidth) / outputSize).toInt().coerceAtMost(sourceWidth - 1)
                val sourceIndex = sourceY * sourceWidth + sourceX
                val sourceColor = sourcePixels[sourceIndex]
                val mask = maps.silhouetteAt(sourceX, sourceY)
                if (mask <= 8) {
                    // Keep original flattened-icon backgrounds untouched. For transparent sources
                    // these pixels are already transparent, so preserving them is also safe.
                    output[y * outputSize + x] = sourceColor
                    continue
                }

                val heightLeft = maps.heightAt(max(0, sourceX - 1), sourceY)
                val heightRight = maps.heightAt(min(sourceWidth - 1, sourceX + 1), sourceY)
                val heightUp = maps.heightAt(sourceX, max(0, sourceY - 1))
                val heightDown = maps.heightAt(sourceX, min(sourceHeight - 1, sourceY + 1))
                val normalX = (heightRight - heightLeft) / 255f
                val normalY = (heightDown - heightUp) / 255f
                val lightFacing = (-normalX * LIGHT_X - normalY * LIGHT_Y)
                    .coerceIn(-1f, 1f)
                val height = maps.heightAt(sourceX, sourceY) / 255f
                val depth = maps.depthAt(sourceX, sourceY) / 255f

                val diffuse = (0.5f + lightFacing * 0.5f).coerceIn(0f, 1f)
                val specularEdge = (abs(normalX) + abs(normalY)).coerceIn(0f, 1f)
                val stripe = if (preset.stripeAmount > 0f) {
                    ((sourceX + sourceY * 2) % STRIPE_PERIOD) / STRIPE_PERIOD.toFloat()
                } else {
                    0f
                }
                val stripeLight = if (preset.stripeAmount > 0f) {
                    (stripe - 0.5f) * preset.stripeAmount
                } else {
                    0f
                }

                val base = preset.ambientLight +
                    preset.diffuseLight * diffuse +
                    preset.specularLight * specularEdge * (0.35f + height * 0.65f) +
                    stripeLight -
                    depth * preset.materialContrast * 0.18f
                val factor = base.coerceIn(0.48f, 1.42f)

                val shaded = shade(
                    sourceColor,
                    factor,
                    preset.tintRed,
                    preset.tintGreen,
                    preset.tintBlue,
                )
                output[y * outputSize + x] = withAlpha(shaded, Color.alpha(sourceColor))
            }
        }

        val bitmap = Bitmap.createBitmap(outputSize, outputSize, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(output, 0, outputSize, 0, 0, outputSize, outputSize)
        return IconRenderResult(
            bitmap = bitmap,
            usedOriginalFallback = false,
            preset = preset,
        )
    }

    private fun paintExtrusion(
        sourcePixels: IntArray,
        maps: IconMaps,
        sourceWidth: Int,
        sourceHeight: Int,
        output: IntArray,
        outputSize: Int,
        preset: DimensionalIconPreset,
    ) {
        val maxSteps = preset.extrusionPixels
        for (step in maxSteps downTo 1) {
            val offsetX = preset.extrusionX * step / maxSteps
            val offsetY = preset.extrusionY * step / maxSteps
            val opacity = (0.16f + (maxSteps - step).toFloat() / maxSteps * 0.16f)
                .coerceIn(0f, 0.32f)
            for (sourceY in 0 until sourceHeight) {
                ensureNotInterrupted()
                val targetY = (sourceY.toLong() * outputSize / sourceHeight).toInt() + offsetY
                if (targetY !in 0 until outputSize) continue
                for (sourceX in 0 until sourceWidth) {
                    if (maps.silhouetteAt(sourceX, sourceY) <= 8) continue
                    val sourceColor = sourcePixels[sourceY * sourceWidth + sourceX]
                    val sourceAlpha = Color.alpha(sourceColor)
                    if (sourceAlpha <= 0) continue
                    val targetX = (sourceX.toLong() * outputSize / sourceWidth).toInt() + offsetX
                    if (targetX !in 0 until outputSize) continue

                    val dark = shade(sourceColor, 0.42f - opacity * 0.15f,
                        preset.tintRed, preset.tintGreen, preset.tintBlue)
                    val alpha = (sourceAlpha * opacity).toInt()
                    val index = targetY * outputSize + targetX
                    output[index] = over(output[index], withAlpha(dark, alpha))
                }
            }
        }
    }

    private fun ensureNotInterrupted() {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedException("Dimensional icon rendering was cancelled.")
        }
    }

    private fun scaledOriginal(source: Bitmap, outputSize: Int): Bitmap =
        Bitmap.createScaledBitmap(source, outputSize, outputSize, true)

    private fun shade(color: Int, factor: Float, redTint: Float, greenTint: Float, blueTint: Float): Int =
        Color.argb(
            Color.alpha(color),
            (Color.red(color) * factor * redTint).toInt().coerceIn(0, 255),
            (Color.green(color) * factor * greenTint).toInt().coerceIn(0, 255),
            (Color.blue(color) * factor * blueTint).toInt().coerceIn(0, 255),
        )

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun over(background: Int, foreground: Int): Int {
        val foregroundAlpha = Color.alpha(foreground) / 255f
        if (foregroundAlpha <= 0f) return background
        val backgroundAlpha = Color.alpha(background) / 255f
        val outAlpha = foregroundAlpha + backgroundAlpha * (1f - foregroundAlpha)
        if (outAlpha <= 0f) return Color.TRANSPARENT
        val inverse = 1f - foregroundAlpha
        fun channel(backgroundChannel: Int, foregroundChannel: Int): Int =
            ((foregroundChannel * foregroundAlpha +
                backgroundChannel * backgroundAlpha * inverse) / outAlpha).toInt().coerceIn(0, 255)

        return Color.argb(
            (outAlpha * 255f).toInt().coerceIn(0, 255),
            channel(Color.red(background), Color.red(foreground)),
            channel(Color.green(background), Color.green(foreground)),
            channel(Color.blue(background), Color.blue(foreground)),
        )
    }

    private companion object {
        const val LIGHT_X = -0.45f
        const val LIGHT_Y = -0.80f
        const val STRIPE_PERIOD = 7
    }
}

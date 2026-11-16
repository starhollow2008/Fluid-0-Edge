package app.fluid.icons

import android.graphics.Bitmap
import java.util.concurrent.Executor

/**
 * Connects normalized Android icon sources, map extraction, the software renderer and async cache.
 *
 * [NormalizedIcon.bitmap] is returned synchronously as the immediate original presentation.
 * Map extraction and dimensional rendering are performed by [IconRenderCache] workers and a
 * failed/low-confidence extraction reports the original bitmap as a fallback.
 */
class DimensionalIconPipeline(
    private val mapExtractor: IconMapExtractor = IconMapExtractor(),
    private val renderer: SoftwareDimensionalIconRenderer = SoftwareDimensionalIconRenderer(),
    private val mapCache: IconMapCache = IconMapCache(),
    private val cache: IconRenderCache,
) {
    fun request(
        packageName: String,
        componentName: String,
        normalized: NormalizedIcon,
        preset: DimensionalIconPreset,
        presetVersion: Int = CURRENT_PRESET_VERSION,
        rendererVersion: Int = CURRENT_RENDERER_VERSION,
        callbackExecutor: Executor,
        onComplete: (IconRenderOutput) -> Unit,
    ): IconRenderRequest {
        val original = normalized.bitmap
        val outputSize = original.width.coerceAtMost(original.height)
        val cacheKey = IconRenderCacheKey(
            packageName = packageName,
            componentName = componentName,
            sourceFingerprint = normalized.sourceFingerprint,
            mapAlgorithmVersion = IconMaps.CURRENT_ALGORITHM_VERSION,
            presetId = preset.name.lowercase(),
            presetVersion = presetVersion,
            rendererVersion = rendererVersion,
            outputSize = outputSize,
        )

        return cache.request(
            key = cacheKey,
            original = original,
            callbackExecutor = callbackExecutor,
            transform = transform@{
                val mapKey = IconMapCacheKey(
                    packageName = packageName,
                    componentName = componentName,
                    sourceFingerprint = normalized.sourceFingerprint,
                    algorithmVersion = IconMaps.CURRENT_ALGORITHM_VERSION,
                )
                val maps = mapCache.getOrExtract(mapKey) {
                    mapExtractor.extract(original)
                }.maps ?: return@transform null
                if (!maps.isRenderable) return@transform null
                val result = renderer.render(original, maps, preset, outputSize)
                if (result.usedOriginalFallback) null else result.bitmap
            },
            onComplete = onComplete,
        )
    }

    companion object {
        const val CURRENT_PRESET_VERSION = 1
        const val CURRENT_RENDERER_VERSION = 1
    }
}

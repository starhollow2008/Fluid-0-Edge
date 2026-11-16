package app.fluid.ai.catalog

import kotlinx.serialization.Serializable

/**
 * Versioned, data-only model metadata. A manifest describes an artifact; it never supplies
 * executable code, permission policy, or an instruction to load an untrusted native library.
 */
@Serializable
data class ModelManifest(
    val schemaVersion: Int = CURRENT_MODEL_MANIFEST_SCHEMA,
    /** Stable catalog identifier, commonly a model publisher/repository identifier. */
    val id: String,
    /** Resolved immutable source revision. Mutable aliases such as "main" are not accepted. */
    val source: ModelSource,
    val license: ModelLicense,
    val modalities: Set<ModelModality>,
    val tasks: Set<ModelTask>,
    val artifacts: List<ModelArtifact>,
    val backends: Set<InferenceBackend>,
    val context: ModelContextLimits,
    val memory: ModelMemoryEstimate,
    val requiredDeviceFeatures: Set<DeviceFeature> = setOf(DeviceFeature.CPU),
)

@Serializable
data class ModelSource(
    val provider: ModelSourceProvider,
    /** Repository/model identifier at the provider, or a stable local-import identifier. */
    val repository: String,
    val revision: String,
    val modelCardUrl: String? = null,
)

@Serializable
data class ModelLicense(
    /** SPDX identifier where one exists; custom identifiers must still be explicit. */
    val spdxId: String,
    val url: String? = null,
)

@Serializable
data class ModelArtifact(
    /** Relative artifact name; the catalog never interprets it as an executable path. */
    val fileName: String,
    val kind: ArtifactKind,
    val format: ArtifactFormat,
    val sha256: String,
    val sizeBytes: Long,
    /** Format-specific quantization label, for example Q4_K_M or IQ3_M. */
    val quantization: String? = null,
)

@Serializable
data class ModelContextLimits(
    val maxContextTokens: Int,
    val maxInputTokens: Int,
    val maxOutputTokens: Int,
)

@Serializable
data class ModelMemoryEstimate(
    val weightsBytes: Long,
    val kvCacheBytesPerToken: Long,
    val runtimeOverheadBytes: Long,
    val requiredHeadroomBytes: Long,
    /** Conservative peak estimate for the declared max context and loading path. */
    val estimatedPeakBytes: Long,
)

@Serializable
enum class ModelSourceProvider {
    HUGGING_FACE,
    LOCAL_IMPORT,
    LEGACY_CATALOG,
}

@Serializable
enum class ModelModality {
    TEXT,
    IMAGE,
    AUDIO,
    VIDEO,
}

@Serializable
enum class ModelTask {
    TEXT_GENERATION,
    EMBEDDINGS,
    AUTOMATIC_SPEECH_RECOGNITION,
    TEXT_TO_SPEECH,
    IMAGE_GENERATION,
    VISION,
    OCR,
}

@Serializable
enum class ArtifactKind {
    WEIGHTS,
    TOKENIZER,
    PROCESSOR,
    AUXILIARY,
}

@Serializable
enum class ArtifactFormat {
    GGUF,
    SAFETENSORS,
    ONNX,
    TFLITE,
    OTHER,
}

@Serializable
enum class InferenceBackend {
    LLAMA_CPP,
    ONNX_RUNTIME,
    TFLITE,
    MEDIAPIPE,
    OTHER,
}

@Serializable
enum class DeviceFeature {
    CPU,
    ARM64,
    VULKAN,
    NNAPI,
    GPU,
    NPU,
}

const val CURRENT_MODEL_MANIFEST_SCHEMA = 2

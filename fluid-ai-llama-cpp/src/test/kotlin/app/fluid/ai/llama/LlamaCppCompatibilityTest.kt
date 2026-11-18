package app.fluid.ai.llama

import app.fluid.ai.backend.CompatibilityCode
import app.fluid.ai.backend.MemoryEstimateRequest
import app.fluid.ai.backend.UnsupportedContextLengthException
import app.fluid.ai.catalog.ArtifactFormat
import app.fluid.ai.catalog.ArtifactKind
import app.fluid.ai.catalog.DeviceFeature
import app.fluid.ai.catalog.InferenceBackend
import app.fluid.ai.catalog.ModelArtifact
import app.fluid.ai.catalog.ModelContextLimits
import app.fluid.ai.catalog.ModelLicense
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelMemoryEstimate
import app.fluid.ai.catalog.ModelModality
import app.fluid.ai.catalog.ModelSource
import app.fluid.ai.catalog.ModelSourceProvider
import app.fluid.ai.catalog.ModelTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaCppCompatibilityTest {
    private fun manifest(
        backends: Set<InferenceBackend> = setOf(InferenceBackend.LLAMA_CPP),
        format: ArtifactFormat = ArtifactFormat.GGUF,
        tasks: Set<ModelTask> = setOf(ModelTask.TEXT_GENERATION),
        features: Set<DeviceFeature> = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
        modalities: Set<ModelModality> = setOf(ModelModality.TEXT),
        memory: ModelMemoryEstimate = ModelMemoryEstimate(
            weightsBytes = 100,
            kvCacheBytesPerToken = 2,
            runtimeOverheadBytes = 100,
            requiredHeadroomBytes = 100,
            estimatedPeakBytes = 8_500,
        ),
    ) = ModelManifest(
        id = "example/llama-model",
        source = ModelSource(
            provider = ModelSourceProvider.HUGGING_FACE,
            repository = "example/llama-model",
            revision = "a".repeat(40),
        ),
        license = ModelLicense(spdxId = "Apache-2.0"),
        modalities = modalities,
        tasks = tasks,
        artifacts = listOf(
            ModelArtifact(
                fileName = "model.gguf",
                kind = ArtifactKind.WEIGHTS,
                format = format,
                sha256 = "b".repeat(64),
                sizeBytes = 1_024,
                quantization = "Q4_K_M",
            ),
        ),
        backends = backends,
        context = ModelContextLimits(
            maxContextTokens = 4_096,
            maxInputTokens = 2_048,
            maxOutputTokens = 2_048,
        ),
        memory = memory,
        requiredDeviceFeatures = features,
    )

    @Test
    fun `preflight accepts readable GGUF metadata on supported arm64 runtime`() {
        val result = LlamaCppCompatibility.inspect(
            manifest = manifest(),
            isArm64 = true,
            osApiLevel = 35,
            gguf = LlamaGgufMetadata("llama", "llama"),
        )

        assertTrue(result.isSupported)
        assertEquals(setOf(ModelTask.TEXT_GENERATION), result.supportedTasks)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun `manifest checks can reject unsupported backend before native preflight`() {
        val result = LlamaCppCompatibility.inspect(
            manifest = manifest(backends = setOf(InferenceBackend.ONNX_RUNTIME)),
            isArm64 = true,
            osApiLevel = 35,
            gguf = null,
            metadataChecked = false,
        )

        assertFalse(result.isSupported)
        assertTrue(result.issues.any { it.code == CompatibilityCode.UNSUPPORTED_CATALOG_BACKEND })
    }

    @Test
    fun `non GGUF artifact is rejected before any native weight allocation`() {
        val result = LlamaCppCompatibility.inspect(
            manifest = manifest(format = ArtifactFormat.SAFETENSORS),
            isArm64 = true,
            osApiLevel = 35,
            gguf = null,
            metadataChecked = false,
        )

        assertFalse(result.isSupported)
        assertTrue(result.issues.any { it.code == CompatibilityCode.UNSUPPORTED_ARTIFACT_FORMAT })
    }

    @Test
    fun `non arm64 and old Android API receive explicit unsupported issues`() {
        val nonArm = LlamaCppCompatibility.inspect(
            manifest = manifest(),
            isArm64 = false,
            osApiLevel = 35,
            gguf = null,
            metadataChecked = false,
        )
        val oldApi = LlamaCppCompatibility.inspect(
            manifest = manifest(),
            isArm64 = true,
            osApiLevel = 27,
            gguf = null,
            metadataChecked = false,
        )

        assertTrue(nonArm.issues.any { it.code == CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE })
        assertTrue(oldApi.issues.any { it.code == CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE })
    }

    @Test
    fun `unsupported task and accelerator requirements are not silently ignored`() {
        val result = LlamaCppCompatibility.inspect(
            manifest = manifest(
                tasks = setOf(ModelTask.TEXT_GENERATION, ModelTask.EMBEDDINGS),
                features = setOf(DeviceFeature.CPU, DeviceFeature.ARM64, DeviceFeature.VULKAN),
            ),
            isArm64 = true,
            osApiLevel = 35,
            gguf = LlamaGgufMetadata("qwen3", "gpt2"),
        )

        assertFalse(result.isSupported)
        assertTrue(result.issues.any { it.code == CompatibilityCode.UNSUPPORTED_TASK })
        assertTrue(result.issues.any { it.code == CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE })
    }

    @Test
    fun `missing GGUF architecture metadata is a typed inspection issue`() {
        val result = LlamaCppCompatibility.inspect(
            manifest = manifest(),
            isArm64 = true,
            osApiLevel = 35,
            gguf = null,
            metadataChecked = true,
        )

        assertFalse(result.isSupported)
        assertTrue(result.issues.any { it.code == CompatibilityCode.INVALID_MODEL_METADATA })
    }

    @Test
    fun `memory estimate scales KV cache to requested context and checks budget`() {
        val estimate = LlamaCppMemoryPolicy.estimate(
            manifest(),
            MemoryEstimateRequest(contextTokens = 1_024, availableBudgetBytes = 3_000),
        )

        assertEquals(100L, estimate.weightsBytes)
        assertEquals(2_048L, estimate.kvCacheBytes)
        assertEquals(100L, estimate.runtimeBuffersBytes)
        assertEquals(100L, estimate.safetyHeadroomBytes)
        assertEquals(2_348L, estimate.estimatedPeakBytes)
        assertEquals(true, estimate.fitsAvailableBudget)
    }

    @Test
    fun `memory estimate reports budget shortfall without allocating the model`() {
        val estimate = LlamaCppMemoryPolicy.estimate(
            manifest(),
            MemoryEstimateRequest(contextTokens = 4_096, availableBudgetBytes = 8_000),
        )

        assertEquals(false, estimate.fitsAvailableBudget)
        assertEquals(8_492L, estimate.estimatedPeakBytes)
    }

    @Test(expected = UnsupportedContextLengthException::class)
    fun `memory estimate rejects context beyond manifest maximum`() {
        LlamaCppMemoryPolicy.estimate(
            manifest(),
            MemoryEstimateRequest(contextTokens = 4_097),
        )
    }
}

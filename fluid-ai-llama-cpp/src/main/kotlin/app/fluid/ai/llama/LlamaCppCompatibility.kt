package app.fluid.ai.llama

import app.fluid.ai.backend.BackendCapabilities
import app.fluid.ai.backend.BackendMemoryEstimate
import app.fluid.ai.backend.BackendDescriptor
import app.fluid.ai.backend.CompatibilityCode
import app.fluid.ai.backend.MemoryEstimateRequest
import app.fluid.ai.backend.ModelCompatibilityIssue
import app.fluid.ai.backend.ModelInspection
import app.fluid.ai.catalog.ArtifactFormat
import app.fluid.ai.catalog.ArtifactKind
import app.fluid.ai.catalog.DeviceFeature
import app.fluid.ai.catalog.InferenceBackend as CatalogBackend
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelManifestValidator
import app.fluid.ai.catalog.ModelModality
import app.fluid.ai.catalog.ModelTask

internal object LlamaCppCompatibility {
    val descriptor = BackendDescriptor(
        id = "fluid.llama.cpp",
        version = "1",
        displayName = "llama.cpp (Android ARM64)",
    )

    val capabilities = BackendCapabilities(
        supportedCatalogBackends = setOf(CatalogBackend.LLAMA_CPP),
        supportedArtifactFormats = setOf(ArtifactFormat.GGUF),
        supportedTasks = setOf(ModelTask.TEXT_GENERATION),
        supportedDeviceFeatures = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
        supportsStreaming = true,
        supportsCancellation = true,
        maxConcurrentRequests = 1,
    )

    fun inspect(
        manifest: ModelManifest,
        isArm64: Boolean,
        osApiLevel: Int,
        gguf: LlamaGgufMetadata?,
        metadataChecked: Boolean = true,
    ): ModelInspection {
        val issues = buildList {
            ModelManifestValidator.validate(manifest).forEach { violation ->
                add(ModelCompatibilityIssue(CompatibilityCode.INVALID_MODEL_METADATA, violation))
            }

            if (CatalogBackend.LLAMA_CPP !in manifest.backends) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_CATALOG_BACKEND,
                        "The manifest does not declare the LLAMA_CPP backend.",
                    ),
                )
            }

            val weights = manifest.artifacts.firstOrNull { it.kind == ArtifactKind.WEIGHTS }
            if (weights == null || weights.format != ArtifactFormat.GGUF) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_ARTIFACT_FORMAT,
                        "This adapter requires a primary GGUF weights artifact.",
                    ),
                )
            }

            manifest.tasks.filterNot { it == ModelTask.TEXT_GENERATION }.forEach { task ->
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_TASK,
                        "The initial Android adapter supports TEXT_GENERATION, not $task.",
                    ),
                )
            }
            if (ModelTask.TEXT_GENERATION !in manifest.tasks) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_TASK,
                        "The model does not declare TEXT_GENERATION.",
                    ),
                )
            }
            if (ModelModality.TEXT !in manifest.modalities) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_TASK,
                        "The adapter accepts text input only; the manifest does not declare TEXT modality.",
                    ),
                )
            }

            manifest.requiredDeviceFeatures
                .filterNot { it == DeviceFeature.CPU || (it == DeviceFeature.ARM64 && isArm64) }
                .forEach { feature ->
                    add(
                        ModelCompatibilityIssue(
                            CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE,
                            "The model requires $feature, which is not provided by the CPU-only ARM64 adapter.",
                        ),
                    )
                }

            if (!isArm64) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE,
                        "The native adapter is packaged for Android arm64-v8a only.",
                    ),
                )
            }
            if (osApiLevel < 28) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE,
                        "The pinned llama.cpp Android build requires Android API 28 or newer.",
                    ),
                )
            }
            if (metadataChecked && (gguf == null || gguf.architecture.isBlank())) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.INVALID_MODEL_METADATA,
                        "The primary artifact is not a readable GGUF model with general.architecture metadata.",
                    ),
                )
            }
        }

        return ModelInspection(
            modelId = manifest.id,
            sourceRevision = manifest.source.revision,
            isSupported = issues.isEmpty(),
            supportedTasks = manifest.tasks.intersect(capabilities.supportedTasks),
            issues = issues,
        )
    }
}

internal object LlamaCppMemoryPolicy {
    fun estimate(manifest: ModelManifest, request: MemoryEstimateRequest): BackendMemoryEstimate {
        if (request.contextTokens > manifest.context.maxContextTokens) {
            throw app.fluid.ai.backend.UnsupportedContextLengthException(
                request.contextTokens,
                manifest.context.maxContextTokens,
            )
        }
        val memory = manifest.memory
        val kvCache = try {
            Math.multiplyExact(memory.kvCacheBytesPerToken, request.contextTokens.toLong())
        } catch (error: ArithmeticException) {
            throw app.fluid.ai.backend.BackendLoadException(
                "llama.cpp KV-cache estimate overflowed the supported byte range.",
                error,
            )
        }
        val peak = try {
            Math.addExact(
                Math.addExact(
                    Math.addExact(memory.weightsBytes, kvCache),
                    memory.runtimeOverheadBytes,
                ),
                memory.requiredHeadroomBytes,
            )
        } catch (error: ArithmeticException) {
            throw app.fluid.ai.backend.BackendLoadException(
                "llama.cpp memory estimate overflowed the supported byte range.",
                error,
            )
        }

        return BackendMemoryEstimate(
            weightsBytes = memory.weightsBytes,
            kvCacheBytes = kvCache,
            runtimeBuffersBytes = memory.runtimeOverheadBytes,
            safetyHeadroomBytes = memory.requiredHeadroomBytes,
            estimatedPeakBytes = peak,
            availableBudgetBytes = request.availableBudgetBytes,
            fitsAvailableBudget = request.availableBudgetBytes?.let { peak <= it },
        )
    }
}

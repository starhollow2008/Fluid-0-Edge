package app.fluid.ai.catalog

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

sealed class ModelCatalogException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

class UnsupportedManifestSchemaException(
    val schemaVersion: Int,
) : ModelCatalogException(
    "Model manifest schema $schemaVersion is not supported; current schema is $CURRENT_MODEL_MANIFEST_SCHEMA.",
)

class UnsupportedManifestFieldException(
    val fieldPath: String,
    val fieldName: String,
) : ModelCatalogException("Model manifest contains unsupported field $fieldPath.$fieldName.")

class UnsupportedManifestValueException(
    val fieldPath: String,
    val value: String,
) : ModelCatalogException("Model manifest contains unsupported value '$value' at $fieldPath.")

class MalformedModelManifestException(
    message: String,
    cause: Throwable? = null,
) : ModelCatalogException(message, cause)

class InvalidModelManifestException(
    val violations: List<String>,
) : ModelCatalogException(
    violations.joinToString(
        prefix = "Model manifest is invalid: ",
        separator = "; ",
    ),
)

/**
 * Strict JSON codec for the model catalog.
 *
 * Unknown keys, unknown enum values and unsupported schema versions are rejected. This avoids
 * interpreting metadata from a future schema as if it had older semantics.
 */
object ModelManifestCodec {
    private val json = Json {
        // Schema version is protocol metadata and must be present even when it equals the
        // current default; decode() intentionally rejects unversioned manifests.
        encodeDefaults = true
        ignoreUnknownKeys = false
        isLenient = false
        coerceInputValues = false
        explicitNulls = false
    }

    fun decode(rawJson: String): ModelManifest {
        val root = try {
            json.parseToJsonElement(rawJson)
        } catch (error: SerializationException) {
            throw MalformedModelManifestException("Model manifest is not valid JSON.", error)
        }

        val objectRoot = root as? JsonObject
            ?: throw MalformedModelManifestException("Model manifest root must be a JSON object.")

        val schemaVersion = (objectRoot["schemaVersion"] as? JsonPrimitive)
            ?.intOrNull
            ?: throw MalformedModelManifestException("Model manifest must contain an integer schemaVersion.")

        if (schemaVersion != 1 && schemaVersion != CURRENT_MODEL_MANIFEST_SCHEMA) {
            throw UnsupportedManifestSchemaException(schemaVersion)
        }
        rejectUnknownFields(objectRoot, schemaVersion)
        rejectUnknownEnumValues(objectRoot, schemaVersion)

        val manifest = try {
            when (schemaVersion) {
                1 -> migrateV1ToV2(json.decodeFromJsonElement<ModelManifestV1>(root))
                CURRENT_MODEL_MANIFEST_SCHEMA ->
                    json.decodeFromJsonElement<ModelManifest>(root)
                else -> throw UnsupportedManifestSchemaException(schemaVersion)
            }
        } catch (error: UnsupportedManifestSchemaException) {
            throw error
        } catch (error: SerializationException) {
            throw MalformedModelManifestException(
                "Model manifest contains missing, unknown, or incorrectly typed fields.",
                error,
            )
        }

        ModelManifestValidator.requireValid(manifest)
        return manifest
    }

    fun encode(manifest: ModelManifest): String {
        ModelManifestValidator.requireValid(manifest)
        return json.encodeToString(manifest)
    }

    private fun rejectUnknownFields(root: JsonObject, schemaVersion: Int) {
        val rootFields = if (schemaVersion == 1) {
            setOf(
                "schemaVersion", "id", "revision", "sourceRepository", "licenseSpdxId",
                "modalities", "tasks", "artifactFileName", "artifactFormat", "artifactSha256",
                "artifactSizeBytes", "quantization", "backend", "maxContextTokens",
                "maxInputTokens", "maxOutputTokens", "weightsBytes", "kvCacheBytesPerToken",
                "runtimeOverheadBytes", "requiredHeadroomBytes", "estimatedPeakBytes",
                "requiredDeviceFeatures",
            )
        } else {
            setOf(
                "schemaVersion", "id", "source", "license", "modalities", "tasks", "artifacts",
                "backends", "context", "memory", "requiredDeviceFeatures",
            )
        }
        ensureKnownKeys(root, "$", rootFields)
        if (schemaVersion == 1) return

        ensureKnownKeys(
            root["source"], "$.source",
            setOf("provider", "repository", "revision", "modelCardUrl"),
        )
        ensureKnownKeys(root["license"], "$.license", setOf("spdxId", "url"))
        ensureKnownKeys(
            root["context"], "$.context",
            setOf("maxContextTokens", "maxInputTokens", "maxOutputTokens"),
        )
        ensureKnownKeys(
            root["memory"], "$.memory",
            setOf(
                "weightsBytes", "kvCacheBytesPerToken", "runtimeOverheadBytes",
                "requiredHeadroomBytes", "estimatedPeakBytes",
            ),
        )
        (root["artifacts"] as? JsonArray)?.forEachIndexed { index, artifact ->
            ensureKnownKeys(
                artifact, "$.artifacts[$index]",
                setOf("fileName", "kind", "format", "sha256", "sizeBytes", "quantization"),
            )
        }
    }

    private fun ensureKnownKeys(element: JsonElement?, path: String, allowed: Set<String>) {
        val value = element as? JsonObject ?: return
        val unknown = value.keys.firstOrNull { it !in allowed } ?: return
        throw UnsupportedManifestFieldException(path, unknown)
    }

    private fun rejectUnknownEnumValues(root: JsonObject, schemaVersion: Int) {
        if (schemaVersion == 1) {
            ensureEnum(root, "artifactFormat", "$", setOf("GGUF", "SAFETENSORS", "ONNX", "TFLITE", "OTHER"))
            ensureEnum(root, "backend", "$", setOf("LLAMA_CPP", "ONNX_RUNTIME", "TFLITE", "MEDIAPIPE", "OTHER"))
            ensureEnumArray(root, "modalities", "$.modalities", setOf("TEXT", "IMAGE", "AUDIO", "VIDEO"))
            ensureEnumArray(
                root, "tasks", "$.tasks",
                setOf(
                    "TEXT_GENERATION", "EMBEDDINGS", "AUTOMATIC_SPEECH_RECOGNITION",
                    "TEXT_TO_SPEECH", "IMAGE_GENERATION", "VISION", "OCR",
                ),
            )
            ensureEnumArray(
                root, "requiredDeviceFeatures", "$.requiredDeviceFeatures",
                setOf("CPU", "ARM64", "VULKAN", "NNAPI", "GPU", "NPU"),
            )
            return
        }

        ensureEnum(
            root["source"] as? JsonObject, "provider", "$.source",
            setOf("HUGGING_FACE", "LOCAL_IMPORT", "LEGACY_CATALOG"),
        )
        ensureEnumArray(root, "modalities", "$.modalities", setOf("TEXT", "IMAGE", "AUDIO", "VIDEO"))
        ensureEnumArray(
            root, "tasks", "$.tasks",
            setOf(
                "TEXT_GENERATION", "EMBEDDINGS", "AUTOMATIC_SPEECH_RECOGNITION",
                "TEXT_TO_SPEECH", "IMAGE_GENERATION", "VISION", "OCR",
            ),
        )
        ensureEnumArray(
            root, "backends", "$.backends",
            setOf("LLAMA_CPP", "ONNX_RUNTIME", "TFLITE", "MEDIAPIPE", "OTHER"),
        )
        ensureEnumArray(
            root, "requiredDeviceFeatures", "$.requiredDeviceFeatures",
            setOf("CPU", "ARM64", "VULKAN", "NNAPI", "GPU", "NPU"),
        )
        (root["artifacts"] as? JsonArray)?.forEachIndexed { index, element ->
            val artifact = element as? JsonObject ?: return@forEachIndexed
            ensureEnum(
                artifact, "kind", "$.artifacts[$index]",
                setOf("WEIGHTS", "TOKENIZER", "PROCESSOR", "AUXILIARY"),
            )
            ensureEnum(
                artifact, "format", "$.artifacts[$index]",
                setOf("GGUF", "SAFETENSORS", "ONNX", "TFLITE", "OTHER"),
            )
        }
    }

    private fun ensureEnum(
        objectValue: JsonObject?,
        field: String,
        prefix: String,
        allowed: Set<String>,
    ) {
        val raw = (objectValue?.get(field) as? JsonPrimitive)?.contentOrNull ?: return
        if (raw !in allowed) throw UnsupportedManifestValueException("$prefix.$field", raw)
    }

    private fun ensureEnumArray(
        root: JsonObject,
        field: String,
        path: String,
        allowed: Set<String>,
    ) {
        (root[field] as? JsonArray)?.forEachIndexed { index, item ->
            val raw = (item as? JsonPrimitive)?.contentOrNull ?: return@forEachIndexed
            if (raw !in allowed) throw UnsupportedManifestValueException("$path[$index]", raw)
        }
    }

    /**
     * Migrate the first catalog format to the current schema without dropping its verified
     * digest, size, task, backend, quantization, context or memory information.
     *
     * V1 did not carry a source provider or model-card URL. It is retained as LEGACY_CATALOG
     * metadata rather than inventing provenance that the old manifest never recorded.
     */
    fun migrateV1ToV2(legacy: ModelManifestV1): ModelManifest {
        val migrated = ModelManifest(
            schemaVersion = CURRENT_MODEL_MANIFEST_SCHEMA,
            id = legacy.id,
            source = ModelSource(
                provider = ModelSourceProvider.LEGACY_CATALOG,
                repository = legacy.sourceRepository.ifBlank { legacy.id },
                revision = legacy.revision,
            ),
            license = ModelLicense(spdxId = legacy.licenseSpdxId),
            modalities = legacy.modalities,
            tasks = legacy.tasks,
            artifacts = listOf(
                ModelArtifact(
                    fileName = legacy.artifactFileName,
                    kind = ArtifactKind.WEIGHTS,
                    format = legacy.artifactFormat,
                    sha256 = legacy.artifactSha256,
                    sizeBytes = legacy.artifactSizeBytes,
                    quantization = legacy.quantization,
                ),
            ),
            backends = setOf(legacy.backend),
            context = ModelContextLimits(
                maxContextTokens = legacy.maxContextTokens,
                maxInputTokens = legacy.maxInputTokens,
                maxOutputTokens = legacy.maxOutputTokens,
            ),
            memory = ModelMemoryEstimate(
                weightsBytes = legacy.weightsBytes,
                kvCacheBytesPerToken = legacy.kvCacheBytesPerToken,
                runtimeOverheadBytes = legacy.runtimeOverheadBytes,
                requiredHeadroomBytes = legacy.requiredHeadroomBytes,
                estimatedPeakBytes = legacy.estimatedPeakBytes,
            ),
            requiredDeviceFeatures = legacy.requiredDeviceFeatures,
        )
        ModelManifestValidator.requireValid(migrated)
        return migrated
    }

    @kotlinx.serialization.Serializable
    data class ModelManifestV1(
        val schemaVersion: Int = 1,
        val id: String,
        val revision: String,
        val sourceRepository: String = "",
        val licenseSpdxId: String,
        val modalities: Set<ModelModality>,
        val tasks: Set<ModelTask>,
        val artifactFileName: String,
        val artifactFormat: ArtifactFormat,
        val artifactSha256: String,
        val artifactSizeBytes: Long,
        val quantization: String? = null,
        val backend: InferenceBackend,
        val maxContextTokens: Int,
        val maxInputTokens: Int,
        val maxOutputTokens: Int,
        val weightsBytes: Long,
        val kvCacheBytesPerToken: Long,
        val runtimeOverheadBytes: Long,
        val requiredHeadroomBytes: Long = 0,
        val estimatedPeakBytes: Long,
        val requiredDeviceFeatures: Set<DeviceFeature> = setOf(DeviceFeature.CPU),
    )
}

object ModelManifestValidator {
    private val modelIdPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]{1,127}$")
    private val sha256Pattern = Regex("^[0-9a-fA-F]{64}$")
    private val immutableRevisionPattern = Regex("^[0-9a-fA-F]{40}([0-9a-fA-F]{24})?$")
    private val licensePattern = Regex("^[A-Za-z0-9][A-Za-z0-9.+-]{0,63}$")
    private val mutableRevisionAliases = setOf("main", "master", "latest", "head")

    fun validate(manifest: ModelManifest): List<String> = buildList {
        if (manifest.schemaVersion != CURRENT_MODEL_MANIFEST_SCHEMA) {
            add("schemaVersion must be $CURRENT_MODEL_MANIFEST_SCHEMA.")
        }
        if (!modelIdPattern.matches(manifest.id)) {
            add("id must be a non-empty repository-style identifier of at most 128 characters.")
        }
        if (manifest.source.repository.isBlank()) {
            add("source.repository is required.")
        }
        val revision = manifest.source.revision
        if (revision.isBlank() || revision.any(Char::isWhitespace) || revision.lowercase() in mutableRevisionAliases) {
            add("source.revision must be an explicit, immutable revision identifier.")
        } else if (manifest.source.provider != ModelSourceProvider.LEGACY_CATALOG &&
            !immutableRevisionPattern.matches(revision)
        ) {
            add("source.revision must be a resolved 40- or 64-character commit/digest for this provider.")
        }
        if (!licensePattern.matches(manifest.license.spdxId)) {
            add("license.spdxId is required and must be an explicit identifier.")
        }
        validateOptionalHttpsUrl(manifest.source.modelCardUrl, "source.modelCardUrl", this)
        validateOptionalHttpsUrl(manifest.license.url, "license.url", this)

        if (manifest.modalities.isEmpty()) add("modalities must contain at least one modality.")
        if (manifest.tasks.isEmpty()) add("tasks must contain at least one supported task.")
        if (manifest.backends.isEmpty()) add("backends must contain at least one supported backend.")
        if (manifest.artifacts.none { it.kind == ArtifactKind.WEIGHTS }) {
            add("artifacts must contain at least one weights artifact.")
        }
        if (manifest.artifacts.isEmpty()) add("artifacts must not be empty.")

        manifest.artifacts.forEachIndexed { index, artifact ->
            val prefix = "artifacts[$index]"
            if (!isSafeRelativeFileName(artifact.fileName)) {
                add("$prefix.fileName must be a safe relative file name.")
            }
            if (!sha256Pattern.matches(artifact.sha256)) {
                add("$prefix.sha256 must contain exactly 64 hexadecimal characters.")
            }
            if (artifact.sizeBytes <= 0) add("$prefix.sizeBytes must be greater than zero.")
            if (artifact.quantization != null && artifact.quantization.isBlank()) {
                add("$prefix.quantization must be omitted rather than blank.")
            }
        }

        val context = manifest.context
        if (context.maxContextTokens <= 0) add("context.maxContextTokens must be positive.")
        if (context.maxInputTokens <= 0) add("context.maxInputTokens must be positive.")
        if (context.maxOutputTokens <= 0) add("context.maxOutputTokens must be positive.")
        if (context.maxInputTokens > context.maxContextTokens ||
            context.maxOutputTokens > context.maxContextTokens ||
            context.maxInputTokens.toLong() + context.maxOutputTokens > context.maxContextTokens.toLong()
        ) {
            add("input and output token limits must fit within maxContextTokens.")
        }

        val memory = manifest.memory
        if (memory.weightsBytes <= 0) add("memory.weightsBytes must be greater than zero.")
        if (memory.kvCacheBytesPerToken < 0) add("memory.kvCacheBytesPerToken must not be negative.")
        if (memory.runtimeOverheadBytes < 0) add("memory.runtimeOverheadBytes must not be negative.")
        if (memory.requiredHeadroomBytes < 0) add("memory.requiredHeadroomBytes must not be negative.")
        if (memory.estimatedPeakBytes <= 0) add("memory.estimatedPeakBytes must be greater than zero.")
        val minimumPeak = minimumPeakBytes(manifest)
        if (minimumPeak != null && memory.estimatedPeakBytes < minimumPeak) {
            add("memory.estimatedPeakBytes is below the calculated weights, KV-cache, overhead and headroom floor.")
        }
    }

    fun requireValid(manifest: ModelManifest) {
        val violations = validate(manifest)
        if (violations.isNotEmpty()) throw InvalidModelManifestException(violations)
    }

    private fun minimumPeakBytes(manifest: ModelManifest): Long? {
        val memory = manifest.memory
        val contextTokens = manifest.context.maxContextTokens.toLong()
        return try {
            val kvCache = Math.multiplyExact(memory.kvCacheBytesPerToken, contextTokens)
            Math.addExact(
                Math.addExact(
                    Math.addExact(memory.weightsBytes, kvCache),
                    memory.runtimeOverheadBytes,
                ),
                memory.requiredHeadroomBytes,
            )
        } catch (_: ArithmeticException) {
            // Overflow makes the estimate unusable; validation reports it as an invalid estimate.
            Long.MAX_VALUE
        }
    }

    private fun isSafeRelativeFileName(value: String): Boolean {
        if (value.isBlank() || value.startsWith('/') || value.startsWith('\\')) return false
        if (value.contains('\\') || value.any(Char::isISOControl)) return false
        val segments = value.split('/')
        return segments.none { it.isBlank() || it == "." || it == ".." }
    }

    private fun validateOptionalHttpsUrl(
        value: String?,
        field: String,
        violations: MutableList<String>,
    ) {
        if (value != null && !value.startsWith("https://", ignoreCase = true)) {
            violations += "$field must use HTTPS when supplied."
        }
    }
}

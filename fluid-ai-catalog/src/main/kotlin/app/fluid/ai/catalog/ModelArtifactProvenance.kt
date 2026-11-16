package app.fluid.ai.catalog

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

data class VerifiedRemoteArtifactMetadata(
    val fileName: String,
    val sizeBytes: Long,
)

data class HuggingFaceModelMetadata(
    val repository: String,
    val resolvedRevision: String,
    val licenseId: String?,
    val declaredTasks: Set<ModelTask>,
    val artifacts: List<VerifiedRemoteArtifactMetadata>,
)

/** Fetches model-card metadata for an exact immutable provider revision. */
fun interface HuggingFaceModelMetadataSource {
    fun fetch(repository: String, revision: String): HuggingFaceModelMetadata
}

class ModelProvenanceException(message: String, cause: Throwable? = null) :
    ArtifactIntakeException(message, cause)

data class VerifiedModelProvenance(
    val repository: String,
    val revision: String,
    val licenseId: String,
    val supportedTasks: Set<ModelTask>,
    val artifactCount: Int,
)

/**
 * Verifies the upstream repository identity and model-card declarations before any remote
 * artifact bytes are downloaded. This checks source metadata, not the artifact itself: the
 * artifact's SHA-256 is verified against downloaded bytes by ModelArtifactIntake.
 */
fun interface ModelProvenanceVerifier {
    fun verify(manifest: ModelManifest): VerifiedModelProvenance
}

class HuggingFaceModelProvenanceVerifier(
    private val metadataSource: HuggingFaceModelMetadataSource = HttpsHuggingFaceModelMetadataSource(),
) : ModelProvenanceVerifier {
    override fun verify(manifest: ModelManifest): VerifiedModelProvenance {
        ModelManifestValidator.requireValid(manifest)
        if (manifest.source.provider != ModelSourceProvider.HUGGING_FACE) {
            throw ModelProvenanceException("Hugging Face provenance verification requires a HUGGING_FACE source.")
        }

        val metadata = try {
            metadataSource.fetch(manifest.source.repository, manifest.source.revision)
        } catch (error: ModelProvenanceException) {
            throw error
        } catch (error: Exception) {
            throw ModelProvenanceException("Could not verify the model repository metadata.", error)
        }

        if (metadata.repository != manifest.source.repository) {
            throw ModelProvenanceException("The provider returned a different model repository ID.")
        }
        if (!metadata.resolvedRevision.equals(manifest.source.revision, ignoreCase = true)) {
            throw ModelProvenanceException("The provider did not resolve the requested immutable revision.")
        }

        val upstreamLicense = metadata.licenseId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ModelProvenanceException("The upstream model card does not declare a license.")
        if (!upstreamLicense.equals(manifest.license.spdxId, ignoreCase = true)) {
            throw ModelProvenanceException("The manifest license does not match the upstream model-card license.")
        }

        if (metadata.declaredTasks.isEmpty() || !metadata.declaredTasks.containsAll(manifest.tasks)) {
            throw ModelProvenanceException(
                "The manifest declares tasks that are not supported by the upstream model metadata.",
            )
        }

        val upstreamFiles = metadata.artifacts.associateBy { it.fileName }
        for (artifact in manifest.artifacts) {
            val upstream = upstreamFiles[artifact.fileName]
                ?: throw ModelProvenanceException(
                    "Artifact ${artifact.fileName} is not present at the pinned model revision.",
                )
            if (upstream.sizeBytes != artifact.sizeBytes) {
                throw ModelProvenanceException(
                    "Artifact ${artifact.fileName} size does not match the upstream revision metadata.",
                )
            }
        }

        return VerifiedModelProvenance(
            repository = metadata.repository,
            revision = metadata.resolvedRevision,
            licenseId = upstreamLicense,
            supportedTasks = metadata.declaredTasks,
            artifactCount = manifest.artifacts.size,
        )
    }
}

/**
 * Uses the documented Hugging Face model-info endpoint for a named revision and requests file
 * metadata. Missing license, revision, task or file-size information is rejected by the verifier.
 *
 * No access token is accepted by this adapter. Private/gated repositories requiring credentials
 * need a separately designed secure credential flow and are not silently accessed.
 */
class HttpsHuggingFaceModelMetadataSource(
    private val connectTimeoutMillis: Int = 15_000,
    private val readTimeoutMillis: Int = 20_000,
) : HuggingFaceModelMetadataSource {
    override fun fetch(repository: String, revision: String): HuggingFaceModelMetadata {
        val url = buildUrl(repository, revision)
        val connection = url.openConnection() as? HttpURLConnection
            ?: throw IOException("Hugging Face metadata URL did not create an HTTP connection.")
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"
        connection.connectTimeout = connectTimeoutMillis
        connection.readTimeout = readTimeoutMillis
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", USER_AGENT)

        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                throw ModelProvenanceException("Hugging Face model metadata returned HTTP $status.")
            }
            val body = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                val result = StringBuilder()
                val buffer = CharArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_METADATA_CHARS) {
                        throw ModelProvenanceException("Hugging Face model metadata exceeded its size bound.")
                    }
                    result.append(buffer, 0, read)
                }
                result.toString()
            }
            return parseMetadata(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun buildUrl(repository: String, revision: String): URL {
        val parts = repository.split('/')
        if (parts.size != 2 || parts.any { it.isBlank() || it == "." || it == ".." ||
                !it.matches(Regex("[A-Za-z0-9_.-]+")) }
        ) {
            throw ModelProvenanceException("Hugging Face repository ID must be a safe namespace/name.")
        }
        if (!Regex("^[0-9a-fA-F]{40}([0-9a-fA-F]{24})?$").matches(revision)) {
            throw ModelProvenanceException("Hugging Face source revision must be an immutable commit SHA.")
        }
        val encodedRepository = parts.joinToString("/") { encodeSegment(it) }
        return URL(
            "https://huggingface.co/api/models/" + encodedRepository +
                "/revision/" + encodeSegment(revision) + "?blobs=true",
        )
    }

    internal fun parseMetadata(raw: String): HuggingFaceModelMetadata {
        val root = try {
            Json.parseToJsonElement(raw) as? JsonObject
                ?: throw ModelProvenanceException("Hugging Face model metadata root must be an object.")
        } catch (error: SerializationException) {
            throw ModelProvenanceException("Hugging Face model metadata is malformed JSON.", error)
        }

        val id = root.string("id")
            ?: throw ModelProvenanceException("Hugging Face metadata omitted the repository ID.")
        val sha = root.string("sha")
            ?: throw ModelProvenanceException("Hugging Face metadata omitted the resolved revision SHA.")
        val cardData = root["cardData"] as? JsonObject
        val license = cardData?.string("license")
        val tasks = linkedSetOf<ModelTask>()
        root.string("pipeline_tag")?.let { taskTag(it)?.let(tasks::add) }
        (root["tags"] as? JsonArray)?.forEach { item ->
            item.asString()?.let { taskTag(it)?.let(tasks::add) }
        }
        cardData?.array("tags")?.forEach { item ->
            item.asString()?.let { taskTag(it)?.let(tasks::add) }
        }

        val siblings = root["siblings"] as? JsonArray
            ?: throw ModelProvenanceException("Hugging Face metadata omitted repository artifact listings.")
        val artifacts = siblings.mapNotNull { value ->
            val file = value as? JsonObject ?: return@mapNotNull null
            val fileName = file.string("rfilename") ?: return@mapNotNull null
            val size = file.long("size")
                ?: (file["lfs"] as? JsonObject)?.long("size")
                ?: return@mapNotNull null
            VerifiedRemoteArtifactMetadata(fileName, size)
        }

        return HuggingFaceModelMetadata(
            repository = id,
            resolvedRevision = sha,
            licenseId = license,
            declaredTasks = tasks,
            artifacts = artifacts,
        )
    }

    private fun JsonObject.string(name: String): String? = this[name]?.asString()

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

    private fun JsonElement.asString(): String? =
        (this as? JsonPrimitive)?.contentOrNull

    private fun taskTag(raw: String): ModelTask? = when (raw.lowercase()) {
        "text-generation" -> ModelTask.TEXT_GENERATION
        "feature-extraction", "sentence-similarity" -> ModelTask.EMBEDDINGS
        "automatic-speech-recognition" -> ModelTask.AUTOMATIC_SPEECH_RECOGNITION
        "text-to-speech", "text-to-audio" -> ModelTask.TEXT_TO_SPEECH
        "text-to-image" -> ModelTask.IMAGE_GENERATION
        "image-classification", "image-to-text", "image-text-to-text",
        "object-detection", "document-question-answering", "visual-question-answering" -> ModelTask.VISION
        "ocr", "optical-character-recognition" -> ModelTask.OCR
        else -> null
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private companion object {
        const val USER_AGENT = "FluidModelCatalog/1"
        const val MAX_METADATA_CHARS = 2 * 1024 * 1024
    }
}

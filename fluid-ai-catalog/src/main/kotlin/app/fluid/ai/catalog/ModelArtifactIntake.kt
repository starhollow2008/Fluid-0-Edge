package app.fluid.ai.catalog

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * A transport response for a single artifact request. rangeStart/totalBytes are populated from
 * Content-Range on HTTP 206 responses; a transport that cannot parse the header returns null.
 */
interface ArtifactTransportResponse : Closeable {
    val statusCode: Int
    val rangeStart: Long?
    val totalBytes: Long?
    val body: InputStream
}

/** Opens an HTTPS artifact URL, optionally requesting bytes starting at [rangeStart]. */
fun interface ArtifactTransport {
    fun open(url: URL, rangeStart: Long): ArtifactTransportResponse
}

/** Cancellation is checked between bounded read operations. */
fun interface IntakeCancellation {
    fun isCancelled(): Boolean

    companion object {
        val NONE = IntakeCancellation { false }
    }
}

fun interface ArtifactIntakeProgressListener {
    fun onProgress(progress: ArtifactIntakeProgress)

    companion object {
        val NONE = ArtifactIntakeProgressListener { }
    }
}

data class ArtifactIntakeProgress(
    val artifactName: String,
    val bytesReceived: Long,
    val totalBytes: Long,
    val resumedFromBytes: Long,
)

data class VerifiedModelArtifact(
    /** The full manifest is retained so source, revision and license remain attached. */
    val manifest: ModelManifest,
    val artifact: ModelArtifact,
    val file: File,
    val verifiedSha256: String,
    /** Provider revision/license/task evidence; null only for explicit local imports. */
    val provenance: VerifiedModelProvenance? = null,
)

open class ArtifactIntakeException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

class UnsupportedArtifactSourceException(message: String) : ArtifactIntakeException(message)
class UnsafeArtifactDestinationException(message: String) : ArtifactIntakeException(message)
class InsufficientArtifactStorageException(message: String) : ArtifactIntakeException(message)
class ArtifactHttpStatusException(val status: Int) :
    ArtifactIntakeException("Artifact server returned HTTP status " + status + ".")
class ArtifactRangeException(message: String) : ArtifactIntakeException(message)
class ArtifactIntegrityException(message: String) : ArtifactIntakeException(message)
class ArtifactDownloadIncompleteException(
    val partialFile: File,
    val receivedBytes: Long,
    val expectedBytes: Long,
) : ArtifactIntakeException(
    "Artifact transfer ended at " + receivedBytes + " of " + expectedBytes +
        " bytes; the partial file is retained for resume.",
)
class ArtifactIntakeCancelledException(val partialFile: File) :
    ArtifactIntakeException("Artifact intake was cancelled; its partial file is not usable.")
class ArtifactTransportException(message: String, cause: Throwable? = null) :
    ArtifactIntakeException(message, cause)

/**
 * Explicit, hash-verifying intake for model artifacts.
 *
 * A transfer is staged in a hidden .part file under an app-private model directory. Only after
 * the exact byte count and SHA-256 digest match the manifest is that file atomically renamed to
 * its final artifact name. A returned VerifiedModelArtifact is the only success/ready signal;
 * partial files are never returned as usable artifacts.
 *
 * All public operations are synchronous and may block on network or storage I/O. Call them from
 * a bounded worker/IO executor, never from the Android main thread or a Binder transaction.
 * Cancellation is cooperative between bounded read operations; progress callbacks execute on
 * the calling thread and should return quickly.
 */
class ModelArtifactIntake(
    private val transport: ArtifactTransport = HttpsArtifactTransport(),
    private val provenanceVerifier: ModelProvenanceVerifier = HuggingFaceModelProvenanceVerifier(),
) {
    fun downloadFromHuggingFace(
        manifest: ModelManifest,
        artifact: ModelArtifact,
        storageRoot: File,
        cancellation: IntakeCancellation = IntakeCancellation.NONE,
        progress: ArtifactIntakeProgressListener = ArtifactIntakeProgressListener.NONE,
    ): VerifiedModelArtifact {
        validateArtifactMembership(manifest, artifact)
        if (manifest.source.provider != ModelSourceProvider.HUGGING_FACE) {
            throw UnsupportedArtifactSourceException(
                "Only immutable Hugging Face sources support direct remote download.",
            )
        }

        // Verify the upstream repository, immutable revision, license, task declaration,
        // and artifact name/size before downloading or treating an existing file as ready.
        val provenance = provenanceVerifier.verify(manifest)
        val paths = resolvePaths(storageRoot, manifest, artifact)
        existingVerified(paths.target, manifest, artifact, provenance)?.let { return it }

        var offset = paths.partial.length()
        if (offset > artifact.sizeBytes) {
            Files.deleteIfExists(paths.partial.toPath())
            offset = 0
        }
        if (offset == artifact.sizeBytes && paths.partial.isFile) {
            // A process may have died after the final write but before atomic publication.
            // Verify and publish locally instead of depending on the server's 416 behavior.
            return completeStagedArtifact(paths, manifest, artifact, provenance)
        }
        ensureAvailableSpace(paths.partial.parentFile, artifact.sizeBytes - offset)

        val url = HuggingFaceArtifactUrl.build(manifest, artifact)
        val response = try {
            transport.open(url, offset)
        } catch (error: Exception) {
            throw ArtifactTransportException("Could not open the model artifact transport.", error)
        }

        response.use {
            val append: Boolean
            val startOffset: Long
            when (response.statusCode) {
                HttpURLConnection.HTTP_OK -> {
                    // Some object stores ignore Range and return the complete object. Restart
                    // from byte zero rather than appending a duplicate body.
                    append = false
                    startOffset = 0
                }
                HttpURLConnection.HTTP_PARTIAL -> {
                    if (response.rangeStart != offset) {
                        throw ArtifactRangeException(
                            "Server returned a partial response with an unexpected range start.",
                        )
                    }
                    if (response.totalBytes != null && response.totalBytes != artifact.sizeBytes) {
                        throw ArtifactIntegrityException(
                            "Server Content-Range size does not match the manifest.",
                        )
                    }
                    append = offset > 0
                    startOffset = offset
                }
                416 -> {
                    if (offset == artifact.sizeBytes) {
                        return completeStagedArtifact(paths, manifest, artifact, provenance)
                    }
                    throw ArtifactRangeException(
                        "Server rejected the resume offset; the partial file remains unverified.",
                    )
                }
                else -> throw ArtifactHttpStatusException(response.statusCode)
            }

            ensureAvailableSpace(
                paths.partial.parentFile,
                artifact.sizeBytes - startOffset,
            )
            val digest = newSha256Digest()
            if (append) updateDigestFromFile(digest, paths.partial)
            var received = startOffset
            val options = outputOptions(append)
            Files.newOutputStream(paths.partial.toPath(), *options).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    if (cancellation.isCancelled()) {
                        throw ArtifactIntakeCancelledException(paths.partial)
                    }
                    val read = response.body.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (received + read > artifact.sizeBytes) {
                        Files.deleteIfExists(paths.partial.toPath())
                        throw ArtifactIntegrityException(
                            "Server sent more bytes than the manifest declares.",
                        )
                    }
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    received += read
                    progress.onProgress(
                        ArtifactIntakeProgress(
                            artifactName = artifact.fileName,
                            bytesReceived = received,
                            totalBytes = artifact.sizeBytes,
                            resumedFromBytes = startOffset,
                        ),
                    )
                }
                output.flush()
            }

            if (received != artifact.sizeBytes) {
                throw ArtifactDownloadIncompleteException(
                    paths.partial,
                    received,
                    artifact.sizeBytes,
                )
            }
            return finishVerifiedTransfer(
                paths = paths,
                manifest = manifest,
                artifact = artifact,
                digest = digest,
                provenance = provenance,
            )
        }
    }

    /**
     * Imports bytes from an explicitly selected local stream. The caller owns the selection UI;
     * this method never scans shared storage or discovers/imports files automatically.
     */
    fun importLocalArtifact(
        manifest: ModelManifest,
        artifact: ModelArtifact,
        input: InputStream,
        storageRoot: File,
        cancellation: IntakeCancellation = IntakeCancellation.NONE,
        progress: ArtifactIntakeProgressListener = ArtifactIntakeProgressListener.NONE,
    ): VerifiedModelArtifact {
        validateArtifactMembership(manifest, artifact)
        if (manifest.source.provider != ModelSourceProvider.LOCAL_IMPORT) {
            throw UnsupportedArtifactSourceException(
                "Explicit local import requires a manifest with LOCAL_IMPORT provenance.",
            )
        }
        val paths = resolvePaths(storageRoot, manifest, artifact)
        existingVerified(paths.target, manifest, artifact)?.let { return it }

        // Local picker streams are not seekable by this contract. Start a clean staging copy;
        // a cancelled import is never treated as a resumable download.
        Files.deleteIfExists(paths.partial.toPath())
        ensureAvailableSpace(paths.partial.parentFile, artifact.sizeBytes)

        val digest = newSha256Digest()
        var received = 0L
        input.use { source ->
            Files.newOutputStream(paths.partial.toPath(), *outputOptions(append = false)).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    if (cancellation.isCancelled()) {
                        throw ArtifactIntakeCancelledException(paths.partial)
                    }
                    val read = source.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (received + read > artifact.sizeBytes) {
                        Files.deleteIfExists(paths.partial.toPath())
                        throw ArtifactIntegrityException(
                            "Imported file is larger than the manifest declares.",
                        )
                    }
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    received += read
                    progress.onProgress(
                        ArtifactIntakeProgress(
                            artifactName = artifact.fileName,
                            bytesReceived = received,
                            totalBytes = artifact.sizeBytes,
                            resumedFromBytes = 0,
                        ),
                    )
                }
                output.flush()
            }
        }

        if (received != artifact.sizeBytes) {
            Files.deleteIfExists(paths.partial.toPath())
            throw ArtifactIntegrityException(
                "Imported file size does not match the manifest.",
            )
        }
        return finishVerifiedTransfer(paths, manifest, artifact, digest)
    }

    private fun validateArtifactMembership(manifest: ModelManifest, artifact: ModelArtifact) {
        ModelManifestValidator.requireValid(manifest)
        if (artifact !in manifest.artifacts) {
            throw ArtifactIntegrityException("Artifact metadata is not part of the supplied manifest.")
        }
    }

    private data class ArtifactPaths(
        val modelDirectory: File,
        val target: File,
        val partial: File,
    )

    private fun resolvePaths(
        storageRoot: File,
        manifest: ModelManifest,
        artifact: ModelArtifact,
    ): ArtifactPaths {
        val root = storageRoot.canonicalFile
        if (!root.exists() && !root.mkdirs()) {
            throw UnsafeArtifactDestinationException("Could not create model storage root.")
        }
        if (!root.isDirectory) {
            throw UnsafeArtifactDestinationException("Model storage root is not a directory.")
        }

        // Hash the model ID and immutable revision into a single path segment. Untrusted
        // repository/model identifiers never become filesystem path components.
        val modelKeyInput = listOf(
            manifest.source.provider.name,
            manifest.source.repository,
            manifest.id,
            manifest.source.revision,
        ).joinToString("\n")
        val modelKey = sha256Hex(modelKeyInput.toByteArray(StandardCharsets.UTF_8))
        val modelDirectory = File(root, modelKey).absoluteFile.normalize()
        requireInside(root, modelDirectory)
        if (Files.isSymbolicLink(modelDirectory.toPath())) {
            throw UnsafeArtifactDestinationException("Model artifact directory cannot be a symbolic link.")
        }
        if (!modelDirectory.exists() && !modelDirectory.mkdirs()) {
            throw UnsafeArtifactDestinationException("Could not create model artifact directory.")
        }
        if (!modelDirectory.isDirectory) {
            throw UnsafeArtifactDestinationException("Model artifact destination is not a directory.")
        }

        // Walk the validated relative filename one component at a time. Check the lexical path
        // before resolving it: canonicalizing first would hide an in-root symlink by replacing
        // the symlink path with its target path.
        val segments = artifact.fileName.split('/')
        var parent = modelDirectory
        for (segment in segments.dropLast(1)) {
            val next = File(parent, segment).absoluteFile.normalize()
            requireInside(modelDirectory, next)
            if (Files.isSymbolicLink(next.toPath())) {
                throw UnsafeArtifactDestinationException("Symbolic-link artifact directories are not accepted.")
            }
            if (!next.exists() && !next.mkdir()) {
                throw UnsafeArtifactDestinationException("Could not create artifact destination directory.")
            }
            if (!next.isDirectory) {
                throw UnsafeArtifactDestinationException("Artifact destination component is not a directory.")
            }
            parent = next
        }

        val target = File(parent, segments.last()).absoluteFile.normalize()
        val partial = File(parent, "." + target.name + ".part").absoluteFile.normalize()
        requireInside(modelDirectory, target)
        requireInside(modelDirectory, partial)
        if (Files.isSymbolicLink(target.toPath()) || Files.isSymbolicLink(partial.toPath())) {
            throw UnsafeArtifactDestinationException("Symbolic-link artifact destinations are not accepted.")
        }
        return ArtifactPaths(modelDirectory, target, partial)
    }

    private fun requireInside(root: File, child: File) {
        if (!child.toPath().startsWith(root.toPath())) {
            throw UnsafeArtifactDestinationException("Artifact path escapes the model storage directory.")
        }
    }

    private fun existingVerified(
        target: File,
        manifest: ModelManifest,
        artifact: ModelArtifact,
        provenance: VerifiedModelProvenance? = null,
    ): VerifiedModelArtifact? {
        if (!target.exists()) return null
        if (Files.isSymbolicLink(target.toPath()) ||
            target.length() != artifact.sizeBytes ||
            !hashFile(target).equals(artifact.sha256, ignoreCase = true)
        ) {
            throw ArtifactIntegrityException(
                "An existing artifact at the destination does not match its declared size and digest.",
            )
        }
        return VerifiedModelArtifact(manifest, artifact, target, artifact.sha256.lowercase(), provenance)
    }

    private fun completeStagedArtifact(
        paths: ArtifactPaths,
        manifest: ModelManifest,
        artifact: ModelArtifact,
        provenance: VerifiedModelProvenance,
    ): VerifiedModelArtifact {
        if (!paths.partial.isFile || paths.partial.length() != artifact.sizeBytes) {
            throw ArtifactRangeException("A 416 response did not correspond to a complete staged file.")
        }
        val digest = hashFile(paths.partial)
        if (!digest.equals(artifact.sha256, ignoreCase = true)) {
            Files.deleteIfExists(paths.partial.toPath())
            throw ArtifactIntegrityException("The staged artifact digest does not match its manifest.")
        }
        return publishVerifiedFile(paths, manifest, artifact, digest, provenance)
    }

    private fun finishVerifiedTransfer(
        paths: ArtifactPaths,
        manifest: ModelManifest,
        artifact: ModelArtifact,
        digest: MessageDigest,
        provenance: VerifiedModelProvenance? = null,
    ): VerifiedModelArtifact {
        val actualDigest = digest.digest().toHex()
        if (actualDigest != artifact.sha256.lowercase()) {
            Files.deleteIfExists(paths.partial.toPath())
            throw ArtifactIntegrityException("Artifact SHA-256 does not match the manifest.")
        }
        return publishVerifiedFile(paths, manifest, artifact, actualDigest, provenance)
    }

    private fun publishVerifiedFile(
        paths: ArtifactPaths,
        manifest: ModelManifest,
        artifact: ModelArtifact,
        digest: String,
        provenance: VerifiedModelProvenance? = null,
    ): VerifiedModelArtifact {
        try {
            Files.move(
                paths.partial.toPath(),
                paths.target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (error: AtomicMoveNotSupportedException) {
            throw ArtifactIntakeException(
                "The model storage filesystem does not support atomic publication; artifact was not marked usable.",
                error,
            )
        } catch (error: IOException) {
            // A concurrent intake may have published the same artifact. Reuse it only after
            // independently checking its length and digest.
            val concurrent = existingVerified(paths.target, manifest, artifact, provenance)
            if (concurrent != null) return concurrent
            throw ArtifactIntakeException("Could not atomically publish the verified model artifact.", error)
        }
        return VerifiedModelArtifact(manifest, artifact, paths.target, digest, provenance)
    }

    private fun ensureAvailableSpace(directory: File, remainingBytes: Long) {
        val required = try {
            Math.addExact(remainingBytes, STORAGE_RESERVE_BYTES)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
        if (directory.usableSpace < required) {
            throw InsufficientArtifactStorageException(
                "Not enough storage for the remaining artifact bytes and safety reserve.",
            )
        }
    }

    private fun outputOptions(append: Boolean): Array<OpenOption> {
        val options = mutableSetOf<OpenOption>(
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS,
        )
        options += if (append) StandardOpenOption.APPEND else StandardOpenOption.TRUNCATE_EXISTING
        return options.toTypedArray()
    }

    private fun updateDigestFromFile(digest: MessageDigest, file: File) {
        file.inputStream().use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
    }

    private fun hashFile(file: File): String {
        val digest = newSha256Digest()
        updateDigestFromFile(digest, file)
        return digest.digest().toHex()
    }

    private fun newSha256Digest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    }

    private fun ByteArray.toHex(): String = joinToString(separator = "") { byte ->
        val value = byte.toInt() and 0xff
        HEX[value ushr 4].toString() + HEX[value and 0x0f]
    }

    private companion object {
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val STORAGE_RESERVE_BYTES = 1L * 1024 * 1024
        const val HEX = "0123456789abcdef"
    }
}

/** Builds a deterministic HTTPS URL from the immutable manifest source and relative artifact. */
object HuggingFaceArtifactUrl {
    fun build(manifest: ModelManifest, artifact: ModelArtifact): URL {
        ModelManifestValidator.requireValid(manifest)
        if (manifest.source.provider != ModelSourceProvider.HUGGING_FACE) {
            throw UnsupportedArtifactSourceException("Manifest source is not Hugging Face.")
        }
        if (artifact !in manifest.artifacts) {
            throw ArtifactIntegrityException("Artifact does not belong to the supplied manifest.")
        }

        val repositorySegments = manifest.source.repository.split('/')
        if (repositorySegments.size != 2 ||
            repositorySegments.any { it.isBlank() || it == "." || it == ".." ||
                !it.matches(Regex("[A-Za-z0-9_.-]+")) }
        ) {
            throw UnsupportedArtifactSourceException("Hugging Face repository ID is not a safe namespace/name.")
        }
        val artifactPath = artifact.fileName.split('/').joinToString("/") { encodePathSegment(it) }
        val repositoryPath = repositorySegments.joinToString("/") { encodePathSegment(it) }
        val revision = manifest.source.revision
        return URL(
            "https://huggingface.co/" + repositoryPath + "/resolve/" + revision +
                "/" + artifactPath + "?download=true",
        )
    }

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

/** HTTPS-only transport with bounded redirects and byte-range support. */
class HttpsArtifactTransport(
    private val connectTimeoutMillis: Int = 15_000,
    private val readTimeoutMillis: Int = 30_000,
) : ArtifactTransport {
    override fun open(url: URL, rangeStart: Long): ArtifactTransportResponse {
        requireHttps(url)
        require(rangeStart >= 0) { "Range start cannot be negative." }
        var current = url
        val visited = mutableSetOf<String>()

        repeat(MAX_REDIRECTS + 1) {
            if (!visited.add(current.toExternalForm())) {
                throw IOException("Artifact server redirect loop.")
            }
            val connection = current.openConnection() as? HttpURLConnection
                ?: throw IOException("Artifact URL did not create an HTTP connection.")
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (rangeStart > 0) {
                connection.setRequestProperty("Range", "bytes=" + rangeStart + "-")
            }

            val status = try {
                connection.responseCode
            } catch (error: IOException) {
                connection.disconnect()
                throw error
            }
            if (status in REDIRECT_STATUSES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect response did not include Location.")
                current = URL(current, location)
                requireHttps(current)
            } else {
                val contentRange = connection.getHeaderField("Content-Range")
                val parsedRange = parseContentRange(contentRange)
                return HttpArtifactTransportResponse(
                    connection = connection,
                    statusCode = status,
                    rangeStart = parsedRange?.first,
                    totalBytes = parsedRange?.second,
                )
            }
        }
        throw IOException("Artifact server exceeded the redirect limit.")
    }

    private fun requireHttps(url: URL) {
        if (!url.protocol.equals("https", ignoreCase = true) || url.userInfo != null || url.host.isBlank()) {
            throw IOException("Model artifact transport only accepts HTTPS URLs without user information.")
        }
    }

    private fun parseContentRange(header: String?): Pair<Long, Long?>? {
        if (header == null) return null
        val match = CONTENT_RANGE.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeUnless { it == "*" }?.toLongOrNull()
        return start to total
    }

    private class HttpArtifactTransportResponse(
        private val connection: HttpURLConnection,
        override val statusCode: Int,
        override val rangeStart: Long?,
        override val totalBytes: Long?,
    ) : ArtifactTransportResponse {
        private var openedBody: InputStream? = null

        override val body: InputStream
            get() {
                val existing = openedBody
                if (existing != null) return existing
                return connection.inputStream.also { openedBody = it }
            }

        override fun close() {
            try {
                openedBody?.close()
                connection.errorStream?.close()
            } catch (_: Exception) {
                // Closing the response body is best-effort during transport teardown.
            } finally {
                try {
                    connection.disconnect()
                } catch (_: Exception) {
                    // Disconnect is best-effort after stream closure.
                }
            }
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        const val USER_AGENT = "FluidModelIntake/1"
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        val CONTENT_RANGE = Regex("""bytes ([0-9]+)-([0-9]+)/([0-9]+|\*)""")
    }
}

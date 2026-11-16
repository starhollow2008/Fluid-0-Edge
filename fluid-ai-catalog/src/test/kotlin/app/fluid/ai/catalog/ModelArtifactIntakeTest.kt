package app.fluid.ai.catalog

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelArtifactIntakeTest {
    private val payload = ByteArray(256 * 1024) { index -> ((index * 31) % 251).toByte() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun manifest(
        bytes: ByteArray = payload,
        provider: ModelSourceProvider = ModelSourceProvider.HUGGING_FACE,
        digest: String = sha256(bytes),
        fileName: String = "weights/model.gguf",
    ): ModelManifest = ModelManifest(
        id = "fluid/test-model",
        source = ModelSource(
            provider = provider,
            repository = "fluid/test-model",
            revision = "0123456789abcdef0123456789abcdef01234567",
            modelCardUrl = "https://huggingface.co/fluid/test-model",
        ),
        license = ModelLicense(
            spdxId = "Apache-2.0",
            url = "https://www.apache.org/licenses/LICENSE-2.0",
        ),
        modalities = setOf(ModelModality.TEXT),
        tasks = setOf(ModelTask.TEXT_GENERATION),
        artifacts = listOf(
            ModelArtifact(
                fileName = fileName,
                kind = ArtifactKind.WEIGHTS,
                format = ArtifactFormat.GGUF,
                sha256 = digest,
                sizeBytes = bytes.size.toLong(),
                quantization = "Q4_K_M",
            ),
        ),
        backends = setOf(InferenceBackend.LLAMA_CPP),
        context = ModelContextLimits(
            maxContextTokens = 1_024,
            maxInputTokens = 768,
            maxOutputTokens = 256,
        ),
        memory = ModelMemoryEstimate(
            weightsBytes = bytes.size.toLong(),
            kvCacheBytesPerToken = 0,
            runtimeOverheadBytes = 4_096,
            requiredHeadroomBytes = 4_096,
            estimatedPeakBytes = bytes.size.toLong() + 8_192,
        ),
        requiredDeviceFeatures = setOf(DeviceFeature.CPU),
    )

    private fun validProvenanceVerifier(): ModelProvenanceVerifier =
        ModelProvenanceVerifier { manifest ->
            VerifiedModelProvenance(
                repository = manifest.source.repository,
                revision = manifest.source.revision,
                licenseId = manifest.license.spdxId,
                supportedTasks = manifest.tasks,
                artifactCount = manifest.artifacts.size,
            )
        }

    private class FakeResponse(
        override val statusCode: Int,
        override val rangeStart: Long?,
        override val totalBytes: Long?,
        override val body: InputStream,
    ) : ArtifactTransportResponse {
        var closed = false
            private set

        override fun close() {
            closed = true
            body.close()
        }
    }

    private class FakeTransport(
        private val responder: (rangeStart: Long) -> ArtifactTransportResponse,
    ) : ArtifactTransport {
        val requestedOffsets = mutableListOf<Long>()
        val requestedUrls = mutableListOf<String>()

        override fun open(url: java.net.URL, rangeStart: Long): ArtifactTransportResponse {
            requestedOffsets += rangeStart
            requestedUrls += url.toExternalForm()
            return responder(rangeStart)
        }
    }

    @Test
    fun `download publishes only exact size and SHA verified artifacts`() {
        val root = Files.createTempDirectory("fluid-artifact-success").toFile()
        val fixture = manifest()
        val response = FakeResponse(
            statusCode = 200,
            rangeStart = null,
            totalBytes = payload.size.toLong(),
            body = ByteArrayInputStream(payload),
        )
        val transport = FakeTransport { response }
        val updates = mutableListOf<ArtifactIntakeProgress>()
        try {
            val verified = ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                manifest = fixture,
                artifact = fixture.artifacts.single(),
                storageRoot = root,
                progress = ArtifactIntakeProgressListener { updates += it },
            )

            assertTrue(verified.file.isFile)
            assertEquals(payload.size.toLong(), verified.file.length())
            assertEquals(sha256(payload), verified.verifiedSha256)
            assertEquals(fixture.license, verified.manifest.license)
            assertEquals(fixture.source, verified.manifest.source)
            assertNotNull(verified.provenance)
            assertEquals(fixture.license.spdxId, verified.provenance?.licenseId)
            assertTrue(transport.requestedUrls.single().startsWith("https://huggingface.co/"))
            assertEquals(payload.size.toLong(), updates.last().bytesReceived)
            assertTrue(response.closed)
            assertFalse(File(verified.file.parentFile, ".${verified.file.name}.part").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `interrupted transfer resumes from partial length and atomically publishes`() {
        val root = Files.createTempDirectory("fluid-artifact-resume").toFile()
        val fixture = manifest()
        val resumeAt = 64 * 1024
        val transport = FakeTransport { offset ->
            if (offset == 0L) {
                FakeResponse(
                    statusCode = 206,
                    rangeStart = 0,
                    totalBytes = payload.size.toLong(),
                    body = ByteArrayInputStream(payload.copyOfRange(0, resumeAt)),
                )
            } else {
                FakeResponse(
                    statusCode = 206,
                    rangeStart = offset,
                    totalBytes = payload.size.toLong(),
                    body = ByteArrayInputStream(payload.copyOfRange(offset.toInt(), payload.size)),
                )
            }
        }
        val intake = ModelArtifactIntake(transport, validProvenanceVerifier())
        try {
            try {
                intake.downloadFromHuggingFace(fixture, fixture.artifacts.single(), root)
                throw AssertionError("Expected an incomplete transfer")
            } catch (error: ArtifactDownloadIncompleteException) {
                assertEquals(resumeAt.toLong(), error.receivedBytes)
                assertTrue(error.partialFile.isFile)
                assertFalse(File(error.partialFile.parentFile, fixture.artifacts.single().fileName).exists())
            }

            val verified = intake.downloadFromHuggingFace(fixture, fixture.artifacts.single(), root)

            assertEquals(listOf(0L, resumeAt.toLong()), transport.requestedOffsets)
            assertEquals(payload.toList(), verified.file.readBytes().toList())
            assertEquals(sha256(payload), verified.verifiedSha256)
            assertFalse(File(verified.file.parentFile, ".model.gguf.part").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `server range start mismatch does not append untrusted bytes`() {
        val root = Files.createTempDirectory("fluid-artifact-range-mismatch").toFile()
        val fixture = manifest()
        val prefix = payload.copyOfRange(0, 32 * 1024)
        val modelKey = sha256(
            listOf(
                fixture.source.provider.name,
                fixture.source.repository,
                fixture.id,
                fixture.source.revision,
            ).joinToString("\n").toByteArray(Charsets.UTF_8),
        )
        val partial = File(File(File(root, modelKey), "weights"), ".model.gguf.part")
        assertTrue(partial.parentFile.mkdirs())
        partial.writeBytes(prefix)
        val transport = FakeTransport {
            FakeResponse(
                statusCode = 206,
                rangeStart = prefix.size.toLong() + 1,
                totalBytes = payload.size.toLong(),
                body = ByteArrayInputStream(payload.copyOfRange(prefix.size, payload.size)),
            )
        }

        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected range start mismatch")
            } catch (_: ArtifactRangeException) {
                // The server did not resume at the requested offset.
            }
            assertEquals(prefix.toList(), partial.readBytes().toList())
            assertFalse(File(partial.parentFile, "model.gguf").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `server content range total must match manifest size`() {
        val root = Files.createTempDirectory("fluid-artifact-range-total").toFile()
        val fixture = manifest()
        val prefix = payload.copyOfRange(0, 24 * 1024)
        val modelKey = sha256(
            listOf(
                fixture.source.provider.name,
                fixture.source.repository,
                fixture.id,
                fixture.source.revision,
            ).joinToString("\n").toByteArray(Charsets.UTF_8),
        )
        val partial = File(File(File(root, modelKey), "weights"), ".model.gguf.part")
        assertTrue(partial.parentFile.mkdirs())
        partial.writeBytes(prefix)
        val transport = FakeTransport {
            FakeResponse(
                statusCode = 206,
                rangeStart = prefix.size.toLong(),
                totalBytes = payload.size.toLong() + 1,
                body = ByteArrayInputStream(payload.copyOfRange(prefix.size, payload.size)),
            )
        }

        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected Content-Range total mismatch")
            } catch (error: ArtifactIntegrityException) {
                assertTrue(error.message!!.contains("Content-Range"))
            }
            assertEquals(prefix.toList(), partial.readBytes().toList())
            assertFalse(File(partial.parentFile, "model.gguf").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `complete staged file from a previous process is verified without a new request`() {
        val root = Files.createTempDirectory("fluid-artifact-staged-complete").toFile()
        val fixture = manifest()
        val modelKey = sha256(
            listOf(
                fixture.source.provider.name,
                fixture.source.repository,
                fixture.id,
                fixture.source.revision,
            ).joinToString("\n").toByteArray(Charsets.UTF_8),
        )
        val partial = File(File(File(root, modelKey), "weights"), ".model.gguf.part")
        assertTrue(partial.parentFile.mkdirs())
        partial.writeBytes(payload)

        val transport = FakeTransport {
            throw AssertionError("A complete staged artifact must not need another HTTP request")
        }
        try {
            val verified = ModelArtifactIntake(transport, validProvenanceVerifier())
                .downloadFromHuggingFace(fixture, fixture.artifacts.single(), root)

            assertEquals(payload.size.toLong(), verified.file.length())
            assertEquals(sha256(payload), verified.verifiedSha256)
            assertEquals(emptyList<Long>(), transport.requestedOffsets)
            assertFalse(partial.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `cancellation retains an unverified part but never publishes a ready file`() {
        val root = Files.createTempDirectory("fluid-artifact-cancel").toFile()
        val fixture = manifest()
        var cancelled = false
        val stream = object : ByteArrayInputStream(payload) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, minOf(length, 16 * 1024))
                if (count > 0) cancelled = true
                return count
            }
        }
        val transport = FakeTransport {
            FakeResponse(200, null, payload.size.toLong(), stream)
        }
        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                    cancellation = IntakeCancellation { cancelled },
                )
                throw AssertionError("Expected cancellation")
            } catch (error: ArtifactIntakeCancelledException) {
                assertTrue(error.partialFile.isFile)
                assertTrue(error.partialFile.length() > 0)
                assertTrue(error.partialFile.length() < payload.size)
                assertFalse(File(error.partialFile.parentFile, fixture.artifacts.single().fileName).exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `hash mismatch removes the partial file and never yields a usable artifact`() {
        val root = Files.createTempDirectory("fluid-artifact-hash").toFile()
        val fixture = manifest()
        val wrongBytes = payload.copyOf().also { it[0] = (it[0].toInt() xor 0x7f).toByte() }
        val transport = FakeTransport {
            FakeResponse(200, null, payload.size.toLong(), ByteArrayInputStream(wrongBytes))
        }
        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected hash mismatch")
            } catch (error: ArtifactIntegrityException) {
                assertTrue(error.message!!.contains("SHA-256"))
            }
            assertFalse(root.walkTopDown().any { it.name.endsWith(".part") })
            assertFalse(root.walkTopDown().any { it.name == "model.gguf" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `explicit local import retains manifest license and verifies bytes`() {
        val root = Files.createTempDirectory("fluid-artifact-local").toFile()
        val fixture = manifest(provider = ModelSourceProvider.LOCAL_IMPORT)
        try {
            val verified = ModelArtifactIntake().importLocalArtifact(
                manifest = fixture,
                artifact = fixture.artifacts.single(),
                input = ByteArrayInputStream(payload),
                storageRoot = root,
            )

            assertEquals(payload.toList(), verified.file.readBytes().toList())
            assertEquals(fixture.license, verified.manifest.license)
            assertEquals(fixture.source, verified.manifest.source)
            assertEquals(sha256(payload), verified.verifiedSha256)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `cancelled local import remains unready and a later import restarts cleanly`() {
        val root = Files.createTempDirectory("fluid-artifact-local-cancel").toFile()
        val fixture = manifest(provider = ModelSourceProvider.LOCAL_IMPORT)
        var cancelled = false
        val stream = object : ByteArrayInputStream(payload) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, minOf(length, 12 * 1024))
                if (count > 0) cancelled = true
                return count
            }
        }
        try {
            val partial = try {
                ModelArtifactIntake().importLocalArtifact(
                    fixture,
                    fixture.artifacts.single(),
                    stream,
                    root,
                    cancellation = IntakeCancellation { cancelled },
                )
                throw AssertionError("Expected local import cancellation")
            } catch (error: ArtifactIntakeCancelledException) {
                error.partialFile
            }
            assertTrue(partial.isFile)
            assertTrue(partial.length() in 1 until payload.size.toLong())
            assertFalse(File(partial.parentFile, "model.gguf").exists())

            val verified = ModelArtifactIntake().importLocalArtifact(
                fixture,
                fixture.artifacts.single(),
                ByteArrayInputStream(payload),
                root,
            )
            assertEquals(sha256(payload), verified.verifiedSha256)
            assertFalse(partial.exists())
            assertEquals(payload.size.toLong(), verified.file.length())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `local import with a digest mismatch never publishes the artifact`() {
        val root = Files.createTempDirectory("fluid-artifact-local-hash").toFile()
        val fixture = manifest(provider = ModelSourceProvider.LOCAL_IMPORT)
        val wrongBytes = payload.copyOf().also {
            it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x55).toByte()
        }
        try {
            try {
                ModelArtifactIntake().importLocalArtifact(
                    manifest = fixture,
                    artifact = fixture.artifacts.single(),
                    input = ByteArrayInputStream(wrongBytes),
                    storageRoot = root,
                )
                throw AssertionError("Expected local artifact digest rejection")
            } catch (error: ArtifactIntegrityException) {
                assertTrue(error.message!!.contains("SHA-256"))
            }
            assertFalse(root.walkTopDown().any { it.name.endsWith(".part") })
            assertFalse(root.walkTopDown().any { it.name == "model.gguf" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `local import requires explicit local import provenance`() {
        val root = Files.createTempDirectory("fluid-artifact-local-source").toFile()
        val fixture = manifest(provider = ModelSourceProvider.HUGGING_FACE)
        try {
            try {
                ModelArtifactIntake().importLocalArtifact(
                    manifest = fixture,
                    artifact = fixture.artifacts.single(),
                    input = ByteArrayInputStream(payload),
                    storageRoot = root,
                )
                throw AssertionError("Expected source provenance rejection")
            } catch (_: UnsupportedArtifactSourceException) {
                // The caller must label an explicitly selected local source as LOCAL_IMPORT.
            }
            assertTrue(root.listFiles().isNullOrEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `invalid digest is rejected before transport is opened`() {
        val root = Files.createTempDirectory("fluid-artifact-invalid").toFile()
        val fixture = manifest(digest = "invalid")
        var opened = false
        val transport = FakeTransport {
            opened = true
            FakeResponse(200, null, payload.size.toLong(), ByteArrayInputStream(payload))
        }
        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected manifest validation failure")
            } catch (_: InvalidModelManifestException) {
                // Invalid metadata never reaches the transport.
            }
            assertFalse(opened)
            assertTrue(root.listFiles().isNullOrEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `upstream provenance mismatch blocks the network artifact request`() {
        val root = Files.createTempDirectory("fluid-artifact-provenance-gate").toFile()
        val fixture = manifest()
        var transportOpened = false
        val transport = FakeTransport {
            transportOpened = true
            FakeResponse(200, null, payload.size.toLong(), ByteArrayInputStream(payload))
        }
        val verifier = ModelProvenanceVerifier {
            throw ModelProvenanceException("Upstream license did not match the manifest.")
        }
        try {
            try {
                ModelArtifactIntake(transport, verifier).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected provenance rejection")
            } catch (_: ModelProvenanceException) {
                // Provenance must be checked before opening the artifact transport.
            }
            assertFalse(transportOpened)
            assertTrue(root.listFiles().isNullOrEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `range server that ignores resume restarts the staged file from zero`() {
        val root = Files.createTempDirectory("fluid-artifact-range-restart").toFile()
        val fixture = manifest()
        val resumeAt = 48 * 1024
        val transport = FakeTransport { offset ->
            if (offset == 0L) {
                FakeResponse(
                    statusCode = 206,
                    rangeStart = 0,
                    totalBytes = payload.size.toLong(),
                    body = ByteArrayInputStream(payload.copyOfRange(0, resumeAt)),
                )
            } else {
                // A few CDNs ignore Range and respond with the complete entity.
                FakeResponse(
                    statusCode = 200,
                    rangeStart = null,
                    totalBytes = payload.size.toLong(),
                    body = ByteArrayInputStream(payload),
                )
            }
        }
        val intake = ModelArtifactIntake(transport, validProvenanceVerifier())
        try {
            try {
                intake.downloadFromHuggingFace(fixture, fixture.artifacts.single(), root)
                throw AssertionError("Expected the first transfer to be incomplete")
            } catch (_: ArtifactDownloadIncompleteException) {
                // The .part is retained, but the final artifact is still absent.
            }

            val verified = intake.downloadFromHuggingFace(fixture, fixture.artifacts.single(), root)

            assertEquals(listOf(0L, resumeAt.toLong()), transport.requestedOffsets)
            assertEquals(payload.toList(), verified.file.readBytes().toList())
            assertEquals(sha256(payload), verified.verifiedSha256)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `unsafe artifact path is rejected before creating model files`() {
        val root = Files.createTempDirectory("fluid-artifact-traversal").toFile()
        val fixture = manifest(fileName = "../outside.gguf")
        val transport = FakeTransport {
            throw AssertionError("Transport must not be opened for invalid artifact paths")
        }
        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected unsafe path rejection")
            } catch (_: InvalidModelManifestException) {
                // Manifest validator rejects traversal components.
            }
            assertTrue(root.listFiles().isNullOrEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `symlinked artifact directory inside storage root is rejected before writing`() {
        val root = Files.createTempDirectory("fluid-artifact-symlink").toFile()
        val fixture = manifest()
        val modelKey = sha256(
            listOf(
                fixture.source.provider.name,
                fixture.source.repository,
                fixture.id,
                fixture.source.revision,
            ).joinToString("\n").toByteArray(Charsets.UTF_8),
        )
        val modelDirectory = File(root, modelKey)
        val redirectedDirectory = File(modelDirectory, "redirected")
        assertTrue(redirectedDirectory.mkdirs())
        val symlinkedDirectory = File(modelDirectory, "weights")
        Files.createSymbolicLink(symlinkedDirectory.toPath(), redirectedDirectory.toPath())

        val transport = FakeTransport {
            throw AssertionError("Symlinked destinations must be rejected before HTTP")
        }
        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected symlink destination rejection")
            } catch (_: UnsafeArtifactDestinationException) {
                // The lexical weights/ component is a symlink, even though its target is in-root.
            }
            assertTrue(redirectedDirectory.listFiles().isNullOrEmpty())
            assertTrue(transport.requestedOffsets.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `non Hugging Face manifests cannot use the remote downloader`() {
        val root = Files.createTempDirectory("fluid-artifact-source").toFile()
        val fixture = manifest(provider = ModelSourceProvider.LOCAL_IMPORT)
        var opened = false
        val transport = FakeTransport {
            opened = true
            FakeResponse(200, null, payload.size.toLong(), ByteArrayInputStream(payload))
        }
        try {
            try {
                ModelArtifactIntake(transport, validProvenanceVerifier()).downloadFromHuggingFace(
                    fixture,
                    fixture.artifacts.single(),
                    root,
                )
                throw AssertionError("Expected unsupported source")
            } catch (_: UnsupportedArtifactSourceException) {
                // Local sources require an explicit user-selected stream.
            }
            assertFalse(opened)
        } finally {
            root.deleteRecursively()
        }
    }
}

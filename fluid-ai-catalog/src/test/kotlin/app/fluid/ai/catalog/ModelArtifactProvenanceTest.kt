package app.fluid.ai.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelArtifactProvenanceTest {
    private val revision = "0123456789abcdef0123456789abcdef01234567"

    private fun manifest(
        license: String = "Apache-2.0",
        tasks: Set<ModelTask> = setOf(ModelTask.TEXT_GENERATION),
        artifactName: String = "model.gguf",
        artifactSize: Long = 1_024,
    ) = ModelManifest(
        id = "publisher/model",
        source = ModelSource(
            provider = ModelSourceProvider.HUGGING_FACE,
            repository = "publisher/model",
            revision = revision,
            modelCardUrl = "https://huggingface.co/publisher/model",
        ),
        license = ModelLicense(spdxId = license),
        modalities = setOf(ModelModality.TEXT),
        tasks = tasks,
        artifacts = listOf(
            ModelArtifact(
                fileName = artifactName,
                kind = ArtifactKind.WEIGHTS,
                format = ArtifactFormat.GGUF,
                sha256 = "a".repeat(64),
                sizeBytes = artifactSize,
            ),
        ),
        backends = setOf(InferenceBackend.LLAMA_CPP),
        context = ModelContextLimits(1_024, 768, 256),
        memory = ModelMemoryEstimate(
            weightsBytes = artifactSize,
            kvCacheBytesPerToken = 0,
            runtimeOverheadBytes = 1_024,
            requiredHeadroomBytes = 1_024,
            estimatedPeakBytes = artifactSize + 2_048,
        ),
    )

    private fun metadata(
        repository: String = "publisher/model",
        revision: String = this.revision,
        license: String? = "Apache-2.0",
        tasks: Set<ModelTask> = setOf(ModelTask.TEXT_GENERATION),
        fileName: String = "model.gguf",
        fileSize: Long = 1_024,
    ) = HuggingFaceModelMetadata(
        repository = repository,
        resolvedRevision = revision,
        licenseId = license,
        declaredTasks = tasks,
        artifacts = listOf(VerifiedRemoteArtifactMetadata(fileName, fileSize)),
    )

    @Test
    fun `verifier accepts matching immutable source license tasks and artifact metadata`() {
        val fixture = manifest()
        val verifier = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { repository, requestedRevision ->
                assertEquals(fixture.source.repository, repository)
                assertEquals(fixture.source.revision, requestedRevision)
                metadata()
            },
        )

        val evidence = verifier.verify(fixture)

        assertEquals(fixture.source.repository, evidence.repository)
        assertEquals(fixture.source.revision, evidence.revision)
        assertEquals(fixture.license.spdxId, evidence.licenseId)
        assertEquals(fixture.tasks, evidence.supportedTasks)
        assertEquals(1, evidence.artifactCount)
    }

    @Test
    fun `mismatched repository or resolved revision fails closed`() {
        val fixture = manifest()
        val wrongRepository = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(repository = "attacker/other-model") },
        )
        val wrongRevision = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(revision = "f".repeat(40)) },
        )

        assertProvenanceFailure { wrongRepository.verify(fixture) }
        assertProvenanceFailure { wrongRevision.verify(fixture) }
    }

    @Test
    fun `missing or mismatched upstream license fails closed`() {
        val fixture = manifest()
        val missing = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(license = null) },
        )
        val mismatch = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(license = "MIT") },
        )

        assertProvenanceFailure { missing.verify(fixture) }
        assertProvenanceFailure { mismatch.verify(fixture) }
    }

    @Test
    fun `unsupported upstream task metadata fails closed`() {
        val fixture = manifest(tasks = setOf(ModelTask.TEXT_GENERATION, ModelTask.EMBEDDINGS))
        val verifier = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(tasks = setOf(ModelTask.TEXT_GENERATION)) },
        )

        assertProvenanceFailure { verifier.verify(fixture) }
    }

    @Test
    fun `missing upstream artifact or different artifact size fails closed`() {
        val fixture = manifest()
        val missing = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(fileName = "other.gguf") },
        )
        val wrongSize = HuggingFaceModelProvenanceVerifier(
            HuggingFaceModelMetadataSource { _, _ -> metadata(fileSize = 2_048) },
        )

        assertProvenanceFailure { missing.verify(fixture) }
        assertProvenanceFailure { wrongSize.verify(fixture) }
    }

    @Test
    fun `provider metadata parser reads revision license tasks and artifact sizes`() {
        val raw = """
            {
              "id": "publisher/model",
              "sha": "$revision",
              "pipeline_tag": "text-generation",
              "tags": ["text-generation", "feature-extraction"],
              "cardData": {
                "license": "Apache-2.0",
                "tags": ["automatic-speech-recognition"]
              },
              "siblings": [
                {"rfilename": "model.gguf", "size": 1024},
                {"rfilename": "tokenizer.json", "size": 256}
              ]
            }
        """.trimIndent()

        val parsed = HttpsHuggingFaceModelMetadataSource().parseMetadata(raw)

        assertEquals("publisher/model", parsed.repository)
        assertEquals(revision, parsed.resolvedRevision)
        assertEquals("Apache-2.0", parsed.licenseId)
        assertTrue(parsed.declaredTasks.contains(ModelTask.TEXT_GENERATION))
        assertTrue(parsed.declaredTasks.contains(ModelTask.EMBEDDINGS))
        assertTrue(parsed.declaredTasks.contains(ModelTask.AUTOMATIC_SPEECH_RECOGNITION))
        assertEquals(
            listOf(
                VerifiedRemoteArtifactMetadata("model.gguf", 1_024),
                VerifiedRemoteArtifactMetadata("tokenizer.json", 256),
            ),
            parsed.artifacts,
        )
    }

    @Test
    fun `provider metadata parser rejects missing revision or artifact listing`() {
        val missingSha = """{"id":"publisher/model","pipeline_tag":"text-generation"}"""
        val missingFiles = """{"id":"publisher/model","sha":"$revision","pipeline_tag":"text-generation"}"""

        assertProvenanceFailure { HttpsHuggingFaceModelMetadataSource().parseMetadata(missingSha) }
        assertProvenanceFailure { HttpsHuggingFaceModelMetadataSource().parseMetadata(missingFiles) }
    }

    private fun assertProvenanceFailure(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected model provenance rejection")
        } catch (_: ModelProvenanceException) {
            // Expected fail-closed result.
        }
    }
}

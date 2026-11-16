package app.fluid.ai.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelManifestCodecTest {
    private val validManifest = ModelManifest(
        id = "Qwen/Qwen3-0.6B",
        source = ModelSource(
            provider = ModelSourceProvider.HUGGING_FACE,
            repository = "Qwen/Qwen3-0.6B",
            revision = "0123456789abcdef0123456789abcdef01234567",
            modelCardUrl = "https://huggingface.co/Qwen/Qwen3-0.6B",
        ),
        license = ModelLicense(
            spdxId = "Apache-2.0",
            url = "https://www.apache.org/licenses/LICENSE-2.0",
        ),
        modalities = setOf(ModelModality.TEXT),
        tasks = setOf(ModelTask.TEXT_GENERATION),
        artifacts = listOf(
            ModelArtifact(
                fileName = "model-Q4_K_M.gguf",
                kind = ArtifactKind.WEIGHTS,
                format = ArtifactFormat.GGUF,
                sha256 = "a".repeat(64),
                sizeBytes = 500_000_000,
                quantization = "Q4_K_M",
            ),
            ModelArtifact(
                fileName = "tokenizer.json",
                kind = ArtifactKind.TOKENIZER,
                format = ArtifactFormat.OTHER,
                sha256 = "b".repeat(64),
                sizeBytes = 2_000_000,
            ),
        ),
        backends = setOf(InferenceBackend.LLAMA_CPP),
        context = ModelContextLimits(
            maxContextTokens = 8_192,
            maxInputTokens = 7_168,
            maxOutputTokens = 1_024,
        ),
        memory = ModelMemoryEstimate(
            weightsBytes = 500_000_000,
            kvCacheBytesPerToken = 8_192,
            runtimeOverheadBytes = 120_000_000,
            requiredHeadroomBytes = 128_000_000,
            estimatedPeakBytes = 900_000_000,
        ),
        requiredDeviceFeatures = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
    )

    @Test
    fun currentManifestRoundTripsWithProvenanceAndRuntimeMetadata() {
        val encoded = ModelManifestCodec.encode(validManifest)
        val decoded = ModelManifestCodec.decode(encoded)

        assertEquals(validManifest, decoded)
    }

    @Test
    fun v1CatalogMigratesToV2WithoutDroppingVerifiedFields() {
        val legacy = ModelManifestCodec.ModelManifestV1(
            id = validManifest.id,
            revision = validManifest.source.revision,
            sourceRepository = validManifest.source.repository,
            licenseSpdxId = validManifest.license.spdxId,
            modalities = validManifest.modalities,
            tasks = validManifest.tasks,
            artifactFileName = "model-Q4_K_M.gguf",
            artifactFormat = ArtifactFormat.GGUF,
            artifactSha256 = "c".repeat(64),
            artifactSizeBytes = 500_000_000,
            quantization = "Q4_K_M",
            backend = InferenceBackend.LLAMA_CPP,
            maxContextTokens = 8_192,
            maxInputTokens = 7_168,
            maxOutputTokens = 1_024,
            weightsBytes = 500_000_000,
            kvCacheBytesPerToken = 8_192,
            runtimeOverheadBytes = 120_000_000,
            requiredHeadroomBytes = 128_000_000,
            estimatedPeakBytes = 900_000_000,
            requiredDeviceFeatures = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
        )

        val migrated = ModelManifestCodec.migrateV1ToV2(legacy)

        assertEquals(CURRENT_MODEL_MANIFEST_SCHEMA, migrated.schemaVersion)
        assertEquals(legacy.id, migrated.id)
        assertEquals(legacy.revision, migrated.source.revision)
        assertEquals(legacy.sourceRepository, migrated.source.repository)
        assertEquals(ModelSourceProvider.LEGACY_CATALOG, migrated.source.provider)
        assertEquals(legacy.licenseSpdxId, migrated.license.spdxId)
        assertEquals(legacy.modalities, migrated.modalities)
        assertEquals(legacy.tasks, migrated.tasks)
        assertEquals(legacy.artifactSha256, migrated.artifacts.single().sha256)
        assertEquals(legacy.artifactSizeBytes, migrated.artifacts.single().sizeBytes)
        assertEquals(legacy.quantization, migrated.artifacts.single().quantization)
        assertEquals(legacy.backend, migrated.backends.single())
        assertEquals(legacy.maxContextTokens, migrated.context.maxContextTokens)
        assertEquals(legacy.estimatedPeakBytes, migrated.memory.estimatedPeakBytes)
    }

    @Test
    fun legacyJsonIsMigratedWhenReadFromCatalog() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "id": "publisher/model-small",
              "revision": "abcdef0123456789abcdef0123456789abcdef01",
              "sourceRepository": "publisher/model-small",
              "licenseSpdxId": "Apache-2.0",
              "modalities": ["TEXT"],
              "tasks": ["TEXT_GENERATION"],
              "artifactFileName": "model.gguf",
              "artifactFormat": "GGUF",
              "artifactSha256": "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
              "artifactSizeBytes": 1000000,
              "quantization": "Q4_K_M",
              "backend": "LLAMA_CPP",
              "maxContextTokens": 1024,
              "maxInputTokens": 768,
              "maxOutputTokens": 256,
              "weightsBytes": 1000000,
              "kvCacheBytesPerToken": 32,
              "runtimeOverheadBytes": 100000,
              "requiredHeadroomBytes": 100000,
              "estimatedPeakBytes": 1300000
            }
        """.trimIndent()

        val migrated = ModelManifestCodec.decode(legacyJson)

        assertEquals(CURRENT_MODEL_MANIFEST_SCHEMA, migrated.schemaVersion)
        assertEquals("publisher/model-small", migrated.id)
        assertEquals(ModelSourceProvider.LEGACY_CATALOG, migrated.source.provider)
        assertEquals("d".repeat(64), migrated.artifacts.single().sha256)
    }

    @Test
    fun invalidArtifactDigestAndMissingLicenseAreRejected() {
        val invalid = validManifest.copy(
            license = ModelLicense(spdxId = ""),
            artifacts = validManifest.artifacts.mapIndexed { index, artifact ->
                if (index == 0) artifact.copy(sha256 = "not-a-digest") else artifact
            },
        )

        val violations = ModelManifestValidator.validate(invalid)

        assertTrue(violations.any { it.contains("license.spdxId") })
        assertTrue(violations.any { it.contains("artifacts[0].sha256") })
    }

    @Test
    fun mutableRevisionAndUnsafeArtifactPathAreRejected() {
        val invalid = validManifest.copy(
            source = validManifest.source.copy(revision = "main"),
            artifacts = listOf(validManifest.artifacts.first().copy(fileName = "../model.gguf")),
        )

        val violations = ModelManifestValidator.validate(invalid)

        assertTrue(violations.any { it.contains("source.revision") })
        assertTrue(violations.any { it.contains("fileName") })
    }

    @Test
    fun undersizedMemoryEstimateAndInvalidContextLimitsAreRejected() {
        val invalid = validManifest.copy(
            context = validManifest.context.copy(maxInputTokens = 8_000),
            memory = validManifest.memory.copy(estimatedPeakBytes = 600_000_000),
        )

        val violations = ModelManifestValidator.validate(invalid)

        assertTrue(violations.any { it.contains("input and output token limits") })
        assertTrue(violations.any { it.contains("estimatedPeakBytes") })
    }

    @Test
    fun unsupportedSchemaAndUnknownFieldsFailClosed() {
        val unsupported = """{"schemaVersion": 99}"""
        try {
            ModelManifestCodec.decode(unsupported)
            throw AssertionError("Expected unsupported schema to fail")
        } catch (error: UnsupportedManifestSchemaException) {
            assertEquals(99, error.schemaVersion)
        }

        val encoded = ModelManifestCodec.encode(validManifest)
        val withUnknownField = encoded.dropLast(1) + ""","unexpectedCompatibilityFlag":true}"""
        try {
            ModelManifestCodec.decode(withUnknownField)
            throw AssertionError("Expected unknown field to fail")
        } catch (error: UnsupportedManifestFieldException) {
            assertEquals("$", error.fieldPath)
            assertEquals("unexpectedCompatibilityFlag", error.fieldName)
        }
    }

    @Test
    fun unknownBackendAndArtifactKindAreReportedAsUnsupportedValues() {
        val encoded = ModelManifestCodec.encode(validManifest)
        val unknownBackend = encoded.replace("\"LLAMA_CPP\"", "\"FUTURE_ACCELERATOR\"")
        try {
            ModelManifestCodec.decode(unknownBackend)
            throw AssertionError("Expected unsupported backend to fail")
        } catch (error: UnsupportedManifestValueException) {
            assertEquals("$.backends[0]", error.fieldPath)
            assertEquals("FUTURE_ACCELERATOR", error.value)
        }

        val unknownArtifactKind = encoded.replace("\"WEIGHTS\"", "\"FUTURE_BUNDLE\"")
        try {
            ModelManifestCodec.decode(unknownArtifactKind)
            throw AssertionError("Expected unsupported artifact kind to fail")
        } catch (error: UnsupportedManifestValueException) {
            assertEquals("$.artifacts[0].kind", error.fieldPath)
            assertEquals("FUTURE_BUNDLE", error.value)
        }
    }
}

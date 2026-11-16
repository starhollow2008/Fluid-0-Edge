package app.fluid.sample.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.fluid.ai.catalog.ArtifactIntakeException
import app.fluid.ai.catalog.ArtifactIntegrityException
import app.fluid.ai.catalog.ArtifactKind
import app.fluid.ai.catalog.ArtifactFormat
import app.fluid.ai.catalog.DeviceFeature
import app.fluid.ai.catalog.InferenceBackend
import app.fluid.ai.catalog.IntakeCancellation
import app.fluid.ai.catalog.ModelArtifact
import app.fluid.ai.catalog.ModelArtifactIntake
import app.fluid.ai.catalog.ModelContextLimits
import app.fluid.ai.catalog.ModelLicense
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelMemoryEstimate
import app.fluid.ai.catalog.ModelModality
import app.fluid.ai.catalog.ModelSource
import app.fluid.ai.catalog.ModelSourceProvider
import app.fluid.ai.catalog.ModelTask
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelArtifactIntakeInstrumentedTest {
    private val payload = ByteArray(128 * 1024) { index -> ((index * 17) % 251).toByte() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun manifest(bytes: ByteArray = payload, digest: String = sha256(bytes)): ModelManifest =
        ModelManifest(
            id = "fluid/instrumented-model",
            source = ModelSource(
                provider = ModelSourceProvider.LOCAL_IMPORT,
                repository = "local/fluid-instrumented-model",
                revision = "0123456789abcdef0123456789abcdef01234567",
            ),
            license = ModelLicense(spdxId = "Apache-2.0"),
            modalities = setOf(ModelModality.TEXT),
            tasks = setOf(ModelTask.TEXT_GENERATION),
            artifacts = listOf(
                ModelArtifact(
                    fileName = "weights/model.gguf",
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

    @Test
    fun localImportStreamsToAppPrivateStorageAndPublishesOnlyVerifiedArtifact() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storageRoot = File(context.filesDir, "model-intake-instrumented").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val fixture = manifest()
            val verified = ModelArtifactIntake().importLocalArtifact(
                manifest = fixture,
                artifact = fixture.artifacts.single(),
                input = ByteArrayInputStream(payload),
                storageRoot = storageRoot,
            )

            assertTrue(verified.file.isFile)
            assertTrue(
                verified.file.canonicalPath.startsWith(
                    storageRoot.canonicalPath + File.separator,
                ),
            )
            assertEquals(payload.size.toLong(), verified.file.length())
            assertEquals(sha256(payload), verified.verifiedSha256)
            assertEquals(fixture.license, verified.manifest.license)
            assertEquals(fixture.source, verified.manifest.source)
            assertFalse(storageRoot.walkTopDown().any { it.name.endsWith(".part") })
        } finally {
            storageRoot.deleteRecursively()
        }
    }

    @Test
    fun localImportRejectsDigestMismatchWithoutLeavingReadyFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storageRoot = File(context.filesDir, "model-intake-integrity-instrumented").apply {
            deleteRecursively()
            mkdirs()
        }
        val tampered = payload.copyOf().also {
            it[0] = (it[0].toInt() xor 0x7f).toByte()
        }
        try {
            val fixture = manifest()
            try {
                ModelArtifactIntake().importLocalArtifact(
                    manifest = fixture,
                    artifact = fixture.artifacts.single(),
                    input = ByteArrayInputStream(tampered),
                    storageRoot = storageRoot,
                )
                throw AssertionError("Expected artifact digest mismatch")
            } catch (_: ArtifactIntegrityException) {
                // A failed local import must not be made available as a model artifact.
            }

            assertFalse(storageRoot.walkTopDown().any { it.name.endsWith(".part") })
            assertFalse(storageRoot.walkTopDown().any { it.name == "model.gguf" })
        } finally {
            storageRoot.deleteRecursively()
        }
    }
}

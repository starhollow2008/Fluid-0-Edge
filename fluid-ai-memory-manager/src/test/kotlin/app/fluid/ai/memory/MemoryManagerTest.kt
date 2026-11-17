package app.fluid.ai.memory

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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelMemoryEstimatorTest {
    @Test
    fun estimateIncludesEveryWorkingSetCategoryAndUsesCheckedSums() {
        val snapshot = deviceSnapshot()
        val result = ModelMemoryEstimator().estimate(
            textManifest(),
            MemoryEstimateRequest(
                contextTokens = 1024,
                runtime = RuntimeMemoryRequirements(
                    activationBytes = 4096L,
                    backendBufferBytes = 2048L,
                ),
            ),
            snapshot,
        )

        assertTrue(result is MemoryEstimateResult.Complete)
        val estimate = (result as MemoryEstimateResult.Complete).estimate
        assertEquals(1024L, estimate.breakdown.weightsBytes)
        assertEquals(16_384L, estimate.breakdown.kvCacheBytes)
        assertEquals(4096L, estimate.breakdown.activationBytes)
        assertEquals(3072L, estimate.breakdown.backendBufferBytes)
        assertEquals(0L, estimate.breakdown.multimodalInputBytes)
        assertEquals(snapshot.appWorkingSetBytes, estimate.breakdown.appWorkingSetBytes)
        assertEquals(12_288L, estimate.breakdown.safetyHeadroomBytes)
        assertEquals(36_864L, estimate.requiredInferenceBytes)
        assertEquals(46_864L, estimate.breakdown.totalDeviceWorkingSetBytes)
    }

    @Test
    fun deviceBudgetUsesSystemAvailabilityDeviceCapAppWorkingSetAndUserLimit() {
        val snapshot = DeviceMemorySnapshot(
            totalDeviceRamBytes = 1_000_000L,
            availableSystemBytes = 600_000L,
            appWorkingSetBytes = 100_000L,
            systemReserveBytes = 50_000L,
            maxInferencePermille = 500,
            userBudgetBytes = 250_000L,
        )

        assertEquals(250_000L, snapshot.inferenceBudgetBytes())
    }

    @Test
    fun missingRuntimeAndMultimodalEstimatesFailClosed() {
        val result = ModelMemoryEstimator().estimate(
            imageManifest(),
            MemoryEstimateRequest(
                contextTokens = 1024,
                runtime = RuntimeMemoryRequirements(
                    activationBytes = null,
                    backendBufferBytes = null,
                    multimodalInputBytes = null,
                ),
            ),
            deviceSnapshot(),
        )

        assertTrue(result is MemoryEstimateResult.Incomplete)
        assertEquals(
            setOf(
                MemoryComponent.ACTIVATIONS,
                MemoryComponent.BACKEND_BUFFERS,
                MemoryComponent.MULTIMODAL_INPUTS,
            ),
            (result as MemoryEstimateResult.Incomplete).missingComponents,
        )
    }

    @Test
    fun catalogPeakRemainsAFloorAtDeclaredMaximumContext() {
        val manifest = textManifest().copy(
            context = ModelContextLimits(1024, 768, 256),
            memory = textManifest().memory.copy(
                estimatedPeakBytes = 80_000L,
                kvCacheBytesPerToken = 16L,
            ),
        )
        val result = ModelMemoryEstimator().estimate(
            manifest,
            MemoryEstimateRequest(
                contextTokens = 1024,
                runtime = RuntimeMemoryRequirements(activationBytes = 1L, backendBufferBytes = 0L),
            ),
            deviceSnapshot(),
        ) as MemoryEstimateResult.Complete

        assertTrue(result.estimate.requiredInferenceBytes >= 80_000L)
    }

    @Test
    fun arithmeticOverflowIsReportedInsteadOfWrappingToSmallAllocation() {
        val manifest = textManifest().copy(
            memory = textManifest().memory.copy(
                kvCacheBytesPerToken = Long.MAX_VALUE,
                estimatedPeakBytes = Long.MAX_VALUE,
            ),
        )
        val error = try {
            ModelMemoryEstimator().estimate(
                manifest,
                MemoryEstimateRequest(
                    contextTokens = 4096,
                    runtime = RuntimeMemoryRequirements(activationBytes = 1L, backendBufferBytes = 1L),
                ),
                deviceSnapshot(),
            )
            null
        } catch (failure: MemoryEstimateOverflowException) {
            failure
        }
        assertTrue(error is MemoryEstimateOverflowException)
    }
}

class MemoryReservationManagerTest {
    @Test
    fun budgetExhaustionRejectsBeforeReturningAReservation() {
        val manager = MemoryReservationManager { smallBudgetSnapshot() }
        val estimate = estimate(requiredBytes = 36_864L, availableBudget = 25_000L)

        val result = manager.reserve(MemoryEstimateResult.Complete(estimate))

        assertTrue(result is MemoryAdmissionDecision.Rejected)
        assertEquals(
            MemoryAdmissionRejection.INSUFFICIENT_BUDGET,
            (result as MemoryAdmissionDecision.Rejected).reason,
        )
        assertEquals(0L, manager.snapshot().reservedBytes)
    }

    @Test
    fun incompleteEstimateCannotAcquireAReservation() {
        val manager = MemoryReservationManager { smallBudgetSnapshot() }
        val result = manager.reserve(
            MemoryEstimateResult.Incomplete(
                modelId = "publisher/model",
                missingComponents = setOf(MemoryComponent.ACTIVATIONS),
            ),
        )

        assertTrue(result is MemoryAdmissionDecision.Rejected)
        assertEquals(
            MemoryAdmissionRejection.INCOMPLETE_ESTIMATE,
            (result as MemoryAdmissionDecision.Rejected).reason,
        )
        assertEquals(0L, manager.snapshot().reservedBytes)
    }

    @Test
    fun closingReservationIsIdempotentAndRestoresBudget() {
        val manager = MemoryReservationManager { smallBudgetSnapshot() }
        val result = manager.reserve(
            MemoryEstimateResult.Complete(estimate(requiredBytes = 20_000L, availableBudget = 50_000L)),
        ) as MemoryAdmissionDecision.Reserved

        assertEquals(20_000L, manager.snapshot().reservedBytes)
        result.reservation.close()
        result.reservation.close()

        assertTrue(result.reservation.isClosed)
        assertEquals(0L, manager.snapshot().reservedBytes)
        assertTrue(manager.snapshot().reservations.isEmpty())
    }

    @Test
    fun concurrentReservationsCannotOverCommitTheSameBudget() {
        val manager = MemoryReservationManager {
            DeviceMemorySnapshot(
                totalDeviceRamBytes = 100_000L,
                availableSystemBytes = 100_000L,
                appWorkingSetBytes = 0L,
                systemReserveBytes = 0L,
                maxInferencePermille = 900,
            )
        }
        val estimate = MemoryEstimateResult.Complete(
            estimate(requiredBytes = 60_000L, availableBudget = 90_000L),
        )
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            val futures = (1..2).map {
                executor.submit<MemoryAdmissionDecision> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    manager.reserve(estimate)
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()

            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it is MemoryAdmissionDecision.Reserved })
            assertEquals(1, results.count { it is MemoryAdmissionDecision.Rejected })
            assertEquals(60_000L, manager.snapshot().reservedBytes)
            results.filterIsInstance<MemoryAdmissionDecision.Reserved>()
                .single().reservation.close()
            assertEquals(0L, manager.snapshot().reservedBytes)
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }
}

class ActualMemoryTelemetryTest {
    @Test
    fun recordsPeakMemoryOverrunWithoutAnyContentFields() {
        val estimate = estimate(requiredBytes = 12_000L, availableBudget = 50_000L)
        val telemetry = ActualMemoryTelemetry.record(
            modelId = "publisher/model",
            estimate = estimate,
            actualPeakInferenceBytes = 15_000L,
            observedAtEpochMillis = 1234L,
        )

        assertEquals(3000L, telemetry.overEstimateBytes)
        assertTrue(telemetry.exceededEstimate)
    }

    @Test
    fun actualPeakBelowEstimateIsNotReportedAsAnOverrun() {
        val telemetry = ActualMemoryTelemetry.record(
            modelId = "publisher/model",
            estimate = estimate(requiredBytes = 12_000L, availableBudget = 50_000L),
            actualPeakInferenceBytes = 10_000L,
            observedAtEpochMillis = 1234L,
        )

        assertEquals(0L, telemetry.overEstimateBytes)
        assertFalse(telemetry.exceededEstimate)
    }
}

private fun deviceSnapshot() = DeviceMemorySnapshot(
    totalDeviceRamBytes = 1_000_000L,
    availableSystemBytes = 800_000L,
    appWorkingSetBytes = 10_000L,
    systemReserveBytes = 50_000L,
    maxInferencePermille = 500,
    additionalSafetyHeadroomBytes = 8192L,
)

private fun smallBudgetSnapshot() = DeviceMemorySnapshot(
    totalDeviceRamBytes = 100_000L,
    availableSystemBytes = 25_000L,
    appWorkingSetBytes = 0L,
    systemReserveBytes = 0L,
    maxInferencePermille = 900,
)

private fun estimate(requiredBytes: Long, availableBudget: Long) = MemoryEstimate(
    modelId = "publisher/model",
    contextTokens = 1024,
    breakdown = MemoryBreakdown(
        weightsBytes = requiredBytes,
        kvCacheBytes = 0L,
        activationBytes = 0L,
        backendBufferBytes = 0L,
        multimodalInputBytes = 0L,
        appWorkingSetBytes = 0L,
        safetyHeadroomBytes = 0L,
    ),
    availableBudgetBytes = availableBudget,
)

internal fun textManifest() = ModelManifest(
    schemaVersion = 2,
    id = "publisher/text-small",
    source = ModelSource(
        provider = ModelSourceProvider.HUGGING_FACE,
        repository = "publisher/text-small",
        revision = "a".repeat(40),
    ),
    license = ModelLicense(spdxId = "Apache-2.0"),
    modalities = setOf(ModelModality.TEXT),
    tasks = setOf(ModelTask.TEXT_GENERATION),
    artifacts = listOf(
        ModelArtifact(
            fileName = "model.gguf",
            kind = ArtifactKind.WEIGHTS,
            format = ArtifactFormat.GGUF,
            sha256 = "b".repeat(64),
            sizeBytes = 1024L,
        ),
    ),
    backends = setOf(InferenceBackend.LLAMA_CPP),
    context = ModelContextLimits(4096, 3072, 1024),
    memory = ModelMemoryEstimate(
        weightsBytes = 1024L,
        kvCacheBytesPerToken = 16L,
        runtimeOverheadBytes = 1024L,
        requiredHeadroomBytes = 4096L,
        estimatedPeakBytes = 71_680L,
    ),
    requiredDeviceFeatures = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
)

private fun imageManifest() = textManifest().copy(
    modalities = setOf(ModelModality.TEXT, ModelModality.IMAGE),
    tasks = setOf(ModelTask.VISION),
)

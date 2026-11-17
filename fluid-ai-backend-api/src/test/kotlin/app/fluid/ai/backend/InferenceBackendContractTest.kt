package app.fluid.ai.backend

import app.fluid.ai.catalog.ArtifactFormat
import app.fluid.ai.catalog.ArtifactKind
import app.fluid.ai.catalog.DeviceFeature
import app.fluid.ai.catalog.InferenceBackend as CatalogBackend
import app.fluid.ai.catalog.ModelArtifact
import app.fluid.ai.catalog.ModelContextLimits
import app.fluid.ai.catalog.ModelLicense
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelMemoryEstimate
import app.fluid.ai.catalog.ModelModality
import app.fluid.ai.catalog.ModelSource
import app.fluid.ai.catalog.ModelSourceProvider
import app.fluid.ai.catalog.ModelTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared contract suite for every [InferenceBackend] implementation.
 *
 * A concrete adapter should extend this suite and supply a supported manifest/backend factory;
 * the Android adapter can reuse the exact lifecycle, ordering, cancellation and error assertions.
 */
abstract class InferenceBackendContractTest {
    protected abstract fun createBackend(): InferenceBackend

    protected open fun supportedManifest(): ModelManifest = testManifest()

    @Test
    fun descriptorAndCapabilitiesAreStableAndBackendNeutral() = runBlocking {
        withBackend { backend ->
            assertTrue(backend.descriptor.id.isNotBlank())
            assertTrue(backend.descriptor.version.isNotBlank())
            assertTrue(backend.capabilities.supportsStreaming)
            assertTrue(backend.capabilities.supportsCancellation)
            assertTrue(ModelTask.TEXT_GENERATION in backend.capabilities.supportedTasks)
            assertTrue(CatalogBackend.LLAMA_CPP in backend.capabilities.supportedCatalogBackends)
            assertEquals(BackendPhase.IDLE, backend.state.value.phase)
        }
    }

    @Test
    fun inspectionReportsCompatibleModelAndTypedUnsupportedReasons() = runBlocking {
        withBackend { backend ->
            val supported = backend.inspectModel(supportedManifest())
            assertTrue(supported.isSupported)
            assertTrue(supported.issues.isEmpty())
            assertEquals(setOf(ModelTask.TEXT_GENERATION), supported.supportedTasks)

            val incompatible = supportedManifest().copy(
                modalities = setOf(ModelModality.IMAGE),
                tasks = setOf(ModelTask.VISION),
            )
            val inspection = backend.inspectModel(incompatible)
            assertFalse(inspection.isSupported)
            assertTrue(
                inspection.issues.any { it.code == CompatibilityCode.UNSUPPORTED_TASK },
            )
        }
    }

    @Test
    fun memoryEstimateUsesRequestedContextAndReportsAdmissionAgainstBudget() = runBlocking {
        withBackend { backend ->
            val admitted = backend.estimateMemory(
                supportedManifest(),
                MemoryEstimateRequest(contextTokens = 1024, availableBudgetBytes = 100_000L),
            )
            assertEquals(1024L, admitted.weightsBytes)
            assertEquals(16_384L, admitted.kvCacheBytes)
            assertTrue(admitted.fitsAvailableBudget == true)

            val rejected = backend.estimateMemory(
                supportedManifest(),
                MemoryEstimateRequest(contextTokens = 4096, availableBudgetBytes = 50_000L),
            )
            assertTrue(rejected.fitsAvailableBudget == false)

            val exception = try {
                backend.estimateMemory(
                    supportedManifest(),
                    MemoryEstimateRequest(contextTokens = 4097),
                )
                null
            } catch (error: BackendException) {
                error
            }
            assertTrue(exception is UnsupportedContextLengthException)
        }
    }

    @Test
    fun loadEmitsMonotonicProgressAndExplicitExecutionTarget() = runBlocking {
        withBackend { backend ->
            val events = backend.loadModel(
                supportedManifest(),
                ModelLoadOptions(contextTokens = 1024),
            ).toList()
            val progress = events.filterIsInstance<ModelLoadEvent.Progress>().map { it.value }
            val ready = events.filterIsInstance<ModelLoadEvent.Ready>().single().model

            assertTrue(progress.size >= 3)
            assertTrue(progress.zipWithNext().all { (left, right) -> right.fraction >= left.fraction })
            assertEquals(1f, progress.last().fraction, 0f)
            assertEquals(ExecutionTarget.CPU, ready.executionTarget)
            assertTrue(ready.id in backend.state.value.loadedModels)
        }
    }

    @Test
    fun unsupportedModelFailsBeforeLoadWithTypedError() = runBlocking {
        withBackend { backend ->
            val incompatible = supportedManifest().copy(
                artifacts = supportedManifest().artifacts.map {
                    it.copy(format = ArtifactFormat.SAFETENSORS)
                },
            )
            val exception = try {
                backend.loadModel(
                    incompatible,
                    ModelLoadOptions(contextTokens = 1024),
                ).toList()
                null
            } catch (error: BackendException) {
                error
            }

            assertTrue(exception is UnsupportedModelException)
            assertEquals(BackendPhase.IDLE, backend.state.value.phase)
            assertTrue(backend.state.value.loadedModels.isEmpty())
        }
    }

    @Test
    fun loadFailureIsTypedAndRollsBackPartiallyCreatedModelState() = runBlocking {
        val backend = FakeInferenceBackend(failLoad = true)
        try {
            val error = try {
                backend.loadModel(
                    supportedManifest(),
                    ModelLoadOptions(contextTokens = 1024),
                ).toList()
                null
            } catch (failure: BackendException) {
                failure
            }
            assertTrue(error is BackendLoadException)
            assertTrue(backend.state.value.loadedModels.isEmpty())
            assertEquals(BackendPhase.IDLE, backend.state.value.phase)
        } finally {
            backend.shutdown()
        }
    }

    @Test
    fun cancellingLoadBeforeReadyRollsBackPreparedModel() = runBlocking {
        val beforeReady = CompletableDeferred<Unit>()
        val releaseReady = CompletableDeferred<Unit>()
        val backend = FakeInferenceBackend(
            beforeReady = {
                beforeReady.complete(Unit)
                releaseReady.await()
            },
        )
        try {
            val collector = launch {
                backend.loadModel(
                    supportedManifest(),
                    ModelLoadOptions(contextTokens = 1024),
                ).toList()
            }
            withTimeout(5_000) { beforeReady.await() }
            collector.cancelAndJoin()
            releaseReady.complete(Unit)

            assertTrue(backend.state.value.loadedModels.isEmpty())
            assertEquals(BackendPhase.IDLE, backend.state.value.phase)
        } finally {
            releaseReady.complete(Unit)
            backend.shutdown()
        }
    }

    @Test
    fun loadRejectsAContextThatCannotFitTheAdvertisedMemoryBudget() = runBlocking {
        withBackend { backend ->
            val error = try {
                backend.loadModel(
                    supportedManifest(),
                    ModelLoadOptions(
                        contextTokens = 4096,
                        memoryBudgetBytes = 50_000L,
                    ),
                ).toList()
                null
            } catch (failure: BackendException) {
                failure
            }
            assertTrue(error is MemoryBudgetExceededException)
            assertTrue(backend.state.value.loadedModels.isEmpty())
            assertEquals(BackendPhase.IDLE, backend.state.value.phase)
        }
    }

    @Test
    fun streamRejectsUnsupportedTaskWithTypedError() = runBlocking {
        withBackend { backend ->
            val model = loadSupportedModel(backend)
            val unsupported = request(model).copy(task = ModelTask.VISION)
            val error = try {
                backend.stream(unsupported).toList()
                null
            } catch (failure: BackendException) {
                failure
            }
            assertTrue(error is UnsupportedTaskException)
            assertTrue(backend.state.value.activeRequestIds.isEmpty())
        }
    }

    @Test
    fun streamOrdersStartDeltasTelemetryAndOneTerminalCompletion() = runBlocking {
        withBackend { backend ->
            val model = loadSupportedModel(backend)
            val request = request(model)
            val events = backend.stream(request).toList()

            assertTrue(events.first() is InferenceEvent.Started)
            assertEquals(2, events.filterIsInstance<InferenceEvent.TextDelta>().size)
            assertEquals(
                listOf(0, 1),
                events.filterIsInstance<InferenceEvent.TextDelta>().map { it.sequence },
            )
            assertTrue(events.any { it is InferenceEvent.Progress })
            assertTrue(events.any { it is InferenceEvent.Telemetry })
            assertTrue(events.last() is InferenceEvent.Completed)
            assertEquals(1, events.count { it is InferenceEvent.Completed })
            assertTrue(backend.state.value.activeRequestIds.isEmpty())
        }
    }

    @Test
    fun explicitCancellationStopsStreamAndIsIdempotent() = runBlocking {
        withBackend { backend ->
            val model = loadSupportedModel(backend)
            val request = request(model, id = "cancel-me")
            val started = CompletableDeferred<Unit>()
            val collector = launch {
                backend.stream(request).collect { event ->
                    if (event is InferenceEvent.Started) started.complete(Unit)
                }
            }
            withTimeout(5_000) { started.await() }

            val cancellation = backend.cancel(request.id)
            collector.join()
            val duplicateCancellation = backend.cancel(request.id)

            assertTrue(cancellation.cancelled)
            assertFalse(duplicateCancellation.cancelled)
            assertTrue(backend.state.value.activeRequestIds.isEmpty())
        }
    }

    @Test
    fun cancellingFlowCollectionReleasesRequestSubscription() = runBlocking {
        withBackend { backend ->
            val model = loadSupportedModel(backend)
            val events = backend.stream(request(model)).take(1).toList()
            assertTrue(events.single() is InferenceEvent.Started)
            assertTrue(backend.state.value.activeRequestIds.isEmpty())
        }
    }

    @Test
    fun unloadRejectsActiveWorkUnlessCancellationIsExplicit() = runBlocking {
        withBackend { backend ->
            val model = loadSupportedModel(backend)
            val started = CompletableDeferred<Unit>()
            val collector = launch {
                backend.stream(request(model, id = "busy-request")).collect { event ->
                    if (event is InferenceEvent.Started) started.complete(Unit)
                }
            }
            withTimeout(5_000) { started.await() }

            val busy = try {
                backend.unloadModel(model)
                null
            } catch (error: BackendException) {
                error
            }
            assertTrue(busy is BackendBusyException)

            val result = backend.unloadModel(model, UnloadMode.CANCEL_ACTIVE_REQUESTS)
            collector.join()
            assertEquals(1, result.activeRequestsCancelled)
            assertTrue(result.resourcesReleased)
            assertTrue(backend.state.value.loadedModels.isEmpty())
            assertTrue(backend.state.value.activeRequestIds.isEmpty())
        }
    }

    @Test
    fun shutdownCancelsAnInFlightLoadAndReleasesItsPreparedModel() = runBlocking {
        val loadStarted = CompletableDeferred<Unit>()
        val backend = FakeInferenceBackend(
            beforeReady = {
                loadStarted.complete(Unit)
                awaitCancellation()
            },
        )
        val collector = launch {
            backend.loadModel(
                supportedManifest(),
                ModelLoadOptions(contextTokens = 1024),
            ).toList()
        }
        withTimeout(5_000) { loadStarted.await() }

        val result = backend.shutdown()
        collector.join()

        assertEquals(1, result.cancelledLoads)
        assertEquals(0, result.cancelledRequests)
        assertTrue(backend.state.value.loadedModels.isEmpty())
        assertEquals(BackendPhase.CLOSED, backend.state.value.phase)
    }

    @Test
    fun shutdownCancelsRequestsAndMakesFutureCallsFailClosed() = runBlocking {
        val backend = createBackend()
        val model = loadSupportedModel(backend)
        val started = CompletableDeferred<Unit>()
        val collector = launch {
            backend.stream(request(model, id = "shutdown-request")).collect { event ->
                if (event is InferenceEvent.Started) started.complete(Unit)
            }
        }
        withTimeout(5_000) { started.await() }

        val result = backend.shutdown()
        collector.join()
        assertEquals(1, result.unloadedModels)
        assertEquals(1, result.cancelledRequests)
        assertEquals(0, result.cancelledLoads)
        assertEquals(BackendPhase.CLOSED, backend.state.value.phase)

        val exception = try {
            backend.inspectModel(supportedManifest())
            null
        } catch (error: BackendException) {
            error
        }
        assertTrue(exception is BackendClosedException)
        backend.shutdown()
        Unit
    }

    private suspend fun loadSupportedModel(backend: InferenceBackend): LoadedModel =
        backend.loadModel(
            supportedManifest(),
            ModelLoadOptions(contextTokens = 1024),
        ).toList().filterIsInstance<ModelLoadEvent.Ready>().single().model

    private fun request(
        model: LoadedModel,
        id: String = "request-${model.id.value}",
    ) = InferenceRequest(
        id = InferenceRequestId(id),
        model = model,
        task = ModelTask.TEXT_GENERATION,
        input = InferenceInput.Text("Hello"),
        options = GenerationOptions(maxOutputTokens = 8),
    )

    private suspend fun <T> withBackend(block: suspend (InferenceBackend) -> T): T {
        val backend = createBackend()
        try {
            return block(backend)
        } finally {
            backend.shutdown()
        }
    }
}

class FakeInferenceBackendContractTest : InferenceBackendContractTest() {
    override fun createBackend(): InferenceBackend = FakeInferenceBackend()
}

private fun testManifest() = ModelManifest(
    schemaVersion = 2,
    id = "example/text-small",
    source = ModelSource(
        provider = ModelSourceProvider.HUGGING_FACE,
        repository = "example/text-small",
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
            quantization = "Q4_K_M",
        ),
    ),
    backends = setOf(CatalogBackend.LLAMA_CPP),
    context = ModelContextLimits(
        maxContextTokens = 4096,
        maxInputTokens = 3072,
        maxOutputTokens = 1024,
    ),
    memory = ModelMemoryEstimate(
        weightsBytes = 1024L,
        kvCacheBytesPerToken = 16L,
        runtimeOverheadBytes = 1024L,
        requiredHeadroomBytes = 4096L,
        estimatedPeakBytes = 71_680L,
    ),
    requiredDeviceFeatures = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
)

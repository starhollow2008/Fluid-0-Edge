package app.fluid.ai.memory

import app.fluid.ai.backend.BackendCapabilities
import app.fluid.ai.backend.BackendDescriptor
import app.fluid.ai.backend.BackendMemoryEstimate
import app.fluid.ai.backend.BackendPhase
import app.fluid.ai.backend.BackendShutdownResult
import app.fluid.ai.backend.BackendState
import app.fluid.ai.backend.CancellationResult
import app.fluid.ai.backend.ExecutionTarget
import app.fluid.ai.backend.InferenceBackend
import app.fluid.ai.backend.InferenceEvent
import app.fluid.ai.backend.InferenceRequest
import app.fluid.ai.backend.InferenceRequestId
import app.fluid.ai.backend.LoadedModel
import app.fluid.ai.backend.LoadedModelId
import app.fluid.ai.backend.ModelInspection
import app.fluid.ai.backend.ModelLoadEvent
import app.fluid.ai.backend.ModelLoadOptions
import app.fluid.ai.backend.LoadProgress
import app.fluid.ai.backend.LoadPhase
import app.fluid.ai.backend.ModelCompatibilityIssue
import app.fluid.ai.backend.CompatibilityCode
import app.fluid.ai.backend.UnloadMode
import app.fluid.ai.backend.UnloadResult
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelTask
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryManagedBackendTest {
    @Test
    fun overBudgetLoadIsRejectedBeforeDelegateAllocationStarts() = runBlocking {
        val delegate = RecordingBackend()
        val snapshot = smallBudgetSnapshot()
        val reservationManager = MemoryReservationManager { snapshot }
        val backend = managed(delegate, snapshot, reservationManager)

        val error = try {
            backend.loadModel(
                textManifest(),
                ModelLoadOptions(contextTokens = 1024),
            ).toList()
            null
        } catch (failure: MemoryBudgetExceededException) {
            failure
        }

        assertTrue(error is MemoryBudgetExceededException)
        assertEquals("The underlying backend must not start loading an over-budget model.", 0, delegate.loadCalls)
        assertEquals(0L, reservationManager.snapshot().reservedBytes)
    }

    @Test
    fun acceptedLoadHoldsLeaseUntilBackendConfirmsUnload() = runBlocking {
        val delegate = RecordingBackend()
        val snapshot = normalBudgetSnapshot()
        val reservationManager = MemoryReservationManager { snapshot }
        val backend = MemoryManagedBackend(
            delegate = delegate,
            estimator = ModelMemoryEstimator(),
            reservations = reservationManager,
            snapshotProvider = { snapshot },
            runtimeRequirements = { _, _ ->
                RuntimeMemoryRequirements(
                    activationBytes = 4096L,
                    backendBufferBytes = 2048L,
                )
            },
        )

        val events = backend.loadModel(
            textManifest(),
            ModelLoadOptions(contextTokens = 1024),
        ).toList()
        val loaded = events.filterIsInstance<ModelLoadEvent.Ready>().single().model

        assertEquals(1, delegate.loadCalls)
        assertTrue(reservationManager.snapshot().reservedBytes > 0L)
        assertEquals(1, reservationManager.snapshot().reservations.size)

        val result = backend.unloadModel(loaded, UnloadMode.REJECT_IF_BUSY)

        assertTrue(result.resourcesReleased)
        assertEquals(0L, reservationManager.snapshot().reservedBytes)
        assertTrue(reservationManager.snapshot().reservations.isEmpty())
    }

    @Test
    fun incompleteRuntimeEstimateDoesNotReachUnderlyingBackend() = runBlocking {
        val delegate = RecordingBackend()
        val snapshot = normalBudgetSnapshot()
        val backend = MemoryManagedBackend(
            delegate = delegate,
            estimator = ModelMemoryEstimator(),
            reservations = MemoryReservationManager { snapshot },
            snapshotProvider = { snapshot },
            runtimeRequirements = { _, _ ->
                RuntimeMemoryRequirements(
                    activationBytes = null,
                    backendBufferBytes = 1024L,
                )
            },
        )

        val error = try {
            backend.loadModel(
                textManifest(),
                ModelLoadOptions(contextTokens = 1024),
            ).toList()
            null
        } catch (failure: IncompleteMemoryEstimateException) {
            failure
        }

        assertTrue(error is IncompleteMemoryEstimateException)
        assertEquals(0, delegate.loadCalls)
    }

    @Test
    fun failedBackendLoadReleasesTemporaryReservation() = runBlocking {
        val delegate = RecordingBackend(failLoad = true)
        val snapshot = normalBudgetSnapshot()
        val reservationManager = MemoryReservationManager { snapshot }
        val backend = managed(delegate, snapshot, reservationManager)

        val error = try {
            backend.loadModel(
                textManifest(),
                ModelLoadOptions(contextTokens = 1024),
            ).toList()
            null
        } catch (failure: IllegalStateException) {
            failure
        }

        assertTrue(error != null)
        assertEquals(1, delegate.loadCalls)
        assertEquals(0L, reservationManager.snapshot().reservedBytes)
    }
}

private class RecordingBackend(
    private val failLoad: Boolean = false,
) : InferenceBackend {
    override val descriptor = BackendDescriptor(
        id = "fluid.test.recording",
        version = "1",
        displayName = "Recording test adapter",
    )
    override val capabilities = BackendCapabilities(
        supportedCatalogBackends = setOf(app.fluid.ai.catalog.InferenceBackend.LLAMA_CPP),
        supportedArtifactFormats = setOf(app.fluid.ai.catalog.ArtifactFormat.GGUF),
        supportedTasks = setOf(ModelTask.TEXT_GENERATION),
        supportedDeviceFeatures = setOf(app.fluid.ai.catalog.DeviceFeature.CPU),
        supportsStreaming = true,
        supportsCancellation = true,
        maxConcurrentRequests = 1,
    )

    private val stateFlow = MutableStateFlow(BackendState())
    override val state = stateFlow.asStateFlow()
    var loadCalls: Int = 0
        private set

    override suspend fun inspectModel(manifest: ModelManifest) = ModelInspection(
        modelId = manifest.id,
        sourceRevision = manifest.source.revision,
        isSupported = true,
        supportedTasks = setOf(ModelTask.TEXT_GENERATION),
        issues = emptyList<ModelCompatibilityIssue>(),
    )

    override suspend fun estimateMemory(
        manifest: ModelManifest,
        request: app.fluid.ai.backend.MemoryEstimateRequest,
    ) = BackendMemoryEstimate(
        weightsBytes = manifest.memory.weightsBytes,
        kvCacheBytes = manifest.memory.kvCacheBytesPerToken * request.contextTokens,
        runtimeBuffersBytes = manifest.memory.runtimeOverheadBytes,
        safetyHeadroomBytes = manifest.memory.requiredHeadroomBytes,
        estimatedPeakBytes = manifest.memory.estimatedPeakBytes,
        availableBudgetBytes = request.availableBudgetBytes,
        fitsAvailableBudget = request.availableBudgetBytes?.let {
            manifest.memory.estimatedPeakBytes <= it
        },
    )

    override fun loadModel(
        manifest: ModelManifest,
        options: ModelLoadOptions,
    ): Flow<ModelLoadEvent> = flow {
        loadCalls++
        if (failLoad) throw IllegalStateException("Injected backend load failure.")
        emit(ModelLoadEvent.Progress(LoadProgress(LoadPhase.LOADING_WEIGHTS, 0.5f)))
        val model = LoadedModel(
            id = LoadedModelId("recording-model-$loadCalls"),
            modelId = manifest.id,
            sourceRevision = manifest.source.revision,
            artifactSha256 = manifest.artifacts.first().sha256,
            supportedTasks = setOf(ModelTask.TEXT_GENERATION),
            contextTokens = options.contextTokens,
            executionTarget = ExecutionTarget.CPU,
            loadedAtEpochMillis = 1234L,
        )
        stateFlow.value = BackendState(
            phase = BackendPhase.READY,
            loadedModels = setOf(model.id),
        )
        emit(ModelLoadEvent.Ready(model))
    }

    override suspend fun unloadModel(model: LoadedModel, mode: UnloadMode): UnloadResult {
        stateFlow.value = BackendState(phase = BackendPhase.IDLE)
        return UnloadResult(model.id, activeRequestsCancelled = 0, resourcesReleased = true)
    }

    override fun stream(request: InferenceRequest): Flow<InferenceEvent> = emptyFlow()

    override suspend fun cancel(requestId: InferenceRequestId) =
        CancellationResult(requestId, cancelled = false)

    override suspend fun shutdown(): BackendShutdownResult {
        val count = stateFlow.value.loadedModels.size
        stateFlow.value = BackendState(phase = BackendPhase.CLOSED)
        return BackendShutdownResult(unloadedModels = count, cancelledRequests = 0)
    }
}

private fun managed(
    delegate: RecordingBackend,
    snapshot: DeviceMemorySnapshot,
    manager: MemoryReservationManager = MemoryReservationManager { snapshot },
) = MemoryManagedBackend(
    delegate = delegate,
    estimator = ModelMemoryEstimator(),
    reservations = manager,
    snapshotProvider = { snapshot },
    runtimeRequirements = { _, _ ->
        RuntimeMemoryRequirements(
            activationBytes = 4096L,
            backendBufferBytes = 2048L,
        )
    },
)

private fun smallBudgetSnapshot() = DeviceMemorySnapshot(
    totalDeviceRamBytes = 100_000L,
    availableSystemBytes = 20_000L,
    appWorkingSetBytes = 0L,
    systemReserveBytes = 0L,
    maxInferencePermille = 900,
)

private fun normalBudgetSnapshot() = DeviceMemorySnapshot(
    totalDeviceRamBytes = 1_000_000L,
    availableSystemBytes = 800_000L,
    appWorkingSetBytes = 20_000L,
    systemReserveBytes = 50_000L,
    maxInferencePermille = 500,
)

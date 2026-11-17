package app.fluid.ai.backend

import app.fluid.ai.catalog.ArtifactFormat
import app.fluid.ai.catalog.ArtifactKind
import app.fluid.ai.catalog.DeviceFeature
import app.fluid.ai.catalog.InferenceBackend as CatalogBackend
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelManifestValidator
import app.fluid.ai.catalog.ModelTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.yield

/**
 * Deterministic in-memory implementation used by the shared backend contract suite.
 *
 * This is test support only. It does not load model files or emulate llama.cpp performance.
 */
internal class FakeInferenceBackend(
    private val clockMillis: () -> Long = { 1_700_000_000_000L },
    private val tokenDelayMillis: Long = 25L,
    private val failLoad: Boolean = false,
    private val beforeReady: suspend () -> Unit = {},
) : InferenceBackend {
    override val descriptor = BackendDescriptor(
        id = "fluid.test.fake",
        version = "1",
        displayName = "Deterministic contract fake",
    )

    override val capabilities = BackendCapabilities(
        supportedCatalogBackends = setOf(CatalogBackend.LLAMA_CPP),
        supportedArtifactFormats = setOf(ArtifactFormat.GGUF),
        supportedTasks = setOf(ModelTask.TEXT_GENERATION),
        supportedDeviceFeatures = setOf(DeviceFeature.CPU, DeviceFeature.ARM64),
        supportsStreaming = true,
        supportsCancellation = true,
        maxConcurrentRequests = 2,
    )

    private val stateFlow = MutableStateFlow(BackendState())
    override val state: StateFlow<BackendState> = stateFlow.asStateFlow()

    private val loadedModels = ConcurrentHashMap<LoadedModelId, LoadedModel>()
    private val activeRequests = ConcurrentHashMap<InferenceRequestId, ActiveRequest>()
    private val loadJobs = ConcurrentHashMap.newKeySet<Job>()
    private val loadAdmissionMutex = Mutex()
    private val modelLifecycleMutex = Mutex()
    private val unloadingModels = ConcurrentHashMap.newKeySet<LoadedModelId>()
    private val nextModelId = AtomicInteger()
    private val closed = AtomicBoolean(false)
    private val loadingCount = AtomicInteger()

    override suspend fun inspectModel(manifest: ModelManifest): ModelInspection {
        ensureOpen()
        val issues = buildList {
            ModelManifestValidator.validate(manifest).forEach {
                add(ModelCompatibilityIssue(CompatibilityCode.INVALID_MODEL_METADATA, it))
            }
            if (manifest.backends.none { it in capabilities.supportedCatalogBackends }) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_CATALOG_BACKEND,
                        "No declared model backend is supported by this adapter.",
                    ),
                )
            }
            if (manifest.artifacts.none {
                    it.kind == ArtifactKind.WEIGHTS && it.format in capabilities.supportedArtifactFormats
                }
            ) {
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_ARTIFACT_FORMAT,
                        "The manifest has no weights artifact in a supported format.",
                    ),
                )
            }
            manifest.tasks.filterNot { it in capabilities.supportedTasks }.forEach { task ->
                add(
                    ModelCompatibilityIssue(
                        CompatibilityCode.UNSUPPORTED_TASK,
                        "Task $task is not supported by this adapter.",
                    ),
                )
            }
            manifest.requiredDeviceFeatures.filterNot { it in capabilities.supportedDeviceFeatures }
                .forEach { feature ->
                    add(
                        ModelCompatibilityIssue(
                            CompatibilityCode.UNSUPPORTED_DEVICE_FEATURE,
                            "Required device feature $feature is unavailable.",
                        ),
                    )
                }
        }

        return ModelInspection(
            modelId = manifest.id,
            sourceRevision = manifest.source.revision,
            isSupported = issues.isEmpty(),
            supportedTasks = manifest.tasks.intersect(capabilities.supportedTasks),
            issues = issues,
        )
    }

    override suspend fun estimateMemory(
        manifest: ModelManifest,
        request: MemoryEstimateRequest,
    ): BackendMemoryEstimate {
        ensureOpen()
        if (request.contextTokens > manifest.context.maxContextTokens) {
            throw UnsupportedContextLengthException(
                requestedTokens = request.contextTokens,
                maximumTokens = manifest.context.maxContextTokens,
            )
        }

        val memory = manifest.memory
        val kvBytes = try {
            Math.multiplyExact(memory.kvCacheBytesPerToken, request.contextTokens.toLong())
        } catch (error: ArithmeticException) {
            throw BackendLoadException("KV-cache estimate overflowed the supported byte range.", error)
        }
        val peak = try {
            Math.addExact(
                Math.addExact(
                    Math.addExact(memory.weightsBytes, kvBytes),
                    memory.runtimeOverheadBytes,
                ),
                memory.requiredHeadroomBytes,
            )
        } catch (error: ArithmeticException) {
            throw BackendLoadException("Inference memory estimate overflowed the supported byte range.", error)
        }
        val budget = request.availableBudgetBytes
        return BackendMemoryEstimate(
            weightsBytes = memory.weightsBytes,
            kvCacheBytes = kvBytes,
            runtimeBuffersBytes = memory.runtimeOverheadBytes,
            safetyHeadroomBytes = memory.requiredHeadroomBytes,
            estimatedPeakBytes = peak,
            availableBudgetBytes = budget,
            fitsAvailableBudget = budget?.let { peak <= it },
        )
    }

    override fun loadModel(
        manifest: ModelManifest,
        options: ModelLoadOptions,
    ): Flow<ModelLoadEvent> = flow {
        val loadJob = currentCoroutineContext()[Job]
            ?: throw BackendLoadException("Model load collection has no coroutine Job.")
        loadAdmissionMutex.withLock {
            ensureOpen()
            loadJobs.add(loadJob)
            loadingCount.incrementAndGet()
            publishState()
        }
        var committed = false
        var pendingModel: LoadedModel? = null
        try {
            emit(
                ModelLoadEvent.Progress(
                    LoadProgress(phase = LoadPhase.VALIDATING, fraction = 0.05f),
                ),
            )
            val inspection = inspectModel(manifest)
            if (!inspection.isSupported) throw UnsupportedModelException(inspection)

            val memory = estimateMemory(
                manifest,
                MemoryEstimateRequest(
                    contextTokens = options.contextTokens,
                    availableBudgetBytes = options.memoryBudgetBytes,
                ),
            )
            if (memory.fitsAvailableBudget == false) throw MemoryBudgetExceededException(memory)

            emit(
                ModelLoadEvent.Progress(
                    LoadProgress(phase = LoadPhase.PREPARING_RUNTIME, fraction = 0.35f),
                ),
            )
            yield()
            emit(
                ModelLoadEvent.Progress(
                    LoadProgress(phase = LoadPhase.LOADING_WEIGHTS, fraction = 0.75f),
                ),
            )
            yield()
            emit(
                ModelLoadEvent.Progress(
                    LoadProgress(phase = LoadPhase.INITIALIZING_CONTEXT, fraction = 0.95f),
                ),
            )

            if (failLoad) {
                throw BackendLoadException("Injected deterministic load failure.")
            }
            val weights = manifest.artifacts.first {
                it.kind == ArtifactKind.WEIGHTS && it.format in capabilities.supportedArtifactFormats
            }
            val model = LoadedModel(
                id = LoadedModelId("fake-model-${nextModelId.incrementAndGet()}"),
                modelId = manifest.id,
                sourceRevision = manifest.source.revision,
                artifactSha256 = weights.sha256,
                supportedTasks = inspection.supportedTasks,
                contextTokens = options.contextTokens,
                executionTarget = ExecutionTarget.CPU,
                loadedAtEpochMillis = clockMillis(),
            )
            pendingModel = model
            loadedModels[model.id] = model
            beforeReady()
            emit(ModelLoadEvent.Progress(LoadProgress(LoadPhase.READY, 1f)))
            emit(ModelLoadEvent.Ready(model))
            committed = true
        } finally {
            if (!committed) {
                pendingModel?.let { loadedModels.remove(it.id, it) }
            }
            loadJobs.remove(loadJob)
            loadingCount.decrementAndGet()
            publishState()
        }
    }

    override suspend fun unloadModel(model: LoadedModel, mode: UnloadMode): UnloadResult {
        val active = modelLifecycleMutex.withLock {
            ensureOpen()
            if (loadedModels[model.id] != model) throw ModelNotLoadedException(model.id)

            val requests = activeRequests.entries.filter { it.value.modelId == model.id }
            if (requests.isNotEmpty() && mode == UnloadMode.REJECT_IF_BUSY) {
                throw BackendBusyException(model.id, requests.map { it.key }.toSet())
            }
            unloadingModels.add(model.id)
            requests
        }

        var released = false
        try {
            active.forEach { it.value.job.cancel(CancellationException("Model unload requested.")) }
            active.forEach { it.value.job.cancelAndJoin() }
            return modelLifecycleMutex.withLock {
                active.forEach { activeRequests.remove(it.key, it.value) }
                val removed = loadedModels.remove(model.id, model)
                unloadingModels.remove(model.id)
                publishState()
                released = removed
                UnloadResult(
                    modelId = model.id,
                    activeRequestsCancelled = active.size,
                    resourcesReleased = removed,
                )
            }
        } finally {
            if (!released) {
                withContext(NonCancellable) {
                    modelLifecycleMutex.withLock {
                        unloadingModels.remove(model.id)
                        publishState()
                    }
                }
            }
        }
    }

    override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
        val job = currentCoroutineContext()[Job]
            ?: throw BackendInferenceException("Inference collection has no coroutine Job.")
        val active = modelLifecycleMutex.withLock {
            ensureOpen()
            val registered = loadedModels[request.model.id]
            if (registered != request.model || request.model.id in unloadingModels) {
                throw ModelNotLoadedException(request.model.id)
            }
            if (request.task !in capabilities.supportedTasks ||
                request.task !in request.model.supportedTasks
            ) {
                throw UnsupportedTaskException(request.task)
            }
            if (activeRequests.size >= capabilities.maxConcurrentRequests) {
                throw BackendBusyException(request.model.id, activeRequests.keys.toSet())
            }

            val requestEntry = ActiveRequest(modelId = request.model.id, job = job)
            if (activeRequests.putIfAbsent(request.id, requestEntry) != null) {
                throw BackendInferenceException("Inference request ID is already active.")
            }
            publishState()
            requestEntry
        }
        try {
            emit(InferenceEvent.Started(request.id))
            emit(InferenceEvent.Progress(request.id, InferenceProgressPhase.PREFILL, 0f))
            delay(tokenDelayMillis)
            emit(InferenceEvent.TextDelta(request.id, 0, "contract"))
            if (request.options.maxOutputTokens > 1) {
                emit(InferenceEvent.TextDelta(request.id, 1, " test"))
            }
            emit(InferenceEvent.Progress(request.id, InferenceProgressPhase.GENERATION, 1f))
            emit(
                InferenceEvent.Telemetry(
                    requestId = request.id,
                    value = InferenceTelemetry(
                        timeToFirstTokenMillis = tokenDelayMillis,
                        tokensPerSecond = 40.0,
                        peakMemoryBytes = 1024L,
                        promptTokens = 3,
                        generatedTokens = minOf(request.options.maxOutputTokens, 2),
                    ),
                ),
            )
            emit(
                InferenceEvent.Completed(
                    requestId = request.id,
                    finishReason = if (request.options.maxOutputTokens <= 2) {
                        InferenceFinishReason.OUTPUT_LIMIT
                    } else {
                        InferenceFinishReason.END_OF_TURN
                    },
                    promptTokens = 3,
                    generatedTokens = minOf(request.options.maxOutputTokens, 2),
                ),
            )
        } finally {
            withContext(NonCancellable) {
                modelLifecycleMutex.withLock {
                    activeRequests.remove(request.id, active)
                    publishState()
                }
            }
        }
    }

    override suspend fun cancel(requestId: InferenceRequestId): CancellationResult {
        val active = modelLifecycleMutex.withLock {
            ensureOpen()
            activeRequests[requestId]
        } ?: return CancellationResult(requestId, false)
        active.job.cancel(CancellationException("Cancelled by host."))
        active.job.cancelAndJoin()
        return CancellationResult(requestId, true)
    }

    override suspend fun shutdown(): BackendShutdownResult {
        val loads = loadAdmissionMutex.withLock {
            if (!closed.compareAndSet(false, true)) {
                return BackendShutdownResult(
                    unloadedModels = 0,
                    cancelledRequests = 0,
                    cancelledLoads = 0,
                )
            }
            loadJobs.toList()
        }
        stateFlow.update { it.copy(phase = BackendPhase.SHUTTING_DOWN) }

        val requests = modelLifecycleMutex.withLock { activeRequests.entries.toList() }
        loads.forEach { it.cancel(CancellationException("Backend shutdown.")) }
        requests.forEach { it.value.job.cancel(CancellationException("Backend shutdown.")) }
        loads.forEach { it.cancelAndJoin() }
        requests.forEach { it.value.job.cancelAndJoin() }

        val unloaded = modelLifecycleMutex.withLock {
            requests.forEach { activeRequests.remove(it.key, it.value) }
            val count = loadedModels.size
            loadedModels.clear()
            unloadingModels.clear()
            stateFlow.value = BackendState(phase = BackendPhase.CLOSED)
            count
        }
        return BackendShutdownResult(
            unloadedModels = unloaded,
            cancelledRequests = requests.size,
            cancelledLoads = loads.size,
        )
    }

    private fun ensureOpen() {
        if (closed.get()) throw BackendClosedException()
    }

    private fun publishState() {
        val phase = when {
            closed.get() -> BackendPhase.CLOSED
            loadingCount.get() > 0 -> BackendPhase.LOADING
            activeRequests.isNotEmpty() -> BackendPhase.RUNNING
            loadedModels.isNotEmpty() -> BackendPhase.READY
            else -> BackendPhase.IDLE
        }
        stateFlow.value = BackendState(
            phase = phase,
            loadedModels = loadedModels.keys.toSet(),
            activeRequestIds = activeRequests.keys.toSet(),
        )
    }

    private data class ActiveRequest(
        val modelId: LoadedModelId,
        val job: Job,
    )
}

package app.fluid.ai.llama

import android.os.Build
import app.fluid.ai.backend.BackendBusyException
import app.fluid.ai.backend.BackendClosedException
import app.fluid.ai.backend.BackendException
import app.fluid.ai.backend.BackendInferenceException
import app.fluid.ai.backend.BackendLoadException
import app.fluid.ai.backend.BackendPhase
import app.fluid.ai.backend.BackendShutdownResult
import app.fluid.ai.backend.BackendState
import app.fluid.ai.backend.CancellationResult
import app.fluid.ai.backend.ExecutionTarget
import app.fluid.ai.backend.GenerationOptions
import app.fluid.ai.backend.InferenceEvent
import app.fluid.ai.backend.InferenceFinishReason
import app.fluid.ai.backend.InferenceInput
import app.fluid.ai.backend.InferenceRequest
import app.fluid.ai.backend.InferenceRequestId
import app.fluid.ai.backend.InferenceTelemetry
import app.fluid.ai.backend.LoadPhase
import app.fluid.ai.backend.LoadProgress
import app.fluid.ai.backend.LoadedModel
import app.fluid.ai.backend.LoadedModelId
import app.fluid.ai.backend.MemoryEstimateRequest
import app.fluid.ai.backend.ModelInspection
import app.fluid.ai.backend.ModelLoadEvent
import app.fluid.ai.backend.ModelLoadOptions
import app.fluid.ai.catalog.ModelTask
import app.fluid.ai.backend.ModelNotLoadedException
import app.fluid.ai.backend.ModelCompatibilityIssue
import app.fluid.ai.backend.CompatibilityCode
import app.fluid.ai.backend.InferenceProgressPhase
import app.fluid.ai.backend.InferenceBackend
import app.fluid.ai.backend.UnloadMode
import app.fluid.ai.backend.UnloadResult
import app.fluid.ai.backend.UnsupportedContextLengthException
import app.fluid.ai.backend.UnsupportedModelException
import app.fluid.ai.backend.UnsupportedTaskException
import app.fluid.ai.backend.MemoryBudgetExceededException
import app.fluid.ai.catalog.ArtifactKind
import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelManifestValidator
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * CPU-first llama.cpp adapter for verified GGUF text-generation artifacts on Android ARM64.
 *
 * The application-facing API contains no llama.cpp/JNI objects. Artifact storage ownership is
 * supplied by the calling app through [ModelArtifactResolver]; this module never scans shared
 * storage or downloads a model itself.
 */
class LlamaCppInferenceBackend(
    artifactResolver: ModelArtifactResolver,
) : InferenceBackend by LlamaCppInferenceBackendImpl(
    artifactResolver = artifactResolver,
    native = JniLlamaNativeRuntime(),
    device = LlamaDeviceProfile.current(),
)

internal class LlamaCppInferenceBackendImpl(
    private val artifactResolver: ModelArtifactResolver,
    private val native: LlamaNativeRuntime,
    private val device: LlamaDeviceProfile,
) : InferenceBackend {
    private data class PreparedModel(
        val inspection: ModelInspection,
        val artifact: File?,
    )

    private data class LoadedRuntimeModel(
        val publicModel: LoadedModel,
        val nativeHandle: Long,
    )

    private data class ActiveRequest(
        val request: InferenceRequest,
        val completed: CompletableDeferred<Unit> = CompletableDeferred(),
        val cancellationRequested: AtomicBoolean = AtomicBoolean(false),
    )

    private val executor: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, "fluid-llama-native").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private val loadMutex = Mutex()
    private val modelOperationMutex = Mutex()
    private val unloadingModels = ConcurrentHashMap.newKeySet<LoadedModelId>()
    private val loadedModels = ConcurrentHashMap<LoadedModelId, LoadedRuntimeModel>()
    private val activeRequests = ConcurrentHashMap<InferenceRequestId, ActiveRequest>()
    private val activeLoads = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val loadCounter = AtomicLong()

    private val mutableState = MutableStateFlow(BackendState())
    override val state: StateFlow<BackendState> = mutableState.asStateFlow()

    override val descriptor = LlamaCppCompatibility.descriptor
    override val capabilities = LlamaCppCompatibility.capabilities

    override suspend fun inspectModel(manifest: ModelManifest): ModelInspection {
        ensureOpen()
        return withContext(Dispatchers.IO) {
            prepareModel(manifest).inspection
        }
    }

    override suspend fun estimateMemory(
        manifest: ModelManifest,
        request: MemoryEstimateRequest,
    ): BackendMemoryEstimate {
        ensureOpen()
        return withContext(Dispatchers.Default) {
        ModelManifestValidator.requireValid(manifest)
        LlamaCppMemoryPolicy.estimate(manifest, request)
        }
    }

    override fun loadModel(
        manifest: ModelManifest,
        options: ModelLoadOptions,
    ): Flow<ModelLoadEvent> = flow {
        ensureOpen()
        loadMutex.withLock {
            ensureOpen()
            val loadId = "load-${loadCounter.incrementAndGet()}-${UUID.randomUUID()}"
            val loadCompleted = CompletableDeferred<Unit>()
            synchronized(lifecycleLock) {
                ensureOpen()
                activeLoads[loadId] = loadCompleted
                publishState()
            }

            var nativeHandle: Long? = null
            var published = false
            try {
                emit(
                    ModelLoadEvent.Progress(
                        LoadProgress(LoadPhase.VALIDATING, 0.0f),
                    ),
                )

                val prepared = withContext(Dispatchers.IO) { prepareModel(manifest) }
                if (!prepared.inspection.isSupported) {
                    throw UnsupportedModelException(prepared.inspection)
                }
                val artifact = prepared.artifact
                    ?: throw BackendLoadException("Verified GGUF weights artifact is unavailable.")

                if (options.contextTokens > manifest.context.maxContextTokens) {
                    throw UnsupportedContextLengthException(
                        options.contextTokens,
                        manifest.context.maxContextTokens,
                    )
                }
                val estimate = estimateMemory(
                    manifest,
                    MemoryEstimateRequest(
                        contextTokens = options.contextTokens,
                        availableBudgetBytes = options.memoryBudgetBytes,
                    ),
                )
                if (estimate.fitsAvailableBudget == false) {
                    throw MemoryBudgetExceededException(estimate)
                }

                emit(
                    ModelLoadEvent.Progress(
                        LoadProgress(LoadPhase.PREPARING_RUNTIME, 0.18f),
                    ),
                )
                emit(
                    ModelLoadEvent.Progress(
                        LoadProgress(
                            phase = LoadPhase.LOADING_WEIGHTS,
                            fraction = 0.35f,
                            completedBytes = 0L,
                            totalBytes = artifact.length(),
                        ),
                    ),
                )

                nativeHandle = loadNativeCancellable(
                    path = artifact.absolutePath,
                    loadId = loadId,
                    contextTokens = options.contextTokens,
                    threadCount = device.threadCount,
                )

                emit(
                    ModelLoadEvent.Progress(
                        LoadProgress(LoadPhase.INITIALIZING_CONTEXT, 0.92f),
                    ),
                )

                val weights = manifest.artifacts.first { it.kind == ArtifactKind.WEIGHTS }
                val loadedModel = LoadedModel(
                    id = LoadedModelId(UUID.randomUUID().toString()),
                    modelId = manifest.id,
                    sourceRevision = manifest.source.revision,
                    artifactSha256 = weights.sha256.lowercase(),
                    supportedTasks = setOf(ModelTask.TEXT_GENERATION),
                    contextTokens = options.contextTokens,
                    executionTarget = ExecutionTarget.CPU,
                    loadedAtEpochMillis = System.currentTimeMillis().coerceAtLeast(0L),
                )
                loadedModels[loadedModel.id] = LoadedRuntimeModel(
                    publicModel = loadedModel,
                    nativeHandle = nativeHandle,
                )
                published = true
                publishState()

                emit(
                    ModelLoadEvent.Progress(
                        LoadProgress(LoadPhase.READY, 1.0f),
                    ),
                )
                emit(ModelLoadEvent.Ready(loadedModel))
            } catch (error: Throwable) {
                if (error !is kotlinx.coroutines.CancellationException) {
                    mutableState.value = mutableState.value.copy(lastFailureCode = "MODEL_LOAD_FAILED")
                }
                throw when (error) {
                    is BackendException,
                    is kotlinx.coroutines.CancellationException -> error
                    else -> BackendLoadException(
                        "llama.cpp could not load the verified GGUF model.",
                        error,
                    )
                }
            } finally {
                if (!published && nativeHandle != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { native.unloadModel(nativeHandle) }
                    }
                }
                activeLoads.remove(loadId)
                loadCompleted.complete(Unit)
                publishState()
            }
        }
    }

    override suspend fun unloadModel(
        model: LoadedModel,
        mode: UnloadMode,
    ): UnloadResult = modelOperationMutex.withLock {
        val (runtimeModel, requests) = synchronized(lifecycleLock) {
            ensureOpen()
            val loaded = loadedModels[model.id]
                ?: throw ModelNotLoadedException(model.id)
            if (loaded.publicModel != model) {
                throw ModelNotLoadedException(model.id)
            }
            val active = activeRequests.values.filter { it.request.model.id == model.id }
            if (active.isNotEmpty() && mode == UnloadMode.REJECT_IF_BUSY) {
                throw BackendBusyException(model.id, active.mapTo(linkedSetOf()) { it.request.id })
            }
            if (!unloadingModels.add(model.id)) {
                throw BackendBusyException(model.id, active.mapTo(linkedSetOf()) { it.request.id })
            }
            loaded to active
        }

        try {
            requests.forEach { request ->
                request.cancellationRequested.set(true)
                native.cancelRequest(request.request.id.value)
            }
            requests.forEach { it.completed.await() }

            withContext(Dispatchers.IO) {
                native.unloadModel(runtimeModel.nativeHandle)
            }
            synchronized(lifecycleLock) {
                loadedModels.remove(model.id, runtimeModel)
            }
            UnloadResult(
                modelId = model.id,
                activeRequestsCancelled = requests.size,
                resourcesReleased = true,
            )
        } finally {
            synchronized(lifecycleLock) {
                unloadingModels.remove(model.id)
                publishState()
            }
        }
    }

    override fun stream(request: InferenceRequest): Flow<InferenceEvent> = callbackFlow {
        try {
            val prompt = (request.input as? InferenceInput.Text)?.value
                ?: throw UnsupportedTaskException(request.task)
            require(prompt.isNotBlank()) { "Prompt must contain non-whitespace text." }
            require(request.options.maxOutputTokens in 1..MAX_OUTPUT_TOKENS) {
                "Requested output token count exceeds the adapter's bounded limit."
            }

            val (loaded, active) = synchronized(lifecycleLock) {
                ensureOpen()
                val model = loadedModels[request.model.id]
                    ?: throw ModelNotLoadedException(request.model.id)
                if (model.publicModel != request.model) {
                    throw ModelNotLoadedException(request.model.id)
                }
                if (request.model.id in unloadingModels) {
                    throw BackendBusyException(request.model.id, activeRequests.keys.toSet())
                }
                if (request.task !in model.publicModel.supportedTasks) {
                    throw UnsupportedTaskException(request.task)
                }
                if (request.options.maxOutputTokens + 1 > model.publicModel.contextTokens) {
                    throw UnsupportedContextLengthException(
                        request.options.maxOutputTokens + 1,
                        model.publicModel.contextTokens,
                    )
                }

                val activeRequest = ActiveRequest(request)
                if (activeRequests.size >= capabilities.maxConcurrentRequests) {
                    throw BackendBusyException(
                        request.model.id,
                        activeRequests.keys.toSet(),
                    )
                }
                if (activeRequests.putIfAbsent(request.id, activeRequest) != null) {
                    throw BackendInferenceException("Inference request ID is already active.")
                }
                try {
                    native.beginRequest(request.id.value)
                } catch (error: Throwable) {
                    activeRequests.remove(request.id, activeRequest)
                    activeRequest.completed.complete(Unit)
                    throw BackendInferenceException("Native request registration failed.", error)
                }
                publishState()
                model to activeRequest
            }

            val sequence = AtomicInteger()
            val startedAt = System.nanoTime()
            val firstTokenAt = AtomicLong(0L)
            val filter = StopSequenceFilter(request.options.stopSequences)

            trySend(InferenceEvent.Started(request.id))
            trySend(
                InferenceEvent.Progress(
                    requestId = request.id,
                    phase = InferenceProgressPhase.PREFILL,
                    fraction = null,
                ),
            )

            val future = executor.submit {
                try {
                    trySend(
                        InferenceEvent.Progress(
                            requestId = request.id,
                            phase = InferenceProgressPhase.GENERATION,
                            fraction = null,
                        ),
                    )

                    val seed = request.options.seed ?: ThreadLocalRandom.current().nextLong()
                    val result = native.generate(
                        handleId = loaded.nativeHandle,
                        requestId = request.id.value,
                        prompt = prompt,
                        maxOutputTokens = request.options.maxOutputTokens,
                        temperature = request.options.temperature,
                        topP = request.options.topP,
                        seed = seed,
                    ) { piece ->
                        if (active.cancellationRequested.get()) return@generate false
                        if (firstTokenAt.compareAndSet(0L, System.nanoTime())) {
                            // The first token timestamp is content-free telemetry only.
                        }
                        filter.append(piece).forEach { safeText ->
                            if (safeText.isNotEmpty()) {
                                trySend(
                                    InferenceEvent.TextDelta(
                                        requestId = request.id,
                                        sequence = sequence.getAndIncrement(),
                                        text = safeText,
                                    ),
                                )
                            }
                        }
                        !filter.stopFound
                    }

                    filter.finish().forEach { safeText ->
                        if (safeText.isNotEmpty()) {
                            trySend(
                                InferenceEvent.TextDelta(
                                    requestId = request.id,
                                    sequence = sequence.getAndIncrement(),
                                    text = safeText,
                                ),
                            )
                        }
                    }

                    val finishedAt = System.nanoTime()
                    val generatedTokens = result.generatedTokens
                    val elapsedSeconds = ((finishedAt - startedAt).coerceAtLeast(1L)) / 1_000_000_000.0
                    val firstTokenMillis = firstTokenAt.get().takeIf { it > 0L }
                        ?.let { ((it - startedAt).coerceAtLeast(0L) / 1_000_000L) }
                    trySend(
                        InferenceEvent.Progress(
                            requestId = request.id,
                            phase = InferenceProgressPhase.FINALIZING,
                            fraction = 1.0f,
                        ),
                    )
                    trySend(
                        InferenceEvent.Telemetry(
                            requestId = request.id,
                            value = InferenceTelemetry(
                                timeToFirstTokenMillis = firstTokenMillis,
                                tokensPerSecond = generatedTokens / elapsedSeconds,
                                promptTokens = result.promptTokens,
                                generatedTokens = generatedTokens,
                            ),
                        ),
                    )
                    val reason = when (result.finishCode) {
                        NativeFinishCode.END_OF_TURN -> InferenceFinishReason.END_OF_TURN
                        NativeFinishCode.STOP_SEQUENCE -> InferenceFinishReason.STOP_SEQUENCE
                        else -> InferenceFinishReason.OUTPUT_LIMIT
                    }
                    trySend(
                        InferenceEvent.Completed(
                            requestId = request.id,
                            finishReason = reason,
                            promptTokens = result.promptTokens,
                            generatedTokens = generatedTokens,
                        ),
                    )
                    close()
                } catch (error: Throwable) {
                    close(
                        when (error) {
                            is kotlinx.coroutines.CancellationException -> error
                            is BackendException -> error
                            else -> BackendInferenceException(
                            "llama.cpp inference failed. Prompt and generated text are intentionally omitted from diagnostics.",
                            error,
                            )
                        },
                    )
                } finally {
                    activeRequests.remove(request.id, active)
                    active.completed.complete(Unit)
                    publishState()
                }
            }

            awaitClose {
                if (!active.completed.isCompleted) {
                    active.cancellationRequested.set(true)
                    native.cancelRequest(request.id.value)
                    future.cancel(true)
                }
            }
        } catch (error: Throwable) {
            close(error)
        }
    }.buffer(Channel.UNLIMITED)

    override suspend fun cancel(requestId: InferenceRequestId): CancellationResult {
        ensureOpen()
        val active = activeRequests[requestId]
            ?: return CancellationResult(requestId, cancelled = false)
        active.cancellationRequested.set(true)
        native.cancelRequest(requestId.value)
        active.completed.await()
        return CancellationResult(requestId, cancelled = true)
    }

    override suspend fun shutdown(): BackendShutdownResult {
        val (loads, requests) = synchronized(lifecycleLock) {
            if (!closed.compareAndSet(false, true)) {
                return BackendShutdownResult(
                    unloadedModels = 0,
                    cancelledRequests = 0,
                    cancelledLoads = 0,
                )
            }
            publishState()
            activeLoads.toMap() to activeRequests.values.toList()
        }

        loads.keys.forEach(native::cancelLoad)
        requests.forEach {
            it.cancellationRequested.set(true)
            native.cancelRequest(it.request.id.value)
        }
        requests.forEach { it.completed.await() }
        loads.values.forEach { it.await() }

        val models = modelOperationMutex.withLock {
            loadedModels.values.toList().also { current ->
                current.forEach { model ->
                    withContext(Dispatchers.IO) {
                        runCatching { native.unloadModel(model.nativeHandle) }
                    }
                    loadedModels.remove(model.publicModel.id, model)
                }
            }
        }
        executor.shutdownNow()
        publishState()
        return BackendShutdownResult(
            unloadedModels = models.size,
            cancelledRequests = requests.size,
            cancelledLoads = loads.size,
        )
    }

    private suspend fun prepareModel(manifest: ModelManifest): PreparedModel {
        val base = LlamaCppCompatibility.inspect(
            manifest = manifest,
            isArm64 = device.isArm64,
            osApiLevel = device.apiLevel,
            gguf = null,
            metadataChecked = false,
        )
        if (!base.isSupported) return PreparedModel(base, null)

        val weights = manifest.artifacts.first { it.kind == ArtifactKind.WEIGHTS }
        return try {
            val file = artifactResolver.resolve(manifest, weights)
            val verified = verifyArtifact(file, weights.sizeBytes, weights.sha256)
            val metadata = native.inspectModel(verified.absolutePath)
            PreparedModel(
                inspection = LlamaCppCompatibility.inspect(
                    manifest = manifest,
                    isArm64 = device.isArm64,
                    osApiLevel = device.apiLevel,
                    gguf = metadata,
                    metadataChecked = true,
                ),
                artifact = verified,
            )
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            val failed = LlamaCppCompatibility.inspect(
                manifest = manifest,
                isArm64 = device.isArm64,
                osApiLevel = device.apiLevel,
                gguf = null,
                metadataChecked = true,
            )
            PreparedModel(
                inspection = failed.copy(
                    isSupported = false,
                    issues = failed.issues + ModelCompatibilityIssue(
                        CompatibilityCode.INVALID_MODEL_METADATA,
                        "The primary GGUF artifact could not be verified or inspected.",
                    ),
                ),
                artifact = null,
            )
        }
    }

    private fun verifyArtifact(file: File, expectedBytes: Long, expectedSha256: String): File {
        val absolute = file.absoluteFile
        val canonical = file.canonicalFile
        require(absolute.path == canonical.path) {
            "Symbolic-link model artifact paths are not accepted."
        }
        require(canonical.isFile && canonical.canRead()) {
            "Verified model artifact is missing or unreadable."
        }
        require(canonical.length() == expectedBytes) {
            "Model artifact size does not match the verified catalog manifest."
        }
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(canonical).use { stream ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        require(actual.equals(expectedSha256, ignoreCase = true)) {
            "Model artifact SHA-256 does not match the verified catalog manifest."
        }
        return canonical
    }

    private suspend fun loadNativeCancellable(
        path: String,
        loadId: String,
        contextTokens: Int,
        threadCount: Int,
    ): Long = suspendCancellableCoroutine { continuation ->
        native.beginLoad(loadId)
        val future = executor.submit {
            try {
                val handle = native.loadModel(path, loadId, contextTokens, threadCount)
                if (continuation.isActive) {
                    continuation.resume(handle)
                } else {
                    runCatching { native.unloadModel(handle) }
                }
            } catch (error: Throwable) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
        continuation.invokeOnCancellation {
            native.cancelLoad(loadId)
            future.cancel(true)
        }
    }

    private fun ensureOpen() {
        if (closed.get()) throw BackendClosedException()
    }

    private fun publishState() {
        mutableState.value = BackendState(
            phase = when {
                closed.get() -> BackendPhase.CLOSED
                activeLoads.isNotEmpty() -> BackendPhase.LOADING
                activeRequests.isNotEmpty() -> BackendPhase.RUNNING
                loadedModels.isNotEmpty() -> BackendPhase.READY
                else -> BackendPhase.IDLE
            },
            loadedModels = loadedModels.keys.toSet(),
            activeRequestIds = activeRequests.keys.toSet(),
            lastFailureCode = mutableState.value.lastFailureCode,
        )
    }

    private class StopSequenceFilter(
        private val sequences: List<String>,
    ) {
        private val pending = StringBuilder()
        private val maxStopLength = sequences.maxOfOrNull(String::length) ?: 0
        var stopFound: Boolean = false
            private set

        fun append(piece: String): List<String> {
            if (stopFound || piece.isEmpty()) return emptyList()
            pending.append(piece)
            val complete = pending.toString()
            val match = sequences
                .mapNotNull { sequence ->
                    val index = complete.indexOf(sequence)
                    if (index >= 0) index else null
                }
                .minOrNull()
            if (match != null) {
                stopFound = true
                val beforeStop = pending.substring(0, match)
                pending.clear()
                return if (beforeStop.isEmpty()) emptyList() else listOf(beforeStop)
            }

            val safeLength = pending.length - (maxStopLength - 1).coerceAtLeast(0)
            if (safeLength <= 0) return emptyList()
            var boundary = safeLength
            if (
                boundary < pending.length &&
                Character.isHighSurrogate(pending[boundary - 1]) &&
                Character.isLowSurrogate(pending[boundary])
            ) {
                boundary--
            }
            if (boundary <= 0) return emptyList()
            val safe = pending.substring(0, boundary)
            pending.delete(0, boundary)
            return listOf(safe)
        }

        fun finish(): List<String> {
            if (stopFound || pending.isEmpty()) return emptyList()
            val remaining = pending.toString()
            pending.clear()
            return listOf(remaining)
        }
    }

    private companion object {
        const val MAX_OUTPUT_TOKENS = 4_096
    }
}

internal data class LlamaDeviceProfile(
    val isArm64: Boolean,
    val apiLevel: Int,
    val threadCount: Int,
) {
    companion object {
        fun current(): LlamaDeviceProfile = LlamaDeviceProfile(
            isArm64 = Build.SUPPORTED_ABIS?.contains("arm64-v8a") == true,
            apiLevel = Build.VERSION.SDK_INT,
            threadCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 8),
        )
    }
}

private object NativeFinishCode {
    const val END_OF_TURN = 0
    const val OUTPUT_LIMIT = 1
    const val STOP_SEQUENCE = 2
}


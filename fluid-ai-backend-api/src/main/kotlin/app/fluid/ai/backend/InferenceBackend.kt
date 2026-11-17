package app.fluid.ai.backend

import app.fluid.ai.catalog.ModelManifest
import app.fluid.ai.catalog.ModelTask
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Backend-neutral inference contract shared by Fluid AI and independently testable adapters.
 *
 * Implementations own every native/runtime handle. No JNI pointer, llama.cpp type, tensor handle
 * or backend-specific object may escape this interface. Model metadata enters through the
 * validated, data-only catalog manifest.
 *
 * Threading and ownership:
 * - [inspectModel], [estimateMemory], [unloadModel], [cancel] and [shutdown] are suspending calls.
 * - [loadModel] and [stream] are cold flows: no work starts until collection begins.
 * - Implementations must not block the caller's UI or Binder thread. Blocking JNI, disk and model
 *   initialization work must be dispatched to an adapter-owned worker/dispatcher.
 * - Flow collectors own their subscription. Cancelling collection must stop its work and release
 *   request-scoped buffers/handles. Shared model resources stay loaded until explicit unload.
 * - [cancel] provides an external cancellation path by opaque request ID. It must be idempotent.
 * - [unloadModel] must either reject active work or cancel and await it according to [UnloadMode].
 * - [shutdown] is idempotent, rejects new work, cancels active load/inference operations, awaits
 *   their cleanup, unloads every model and rejects new calls. Its result reports cancelled load
 *   operations separately from cancelled inference requests.
 *
 * Progress and stream ordering:
 * - Load progress fractions are monotonic within one load flow. Exactly one [ModelLoadEvent.Ready]
 *   is emitted after successful load; a failed/cancelled load never emits Ready.
 * - A stream emits Started first, zero or more ordered text/progress/telemetry events, then one
 *   Completed event if it finishes normally. A cancellation ends collection with cancellation;
 *   it does not synthesize a successful Completed event.
 * - Failures are thrown as typed [BackendException] subclasses. Model incompatibility is also
 *   inspectable before load through [inspectModel].
 *
 * Implementations expose observable lifecycle through [state] without retaining prompt or output
 * content. Device acceleration must be reported explicitly in [LoadedModel.executionTarget];
 * CPU fallback must never be labelled as GPU/Vulkan/NPU execution.
 */
interface InferenceBackend {
    val descriptor: BackendDescriptor
    val capabilities: BackendCapabilities
    val state: StateFlow<BackendState>

    /** Inspects model format, task, backend and device-feature compatibility without loading it. */
    suspend fun inspectModel(manifest: ModelManifest): ModelInspection

    /** Estimates a requested context size before any model allocation is attempted. */
    suspend fun estimateMemory(
        manifest: ModelManifest,
        request: MemoryEstimateRequest,
    ): BackendMemoryEstimate

    /** Emits monotonic load progress followed by one Ready event. */
    fun loadModel(
        manifest: ModelManifest,
        options: ModelLoadOptions,
    ): Flow<ModelLoadEvent>

    /**
     * Releases the loaded model. The default mode fails if requests are active; cancellation must
     * be explicit so a caller cannot accidentally interrupt another consumer's inference.
     */
    suspend fun unloadModel(
        model: LoadedModel,
        mode: UnloadMode = UnloadMode.REJECT_IF_BUSY,
    ): UnloadResult

    /** Streams typed output events. Cancelling collection cancels the corresponding request. */
    fun stream(request: InferenceRequest): Flow<InferenceEvent>

    /** Cancels an active request by ID. Repeated or unknown IDs return cancelled=false. */
    suspend fun cancel(requestId: InferenceRequestId): CancellationResult

    /** Cancels active work and deterministically releases every loaded resource. */
    suspend fun shutdown(): BackendShutdownResult
}

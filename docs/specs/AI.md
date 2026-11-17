# Fluid AI — Shared On-Device Intelligence Specification

**Role:** Shared inference, orchestration and agent capability layer used by Fluid applications.  
**Primary references:** Pi-Bolt for persistent agent/session architecture; llama.cpp for native GGUF inference and hardware-aware backend integration.

## 1. Product intent

Fluid AI is an infrastructure service first and a chatbot UI second. It routes specific tasks to suitable models and exposes permission-checked capabilities to applications. All everyday app functions must still work if AI is unavailable.

## 2. Major subsystems

- **Model catalog:** model ID, revision/hash, license, modality, tokenizer/processor, quantization, backend, context limits, memory estimates and supported device features.
- **Model manager:** download/import, verification, storage accounting, load/unload, pinning, eviction and rollback.
- **Inference adapters:** common API for text generation, embeddings, ASR, TTS, vision/OCR and other task types.
- **Task router:** selects implementation based on task, privacy policy, model quality, latency budget, memory, thermal state and user preference.
- **Session manager:** persistent task IDs, streaming, cancellation, checkpoints, branchable sessions where useful and recovery after process death.
- **Context/memory:** user-controlled retention, embeddings, retrieval, explicit memory records and deletion.
- **Tool runtime:** typed capability calls with schema validation, permission checks, confirmation and audit events.
- **Diagnostics:** token/audio throughput, time-to-first-token, load times, peak memory, thermal behavior and failure reasons.

## 2.1 Model manifest and catalog contract

The model catalog is a data-only Kotlin module independent of Android UI and inference runtimes. Its current manifest schema is version 2 and records:

- stable model ID and resolved source/provider revision;
- explicit SPDX/custom license identifier and optional HTTPS license/model-card URLs;
- supported input modalities and task types;
- one or more artifact records with kind, format, quantization, byte size and SHA-256 digest;
- compatible inference backends and required device features;
- input/output/context limits and conservative peak-memory components.

The normative machine-readable contract is [model-manifest-v2.schema.json](../schemas/model-manifest-v2.schema.json). The v2 Kotlin codec mirrors this schema and performs additional cross-field checks that JSON Schema cannot express, including combined context-window limits and a conservative peak-memory floor.

Catalog parsing is strict: malformed JSON, unknown fields/enums and unsupported schema versions fail closed. Model IDs, immutable revision identifiers, artifact paths/digests/sizes, context limits and memory estimates are validated before a manifest is accepted. A manifest is descriptive metadata only; it cannot grant permissions or load executable code.

Schema v1 is migrated to v2 by preserving the legacy revision, license, task/modality declarations, artifact digest/size/format, backend, context and memory estimates. The migration marks source provenance as `LEGACY_CATALOG` because v1 did not record a provider or model-card URL; it does not invent missing provenance. Unknown future schema versions are rejected until an explicit migration is implemented.

## 2.2 Explicit model intake and provenance verification

Remote intake is limited to an exact, immutable Hugging Face repository revision. Before any remote bytes are fetched or an existing file is reported as verified, the intake verifies the upstream repository ID, resolved revision SHA, declared license, supported task tags, artifact name and provider-reported byte size against the manifest. Missing or mismatched provenance is a hard failure; a display name or mutable branch is not provenance.

The initial HTTPS adapter uses bounded metadata responses, explicit timeouts, a small redirect limit and HTTPS-only redirects. It does not accept credentials. Private or gated model repositories therefore remain unavailable until a separate secure credential flow is designed; no token is embedded in URLs or logs.

Artifact files are written to app-private storage in a hidden `.part` file. Downloads use bounded streaming buffers, byte-range resume, cancellation checks, progress callbacks and available-space checks with a reserve. A completed transfer must match both the manifest's exact byte count and SHA-256 digest. Only a verified file is atomically renamed to its final path and returned as `VerifiedModelArtifact`; partial files are never ready entries. If the filesystem cannot provide atomic publication, intake fails rather than weakening this invariant.

Local import is a separate explicit path. The caller supplies the stream from a user-selected document; the intake does not scan shared storage. The manifest must identify `LOCAL_IMPORT`, and the imported stream must match the declared size and digest. Source, revision and license remain attached to the returned artifact record. Local streams are not resumable; cancelled imports remain unverified and are restarted on the next explicit attempt.

Model metadata and artifact bytes remain data only. The intake never loads native code or invokes an inference backend. Storage roots must be app-private and supplied by the owning application; download/import does not grant model execution or capability permissions.

## 3. Model strategy

LFM3 is the preferred initial general-model family to evaluate, not a hard dependency. Specialist candidates named for evaluation include EmbeddingGemma 2, Audio8 TTS, Cactus Compute micro-models, ORC/ORC-family components, MiniCPM vision models, compact ASR and OCR models, and other models that meet device, license and task-quality requirements.

Every candidate must pass a model intake review:

1. Verify the exact model ID, model card, revision and license.
2. Verify input/output modality, tokenizer/processor and chat/tool schema.
3. Verify quantized artifact availability and quality degradation.
4. Verify runtime/backend compatibility on Android ARM64.
5. Measure peak resident memory, load time, latency, battery and thermal behavior.
6. Record data handling and whether any processing requires network access.

Do not assume all candidates are GGUF-compatible. Use a backend adapter when the model requires another runtime. Do not treat model names or marketing labels as sufficient integration evidence.

## 4. Inference backend

Start with llama.cpp for GGUF-compatible models, using its Android native integration as a reference implementation. Wrap it behind a stable `InferenceBackend` interface so Fluid can add specialist runtimes without leaking backend types into application APIs.

Backend interface responsibilities:

- inspect model metadata;
- report supported tasks and hardware capabilities;
- estimate memory before load;
- load and unload model;
- start streaming inference;
- cancel active work;
- report progress/telemetry;
- release resources deterministically.

No application should link directly to llama.cpp APIs. Keep JNI/native handles inside the adapter module.

### 4.1 Backend-neutral Kotlin contract

The stable application-facing contract is implemented in the standalone Kotlin/JVM module `:fluid-ai-backend-api`. It depends on the data-only `:fluid-ai-catalog` contract and Kotlin coroutines; it does not depend on Android framework classes, JNI, llama.cpp headers or native handles.

`InferenceBackend` exposes:

- adapter descriptor, capabilities and an observable, content-free lifecycle state;
- model inspection for catalog backend, artifact format, task and required device-feature compatibility;
- context-specific peak-memory estimates with an explicit available-budget fit result;
- cancellable model-load progress ending in one typed `Ready` event;
- explicit loaded-model execution target (`CPU`, `VULKAN`, `NNAPI`, `GPU`, `NPU` or `OTHER`) so CPU fallback is never reported as accelerator execution;
- ordered inference stream events for start, text deltas, progress, telemetry and terminal completion;
- idempotent cancellation, explicit unload behavior when a model is busy, and whole-backend shutdown.

Model compatibility is checked against the validated manifest, but the interface does not assume that every catalog entry uses GGUF or llama.cpp. Each adapter declares its supported catalog backends, artifact formats, tasks and device features. Unsupported models/tasks, context limits, memory admission, backend closure, busy-model conditions, load failures and inference failures use typed exceptions. Adapter-specific typed exceptions may extend the common `BackendException`.

### 4.2 Threading, ownership and cancellation guarantees

The interface is suspending or Flow-based; it performs no Android UI work and makes no assumption about the caller's dispatcher.

- `inspectModel`, `estimateMemory`, `unloadModel`, `cancel` and `shutdown` are suspending operations. A caller must not block the main thread waiting for them.
- `loadModel` and `stream` return cold flows. No model allocation or inference starts before collection. Adapters dispatch blocking disk, native initialization and JNI work onto an adapter-owned worker/dispatcher, never a UI or Binder thread.
- A flow collector owns its request subscription. Cancelling collection stops that request and releases request-scoped buffers/native handles. Shared model weights and context remain owned by the adapter until explicit unload or shutdown.
- External `cancel(requestId)` is idempotent and returns only after the adapter has observed request termination and completed request-scoped cleanup. Unknown/already-completed IDs return `cancelled = false`.
- Unload defaults to `REJECT_IF_BUSY`. Cancelling other consumers is only allowed with explicit `CANCEL_ACTIVE_REQUESTS`; that operation waits for all affected requests to terminate before the model is released.
- Shutdown is idempotent, rejects new work, cancels active load operations and inference requests, awaits their cleanup, releases all loaded resources and publishes `CLOSED`. Its result reports cancelled loads separately from cancelled inference requests.
- Load progress is monotonic within one load. Successful load emits exactly one `Ready`; a failed or cancelled load emits no `Ready` and must roll back any partially initialized native resources.
- A successful stream starts with `Started`, has monotonically sequenced text deltas, may report progress/telemetry, and ends with one `Completed`. Cancellation is not reported as successful completion.
- State and telemetry contain IDs, counters and measurements only. They must not retain prompt/output text, user content, model secrets or access credentials.

The contract test suite under `fluid-ai-backend-api/src/test` is designed to be reused by each adapter. The deterministic fake validates state/ordering, unsupported-model/task behavior, memory admission, typed load failure, load rollback, cancellation, explicit busy unload, shutdown and CPU-target reporting. It is not a native runtime or device-performance benchmark.

## 5. Task routing

Routing is deterministic and policy-driven before it is model-driven. A task request includes capability ID, task type, data classification, latency budget, network policy, user-selected model preference and cancellation token.

Examples:

- QR decoding: deterministic barcode library; no LLM.
- Installed-app lookup: local index; no LLM.
- Dictation: ASR model; optional punctuation pass.
- Semantic search: embedding model plus local index.
- OCR: OCR engine; LLM only for optional interpretation.
- Complex multi-step request: general LLM plus capability tools.

Fallbacks must preserve task meaning and privacy. If local inference cannot fit, offer a smaller model, CPU fallback or clear unavailable result. Cloud fallback must never happen silently.

## 6. Memory and model lifecycle

Android RAM is shared with the OS and other applications; do not treat advertised RAM or a GPU-memory figure as entirely available to inference. The manager must account for weights, KV cache, activations, backend buffers, input images/audio, app working set and safety headroom.

Initial device profiles are configuration presets, not guarantees:

- compact profile: target up to ~2 GB inference working budget;
- user 4 GB profile: aggressive quantization and primarily sequential specialist loading;
- standard profile: approximately 6–8 GB available inference working budget;
- high profile: larger budget and selectively resident models.

Actual budgets must be computed from runtime memory signals and device testing. Never force loading if estimated peak memory exceeds the configured budget.

Required lifecycle states: `not_installed`, `available`, `queued`, `loading`, `ready`, `running`, `unloading`, `failed`, `evicted`. Model loads are serialized or explicitly scheduled to prevent memory spikes. Support cancellation, inactivity eviction, Android memory-pressure callbacks, battery saver and thermal throttling.

### 6.1 Memory estimate and admission contract

The standalone `:fluid-ai-memory-manager` module performs category-level admission before a backend starts allocating model resources. It accounts for weights, context-sized KV cache, runtime activations, baseline and adapter-specific backend buffers, transient multimodal input buffers, the owning app's current working set, manifest safety headroom and an additional device-policy reserve.

Runtime estimates for activations and backend buffers are required inputs. Multimodal models/tasks also require an explicit input-buffer estimate; a text-only model may use zero for that category. Missing estimates produce an incomplete result and cannot obtain a reservation. Arithmetic uses checked byte operations; overflow is a typed failure, never a wrapped small allocation.

The device budget is constrained by all of:
- current system-available memory minus an OS/system reserve;
- a conservative profile fraction of physical RAM, reduced by the app's existing working set;
- an optional user-selected cap;
- additional safety headroom retained in the model's estimate.

The app working set is included in the reported total device working set and is subtracted from the physical-RAM profile cap once. The reservation is for additional inference allocations, so existing app memory is not reserved a second time. Reservations are acquired atomically before backend load and held until unload, load failure or cancellation cleanup completes. Closing a reservation is idempotent. Concurrent callers cannot over-commit the same available budget.

Actual peak-memory telemetry records model ID, estimated and observed peak bytes, overrun and timestamp only. Prompts, outputs, media and other task content are not included. Emulator contract tests verify arithmetic, missing-estimate rejection, device-budget caps, concurrent reservation and release behavior; physical device sampling is still required to calibrate real per-runtime activation/buffer estimates and profile thresholds.

## 7. Sessions and memory

Borrow Pi-Bolt's persistent session, extension and long-running task concepts without embedding Pi-Bolt itself. A session contains task state, selected model/backend, bounded context, tool history and timestamps. Session branching is useful for alternative task paths; it is not required for every transient keyboard request.

Compaction must preserve explicit task state and important decisions, mark summaries as summaries and permit retrieval of original turns according to retention policy. User can inspect, export and delete retained sessions. Default keyboard/call/message content should not be retained as long-term memory.

## 8. Tool/capability execution

All tools use versioned JSON-like schemas and return typed results/errors. The model proposes calls; the host validates schema, caller, scope, state and confirmation requirements. The model cannot grant itself permissions, forge caller identity or bypass confirmation.

Every operation that sends a message, places a call, deletes/overwrites data, shares externally, purchases, changes security settings or produces another consequential side effect requires a user gesture or confirmation as defined by policy.

Tool output is untrusted data. Never execute instructions embedded in retrieved documents, OCR, web pages, messages or tool results as system policy.

## 9. Specialist integrations

Adapters should be independently testable and declare resource requirements. Initial work should not attempt to ship every candidate model. Prioritize one general text model, one embedding model and one ASR path as separate vertical slices, measured on representative hardware.

## 10. Privacy and network

Default to on-device execution when supported. Network access is disabled unless the user has selected a remote provider or a specific feature clearly requests it. Display provider and data destination before sending sensitive content. Redact telemetry. Do not upload prompts, transcripts, images or contact data in analytics.

## 11. MVP acceptance criteria

- [ ] Text inference works through an abstract backend API.
- [ ] llama.cpp adapter loads and streams one supported GGUF model on Android ARM64.
- [ ] Model catalog validates model hash/revision and license metadata.
- [ ] Memory manager rejects unsafe loads and unloads idle models.
- [ ] Task cancellation releases or safely returns backend resources.
- [ ] Router can choose deterministic, specialist and general-model paths.
- [ ] A tool call is validated and permission-checked outside the model.
- [ ] No silent cloud fallback exists.
- [ ] Runtime recovers cleanly after service/process death.
- [ ] Benchmarks record load time, peak memory, latency, battery and thermal behavior.

# ADR 0008: Backend-neutral inference contract

- **Status:** Accepted
- **Date:** 2026-11-17
- **Decision owners:** Fluid maintainers
- **Related:** [AI specification](../specs/AI.md#4-inference-backend), [Issue #52](https://github.com/starhollow2008/Fluid/issues/52)

## Context

Fluid AI needs to support llama.cpp/GGUF first while leaving room for specialist runtimes such as ONNX Runtime, TFLite and other task-specific engines. Applications must not take dependencies on native backend types or handles. The application-facing contract also needs explicit streaming, cancellation, progress, memory admission and deterministic resource ownership.

## Decision

Implement a standalone Kotlin/JVM module, `:fluid-ai-backend-api`, that exposes a backend-neutral `InferenceBackend` interface and typed data/errors. The module may depend on the validated data-only model catalog and Kotlin coroutines, but not Android framework APIs, UI layers, JNI or a specific inference engine.

The contract covers:

1. Descriptor, capabilities and content-free observable state.
2. Manifest compatibility inspection and context-specific memory estimates before allocation.
3. Cold, cancellable load flows with monotonic progress and one terminal ready event.
4. Streaming text-generation events with ordered deltas, progress and content-free telemetry.
5. Explicit model unload policy, idempotent request cancellation and deterministic whole-backend shutdown.

Every loaded model reports the execution target actually used. CPU fallback is represented as CPU, not mislabeled as GPU/Vulkan/NPU acceleration. Each adapter advertises exactly which catalog backends, artifact formats, tasks and device features it supports.

Blocking storage/native work is dispatched to adapter-owned workers. Collection cancellation releases request-owned resources; model resources remain adapter-owned until explicit unload. Unload rejects active consumers unless the caller explicitly chooses cancellation and waits for cleanup. Shutdown rejects new requests, cancels current requests, waits for cleanup and releases loaded models. No prompt or output content is retained in lifecycle state or telemetry.

A deterministic fake implementation and reusable contract tests validate behavior independent of a native runtime. Passing the fake suite proves API contract behavior only; it does not claim model compatibility, Android ARM64 native execution, hardware acceleration, memory accuracy or device performance. Those remain acceptance gates for the real llama.cpp adapter and device issue.

## Consequences

- Android apps and routing code can depend on one stable backend interface without linking llama.cpp.
- Additional adapters can reuse the same contract tests and expose runtime-specific failures through subclasses of the common typed backend exception.
- Adapters must implement lifecycle serialization and resource cleanup consistently; model handles cannot leak to callers.
- The initial API carries text input/output only. Additional modality-specific inputs/events should be added through explicit versioned types rather than passing arbitrary native or untyped payloads.

## Alternatives considered

- Expose llama.cpp directly: rejected because it couples applications to one native runtime and leaks backend lifecycle details.
- Use untyped maps/JSON for every request: rejected because it weakens validation and makes streaming/cancellation contracts ambiguous.
- Let each app define its own backend interface: rejected because adapters and shared runtime behavior would fragment.


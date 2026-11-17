# ADR 0009: Conservative inference memory admission

- **Status:** Accepted
- **Date:** 2026-11-17
- **Related:** [AI specification §6](../specs/AI.md#6-memory-and-model-lifecycle), [Issue #54](https://github.com/starhollow2008/Fluid/issues/54)

## Context

Android device RAM is shared by the OS, the owning Fluid app and native model runtimes. A manifest's weight size alone is not a safe load budget. Concurrent model loads can also over-commit the same apparent free memory if each checks independently.

## Decision

Implement memory estimation/admission in a pure Kotlin/JVM module, separate from Android UI and native inference implementations.

An estimate explicitly accounts for:
- model weights and requested-context KV cache from the validated catalog manifest;
- adapter/runtime activation peak and additional backend buffers;
- transient image/audio/video or other multimodal input buffers;
- the owning app's existing working set;
- manifest-declared headroom plus a device-policy safety reserve.

Missing adapter/runtime estimates remain unknown and make the estimate incomplete. A non-text model/task needs a supplied multimodal input estimate (zero is allowed only when the request truly has no such input). Incomplete estimates are never admitted. Checked arithmetic converts overflow into a rejection/error rather than undercounting.

The current inference budget is the minimum of system-available memory after a fixed OS reserve, a configurable fraction of physical RAM after accounting for the app's existing working set, and an optional user cap. The app working set is reported in the total working set but is not reserved a second time; reservations represent incremental inference allocations.

A synchronized reservation manager atomically admits the estimate before backend allocation. Its idempotent lease must remain held across model loading and while the model occupies memory, and be released only after unload or failed/cancelled load cleanup has completed. Runtime integrations must use try/finally to close the lease on every terminal path.

Actual peak telemetry contains only model identifier, estimated/observed byte counts, overrun and timestamp. It does not contain prompts, generated output or modality content.

## Consequences

- Multiple consumers cannot all claim the same free memory based on stale independent checks.
- Runtime adapters must provide category-level activation/buffer estimates, and callers provide transient multimodal input estimates when relevant.
- Static estimates are conservative admission inputs, not proof of actual device memory consumption. Real-device peak RSS/PSS, load-time spikes and thermal pressure still require measurement and profile calibration.
- The first implementation supplies a JVM contract/manager; Android memory sampling and wiring reservations around native adapter lifecycle remain adapter/integration work.

## Alternatives considered

- Admit based only on manifest weights: rejected because it omits KV cache, activations, backend buffers and existing app/OS usage.
- Treat missing estimates as zero: rejected because it can silently over-commit RAM.
- Let each backend reserve independently: rejected because concurrent adapters could over-commit a shared process/device budget.
- Use one fixed budget for every Android device: rejected because available memory and device tiers vary.


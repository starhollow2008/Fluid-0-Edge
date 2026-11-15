# ADR 0002: IPC transport and contract versioning

- **Status:** Accepted
- **Date:** 2026-11-15
- **Decision owners:** Fluid Core maintainers
- **Related issue/spec:** Issue #1, [CORE.md §5](../specs/CORE.md)

## Context

Fluid applications are separate packages that must invoke capabilities across process boundaries.
The transport must be typed, permission-checked on the service side, and stable against both
upgrade (newer client ↔ older service) and downgrade (older client ↔ newer service). Binder
transactions fail above ~1 MiB, so large payloads need a different path.

## Decision

- **Transport:** Binder/AIDL with one service interface (`IFluidCoreService`) and one callback
  interface (`ICoreCallback`), defined in `fluid-core-api`. No generic "command bus" — every
  operation is a typed method.
- **Wire format:** kotlinx-serialization JSON envelopes with an explicit `wireVersion` field.
  Decoders set `ignoreUnknownKeys = true` (forward compatible additions) and reject higher
  `wireVersion` values (fail closed against unknown formats).
- **Version negotiation:** clients send their supported version codes
  (`major * 1000 + minor`); the service returns the highest mutually supported code, or `0`.
  `0` maps to the typed `UNSUPPORTED_VERSION` / `Incompatible` state — never a crash on either
  side. Minor versions are additive; a major bump changes the negotiation set.
- **Payload bounds:** enforced twice — in the contract types (map entry/string limits) and in the
  codec (`MAX_BINDER_PAYLOAD_BYTES` = 192 KiB, well below the ~1 MiB Binder limit). Content above
  `INLINE_CONTENT_THRESHOLD_BYTES` (64 KiB) must move as a content URI or file descriptor
  (`CapabilityResult.ContentUri`).
- **Caller checks:** `Binder.getCallingUid()` resolved inside the service on every call. The
  client SDK performs no authorization.

Alternatives: raw Parcels (brittle, hand-rolled versioning); protobuf (heavier toolchain for no
current need; wire format is an internal detail that can migrate later); gRPC/unix sockets
(unnecessary for on-device IPC, kills Binder identity checks).

## Consequences

- Adding an optional field is a minor version bump and requires no coordination; both sides keep
  working. Removing/repurposing a field is a major bump requiring negotiation.
- The 192 KiB codec bound is a hard limit: larger results must use `ContentUri` from day one.
- JSON on Binder costs some CPU versus raw parcels; at current payload sizes this is negligible.

## Validation

- `WireCodecTest` covers round trips, unknown-field tolerance, newer-schema rejection, and
  oversized-payload rejection before Binder serialization.
- `NegotiationLogicTest` covers agree/disagree paths; both return typed values, never exceptions.

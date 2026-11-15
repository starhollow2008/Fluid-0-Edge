# ADR 0006: Service lifecycle, reconnect and outage behavior

- **Status:** Accepted
- **Date:** 2026-11-15
- **Decision owners:** Fluid Core maintainers
- **Related issue/spec:** Issue #1, [CORE.md §3/§10](../specs/CORE.md), [ANDROID-INTEGRATION.md §4](../specs/ANDROID-INTEGRATION.md)

## Context

Core runs as an installable package's service, not a system image. Clients must survive three
failure classes without crashing: Core not installed, Core process death, and Core upgrade/rebind.
Core itself must stay lightweight — no AI model loading on startup paths.

## Decision

- **Client state machine:** `Unavailable → Connecting(n) → Connected(version)` with
  `Reconnecting` (after death) and `Incompatible` (negotiation failure) as explicit states exposed
  via `StateFlow`. Host UIs render from state; nothing throws.
- **Not installed:** client checks `PackageManager` before binding and reports `Unavailable`;
  `invoke` returns a typed `CAPABILITY_UNAVAILABLE` failure with code `core.unavailable`. Apps use
  local defaults (CORE.md §3).
- **Process death:** handled by both `onServiceDisconnected` and an `IBinder.DeathRecipient`
  (covers abrupt kills without a clean disconnect). The client rebinds with bounded exponential
  backoff (0.5 s → 15 s, six attempts) then reports `Unavailable`. In-flight calls fail with a
  typed error and `core.died` code; nothing hangs.
- **Binding died / null binding:** `onBindingDied` unbinds and schedules a fresh connect;
  `onNullBinding` reports `Unavailable` (service exists but refuses binds — e.g. disabled).
- **Negotiation on every (re)connect:** a reconnected client re-negotiates the contract version
  before reporting `Connected`, so an upgraded Core that dropped a version surfaces as
  `Incompatible` instead of producing wire errors later.
- **Service side:** `FluidCoreService.onCreate` builds the registry/enforcer/event hub and scans
  first-party providers. No model inference, no disk I/O on Binder threads; the dispatcher returns
  results synchronously only for fast LOCAL capabilities — long work must return job envelopes
  (future work, out of MVP scope).

Alternatives: foreground service with persistent notification (rejected for MVP: unnecessary
battery/UX cost; bind-on-demand suffices); unbounded retry (rejected: battery drain with Core
genuinely gone); crash the client on `DeadObjectException` (obviously rejected).

## Consequences

- Clients tolerate Core upgrade windows: worst case is a typed error plus automatic recovery.
- The six-attempt backoff cap means a device with Core disabled converges to `Unavailable` quickly
  instead of binding forever.
- Job/session IDs for long-running capabilities are deferred; the current dispatcher only exposes
  fast capabilities, so no caller can today enter a state that needs them.

## Validation

- `FluidCoreClientTest`: Core-not-installed → `Unavailable` + typed invoke failure; backoff curve
  monotonic and capped; connection-state usability mapping.
- Acceptance checklist (Issue #1) requires a device/instrumentation pass: kill Core process,
  observe `Reconnecting → Connected`; uninstall Core, observe `Unavailable` without app crash.

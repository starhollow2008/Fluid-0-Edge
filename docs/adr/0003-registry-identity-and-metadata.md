# ADR 0003: Capability registry, provider identity and metadata safety

- **Status:** Accepted
- **Date:** 2026-11-15
- **Decision owners:** Fluid Core maintainers
- **Related issue/spec:** Issue #1, [CORE.md §4](../specs/CORE.md)

## Context

Capabilities are declared by provider packages and discovered by clients. Core must answer three
questions safely: is this provider who it claims to be, what does it offer, and can a given caller
see/use an offering? Declarations are untrusted external input.

## Decision

- **Declaration source:** providers declare capabilities as manifest meta-data
  (`app.fluid.core.CAPABILITIES`), pipe-separated spec strings parsed by `CapabilitySpecParser`.
  The source-owner package remains authoritative for what it offers; Core reads and verifies.
- **Identity verification:** the registry computes the provider's signing-certificate SHA-256 and
  compares it to the pinned fingerprint (compile-time pins for first-party providers; captured at
  user enablement for third parties). Mismatch revokes the package's capabilities (state becomes
  `Unavailable("identity.mismatch")`) — fail closed, never a silent downgrade.
- **Per-entry parsing isolation:** one malformed spec string rejects that capability only; the
  rest of a provider's declaration still registers. Unknown execution modes, malformed IDs and
  invalid scopes are rejected with reasons.
- **Metadata is never executable:** descriptors are inert data (IDs, versions, scopes, modes,
  labels). Nothing in the registry interprets a descriptor as code; labels are not parsed, routed
  only to UI. Capability metadata cannot mutate permissions — the permission store has no write
  path from registry data.
- **Third-party enablement:** descriptors from non-first-party packages carry
  `requiresUserEnablement = true`; `ScopeEnforcer` rejects invocations from callers that have not
  been granted a persistent policy for the provider, and the registry hides unenabled providers
  from discovery.

Alternatives: dynamic registration via a Core API (rejected for MVP: an unauthenticated runtime
registration path widens the attack surface; manifest declarations are static and auditable);
external JSON registry files (rejected: another untrusted input path with no added benefit).

## Consequences

- Providers update capabilities by shipping a new package version; there is no runtime
  registration in this iteration. A future ADR can add a signed dynamic-registration path.
- Debug builds accept self-reported fingerprints (the sample slice must run with debug keys);
  release builds must pin release-certificate hashes — tracked in the release checklist.
- Availability changes emit redacted events (`capability.availability.changed`) carrying only the
  capability ID and state.

## Validation

- `CapabilityRegistryTest`: verified registration, fingerprint-mismatch revocation, uninstalled
  provider handling, malformed-spec isolation, stale-entry cleanup, change-only listener firing.
- `ScopeEnforcerTest`: unenabled third-party provider rejection (`provider.disabled`).

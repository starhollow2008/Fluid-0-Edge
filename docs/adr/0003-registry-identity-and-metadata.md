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
  compares it to the expected fingerprint. First-party release builds use only the explicit
  compile-time pin map generated for the `release` build variant; no pin means deny. Debug builds
  may read the installed signing certificate to support local debug keys. Third-party pins are
  captured at user enablement. Mismatch revokes the package's capabilities
  (state becomes `Unavailable("identity.mismatch")`) — fail closed, never a silent downgrade.
- **Build-variant enforcement:** `fluid-core-service` generates `BuildConfig.IS_RELEASE_BUILD`
  from the Android Gradle build type (`false` for debug, `true` for release). The release
  self-report fallback is structurally gated by that generated flag and is covered by both
  `testDebugUnitTest` and `testReleaseUnitTest`.
- **Release pin configuration:** pass public certificate SHA-256 pins to Gradle with
  `-Pfluid.release.firstPartyPins=package.name=<64-hex-sha256>[;other.package=<64-hex-sha256>]`.
  The property is validated for package syntax, 64-digit SHA-256 values and duplicate packages.
  It is not a signing secret. When omitted, release builds compile with an empty pin map and
  reject all first-party providers until maintainers configure the correct release certificate.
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
- Debug builds may use the installed certificate only as a development fallback.
- Release builds never use the installed-certificate fallback. The default empty pin map is
  deliberately deny-all; shipping an operational release requires configuring a pin that matches
  each first-party provider's release signing certificate.
- Availability changes emit redacted events (`capability.availability.changed`) carrying only the
  capability ID and state.

## Validation

- `CapabilityRegistryTest`: verified registration, fingerprint-mismatch revocation, uninstalled
  provider handling, malformed-spec isolation, stale-entry cleanup, change-only listener firing.
- `ScopeEnforcerTest`: unenabled third-party provider rejection (`provider.disabled`).

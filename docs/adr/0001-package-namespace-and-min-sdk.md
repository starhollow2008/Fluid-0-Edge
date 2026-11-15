# ADR 0001: Provisional package namespace and minimum Android API

- **Status:** Accepted
- **Date:** 2026-11-15
- **Decision owners:** Fluid Core maintainers
- **Related issue/spec:** Issue #1 (Build Fluid Core), [ANDROID-INTEGRATION.md](../specs/ANDROID-INTEGRATION.md)

## Context

Issue #1 requires a provisional package namespace and minimum Android API before release. Android
application IDs are permanent once published; Kotlin module namespaces and Binder contract packages
are expensive to change after third parties integrate. The platform must run on as many devices as
practical without depending on API surfaces that fragment across OEMs.

## Decision

- **Application IDs:** `app.fluid.core` (Core service package), `app.fluid.sample.provider`,
  `app.fluid.sample.client` for the vertical slice. The `app.fluid.*` namespace from
  ANDROID-INTEGRATION.md is adopted provisionally for all first-party packages.
- **Kotlin namespaces:** `app.fluid.core` (API contracts), `app.fluid.core.<module>` for
  implementation modules (`registry`, `permissions`, `events`, `settings`, `client`, `service`).
- **minSdk 26 (Android 8.0):** covers >97% of active devices while providing: `getSigningCertificates`
  (API 28 fallback path included), notification channels, Binder stability, and Compose viability.
- **targetSdk / compileSdk 37:** current platform level; policy-sensitive behavior (foreground
  service types, scoped storage) is coded against current guidance.
- **JVM target 17**, Kotlin 2.4.21, AGP 8.13.0, pinned in `gradle/libs.versions.toml`.

Alternatives: `dev.fluid.*` (rejected: longer, no benefit); minSdk 24 (rejected: requires extra
desugaring for no meaningful device gain); minSdk 29 (rejected: drops too many devices for scoped
storage benefits we do not yet need).

## Consequences

- The namespace is provisional: changing application IDs before publication requires only a
  manifest/config edit because the registry verifies identity by signature, not hardcoded names.
  `FluidCoreClient.CORE_PACKAGE` is the single integration constant.
- API 26 floor means explicit API-28 signature branches in the registry (already implemented).
- Compose UI stack is viable at minSdk 26; no backport work needed.

## Validation

- CI builds all modules at minSdk 26 against compileSdk 37.
- Registry unit tests cover the API-28 signing-certificate branch and the pre-28 fallback.

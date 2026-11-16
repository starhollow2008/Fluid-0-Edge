# ADR 0007: Android application identity, support floor and role policy

- **Status:** Accepted for pre-release development; application IDs become immutable at first public publication.
- **Date:** 2026-11-16
- **Decision owners:** Fluid maintainers
- **Related issue/spec:** [Issue #4](https://github.com/starhollow2008/Fluid/issues/4), [ADR 0001](0001-package-namespace-and-min-sdk.md), [Android integration](../specs/ANDROID-INTEGRATION.md)

## Context

Fluid is a modular Android ecosystem. Package IDs, signing identity, minimum OS support and default-handler eligibility affect installation, updates, provider trust and long-term compatibility. The repository currently has a working Core package and sample packages; the other first-party apps are planned and must not be represented as already shipped.

ADR 0001 established minSdk 26 and the `app.fluid.*` namespace provisionally. This ADR makes the platform policy explicit while preserving the ability to change package IDs before the first public release.

## Decisions

### 1. Application IDs

The following IDs are the canonical first-party IDs for implementation. They are reserved now and are frozen at the first public publication of each package.

| Product | Application ID | Status |
|---|---|---|
| Fluid Core | `app.fluid.core` | Implemented; current |
| Fluid Launcher | `app.fluid.launcher` | Planned; reserved |
| Fluid AI | `app.fluid.ai` | Planned installable control/runtime host; reserved. The inference engine may initially run as a Core-managed service/module; that does not change this reserved app ID. |
| Fluid Keyboard | `app.fluid.keyboard` | Planned; reserved |
| Fluid Capture | `app.fluid.capture` | Planned; reserved |
| Fluid Connect | `app.fluid.connect` | Planned; reserved |
| Fluid Files | `app.fluid.files` | Planned; reserved |
| Sample Provider | `app.fluid.sample.provider` | Development fixture; not a consumer product |
| Sample Client | `app.fluid.sample.client` | Development fixture; not a consumer product |

Kotlin namespaces should normally match their app ID. Shared library modules may use `app.fluid.core.<area>`; a library namespace is not an installable package ID. No application ID is to be renamed after public publication; any exceptional migration requires a separately reviewed migration plan because Android does not support changing an installed package's application ID in place.

### 2. Android API support

- **minSdk: 26 (Android 8.0).** This is the ecosystem baseline. New features must degrade gracefully when an API is unavailable; do not silently raise the minimum for one app.
- **compileSdk: latest stable Android SDK supported by the pinned Android Gradle Plugin.** Pin it in the version catalog and update it as a coordinated maintenance change.
- **targetSdk: latest stable Android API required for the intended distribution channel at release time.** Keep targetSdk aligned with compileSdk when practical. If tooling or a dependency temporarily prevents alignment, document the exception, owner and removal condition; do not lower targetSdk merely to avoid platform behavior changes.
- Review targetSdk and distribution-policy deadlines at least once per release cycle. Update promptly when Google Play or another distribution channel changes its requirement.
- **Supported OS range:** Android 8.0 (API 26) through the current stable Android release supported by the build toolchain. Preview/beta Android releases are experimental until explicitly validated. Android versions below API 26 are unsupported.
- **JVM/bytecode baseline:** Java 17, consistent with the current Gradle configuration.

The checked-in toolchain currently pins compileSdk/targetSdk 37, minSdk 26, AGP 8.13.0 and JVM 17. Those values are repository build settings, not a promise that every future device or preview OS is supported.

### 3. Device compatibility and native inference

| Tier | Practical profile | Required behavior |
|---|---|---|
| Low | ARM64 device, 3–4 GB RAM, entry-level CPU, limited storage | All non-AI app fundamentals remain usable; bounded caches and memory use; no model required; CPU-only optional inference must be small/opt-in or unavailable with a clear explanation. |
| Mid | ARM64 device, 6–8 GB RAM, mainstream CPU/GPU | Full app workflows; optional local inference within an explicit memory budget; thermal-aware load/unload and cancellation. |
| High | ARM64 device, 8+ GB RAM, stronger CPU/GPU/NPU | Full workflows and eligible accelerated inference backends; acceleration remains optional and runtime-detected. |

These are planning profiles, not validated device certifications or performance guarantees. Physical-device coverage must name exact models, OS versions and measured results before a tier can be marked verified.

All essential app functionality must have a non-inference path. The baseline APKs must install and run on ARM64. Native inference libraries are optional components: ship an ARM64 backend where supported, detect backend/device capability at runtime, and provide CPU fallback when that backend supports the model and memory budget. If CPU fallback is infeasible, disable that inference feature with an explicit unsupported/resource-limited state; never block launcher, keyboard editing, capture, communication or file operations on inference availability. Do not claim GPU/NPU support based solely on ABI or chipset names.

### 4. Android roles and fallback

| Product / role | Eligibility contract | Fallback |
|---|---|---|
| Launcher / HOME | Declare a valid HOME activity and request the platform Home role where available. The system owns the selection UI. | If role is unavailable or declined, remain launchable as a normal app and provide a clear route to system Home settings; never trap the user. |
| Keyboard / IME | Implement `InputMethodService` with required metadata and use Android input-method settings/enable-and-select flow. | Existing system IME remains available; all other Fluid apps work if Fluid Keyboard is not selected. |
| Assistant | Only claim assistant support after implementing the real `VoiceInteractionService` contract and satisfying `ROLE_ASSISTANT` eligibility on that OS/device. | Keep assistant-only actions unavailable; do not equate an overlay or ordinary activity with assistant eligibility. |
| Dialer | Implement the complete required dialer intent filters and `InCallService`, then request `ROLE_DIALER`. | Use the system dialer for call placement and call UI when not selected/eligible. Never claim call-screen replacement without the role. |
| SMS | Implement the required SMS default-handler components, receivers/providers and intent filters before requesting `ROLE_SMS`. | Use the system SMS app; do not send messages or intercept SMS without the required role and explicit user action. |
| Camera | Use CameraX/Camera2 capability discovery and runtime permissions; camera hardware is not a default-handler role. | Explain unavailable camera features and keep non-camera Capture functions usable. |
| Files | Use Storage Access Framework and scoped content URI grants. No universal privileged file-manager role is assumed. | Operate only on user-selected/granted locations; never request broad storage access as a generic fallback. |

Role eligibility and distribution policy are OS-, OEM- and channel-dependent. Every role implementation requires positive, declined, revoked and unavailable tests. A settings deep link is a fallback, not proof that the app is eligible.

### 5. Signing and first-party trust

- The Fluid repository owner/maintainers own the first-party package namespace and release process.
- All first-party installable Fluid apps must use one coordinated first-party signing identity for a given release channel so Core can authenticate sibling packages consistently. The sample provider/client remain development fixtures and do not define production trust.
- Keep upload/release signing material outside the repository and CI. Ordinary PR CI remains unsigned and secret-free.
- For Play distribution, use Play App Signing where appropriate: maintainers control the upload key; Google-managed app-signing key custody and rotation follow Play's supported process. For direct distribution, maintainers control the offline release key and a documented backup/recovery procedure.
- Store certificate SHA-256 fingerprints as reviewed release configuration, not hardcoded assumptions in tests. Core must fail closed when a first-party fingerprint is absent or mismatched.
- Rotate keys only through a planned Android-supported signing lineage / Play key-upgrade process where available. Update Core's accepted fingerprint set through a reviewed, versioned release before retiring an old certificate. Never accept an arbitrary certificate or silently trust a new key.
- Debug, CI and production certificates are distinct. Debug/unsigned CI artifacts must not be described as production-trusted packages.

## Consequences

- Planned package IDs are no longer ambiguous for new modules, but remain changeable before first public publication.
- API 26 remains the ecosystem floor; platform-specific features need guarded fallbacks.
- Hardware and role support is measured per device and OS rather than inferred from a marketing tier.
- The shared signing identity is a security-critical release dependency. Release first-party trust remains deny-all until production fingerprints are configured and verified.
- The current sample apps are not the Launcher/AI/Keyboard/Capture/Connect/Files products and must not be represented as such.

## Validation and follow-up

- Current Core and sample application IDs are verified against their Gradle application modules.
- Current minSdk/compileSdk/targetSdk/JVM values are verified against `gradle/libs.versions.toml`.
- No role app is yet implemented; role eligibility remains a contract to validate when each app is built.
- No production signing identity/fingerprint is configured or claimed by this ADR.
- Revisit the matrix with physical-device evidence before calling any tier certified.

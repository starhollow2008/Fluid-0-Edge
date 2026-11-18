# Fluid

**A modular, local-AI-first Android ecosystem.**

Fluid combines a Niagara-inspired information-first launcher, Apple-inspired physical motion, a capable keyboard, a shared on-device AI runtime, and cohesive replacements for fragmented everyday utilities.

> One ecosystem. Independent applications. Shared intelligence.

## Product principles

1. **Coherent, not monolithic.** Applications ship independently but share design tokens, contracts, capabilities, and platform services.
2. **Local-first intelligence.** Specialist models run on-device where practical. Cloud inference is an explicit, optional provider—not a hidden dependency.
3. **Deterministic before generative.** Use ordinary code for predictable work such as QR decoding, app launching, file operations, contact lookup and icon rendering. Invoke models only when interpretation or generation adds value.
4. **Fast without AI.** Launcher, keyboard, capture, communication and file operations remain usable if all models are absent or the AI runtime is stopped.
5. **User agency and privacy.** Permissions are explicit, least-privilege, revocable and enforced outside the model. Sensitive input is not silently uploaded or retained.
6. **Physical interaction.** Touch follows the finger, motion is interruptible, and release velocity is handed into settling animations.
7. **Generated identity, not icon packs.** Fluid derives height/depth maps from installed apps' existing 2D icons and renders dimensional variants from code-defined presets at runtime.

## Applications and systems

| System | Responsibility | Specification |
|---|---|---|
| Fluid Core | Shared contracts, app registry, permissions, events, settings, context and service coordination | [CORE.md](docs/specs/CORE.md) |
| Fluid Launcher | Home experience, app index, search, spaces, widgets, gestures and generated app icons | [LAUNCHER.md](docs/specs/LAUNCHER.md) |
| Fluid AI | Model runtime, routing, sessions, memory, tools and lifecycle | [AI.md](docs/specs/AI.md) |
| Fluid Keyboard | IME, prediction, personal lexicon, dictation and text tools | [KEYBOARD.md](docs/specs/KEYBOARD.md) |
| Fluid Capture | Camera, gallery, QR/barcode and document scanning | [CAPTURE.md](docs/specs/CAPTURE.md) |
| Fluid Connect | Contacts, dialer, calls, SMS/MMS and communication history | [CONNECT.md](docs/specs/CONNECT.md) |
| Fluid Files | File manager, document viewer, sharing and storage tools | [FILES.md](docs/specs/FILES.md) |
| Icon rendering | Derive per-app height/depth maps and render code-preset dimensional icons | [ICON-RENDERING.md](docs/specs/ICON-RENDERING.md) |
| Design and motion | Typography, materials, gesture physics, accessibility and interaction QA | [DESIGN-MOTION.md](docs/specs/DESIGN-MOTION.md) |
| Android integration | Roles, services, platform APIs, packaging and OS compatibility | [ANDROID-INTEGRATION.md](docs/specs/ANDROID-INTEGRATION.md) |
| Security and privacy | Threat model, permission model, data lifecycle and AI safety boundaries | [SECURITY-PRIVACY.md](docs/specs/SECURITY-PRIVACY.md) |

## Architecture at a glance

```text
                       FLUID ECOSYSTEM
                              │
                  ┌───────────┴───────────┐
                  │       Fluid Core      │
                  │ contracts · registry  │
                  │ permissions · events  │
                  │ settings · context    │
                  └───────────┬───────────┘
                              │ Binder / AIDL
       ┌───────────┬──────────┼──────────┬───────────┐
       │           │          │          │           │
   Launcher    Keyboard    Capture    Connect      Files
       │           │          │          │           │
       └───────────┴──────────┼──────────┴───────────┘
                              │ capability contracts
                         Fluid AI Runtime
                    router · sessions · tools
                    model manager · inference
                              │
                  llama.cpp + specialist adapters
```

Each installable application is a separate Android package. Shared Kotlin libraries provide common code; Binder/AIDL or other explicit IPC provides cross-process capabilities. No design assumes that separate APKs share an in-memory singleton or unrestricted database.

## Android platform baseline

Fluid's canonical pre-publication package IDs, Android API support policy, device compatibility profiles, role eligibility/fallback behavior and signing/certificate-rotation policy are recorded in [ADR 0007](docs/adr/0007-android-application-identity-and-support-policy.md). The ecosystem baseline is minSdk 26 (Android 8.0); compileSdk follows the latest stable SDK supported by the pinned toolchain, and targetSdk follows the latest stable API required by the intended distribution channel. Planned app IDs are reserved, not claims that those apps are already implemented.

## Initial technology direction

- Kotlin for Android application and platform code.
- Jetpack Compose for native UI, with Android platform APIs for launcher, IME, assistant, camera, telephony and storage roles.
- C++ through JNI for inference integrations where needed.
- llama.cpp / GGML as the initial GGUF inference backend, behind a replaceable inference interface.
- Room / SQLite for app-owned structured data; DataStore for preferences.
- Binder/AIDL for privileged or durable cross-app service contracts; explicit intents for user-visible navigation and system handoffs.
- A dedicated icon-map and renderer pipeline using source app icons plus code-defined material/lighting presets; no icon-pack system.

These are starting decisions, not permission to hardwire every system to one backend. See the individual specs for boundaries and open decisions.

## Repository layout

```text
fluid-core-api/       Stable Kotlin contracts, AIDL interfaces and wire codecs
fluid-core-client/    Lifecycle-aware client SDK with reconnect and negotiation
fluid-core-service/   Core Binder service: enforcement pipeline and dispatch
fluid-core-registry/  Capability registry: declarations, identity, discovery
fluid-core-permissions/  Service-side scope enforcement and audit
fluid-core-events/    Bounded lifecycle-aware event hub and reconciliation
fluid-core-settings/  Shared settings schema and migrations
fluid-icon-rendering/  Bounded Drawable normalization, map extraction and dimensional presets
fluid-ai-catalog/    Versioned model metadata and verified artifact intake
fluid-ai-backend-api/ Backend-neutral inference contract and coroutine streaming API
fluid-ai-memory-manager/ Memory estimation, admission budgets and reservations
fluid-launcher-app/  Independent HOME app with local index, favorites and search
fluid-keyboard-app/ Native InputMethodService and editor integration shell
fluid-capture-app/  CameraX preview and runtime camera capability discovery
sample-provider/      Sample provider package (two harmless capabilities)
sample-client/        Sample client package (discovery + invocation demo)
docs/specs/           Product and technical specifications
docs/adr/             Architecture decision records
docs/registering-a-capability.md  Developer guide: adding a capability
roadmap.md            Canonical project roadmap
.github/              Issue templates and CI workflows
```

Fluid Core (Milestone 1) is implemented: `./gradlew assembleDebug assembleRelease testDebugUnitTest testReleaseUnitTest`
builds both variants and runs the debug and release unit suites. Release builds trust only
certificate pins supplied through `-Pfluid.release.firstPartyPins`; without pins, release provider
trust is deny-all. See [ADR 0003](docs/adr/0003-registry-identity-and-metadata.md). Start with
[docs/registering-a-capability.md](docs/registering-a-capability.md) to integrate an application.

## Downloading CI APK artifacts

Every push to `main` and pull request runs the **Android APK builds** workflow. After a successful
run, open the repository's **Actions** tab, select the relevant **Android APK builds** run, and
download `fluid-apks-<full-commit-sha>` from the **Artifacts** section at the bottom of the run
summary.

The ZIP contains debug and unsigned release APKs for each application module that produces an APK
(for example, `fluid-core-app`, `fluid-launcher-app`, `fluid-keyboard-app`, `fluid-capture-app`, `sample-provider`, and `sample-client`). Release APKs are CI
validation artifacts, not signed distribution packages. Test XML reports are uploaded separately
as `fluid-test-results-<full-commit-sha>`. Both artifact types are retained for 14 days.

The workflow can also be started manually from **Actions → Android APK builds → Run workflow**.
A successful workflow run must contain the commit-labelled APK artifact; the upload step fails
when no APK is found.

Every PR and push also boots an Android 35 emulator, launches each current app package, verifies
visible UI state and a sample Core invocation, and captures screenshots plus UIAutomator hierarchy
files. Download `fluid-ui-gallery-<full-commit-sha>` and open its `index.html` to browse the **Fluid
UI Gallery**. See [docs/ci/ANDROID-UI-GALLERY.md](docs/ci/ANDROID-UI-GALLERY.md) for local use and
validation limits.

## Development workflow

Implementation work is tracked as milestone epics with smaller issue-sized deliverables. Every implementation issue gets its own `issue-<number>-<slug>` branch and one PR; required CI must pass before merge, and the merged PR closes its linked issue. See [Development workflow](docs/DEVELOPMENT-WORKFLOW.md), [AGENTS.md](AGENTS.md) and [CONTRIBUTING.md](CONTRIBUTING.md).

## Development order

1. Fluid Core contracts, permission enforcement, app registry, event delivery and service lifecycle.
2. Android Gradle scaffolding and GitHub Actions APK build pipeline.
3. Fluid Launcher MVP, including the generated icon rendering foundation.
4. Fluid AI runtime foundation and an end-to-end local model vertical slice.
5. Fluid Keyboard and the first practical ASR/prediction integrations.
6. Fluid Capture.
7. Fluid Connect.
8. Fluid Files.
9. Cross-application workflows, OEM compatibility and performance hardening.

See [roadmap.md](roadmap.md). The first implementation issue is [Issue #1 — Build Fluid Core](https://github.com/starhollow2008/Fluid/issues/1). The Android APK CI work is tracked in [Issue #2](https://github.com/starhollow2008/Fluid/issues/2).

## Status

**Fluid Core implemented (Milestone 1).** The shared platform modules, sample provider and sample
client build and pass unit tests in CI; the vertical slice demonstrates discovery, invocation,
permission denial and recovery from Core process death. Launcher has its HOME setup shell, app index, favorites/search, Spaces, app actions and gesture customization merged; the AI catalog has versioned metadata and verified artifact intake. Keyboard has an initial native InputMethodService and editor-contract slice merged; physical-device IME qualification remains open. Capture has an initial CameraX preview and runtime capability-discovery slice in review; physical-device camera qualification is still required before merge. The remaining app features are still in progress. Requirements marked *initial target* are proposed
acceptance thresholds that must be validated on real devices.

> [!IMPORTANT]
> **AI-generated code and content:** Fluid may use AI agents during development. Generated code is not automatically trusted, reviewed, tested, or accepted. Every contribution—including AI-generated changes—must be reviewed by a responsible maintainer, meet the relevant specification and security requirements, and pass the applicable tests before merge. Agents must disclose generated work and validation limits in their completion report. See [AGENTS.md](AGENTS.md).

## Project governance

- [Contributing](CONTRIBUTING.md)
- [Agent instructions](AGENTS.md)
- [Security policy](SECURITY.md)
- [Code of Conduct](CODE_OF_CONDUCT.md)
- [License — Apache 2.0](LICENSE)

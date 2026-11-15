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
core/                 Shared platform and service modules (implementation)
ai/                   AI runtime modules (implementation)
apps/                 Independent Android applications (implementation)
shared/               Design system, motion, icon renderer and utilities
contracts/            Versioned IPC and capability schemas
docs/specs/           Product and technical specifications
roadmap.md            Canonical project roadmap
.github/              Issue templates and CI workflows
scripts/              Repository utility scripts
```

The current repository begins as a specification-first project. Implementation directories can be added as milestones are approved.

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

**Specification stage.** No Android application or runtime is implemented yet. Requirements marked *initial target* are proposed acceptance thresholds that must be validated on real devices.


> [!IMPORTANT]
> **AI-generated code and content:** Fluid may use AI agents during development. Generated code is not automatically trusted, reviewed, tested, or accepted. Every contribution—including AI-generated changes—must be reviewed by a responsible maintainer, meet the relevant specification and security requirements, and pass the applicable tests before merge. Agents must disclose generated work and validation limits in their completion report. See [AGENTS.md](AGENTS.md).

## Project governance

- [Contributing](CONTRIBUTING.md)
- [Agent instructions](AGENTS.md)
- [Security policy](SECURITY.md)
- [Code of Conduct](CODE_OF_CONDUCT.md)
- [License — Apache 2.0](LICENSE)

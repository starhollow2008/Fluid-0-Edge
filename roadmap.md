# Fluid Roadmap

**Status:** active development. Fluid Core (Milestone 1) and Android CI (Milestone 1.5) are implemented; the remaining applications are still being built from their specifications.  
**Canonical roadmap:** this file.  
**Primary tracking:** [GitHub Issues](https://github.com/starhollow2008/Fluid/issues).

## Product direction

Fluid is a modular Android ecosystem: independent applications share Fluid Core, a coherent Niagara-inspired information architecture, Apple-inspired physical interaction, and a local-first AI runtime.

A deliberate design decision: Fluid will **not** create or distribute icon packs. Fluid Launcher will derive approximate height/depth maps from each installed application's existing 2D icon, then render a dimensional treatment from code-defined presets. See [Icon Rendering Specification](docs/specs/ICON-RENDERING.md).

## Milestone 0 — repository and architecture

- [x] Create private repository and project overview.
- [x] Write individual system specifications.
- [x] Define Fluid Core as the shared platform and capability boundary.
- [x] Define generated app icon direction (no icon packs).
- [ ] Confirm application IDs, minimum Android API, target API policy and support matrix.
- [ ] Record core package, IPC, data ownership and security decisions as ADRs.

## Milestone 1 — Fluid Core (Issue #1)

- [x] Create Gradle multi-module Android project and version catalog.
- [x] Build shared Core API and client SDK.
- [x] Implement Core Android service and Binder/AIDL boundary.
- [x] Implement app/capability registry and provider identity validation.
- [x] Implement permission and consent service with service-side enforcement.
- [x] Define versioned request, response, error and event contracts.
- [x] Implement bounded lifecycle-aware event delivery.
- [x] Implement shared settings schema and migration strategy.
- [x] Build separate sample provider and sample client.
- [x] Test permission denial, contract mismatch, Core unavailability and process death/reconnect. *(84 unit tests + on-device emulator pass: docs/testing/0001)*

**Exit condition:** separate Android packages can discover and invoke a permission-scoped capability through Core; denial is enforced by the service; clients recover from service death; CI passes.

## Milestone 1.5 — Android CI and APK artifacts (Issue #2)

- [x] Add GitHub Actions workflow for Android build validation.
- [x] Detect whether the repository has a root Gradle wrapper; the specification-only workflow ran successfully before Android scaffolding existed (run #13).
- [x] Build debug and release APK variants with the committed Gradle 9.2.1 wrapper and AGP 8.13.0.
- [x] Run available unit tests for both debug and release variants using JDK 17.
- [x] Upload generated APKs as one workflow artifact named `fluid-apks-<full-commit-sha>`.
- [x] Preserve unsigned release artifacts for CI; no signing secrets are used.
- [x] Validate the workflow on a specification-only push and an Android-project push; validate the pull-request trigger and record artifact retrieval instructions in README.

**Exit condition:** a push or pull request containing the Gradle Android project produces downloadable APK artifacts and a visible build/test result.

## Milestone 2 — Fluid Launcher

- [ ] Default-home integration and setup flow.
- [ ] Vertical favorites and alphabetical app index.
- [ ] Search for installed apps and launcher settings.
- [ ] Gesture state machine and interruptible motion primitives.
- [ ] Spaces and favorites customization.
- [ ] Source-icon acquisition and normalization.
- [ ] Height/depth map extraction and code-preset dimensional renderer.
- [ ] Async rendering, cache invalidation and original-icon fallback.
- [ ] Accessibility, reduced-motion and real-device interaction tests.

## Milestone 3 — Fluid AI foundation

- [ ] Model manifest and compatibility metadata.
- [ ] Model download/import, integrity validation and storage management.
- [ ] Inference backend interface and llama.cpp adapter.
- [ ] Runtime memory budgeting, load/unload and cancellation.
- [ ] One text-model end-to-end test on supported Android hardware.
- [ ] Capability tool execution with permission checks.
- [ ] Sessions, task history and user-controlled retention.
- [ ] Specialist model intake process for embeddings, ASR, TTS, OCR and vision.

## Milestone 4 — Fluid Keyboard

- [ ] IME lifecycle and default-keyboard setup.
- [ ] Layouts, composition, cursor control and personal dictionary.
- [ ] Baseline prediction/correction independent of generative AI.
- [ ] Streaming ASR prototype preserving profanity and informal speech.
- [ ] Privacy-safe handling of password and sensitive fields.
- [ ] Physical-device typing latency and transcription quality benchmarks.

## Milestone 5 — Fluid Capture

- [ ] CameraX capture path and capability discovery.
- [ ] Library indexing and media viewing.
- [ ] QR/barcode decode pipeline.
- [ ] Document capture, perspective correction and PDF export.
- [ ] OCR adapter and optional local semantic indexing.

## Milestone 6 — Fluid Connect

- [ ] Contacts integration and contact-centric view.
- [ ] Default dialer role and complete InCallService UI.
- [ ] Default SMS role and SMS/MMS flows.
- [ ] Dual-SIM, permission, emergency and OEM behavior testing.
- [ ] Unified communication timeline.

## Milestone 7 — Fluid Files

- [ ] Storage Access Framework integration.
- [ ] File browsing, sorting and search.
- [ ] Document preview and archive support.
- [ ] Share/open flows and integration with Capture.

## Milestone 8 — ecosystem hardening

- [ ] Multi-OEM compatibility.
- [ ] Battery, thermal and memory behavior.
- [ ] Accessibility and reduced-motion audit.
- [ ] Security review and threat-model tests.
- [ ] Backup, restore, migration and uninstall behavior.
- [ ] Release signing, reproducible build review and distribution plan.

## Global release gates

A system is not complete because its happy path works in an emulator. Each release candidate must pass:

- physical-device testing on representative Android versions/OEMs;
- process-death and service-restart recovery;
- permission-denial and permission-revocation behavior;
- accessibility, large text and reduced-motion checks;
- battery, memory and thermal profiling;
- security review of IPC and any AI-exposed capabilities;
- documented known limitations and rollback behavior.

## Issue index

- [Issue #1 — Build Fluid Core](https://github.com/starhollow2008/Fluid/issues/1)
- [Issue #2 — Add GitHub Actions Android APK builds](https://github.com/starhollow2008/Fluid/issues/2)

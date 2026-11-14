# Fluid Roadmap

Status: proposed sequencing; no implementation is claimed complete.

## Milestone 0 — decisions and scaffolding

- [ ] Confirm application IDs, minimum Android API, target API policy and support matrix.
- [ ] Create Gradle multi-module skeleton and CI.
- [ ] Define design tokens and versioned IPC contracts.
- [ ] Establish device test matrix and baseline profiling harness.

## Milestone 1 — Fluid Core (first implementation milestone)

- [ ] Shared SDK and compatibility/version negotiation.
- [ ] App/capability registry.
- [ ] Permission and consent service.
- [ ] Binder/AIDL service boundary and client library.
- [ ] Event delivery with lifecycle-aware subscriptions.
- [ ] Settings and preference contracts.
- [ ] Structured logging, diagnostics and crash isolation.
- [ ] Example provider and client apps proving cross-process calls.

## Milestone 2 — Fluid Launcher

- [ ] Default-home integration and setup flow.
- [ ] Vertical favorites and alphabetical app index.
- [ ] Search for installed apps and launcher settings.
- [ ] Gesture state machine and interruptible motion primitives.
- [ ] Spaces, favorites customization and accessibility.

## Milestone 3 — Fluid AI foundation

- [ ] Model manifest and compatibility metadata.
- [ ] Model download/import, integrity validation and storage management.
- [ ] Inference backend interface and llama.cpp adapter.
- [ ] Runtime memory budgeting, load/unload and cancellation.
- [ ] One text-model end-to-end test on supported Android hardware.
- [ ] Capability tool execution with permission checks.
- [ ] Sessions, task history and user-controlled retention.

## Milestone 4 — Fluid Keyboard

- [ ] IME lifecycle and default-keyboard setup.
- [ ] Layouts, composition, cursor control and personal dictionary.
- [ ] Baseline prediction/correction independent of generative AI.
- [ ] Streaming ASR prototype preserving profanity and informal speech.
- [ ] Privacy-safe handling of password and sensitive fields.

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

## Release gates

A system is not considered complete merely because its happy path works on an emulator. Each release candidate must pass real-device testing, process-death recovery, permission-denial behavior, reduced-motion/accessibility checks and its system-specific acceptance criteria.

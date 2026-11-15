# Issue #1 — Build Fluid Core

**Type:** Epic / foundational implementation  
**Priority:** P0 — blocks all first-party application integration  
**Status:** Ready for implementation after repository scaffolding

## Objective

Implement the first working version of Fluid Core as the shared Android platform for independent Fluid applications. Deliver the Kotlin API/client library, Android service boundary, capability registry, permission enforcement, event contracts and a sample cross-process provider/client vertical slice.

The authoritative specification is [`docs/specs/CORE.md`](../docs/specs/CORE.md). This issue scopes the initial implementation, not the entire long-term ecosystem.

## Scope

### 1. Project foundation
- [x] Create Gradle multi-module Android project and version catalog.
- [x] Establish Kotlin/AGP/Compose/NDK version pins and CI build/test workflow.
- [x] Add modules: `fluid-core-api`, `fluid-core-client`, `fluid-core-service`, `fluid-core-registry`, `fluid-core-permissions`, `fluid-core-events`, `fluid-core-settings`.
- [x] Define provisional package namespace and minimum Android API in an ADR before release.

### 2. IPC and contracts
- [x] Define versioned capability descriptor, request, response, error and event contracts.
- [x] Implement Binder/AIDL service boundary.
- [x] Add contract version negotiation and typed unsupported-version errors.
- [x] Add bounded payload rules; use content URIs/file descriptors for large data.
- [x] Add client connection lifecycle, death recipient and reconnect behavior.

### 3. Capability registry
- [x] Register first-party provider declarations.
- [x] Verify provider package identity and signing policy.
- [x] Discover capabilities by stable namespaced ID.
- [x] Track availability/health and supported contract versions.
- [x] Prevent untrusted metadata from becoming executable instructions.

### 4. Permission enforcement
- [x] Define capability scope model and policy states.
- [x] Enforce Android permission and Fluid scope checks inside the service.
- [x] Ensure the model/client cannot grant or elevate permission.
- [x] Emit redacted authorization audit events.

### 5. Event system and settings
- [x] Define typed/versioned event envelope.
- [x] Implement lifecycle-aware subscriptions and bounded delivery.
- [x] Add state reconciliation after missed events.
- [x] Define shared settings schema and migration strategy.

### 6. Reference vertical slice
- [x] Build a sample provider exposing two harmless capabilities.
- [x] Build a separate sample client that discovers and invokes them.
- [x] Demonstrate denied and allowed permission behavior.
- [x] Kill/restart Core service and verify reconnect/recovery.
- [x] Demonstrate graceful behavior when Core is not installed or unavailable.

## Non-goals for this issue

- Implementing Fluid Launcher UI.
- Implementing the full AI inference runtime or shipping model weights.
- Sharing contacts/messages/media databases across applications.
- Arbitrary shell execution or unrestricted plugin execution.
- Supporting every Android OEM/version in the first pass.

## Acceptance criteria

- [x] All Core modules build in CI.
- [x] Sample client/provider communicate across process/package boundary.
- [x] Unauthorized caller and denied-scope tests fail closed.
- [x] Contract-version mismatch does not crash either process.
- [x] Client reconnects after Core process death.
- [x] Core outage does not crash the client app.
- [x] Binder payloads stay bounded and large-content handoff uses URI/file descriptor.
- [x] Event stream is bounded and lifecycle-aware.
- [ ] Unit and instrumentation tests cover permission, compatibility and lifecycle behavior. *(Unit tests: 81 passing across permission, compatibility, lifecycle; instrumented device pass still pending.)*
- [x] Developer documentation explains how a new Fluid application registers a capability.

## Implementation notes

- Keep source-owner applications authoritative for their data.
- Keep model inference out of Core's UI/service startup path.
- Do not let capability metadata or tool output mutate permissions.
- Prefer small interfaces and explicit API versioning over a generic universal command bus.
- Add an ADR for any decision that affects package boundaries, IPC, data ownership or security.

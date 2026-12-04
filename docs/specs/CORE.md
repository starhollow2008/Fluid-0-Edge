# Fluid Core — System Specification

**Status:** Proposed architecture; first implementation target.  
**Role:** Shared platform foundation for all Fluid applications.

## 1. Purpose

Fluid Core provides shared contracts and services so independent applications can behave as one ecosystem without becoming a monolith. It owns cross-app identity/preferences, capability discovery, permission decisions, event delivery, service health and shared design-system distribution.

Fluid Core is not a requirement that every feature run in one process. It is also not a global database that every package can read and write.

## 2. Deliverables

1. `fluid-core-api`: stable Kotlin interfaces and serializable data contracts.
2. `fluid-core-service`: Android service exposing authorized platform capabilities over Binder/AIDL.
3. `fluid-core-client`: lifecycle-aware client library with version negotiation and reconnect behavior.
4. `fluid-core-registry`: app/provider registration and capability discovery.
5. `fluid-core-permissions`: capability-scoped consent, policy evaluation and audit events.
6. `fluid-core-events`: typed, versioned event envelopes and subscription management.
7. `fluid-core-settings`: shared preference schema and settings navigation contracts.
8. `fluid-design`: tokens and reusable Compose components, versioned separately where practical.

## 3. Application model

Each first-party application is a separate Android package with its own process boundaries, storage, release lifecycle and manifest permissions. Shared Kotlin modules are compile-time dependencies; they do not imply shared process memory.

Fluid Core may be delivered as an installable package/service. If the service is absent, clients must use local defaults and report unavailable capabilities rather than crash. A future migration to a privileged/system-image deployment must not be assumed in the public contract.

##  4. Capability registry

A capability declaration contains:

- globally namespaced capability ID (for example `fluid.capture.qr.decode`);
- provider package and component;
- contract version and supported input/output schema versions;
- required permission scopes;
- execution mode (`local`, `system`, `network`);
- availability and health state;
- optional user-facing label and deep-link route.

Registration must be authenticated by package identity and signing-certificate policy. Third-party providers must be explicitly enabled by the user. Capability descriptions are metadata, not executable instructions.

## 5. IPC and contract rules

- Use Binder/AIDL for typed cross-process service operations and callbacks.
- Keep payloads bounded; pass content URIs or file descriptors for large media instead of copying large byte arrays through Binder.
- Define stable, versioned request/response types. Unknown optional fields must be safely ignored; unsupported required versions must fail closed with a readable compatibility error.
- Apply caller identity checks and permission checks on the service side, not only in the client SDK.
- Avoid synchronous disk, network or inference work on Binder threads. Return job/session IDs for long-running work and stream progress through callbacks/flows.
- Include deadlines, cancellation, idempotency keys where applicable and explicit error categories.

## 6. Permission manager

Permission grants are scoped to a capability and data class, not to the AI model. Example scopes include `contacts.read`, `messages.send`, `media.read`, `files.write`, `microphone.capture` and `screen.context.read`.

Policies must support: denied, allowed for this operation, allowed while in use, and explicitly persistent grants where Android permits them. A model cannot request or elevate its own permissions. Destructive or externally visible operations must require a user gesture or confirmation policy as defined by the owning system.

### Binder identity and event authorization addendum

- Resolve every Binder UID to exactly one installed package. Shared-UID ambiguity, a mismatch between the process UID and Core's own package, or an unavailable signing fingerprint must be rejected rather than selecting an arbitrary package.
- Bind the verified caller identity to the resolved package's current signing-certificate SHA-256 fingerprint.
- The capability ID supplied to the Binder method is the authorization target. The serialized request must carry the same ID; mismatches are malformed requests and are rejected before dispatch.
- Apply the inbound serialized-byte limit before JSON parsing as well as the outbound limit before Binder encoding.
- Event subscribers' declared scopes are checked against the caller's current grants at subscription time. Publishers must label scoped event data so the event hub can deliver only to subscribers holding every required scope.

## 7. Event system

Events are versioned, typed, bounded and non-authoritative. Examples: `app.installed`, `media.created`, `contact.updated`, `model.state.changed`, `capability.availability.changed`.

- Events must not carry secrets or full message contents by default.
- Subscribers declare interest and required scope.
- Delivery must respect process lifecycle and support missed-event reconciliation through state queries.
- Avoid an unbounded global event log; retention is limited and documented.
- Events are notifications, not commands. Commands use capability APIs.

## 8. Context and shared data

Fluid Core may broker access to context, but source applications remain authoritative for their data. Context is minimized, purpose-bound and time-limited. Use opaque IDs and content URIs rather than replicating personal data into a universal cache.

No shared contact/message/media database is required for MVP. Expose search/action capabilities from the owner application instead.

## 9. Settings and identity

Core preferences include theme mode, motion preferences, installed model policy, privacy defaults, enabled integrations and app-specific deep links. Application-specific settings remain owned by their applications. Core's own user-facing UI may expose explicit, package-scoped navigation into an installed application's settings surface, but it must not mirror or directly read/write that application's private settings or personal data. Schema migrations must preserve user values and support rollback-safe defaults.

## 10. Reliability and observability

- Clients must reconnect after service process death.
- Core process failure must not crash dependent application UIs.
- Use structured logs with sensitive values redacted.
- Provide capability health diagnostics without exposing personal content.
- Use bounded queues, backpressure and cancellation.

## 11. Non-goals

- Replacing Android's package manager, permission controller or role system.
- Providing unrestricted cross-app database access.
- Executing arbitrary shell commands as a general capability.
- Making AI mandatory for ordinary application behavior.

## 12. MVP acceptance criteria

- [ ] Core API and service build as Android modules/packages.
- [ ] A sample provider registers at least two capabilities.
- [ ] A separate sample client discovers and invokes them through Binder/AIDL.
- [ ] Core verifies caller identity and enforces a denied/allowed permission test.
- [ ] Contract version mismatch returns a typed error instead of crashing.
- [ ] Large payload handoff uses URI/file descriptor rather than oversized Binder data.
- [ ] Client reconnects after Core process termination.
- [ ] Core unavailable state is handled gracefully by the client.
- [ ] Event subscription is lifecycle-aware and bounded.
- [ ] Unit and instrumentation tests cover authorization, lifecycle and compatibility.

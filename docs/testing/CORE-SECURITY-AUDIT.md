# Fluid Core IPC and provider trust audit

**Status:** Code-level audit performed; automated CI evidence is pending for this change.  
**Scope:** GitHub issue [#78](https://github.com/starhollow2008/Fluid/issues/78), against the Core Binder service, wire codec, permission enforcer, event hub, provider registry trust adapter and their tests.  
**Baseline:** Core and Android build foundations from issues #1, #2, #4.  
**Method:** Source inspection, threat-path tracing and targeted regression tests. No physical Android device or external malicious application was used during this audit.

## Findings and remediation

| ID | Severity | Boundary | Finding / reproduction | Remediation in this change |
|---|---|---|---|---|
| CORE-SEC-01 | High | Capability invocation | The Binder method authorized the descriptor resolved from its `capabilityId` argument, but the decoded `CapabilityRequest` carried a second capability ID. The dispatcher selected its implementation from the request ID. A caller could authorize one descriptor and submit another ID in the serialized body; the dispatcher did not assert equality. | The service now rejects mismatched IDs with `request.capability.mismatch` after decoding and before dispatch. A focused guard test covers both the matching and substitution cases. |
| CORE-SEC-02 | High | Binder caller identity | The verifier selected `getPackagesForUid(uid).firstOrNull()` and considered any package on the Core process UID to be Core itself. Shared-UID package mappings are ambiguous and must not be resolved by array order. | Identity resolution now requires exactly one package, checks that the process UID maps to Core's own package, and binds the resulting identity to a single SHA-256 signing certificate. Ambiguous, missing, malformed and inconsistent mappings fail closed. |
| CORE-SEC-03 | High | Third-party provider trust | The registry stored a third-party certificate pin at explicit enablement, but the service's `expectedFingerprint` path did not read that persisted pin. In debug mode it could instead compare the installed package against its current certificate, which would accept a replacement signing identity rather than enforce the original pin. The registration path also reported success without confirming that an available capability was actually registered. | Enabled third-party providers now require a persisted valid SHA-256 pin. The currently installed certificate is never used as its own expected value; the first pin is immutable on re-enable, and registry registration reports success only when at least one capability is verified and available. Disabled, unpinned or malformed entries are not trusted. First-party release pins remain separate and fail closed when absent. |
| CORE-SEC-04 | Medium | Binder wire payload | Outbound JSON encodings were size-bounded, but inbound `decodeRequest`, `decodeResult`, `decodeStatus` and `decodeEvent` parsing had no equivalent byte limit. Unknown optional fields were ignored, so an oversized unknown field could still be parsed. | The common inbound decoder checks the UTF-8 byte length against `PayloadLimits.MAX_BINDER_PAYLOAD_BYTES` before JSON parsing, and outbound encoding now applies the same byte-based bound. Regression tests cover oversized ASCII and multi-byte UTF-8 payloads in both directions. |
| CORE-SEC-05 | Medium | Event subscriptions | The AIDL caller supplied `requiredScopesJoined`; the service accepted that list without checking current grants, and `EventHub` never consulted `EventFilter.requiredScopes` while delivering events. | Subscription scopes are now checked using the same service-side Android/Fluid scope policy. Subscription type count, type syntax/length, scope count and input length are bounded before filter allocation. Publishers can label the scopes carried by an event; the hub delivers it only to filters containing every required scope. Tests cover missing/complete scope sets and filter cardinality. |
| CORE-SEC-06 | Medium / release gate | Platform permission enforcement | `ServicePermissionStore.androidPermissionFor` returned `null` for every scope, so the generic enforcer's Android-permission check was never activated for the standard contacts, SMS or microphone scopes. | Contacts, SMS and microphone scopes now map to `READ_CONTACTS`, `SEND_SMS` and `RECORD_AUDIO`, respectively; the enforcer re-queries PackageManager on each invocation. Media/files/screen-context are deliberately not mapped to broad package permissions: their data owners must validate Photo Picker/content-URI grants, SAF grants or MediaProjection consent for the actual operation before those capabilities are shipped. |

## Trust boundaries

1. **Binder transport:** The caller's UID is obtained from the active Binder transaction. PackageManager must resolve it to exactly one package; the service does not accept a package name or identity supplied in request JSON.
2. **Caller signing identity:** The caller package's current signing certificate is fingerprinted and bound to the resolved identity. This establishes the identity facts used by service-side policy; it does not imply that every third-party caller is a trusted first-party app.
3. **Provider identity:** The registry independently checks a provider's installed package certificate against either a first-party build-time pin or a persisted user-approved third-party pin. Provider metadata remains untrusted input.
4. **Capability authorization:** The Binder target ID selects the descriptor. Its service-owned scopes, the caller's current Android permission state, Fluid grant state and third-party enablement are checked before dispatch. The body cannot substitute a different target.
5. **Event delivery:** Subscription scope declarations are verified at subscription time. An event carrying scoped data must be published with those scopes so the hub can filter each subscriber. Existing authorization audit events carry only redacted stable codes and are unscoped.
6. **Large data:** Serialized Binder messages remain bounded; larger payloads must continue to use scoped content URIs or file descriptors. Possessing a URI does not itself grant access: the content owner must validate the actual URI permission.

## Regression coverage added

- Inbound oversized wire payloads: ASCII and multi-byte UTF-8.
- Binder identity: external unique package, genuine Core self-call, shared-UID ambiguity, missing package resolution, mismatched self UID/package, and absent/invalid signer fingerprint.
- Capability invocation: matching request ID accepted; substituted request ID rejected.
- Third-party pins: enabled+persisted pin accepted; disabled/unpinned/malformed pin rejected; replacement certificate does not change the expected pin.
- Scope revocation: changing a persistent Fluid grant to DENIED blocks the next invocation.
- Android permission revocation: permission is checked again on the next invocation even if the Fluid grant remains persistent.
- Event filtering: scoped events are not delivered to subscribers lacking every required scope; unscoped events remain usable without an additional grant.
- Android permission mapping: contacts, SMS and microphone mappings are explicit; URI/SAF/MediaProjection flows do not receive broad package-wide substitutes.

## Remaining limits and release blockers

- The tests exercise pure identity resolution and an injected OS-permission decision path. They do not prove that every OEM's PackageManager and signing APIs behave identically for shared-UID or multi-signer legacy packages. The runtime verifier rejects ambiguous multi-package UIDs and multi-signer packages rather than guessing.
- This audit does not establish the physical-device behavior of revocation, process death, role/permission UI or third-party package replacement. Those still need device-level verification before release.
- The current release configuration contains no production first-party certificate pins. Release provider trust therefore remains deny-all until maintainers configure and verify the actual release fingerprints through a reviewed change.
- A third-party provider must be explicitly enabled and pinned before registration. The product's enablement UI and durable revocation/uninstall cleanup need end-to-end instrumentation before third-party providers are declared production-ready.
- URI/SAF/MediaProjection scopes need enforcement by the owner of the underlying data at each open/use operation. The new package-permission mapping intentionally does not claim to implement those grants.
- Audit-event subscriptions currently expose only redacted stable codes. Any future event carrying personal or sensitive data must set its required scopes at the publisher call site; omitting that label would bypass the EventHub's scope filter.

## Validation record

No test command has yet been run locally in this connector-driven change. The PR's CI must run the targeted modules and the full repository debug/release build, unit tests, emulator smoke tests and artifact reporter before merge. No physical-device test is claimed.

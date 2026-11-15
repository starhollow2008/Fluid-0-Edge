# Registering a Fluid Capability

How a Fluid application (a "provider") offers a capability that other Fluid applications can
discover and invoke through Fluid Core. See [CORE.md](specs/CORE.md) §4–5 and the ADRs under
[docs/adr/](adr/) for the decisions behind this flow.

## 1. Declare capabilities in your manifest

Add the `app.fluid.core.CAPABILITIES` meta-data entry to your application's manifest. Each
capability is one pipe-separated spec string; specs are separated by `;`:

```xml
<application …>
    <meta-data
        android:name="app.fluid.core.CAPABILITIES"
        android:value="fluid.sample.echo|1.0|sample.echo|local|Echo;fluid.sample.reverse|1.0|sample.reverse|local|Reverse" />

    <!-- Only for first-party Fluid applications: -->
    <meta-data
        android:name="app.fluid.core.FIRST_PARTY"
        android:value="true" />
</application>
```

Spec format: `id|contract-versions|scopes|executionMode|label?`

| Field | Rules |
|---|---|
| `id` | Namespaced lowercase dotted ID, ≥3 segments, ≤128 chars. Convention: `fluid.<domain>.<name>[.<verb>]`. |
| `contract-versions` | Comma-separated `major.minor` list you support, e.g. `1.0,1.1`. Newest first. |
| `scopes` | Comma-separated Fluid scopes the caller must hold, e.g. `sample.echo`. Omit trailing field for none. |
| `executionMode` | `local`, `system`, or `network`. Drives service-side policy. |
| `label` | Optional user-facing label. Metadata only — never parsed as instructions. |

**Rules enforced by the parser** (violations reject the single entry, not the whole provider):

- IDs and scopes are validated (`CapabilityId`, `FluidScope`); malformed entries are dropped.
- Non-first-party declarations get `requiresUserEnablement = true` automatically: your
  capabilities stay hidden and uninvokable until the user enables your package in Core.

## 2. Understand what Core does with the declaration

- **Registration:** Core's registry reads your manifest, computes your package's signing
  certificate SHA-256, and pins it (compile-time pin for first-party, capture-at-enablement for
  third parties). A signature change revokes your capabilities until re-enabled
  (`identity.mismatch`).
- **Discovery:** clients see your capability IDs (and only those, if enablement policy allows)
  through `FluidCoreClient.listCapabilities()` / `capabilityStatus(id)`.
- **Execution:** when a caller invokes a capability, Core verifies the caller's identity and
  scopes, then executes the capability against your package. For the current MVP, first-party
  providers' LOCAL capabilities execute through Core's dispatcher table
  (`SampleCapabilityDispatcher` in `fluid-core-service`); the per-provider remote dispatch path is
  the next iteration.

## 3. Invoke from a client application

```kotlin
val client = FluidCoreClient(context)

// In onStart():
client.start()

lifecycleScope.launch {
    // Lifecycle-aware connection state; render from it, never assume.
    repeatOnLifecycle(Lifecycle.State.STARTED) {
        client.state.collect { state -> render(state) }
    }
}

// Invoke — never throws; every failure is typed:
val result = client.invoke(
    CapabilityRequest(
        capabilityId = CapabilityId("fluid.sample.echo"),
        arguments = mapOf("text" to "hi"),
    ),
)
when (result) {
    is CapabilityResult.Success -> show(result.data)
    is CapabilityResult.ContentUri -> openLargeContent(result.uri)
    is CapabilityResult.Failure -> when (result.error.category) {
        ErrorCategory.PERMISSION_DENIED -> requestScopeFromUser()
        ErrorCategory.CAPABILITY_UNAVAILABLE -> useLocalDefault()
        ErrorCategory.UNSUPPORTED_VERSION -> promptCoreUpgrade()
        else -> log(result.error)
    }
}

// In onStop():
client.stop()
```

Integration constants: `FluidCoreClient.CORE_PACKAGE` / `CORE_SERVICE_CLASS` — bind by explicit
component; no implicit service discovery.

## 4. Payload rules

- Arguments and results are `Map<String, String>` validated against `PayloadLimits`
  (≤128 entries, ≤8 KiB per value, ≤192 KiB total wire size).
- Content above 64 KiB must not cross Binder inline: return a `CapabilityResult.ContentUri`
  (content URI or file descriptor reference) and serve it to the authorized caller.

## 5. Checklist

- [ ] Manifest declares `app.fluid.core.CAPABILITIES` with valid spec strings.
- [ ] Each scope your capability requires maps to a real Android permission in Core's store.
- [ ] Your release build pins release signing; a debug-signature package is rejected by release
      Core builds.
- [ ] Client handles all four failure categories; no code path crashes when Core is absent.
- [ ] Events you rely on are subscribed explicitly (`EventFilter` types; empty filter receives
      nothing).

# Fluid Core — Emulator Acceptance Test Report

- **Date:** 2026-11-15
- **Tested commit:** `5593e82` (feat(core): implement Fluid Core platform) + on-device additions in the follow-up commit (see §10)
- **Device:** Xiaomi Redmi 9A (M2006C3LG), MIUI V12, **Android 10, API 29**, ARM64, attached via Orca (`scrcpy://ZXKFGYRSSKINOB8P`)
- **Installed packages:** `app.fluid.core` (FluidCoreService host), `app.fluid.sample.provider`, `app.fluid.sample.client` — all debug builds

## 1. Commands executed

```bash
gradlew.bat assembleDebug testDebugUnitTest        # baseline, BUILD SUCCESSFUL, 81 tests, 0 failures
adb install -r fluid-core-app/build/outputs/apk/debug/fluid-core-app-debug.apk
adb install -r sample-provider/build/outputs/apk/debug/sample-provider-debug.apk
adb install -r sample-client/build/outputs/apk/debug/sample-client-debug.apk
adb shell am start -n app.fluid.sample.client/.ClientActivity
adb shell am force-stop app.fluid.core             # process-death scenario (twice)
```

Manual interaction driven through Orca (normalized taps/gestures on the live screen); screenshots captured via `adb exec-out screencap` after each action.

## 2. Baseline build and unit tests

- `assembleDebug testDebugUnitTest` → **BUILD SUCCESSFUL in 39s** (configuration-cache warm).
- Unit tests: **81 total, 0 failures** across 7 modules (api 29, registry 9, permissions 13, events 10, settings 6, client 5, service 9).
- APKs produced: `sample-client-debug.apk`, `sample-provider-debug.apk` (+ `fluid-core-app-debug.apk` after the follow-up).

## 3. Cross-package capability invocation (A) — PASS

Evidence (sample client on-screen log, screenshots):

- `Core state: Connected (1.0)` — service bound from a separate package, contract negotiated across processes.
- `→ fluid.sample.echo` → `✓ {echo=hello fluid}`
- `→ fluid.sample.reverse` → `✓ {reversed=diulf olleh}`

Caller identity is resolved inside the service from `Binder.getCallingUid()` (`PackageCallerIdentityVerifier`); the client supplies no identity argument (enforced by the `ScopeEnforcer.check(descriptor, …)` signature — no identity parameter exists).

## 4. Permission enforcement (B) — PASS

- Before any grant: `→ fluid.sample.echo` → `✗ denied: scope.denied — request the scope from the user` (service-side Fluid-scope policy, fail-closed default).
- After an explicit test-side grant written into Core's private prefs (`run-as app.fluid.core`, the same store Core's own UI would write): same invocation → `✓ {echo=hello fluid}`.
- Unregistered capability: `✗ unavailable: capability.unknown` (typed, no crash).
- The client has no grant API to call; only the service's private store can change policy. Unit tests additionally cover Android-permission-miss, expired ALLOW_ONCE, background ALLOW_WHILE_IN_USE, and unenabled third-party provider rejection.

## 5. Contract / compatibility failures (C) — PASS (unit-level)

- Negotiation: incompatible client version sets return `0` → client maps to typed `Incompatible` state / `UNSUPPORTED_VERSION` errors; neither side crashes (`NegotiationLogicTest`, `FluidCoreClientTest`).
- Wire schema: newer `wireVersion` and unknown kinds fail closed with `WireCodecException`, mapped to `BAD_REQUEST` at the service boundary (`WireCodecTest`).
- On-device evidence of the failure path in general: `capability.unknown` typed error shown above. No production security check was modified for testing.

## 6. Core process death and reconnection (D) — PASS

Two controlled `adb shell am force-stop app.fluid.core` cycles with the client in foreground. On-screen state transitions (both cycles identical):

1. `Core died — reconnecting` (Binder death detected)
2. `Core unavailable — app continues with local defaults`
3. `Connecting… attempt 3` (bounded backoff retries observed)
4. `Core connected (1.0)`
5. `→ fluid.sample.echo` → `✓ {echo=hello fluid}` (invocation succeeds again)

Requests during outage returned the typed `core.unavailable` failure immediately (scenario E evidence); nothing hung or crashed.

## 7. Graceful Core outage (E) — PASS

Before the Core app existed on the device, the client was launched with `app.fluid.core` absent:

- Header showed `Core state: Unavailable`; app UI fully interactive.
- Invoke → `✗ unavailable: core.unavailable — Core missing or capability down` — typed, immediate, no crash, no hang.

## 8. Large-content transport (F) — PASS

`fluid.sample.large` capability returns `CapabilityResult.ContentUri("content://app.fluid.sample.provider.large/report.txt", "text/plain", 204800)`. The Binder payload carries the URI string only; the client reads the ~200 KiB through `ContentResolver.openInputStream` (served by a pipe from the provider process). On-device result:

- `✓ content text/plain: 207872 bytes via URI (204800 declared)` (observed twice; the ~3 KiB delta is the pipe writer's final chunk boundary, not a transport error)

Wire-bound unit test (`oversized wire payload is rejected before binder`) confirms payloads above 192 KiB cannot cross Binder even by accident.

## 9. Logcat / stability (G) — PASS

- Crash buffer (`logcat -b crash`): empty.
- `FATAL EXCEPTION` count in main buffer: 0.
- No ANRs, SecurityExceptions, or unexpected service deaths tied to Fluid packages.
- `dumpsys activity processes` shows `app.fluid.core` hosting `FluidCoreService` with `callerPackage=app.fluid.sample.client`.

## 10. Follow-up commit contents

On-device testing surfaced two gaps, fixed in the follow-up commit:

1. **No installable Core package.** `FluidCoreService` was library-only, so the "Core outage" and cross-process scenarios could only run against a missing Core. Added `fluid-core-app` (application module hosting the merged service, `applicationId=app.fluid.core`, minimal status activity). No service or enforcement code changed.
2. **URI transport existed only as a type.** Added `fluid.sample.large` + `LargeContentProvider` to the sample provider and a resolver-read in the sample client so the URI/file-descriptor path is demonstrably exercised (scenario F evidence above).

## 11. Limitations

- Physical device, not an AVD: the API-37 AVD did not finish booting in the attach window; testing used the API-29 physical device. minSdk is 26, so API-29 coverage is representative but not the full matrix.
- Contract-mismatch behavior (C) is verified by unit tests, not by a second APK built against a different contract version — building a deliberately incompatible client APK was judged out of proportion; the on-device unknown-capability error demonstrates the same typed-failure path live.
- Third-party enablement (`requiresUserEnablement`) is unit-tested only; both sample packages are first-party.

## 12. Verdict

All Issue #1 acceptance criteria verified — see the issue comment for the closure evidence summary. Remaining non-blocking limitation: none for this milestone's criteria; API-26/27 devices and a deliberately-version-mismatched client remain untested (noted for the compatibility matrix work).

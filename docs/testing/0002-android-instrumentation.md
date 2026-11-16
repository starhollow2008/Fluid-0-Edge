# Fluid Android instrumentation verification

## Purpose

This is separate from the external ADB/UIAutomator gallery smoke script. It runs the Sample Client's Android instrumentation APK with AndroidX Test and UI Automator 2.4 against a clean API 35 emulator.

## Tested boundary

Before test execution, CI installs the Fluid Core host and Sample Provider debug APKs. Gradle installs the Sample Client test target and its instrumentation APK. Tests start the actual Client app and observe the cross-package Binder connection and typed results through the accessibility tree.

Current assertions:

- The client reaches the connected state with Fluid Core installed and running.
- A call to `fluid.sample.echo` is rejected with the default `scope.denied` result. This proves that provider installation/identity does not silently grant the client an unapproved capability scope.
- An unregistered capability returns the typed `capability.unknown` failure.
- When the Core package is disabled on the disposable emulator, the client settles at `Unavailable` and keeps its local UI available. The test re-enables Core in a `finally` block; it does not modify app data, grants or production policy.

No test changes production grants or bypasses certificate trust. Each CI run uses a new emulator instance and debug APKs.

## Run locally

Build the app and tests:

```bash
./gradlew assembleDebug assembleDebugAndroidTest testDebugUnitTest testReleaseUnitTest
```

Start an API 35 emulator, then run:

```bash
bash scripts/ci/run_emulator_verification.sh
```

The script installs Core and Provider, runs `:sample-client:connectedDebugAndroidTest`, then runs the existing Gallery capture. If instrumentation fails, it still attempts to capture the Gallery, UI hierarchy, screenshot and logcat before returning a failing exit code.

## Evidence and limitations

JUnit XML is uploaded with both JVM and instrumentation results. The consolidated CI report counts instrumentation XML independently and fails closed when no instrumentation tests were executed or any instrumentation failure/error is present. Gallery artifacts include screenshots and UI hierarchy. The emulator run does not certify camera hardware, telecom/SMS roles, IME latency, OEM behavior, physical touch feel, battery or thermal behavior.

Large-content transport is exercised separately from the Fluid capability grant: the instrumentation target opens the provider's exported report URI using a read-only ParcelFileDescriptor and streams the generated payload to EOF. This verifies the cross-process URI/file-descriptor path without creating an implicit Fluid permission grant.

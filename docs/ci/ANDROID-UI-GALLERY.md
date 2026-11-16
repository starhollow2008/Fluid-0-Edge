# Android emulator UI Gallery

The **Android APK builds** workflow boots an Android 35 / Google APIs / x86_64 Pixel 7 emulator for every push to `main` and pull request.

The current gallery captures:
- Fluid Core status screen.
- Fluid Sample Provider capability registration screen.
- Fluid Sample Client connected screen.
- Fluid Sample Client after invoking `fluid.sample.echo`.

The echo path is exercised through the app's UI and the real Binder boundary. A successful echo response or the expected service-side permission denial counts as a handled invocation; a Core-unavailable state, missing result or app crash fails the smoke run.

## Artifact

Download `fluid-ui-gallery-<full-commit-sha>` from the Android APK builds run. Open `index.html` locally to browse screenshots. The artifact also contains:
- PNG screenshots;
- UIAutomator XML hierarchy dumps for each captured screen;
- `gallery.json` and `test-results.json` with commit/device/API metadata;
- the Android crash buffer captured by the script.

The gallery artifact is retained for 14 days. It is uploaded with `if: always()`, so evidence already captured remains available if a later UI assertion fails.

## Run locally

Build and installable APKs first:

```bash
./gradlew assembleDebug assembleRelease testDebugUnitTest testReleaseUnitTest
```

Boot an emulator or connect a test device with USB debugging, then run:

```bash
python3 scripts/ci/capture_ui_gallery.py
```

The script installs the debug APKs, launches activities using Android's launcher intent, checks the foreground package and visible UI text, invokes the sample echo button using UIAutomator-provided bounds, and writes the gallery to `artifacts/ui-gallery/`.

It uses only the Python standard library and `adb`. Waits are bounded. Do not commit generated gallery output or screenshots.

## What this does not prove

Emulator screenshots are useful for app launch, UI state, layout and integration smoke coverage. They do not prove camera hardware behavior, real telephony/SMS role behavior, IME typing latency, physical touch feel, OEM compatibility, battery/thermal performance or release signing. Those require separate device-specific tests and evidence.

## Extending the gallery

Add a launchable app entry to `scripts/ci/ui-gallery-apps.json` with its Gradle module, application ID, screen name and stable expected text. Add interaction flows to the `flows` array when the UI has a deterministic, safe smoke action. Use resource IDs or UIAutomator text/bounds rather than hard-coded coordinates.

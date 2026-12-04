#!/usr/bin/env bash
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

ARTIFACT_DIR="$ROOT/artifacts/ui-gallery"
CORE_APK="$ROOT/fluid-core-app/build/outputs/apk/debug/fluid-core-app-debug.apk"
KEYBOARD_APK="$ROOT/fluid-keyboard-app/build/outputs/apk/debug/fluid-keyboard-app-debug.apk"
PROVIDER_APK="$ROOT/sample-provider/build/outputs/apk/debug/sample-provider-debug.apk"
mkdir -p "$ARTIFACT_DIR"

instrumentation_status=0
gallery_status=0

timeout 45 adb wait-for-device

if [[ ! -s "$KEYBOARD_APK" ]]; then
  echo "Missing Keyboard debug APK: $KEYBOARD_APK" >&2
  instrumentation_status=1
elif ! timeout 90 adb install -r "$KEYBOARD_APK"; then
  echo "Could not install Fluid Keyboard debug APK." >&2
  instrumentation_status=1
fi

if [[ ! -s "$CORE_APK" ]]; then
  echo "Missing Core debug APK: $CORE_APK" >&2
  instrumentation_status=1
elif ! timeout 90 adb install -r "$CORE_APK"; then
  echo "Could not install Fluid Core debug APK." >&2
  instrumentation_status=1
fi

if [[ ! -s "$PROVIDER_APK" ]]; then
  echo "Missing Sample Provider debug APK: $PROVIDER_APK" >&2
  instrumentation_status=1
elif ! timeout 90 adb install -r "$PROVIDER_APK"; then
  echo "Could not install Sample Provider debug APK." >&2
  instrumentation_status=1
fi

# The emulator HOME process can enter an ANR while headless UI tests launch many activities.
# Fluid tests launch their own Activities explicitly; stop the stock launcher so its ANR dialog
# cannot cover the UI Gallery or instrumentation surfaces.
adb shell am force-stop com.android.launcher3 >/dev/null 2>&1 || true
adb shell am force-stop com.google.android.apps.nexuslauncher >/dev/null 2>&1 || true

if python3 scripts/ci/capture_ui_gallery.py; then
  gallery_status=0
else
  gallery_status=$?
fi

# Gallery grants CAMERA to exercise the live preview. Reset it before the test runner starts;
# changing a runtime permission from inside the target instrumentation UID kills that process.
if adb shell pm revoke --user 0 app.fluid.capture android.permission.CAMERA; then
  echo "Reset Capture CAMERA permission to denied before instrumentation."
else
  echo "Could not revoke Capture CAMERA permission before instrumentation." >&2
  adb shell dumpsys package app.fluid.capture | grep -A 8 -B 3 "android.permission.CAMERA" || true
  instrumentation_status=1
fi


if [[ "$instrumentation_status" -eq 0 ]]; then
  if timeout 1800 ./gradlew --no-daemon --stacktrace \
    :fluid-core-app:connectedDebugAndroidTest \
    :sample-client:connectedDebugAndroidTest \
    :fluid-launcher-app:connectedDebugAndroidTest \
    :fluid-keyboard-app:connectedDebugAndroidTest \
    :fluid-capture-app:connectedDebugAndroidTest; then
    echo "Core navigation, Sample Client, Launcher, Keyboard and Capture Android instrumentation tests passed."
  else
    instrumentation_status=$?
    echo "Android instrumentation tests failed with exit code $instrumentation_status." >&2
  fi
fi

if [[ "$instrumentation_status" -ne 0 ]]; then
  adb shell uiautomator dump --compressed /sdcard/fluid-instrumentation-failure.xml >/dev/null 2>&1 || true
  adb pull /sdcard/fluid-instrumentation-failure.xml "$ARTIFACT_DIR/instrumentation-failure.xml" >/dev/null 2>&1 || true
  adb exec-out screencap -p > "$ARTIFACT_DIR/instrumentation-failure.png" 2>/dev/null || true
fi

adb logcat -d -t 1500 -v time > "$ARTIFACT_DIR/emulator-logcat.txt" 2>&1 || true

if [[ "$instrumentation_status" -ne 0 ]]; then
  exit "$instrumentation_status"
fi
exit "$gallery_status"

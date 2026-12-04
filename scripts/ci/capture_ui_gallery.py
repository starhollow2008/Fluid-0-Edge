#!/usr/bin/env python3
"""Install, smoke-test and screenshot Fluid's current Android app surfaces.

This script uses only the Python standard library and adb. It can run locally
against a booted emulator/device or inside android-emulator-runner on GitHub Actions.
"""

from __future__ import annotations

import html
import json
import os
import re
import subprocess
import sys
import time
import traceback
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
CONFIG_PATH = ROOT / "scripts/ci/ui-gallery-apps.json"
OUTPUT = ROOT / "artifacts/ui-gallery"
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


class SmokeFailure(RuntimeError):
    pass


def adb(*args: str, timeout: int = 45, check: bool = True) -> subprocess.CompletedProcess[bytes]:
    result = subprocess.run(
        ["adb", *args],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        timeout=timeout,
        check=False,
    )
    if check and result.returncode != 0:
        detail = result.stdout.decode("utf-8", errors="replace")
        raise SmokeFailure(f"adb {' '.join(args)} failed ({result.returncode}): {detail}")
    return result


def adb_text(*args: str, timeout: int = 45, check: bool = True) -> str:
    result = adb(*args, timeout=timeout, check=check)
    return result.stdout.decode("utf-8", errors="replace")


def wait_for_boot() -> None:
    adb("wait-for-device", timeout=120)
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        if adb_text("shell", "getprop", "sys.boot_completed", timeout=10).strip() == "1":
            return
        time.sleep(1)
    raise SmokeFailure("Android emulator did not report sys.boot_completed=1 within 45 seconds")


def collect_ui(package: str, destination: Path) -> tuple[ET.Element, list[str]]:
    remote = "/sdcard/fluid-ui-gallery-window.xml"
    adb("shell", "uiautomator", "dump", "--compressed", remote, timeout=30)
    destination.parent.mkdir(parents=True, exist_ok=True)
    adb("pull", remote, str(destination), timeout=30)
    try:
        root = ET.parse(destination).getroot()
    except ET.ParseError as exc:
        raise SmokeFailure(f"Could not parse UIAutomator hierarchy for {package}: {exc}") from exc
    values: list[str] = []
    for node in root.iter("node"):
        for attr in ("text", "content-desc"):
            value = node.attrib.get(attr, "").strip()
            if value:
                values.append(value)
    return root, values


def wait_for_text(
    package: str,
    text: str,
    hierarchy_path: Path,
    timeout_seconds: int = 15,
) -> tuple[ET.Element, list[str]]:
    deadline = time.monotonic() + timeout_seconds
    last_values: list[str] = []
    last_error: str | None = None
    while time.monotonic() < deadline:
        try:
            root, values = collect_ui(package, hierarchy_path)
            last_values = values
            if any(text.casefold() in value.casefold() for value in values):
                return root, values
        except Exception as exc:  # keep polling bounded while the activity draws
            last_error = str(exc)
        time.sleep(1)
    detail = " | ".join(last_values[-30:])
    if last_error:
        detail += f" | last hierarchy error: {last_error}"
    raise SmokeFailure(f"Timed out waiting for {package} to show {text!r}. UI: {detail}")


def wait_for_any_text(
    package: str,
    texts: list[str],
    hierarchy_path: Path,
    timeout_seconds: int = 20,
) -> tuple[ET.Element, list[str]]:
    """Wait for one of several expected device-dependent UI states."""
    deadline = time.monotonic() + timeout_seconds
    last_values: list[str] = []
    last_error: str | None = None
    while time.monotonic() < deadline:
        try:
            root, values = collect_ui(package, hierarchy_path)
            last_values = values
            if any(
                expected.casefold() in value.casefold()
                for expected in texts
                for value in values
            ):
                return root, values
        except Exception as exc:
            last_error = str(exc)
        time.sleep(1)
    detail = " | ".join(last_values[-30:])
    if last_error:
        detail += f" | last hierarchy error: {last_error}"
    raise SmokeFailure(
        f"Timed out waiting for {package} to show any of {texts!r}. UI: {detail}"
    )


def launch(package: str, label: str) -> None:
    adb(
        "shell", "monkey", "-p", package,
        "-c", "android.intent.category.LAUNCHER", "1",
        timeout=20,
    )
    deadline = time.monotonic() + 15
    last_focus_lines: list[str] = []
    while time.monotonic() < deadline:
        # Android 15 no longer consistently prints mCurrentFocus in
        # "dumpsys window windows". ActivityTaskManager's resumed activity
        # is the more stable foreground signal across Android releases.
        activity_dump = adb_text(
            "shell", "dumpsys", "activity", "activities", timeout=15, check=False
        )
        top_dump = adb_text(
            "shell", "dumpsys", "activity", "top", timeout=15, check=False
        )
        focus_lines = [
            line.strip()
            for line in (activity_dump + "\\n" + top_dump).splitlines()
            if re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)", line)
        ]
        last_focus_lines = focus_lines or [
            line.strip()
            for line in (activity_dump + "\\n" + top_dump).splitlines()
            if package in line or "Resumed" in line or "top-resumed" in line.lower()
        ][-12:]
        if any(package in line for line in focus_lines):
            return
        time.sleep(0.5)
    raise SmokeFailure(
        f"{label} did not become the resumed activity. "
        f"ActivityManager focus output: {' | '.join(last_focus_lines) or 'no resumed-activity line found'}"
    )


def capture_png(destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    image = adb("exec-out", "screencap", "-p", timeout=30).stdout
    if not image.startswith(PNG_SIGNATURE):
        raise SmokeFailure(f"Screenshot was not a PNG: {destination}")
    destination.write_bytes(image)


def find_node_bounds(root: ET.Element, label: str) -> tuple[int, int]:
    for node in root.iter("node"):
        text = node.attrib.get("text", "")
        description = node.attrib.get("content-desc", "")
        if label.casefold() not in (text + " " + description).casefold():
            continue
        bounds = node.attrib.get("bounds", "")
        match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", bounds)
        if match:
            left, top, right, bottom = map(int, match.groups())
            return (left + right) // 2, (top + bottom) // 2
    raise SmokeFailure(f"Could not find a UIAutomator node for {label!r}")


def write_gallery(results: list[dict[str, Any]], metadata: dict[str, Any]) -> None:
    OUTPUT.mkdir(parents=True, exist_ok=True)
    (OUTPUT / "gallery.json").write_text(
        json.dumps({"metadata": metadata, "results": results}, indent=2),
        encoding="utf-8",
    )
    cards: list[str] = []
    for result in results:
        screenshot = result.get("screenshot")
        if screenshot:
            preview = (
                f'<a href="{html.escape(screenshot)}"><img loading="lazy" '
                f'src="{html.escape(screenshot)}" alt="{html.escape(result["title"])}"></a>'
            )
        else:
            preview = '<div class="missing">No screenshot captured</div>'
        hierarchy = result.get("hierarchy")
        hierarchy_link = (
            f'<a href="{html.escape(hierarchy)}">UI hierarchy XML</a>'
            if hierarchy else "<span>UI hierarchy unavailable</span>"
        )
        status = result.get("status", "unknown")
        cards.append(
            f'<article class="card"><div class="card-head"><h2>{html.escape(result["title"])}</h2>'
            f'<span class="status {html.escape(status)}">{html.escape(status.upper())}</span></div>'
            f'{preview}<p>{html.escape(result.get("detail", ""))}</p>{hierarchy_link}</article>'
        )

    device = html.escape(metadata.get("device", "unknown"))
    api = html.escape(str(metadata.get("android_api", "unknown")))
    commit = html.escape(metadata.get("commit", "local"))
    created = html.escape(metadata.get("created_utc", "unknown"))
    page = f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Fluid UI Gallery — {commit[:12]}</title>
<style>
:root{{color-scheme:dark;background:#101318;color:#edf0f5;font:15px/1.5 system-ui,sans-serif}}
body{{margin:0;padding:28px;max-width:1440px;margin-inline:auto}}
header{{margin-bottom:24px}}h1{{font-size:28px;margin:0 0 8px}}.meta{{color:#aab4c2;font-size:13px}}
.grid{{display:grid;grid-template-columns:repeat(auto-fit,minmax(300px,1fr));gap:18px}}
.card{{background:#1a2029;border:1px solid #303947;border-radius:14px;padding:14px;min-width:0}}
.card-head{{display:flex;align-items:center;justify-content:space-between;gap:8px}}
h2{{font-size:17px;margin:0 0 12px}}.status{{font-size:11px;font-weight:700;letter-spacing:.08em}}
.status.passed{{color:#6ee7b7}}.status.failed{{color:#fca5a5}}
img{{display:block;width:100%;height:auto;border-radius:8px;background:#0b0e12}}
p{{color:#c5ceda;overflow-wrap:anywhere}}a{{color:#93c5fd}}.missing{{padding:70px 12px;text-align:center;color:#fca5a5}}
footer{{margin-top:24px;color:#9ba7b8;font-size:12px}}
</style>
</head>
<body>
<header><h1>Fluid UI Gallery</h1>
<div class="meta">Commit: {commit}<br>Device: {device} · Android API {api}<br>Generated: {created}</div>
</header>
<main class="grid">{''.join(cards)}</main>
<footer>Emulator UI smoke evidence. This does not certify camera, telephony, IME, thermal, OEM or physical-touch behavior.</footer>
</body></html>"""
    (OUTPUT / "index.html").write_text(page, encoding="utf-8")


def main() -> int:
    config = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    OUTPUT.mkdir(parents=True, exist_ok=True)
    results: list[dict[str, Any]] = []
    failures: list[str] = []

    wait_for_boot()
    device = adb_text("get-serialno").strip()
    model = adb_text("shell", "getprop", "ro.product.model").strip()
    release = adb_text("shell", "getprop", "ro.build.version.release").strip()
    api = adb_text("shell", "getprop", "ro.build.version.sdk").strip()
    resolution = adb_text("shell", "wm", "size").strip()

    # Use a stable emulator viewport so screenshot comparisons remain meaningful.
    adb("shell", "wm", "size", "1080x2400")
    adb("shell", "settings", "put", "global", "window_animation_scale", "0")
    adb("shell", "settings", "put", "global", "transition_animation_scale", "0")
    adb("shell", "settings", "put", "global", "animator_duration_scale", "0")

    installed: set[str] = set()
    for app in config["apps"]:
        apk = ROOT / app["module"] / "build/outputs/apk/debug" / f'{app["module"]}-debug.apk'
        try:
            if not apk.is_file():
                raise SmokeFailure(f"Expected debug APK does not exist: {apk}")
            install = adb("install", "-r", str(apk), timeout=120)
            if b"Success" not in install.stdout:
                raise SmokeFailure(install.stdout.decode("utf-8", errors="replace"))
            installed.add(app["package"])
            for permission in app.get("grant_permissions", []):
                adb("shell", "pm", "grant", app["package"], permission, timeout=15)
        except Exception as exc:
            failures.append(f'Install {app["package"]}: {exc}')

    for app in config["apps"]:
        package = app["package"]
        if package not in installed:
            results.append({
                "title": app["name"] + " — " + app["screen"],
                "status": "failed",
                "detail": "APK installation failed; see test-results.json.",
            })
            continue
        screen_dir = OUTPUT / package.replace(".", "_")
        hierarchy = screen_dir / f'{app["screen"]}.xml'
        screenshot = screen_dir / f'{app["screen"]}.png'
        try:
            launch(package, app["name"])
            wait_for_text(
                package,
                app["expected_text"][0],
                hierarchy,
                timeout_seconds=app.get("wait_timeout_seconds", 18),
            )
            root, values = collect_ui(package, hierarchy)
            missing = [
                expected for expected in app.get("expected_text", [])
                if not any(expected.casefold() in value.casefold() for value in values)
            ]
            if missing:
                raise SmokeFailure(f"Missing expected UI text: {missing}; observed: {values[-30:]}")
            if app.get("wait_for_text"):
                root, values = wait_for_text(
                    package,
                    app["wait_for_text"],
                    hierarchy,
                    timeout_seconds=app.get("wait_timeout_seconds", 30),
                )
            if app.get("wait_for_any_text"):
                root, values = wait_for_any_text(
                    package,
                    app["wait_for_any_text"],
                    hierarchy,
                    timeout_seconds=app.get("wait_timeout_seconds", 20),
                )
            capture_png(screenshot)
            results.append({
                "title": app["name"] + " — " + app["screen"],
                "status": "passed",
                "detail": f'{package} foreground; required UI text found. Device: {model} / Android {release}.',
                "screenshot": str(screenshot.relative_to(OUTPUT)),
                "hierarchy": str(hierarchy.relative_to(OUTPUT)),
            })
        except Exception as exc:
            failures.append(f'Screen {package}/{app["screen"]}: {exc}')
            results.append({
                "title": app["name"] + " — " + app["screen"],
                "status": "failed",
                "detail": str(exc),
                "hierarchy": str(hierarchy.relative_to(OUTPUT)) if hierarchy.is_file() else None,
            })

    # Open Android's HOME role chooser from the launcher's own setup control.
    # CI deliberately dismisses the chooser instead of changing the emulator's default app.
    home_flow = config.get("home_role_flow")
    if home_flow and home_flow["package"] in installed:
        package = home_flow["package"]
        flow_dir = OUTPUT / package.replace(".", "_")
        try:
            launch(package, "Fluid Launcher")
            entry_hierarchy = flow_dir / "home-role-entry.xml"
            root, _ = wait_for_text(
                package, home_flow["button_text"], entry_hierarchy, timeout_seconds=20
            )
            x, y = find_node_bounds(root, home_flow["button_text"])
            adb("shell", "input", "tap", str(x), str(y))

            chooser_hierarchy = flow_dir / "home-role-chooser.xml"
            root, chooser_values = wait_for_text(
                package, home_flow["chooser_text"], chooser_hierarchy, timeout_seconds=20
            )
            candidate = home_flow.get("candidate_text")
            if candidate and not any(candidate.casefold() in value.casefold() for value in chooser_values):
                raise SmokeFailure(
                    f"Android HOME chooser did not list {candidate!r}. "
                    f"Observed UI: {chooser_values[-30:]}"
                )
            chooser_shot = flow_dir / "home-role-chooser.png"
            capture_png(chooser_shot)
            results.append({
                "title": "Fluid Launcher — Android HOME role chooser",
                "status": "passed",
                "detail": "Android exposed the HOME selection UI and listed Fluid Launcher as an eligible choice. CI does not accept the role.",
                "screenshot": str(chooser_shot.relative_to(OUTPUT)),
                "hierarchy": str(chooser_hierarchy.relative_to(OUTPUT)),
            })

            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            fallback_hierarchy = flow_dir / "home-role-dismissed.xml"
            root, _ = wait_for_text(
                package, home_flow["return_text"], fallback_hierarchy, timeout_seconds=20
            )
            fallback_shot = flow_dir / "home-role-dismissed.png"
            capture_png(fallback_shot)
            results.append({
                "title": "Fluid Launcher — role chooser dismissed",
                "status": "passed",
                "detail": "Dismissing the HOME chooser returned to the launchable app; the default Home selection was left unchanged.",
                "screenshot": str(fallback_shot.relative_to(OUTPUT)),
                "hierarchy": str(fallback_hierarchy.relative_to(OUTPUT)),
            })
        except Exception as exc:
            failures.append(f'Flow {home_flow["id"]}: {exc}')
            results.append({
                "title": "Fluid Launcher — Android HOME role chooser",
                "status": "failed",
                "detail": str(exc),
                "hierarchy": str((flow_dir / "home-role-chooser.xml").relative_to(OUTPUT))
                if (flow_dir / "home-role-chooser.xml").is_file() else None,
            })

    # Exercise a real client-to-Core call using the UIAutomator button bounds,
    # avoiding brittle hard-coded screen coordinates.
    flow = config["flows"][0]
    if flow["package"] in installed:
        package = flow["package"]
        flow_dir = OUTPUT / package.replace(".", "_")
        try:
            launch(package, "Fluid Sample Client")
            hierarchy = flow_dir / "echo-result.xml"
            root, _ = wait_for_text(package, "Core state: Connected", hierarchy, timeout_seconds=30)
            x, y = find_node_bounds(root, flow["button_text"])
            adb("shell", "input", "tap", str(x), str(y))
            deadline = time.monotonic() + 20
            result_values: list[str] = []
            while time.monotonic() < deadline:
                root, result_values = collect_ui(package, hierarchy)
                has_call = any(flow["id"].split("-")[-1] in value or "fluid.sample.echo" in value for value in result_values)
                has_result = any(
                    any(pattern.casefold() in value.casefold() for pattern in flow["result_any_text"])
                    for value in result_values
                )
                if has_call and has_result:
                    break
                time.sleep(1)
            else:
                raise SmokeFailure(
                    "Echo invocation did not produce an expected success/denial result. "
                    f"Observed UI: {result_values[-30:]}"
                )
            shot = flow_dir / "echo-result.png"
            capture_png(shot)
            results.append({
                "title": "Fluid Sample Client — echo invocation",
                "status": "passed",
                "detail": "Real Binder request reached Core and returned a success or expected permission-denial result.",
                "screenshot": str(shot.relative_to(OUTPUT)),
                "hierarchy": str(hierarchy.relative_to(OUTPUT)),
            })
        except Exception as exc:
            failures.append(f'Flow {flow["id"]}: {exc}')
            results.append({
                "title": "Fluid Sample Client — echo invocation",
                "status": "failed",
                "detail": str(exc),
                "hierarchy": str((flow_dir / "echo-result.xml").relative_to(OUTPUT))
                if (flow_dir / "echo-result.xml").is_file() else None,
            })

    # Verify Core's UI-only Keyboard entry reaches the settings screen hosted by
    # the separate Keyboard package. The launcher activity itself is not used.
    keyboard_flow = config.get("core_keyboard_settings_flow")
    if keyboard_flow and keyboard_flow["core_package"] in installed and keyboard_flow["keyboard_package"] in installed:
        core_package = keyboard_flow["core_package"]
        keyboard_package = keyboard_flow["keyboard_package"]
        flow_dir = OUTPUT / core_package.replace(".", "_")
        hierarchy = flow_dir / "keyboard-settings.xml"
        try:
            launch(core_package, "Fluid Core")
            root, _ = wait_for_text(
                core_package,
                keyboard_flow["button_text"],
                flow_dir / "keyboard-settings-entry.xml",
                timeout_seconds=20,
            )
            x, y = find_node_bounds(root, keyboard_flow["button_text"])
            adb("shell", "input", "tap", str(x), str(y))
            root, _ = wait_for_text(
                keyboard_package,
                keyboard_flow["destination_text"],
                hierarchy,
                timeout_seconds=20,
            )
            shot = flow_dir / "keyboard-settings.png"
            capture_png(shot)
            results.append({
                "title": "Fluid Core — Keyboard settings navigation",
                "status": "passed",
                "detail": "The Core dashboard opened Keyboard-owned settings through the explicit cross-package navigation bridge.",
                "screenshot": str(shot.relative_to(OUTPUT)),
                "hierarchy": str(hierarchy.relative_to(OUTPUT)),
            })
        except Exception as exc:
            failures.append(f'Flow {keyboard_flow["id"]}: {exc}')
            results.append({
                "title": "Fluid Core — Keyboard settings navigation",
                "status": "failed",
                "detail": str(exc),
                "hierarchy": str(hierarchy.relative_to(OUTPUT)) if hierarchy.is_file() else None,
            })

    crash_log = adb_text("logcat", "-d", "-b", "crash", "-t", "400", timeout=25, check=False)
    (OUTPUT / "crash-buffer.txt").write_text(crash_log, encoding="utf-8")
    app_crash_markers = [
        line for line in crash_log.splitlines()
        if "FATAL EXCEPTION" in line or "Process: app.fluid." in line
    ]
    if app_crash_markers:
        failures.append("Android crash buffer contains Fluid process crash markers.")

    metadata = {
        "commit": os.environ.get("GITHUB_SHA", "local"),
        "device_serial": device,
        "device": model,
        "android_release": release,
        "android_api": api,
        "original_emulator_resolution": resolution,
        "capture_resolution": "1080x2400",
        "created_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "status": "failed" if failures else "passed",
        "failures": failures,
        "emulator_profile": config["emulator"].get("profile"),
    }
    (OUTPUT / "test-results.json").write_text(
        json.dumps({"metadata": metadata, "screens": results}, indent=2),
        encoding="utf-8",
    )
    write_gallery(results, metadata)

    print(json.dumps(metadata, indent=2))
    for result in results:
        print(f'{result["status"].upper():6} {result["title"]}: {result.get("detail", "")}')
    if failures:
        print("UI gallery smoke verification failed:", file=sys.stderr)
        for failure in failures:
            print(f"- {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception:
        OUTPUT.mkdir(parents=True, exist_ok=True)
        failure = traceback.format_exc()
        (OUTPUT / "fatal-error.txt").write_text(failure, encoding="utf-8")
        (OUTPUT / "index.html").write_text(
            "<!doctype html><title>Fluid UI Gallery — failed</title>"
            "<h1>Fluid UI Gallery capture failed</h1><pre>"
            + html.escape(failure)
            + "</pre>",
            encoding="utf-8",
        )
        print(failure, file=sys.stderr)
        raise

#!/usr/bin/env python3
"""Create a deterministic CI verification report from build, JUnit and UI Gallery evidence."""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
MODULES = ("fluid-core-app", "sample-provider", "sample-client")
OUTPUT = ROOT / "artifacts" / "ci-summary"
GALLERY = ROOT / "artifacts" / "ui-gallery"


def env_value(name: str) -> str:
    return os.environ.get(name, "").strip() or "not recorded"


def step_outcome(name: str) -> str:
    value = env_value(name).lower()
    return value if value in {"success", "failure", "cancelled", "skipped"} else "not recorded"


def parse_junit() -> dict[str, int]:
    totals = {"files": 0, "tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    for path in ROOT.rglob("*.xml"):
        if "test-results" not in path.parts:
            continue
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue

        suites = [node for node in root.iter() if node.tag.rsplit("}", 1)[-1] == "testsuite"]
        if not suites and root.tag.rsplit("}", 1)[-1] == "testcase":
            suites = [root]

        if suites:
            totals["files"] += 1
            for suite in suites:
                for field in ("tests", "failures", "errors", "skipped"):
                    value = suite.attrib.get(field)
                    if value is not None:
                        try:
                            totals[field] += int(value)
                        except ValueError:
                            pass
                if "tests" not in suite.attrib:
                    totals["tests"] += sum(
                        1 for child in suite.iter()
                        if child.tag.rsplit("}", 1)[-1] == "testcase"
                    )
    return totals


def parse_gallery() -> dict[str, Any]:
    result: dict[str, Any] = {
        "available": False,
        "status": "not available",
        "device": "not recorded",
        "android_release": "not recorded",
        "android_api": "not recorded",
        "screens": [],
        "png_count": 0,
        "hierarchy_count": 0,
    }
    metadata_file = GALLERY / "test-results.json"
    if metadata_file.is_file():
        try:
            payload = json.loads(metadata_file.read_text(encoding="utf-8"))
            metadata = payload.get("metadata", {})
            result.update({
                "available": True,
                "status": metadata.get("status", "not recorded"),
                "device": metadata.get("device", "not recorded"),
                "android_release": metadata.get("android_release", "not recorded"),
                "android_api": metadata.get("android_api", "not recorded"),
                "screens": payload.get("screens", []),
            })
        except (OSError, json.JSONDecodeError):
            result["status"] = "unreadable test-results.json"

    result["png_count"] = sum(1 for _ in GALLERY.rglob("*.png"))
    result["hierarchy_count"] = sum(1 for _ in GALLERY.rglob("*.xml"))
    result["index_available"] = (GALLERY / "index.html").is_file()
    result["gallery_json_available"] = (GALLERY / "gallery.json").is_file()
    result["crash_buffer_available"] = (GALLERY / "crash-buffer.txt").is_file()
    return result


def collect_apks() -> list[str]:
    paths: list[str] = []
    for module in MODULES:
        apk_root = ROOT / module / "build" / "outputs" / "apk"
        if apk_root.exists():
            paths.extend(str(path.relative_to(ROOT)) for path in sorted(apk_root.rglob("*.apk")))
    return paths


def determine_status(
    checks: dict[str, str],
    junit: dict[str, int],
    gallery: dict[str, Any],
    apk_paths: list[str],
) -> tuple[str, list[str]]:
    failures: list[str] = []
    for name, outcome in checks.items():
        if outcome in {"failure", "cancelled"}:
            failures.append(f"{name} step: {outcome}")
        elif outcome == "not recorded":
            failures.append(f"{name} step: outcome not recorded")

    if junit["files"] == 0:
        failures.append("JUnit XML evidence missing")
    if junit["failures"] or junit["errors"]:
        failures.append("JUnit reports contain failures or errors")
    if not gallery["available"] or not gallery["index_available"]:
        failures.append("UI Gallery result/index missing")
    if gallery.get("status") != "passed":
        failures.append(f"UI Gallery status: {gallery.get('status', 'not recorded')}")
    if gallery["png_count"] == 0:
        failures.append("UI Gallery contains no screenshots")
    if len(apk_paths) != 6:
        failures.append(f"expected 6 APKs, found {len(apk_paths)}")

    if failures:
        return "FAILED", failures
    return "PASSED", []


def render_markdown(report: dict[str, Any]) -> str:
    checks = report["checks"]
    junit = report["junit"]
    gallery = report["gallery"]
    repo = report["repository"]
    run_url = report["run_url"]
    lines = [
        "# Fluid CI verification",
        "",
        f"**Overall: {report['status']}**",
        "",
        f"- Commit: `{report['commit']}`",
        f"- Event/ref: `{report['event']}` / `{report['ref']}`",
        f"- Run: [#{report['run_id']}]({run_url})",
    ]
    if report.get("pr_number"):
        lines.append(f"- Pull request: [#{report['pr_number']}](https://github.com/{repo}/pull/{report['pr_number']})")

    lines.extend([
        "",
        "## Validation",
        "",
        "| Check | Result |",
        "|---|---|",
        f"| Debug/release build | {checks['build']} |",
        f"| Debug/release unit tests | {checks['unit_tests']} |",
        f"| API 35 emulator UI smoke | {checks['emulator']} |",
        f"| UI Gallery upload | {checks['gallery_upload']} |",
        f"| JUnit artifact upload | {checks['test_results_upload']} |",
        f"| APK artifact upload | {checks['apk_upload']} |",
        "",
        "## Unit-test results",
        "",
        f"- JUnit XML files: {junit['files']}",
        f"- Tests: {junit['tests']}",
        f"- Failures: {junit['failures']}",
        f"- Errors: {junit['errors']}",
        f"- Skipped: {junit['skipped']}",
        "",
        "## Emulator and Fluid UI Gallery",
        "",
        f"- Device: {gallery['device']}",
        f"- Android: {gallery['android_release']} (API {gallery['android_api']})",
        f"- Screenshots: {gallery['png_count']}",
        f"- UI hierarchy XML files: {gallery['hierarchy_count']}",
        f"- Gallery status: {gallery.get('status', 'not recorded')}",
    ])
    for screen in gallery.get("screens", []):
        title = screen.get("title", "unnamed screen")
        status = screen.get("status", "unknown")
        detail = screen.get("detail", "")
        lines.append(f"- {status.upper()}: {title}" + (f" — {detail}" if detail else ""))

    lines.extend([
        "",
        "## APK outputs",
        "",
    ])
    lines.extend(f"- `{path}`" for path in report["apk_paths"])
    if not report["apk_paths"]:
        lines.append("- No APK files found.")

    lines.extend([
        "",
        "## Artifact downloads",
        "",
        f"Open the [workflow run]({run_url}) and download the following commit-labelled artifacts:",
        f"- `fluid-apks-{report['commit']}`",
        f"- `fluid-test-results-{report['commit']}`",
        f"- `fluid-ui-gallery-{report['commit']}`",
        f"- `fluid-ci-report-{report['commit']}`",
    ])
    if report["failures"]:
        lines.extend(["", "## Failures / missing evidence", ""])
        lines.extend(f"- {failure}" for failure in report["failures"])
    return "\n".join(lines) + "\n"


def main() -> int:
    OUTPUT.mkdir(parents=True, exist_ok=True)
    checks = {
        "build": step_outcome("BUILD_OUTCOME"),
        "unit_tests": step_outcome("UNIT_TESTS_OUTCOME"),
        "emulator": step_outcome("EMULATOR_OUTCOME"),
        "gallery_upload": step_outcome("GALLERY_UPLOAD_OUTCOME"),
        "test_results_upload": step_outcome("TEST_RESULTS_UPLOAD_OUTCOME"),
        "apk_upload": step_outcome("APK_UPLOAD_OUTCOME"),
    }
    junit = parse_junit()
    gallery = parse_gallery()
    apk_paths = collect_apks()
    status, failures = determine_status(checks, junit, gallery, apk_paths)

    repository = env_value("GITHUB_REPOSITORY")
    run_id = env_value("GITHUB_RUN_ID")
    commit = env_value("GITHUB_SHA")
    report = {
        "schema_version": 1,
        "status": status,
        "repository": repository,
        "run_id": run_id,
        "run_url": f"https://github.com/{repository}/actions/runs/{run_id}",
        "commit": commit,
        "event": env_value("GITHUB_EVENT_NAME"),
        "ref": env_value("GITHUB_REF_NAME"),
        "pr_number": os.environ.get("GITHUB_PR_NUMBER", "").strip() or None,
        "checks": checks,
        "junit": junit,
        "gallery": gallery,
        "apk_count": len(apk_paths),
        "apk_paths": apk_paths,
        "failures": failures,
    }
    json_path = OUTPUT / "summary.json"
    markdown_path = OUTPUT / "summary.md"
    json_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    markdown = render_markdown(report)
    markdown_path.write_text(markdown, encoding="utf-8")

    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as summary:
            summary.write(markdown)
    print(json.dumps({"status": status, "report": str(json_path), "failures": failures}, indent=2))
    return 0 if status == "PASSED" else 1


if __name__ == "__main__":
    raise SystemExit(main())

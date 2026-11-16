from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import write_ci_summary as summary


class CiSummaryTests(unittest.TestCase):
    def test_parse_junit_counts_suites_and_ignores_invalid_xml(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            target = root / "sample-app" / "build" / "test-results" / "debug"
            target.mkdir(parents=True)
            (target / "TEST-results.xml").write_text(
                '<testsuite tests="5" failures="1" errors="1" skipped="1"></testsuite>',
                encoding="utf-8",
            )
            (target / "broken.xml").write_text("<testsuite", encoding="utf-8")
            android_target = root / "sample-client" / "build" / "outputs" / "androidTest-results" / "connected" / "debug"
            android_target.mkdir(parents=True)
            (android_target / "TEST-instrumented.xml").write_text(
                '<testsuite tests="2" failures="0" errors="0" skipped="0"></testsuite>',
                encoding="utf-8",
            )
            with mock.patch.object(summary, "ROOT", root):
                self.assertEqual(
                    summary.parse_junit(),
                    {"files": 2, "tests": 7, "failures": 1, "errors": 1, "skipped": 1},
                )
                self.assertEqual(
                    summary.parse_instrumentation(),
                    {"files": 1, "tests": 2, "failures": 0, "errors": 0, "skipped": 0},
                )

    def test_determine_status_passes_complete_evidence(self):
        checks = {
            "build": "success",
            "unit_tests": "success",
            "emulator": "success",
            "gallery_upload": "success",
            "test_results_upload": "success",
            "apk_upload": "success",
        }
        junit = {"files": 3, "tests": 84, "failures": 0, "errors": 0, "skipped": 0}
        instrumentation = {"files": 1, "tests": 3, "failures": 0, "errors": 0, "skipped": 0}
        gallery = {
            "available": True,
            "status": "passed",
            "index_available": True,
            "gallery_json_available": True,
            "crash_buffer_available": True,
            "png_count": 4,
            "hierarchy_count": 4,
            "screens": [
                {"title": "Core", "status": "passed", "screenshot": "core.png", "hierarchy": "core.xml"}
            ],
        }
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "core.png").write_bytes(b"png")
            (root / "core.xml").write_text("<hierarchy/>", encoding="utf-8")
            (root / "sample-client" / "build" / "outputs" / "apk" / "debug").mkdir(parents=True)
            (root / "sample-client" / "build" / "outputs" / "apk" / "debug" / "sample-client-debug.apk").write_bytes(b"apk")
            (root / "sample-client" / "build" / "outputs" / "apk" / "androidTest" / "debug").mkdir(parents=True)
            (root / "sample-client" / "build" / "outputs" / "apk" / "androidTest" / "debug" / "sample-client-debug-androidTest.apk").write_bytes(b"test-apk")
            with mock.patch.object(summary, "ROOT", root), mock.patch.object(summary, "GALLERY", root):
                status, failures = summary.determine_status(
                    checks, junit, instrumentation, gallery, [f"a{i}.apk" for i in range(6)]
                )
                app_apks = summary.collect_apks()
        self.assertEqual(status, "PASSED")
        self.assertEqual(failures, [])
        self.assertEqual(app_apks, ["sample-client/build/outputs/apk/debug/sample-client-debug.apk"])

    def test_read_toolchain_extracts_project_versions(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            wrapper_dir = root / "gradle" / "wrapper"
            wrapper_dir.mkdir(parents=True)
            (wrapper_dir / "gradle-wrapper.properties").write_text(
                "distributionUrl=https\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n",
                encoding="utf-8",
            )
            catalog_dir = root / "gradle"
            (catalog_dir / "libs.versions.toml").write_text(
                '[versions]\nagp = "8.13.0"\nkotlin = "2.4.21"\n',
                encoding="utf-8",
            )
            java = mock.Mock()
            java.stdout = 'openjdk version "17.0.18" 2026-01-20\n'
            with mock.patch.object(summary, "ROOT", root), mock.patch.object(
                summary.subprocess, "run", return_value=java
            ):
                versions = summary.read_toolchain()
        self.assertEqual(versions, {
            "java": "17.0.18",
            "gradle": "9.2.1",
            "agp": "8.13.0",
            "kotlin": "2.4.21",
        })

    def test_determine_status_rejects_missing_or_failed_evidence(self):
        checks = {"build": "success", "unit_tests": "success", "emulator": "failure",
                  "gallery_upload": "skipped", "test_results_upload": "success", "apk_upload": "success"}
        junit = {"files": 1, "tests": 2, "failures": 0, "errors": 0, "skipped": 0}
        instrumentation = {"files": 0, "tests": 0, "failures": 0, "errors": 0, "skipped": 0}
        gallery = {
            "available": False, "status": "not available", "index_available": False,
            "gallery_json_available": False, "crash_buffer_available": False,
            "png_count": 0, "hierarchy_count": 0, "screens": [],
        }
        status, failures = summary.determine_status(checks, junit, instrumentation, gallery, [])
        self.assertEqual(status, "FAILED")
        self.assertGreaterEqual(len(failures), 4)


if __name__ == "__main__":
    unittest.main()

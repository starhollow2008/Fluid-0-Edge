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
            with mock.patch.object(summary, "ROOT", root):
                self.assertEqual(
                    summary.parse_junit(),
                    {"files": 1, "tests": 5, "failures": 1, "errors": 1, "skipped": 1},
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
            with mock.patch.object(summary, "GALLERY", root):
                status, failures = summary.determine_status(checks, junit, gallery, [f"a{i}.apk" for i in range(6)])
        self.assertEqual(status, "PASSED")
        self.assertEqual(failures, [])

    def test_determine_status_rejects_missing_or_failed_evidence(self):
        checks = {"build": "success", "unit_tests": "success", "emulator": "failure",
                  "gallery_upload": "skipped", "test_results_upload": "success", "apk_upload": "success"}
        junit = {"files": 1, "tests": 2, "failures": 0, "errors": 0, "skipped": 0}
        gallery = {
            "available": False, "status": "not available", "index_available": False,
            "gallery_json_available": False, "crash_buffer_available": False,
            "png_count": 0, "hierarchy_count": 0, "screens": [],
        }
        status, failures = summary.determine_status(checks, junit, gallery, [])
        self.assertEqual(status, "FAILED")
        self.assertGreaterEqual(len(failures), 4)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Unit tests for Atlas OSV.dev dependency advisory checker completeness & fail-closed guarantees."""
from __future__ import annotations

import pathlib
import tempfile
import unittest
from unittest import mock

import dependency_advisory_audit as audit


SAMPLE_DEPS = [
    ("com.example", "alpha", "1.0.0"),
    ("com.example", "beta", "2.0.0"),
    ("com.example", "gamma", "3.0.0"),
]


class DependencyAdvisoryAuditTest(unittest.TestCase):
    def test_short_batch_response_fails_closed(self) -> None:
        def short_fetcher(url, payload=None):
            self.assertEqual(url, audit.OSV_BATCH_URL)
            # Only 2 results for 3 submitted queries!
            return {"results": [{}, {}]}

        with self.assertRaises(RuntimeError) as ctx:
            audit.query_osv(SAMPLE_DEPS, fetcher=short_fetcher)
        self.assertIn("Incomplete OSV batch response", str(ctx.exception))

    def test_extra_batch_response_fails_closed(self) -> None:
        def extra_fetcher(url, payload=None):
            return {"results": [{}, {}, {}, {}]}

        with self.assertRaises(RuntimeError) as ctx:
            audit.query_osv(SAMPLE_DEPS, fetcher=extra_fetcher)
        self.assertIn("Incomplete OSV batch response", str(ctx.exception))

    def test_missing_results_key_fails_closed(self) -> None:
        with self.assertRaises(RuntimeError):
            audit.query_osv(SAMPLE_DEPS, fetcher=lambda url, payload=None: {})

    def test_non_dict_result_entry_fails_closed(self) -> None:
        with self.assertRaises(RuntimeError):
            audit.query_osv(SAMPLE_DEPS, fetcher=lambda url, payload=None: {"results": [{}, None, {}]})

    def test_complete_clean_response_passes_with_verified_count(self) -> None:
        report = audit.query_osv(SAMPLE_DEPS, fetcher=lambda url, payload=None: {"results": [{}, {}, {}]})
        self.assertEqual(report["resolvedDependencyCount"], 3)
        self.assertEqual(report["verifiedResultCount"], 3)
        self.assertEqual(report["vulnerablePackageCount"], 0)
        self.assertEqual(report["findings"], [])

    def test_paginated_next_page_token_is_followed(self) -> None:
        def paged_fetcher(url, payload=None):
            if url == audit.OSV_BATCH_URL:
                return {
                    "results": [
                        {"vulns": [{"id": "GHSA-1111"}], "next_page_token": "tok-2"},
                        {},
                        {},
                    ]
                }
            if url == audit.OSV_QUERY_URL:
                self.assertEqual(payload.get("page_token"), "tok-2")
                return {"vulns": [{"id": "GHSA-2222"}]}
            if url.endswith("GHSA-1111"):
                return {"id": "GHSA-1111", "aliases": ["CVE-2026-0001"], "summary": "First", "database_specific": {"severity": "HIGH"}, "affected": []}
            if url.endswith("GHSA-2222"):
                return {"id": "GHSA-2222", "aliases": ["CVE-2026-0002"], "summary": "Second", "database_specific": {"severity": "MODERATE"}, "affected": []}
            raise AssertionError(f"Unexpected URL: {url}")

        report = audit.query_osv(SAMPLE_DEPS, fetcher=paged_fetcher)
        self.assertEqual(report["vulnerablePackageCount"], 1)
        ids = [a["id"] for a in report["findings"][0]["advisories"]]
        self.assertEqual(ids, ["GHSA-1111", "GHSA-2222"])

    def test_cli_refuses_to_write_clean_report_on_incomplete_osv_response(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            deps_file = pathlib.Path(tmp) / "deps.txt"
            out_file = pathlib.Path(tmp) / "out.json"
            deps_file.write_text(
                "releaseRuntimeClasspath - Runtime classpath of '/release'.\n"
                "+--- com.example:alpha:1.0.0\n"
                "\\--- com.example:beta:2.0.0\n",
                encoding="utf-8",
            )
            import io
            err_buf = io.StringIO()
            with mock.patch.object(audit, "http_json", return_value={"results": [{}]}), \
                 mock.patch.object(audit.sys, "argv", ["dependency_advisory_audit.py", str(deps_file), "--out-json", str(out_file)]), \
                 mock.patch.object(audit.sys, "stderr", err_buf):
                code = audit.main()
            self.assertEqual(code, 2)
            self.assertIn("Incomplete OSV batch response", err_buf.getvalue())
            self.assertFalse(out_file.exists(), "Must never write an output report when OSV response is incomplete")


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""
Atlas Live Dependency Advisory & Full Transitive Runtime Graph Reviewer.
Parses Gradle's resolved `releaseRuntimeClasspath` output, extracts every unique resolved
Maven dependency (direct + transitive), queries the live Google OSV.dev vulnerability API
(https://api.osv.dev/v1/querybatch + /v1/vulns/<id>), and writes a verified report.

Pure Python 3 stdlib (zero third-party dependencies).
Usage:
  python tools/dependency_advisory_audit.py <release_deps.txt> [--out-json <path>]
"""
from __future__ import annotations

import datetime
import json
import pathlib
import re
import sys
import urllib.error
import urllib.request

OSV_BATCH_URL = "https://api.osv.dev/v1/querybatch"
OSV_QUERY_URL = "https://api.osv.dev/v1/query"
OSV_VULN_URL = "https://api.osv.dev/v1/vulns/{}"

# Matches lines like:
#   +--- androidx.core:core-ktx:1.10.1 -> 1.17.0
#   |    \--- org.jetbrains.kotlin:kotlin-stdlib:2.2.10 (*)
#   +--- androidx.compose.material3:material3:{strictly 1.4.0} -> 1.4.0 (c)
DEP_LINE_RE = re.compile(
    r"^[|+\\ \-]*([A-Za-z0-9_.\-]+):([A-Za-z0-9_.\-]+):([^\s(]+(?:\s+->\s+[^\s(]+)?)"
)


CONFIG_HEADER_RE = re.compile(r"^([A-Za-z0-9_]+RuntimeClasspath)\s+-\s+")


def parse_resolved_dependencies(text: str) -> tuple[str, list[tuple[str, str, str]]]:
    deps: dict[tuple[str, str], str] = {}
    config_name = "unknown"
    in_graph = False
    for raw in text.splitlines():
        line = raw.rstrip()
        hm = CONFIG_HEADER_RE.match(line)
        if hm:
            config_name = hm.group(1)
            in_graph = True
            continue
        if not in_graph:
            continue
        if not line.strip():
            continue
        if line.startswith("(*)") or line.startswith("(c)") or line.startswith("(n)") or line.startswith("A web-based") or line.startswith("BUILD "):
            continue
        # Skip Gradle dependency constraints (not resolved artifacts on the classpath)
        if line.endswith(" (c)"):
            continue
        m = DEP_LINE_RE.match(line)
        if not m:
            continue
        group, artifact, ver_part = m.group(1), m.group(2), m.group(3)
        if " -> " in ver_part:
            resolved = ver_part.split(" -> ")[-1].strip()
        else:
            resolved = ver_part.strip()
        # Skip unresolved placeholders or constraint expressions
        if not resolved or resolved.startswith("{") or resolved.endswith(":"):
            continue
        deps[(group, artifact)] = resolved
    return config_name, sorted((g, a, v) for (g, a), v in deps.items())


def http_json(url: str, payload: dict | None = None, timeout: int = 25) -> dict:
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"User-Agent": "Atlas-Dependency-Advisory-Audit/1.0"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def query_osv(deps: list[tuple[str, str, str]], fetcher=None) -> dict:
    fetch = fetcher or http_json
    queries = [
        {"package": {"name": f"{g}:{a}", "ecosystem": "Maven"}, "version": v}
        for g, a, v in deps
    ]
    results: list[dict] = []
    # OSV querybatch supports up to 1000 queries per call; batch by 100 to be polite
    for i in range(0, len(queries), 100):
        batch = queries[i : i + 100]
        resp = fetch(OSV_BATCH_URL, {"queries": batch})
        if not isinstance(resp, dict) or not isinstance(resp.get("results"), list):
            raise RuntimeError(
                f"Malformed OSV batch response at offset {i}: expected JSON object with 'results' list."
            )
        batch_results = resp["results"]
        if len(batch_results) != len(batch):
            raise RuntimeError(
                f"Incomplete OSV batch response at offset {i}: submitted {len(batch)} queries, received {len(batch_results)} results."
            )
        for idx, item in enumerate(batch_results):
            if not isinstance(item, dict):
                raise RuntimeError(
                    f"Malformed OSV batch result entry at index {i + idx}: expected JSON object, got {type(item).__name__}."
                )
        results.extend(batch_results)

    if len(results) != len(deps):
        raise RuntimeError(
            f"OSV result count mismatch: expected {len(deps)} results, received {len(results)}."
        )

    hits = []
    vuln_cache: dict[str, dict] = {}
    for (g, a, v), res in zip(deps, results):
        vulns = list(res.get("vulns") or [])
        # Follow pagination if OSV truncates a large vulnerability list with next_page_token
        page_token = res.get("next_page_token")
        seen_tokens: set[str] = set()
        while page_token:
            if page_token in seen_tokens:
                raise RuntimeError(f"Detected duplicate OSV next_page_token loop for {g}:{a}:{v}.")
            seen_tokens.add(page_token)
            page_resp = fetch(
                OSV_QUERY_URL,
                {"package": {"name": f"{g}:{a}", "ecosystem": "Maven"}, "version": v, "page_token": page_token},
            )
            if not isinstance(page_resp, dict):
                raise RuntimeError(f"Malformed OSV paged query response for {g}:{a}:{v}.")
            vulns.extend(page_resp.get("vulns") or [])
            page_token = page_resp.get("next_page_token")

        if not vulns:
            continue
        detailed = []
        seen_ids: set[str] = set()
        for stub in vulns:
            vid = stub.get("id", "")
            if not vid or vid in seen_ids:
                continue
            seen_ids.add(vid)
            if vid not in vuln_cache:
                try:
                    vuln_cache[vid] = fetch(OSV_VULN_URL.format(vid))
                except Exception as e:
                    vuln_cache[vid] = {"id": vid, "summary": f"(fetch failed: {e})"}
            full = vuln_cache[vid]
            aliases = full.get("aliases", [])
            severity = full.get("database_specific", {}).get("severity") or (
                full.get("severity", [{}])[0].get("score") if full.get("severity") else "UNKNOWN"
            )
            fixed_versions = []
            for aff in full.get("affected", []):
                pkg = aff.get("package", {})
                if pkg.get("name") == f"{g}:{a}":
                    for rng in aff.get("ranges", []):
                        for ev in rng.get("events", []):
                            if "fixed" in ev:
                                fixed_versions.append(ev["fixed"])
            detailed.append({
                "id": vid,
                "aliases": aliases,
                "severity": severity,
                "summary": full.get("summary", "").strip(),
                "fixed": sorted(set(fixed_versions)),
            })
        hits.append({
            "coordinate": f"{g}:{a}:{v}",
            "group": g,
            "artifact": a,
            "version": v,
            "advisories": detailed,
        })

    return {
        "scannedAtUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "source": "OSV.dev Maven Ecosystem API (https://api.osv.dev/v1/querybatch)",
        "resolvedDependencyCount": len(deps),
        "verifiedResultCount": len(results),
        "vulnerablePackageCount": len(hits),
        "dependencies": [{"group": g, "artifact": a, "version": v} for g, a, v in deps],
        "findings": hits,
    }


def read_text_auto_encoding(path: pathlib.Path) -> str:
    raw = path.read_bytes()
    if raw.startswith((b"\xff\xfe", b"\xfe\xff")):
        return raw.decode("utf-16", errors="ignore")
    if raw.startswith(b"\xef\xbb\xbf"):
        return raw.decode("utf-8-sig", errors="ignore")
    return raw.decode("utf-8", errors="ignore")


def main() -> int:
    if len(sys.argv) < 2:
        print("Usage: python tools/dependency_advisory_audit.py <deps.txt> [--out-json <path>]", file=sys.stderr)
        return 2
    deps_path = pathlib.Path(sys.argv[1])
    out_json = None
    if "--out-json" in sys.argv:
        idx = sys.argv.index("--out-json")
        out_json = pathlib.Path(sys.argv[idx + 1])

    config_name, deps = parse_resolved_dependencies(read_text_auto_encoding(deps_path))
    if not deps:
        print("FAIL: No resolved dependencies parsed from input file.", file=sys.stderr)
        return 2

    try:
        report = query_osv(deps)
        report["configuration"] = config_name
    except urllib.error.URLError as e:
        print(f"ERROR: Could not reach OSV.dev API ({e}). Advisory review requires network access.", file=sys.stderr)
        return 2
    except (RuntimeError, ValueError, json.JSONDecodeError) as e:
        print(f"ERROR: Incomplete or invalid OSV.dev response ({e}). Refusing to emit clean advisory report.", file=sys.stderr)
        return 2

    if out_json is not None:
        out_json.parent.mkdir(parents=True, exist_ok=True)
        out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print("=== ATLAS LIVE OSV.DEV DEPENDENCY ADVISORY REVIEW ===")
    print(f"  Configuration: {config_name}")
    print(f"  Scanned: {report['resolvedDependencyCount']} unique resolved runtime dependencies (direct + transitive, excluding (c) constraints)")
    print(f"  Vulnerable packages matched in OSV Maven DB: {report['vulnerablePackageCount']}")
    for h in report["findings"]:
        print(f"  [ADVISORY] {h['coordinate']}")
        for adv in h["advisories"]:
            alias_str = f" ({', '.join(adv['aliases'])})" if adv["aliases"] else ""
            fix_str = f" | fixed: {', '.join(adv['fixed'])}" if adv["fixed"] else ""
            print(f"     - {adv['id']}{alias_str} [{adv['severity']}]: {adv['summary']}{fix_str}")
    return 1 if report["vulnerablePackageCount"] > 0 else 0


if __name__ == "__main__":
    sys.exit(main())

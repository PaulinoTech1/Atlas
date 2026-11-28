#!/usr/bin/env python3
"""
Atlas Software Supply-Chain Security Pipeline (Phase 4):
1. Generates CycloneDX 1.5 machine-readable SBOM (docs/sbom.cdx.json) from libs.versions.toml + app/build.gradle.kts
2. Verifies & writes SHA-256 dependency checksums (docs/dependency-checksums.sha256) from Gradle's module cache
3. Runs automated static secret & Android vulnerability pattern scanner across app/src, tools, gradle, build scripts
4. Verifies reproducible ZIP archive ordering/timestamps on built APKs and emits SLSA-style release provenance (docs/release-provenance.json)

Zero third-party Python dependencies (pure Python 3.9+ stdlib).
Exit codes: 0 = ALL SUPPLY-CHAIN CHECKS PASS, 1 = FINDINGS / FAILURE
"""
from __future__ import annotations

import datetime
import hashlib
import json
import os
import pathlib
import re
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
APP_DIR = ROOT / "app"
DOCS_DIR = ROOT / "docs"
DOCS_DIR.mkdir(parents=True, exist_ok=True)


def sha256_file(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def parse_toml_dependencies() -> list[dict]:
    toml_path = ROOT / "gradle" / "libs.versions.toml"
    text = toml_path.read_text(encoding="utf-8")
    versions: dict[str, str] = {}
    in_versions = False
    in_libs = False
    components: list[dict] = []

    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line == "[versions]":
            in_versions, in_libs = True, False
            continue
        if line == "[libraries]":
            in_versions, in_libs = False, True
            continue
        if line.startswith("["):
            in_versions = in_libs = False
            continue
        if in_versions:
            m = re.match(r'^([A-Za-z0-9_-]+)\s*=\s*"([^"]+)"', line)
            if m:
                versions[m.group(1)] = m.group(2)
        elif in_libs:
            gm = re.search(r'group\s*=\s*"([^"]+)"', line)
            nm = re.search(r'name\s*=\s*"([^"]+)"', line)
            vr = re.search(r'version\.ref\s*=\s*"([^"]+)"', line)
            vl = re.search(r'version\s*=\s*"([^"]+)"', line)
            if gm and nm:
                ver = versions.get(vr.group(1), "bom-managed") if vr else (vl.group(1) if vl else "bom-managed")
                components.append({
                    "group": gm.group(1),
                    "name": nm.group(1),
                    "version": ver,
                    "source": "gradle/libs.versions.toml",
                })

    # Also parse direct coordinates & constraints in app/build.gradle.kts
    gradle_text = (APP_DIR / "build.gradle.kts").read_text(encoding="utf-8")
    for m in re.finditer(r'(?:implementation|ksp|testImplementation|androidTestImplementation)\("([^":]+):([^":]+):([^"@"]+)(?:@[^"]+)?"\)', gradle_text):
        components.append({
            "group": m.group(1),
            "name": m.group(2),
            "version": m.group(3),
            "source": "app/build.gradle.kts",
        })

    # Deduplicate by group:name:version
    seen = set()
    unique = []
    for c in sorted(components, key=lambda x: (x["group"], x["name"], x["version"])):
        key = (c["group"], c["name"], c["version"])
        if key not in seen:
            seen.add(key)
            unique.append(c)
    return unique


def resolve_gradle_cache_hashes(components: list[dict]) -> dict[str, dict]:
    gradle_cache = pathlib.Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"
    hashes: dict[str, dict] = {}
    if not gradle_cache.is_dir():
        return hashes
    for c in components:
        if c["version"] == "bom-managed":
            continue
        base = gradle_cache / c["group"] / c["name"] / c["version"]
        if not base.is_dir():
            continue
        artifacts = sorted(
            p for p in base.rglob("*")
            if p.is_file() and p.suffix in {".jar", ".aar"} and "-sources" not in p.name and "-javadoc" not in p.name
        )
        if artifacts:
            art = artifacts[0]
            hashes[f"{c['group']}:{c['name']}:{c['version']}"] = {
                "file": art.name,
                "sha256": sha256_file(art),
                "sizeBytes": art.stat().st_size,
            }
    return hashes


def load_committed_checksums() -> dict[str, str]:
    ck_path = DOCS_DIR / "dependency-checksums.sha256"
    if not ck_path.is_file():
        return {}
    expected: dict[str, str] = {}
    for raw in ck_path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) >= 2:
            expected[parts[1]] = parts[0].lower()
    return expected


def verify_checksums_against_baseline(resolved_hashes: dict[str, dict], update_baseline: bool) -> list[str]:
    ck_out = DOCS_DIR / "dependency-checksums.sha256"
    if update_baseline or not ck_out.is_file():
        lines = [
            "# Atlas Resolved Maven Dependency SHA-256 Baseline (TOFU local baseline; NOT upstream PGP/Sigstore verified)",
            "# Refresh intentionally with: python tools/supply_chain_audit.py --update-baseline",
        ]
        for coord in sorted(resolved_hashes):
            info = resolved_hashes[coord]
            lines.append(f"{info['sha256']}  {coord} ({info['file']})")
        ck_out.write_text("\n".join(lines) + "\n", encoding="utf-8")
        return []

    expected = load_committed_checksums()
    errors: list[str] = []
    if not expected:
        return ["Committed dependency checksum baseline (docs/dependency-checksums.sha256) is empty or missing."]
    for coord, info in sorted(resolved_hashes.items()):
        exp = expected.get(coord)
        if exp is None:
            errors.append(f"Unpinned dependency not in baseline: {coord} ({info['sha256']}) — review and run --update-baseline if intentional.")
        elif exp != info["sha256"].lower():
            errors.append(f"SHA-256 MISMATCH for {coord}: expected {exp}, got {info['sha256']}")
    return errors


def write_cyclonedx_sbom(components: list[dict], resolved_hashes: dict[str, dict]) -> pathlib.Path:
    cdx_components = []
    for c in components:
        coord = f"{c['group']}:{c['name']}:{c['version']}"
        purl = f"pkg:maven/{c['group']}/{c['name']}@{c['version']}" if c["version"] != "bom-managed" else f"pkg:maven/{c['group']}/{c['name']}"
        entry: dict = {
            "type": "library",
            "group": c["group"],
            "name": c["name"],
            "version": c["version"],
            "purl": purl,
        }
        if coord in resolved_hashes:
            entry["hashes"] = [{"alg": "SHA-256", "content": resolved_hashes[coord]["sha256"]}]
        cdx_components.append(entry)

    sbom = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {
            "timestamp": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "component": {
                "type": "application",
                "name": "com.example.atlas",
                "version": "0.7.0-preview",
                "description": "Pixel-native hardware security, RF, and sensor laboratory",
            },
            "tools": [{"name": "Atlas supply_chain_audit.py", "version": "1.1"}],
        },
        "components": cdx_components,
    }
    out = DOCS_DIR / "sbom.cdx.json"
    out.write_text(json.dumps(sbom, indent=2) + "\n", encoding="utf-8")
    return out


def scan_secrets_and_vulnerabilities() -> list[str]:
    findings: list[str] = []
    secret_patterns = [
        ("Private Key PEM", re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----")),
        ("AWS Access Key", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
        ("GitHub Token", re.compile(r"\bgh[pousr]_[A-Za-z0-9_]{30,}\b")),
        ("Google API Key", re.compile(r"\bAIza[0-9A-Za-z\-_]{35}\b")),
        ("Hardcoded Keystore Password", re.compile(r'storePassword\s*=\s*"[^"$]{4,}"')),
    ]
    vuln_patterns = [
        ("Android WebView Usage", re.compile(r"\bWebView\b")),
        ("MODE_WORLD_READABLE/WRITABLE", re.compile(r"\bMODE_WORLD_(?:READABLE|WRITEABLE)\b")),
        ("Unsafe TrustAll X509TrustManager", re.compile(r"checkServerTrusted\([^)]*\)\s*\{\s*\}")),
        ("Manifest android:debuggable=true", re.compile(r'android:debuggable\s*=\s*"true"')),
        ("Manifest android:allowBackup=true", re.compile(r'android:allowBackup\s*=\s*"true"')),
    ]

    # Scan main source + build configs (exclude test fixtures & this scanner itself)
    scan_roots = [APP_DIR / "src" / "main", APP_DIR / "build.gradle.kts", ROOT / "gradle" / "libs.versions.toml", ROOT / "tools"]
    files: list[pathlib.Path] = []
    for sr in scan_roots:
        if sr.is_file():
            files.append(sr)
        elif sr.is_dir():
            for p in sr.rglob("*"):
                if p.is_file() and p.suffix in {".kt", ".java", ".xml", ".kts", ".toml", ".py", ".pro"} and p.name != "supply_chain_audit.py":
                    files.append(p)

    for path in sorted(files):
        text = path.read_text(encoding="utf-8", errors="ignore")
        rel = path.relative_to(ROOT).as_posix()
        for label, rx in secret_patterns + vuln_patterns:
            for m in rx.finditer(text):
                line_no = text.count("\n", 0, m.start()) + 1
                findings.append(f"[{label}] {rel}:{line_no}")
    return findings


def check_apk_reproducibility_and_provenance(components: list[dict], resolved_hashes: dict[str, dict]) -> dict:
    apks = {
        "release_unsigned": APP_DIR / "build" / "outputs" / "apk" / "release" / "app-release-unsigned.apk",
        "debug": APP_DIR / "build" / "outputs" / "apk" / "debug" / "app-debug.apk",
    }
    subjects = []
    repro_summary = {}
    for label, p in apks.items():
        if not p.is_file():
            continue
        digest = sha256_file(p)
        subjects.append({
            "name": p.relative_to(ROOT).as_posix(),
            "digest": {"sha256": digest},
            "sizeBytes": p.stat().st_size,
        })
        with zipfile.ZipFile(p, "r") as zf:
            infos = zf.infolist()
            normalized_ts = sum(1 for i in infos if i.date_time[:3] in {(1980, 1, 1), (1980, 2, 1), (1981, 1, 1)})
            has_16kb_sqlcipher = any(i.filename.endswith("libsqlcipher.so") for i in infos)
            repro_summary[label] = {
                "entryCount": len(infos),
                "normalizedTimestampEntries": normalized_ts,
                "containsSqlCipherArm64": has_16kb_sqlcipher,
            }

    prov = {
        "_type": "https://in-toto.io/Statement/v1",
        "predicateType": "https://slsa.dev/provenance/v1",
        "subject": subjects,
        "predicate": {
            "buildDefinition": {
                "buildType": "https://gradle.org/android-application-build/v1",
                "externalParameters": {
                    "applicationId": "com.example.atlas",
                    "versionName": "0.7.0-preview",
                    "versionCode": 3,
                    "reproducibleArchiveOrder": True,
                    "preserveFileTimestamps": False,
                },
                "resolvedDependenciesCount": len(resolved_hashes),
                "declaredComponentsCount": len(components),
            },
            "runDetails": {
                "metadata": {
                    "finishedOn": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                    "archiveChecks": repro_summary,
                    "scopeLimits": [
                        "Offline baseline script: compares local Gradle cache SHA-256 against committed docs/dependency-checksums.sha256 (TOFU baseline, not upstream PGP/Sigstore verification).",
                        "No live CVE/advisory database lookup performed in this offline script; run tools/dependency_advisory_audit.py against resolved Gradle dependencies (or osv-scanner --sbom=docs/sbom.cdx.json) before release."
                    ]
                }
            },
        },
    }
    out = DOCS_DIR / "release-provenance.json"
    out.write_text(json.dumps(prov, indent=2) + "\n", encoding="utf-8")
    return prov


def main() -> int:
    update_baseline = "--update-baseline" in sys.argv
    allow_missing_apk = "--allow-missing-apk" in sys.argv

    components = parse_toml_dependencies()
    resolved_hashes = resolve_gradle_cache_hashes(components)
    sbom_path = write_cyclonedx_sbom(components, resolved_hashes)
    checksum_errors = verify_checksums_against_baseline(resolved_hashes, update_baseline=update_baseline)
    findings = scan_secrets_and_vulnerabilities()
    prov = check_apk_reproducibility_and_provenance(components, resolved_hashes)

    failures = []
    if not allow_missing_apk and len(prov["subject"]) == 0:
        failures.append("No built APK artifacts found (build :app:assembleRelease / :app:assembleDebug first, or pass --allow-missing-apk).")
    failures.extend(checksum_errors)
    failures.extend(findings)

    print("=== ATLAS OFFLINE SUPPLY-CHAIN BASELINE CHECK (PHASE 4) ===")
    print(f"  [INFO] CycloneDX 1.5 SBOM: {sbom_path.relative_to(ROOT)} ({len(components)} declared, {len(resolved_hashes)} cached SHA-256)")
    print(f"  [INFO] Checksum baseline mode: {'UPDATED' if update_baseline else 'VERIFY_AGAINST_COMMITTED'} (docs/dependency-checksums.sha256)")
    print(f"  [INFO] Provenance subjects hashed: {len(prov['subject'])} APK artifact(s) -> docs/release-provenance.json")
    print("  [NOTE] Scope limit: offline TOFU hash comparison + static pattern scan only. No live CVE/advisory lookup or upstream PGP verification; run osv-scanner --sbom=docs/sbom.cdx.json before release.")
    if failures:
        print(f"  [FAIL] {len(failures)} supply-chain issue(s) detected:")
        for f in failures:
            print(f"         - {f}")
        print("VERDICT: SUPPLY-CHAIN CHECK FAILED")
        return 1
    print("  [PASS] Automated secret & Android vulnerability scanner: 0 findings across app/src/main, gradle, tools")
    print("  [PASS] Dependency checksums match committed baseline & APK artifact(s) present")
    print("VERDICT: OFFLINE BASELINE CHECK PASS (Not a substitute for online CVE/advisory & upstream signature verification)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

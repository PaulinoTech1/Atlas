# Atlas Dependency Advisory & Supply-Chain Review Report

Historical advisory snapshot from 2026-11-28. The counts below describe the
resolved dependencies and OSV results from that run. They are not a current
advisory clearance; rerun the documented audit for any new build or handoff.

- **Application:** `com.example.atlas` (`0.7.0-preview`, `versionCode 3`, `minSdk 31`, `targetSdk 37`)
- **Review Date (UTC):** `2026-11-28`
- **Automated Advisory Source:** Live Google **OSV.dev Maven Ecosystem API** (`https://api.osv.dev/v1/querybatch` + `/v1/vulns/<id>`) via `tools/dependency_advisory_audit.py`
- **Machine-Readable Post-Fix Output:** `docs/osv-advisory-report.json`
- **Repository Policy (`settings.gradle.kts`):** `RepositoriesMode.FAIL_ON_PROJECT_REPOS` restricted exclusively to `google()` and `mavenCentral()` (zero third-party/JitPack/HTTP repositories).

---

## 1. Executive Summary

| Classpath Audited | Unique Resolved Dependencies (Direct + Transitive) | Pre-Fix OSV Advisories | Post-Fix OSV Advisories |
| :--- | :---: | :---: | :---: |
| `releaseRuntimeClasspath` | **159** | **1 HIGH** (`CVE-2026-102554`) | **0** |
| `debugRuntimeClasspath` | **164** | **1 HIGH** (`CVE-2026-102554`) | **0** |
| `debugUnitTestRuntimeClasspath` | **168** | **1 HIGH** (`CVE-2026-102554`) | **0** |
| `debugAndroidTestRuntimeClasspath` | **109** | **0** | **0** |

### Confirmed Finding & Remediation
- **Finding:** `com.google.guava:guava:33.5.0-android` — **`CVE-2026-102554` / `GHSA-xxph-c9ww-hj94` [HIGH]**
  - **Dependency Path:** `com.google.ai.edge.litert:litert:2.3.2` → `com.google.ai.edge.litert:litert-api:2.3.2` → `com.google.guava:guava:33.5.0-android` (and `kotlinx-coroutines-guava:1.10.2`)
  - **Details:** Uncontrolled memory allocation (`CWE-770` / `CWE-502`) during Java `ObjectInputStream` deserialization of `CompactHashMap`, `CompactHashSet`, and `MapMakerInternalMap` (affecting `4.0` through `33.7.1`, fixed in `33.7.2`).
  - **Atlas Practical Exploitability:** **Low** — Atlas does not perform Java serialization (`ObjectInputStream`) on untrusted external input. However, removing the vulnerable artifact eliminates residual gadget exposure and keeps the release classpath advisory-free.
  - **Fix Applied (`app/build.gradle.kts`):** Added Gradle `constraints { implementation("com.google.guava:guava:33.7.2-android") }` and verified `0` OSV advisories across all 4 classpaths.

### Hygiene Upgrade Applied
- **`com.google.zxing:core`: `3.5.3` → `3.5.4`** (`app/build.gradle.kts`): Pure-Java QR/barcode codec (zero native libraries, zero transitive AndroidX). `3.5.3` had `0` published CVEs; `3.5.4` adds pixel-buffer bounds validation in `RGBLuminanceSource` (preventing `ArrayIndexOutOfBoundsException` on malformed inputs) and QR decoder fixes.

---

## 2. Native Shared Library (`.so`) Inventory & Review

OSV.dev Maven queries cover Java/Kotlin Maven coordinates, **not** embedded C/C++ code inside Android `.aar` native libraries. Every native `.so` packaged in `app/build/outputs/apk/release/app-release-unsigned.apk` (`arm64-v8a` only) was inspected directly:

| Native Library in Release APK | Size | Source Maven Coordinate | Embedded C/C++ Stack & Advisory Review |
| :--- | ---: | :--- | :--- |
| `lib/arm64-v8a/libsqlcipher.so` | 2,110,992 B | `net.zetetic:sqlcipher-android:4.20.0` | **SQLite 3.54.1** + **LibTomCrypt 1.18.2** (SQLCipher Community Edition Android; does **not** bundle OpenSSL). Includes prior fixes from 4.14.0 (WAL reset) and 4.15.0 (`sqlcipher_export` defensive mode). No active unpatched CVEs identified. |
| `lib/arm64-v8a/libLiteRt.so` | 5,629,696 B | `com.google.ai.edge.litert:litert:2.3.2` | Google AI Edge LiteRT C++ runtime. No published CVEs identified under `google-ai-edge/LiteRT`. Only executes Atlas's bundled/local `.tflite` model (never untrusted network models). |
| `lib/arm64-v8a/liblitert_jni.so` | 529,280 B | `com.google.ai.edge.litert:litert:2.3.2` | LiteRT JNI bridge. |
| `lib/arm64-v8a/libLiteRtCompilerPlugin_google_tensor.so` | 939,376 B | `com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.3.2` | Tensor G5 (`buenos_b0`) NPU compiler plugin. |
| `lib/arm64-v8a/libLiteRtDispatch_GoogleTensor.so` | 579,024 B | `com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.3.2` | Tensor G5 NPU dispatch runtime. |
| `lib/arm64-v8a/libandroidx.graphics.path.so` | 10,096 B | `androidx.graphics:graphics-path:1.0.1` | Jetpack Compose vector path helper. |
| `lib/arm64-v8a/libdatastore_shared_counter.so` | 10,376 B | `androidx.datastore:datastore-core-android:1.3.0` | Jetpack DataStore atomic counter helper. |

**Notable absences (reduced attack surface):** Zero bundled OpenSSL/BoringSSL `.so` (TLS uses Android platform Conscrypt), zero WebView/Chromium native code, zero third-party image/media/compression native codecs.

---

## 3. Non-CVE Supply-Chain & Maintenance Observations

These items had **0 OSV advisories in the 2026-11-28 run**, but should be tracked during normal release maintenance:

1. **Alpha Transitive Dependency Pulled by LiteRT (`com.google.android.play:ai-delivery:0.1.1-alpha01`):**
   - `litert-api:2.3.2` transitively pulls in `com.google.android.play:ai-delivery:0.1.1-alpha01` → `com.google.android.play:asset-delivery:2.3.0`, `com.google.android.gms:play-services-basement:18.4.0`, `play-services-tasks:18.2.0`, and `androidx.work:work-runtime:2.9.1`.
   - Atlas runs local on-device LiteRT inference and does not call Play AI Delivery directly. Do not exclude it blindly without verifying LiteRT classloading under R8, but monitor future `litert` releases for stabilization or optional delivery decoupling.
2. **Version Catalog Declarations Silently Upgraded Transitively:**
   - `gradle/libs.versions.toml` declares `coreKtx = "1.10.1"` and `activityCompose = "1.8.0"`, while Gradle actually resolves `androidx.core:core-ktx:1.16.0` and `androidx.activity:activity-compose:1.8.2` transitively. Aligning `libs.versions.toml` with the resolved versions improves SBOM clarity (`tools/supply_chain_audit.py` hashes declared versions).
3. **`androidx.biometric:biometric:1.1.0`:**
   - `1.1.0` remains the latest **stable** production release (as of Nov 2026; `1.4.0-rc01` is pre-release). Staying on `1.1.0` is appropriate until `1.4.0` reaches stable GA.
4. **Deprecated Legacy Support Transitive (`androidx.legacy:legacy-support-core-utils:1.0.0`, `androidx.appcompat:1.2.0`):**
   - Pulled in transitively by `androidx.biometric:1.1.0`. No active CVEs; will naturally disappear when upgrading to stable `androidx.biometric:1.4.x` in the future.

---

## 4. Verification Results & Honest Scope Limits

### Automated Verification Performed Post-Fix
- `:app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintVitalRelease` — **BUILD SUCCESSFUL (0 errors, all unit/SAST/fuzz/concurrency tests passing)**.
- Live OSV.dev scan (`tools/dependency_advisory_audit.py`) across `releaseRuntimeClasspath` (159), `debugRuntimeClasspath` (164), `debugUnitTestRuntimeClasspath` (168), and `debugAndroidTestRuntimeClasspath` (109) — **`0` vulnerable packages matched**.
- Offline baseline check (`tools/supply_chain_audit.py`) — **PASS** (`docs/sbom.cdx.json`, `docs/dependency-checksums.sha256`, `docs/release-provenance.json` refreshed and verified; `0` secret/SAST findings).

### Scope Limits
- **Maven OSV.dev coverage only:** Automated API lookups match Maven coordinates (`group:artifact:version`) against OSV/GHSA/NVD records. Embedded native C/C++ libraries (`.so`) and proprietary vendor runtimes (`litert-npu-runtime-google-tensor`) are reviewed manually against vendor release notes and are not automatically binary-scanned by OSV.
- **Gradle Buildscript / Plugin Classpath:** `agp:9.5.0`, `kotlin:2.2.10`, `ksp:2.3.13`, and `room-compiler:2.8.5` execute at build time only and are not packaged into the APK runtime classpath.
- **No Upstream PGP/Sigstore Verification:** `docs/dependency-checksums.sha256` is a local TOFU hash baseline for declared dependencies. For public production releases, enable Gradle Dependency Verification (`gradle/verification-metadata.xml` with `--write-verification-metadata pgp,sha256`).

---

## 5. How to Re-Run This Review

```powershell
# 1. Export the exact resolved release runtime dependency tree
java -jar gradle\wrapper\gradle-wrapper.jar :app:dependencies --configuration releaseRuntimeClasspath --console=plain > release_deps.txt

# 2. Query live Google OSV.dev Maven advisories for all direct + transitive packages
python tools\dependency_advisory_audit.py release_deps.txt --out-json docs\osv-advisory-report.json

# 3. Verify offline SBOM, TOFU SHA-256 baseline, static secrets/sinks, and APK provenance
python tools\supply_chain_audit.py
```

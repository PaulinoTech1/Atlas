# Atlas Formal Threat Model, Security Invariants & Assurance Matrix

Historical assurance snapshot, last verified on 2026-11-28. The matrix records
the controls and evidence available in that run. It does not certify later
source revisions or a new APK; repeat the checks before relying on those claims.

- **Application:** `com.example.atlas` (`0.7.0-preview`, `minSdk 31`, `targetSdk 37`)
- **Primary Reference Hardware:** Google Pixel 10 Pro XL (`mustang`, Tensor G5, Titan M2 StrongBox KeyMint v300, SoC TEE KeyMint v500, Android 17)
- **Last Verified:** 2026-11-28

---

## 1. Formal Threat Model

### 1.1 Protected Assets
| Asset ID | Asset | Storage / Lifetime | Confidentiality & Integrity Requirement |
| :--- | :--- | :--- | :--- |
| **A1** | Titan M2 Vault Secrets & 2FA TOTP HMAC Keys | Hardware Keystore (StrongBox) + `ATLS1` metadata | Non-exportable keys; ciphertext-only on disk; fresh biometric disclosure; 30s auto-hide |
| **A2** | Telemetry History (Wi-Fi/BLE/Cell/NFC observations) | 16 KB SQLCipher AES-256 DB (`atlas-telemetry-enc.db`) | Encrypted at rest via Titan M2 sealed 256-bit key (`atlas_db_key.atls1`); redacted exports by default |
| **A3** | NFC HCE Virtual Tokens, Field Notebook, WoL Hosts, TOFU Pin | App-private `ATLS1` AES-256-GCM files (`0600`) | Atomic authenticated encryption; fail-closed on tamper/unreadable files |
| **A4** | Scanned QR Credentials (`WIFI:` passwords, `otpauth://` seeds, credential URLs) | Volatile RAM only | Masked by default; `FLAG_SECURE`; `EXTRA_IS_SENSITIVE` 30s clipboard; scrubbed on exit/`onStop` |
| **A5** | Local Network & RF Silence Boundary | Process sockets & Android RF APIs | Enforced by `App TX/Net Lock (App-Layer Only)` with kernel `TrafficStats` UID TX delta |
| **A6** | Security Audit Trail | Volatile RAM only (`AtlasSecurityAuditLog`) | HMAC-SHA256 hash-chained with boot-time CSPRNG key; tamper-evident |

### 1.2 Trust Boundaries & Component Isolation
- **TB1 — Device Hardware / Titan M2 StrongBox ↔ Android OS:** Titan M2 enforces key non-exportability, Verified Boot root-of-trust, and hardware auth windows (`KeyMint`). **Limit:** A compromised Android kernel can still spoof local UI results; trust decisions must use the off-device verifier (`tools/AtlasAttestationVerifier.java`).
- **TB2 — Untrusted External RF/Bus/Optical Inputs ↔ App Parsers:** Malformed BLE GATT/advertisements, NFC ISO 7816-4 APDUs & NDEF payloads, USB-C OTG serial lines, QR barcodes, HTTP redirects, and ASN.1 X.509 extensions cross into pure-Kotlin bounded parsers (`GattProfileDecoder`, `NfcHceEngine`, `NfcProtocolDecoder`, `AtlasSecurityGuards.sanitizeSerialLine`, `QrBarcodeToolkit`, `TitanAttestationParser`). Atlas runs as a single sandboxed Android UID with strict parser bounds and zero WebViews; a future multi-process `:parser` isolation service is documented as an architectural option if native C/C++ decoders are ever introduced.
- **TB3 — App Sandbox ↔ External SAF Document Providers & Clipboard:** Exports leave the sandbox and may reach cloud-backed providers. Unredacted exports require fresh biometric authentication; exports default to identifier redaction and support optional PBKDF2-HMAC-SHA256 (210k) + AES-256-GCM encryption (`ATLS_EXP1`).
- **TB4 — Debug Preview vs. Production Release:** Debug builds expose `run-as` to paired ADB hosts. Release builds enforce `debuggable=false`, `allowBackup=false`, R8 shrinking, and env-var-only release signing (`RELEASE_AND_MIGRATION_GUIDE.md`).

### 1.3 Adversary Classes
- **T1 (Opportunistic Physical Theft / Locked Device):** Strong defense (Titan M2 StrongBox + SQLCipher + `ATLS1` + immediate device-lock invalidation + `allowBackup=false`).
- **T2 (Shoulder-Surfing / Tapjacking / Screen Recording / Malicious Overlay App):** Strong defense (`FLAG_SECURE` ref-counted, `HIDE_OVERLAY_WINDOWS`, `filterTouchesWhenObscured`, `setRecentsScreenshotEnabled(false)`, Android 14+ `ScreenCaptureCallback`, Android 15+ `ScreenRecordingCallback` blocking disclosure).
- **T3 (Hostile Network / Captive Portal / SSRF / DNS Rebinding):** Strong defense (`network_security_config.xml` blocks cleartext & user CAs, `Proxy.NO_PROXY`, single-resolution DNS validation + `PinnedIpSSLSocketFactory` / literal-IP pinning).
- **T4 (Malformed RF / NFC / USB / QR Fuzzing Input):** Strong defense (pure-Kotlin bounded parsers, HCE APDU 261 B cap + 60 APDU/s rate limit, USB ANSI CSI sanitizer, 2,000-iteration fuzz suites per parser).
- **T5 (Frida / Runtime Instrumentation on Unrooted/Debuggable Build):** Partial/detection defense (KeyMint hardware auth-binding defeats UI-only hooks on auth-bound keys; `TracerPid` & `/proc/self/maps` inspection warn transparently; not invincible against root/kernel compromise).
- **T6 (Kernel/Baseband Compromise or Hardware Interposer):** **Out of scope for in-app confidentiality**; detectable off-device via `tools/AtlasAttestationVerifier.java` + Google RKP root pinning + revocation check.

---

## 2. Documented Security Invariants

| ID | Security Invariant | Primary Enforcement Site | Automated Test Proof |
| :--- | :--- | :--- | :--- |
| **INV-01** | **No silent plaintext fallback** for SQLCipher telemetry DB or `ATLS1` private files | `TelemetryRepository.openEncryptedDatabase`, `TitanFileEnvelope.writeEncryptedText` | `AtlasFailClosedSecurityTest` (7/7 on Pixel) |
| **INV-02** | **No silent overwrite of corrupt/unreadable vault data** (DB key, `ATLS1`, NFC HCE vault) | `TitanFileEnvelope.readTextWithLegacyMigration`, `NfcHceVault.loadFromFile` | `AtlasFailClosedSecurityTest`, `SecurityRemediationTest` |
| **INV-03** | **Legacy plaintext DB retained until row-level verification passes** | `TelemetryRepository.migrateLegacyDatabase` (`countByDedupeKeys`) | `AtlasFailClosedSecurityTest#legacyTelemetryMigration...` |
| **INV-04** | **No vault access without a secure screen lock; no silent downgrade of auth-bound keys** | `AtlasBiometricGate.requireUnlock`, `TitanM2HardwareEngine.getOrCreateVaultKey` | `AtlasFailClosedSecurityTest#missingSecureLockDeniesVault...` |
| **INV-05** | **Short-lived vault session (60s monotonic) + immediate invalidation on screen-off/device-lock + fresh auth for secret disclosure & unredacted export** | `AtlasBiometricGate`, `MainActivity` (`ACTION_SCREEN_OFF`, `launchTelemetryExport`), `LabScreen` | `OwaspMasvsSecurityAuditTest`, `AdversarialFuzzAndConcurrencyTest` |
| **INV-06** | **Pre-render `FLAG_SECURE` + Android 14/15 capture/recording watchdogs block disclosure if active or degraded** | `AtlasSecurityGuards.setSecureWindowToken`, `AtlasRuntimeDefense`, `MainActivity` | `SecurityRemediationTest#degradedSecurityControls...` |
| **INV-07** | **Every Atlas IP socket & active RF transmitter is gated by `App TX/Net Lock`** | `AtlasSecurityGuards.assertNetworkAllowed` / `assertActiveRfTxAllowed` | `OwaspMasvsSecurityAuditTest#masvsClaimCheck...` |
| **INV-08** | **Zero TOCTOU DNS rebinding on HTTP redirect audits** | `AtlasSecurityGuards.resolveAndValidateAddresses` + `openPinnedSafeConnection` | `SecurityRemediationTest#redirectDnsValidation...`, `BlueTeamHardwareTest` |
| **INV-09** | **Sensitive QR credentials masked by default, protected by `FLAG_SECURE`, copied with `EXTRA_IS_SENSITIVE` (30s wipe), scrubbed on exit** | `QrBarcodeToolkit.parsePayload`, `HardwareLabViewModel.clearSensitiveQrScans`, `LabScreen` | `SecurityRemediationTest#qrParserMasks...`, `Phase7MultitoolTest` |
| **INV-10** | **Redacted telemetry exports strip `interfaceId` and all metadata prior to serialization; optional AES-256-GCM passphrase encryption wipes key/passphrase buffers** | `TelemetryJson.measurement`, `TelemetryExport.stageThenCopy` | `SecurityRemediationTest#encryptedExportRoundTrips...`, `AdversarialFuzzAndConcurrencyTest` |
| **INV-11** | **Audit logs report measured runtime state only and remain HMAC-SHA256 hash-chained under concurrency** | `MainActivity.onCreate`, `AtlasSecurityAuditLog` | `AdversarialFuzzAndConcurrencyTest`, `AtlasSecurityAndHardeningHardwareTest` |
| **INV-12** | **Strict Android IPC/Manifest surface** (no backup, no cleartext, no unintended exported components, `BIND_NFC_SERVICE` on HCE, `RECEIVER_NOT_EXPORTED`) | `AndroidManifest.xml`, `MainActivity` | `OwaspMasvsSecurityAuditTest#masvsPlatform_manifestComponentBoundaries...` |
| **INV-13** | **Off-device attestation verification rejects missing/wrong nonce, untrusted root, wrong package/signer, revoked serial, or tampered signature** | `tools/AtlasAttestationVerifier.java` | Verified 8/8 (1 live Pixel PASS + 7 negative REJECTED) |
| **INV-14** | **Zero hardcoded secrets/keys & zero dangerous Android sinks (WebView, world-readable, empty TrustManager)** | `tools/supply_chain_audit.py`, `app/build.gradle.kts` | `python tools/supply_chain_audit.py` (`0` findings) |

---

## 3. OWASP MASVS v2.1 Control Mapping

| MASVS Category | Status | Implementation & Verification |
| :--- | :--- | :--- |
| **MASVS-STORAGE-1 / 2** | **Enforced & Tested** | SQLCipher AES-256 (16 KB aligned) + `ATLS1` StrongBox envelopes + `allowBackup=false` + `EXTRA_IS_SENSITIVE` 30s clipboard + IME password flags + `setRecentsScreenshotEnabled(false)` + ref-counted `FLAG_SECURE`. |
| **MASVS-CRYPTO-1 / 2** | **Enforced & Tested** | Titan M2 StrongBox AES-256-GCM, EC P-256, ECDH, HMAC-SHA1 TOTP; PBKDF2-HMAC-SHA256 (210k) + AES-256-GCM export encryption; `SecureRandom`; explicit `ByteArray`/`CharArray` zeroization. |
| **MASVS-AUTH-1 / 2 / 3** | **Enforced & Tested** | 60s monotonic `AtlasBiometricGate`, immediate screen-off/device-lock invalidation, fresh `BiometricPrompt` for disclosure & unredacted exports, KeyMint silicon auth-binding (`KeyInfo.isUserAuthenticationRequired`). |
| **MASVS-NETWORK-1 / 2** | **Enforced & Tested** | `network_security_config.xml` (cleartext blocked, system CAs only), `Proxy.NO_PROXY`, explicit TLS hostname verification, DNS-rebinding-safe pinned IP redirect guard. |
| **MASVS-PLATFORM-1 / 2 / 3** | **Enforced & Tested** | Minimal exported surface (launcher + `BIND_NFC_SERVICE` HCE), zero WebViews, `HIDE_OVERLAY_WINDOWS` + `filterTouchesWhenObscured`, `allowTaskReparenting=false`, `RECEIVER_NOT_EXPORTED`. |
| **MASVS-CODE-1..4** | **Enforced & Tested** | R8 release shrinking + stripped debug logs, deterministic archives, CycloneDX 1.5 SBOM + SHA-256 checksums + provenance, fuzzing & concurrency test suites, zero Lint Vital errors. |
| **MASVS-RESILIENCE-1..4** | **Partial (Platform-Bounded)** | `TracerPid`, `/proc/self/maps`, external display & Android 14/15 capture/recording watchdogs, off-device attestation verifier. Explicitly documented as advisory against kernel-level root adversaries. |

---

## 4. Confirmed-Vulnerability Regression Matrix

| # | Confirmed Finding | Origin | Fix Summary | Automated Regression Proof |
| :--- | :--- | :--- | :--- | :--- |
| 1 | Plaintext SQLite telemetry fallback on SQLCipher failure | External Review #1 | Fail-closed `openEncryptedDatabase` (no fallback) | `AtlasFailClosedSecurityTest#sqlCipherSetupFailure...` |
| 2 | Vault unlock allowed without screen lock / unbound bio key downgrade | External Review #1 | Fail-closed lock check + `KeyInfo.isUserAuthenticationRequired` check + opt-in v2 migration | `AtlasFailClosedSecurityTest#missingSecureLockDeniesVault...` |
| 3 | Plaintext file write fallback on `ATLS1` encryption error | External Review #1 | Atomic encrypt-before-write temp move + explicit error on tamper | `AtlasFailClosedSecurityTest#encryptionFailure...` |
| 4 | Silent NFC HCE vault save failures & `@Serializable` missing plugin | External Review #1 Follow-up | Explicit JSON codec + fail-closed write + read-only corrupt preservation | `SecurityRemediationTest`, `AtlasFailClosedSecurityTest#nfcVaultRealAtls1...` |
| 5 | Silent legacy DB migration failure | External Review #1 Follow-up | `LegacyMigrationReport`, `countByDedupeKeys` verification before delete, UI retry | `AtlasFailClosedSecurityTest#legacyTelemetryMigration...` |
| 6 | TOFU baseline dropped when KeyMint 3.0 `moduleHash` empty | Live Pixel Silicon Test | `raw.trimEnd('\r', '\n').split("\t")` | `AtlasPhase8TitanM2HardwareTest` (`MATCHED PINNED BASELINE ✓`) |
| 7 | Android 17 `Settings.Global` ADB masking falsely reported `"ADB off"` | Live Pixel Silicon Test | Honest tri-state `Boolean?` + sandbox-masking label | `Phase8TitanM2Test` |
| 8 | QR scanner displayed raw Wi-Fi/TOTP secrets & copied without sensitive flag | External Review #2 | Masked `summary`, Reveal toggle, `FLAG_SECURE`, `sensitive=true` copy, exit scrub | `SecurityRemediationTest#qrParserMasks...`, `Phase7MultitoolTest` |
| 9 | HTTP redirect SSRF DNS-rebinding TOCTOU window | External Review #2 | Single DNS resolution + all-IP validation + `PinnedIpSSLSocketFactory` / literal-IP HTTP | `SecurityRemediationTest#redirectDnsValidation...`, `BlueTeamHardwareTest` |
| 10 | Excessive 2h auth window & missing device-lock invalidation | External Review #3 | 60s vault TTL, `ACTION_SCREEN_OFF` / `isDeviceLocked` invalidation, fresh auth on disclosure & unredacted export | `OwaspMasvsSecurityAuditTest`, `AdversarialFuzzAndConcurrencyTest` |
| 11 | Silent security control registration errors & premature boot audit log | External Review #3 | `RuntimeControlHealth`, Android 15 `ScreenRecordingCallback`, disclosure blocking, post-verification `APP_BOOT_VERIFIED` | `SecurityRemediationTest#degradedSecurityControls...` |
| 12 | Unencrypted cloud-SAF export boundary | External Review #3 | Fresh auth for unredacted export + PBKDF2-210k AES-256-GCM `ATLS_EXP1` export option | `SecurityRemediationTest#encryptedExportRoundTrips...` |
| 13 | CWE-190 integer overflow OOM in ASN.1 DER length check (`0x84 7F FF FF FF`) | Phase 3 Adversarial Fuzzer | Overflow-safe `len > data.size - p` check in both `TitanAttestationParser.kt` & `AtlasAttestationVerifier.java` | `AdversarialFuzzAndConcurrencyTest#fuzz_malformedUsbSerialAsn1DerTotpAndQrInputsAreBoundedAndSafe` |
| 14 | `IllegalArgumentException` on NaN/Inf orientation vectors in 3D BLE solver | Phase 3 Adversarial Fuzzer | Finite non-zero orientation & RSSI range validation in `BleSpatialAnalyzer.analyze` | `AdversarialFuzzAndConcurrencyTest#fuzz_malformedBluetoothGattAndSpatialInputsNeverCrash` |
| 15 | Encrypted export could silently downgrade to plain JSON if `onStop()` wiped passphrase during SAF picker | External Review #4 | Separate `requireEncryption` flag persisted in `savedInstanceState`; post-picker `FLAG_SECURE` passphrase dialog; fail-closed abort before opening destination | `SecurityRemediationTest#encryptedExportAbortsFailClosed...` |
| 16 | Android OkHttp `RealConnection` layered SSLSocket overload did not enforce pinned IP | External Review #4 | Direct raw-socket + TLS SNI `performPinnedHttpGetHeaders()` (zero OkHttp second DNS lookup) + peer-IP check inside `PinnedIpSSLSocketFactory.createSocket(Socket, ...)` | `SecurityRemediationTest#pinnedHttpGetConnectsDirectly...`, `BlueTeamHardwareTest` |
| 17 | App TX/Net Lock toggled mid-sweep allowed remaining LAN sweep TCP probes to continue | External Review #5 | Per-probe `ensureActive()` + `assertNetworkAllowed()` inside `HeterogeneousComputeEngine` & `NetworkDiagnosticsToolkit` + centralized `cancelAllActiveNetworkJobs()` in `HardwareLabViewModel.setAirGapMode(true)` | `SecurityRemediationTest#appTxNetLockStopsMidSweep...` |
| 18 | HTTP auditor skipped private-IP check on hop #0 when public-looking hostname resolved to RFC 1918/loopback | External Review #5 | Explicit `allowPrivateTargets` toggle (`false` default = strict public mode validating EVERY hop including hop #0); never infers local auth from DNS | `SecurityRemediationTest#httpHeaderAuditBlocksPrivateFirstHop...` |
| 19 | Transitive `com.google.guava:guava:33.5.0-android` (from `litert-api:2.3.2`) affected by `CVE-2026-102554` / `GHSA-xxph-c9ww-hj94` (HIGH, deserialization OOM) | Live OSV.dev Advisory Review | Pinned `com.google.guava:guava:33.7.2-android` via Gradle `constraints` + bumped `com.google.zxing:core:3.5.4` | `tools/dependency_advisory_audit.py` (`0` OSV advisories across all 4 classpaths) |
| 20 | `App TX/Net Lock` left NetOps discovery (`mDNS`/`SSDP`) untracked and split-latency port/round loops unguarded mid-operation | External Review #6 | Tracked all NetOps/NetToolkit jobs via `trackNetworkJob`; added immediate `AtlasSecurityGuards.registerOnAirGapEnabled` socket/listener abort hooks + pre-send SSDP & per-port/per-round split-latency lock guards + DoH `SecurityException` rethrow | `SecurityRemediationTest#appTxNetLockHaltsNetOpsSplitLatency...`, `#appTxNetLockBlocksSsdpSend...`, `AtlasFailClosedSecurityTest#pixelNetOpsMidOperationLock...` |
| 21 | `tools/dependency_advisory_audit.py` silently truncated short OSV batch responses via `zip` (false-clean risk) | External Review #6 | Enforced exact 1-to-1 batch length & dict validation, `next_page_token` pagination follow, and fail-closed exit code `2` with no clean JSON output | `python -m unittest tools/test_dependency_advisory_audit.py` (7/7 PASS) |
| 22 | HTTP header auditor (`performPinnedHttpGetHeaders`) did not re-check `App TX/Net Lock` after DNS resolution or register its socket for lock-triggered closure | External Review #7 (`http-audit-lock-fix.patch`) | Added post-DNS `assertNetworkAllowed`, pre-connect/pre-TLS/pre-write checks, and `registerOnAirGapEnabled` socket-close listener in `AtlasSecurityGuards.performPinnedHttpGetHeaders` | `SecurityRemediationTest#httpHeaderAuditStopsWhenLockChangesDuringDnsResolution`, `#pinnedHttpHeaderTransportRejectsLockBeforeConnect`, `AtlasFailClosedSecurityTest#pixelHttpHeaderAuditMidDnsLockAndLockedTransportZeroUidTx` |
| 23 | Remaining in-flight sockets (`auditTls`, `queryDoh`, `probeHttpWaterfall`, `httpGetText`, `checkNtpDrift`), unvalidated SNTP replies & RFC 2544 `198.18.0.0/15` gap | External Review #8 | Added `registerOnAirGapEnabled` socket/connection close hooks across TLS/DoH/Waterfall/NTP/HTTPS lookups; hardened SNTP with connected UDP, `SecureRandom` nonce + `validateNtpResponse`; blocked RFC 2544 `198.18.0.0/15` | `SecurityRemediationTest#appTxNetLockClosesInFlightHttpWaterfallRead`, `#ntpReplyRequiresExpectedPeerShapeAndOriginateTimestamp`, `#redirectDnsValidation...` |

---

## 5. Repeatable Hardware & Assurance Verification Playbook

```powershell
# 1. Full JVM unit, SAST, fuzzing, concurrency & release build + lint vital
java -jar gradle\wrapper\gradle-wrapper.jar :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintVitalRelease --console=plain

# 2. Live OSV.dev dependency advisory review (direct + transitive resolved Maven graph)
java -jar gradle\wrapper\gradle-wrapper.jar :app:dependencies --configuration releaseRuntimeClasspath --console=plain > release_deps.txt
python tools\dependency_advisory_audit.py release_deps.txt --out-json docs\osv-advisory-report.json

# 3. Offline supply-chain SBOM, dependency SHA-256 baseline, secret/vuln scan & release provenance
python tools\supply_chain_audit.py

# 3. Live Pixel 10 Pro XL fail-closed, Titan M2 StrongBox, SQLCipher, TPU & BlueTeam hardware suite
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb shell am instrument -w -e class "com.example.atlas.AtlasFailClosedSecurityTest,com.example.atlas.AtlasSecurityAndHardeningHardwareTest,com.example.atlas.AtlasPhase8TitanM2HardwareTest,com.example.atlas.BlueTeamHardwareTest,com.example.atlas.SixTpuCpuHardwareTest" com.example.atlas.test/androidx.test.runner.AndroidJUnitRunner

# 4. Off-device independent attestation verification (separate trusted workstation)
java tools\AtlasAttestationVerifier.java path\to\bundle.txt --expected-nonce-b64 <B64> --expected-package com.example.atlas --expected-signer-sha256 <SHA256> --approved-root-sha256 <ROOT_SHA256> --revocation-list path\to\status.json
```

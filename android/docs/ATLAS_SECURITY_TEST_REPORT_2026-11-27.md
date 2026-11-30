# Atlas security test report

- **Date:** 2026-11-27 (America/New_York)
- **Target:** `com.example.atlas` 0.7.0-preview (version code 3), Pixel 10 Pro XL, Android 17
- **Scope:** Three findings from the focused source and live-device security review, their fixes, and a data-preserving Pixel retest.
- **Overall result:** The three reported failure paths were addressed and passed focused tests in the installed debug build. This is not a comprehensive penetration test or proof that Atlas has no other vulnerabilities.

## Evidence and confidence

The baseline security scan reported three **medium-severity, high-confidence** findings based on source traces and a limited live check. Its report was stored outside this repository in a local `.codex` scan directory, so it is not available through this document. That scan is a **pre-fix snapshot**; its code excerpts and conclusions describe the old build.

| Finding | Pre-fix behavior | Current result | Confidence and limit |
| --- | --- | --- | --- |
| Plaintext telemetry fallback | A SQLCipher setup error opened legacy Room storage without an encryption factory; the status helper could infer success from a file's existence. | `TelemetryRepository.openEncryptedDatabase` now forces an encrypted open and propagates failure. A fault-injected native-load error did not create or alter the legacy database. | **High** for the injected path and inspected code. A real SQLCipher library/key failure on the data-bearing Pixel was not induced. |
| Vault gate without a secure lock | No secure lock granted an unlocked session; a requested biometric key could be silently replaced with an unbound key. | The gate denies and clears the session. Vault key acquisition rejects both bound and unbound use without a secure lock; existing biometric aliases are checked for Keystore authentication binding. | **High** for the injected no-lock branch. The Pixel's lock settings were not changed, and no old unbound biometric alias was deliberately created. |
| Plaintext file fallback | Envelope encryption exceptions wrote the original plaintext to app-private files. | Encryption completes before the destination is opened; a temporary ciphertext file is atomically moved into place. Injected encryption failure preserved an existing ciphertext file and created no new file. Tampered ciphertext is reported instead of treated as absent. | **High** for the tested failure paths. Real KeyStore hardware failure was not triggered on the data-bearing Pixel. |

Related data-integrity changes: unreadable existing database keys and encrypted files now stop the operation instead of being replaced; vault/TOTP metadata save errors propagate to the UI. NFC HCE's direct plaintext write fallback was removed. These related paths do not imply every caller reports storage errors correctly; see residual risks below.

## Test results

| Check | Result | Evidence and scope |
| --- | --- | --- |
| Debug build and JVM unit tests | **Passed** | Final `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest` build succeeded; 47 suites, 261 tests, 0 failures, 0 errors. |
| Android lint | **Passed with findings** | `:app:lintDebug` succeeded before the final small Keystore policy check; report contained 15 warnings and 4 hints, no errors. The final change compiled and passed JVM/Pixel tests; lint was not rerun after that change. |
| New Pixel failure-path tests | **Passed** | `AtlasFailClosedSecurityTest`: 4/4 tests. Covered encryption failure, tampered ciphertext, SQLCipher native-load failure, and injected absence of a secure device lock. |
| Existing Pixel security hardware test | **Passed** | `AtlasSecurityAndHardeningHardwareTest#sqlCipherAtls1RuntimeDefenseAndAppTxNetLockVerifyOnPixel`: 1/1 after updating its tamper assertion to the new explicit-error contract. Its first run against the changed contract failed; the corrected test passed. |
| Data-preserving installation and launch | **Passed** | `adb install -r` succeeded with the same debug signing certificate. The final app cold launched (`Status: ok`, process present). |
| Persistent storage preservation | **Passed for checked files** | Before/after SHA-256 matched for the sealed DB key, vault metadata, TOTP metadata, encrypted DB, and DB WAL. The `databases` directory contained only `atlas-telemetry-enc.db` and its WAL/SHM companions; no legacy plaintext DB appeared. The SHM file is transient and was not used as an integrity invariant. |
| Device posture | **Observed** | Verified Boot `green`, SELinux `Enforcing`, security patch `2026-11-05` at the review. These are device properties, not an app vulnerability assessment. |

The final local debug APK SHA-256 was `0D3871E97FE1DDD5F77A730FC7BF313823A2606E4BD64125A6642A82282E593F`. The certificate SHA-256 was `6c323ad905305ca6175973e15ca6e235a5ed12b5308db630a3a60645020ac617`. Installation succeeded; the final installed APK bytes were not independently pulled and hashed after installation.

## Recommended remediations

1. **Address silent NFC vault save failures before relying on HCE token persistence.** `NfcHceVault.persist` still catches and ignores storage exceptions (`app/src/main/java/com/example/atlas/acquisition/nfc/NfcHceVault.kt:282-288`), and JSON decode failure can select default tokens. Make token add/delete success depend on a confirmed encrypted write; show an error and preserve the prior state on failure. Reject unreadable or malformed existing token data rather than replacing it with defaults. This is a source-observed data-integrity risk, not a demonstrated plaintext exposure after the fix.
2. **Make legacy telemetry migration observable and recoverable.** `TelemetryRepository.migrateLegacyPlaintextDatabaseIfPresent` preserves the old file on failure but silently catches the exception (`app/src/main/java/com/example/atlas/telemetry/TelemetryRepository.kt:48-68`). Record a non-sensitive failure status, warn the user that a legacy plaintext database remains, retry safely, and verify migrated row counts before removing the old files. The tested Pixel had no legacy database, so this path remains untested on live data.
3. **Plan migration for any existing unbound biometric key.** The new code rejects an old key whose Keystore metadata lacks user-authentication binding. Keep the data untouched; use a controlled, authenticated export/re-encryption flow on a disposable test device before proposing a production migration. Do not silently recreate the key, which would strand ciphertext.
4. **Before distributing Atlas beyond this debug Pixel, build and validate a non-debuggable release.** This APK is debug signed; a paired ADB client can use `run-as` on debug builds. Plan the signing-identity and data migration explicitly, then verify an upgrade that retains user data. A different release signer cannot simply be installed over this debug package with `adb install -r`.
5. **If attestation will make a trust decision, use independent verification.** The reviewed in-app parser is useful as a local diagnostic but was not verified as a trusted off-device attestation verifier. Define a fresh challenge, validate the chain against approved roots, check certificate status and app/device binding, and test rejection cases. Until then, label its result as a local diagnostic rather than proof of device integrity.
6. **Extend negative testing on disposable environments.** Test actual no-lock behavior, corrupted or unavailable SQLCipher/KeyStore, failed NFC writes, and legacy DB migration with retained data. Keep destructive key and lock-setting experiments off the user's data-bearing Pixel. Review authorized redirect/DNS-rebinding scenarios separately; no active network probe was part of this retest.

## Limits and decision

The focused review examined selected security paths and one live endpoint. It did not run the full instrumented suite, independently verify attestation, exercise a real hardware failure, remove the Pixel's secure lock, perform active hostile-network testing, or prove release-build behavior. Some broad Titan tests were intentionally excluded because they create persistent keys or alter the attestation baseline. No plaintext legacy database or changed data-bearing file was observed on the Pixel during this retest.

**Decision:** The three reported defects are fixed with high confidence for the tested paths. Continue using this as a debug preview while addressing the residual items above. Do not claim an exhaustive security clearance or production release readiness from these results.

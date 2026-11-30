# Atlas Release, Signing & Data Migration Guide

This document defines the controlled release cutover, signing-identity migration, legacy unbound biometric key migration, and independent off-device attestation verification procedures for **Atlas (`dev.paulinotech.atlas`)**.

---

## 1. Non-Debuggable Release Build Validation

Debug builds set `android:debuggable="true"` (allowing an authorized ADB client to run `run-as dev.paulinotech.atlas`). Controlled professional development testing may use a debug build with that access understood. Before general release or field distribution:

1. **Build & shrink release APK:**
   ```powershell
   java -jar gradle\wrapper\gradle-wrapper.jar :app:assembleRelease :app:lintVitalRelease --console=plain
   ```
2. **Verify release APK security invariants** (zero `debuggable`, zero `allowBackup`, R8 minified, 16 KB page-aligned native libraries):
   - Confirm `android:debuggable` is absent or `false` in the compiled release manifest (`aapt2 dump badging` / `apkanalyzer manifest print`).
   - Confirm `android:allowBackup="false"` and `android:networkSecurityConfig` are intact.
   - Confirm `Security & Trust Dossier (Paranoia HUD)` reports `Build Mode: RELEASE (debuggable=false ✓)` and `adb shell run-as dev.paulinotech.atlas id` fails with `Package 'dev.paulinotech.atlas' is not debuggable`.

---

## 2. Signing-Identity Cutover & Data Preservation

Android **forbids** installing an APK signed with a new release keystore over an existing debug-signed installation (`adb install -r` fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`).

### Safe Cutover Plan (Zero Data Loss)
1. **Before uninstalling the debug build:**
   - Export Room telemetry JSON via **History → Export** (encrypted / redacted as desired).
   - Export Field Notebook Markdown / JSON snapshots.
   - Manually record or migrate any Titan M2 Vault secrets, 2FA TOTP seeds, and NFC HCE tokens (hardware-bound Keystore keys are tied to the signing certificate & UID and cannot be copied across signers).
2. **Sign the release build** with a dedicated, hardware-backed or offline-protected release keystore (never reuse `~/.android/debug.keystore`).
3. **Install the release-signed APK** on a clean or disposable test device first, verify cold start, SQLCipher DB mount (`atlas-telemetry-enc.db`), `ATLS1` envelope creation, `run-as` denial, and 14-point attestation `[709]` matching the release signing certificate SHA-256.
4. **Future release-to-release upgrades:** Keep the same release signing key (or Google Play App Signing / APK Signature Scheme v3 key rotation) so `adb install -r` / store updates preserve SQLCipher telemetry, `ATLS1` files, and Titan M2 keys in place.

---

## 3. Controlled Migration for Legacy Unbound Biometric Vault Keys

Current Atlas builds enforce `KeyInfo.isUserAuthenticationRequired == true` for `atlas_titan_m2_vault_bio2h_aes256` and refuse to downgrade or silently recreate an existing unbound key (leaving encrypted vault data untouched).

If an older build ever created an unbound `atlas_titan_m2_vault_bio2h_aes256` alias:
1. **Detect read-only:** Call `TitanM2HardwareEngine.inspectBioVaultKeyBinding(ctx)`. It returns `UNBOUND_LEGACY_MIGRATION_REQUIRED` without modifying keys or ciphertext.
2. **Rehearse on a disposable device first** before running on any data-bearing phone.
3. **Execute controlled two-phase migration:**
   - Require an enrolled screen lock + fresh `AtlasBiometricGate` unlock + explicit user confirmation.
   - Invoke `TitanM2HardwareEngine.migrateUnboundBioVaultKey(ctx, confirmedAfterBiometricAuth = true)`:
     1. Provisions a new hardware key under `atlas_titan_m2_vault_bio2h_v2_aes256` with `setUserAuthenticationRequired(true)` and verifies `KeyInfo.isUserAuthenticationRequired == true` **before** modifying any vault entry.
     2. Decrypts legacy Bio-2h entries, re-encrypts each under `Bio-2h-v2` (zeroizing plaintext `ByteArray` buffers in `finally`), atomically saves `atlas_titan_vault.tsv` via `TitanFileEnvelope.writeEncryptedText`, and verifies read-back count.
     3. Only after verified save removes the legacy unbound alias. If any step fails, the old key and vault file remain completely untouched.

---

## 4. Independent Off-Device Attestation Verification

The in-app **Attest** screen is explicitly labeled a **Local Hardware Diagnostic** — never sole proof of device integrity, because a compromised OS kernel could forge local UI results.

Whenever Atlas attestation is used to make a real trust decision:
1. Generate a fresh 32-byte challenge on the separate trusted verifier machine.
2. Export the **Portable Attestation Bundle** from Atlas to the trusted machine.
3. Download Google's latest Key Attestation revocation list (`https://android.googleapis.com/attestation/status`) if online verification is part of your policy.
4. Run the standalone, zero-dependency verifier:
   ```bash
   java tools/AtlasAttestationVerifier.java path/to/bundle.txt \
     --expected-nonce-b64 <BASE64_CHALLENGE> \
     --expected-package dev.paulinotech.atlas \
     --expected-signer-sha256 <RELEASE_CERT_SHA256_HEX> \
     --approved-root-sha256 <GOOGLE_ROOT_CA_SHA256_HEX> \
     --revocation-list path/to/status.json
   ```
   Exit code `0` confirms `VERIFIED PASS`; exit code `1` rejects with exact failing checks.

# ADR 0001: Encrypted database with a hardware-wrapped key

Status: accepted · Applies to: `telemetry/TelemetryRepository.kt`, `security/TitanFileEnvelope.kt`

## Context

Saved measurements include Bluetooth addresses, Wi-Fi network identifiers, cell IDs and
timestamps. Together they can place a person at a location and time. Android's file-based
encryption protects them only while the phone is locked; once it is unlocked, anything that
can read the app's files can read the database. Backups would also copy it off the device.

## Decision

- Store measurements in Room over SQLCipher 4.20 (AES-256, whole-file encryption).
- Generate the database passphrase once: 32 bytes from `SecureRandom`, hex-encoded.
- Never store the passphrase in plain form. It is wrapped with AES-256-GCM by an Android
  Keystore key created with `setIsStrongBoxBacked(true)`. On the Pixel that key lives in the
  Titan M2 StrongBox; if StrongBox key generation fails, the Keystore falls back to a
  TEE-backed key. The wrapped passphrase is the app-private file `atlas_db_key.atls1`.
- At open, unwrap the passphrase into memory, give a copy to SQLCipher, and wipe the bytes.
- Fail closed. If the key file is unreadable or SQLCipher cannot open, Atlas reports an error
  and opens nothing. It never creates or falls back to a plaintext database.
- `android:allowBackup="false"`, so neither the database nor the wrapped key leaves the device
  through Android backup.

## Consequences

- A copy of the database file is useless without this device's Keystore key, and that key
  cannot be exported.
- The passphrase does exist in the app's memory for a moment each time the database opens.
  This design does not defend against a rooted device or code running inside the app process.
- Uninstalling the app destroys the Keystore key, so saved data is unrecoverable by design.
- Exports are the only way data leaves, and they are separately gated (redaction by default,
  optional passphrase encryption, biometric check for identifiers).

## Verified by

- `AtlasFailClosedSecurityTest.sqlCipherSetupFailureDoesNotOpenOrCreatePlaintextDatabase`
- `AtlasFailClosedSecurityTest.unreadableEncryptedFileIsPreservedAndReported`
- `AtlasFailClosedSecurityTest.encryptionFailureDoesNotCreatePlaintextOrReplaceExistingCiphertext`
- `OwaspMasvsSecurityAuditTest` (manifest backup and cleartext settings)

## Alternatives considered

- **Plain SQLite and file-based encryption only.** Simpler, but the data is readable whenever
  the phone is unlocked.
- **A Keystore key used directly by SQLCipher.** Not possible: SQLCipher needs raw key bytes,
  and Keystore keys are deliberately non-exportable. Wrapping a random passphrase is the
  standard way around that.

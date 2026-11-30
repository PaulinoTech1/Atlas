# Atlas RF

Native Kotlin / Jetpack Compose Android diagnostics foundation in the original
Android Studio project. Minimum API 31; compile/target API 37.

Atlas RF remains in development and is intended for professionals evaluating
and improving it in a controlled environment. The debug APK is intentionally
debuggable and uses an Android Debug signing certificate. A person or computer
with authorized ADB access to a device can inspect or change Atlas app files
and process state. Select devices and data with that access in mind. A debug
build and the focused security checks recorded in this repository do not
establish release readiness or a comprehensive security clearance.

The current source is version **0.7.0-preview**. Persistent **Overview**, **History**,
**Settings** and **Project** tabs keep the current tools accessible while showing
future work honestly. The Atlas launcher icon replaces the Android template icon.
The [usable-preview report](docs/USABLE_PREVIEW.md) records an older
`0.6.1-preview` run. Its results do not validate this version.
The [documentation status index](docs/README.md) identifies other historical
reports whose build, device, and dependency results apply to their recorded runs.

Phase 6 adds explicit local saves to Room, searchable/paged history, DataStore
retention preferences and versioned JSON exports through Android's file picker.
Collect on a radio screen, stop, then choose **History → Save session measurements**.
Choose **Settings → Export redacted JSON** to export. Device/network
identifiers and all metadata are removed by default; full export is explicit.
Unsaved histories remain temporary. Defaults are seven days and 10,000 measurement
records; retention also runs on storage initialization, history/settings entry,
save and export. No background collector or purge service is introduced.

Phase 4 adds explicit foreground cellular collection: LTE/NR signal values where
reported, cells and source ages, service/registration, subscription selection and
bounded report history. Physical coverage and unavailable metrics are recorded
in the Phase 4 report; a carrier 5G icon is not treated as an NR measurement.
The earlier Phase 3 adds Wi-Fi surveying with AP RSSI/frequency/channel/security,
source-age and cache labels, connection snapshots, bounded history and signal
charts. It honors Android scan restrictions and has explicit start/stop controls.
The earlier Phase 2 adds foreground BLE surveying with advertisement decoding,
RSSI/source timestamps, bounded in-memory history and start/stop controls.
Authorized GATT service enumeration, reads and notifications are implemented;
their physical verification status is recorded separately in the Phase 2 report.
Phase 5 adds explicit foreground NFC reader sessions, technical tag and NDEF
inspection, and user-entered ISO-DEP APDUs with a confirmation step. The Pixel
physically detected an authorized YubiKey 5C NFC in metadata-only mode. NDEF
content reading and ISO-DEP command exchange remain **NOT VERIFIED**.
Permissions, collection, saves and exports are initiated by user action.

- [Audit, inventories, permission/feasibility matrices and migration plan](docs/MIGRATION_REPORT.md)
- [Physical validation and remaining gates](docs/PHASE1_VALIDATION.md)
- [Phase 2 Bluetooth contract and validation](docs/PHASE2_BLUETOOTH.md)
- [Phase 3 Wi-Fi contract and validation](docs/PHASE3_WIFI.md)
- [Phase 4 cellular contract and validation](docs/PHASE4_CELLULAR.md)
- [Phase 5 NFC implementation and validation status](docs/PHASE5_NFC.md)
- [Phase 7 legacy integration boundary](docs/PHASE7_INTEGRATION.md)
- [Phase 8 validation and acceptance matrix](docs/PHASE8_VALIDATION.md)
- [WiFiman cellular API findings](docs/WIFIMAN_CELLULAR_COMPARISON.md)
- [Phase 6 storage/export contract, schema and validation](docs/PHASE6_STORAGE.md)
- [Architecture, module layout and dependency cycles](docs/ARCHITECTURE.md)
- [Permissions and the feature behind each one](docs/PERMISSIONS.md)
- [Decision records](docs/adr/)
- [Investigation: post-lock bytes and repeated-save rows](docs/investigations/2026-11-30-lock-bytes-and-repeat-save.md)
- [Releasing](docs/RELEASING.md)

Install SDK 37 and use the Gradle wrapper with a compatible JDK. The recorded
local build used Android Studio JBR 25. From PowerShell, adjust `JAVA_HOME` for
the machine in use:

```powershell
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
./gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew.bat :app:connectedDebugAndroidTest
./gradlew.bat :app:installDebug
```

Connected tests require an ADB-authorized, unlocked physical device. The permission
test denies the Nearby devices prompt on an installation without an existing
grant; it preserves a pre-existing grant. It does not change system radio settings.
Gradle's connected-test runner may remove test installations afterward; use
`installDebug` to leave the application installed. Do not use that runner against
an installation with saved telemetry you want to retain; install both APKs with
`adb install -r` and run `adb shell am instrument -w` directly instead. Storage
fixture tests use separate database/preferences files and preserve saved telemetry.

BLE acquisition tests are opt-in, require Nearby devices/precise location grants
through normal system dialogs and already-enabled Bluetooth/location services:

```powershell
./gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.paulinotech.atlas.BlePhysicalInstrumentedTest' '-Pandroid.testInstrumentationRunnerArguments.atlas.bleHardware=true'
```

This test passively observes advertisements and checks cleanup; it never connects
to a peripheral. Regular regression runs skip this opt-in physical test.

The Wi-Fi physical test similarly requires explicit opt-in and already-enabled
Wi-Fi/location services. It uses normal app permission dialogs and two spaced
scan requests, without changing connections or disabling throttling:

```powershell
./gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.paulinotech.atlas.WifiPhysicalInstrumentedTest' '-Pandroid.testInstrumentationRunnerArguments.atlas.wifiHardware=true'
```

Cellular physical testing is separately opt-in, using normal phone-status and
precise-location permission dialogs. It does not change network/SIM/radio modes:

```powershell
./gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.paulinotech.atlas.CellularPhysicalInstrumentedTest' '-Pandroid.testInstrumentationRunnerArguments.atlas.cellularHardware=true'
```

APK: `app/build/outputs/apk/debug/app-debug.apk` (development/debug signing).
The template is preserved in local Git commit `dcb39bb` and validated Phase 1 in
`e2939bf`, Phase 2 in `bd8b56f`, and Phase 3 in `f1241f5`. Those commits and
the linked phase reports are historical evidence for their recorded runs.

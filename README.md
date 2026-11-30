# Atlas

[![CI](https://github.com/PaulinoTech1/Atlas/actions/workflows/ci.yml/badge.svg)](https://github.com/PaulinoTech1/Atlas/actions/workflows/ci.yml)
![Android](https://img.shields.io/badge/Android-12%E2%80%9317-3DDC84)
![License: MIT](https://img.shields.io/badge/license-MIT-blue)

Atlas turns a Pixel's own radios into a field instrument. It reads Bluetooth, Wi-Fi, cellular,
NFC and camera data through public Android APIs, keeps every reading with its time and source,
saves what you choose to an encrypted database, and says plainly what it has and has not
verified on real hardware.

<p align="center">
  <img src="docs/images/overview.png" alt="Atlas RF overview screen listing the Bluetooth, Wi-Fi, cellular, NFC and optical tools" width="270">
  <img src="docs/images/ble-orientation-globe.png" alt="3D BLE orientation globe rendering signal strength against phone orientation" width="270">
</p>

## What is in this repository

| Part | Where | What it is |
|---|---|---|
| **Atlas RF** (Android app) | [`android/`](android/) | Kotlin and Jetpack Compose. BLE, Wi-Fi, cellular, NFC and camera acquisition; encrypted local history; on-device models on the Tensor G5 NPU. |
| **Arduino Uno expansion** | [`android/firmware/atlas_uno_r3`](android/firmware/atlas_uno_r3) | A USB-C OTG probe for the phone: ADC, digital pins, logic capture and a fast scope, over a line-based serial protocol. |
| **Network observatory** | [`atlaslib/`](atlaslib), [`native/`](native), [`static/`](static) | A local TCP service observatory: a Python host and a Rust engine with ARM64 assembly kernels. See [docs/OBSERVATORY.md](docs/OBSERVATORY.md). |

## Design decisions

- [**Encrypted database, hardware-wrapped key.**](android/docs/adr/0001-encrypted-database-with-hardware-wrapped-key.md)
  SQLCipher AES-256. Its random passphrase is wrapped by a StrongBox-backed Keystore key, and the
  app fails closed: it never falls back to plaintext.
- [**No background collection.**](android/docs/adr/0002-no-background-collection.md)
  Every radio session is started by a person, is bounded in time, and stops when its screen is left.
- [**Content-addressed rows.**](android/docs/adr/0003-content-addressed-measurement-rows.md)
  Each saved row is keyed by a SHA-256 of its stable fields, so saving twice inserts nothing.
- **App TX/Net Lock with a transmit gate.** Enabling the lock waits for any in-flight datagram
  and refuses every later one, so no packet can leave after the lock's baseline.
  [The investigation](android/docs/investigations/2026-11-30-lock-bytes-and-repeat-save.md)
  traces the 122 bytes this fixed to one SSDP datagram.
- [**Every permission justified.**](android/docs/PERMISSIONS.md) All 24 are mapped to a
  feature and to the code that uses them, and a test fails if the manifest drifts.

## Verified on a Pixel 10 Pro XL (Android 17)

| Verified on the device | Not verified yet |
|---|---|
| BLE scan: 296 observations in a 10-second run | NFC NDEF content and APDU exchange |
| Wi-Fi survey start and stop | BLE GATT service validation |
| Cellular collection with cells and reports | LTE and dual-SIM physical validation |
| NFC tag detection (authorized YubiKey, metadata only) | Wi-Fi RTT distance against a known distance |
| Optical camera capture start and stop | Arduino serial checks with a board attached |
| NetOps triage on the device | A full orchestrated device run after the Nov 30 fixes |

The app's **Project** tab shows the same split, and the
[documentation status page](android/docs/README.md) explains which reports describe earlier builds.

## Quality gates

| Gate | What runs | Where |
|---|---|---|
| Unit and screenshot tests | 313 JVM tests, including 5 Roborazzi screenshot tests | CI |
| Static analysis | Android lint and detekt for `:app` and `:core`. New code must be clean; the baseline holds 4,121 earlier findings in `:app` and 11 in `:core` | CI |
| Firmware | `arduino-cli compile` for `arduino:avr:uno` | CI |
| Observatory | rustfmt, `cargo test`, 77 Python tests and JavaScript syntax, on x86_64 (portable kernels) and arm64 (assembly kernels) | CI |
| On-device tests | 31 instrumented test classes through the AndroidX Test Orchestrator, one process per test | [`run-device-tests.ps1`](run-device-tests.ps1) on a Pixel |
| Arduino hardware | Compile, detect, optional flash, then read-only PING, INFO, ADC and DIG | [`arduino-hardware-check.ps1`](arduino-hardware-check.ps1), and an opt-in on-device test over OTG |

## Build and run

Requirements: Android Studio with JDK 21 or newer and SDK 37, and a phone with ADB authorized.

```powershell
cd android
./gradlew.bat :app:verifyRoborazziDebug :app:lintDebug :app:detekt :app:assembleDebug
```

| Task | Command |
|---|---|
| Build, verify the signer, install with `-r`, launch on the Pixel | `./push-hardware-check.ps1` |
| On-device tests, keeping app data | `./run-device-tests.ps1 -Hardware` |
| Arduino expansion check | `./arduino-hardware-check.ps1` (add `-Upload` to flash the firmware) |
| Re-record screenshots after an intended UI change | `./gradlew.bat :app:recordRoborazziDebug` |
| Signed release | [android/docs/RELEASING.md](android/docs/RELEASING.md) |

## Documentation

- [Android README](android/README.md) and [architecture](android/docs/ARCHITECTURE.md)
- [Threat model and invariants](android/docs/THREAT_MODEL_AND_INVARIANTS.md)
- [Permissions](android/docs/PERMISSIONS.md) and [decision records](android/docs/adr/)
- [Releasing](android/docs/RELEASING.md)
- [Network observatory](docs/OBSERVATORY.md), [its architecture](docs/architecture.md) and [failure codes](docs/failures.md)

## License

[MIT](LICENSE)

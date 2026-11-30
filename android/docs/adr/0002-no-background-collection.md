# ADR 0002: No background collection

Status: accepted · Applies to: every acquisition package, `AndroidManifest.xml`

## Context

Radio observations are personal data. A Bluetooth or Wi-Fi sighting can locate the phone's
owner and the people around them. Android also throttles background scanning (Wi-Fi scan
requests are limited, BLE scans are restricted when the app is not visible), so background
data would be patchy and its gaps hard to explain.

## Decision

- Collection happens only in the foreground, on the screen of the radio being used, after the
  person presses Start.
- Sessions are bounded: BLE scans run for 10, 20 or 30 s; cellular collection stops after its
  session limit; NFC reader sessions stop after 60 s.
- Leaving a radio's screen, or backgrounding the app, stops that radio's collection, and the
  card says so.
- The manifest removes `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` and
  `FOREGROUND_SERVICE_DATA_SYNC`, which libraries would otherwise merge in. There is no service
  that could keep collecting.
- Retention runs at defined moments (startup, entering History or Settings, save, export),
  not on a timer.

## Consequences

- Every saved record belongs to a session a person started, which keeps the data explainable.
- Atlas cannot monitor continuously. Continuous network observation is the job of the separate
  observatory in this repository, which runs on a host the user controls.
- Results depend on the person staying on the screen. Long walk-tests need the screen kept on.

## Verified by

- `CellularPhysicalInstrumentedTest`: report counts stay flat after manual stop, navigation
  away and backgrounding, and resuming does not restart collection.
- `BlePhysicalInstrumentedTest` and `WifiPhysicalInstrumentedTest`: scans stop and release
  their resources.
- `CapabilityInstrumentedTest`: the merged manifest contains no background permission.

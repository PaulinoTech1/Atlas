# Android architecture

Atlas RF is two Gradle modules today: `:core` and `:app`. This page describes the layers, the
measured dependencies between packages, and the order in which the remaining packages can
become modules.

## Layers

| Layer | Packages | Responsibility |
|---|---|---|
| UI | `ui`, `ui.viz`, `ui.theme` | Jetpack Compose screens and charts. Draw state, send user intent. Never touch a radio. |
| State | `*ViewModel` classes in each package | Publish an immutable `StateFlow` snapshot per feature: status, errors, bounded history. |
| Acquisition | `acquisition.bluetooth`, `.wifi`, `.cellular`, `.nfc`, `.optical`, `.lab` | Wrap Android APIs and turn callbacks into typed observations. |
| On-device models | `tpu` | LiteRT inference on the Tensor G5 NPU with a CPU fallback. |
| Storage | `telemetry` | Room over SQLCipher, normalisation, retention, export. |
| Security | `security` | App TX/Net Lock, biometric gate, file envelopes, runtime defense. |
| Core (`:core`) | `model`, `permissions`, `data` | Radio capability model, runtime-permission rules, capability repository. |

## Measured package dependencies

Counted as references to `dev.paulinotech.atlas.<package>` from each package's main sources,
including fully qualified names (2026-11-30):

| From | Lines | References to |
|---|---:|---|
| `acquisition` | 22,944 | security 73, tpu 31, model 5, permissions 3, telemetry 2 |
| `ui` | 11,113 | acquisition 98, model 16, security 10, tpu 10, replay 9, telemetry 7, data 1 |
| `security` | 1,372 | telemetry 2 |
| `tpu` | 1,243 | acquisition 26 |
| `telemetry` | 890 | security 7, acquisition 4, ui 2, app root 1 |
| `replay` | 210 | acquisition 6, ui 4, telemetry 2 |
| `data` | 123 | model 6, permissions 1 |
| `permissions` | 56 | model 2 |
| `model` | 45 | — |

`model`, `permissions` and `data` depend only on each other, so they moved to `:core` as they
are, with package names unchanged.

## Cycles that block the next modules

1. **security ↔ telemetry.** `AtlasRuntimeDefense` reads `TelemetryRepository` and
   `LegacyMigrationStatus` to report whether the database is encrypted. Fix: `security`
   defines a small `StorageStatusSource` interface and `telemetry` implements it.
2. **telemetry → ui and the app root.** `TelemetryViewModel` and `UnsavedData` format text
   with `ui.UiText`, and `TelemetryRepository.get` casts the context to `AtlasApplication`.
   Fix: move the formatting into `ui`, and inject the repository instead of looking it up.
3. **tpu ↔ acquisition.** `tpu` builds feature vectors from acquisition UI-state types
   (`WifiUiState`, `CellularUiState`, `BleObservation`, and others), while `acquisition.lab`
   calls `tpu` engines. Fix: `tpu` takes plain feature arrays, and feature extraction moves to
   the acquisition side.

## Order of the next splits

1. `:security`, after cycle 1. It is small (about 1,400 lines) and depends on nothing else.
2. `:telemetry`, after cycle 2. It then depends on `:core` and `:security` only.
3. `:tpu`, after cycle 3.
4. One module per radio under `:acquisition`, then `:app` keeps only UI, navigation and wiring.

Each step should keep the package names, move files with `git mv`, and pass the same checks
as CI: unit and screenshot tests, lint, detekt, and both APK builds.

# Atlas Bluetooth Spatial Intelligence (BSI) — Architecture, Math & Validation Report

Historical feature and validation record. Assurance and device results below
apply to the build and run described here; see [documentation status](README.md).

- **Package:** `com.example.atlas.acquisition.bluetooth.spatial` + `com.example.atlas.ui.BluetoothSpatialPanel` (integrated directly into `BluetoothScreen`)
- **Target Device:** Google Pixel 10 Pro XL (`mustang`, Tensor G5, Android 17 / API 37, unrooted, locked bootloader)
- **Operating Posture:** Foreground, operator-controlled, 100% offline core localization & replay for explicitly authorized test equipment. Zero covert tracking, zero address-randomization bypasses, zero fabricated precision.

---

## 1. Architecture & Coordinate Conventions

```mermaid
flowchart LR
    IMU["SensorManager (50 Hz Accel/Gyro/Mag/Baro/Lux/Step)"] --> POSE["InertialStateEstimator (Quaternion + ZUPT + Mag Gate + Baro)"]
    BLE["Existing BluetoothViewModel (AndroidBleScanner)"] --> RSSI["RssiFilterBank (Raw/Median/Hampel/EMA/1D Kalman)"]
    RNG["Existing PixelRangingMonitor (API 36+ BLE CS / UWB / RTT)"] --> FUSION["SpatialFusionEngine (Weighted LM-NLS + GDOP + Heatmap)"]
    OAI["Existing OpticalAssetViewModel (OAI Physical Assets)"] --> CORR["Optical-to-RF Correlation & Sync"]
    POSE --> FUSION
    RSSI --> FUSION
    FUSION --> UI["7-Mode BluetoothScreen (Discovery + 6 BSI Views)"]
    FUSION --> REPO["SpatialObservationRepository (TitanFileEnvelope ATLS1)"]
```

### Coordinate Systems (`QuaternionMath`)
- **Android Sensor / Device Body Frame:** `+X` right across screen, `+Y` up along screen, `+Z` outward perpendicular to screen.
- **Rear Camera Optical Frame:** `+X` right, `+Y` down, `+Z` forward out of rear lens (`deviceToCameraOptical(v) = (x, -y, -z)`).
- **Local World Frame (ENU):** `+X` East, `+Y` North, `+Z` Up (relative altitude from barometric baseline `P0`).

---

## 2. Timestamp Synchronization & Sensor Capability Registry

- **`SensorCapabilityRegistry`** enumerates all 16 Android motion/environmental sensors, Camera2 rear intrinsics & `SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME`, BLE LE, API 36/37 `RangingManager` (`BLE_CS`, `UWB`, `WIFI_STA_RTT`, `WIFI_NAN_RTT`), GNSS (opt-in, disabled by default), and optional lab microphone — distinguishing `OPERATIONAL`, `DEGRADED`, `PERMISSION_DENIED`, `UNSUPPORTED`, and `UNAVAILABLE`.
- **Monotonic Time Basis:** All Android `SensorEvent.timestamp` and `ScanResult.timestampNanos` values share the `SystemClock.elapsedRealtimeNanos()` monotonic domain; Camera2 compatibility is explicitly verified via `SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME` before cross-sensor alignment.

---

## 3. Estimation, Uncertainty & Anti-Fabrication Math

1. **Inertial Pose (`InertialStateEstimator`):**
   - Exact exponential-map quaternion gyroscope integration (`QuaternionMath.integrateAngularVelocity`) with complementary `RotationVector` / `GameRotationVector` fusion.
   - **Zero-Velocity Update (ZUPT):** stationary gravity + low-rate window zeroes residual velocity and updates online gyroscope bias.
   - **Magnetometer Disturbance Gate:** monitors total magnetic field magnitude against Earth nominal (`22..68 µT`); when near steel server racks/PSUs (`deviation > 8 µT`), flags `magneticDisturbanceDetected = true` and blocks magnetically corrupted heading updates.
   - **No Raw Accel Double-Integration:** uses hardware step-detector + heading odometry / visual displacement deltas with explicit monotonic uncertainty growth (`posUncertaintyM`).
2. **RSSI Filtering & Path-Loss (`RssiFilterBank`, `RssiPropagationModel`):**
   - Bounded 32-sample window per address preserving raw RSSI alongside Median, Hampel MAD outlier rejection, EMA, and 1D Adaptive Kalman output.
   - Configurable log-distance model (`RSSI(d) = A - 10 n log10(d/d0)`) with explicit environment presets (`Open Space`, `Office`, `Server Room / Metal Rack`, `Obstructed`) and asymmetric range uncertainty intervals.
3. **Weighted Nonlinear Least Squares & GDOP Rejection (`SpatialFusionEngine`):**
   - Solves 2D local target position `(x, y)` via damped Levenberg-Marquardt weighted by `1 / sigma_i^2` (automatically giving tight weight to cooperative BLE CS / UWB ranges and conservative weight to RSSI estimates).
   - Evaluates receiver trajectory 2D covariance eigenvalues AND unweighted Jacobian **GDOP**. Collinear or compact walks (`< 3` distinct positions, minor spread `< 0.30 m`, or `GDOP > 8.5`) are marked **`underconstrained = true`** with `positionMeters = null` — Atlas NEVER fabricates a pinpoint or directional arrow when geometry is ambiguous!
4. **Uncertainty-Aware Spatial RF Heatmap:**
   - Gaussian-kernel IDW over bounded `0.75 m` cells strictly marks `directlySampled = true` vs interpolated cells and leaves unsampled regions (> 2.0 m from any measurement) blank.
5. **Graceful Degradation States:** `FULL_FUSION`, `VISUAL_INERTIAL_ONLY`, `RF_ONLY`, `COOPERATIVE_RANGING_ONLY`, `DEGRADED`, `UNAVAILABLE`.

---

## 4. Reproducible Baseline A–F Ablation & Security Controls

- **`SpatialFusionEngine.runReproducibleAblationStudy`** deterministically evaluates Baseline A (Raw RSSI), Baseline B (Hampel + Kalman RSSI), Config C (+ IMU ZUPT), Config D (+ Visual-Inertial Pose), and Config F (+ Cooperative CS/UWB Ranging) reporting MAE, Median, RMSE, P95, and 95% uncertainty interval coverage.
- **Security & Lifecycle:**
  - Zero background acquisition: leaving the Bluetooth screen or `MainActivity.onStop()` immediately unregisters all Android sensors and stops ranging callbacks.
  - All active ranging respects `App TX/Net Lock` (`AtlasSecurityGuards.assertActiveRfTxAllowed`).
  - Saved sessions use `TitanFileEnvelope` (`atlas_bsi_sessions.atls1`, AES-256-GCM) with redacted-by-default clipboard export (`EXTRA_IS_SENSITIVE`, 30s auto-clear).

---

## 5. Known Limitations & Pixel 10 Pro XL Hardware Validation Checklist

### Known Limitations
1. **No Raw HCI / BLE IQ Samples:** Unrooted Android exposes public `ScanResult` RSSI and API 36/37 `RangingManager` results — never raw antenna phase IQ samples or arbitrary over-the-air connection sniffers.
2. **Dead-Reckoning Drift Without Visual Anchors:** Step-based indoor odometry accumulates ~12–15% distance uncertainty until re-anchored at known reference points (`Anchor Origin`).
3. **Cooperative Ranging Peer Requirement:** BLE 6.0 Channel Sounding and UWB require a compatible, explicitly authorized peer device; arbitrary consumer BLE beacons fall back to RSSI-only estimation.

### Hardware Validation Checklist (Pixel 10 Pro XL)
- [ ] Verify all 16 motion/environmental sensors enumerate accurately in Sensor Lab (`SensorCapabilityRegistry`).
- [ ] Verify stationary ZUPT stability and steel-rack magnetic disturbance alert (`MAG-DISTURB`) near metal rack/PSU.
- [ ] Verify deterministic BSI Replay fixtures (12-pt RSSI arc, 10-pt cooperative ranging, collinear rejection, optical-RF +100 ms lag).
- [ ] Verify live `RangingManager` probe reports exact Pixel 10 Pro XL BLE 6.0 CS, UWB, Wi-Fi RTT availability.
- [ ] Verify encrypted `atlas_bsi_sessions.atls1` save + redacted JSON clipboard export and complete sensor release on `onStop()`.

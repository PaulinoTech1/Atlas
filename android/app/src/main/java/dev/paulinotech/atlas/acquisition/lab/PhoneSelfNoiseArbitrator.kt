package dev.paulinotech.atlas.acquisition.lab

import androidx.compose.runtime.Immutable
import kotlin.math.abs

enum class NoiseSeverity { CONTENTION, SELF_INTERFERENCE, CAUTION }

@Immutable
data class PhoneNoiseAdvisory(
    val severity: NoiseSeverity,
    val source: String,
    val affected: String,
    val detail: String,
    val mitigation: String
)

@Immutable
data class PhoneNoiseSnapshot(
    val activeSources: List<String> = emptyList(),
    val advisories: List<PhoneNoiseAdvisory> = emptyList(),
    val overallQuality: String = "Clean baseline — no internal phone cross-talk detected."
)

/**
 * Models the Pixel 10 Pro XL as a noisy physical multi-sensor chassis rather than an ideal bench.
 * Evaluates live component interactions, exclusive-hardware contention, and in-chassis physical cross-talk:
 *   1. Charging / high-current switching rail -> Magnetometer EMF/Compass magnetic bias + battery heat
 *   2. Speaker PCM tone generator -> MEMS microphone acoustic feedback + IMU mechanical vibration coupling
 *   3. Rear LED optical Morse flash -> VD6282 rear spectral & front CCT optical self-blinding
 *   4. Co-located 2.4 GHz TX (BLE Beacon / Wi-Fi Aware / LAN sweep) -> BLE receiver PTA coexistence desense
 *   5. Elevated SoC / IMU die temperature or high power draw -> Gyro/Baro thermal drift
 *   6. USB-C OTG Arduino attached -> +0.25–0.5 W wattmeter rail offset & local magnetic distortion
 *   7. NFC Reader Mode vs HCE Emulation controller contention
 *   8. Concurrent TPU benchmark vs live Acoustic/Vibration TPU queue contention
 */
object PhoneSelfNoiseArbitrator {

    fun evaluate(
        state: HardwareLabUiState,
        bleScanning: Boolean = false,
        wifiScanning: Boolean = false,
        nfcReading: Boolean = false,
        nfcHceEnabled: Boolean = false
    ): PhoneNoiseSnapshot {
        val sources = mutableListOf<String>()
        val advisories = mutableListOf<PhoneNoiseAdvisory>()

        val tp = state.thermalPower
        val isCharging = tp.chargeSource.contains("Charging", ignoreCase = true) ||
            tp.chargeSource.contains("USB", ignoreCase = true) ||
            tp.chargeSource.contains("AC", ignoreCase = true) ||
            tp.chargeSource.contains("Wireless", ignoreCase = true)
        val highPowerW = (tp.powerWatts?.let { abs(it) } ?: 0f) >= 4.5f
        val hotDieC = (tp.imuDieTempC ?: tp.baroDieTempC ?: 0f) >= 42.0f
        val highThermalHeadroom = (state.silicon.thermalHeadroom ?: 0f) >= 0.75f

        if (isCharging) sources += "Battery Charging (${tp.chargeSource})"
        if (state.signalGen.playing) sources += "Speaker Tone (${state.signalGen.freqHz} Hz)"
        if (state.morse.transmitting) sources += "Rear LED Torch (Morse)"
        if (state.beacon.active) sources += "2.4 GHz BLE Beacon TX"
        if (state.wifiAware.active) sources += "Wi-Fi Aware NAN TX"
        if (state.arduino.connected) sources += "USB-C OTG Load (Arduino)"
        if (hotDieC || highThermalHeadroom) sources += "Elevated SoC/Die Thermal Load"

        // 1. High charging current / switching regulator magnetic & thermal cross-talk
        if (isCharging || highPowerW) {
            val magActive = state.emf.running || state.compass.running
            if (magActive) {
                advisories += PhoneNoiseAdvisory(
                    severity = NoiseSeverity.SELF_INTERFERENCE,
                    source = if (isCharging) "USB-PD / Qi Charging Current" else "High SoC Power Draw (${"%.1f".format(abs(tp.powerWatts ?: 0f))} W)",
                    affected = listOfNotNull(
                        if (state.emf.running) "EMF Magnetometer" else null,
                        if (state.compass.running) "360° Compass" else null
                    ).joinToString(" & "),
                    detail = "1–6 A internal battery/VRM current induces +15 to +80 µT Biot-Savart magnetic offset and compass heading bias.",
                    mitigation = "Unplug charger (or re-zero EMF baseline after unplugging) for true ambient magnetic readings."
                )
            }
            if (tp.running && isCharging) {
                advisories += PhoneNoiseAdvisory(
                    severity = NoiseSeverity.CAUTION,
                    source = "Battery Charging Heat",
                    affected = "Multi-Die Thermometer",
                    detail = "Charging warms the battery pack and mainboard PMIC, biasing ambient temperature estimates upward.",
                    mitigation = "Use ΔT (IMU − Battery) to separate SoC heat from charging heat."
                )
            }
        }

        // 2. Speaker tone generator -> MEMS microphone & IMU accelerometer coupling
        if (state.signalGen.playing) {
            if (state.acoustic.running || state.spl.running) {
                advisories += PhoneNoiseAdvisory(
                    severity = NoiseSeverity.SELF_INTERFERENCE,
                    source = "Internal Speaker (${state.signalGen.freqHz} Hz)",
                    affected = listOfNotNull(
                        if (state.acoustic.running) "Ultrasonic Acoustic TPU" else null,
                        if (state.spl.running) "dB SPL Meter" else null
                    ).joinToString(" & "),
                    detail = "Chassis-coupled acoustic feedback from the phone's own speaker directly excites the MEMS mic.",
                    mitigation = "Stop the Signal Generator unless intentionally running a speaker-to-mic loopback test."
                )
            }
            if (state.vibration.running) {
                advisories += PhoneNoiseAdvisory(
                    severity = NoiseSeverity.SELF_INTERFERENCE,
                    source = "Internal Speaker (${state.signalGen.freqHz} Hz)",
                    affected = "400 Hz Vibration IMU",
                    detail = "Speaker cone excursion vibrates the Pixel frame, injecting false narrowband peaks into the IMU FFT.",
                    mitigation = "Mute Signal Generator before measuring external machinery vibration."
                )
            }
        }

        // 3. Rear LED optical Morse -> rear spectral (VD6282) & CCT/tripwire self-blinding
        if (state.morse.transmitting && (state.opticalEnv.running || state.tripwire.armed)) {
            advisories += PhoneNoiseAdvisory(
                severity = NoiseSeverity.SELF_INTERFERENCE,
                source = "Rear LED Flash Morse TX",
                affected = listOfNotNull(
                    if (state.opticalEnv.running) "VD6282 Rear Optical" else null,
                    if (state.tripwire.armed) "Proximity/CCT Tripwire" else null
                ).joinToString(" & "),
                detail = "High-intensity LED flash sits millimeters from VD6282 and reflects off nearby surfaces, causing artificial flicker/lux spikes.",
                mitigation = "Stop Optical Morse TX when profiling ambient lighting or arming the optical tripwire."
            )
        }

        // 4. Co-located 2.4 GHz TX -> BLE receiver PTA coexistence desense
        val local24Tx = state.beacon.active || state.wifiAware.active || state.netToolkit.sweepBusy || state.computeCenter.fastSweep.running
        if (local24Tx && (bleScanning || wifiScanning)) {
            advisories += PhoneNoiseAdvisory(
                severity = NoiseSeverity.SELF_INTERFERENCE,
                source = "Co-Located 2.4 GHz TX (BLE Beacon / NAN / LAN Sweep)",
                affected = "BLE / Wi-Fi Passive RF Receiver",
                detail = "Shared 2.4 GHz antenna switch (PTA coexistence) causes receiver desense and higher RSSI packet jitter during local TX bursts.",
                mitigation = "Pause local BLE Beacon, Wi-Fi NAN, and LAN sweeps while performing precision 3D BLE direction finding."
            )
        }

        // 5. Elevated SoC / IMU die temperature -> Gyro & Barometer drift
        if ((hotDieC || highThermalHeadroom) && (state.opticalEnv.running || state.compass.running || state.vibration.running || bleScanning)) {
            advisories += PhoneNoiseAdvisory(
                severity = NoiseSeverity.CAUTION,
                source = "Elevated Die Temperature (${tp.imuDieTempC?.let { "${"%.1f".format(it)} °C" } ?: "High Headroom"})",
                affected = "IMU Gyro / Barometer Calibration",
                detail = "SoC heat soak increases MEMS gyro zero-rate bias and causes slow barometric altitude drift (~0.2–0.5 m/°C).",
                mitigation = "Allow 20–30s cooldown after heavy TPU/CPU benchmarks and re-zero floor Δh."
            )
        }

        // 6. USB-C OTG Arduino power & magnetic proximity
        if (state.arduino.connected) {
            if (tp.running) {
                advisories += PhoneNoiseAdvisory(
                    severity = NoiseSeverity.CAUTION,
                    source = "USB-C OTG Peripheral (Arduino Uno R3)",
                    affected = "Live Wattmeter",
                    detail = "Powering the Uno R3 over USB-C VBUS adds ~0.25–0.50 W (~50–100 mA @ 5 V) continuous load to Pixel battery readings.",
                    mitigation = "Subtract ~0.3 W OTG draw when estimating standalone Pixel SoC power."
                )
            }
            if (state.emf.running || state.compass.running) {
                advisories += PhoneNoiseAdvisory(
                    severity = NoiseSeverity.CAUTION,
                    source = "USB-C OTG Cable & Arduino",
                    affected = "EMF / Compass",
                    detail = "Ferrous USB-C connectors and cable current near the bottom edge can perturb local magnetic field vectors.",
                    mitigation = "Keep OTG cable extended straight away from the phone during EMF sweeps."
                )
            }
        }

        // 7. NFC Reader vs HCE Hardware Contention
        if (nfcReading && nfcHceEnabled) {
            advisories += PhoneNoiseAdvisory(
                severity = NoiseSeverity.CONTENTION,
                source = "NFC Foreground Reader Mode",
                affected = "NFC HCE Emulation",
                detail = "Android's NFC controller disables card emulation while Reader Mode is active.",
                mitigation = "Atlas automatically disables HCE when Reader Mode starts."
            )
        }

        // 8. Concurrent TPU Benchmark vs Live Acoustic/Vibration TPU
        val benchRunning = state.tpuBench.running || state.computeCenter.duelRunning
        if (benchRunning && (state.acoustic.running || state.vibration.running)) {
            advisories += PhoneNoiseAdvisory(
                severity = NoiseSeverity.CONTENTION,
                source = "Live Acoustic/Vibration TPU Stream",
                affected = "Tensor G5 NPU Benchmark",
                detail = "Concurrent NPU inference queues increase p95 tail latency and DVFS thermal contention.",
                mitigation = "Atlas automatically stops live TPU streams before full NPU benchmarks."
            )
        }

        val quality = when {
            advisories.any { it.severity == NoiseSeverity.CONTENTION } ->
                "Hardware Contention Detected (${advisories.size} advisory)"
            advisories.any { it.severity == NoiseSeverity.SELF_INTERFERENCE } ->
                "Internal Self-Interference Active (${advisories.size} advisory — readings may be biased)"
            advisories.isNotEmpty() ->
                "Minor Chassis Noise Notice (${advisories.size} advisory)"
            else ->
                "Clean Sensor Baseline — 0 internal cross-talk or contention advisories."
        }

        return PhoneNoiseSnapshot(
            activeSources = sources,
            advisories = advisories,
            overallQuality = quality
        )
    }
}

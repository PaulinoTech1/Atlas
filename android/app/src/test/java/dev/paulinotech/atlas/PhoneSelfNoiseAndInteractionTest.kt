package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleBeaconState
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleSpatialAnalyzer
import dev.paulinotech.atlas.acquisition.bluetooth.PhoneOrientation
import dev.paulinotech.atlas.acquisition.lab.AcousticSplUiState
import dev.paulinotech.atlas.acquisition.lab.AcousticUiState
import dev.paulinotech.atlas.acquisition.lab.ArduinoUnoUiState
import dev.paulinotech.atlas.acquisition.lab.CompassUiState
import dev.paulinotech.atlas.acquisition.lab.EmfUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.NoiseSeverity
import dev.paulinotech.atlas.acquisition.lab.OpticalEnvUiState
import dev.paulinotech.atlas.acquisition.lab.OpticalMorseUiState
import dev.paulinotech.atlas.acquisition.lab.PhoneSelfNoiseArbitrator
import dev.paulinotech.atlas.acquisition.lab.SignalGenUiState
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerUiState
import dev.paulinotech.atlas.acquisition.lab.TpuBenchUiState
import dev.paulinotech.atlas.acquisition.lab.VibrationUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class PhoneSelfNoiseAndInteractionTest {

    @Test
    fun idlePhoneReportsCleanZeroAdvisoryBaseline() {
        val snap = PhoneSelfNoiseArbitrator.evaluate(HardwareLabUiState())
        assertTrue("Expected zero advisories on clean idle state", snap.advisories.isEmpty())
        assertTrue(snap.overallQuality.contains("Clean"))
    }

    @Test
    fun detectsChargingCurrentBiasOnMagnetometerAndCompass() {
        val state = HardwareLabUiState(
            thermalPower = ThermalPowerUiState(running = true, chargeSource = "USB-PD Charging", powerWatts = 22.5f),
            emf = EmfUiState(running = true),
            compass = CompassUiState(running = true)
        )
        val snap = PhoneSelfNoiseArbitrator.evaluate(state)
        assertTrue(snap.advisories.any { it.severity == NoiseSeverity.SELF_INTERFERENCE && it.affected.contains("EMF") && it.affected.contains("Compass") })
        assertTrue(snap.advisories.any { it.affected.contains("Thermometer") })
    }

    @Test
    fun detectsSpeakerAcousticAndImuMechanicalCrossTalk() {
        val state = HardwareLabUiState(
            signalGen = SignalGenUiState(playing = true, freqHz = 19500),
            acoustic = AcousticUiState(running = true),
            spl = AcousticSplUiState(running = true),
            vibration = VibrationUiState(running = true)
        )
        val snap = PhoneSelfNoiseArbitrator.evaluate(state)
        assertTrue(snap.advisories.any { it.affected.contains("Ultrasonic") && it.affected.contains("SPL") })
        assertTrue(snap.advisories.any { it.affected.contains("Vibration IMU") })
    }

    @Test
    fun detectsRearLedFlashOpticalSelfBlindingAnd24GhzCoexistenceDesense() {
        val state = HardwareLabUiState(
            morse = OpticalMorseUiState(transmitting = true),
            opticalEnv = OpticalEnvUiState(running = true),
            beacon = BleBeaconState(active = true)
        )
        val snap = PhoneSelfNoiseArbitrator.evaluate(state, bleScanning = true)
        assertTrue(snap.advisories.any { it.source.contains("Morse") && it.affected.contains("VD6282") })
        assertTrue(snap.advisories.any { it.source.contains("2.4 GHz") && it.affected.contains("BLE") })
    }

    @Test
    fun detectsUsbCOtgWattmeterOffsetNfcContentionAndTpuQueueContention() {
        val state = HardwareLabUiState(
            arduino = ArduinoUnoUiState(connected = true),
            thermalPower = ThermalPowerUiState(running = true),
            tpuBench = TpuBenchUiState(running = true),
            acoustic = AcousticUiState(running = true)
        )
        val snap = PhoneSelfNoiseArbitrator.evaluate(state, nfcReading = true, nfcHceEnabled = true)
        assertTrue(snap.advisories.any { it.source.contains("USB-C OTG") && it.affected.contains("Wattmeter") })
        assertTrue(snap.advisories.any { it.severity == NoiseSeverity.CONTENTION && it.affected.contains("HCE") })
        assertTrue(snap.advisories.any { it.severity == NoiseSeverity.CONTENTION && it.affected.contains("NPU Benchmark") })
    }

    @Test
    fun bleSpatialAnalyzerMadFilterRejectsExtremeCoexistenceGlitchSpikes() {
        val now = 500_000L
        val trueAz = 90.0 // East (+X)
        val obs = mutableListOf<BleObservation>()
        var id = 0
        for (azStep in 0 until 24) {
            val az = azStep * 15.0
            val rad = Math.toRadians(az)
            val dx = sin(rad).toFloat()
            val dz = cos(rad).toFloat()
            // Clean cardioid signal peaking at East (-54 dBm) and null at West (-72 dBm)
            val rssi = (-63.0 + 9.0 * dx).roundToInt()
            val ns = (now - id * 50L) * 1_000_000L
            obs += BleObservation(
                eventId = "clean-${id++}",
                address = "AA:BB:CC:DD:EE:99",
                observedAtMillis = now - id * 50L,
                receivedElapsedNanos = ns,
                sourceElapsedNanos = ns,
                rssiDbm = rssi,
                connectable = true,
                advertisement = Advertisement(name = "Tag", txPowerDbm = -59),
                phoneOrientation = PhoneOrientation(dx, 0f, dz, ns),
                orientationSessionId = "s-glitch"
            )
        }
        // Inject 2 massive glitch spikes on the OPPOSITE side (West, -10 dBm) simulating OS/coexistence corruption!
        repeat(2) { g ->
            val ns = (now - g * 10L) * 1_000_000L
            obs.add(
                0,
                BleObservation(
                    eventId = "glitch-$g",
                    address = "AA:BB:CC:DD:EE:99",
                    observedAtMillis = now - g * 10L,
                    receivedElapsedNanos = ns,
                    sourceElapsedNanos = ns,
                    rssiDbm = -10, // absurd spike facing West (-X)
                    connectable = true,
                    advertisement = Advertisement(name = "Tag", txPowerDbm = -59),
                    phoneOrientation = PhoneOrientation(-1f, 0f, 0f, ns),
                    orientationSessionId = "s-glitch"
                )
            )
        }

        val sol = BleSpatialAnalyzer.analyze(obs, "AA:BB:CC:DD:EE:99", nowMillis = now)!!
        assertTrue("MAD filter must reject injected glitch spikes (got ${sol.outliersRejected})", sol.outliersRejected >= 2)
        val azErr = abs(((sol.azimuthDeg - trueAz.toInt() + 540) % 360) - 180)
        assertTrue("Bearing must remain locked on East (~90°) despite West -10 dBm glitches (got ${sol.azimuthDeg}°)", azErr <= 15)
        assertEquals("E", sol.cardinalLabel)
    }
}

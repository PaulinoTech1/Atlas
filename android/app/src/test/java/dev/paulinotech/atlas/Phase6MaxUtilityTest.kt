package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.CompassClinometerMonitor
import dev.paulinotech.atlas.acquisition.lab.NetworkDiagnosticsToolkit
import dev.paulinotech.atlas.acquisition.lab.ProximityTripwireMonitor
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerLabMonitor
import dev.paulinotech.atlas.acquisition.lab.TitanStrongBoxTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase6MaxUtilityTest {

    @Test
    fun thermalTempFormatsCelsiusAndFahrenheit() {
        assertEquals("30.00 °C", ThermalPowerLabMonitor.formatTemp(30f, fahrenheit = false))
        assertEquals("86.0 °F", ThermalPowerLabMonitor.formatTemp(30f, fahrenheit = true))
        assertEquals("—", ThermalPowerLabMonitor.formatTemp(null, fahrenheit = false))
    }

    @Test
    fun titanCryptoComputesValidDigestsAndSecrets() {
        val (s256, s512, b64) = TitanStrongBoxTools.computeDigests("Atlas")
        assertEquals(64, s256.length)
        assertEquals(128, s512.length)
        assertEquals("QXRsYXM=", b64)
        assertEquals(64, TitanStrongBoxTools.generateSecret("HEX256").length)
        assertEquals(24, TitanStrongBoxTools.generateSecret("PASS").length)
        assertTrue(TitanStrongBoxTools.generateSecret("UUID").contains("-"))
    }

    @Test
    fun networkToolkitValidatesPrivate24SubnetsOnly() {
        assertEquals("192.168.1", NetworkDiagnosticsToolkit.extractPrivate24Prefix("192.168.1.42"))
        assertEquals("10.0.0", NetworkDiagnosticsToolkit.extractPrivate24Prefix("10.0.0.15"))
        assertEquals("172.20.10", NetworkDiagnosticsToolkit.extractPrivate24Prefix("172.20.10.4"))
        assertNull(NetworkDiagnosticsToolkit.extractPrivate24Prefix("8.8.8.8"))
    }

    @Test
    fun compassAngleNormalizationAndShortestDeltaWorkAcrossNorthWrap() {
        assertEquals(350f, CompassClinometerMonitor.normalizeDeg(-10f), 0.01f)
        assertEquals("N", CompassClinometerMonitor.cardinalOf(355f))
        assertEquals("E", CompassClinometerMonitor.cardinalOf(90f))
        assertEquals(20f, CompassClinometerMonitor.shortestSignedDeltaDeg(350f, 10f), 0.01f)
        assertEquals(-20f, CompassClinometerMonitor.shortestSignedDeltaDeg(10f, 350f), 0.01f)
    }

    @Test
    fun cctEstimatorDistinguishesWarmAndCoolLight() {
        val warmK = ProximityTripwireMonitor.estimateCctKelvin(255f, 160f, 60f)!!
        val coolK = ProximityTripwireMonitor.estimateCctKelvin(160f, 200f, 255f)!!
        assertTrue("Expected warm light < 4000K, got $warmK", warmK < 4000)
        assertTrue("Expected cool light > 5500K, got $coolK", coolK > 5500)
    }
}

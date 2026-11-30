package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleSpatialAnalyzer
import dev.paulinotech.atlas.acquisition.bluetooth.PhoneOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class BleSpatialAnalyzerTest {

    private fun makeObs(
        id: Int,
        address: String,
        rssi: Int,
        azDeg: Double,
        elDeg: Double,
        atMillis: Long,
        txPower: Int? = -59
    ): BleObservation {
        val azRad = Math.toRadians(azDeg)
        val elRad = Math.toRadians(elDeg)
        val cosEl = cos(elRad)
        val x = (sin(azRad) * cosEl).toFloat() // East
        val y = sin(elRad).toFloat()           // Up
        val z = (cos(azRad) * cosEl).toFloat() // North
        val ns = atMillis * 1_000_000L
        return BleObservation(
            eventId = "evt-$id",
            address = address,
            observedAtMillis = atMillis,
            receivedElapsedNanos = ns,
            sourceElapsedNanos = ns,
            rssiDbm = rssi,
            connectable = true,
            advertisement = Advertisement(
                name = "TargetTag",
                txPowerDbm = txPower
            ),
            phoneOrientation = PhoneOrientation(
                x = x,
                y = y,
                z = z,
                elapsedNanos = ns
            ),
            orientationSessionId = "session-1",
            scanSequence = id.toLong(),
            resultTxPowerDbm = txPower
        )
    }

    @Test
    fun returnsNullWhenTooFewPairedSamples() {
        val tiny = listOf(makeObs(1, "AA:BB:CC:DD:EE:01", -60, 0.0, 0.0, 10_000L))
        assertNull(BleSpatialAnalyzer.analyze(tiny, "AA:BB:CC:DD:EE:01"))
    }

    @Test
    fun recoversTrue3dAzimuthAndElevationAcrossFullSweep() {
        // Place synthetic transmitter at Azimuth = 120 deg (ESE), Elevation = +25 deg
        val trueAz = 120.0
        val trueEl = 25.0
        val tAzRad = Math.toRadians(trueAz)
        val tElRad = Math.toRadians(trueEl)
        val tx = sin(tAzRad) * cos(tElRad)
        val ty = sin(tElRad)
        val tz = cos(tAzRad) * cos(tElRad)

        val now = 100_000L
        val observations = mutableListOf<BleObservation>()
        var id = 0
        // Simulate user sweeping 360 deg across 3 elevation bands with +/-2 dB realistic noise
        for (el in listOf(-15.0, 15.0, 35.0)) {
            for (azStep in 0 until 24) {
                val az = azStep * 15.0
                val aRad = Math.toRadians(az)
                val eRad = Math.toRadians(el)
                val dx = sin(aRad) * cos(eRad)
                val dy = sin(eRad)
                val dz = cos(aRad) * cos(eRad)
                val dot = (dx * tx + dy * ty + dz * tz).coerceIn(-1.0, 1.0)
                // Body-shadow cardioid RSSI model: -54 dBm facing transmitter, -72 dBm facing away
                val deterministicNoise = ((id % 5) - 2)
                val rssi = (-63.0 + 9.0 * dot + deterministicNoise).roundToInt()
                observations += makeObs(id++, "AA:BB:CC:DD:EE:01", rssi, az, el, now - id * 80L)
            }
        }

        // Warm up JVM JIT before measuring steady-state solve time (tolerant of loaded CI hosts)
        repeat(3) { BleSpatialAnalyzer.analyze(observations, "AA:BB:CC:DD:EE:01", nowMillis = now) }
        val sol = BleSpatialAnalyzer.analyze(observations, "AA:BB:CC:DD:EE:01", nowMillis = now)
        assertNotNull(sol)
        sol!!

        val azErr = abs(((sol.azimuthDeg - trueAz.toInt() + 540) % 360) - 180)
        val elErr = abs(sol.elevationDeg - trueEl.toInt())
        assertTrue("Expected azimuth near 120° (got ${sol.azimuthDeg}°, err=$azErr°)", azErr <= 12)
        assertTrue("Expected elevation near +25° (got ${sol.elevationDeg}°, err=$elErr°)", elErr <= 14)
        assertTrue("Expected high confidence (>= 70%), got ${sol.confidencePct}%", sol.confidencePct >= 70)
        assertFalse("Clean sweep should not trigger multipath warning", sol.multipathWarning)
        assertEquals(256, sol.cells.size)
        assertNotNull(sol.estimatedDistanceMeters)
        assertTrue("Expected realistic close-room range (0.2m..5m), got ${sol.estimatedDistanceMeters}", sol.estimatedDistanceMeters!! in 0.2f..5.0f)
        assertTrue("CPU solver must be fast (< 150 ms even on loaded JVM), got ${sol.solveMicros} us", sol.solveMicros < 150_000L)
    }

    @Test
    fun detectsMultipathJitterAtFixedHeading() {
        val now = 200_000L
        val unstable = listOf(
            makeObs(1, "11:22:33:44:55:66", -48, 90.0, 0.0, now),
            makeObs(2, "11:22:33:44:55:66", -76, 92.0, 0.0, now - 100),
            makeObs(3, "11:22:33:44:55:66", -50, 88.0, 0.0, now - 200),
            makeObs(4, "11:22:33:44:55:66", -79, 91.0, 0.0, now - 300),
            makeObs(5, "11:22:33:44:55:66", -52, 93.0, 0.0, now - 400)
        )
        val sol = BleSpatialAnalyzer.analyze(unstable, "11:22:33:44:55:66", nowMillis = now)
        assertNotNull(sol)
        assertTrue("High variance at fixed heading must flag multipath warning", sol!!.multipathWarning)
        assertNotNull(sol.multipathNote)
    }

    @Test
    fun cardinalLabelsMapCleanlyAroundCompass() {
        assertEquals("N", BleSpatialAnalyzer.cardinalFromAzimuth(0))
        assertEquals("N", BleSpatialAnalyzer.cardinalFromAzimuth(355))
        assertEquals("E", BleSpatialAnalyzer.cardinalFromAzimuth(90))
        assertEquals("S", BleSpatialAnalyzer.cardinalFromAzimuth(180))
        assertEquals("W", BleSpatialAnalyzer.cardinalFromAzimuth(270))
    }
}

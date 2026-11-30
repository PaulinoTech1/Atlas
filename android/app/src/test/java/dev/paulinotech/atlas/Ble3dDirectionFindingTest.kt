package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleSignalAnalysis
import dev.paulinotech.atlas.acquisition.bluetooth.PhoneOrientation
import dev.paulinotech.atlas.ui.viz.BleLocatorMath
import dev.paulinotech.atlas.ui.viz.OrientationGlobeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ble3dDirectionFindingTest {

    private fun obs(id: Int, dbm: Int, x: Float, y: Float, z: Float, ns: Long = id * 1_000_000_000L) =
        BleObservation(
            "e$id", "AA:BB:CC:DD:EE:FF", ns / 1_000_000L, ns, ns, dbm, true,
            Advertisement(), phoneOrientation = PhoneOrientation(x, y, z, ns),
            orientationSessionId = "s1", scanSequence = id.toLong()
        )

    @Test
    fun directionalEstimateRecoversStrongestCompassBearingAndSwing() {
        // Strongest signal at East (+X, 90 deg), weaker at North (+Z), South (-Z), weakest at West (-X, shadowed!)
        val samples = listOf(
            obs(1, -50, 1f, 0f, 0f), obs(2, -51, 1f, 0f, 0f), obs(3, -49, 1f, 0f, 0f),
            obs(4, -64, 0f, 0f, 1f), obs(5, -65, 0f, 0f, 1f), obs(6, -63, 0f, 0f, 1f),
            obs(7, -66, 0f, 0f, -1f), obs(8, -65, 0f, 0f, -1f), obs(9, -67, 0f, 0f, -1f),
            obs(10, -76, -1f, 0f, 0f), obs(11, -78, -1f, 0f, 0f), obs(12, -77, -1f, 0f, 0f)
        )
        val summary = BleSignalAnalysis.summarize(samples, "AA:BB:CC:DD:EE:FF")
        val est = BleSignalAnalysis.estimateDirection(summary)
        assertNotNull(est)
        assertTrue("Expected confident directional estimate, got ${est!!.guidance}", est.confident)
        assertEquals("E", est.cardinal)
        assertTrue("Expected bearing near 90 deg E, got ${est.peakAzimuthDeg}", est.peakAzimuthDeg in 75..105)
        assertEquals(27, est.swingDb)
    }

    @Test
    fun outwardLobeRadiusExpandsForStrongerSignal() {
        assertTrue(OrientationGlobeMath.lobeRadius(-40) > OrientationGlobeMath.lobeRadius(-90))
        assertEquals(1.0f, OrientationGlobeMath.lobeRadius(-30), 0.001f)
        assertEquals(0.20f, OrientationGlobeMath.lobeRadius(-100), 0.001f)
    }

    @Test
    fun locatorSmoothedMedianRejectsSingleMultipathOutlier() {
        val now = 10_000_000_000L
        val samples = listOf(
            obs(5, -30, 1f, 0f, 0f, now - 100_000_000L), // Single sudden multipath spike
            obs(4, -70, 1f, 0f, 0f, now - 200_000_000L),
            obs(3, -71, 1f, 0f, 0f, now - 300_000_000L),
            obs(2, -69, 1f, 0f, 0f, now - 400_000_000L),
            obs(1, -70, 1f, 0f, 0f, now - 500_000_000L)
        )
        val reading = BleLocatorMath.evaluate(samples, "AA:BB:CC:DD:EE:FF", true, 1_000L, now)
        assertEquals(-30, reading.latestDbm)
        assertEquals(-70, reading.smoothedDbm)
        assertEquals("Near (2–5 m)", reading.proximityZone)
    }
}

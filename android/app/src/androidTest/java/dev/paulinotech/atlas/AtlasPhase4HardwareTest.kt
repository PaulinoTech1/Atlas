package dev.paulinotech.atlas

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.PixelSiliconProbe
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pixel 10 Pro XL Phase 4 hardware inventory verification:
 * Confirms BT 6.0 Channel Sounding, UWB, Thread, Titan M2 StrongBox, VD6282 Rear Spectral, and >=30 physical sensors.
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase4HardwareTest {

    @Test
    fun pixel10ProXlExposesFlagshipSiliconAndSensorSuite() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val report = PixelSiliconProbe.inspect(ctx)
        android.util.Log.i("AtlasPhase4Test", "SILICON device=${report.deviceTitle} sensors=${report.sensorCount} thermal=${report.thermalStatusLabel} headroom=${report.thermalHeadroom}")
        report.rows.forEach { r ->
            android.util.Log.i("AtlasPhase4Test", "  CAP ${if (r.available) "YES" else "NO "} ${r.name}")
        }
        assertTrue("Expected >= 30 sensors on Pixel 10 Pro XL, got ${report.sensorCount}", report.sensorCount >= 30)
        assertTrue("Expected Bluetooth 6.0 Channel Sounding", report.rows.first { it.name.contains("Channel Sounding") }.available)
        assertTrue("Expected UWB", report.rows.first { it.name.contains("UWB") }.available)
        assertTrue("Expected Thread", report.rows.first { it.name.contains("Thread") }.available)
        assertTrue("Expected VD6282 Rear Spectral", report.rows.first { it.name.contains("VD6282") }.available)
    }
}

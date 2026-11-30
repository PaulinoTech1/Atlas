package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.AcousticSpectrumMath
import dev.paulinotech.atlas.acquisition.lab.EmfSensorMonitor
import dev.paulinotech.atlas.acquisition.lab.UsbSerialConsole
import dev.paulinotech.atlas.acquisition.wifi.WifiDelivery
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation
import dev.paulinotech.atlas.acquisition.wifi.WifiProAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class Phase2HardwareLabTest {

    @Test
    fun wifiProResolvesVendorLocallyAdministeredMacAndCleanChannel() {
        assertEquals("Ubiquiti", WifiProAnalyzer.vendorOf("74:83:C2:11:22:33"))
        assertEquals("Espressif (ESP32)", WifiProAnalyzer.vendorOf("24:0A:C4:AA:BB:CC"))
        assertTrue(WifiProAnalyzer.vendorOf("02:11:22:33:44:55")!!.contains("Locally administered"))

        val rows = listOf(
            WifiObservation("1", "CrowdedA", "74:83:C2:00:00:01", -45, 2412, 1, "20 MHz", null, null, "WPA2", 1, 1, 1, 1, WifiDelivery.UPDATED_BROADCAST),
            WifiObservation("2", "CrowdedB", "74:83:C2:00:00:02", -48, 2412, 1, "20 MHz", null, null, "WPA2", 1, 1, 1, 1, WifiDelivery.UPDATED_BROADCAST),
            WifiObservation("3", "MidCh", "74:83:C2:00:00:03", -52, 2437, 6, "20 MHz", null, null, "WPA2", 1, 1, 1, 1, WifiDelivery.UPDATED_BROADCAST),
            WifiObservation("4", "FiveG", "74:83:C2:00:00:04", -50, 5180, 36, "80 MHz", null, null, "WPA3", 1, 1, 1, 1, WifiDelivery.UPDATED_BROADCAST)
        )
        val recs = WifiProAnalyzer.recommendChannels(rows)
        val rec24 = recs.first { it.band == "2.4 GHz" }
        assertEquals(11, rec24.recommendedChannel)
        val rec5 = recs.first { it.band == "5 GHz" }
        assertTrue(rec5.recommendedChannel != 36)
    }

    @Test
    fun acousticFftDetects19500HzUltrasonicTone() {
        val pcm = ShortArray(AcousticSpectrumMath.FFT_SIZE) { i ->
            val phase = 2.0 * PI * 19_500.0 * i / AcousticSpectrumMath.SAMPLE_RATE_HZ
            (sin(phase) * 20_000.0).toInt().toShort()
        }
        val feat = AcousticSpectrumMath.extract64Bins(pcm)
        assertTrue("Expected peak near 19500 Hz, got ${feat.peakFreqHz}", feat.peakFreqHz in 19_300..19_700)
        assertTrue("Expected strong ultrasonic dBFS, got ${feat.ultrasonicPeakDb}", feat.ultrasonicPeakDb > -15f)
        val cls = AcousticSpectrumMath.fallbackClassify(feat)
        assertEquals("Ultrasonic Beacon (18-22 kHz)", cls.topClass)
    }

    @Test
    fun emfAndUsbHelpersClassifyKnownSignalsAndHardware() {
        assertTrue(EmfSensorMonitor.classifyField(48f, 3f).contains("baseline", ignoreCase = true))
        assertTrue(EmfSensorMonitor.classifyField(240f, 190f).contains("Strong magnet"))
        assertTrue(UsbSerialConsole.recognizeHardware(0x0483, 0x5740).contains("Flipper Zero"))
        assertTrue(UsbSerialConsole.recognizeHardware(0x303A, 0x1001).contains("ESP32"))
        assertTrue(UsbSerialConsole.recognizeHardware(0x0BDA, 0x2838).contains("RTL-SDR"))
        assertTrue(UsbSerialConsole.recognizeHardware(0x1D50, 0x6089).contains("HackRF"))
    }
}

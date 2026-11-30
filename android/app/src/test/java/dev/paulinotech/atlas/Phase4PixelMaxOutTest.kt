package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.OpticalMorseTransmitter
import dev.paulinotech.atlas.acquisition.lab.PixelOpticalEnvMonitor
import dev.paulinotech.atlas.acquisition.lab.SignalGenerator
import dev.paulinotech.atlas.acquisition.lab.VibrationFftAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class Phase4PixelMaxOutTest {

    @Test
    fun vibrationFftDetects25HzMechanicalFrequencyAndRpm() {
        val fs = 200f
        val samples = FloatArray(VibrationFftAnalyzer.FFT_N) { i ->
            (sin(2.0 * PI * 25.0 * i / fs) * 1.2).toFloat()
        }
        val res = VibrationFftAnalyzer.analyzeFrame(samples, fs, peakG = 0.15f, pitchDeg = 1.5f, rollDeg = -0.8f)
        assertTrue("Expected ~25 Hz dominant vibration, got ${res.dominantHz}", res.dominantHz in 23.0f..27.0f)
        assertTrue("Expected ~1500 RPM, got ${res.equivalentRpm}", res.equivalentRpm in 1380..1620)
        assertTrue("Expected active vibration classification", res.assessment.contains("vibration", ignoreCase = true))
    }

    @Test
    fun opticalBarometerMorseAndDtmfMathWorkCleanly() {
        val seaLevel = PixelOpticalEnvMonitor.pressureToAltitudeMeters(1013.25f)
        assertTrue("Sea level pressure should yield ~0m, got $seaLevel", seaLevel in -2f..2f)
        val highAlt = PixelOpticalEnvMonitor.pressureToAltitudeMeters(900f)
        assertTrue("900 hPa should be ~988m, got $highAlt", highAlt in 900f..1100f)

        val flicker = PixelOpticalEnvMonitor.analyzeOpticalModulation(listOf(10f, 90f, 10f, 90f, 10f, 90f, 10f, 90f))
        assertTrue(flicker.contains("Strong optical modulation"))

        assertEquals("... --- ... / .- - .-.. .- ...", OpticalMorseTransmitter.encodeMorse("SOS ATLAS"))

        val pcm = SignalGenerator.generateDtmfPcm(697, 1209, 2048)
        assertEquals(2048, pcm.size)
        assertTrue(pcm.any { it > 4000 } && pcm.any { it < -4000 })
    }
}

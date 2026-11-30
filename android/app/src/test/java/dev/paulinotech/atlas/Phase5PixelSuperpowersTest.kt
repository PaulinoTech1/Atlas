package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.cellular.CellRecord
import dev.paulinotech.atlas.acquisition.cellular.CellularBandDecoder
import dev.paulinotech.atlas.acquisition.cellular.CellularMetric
import dev.paulinotech.atlas.acquisition.lab.GnssSkyplotMonitor
import dev.paulinotech.atlas.acquisition.lab.IrCameraDetector
import dev.paulinotech.atlas.acquisition.lab.VibrationFftAnalyzer
import dev.paulinotech.atlas.tpu.TpuBackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class Phase5PixelSuperpowersTest {

    @Test
    fun cellularBandDecoderMapsLteAnd5gNrFrequenciesCarriersAndNodes() {
        val lteB66 = CellRecord(
            rat = "LTE", registered = true, connectionStatus = 1,
            cellId = (12345L shl 8) or 3L, pci = 101, areaCode = 4001, channel = 66786,
            mcc = "310", mnc = "260",
            metrics = listOf(CellularMetric("LTE RSRP", -88, "dBm"), CellularMetric("LTE RSSNR", 16, "dB")),
            sourceElapsedMillis = 1000L
        )
        val decLte = CellularBandDecoder.decode(lteB66)
        assertTrue(decLte.bandLabel.contains("B66"))
        assertEquals("2145.0 MHz", decLte.freqMhzLabel)
        assertEquals("T-Mobile US", decLte.carrierName)
        assertEquals("eNB 12345 · Sector 3", decLte.nodeLabel)
        assertTrue(decLte.signalGrade!!.startsWith("Good"))

        val nrCband = CellRecord(
            rat = "NR", registered = true, connectionStatus = 2,
            cellId = (54321L shl 14) or 7L, pci = 412, areaCode = 9001, channel = 650000,
            mcc = "311", mnc = "480",
            metrics = listOf(CellularMetric("NR SS-RSRP", -76, "dBm"), CellularMetric("NR SS-SINR", 22, "dB")),
            sourceElapsedMillis = 1000L
        )
        val decNr = CellularBandDecoder.decode(nrCband)
        assertTrue(decNr.bandLabel.contains("n77"))
        assertEquals("3750.0 MHz", decNr.freqMhzLabel)
        assertEquals("Verizon Wireless", decNr.carrierName)
        assertEquals("gNB 54321 · Sector 7", decNr.nodeLabel)
        assertTrue(decNr.signalGrade!!.startsWith("Excellent"))
    }

    @Test
    fun vibrationFftExtracts64TpuFeaturesAndDecodesLogits() {
        val fs = 256f
        val samples = FloatArray(VibrationFftAnalyzer.FFT_N) { i ->
            (0.8 * sin(2.0 * PI * 60.0 * i / fs)).toFloat()
        }
        val bundle = VibrationFftAnalyzer.analyzeFrameWithFeatures(samples, fs, 0.1f, 0f, 0f)
        assertEquals(64, bundle.features64.size)
        assertTrue("Expected non-zero 60 Hz feature bin (bin 30)", bundle.features64[30] > 0.5f)
        assertTrue("Expected valid RMS feature", bundle.features64[56] > 0f)

        val logits = floatArrayOf(-2f, 5.5f, -1f, 0.2f, -3f, -2f, 0.18f, 0.92f)
        val decoded = VibrationFftAnalyzer.decodeTpuOutput(logits, bundle.ui, 1.25f, TpuBackendKind.TENSOR_G5_NPU)
        assertEquals("Fan / Electric Motor Hum", decoded.tpuClass)
        assertTrue(decoded.tpuConfidence > 0.95f)
        assertEquals(0.92f, decoded.rotationalScore, 0.01f)
        assertEquals(TpuBackendKind.TENSOR_G5_NPU, decoded.tpuBackend)
    }

    @Test
    fun irCameraDetectorFlagsPulsingNearIrRemoteHotspot() {
        val n = IrCameraDetector.GRID_W * IrCameraDetector.GRID_H
        val prev = FloatArray(n) { 0.10f }
        val cur = FloatArray(n) { 0.10f }
        val mag = FloatArray(n) { 0f }
        // Simulate a 940 nm TV remote LED flashing in the center cell
        val center = (IrCameraDetector.GRID_H / 2) * IrCameraDetector.GRID_W + (IrCameraDetector.GRID_W / 2)
        cur[center] = 0.88f
        mag[center] = 0.35f

        val res = IrCameraDetector.scoreIrGrid(cur, prev, mag, front = true)
        assertTrue("Expected pulsing IR detection, got ${res.detectedLabel}", res.detectedLabel.contains("PULSING IR"))
        assertTrue(res.irPulseScore > 0.7f)
        assertEquals(IrCameraDetector.GRID_W / 2, res.peakCellX)
        assertEquals(IrCameraDetector.GRID_H / 2, res.peakCellY)
    }

    @Test
    fun gnssSkyplotClassifiesL1AndL5Bands() {
        assertEquals("L5 / E5a", GnssSkyplotMonitor.classifyBand(1176.45f))
        assertEquals("L1 / E1", GnssSkyplotMonitor.classifyBand(1575.42f))
        assertEquals("L2 / G2", GnssSkyplotMonitor.classifyBand(1227.60f))
    }
}

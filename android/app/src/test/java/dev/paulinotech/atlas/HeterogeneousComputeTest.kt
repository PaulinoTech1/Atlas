package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.cellular.CellBatch
import dev.paulinotech.atlas.acquisition.cellular.CellDelivery
import dev.paulinotech.atlas.acquisition.cellular.CellRecord
import dev.paulinotech.atlas.acquisition.cellular.CellularMetric
import dev.paulinotech.atlas.acquisition.lab.BlueTeamUiState
import dev.paulinotech.atlas.acquisition.lab.EmfUiState
import dev.paulinotech.atlas.acquisition.lab.HeterogeneousComputeEngine
import dev.paulinotech.atlas.acquisition.lab.KalmanSignalFilter
import dev.paulinotech.atlas.acquisition.lab.NetOpsUiState
import dev.paulinotech.atlas.acquisition.lab.OpticalEnvUiState
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerUiState
import dev.paulinotech.atlas.acquisition.lab.VibrationUiState
import dev.paulinotech.atlas.tpu.AtlasTpuEngines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

class HeterogeneousComputeTest {

    @Test
    fun radix2FftLocatesExactHarmonicBin() {
        val n = 256
        val targetBin = 19
        val re = DoubleArray(n) { i -> sin(2.0 * PI * targetBin * i / n) }
        val im = DoubleArray(n)
        HeterogeneousComputeEngine.radix2Fft(re, im)
        val mags = DoubleArray(n / 2) { k -> hypot(re[k], im[k]) }
        val peakBin = mags.indices.maxByOrNull { mags[it] } ?: -1
        assertEquals(targetBin, peakBin)
        assertTrue("Expected strong peak magnitude, got ${mags[peakBin]}", mags[peakBin] > n * 0.45)
    }

    @Test
    fun kalmanFilterSmoothsNoisyRssiWithoutLaggingBias() {
        val kf = KalmanSignalFilter(processNoiseQ = 0.25, measurementNoiseR = 4.0)
        val noisy = listOf(-60.0, -72.0, -56.0, -68.0, -62.0, -64.0, -61.0, -65.0)
        var last = 0.0
        noisy.forEach { last = kf.update(it) }
        assertTrue("Expected smoothed estimate near -63 dBm, got $last", last in -67.0..-59.0)
    }

    @Test
    fun tpuFeatureExtractorsProduceBoundedFiniteVectors() {
        val cell = CellRecord("NR", true, 1, 100L shl 14, 10, 500, 394090, "311", "480", listOf(CellularMetric("NR SS-RSRP", -98, "dBm")), 1000L)
        val batch = CellBatch("e1", listOf(cell), 1, 1, CellDelivery.CALLBACK, 1000L, 1000L, 0L, "test")

        val wf = AtlasTpuEngines.extractWirelessFeatures(emptyList(), null, null, batch, null)
        assertEquals(48, wf.size)
        assertTrue(wf.all { it.isFinite() && it in 0f..1f })

        val ef = AtlasTpuEngines.extractEnvFusionFeatures(EmfUiState(magnitudeUt = 85f), ThermalPowerUiState(), OpticalEnvUiState(), VibrationUiState(), 55f)
        assertEquals(32, ef.size)
        assertTrue(ef.all { it.isFinite() && it in 0f..1f })

        val nf = AtlasTpuEngines.extractNetOpsFeatures(NetOpsUiState(), BlueTeamUiState())
        assertEquals(32, nf.size)
        assertTrue(nf.all { it.isFinite() && it in 0f..1f })
    }
}

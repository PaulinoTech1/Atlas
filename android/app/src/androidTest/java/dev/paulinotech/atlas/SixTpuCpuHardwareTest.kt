package dev.paulinotech.atlas

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.BlueTeamUiState
import dev.paulinotech.atlas.acquisition.lab.EmfUiState
import dev.paulinotech.atlas.acquisition.lab.HeterogeneousComputeEngine
import dev.paulinotech.atlas.acquisition.lab.NetOpsUiState
import dev.paulinotech.atlas.acquisition.lab.OpticalEnvUiState
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerUiState
import dev.paulinotech.atlas.acquisition.lab.VibrationUiState
import dev.paulinotech.atlas.tpu.AtlasTpuEngines
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SixTpuCpuHardwareTest {

    @Test
    fun allSixTpuEnginesRunOnTensorG5AndEightCoreCpuSuitePasses() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            // 1. Head-to-head 6-Engine Tensor G5 NPU vs ARMv9 CPU XNNPACK Duel
            val (status, summary, rows) = HeterogeneousComputeEngine.runSixEngineTpuVsCpuDuel(ctx, iterations = 30)
            assertEquals("Expected all 6 TPU engines", 6, rows.size)
            val npuCount = rows.count { it.npuBackend.contains("Tensor G5") }
            Log.i("AtlasSixTpuHW", "DUEL_STATUS=$status")
            Log.i("AtlasSixTpuHW", "DUEL_SUMMARY=$summary")
            rows.forEach { r ->
                Log.i("AtlasSixTpuHW", "ROW=${r.engineName} | ${r.npuBackend} p50=${"%.2f".format(r.npuP50Ms)}ms (${r.npuInfPerSec}/s) vs CPU p50=${"%.2f".format(r.cpuP50Ms)}ms (${"%.2f".format(r.speedupX)}x)")
            }
            assertEquals("All 6 engines must execute on Google Tensor G5 NPU", 6, npuCount)

            // 2. Live one-shot checks on the 3 brand-new TPU engines (#4, #5, #6)
            val wRes = AtlasTpuEngines.runOneShot(
                ctx, "TPU #4", AtlasTpuEngines.WIRELESS_G5, AtlasTpuEngines.WIRELESS_CPU, "atlas_wireless_tpu",
                AtlasTpuEngines.extractWirelessFeatures(emptyList(), null, null, null, null),
                AtlasTpuEngines.WIRELESS_LABELS, "RF Health", "RF Risk"
            )
            assertTrue("TPU #4 must run on Tensor G5", wRes.backendLabel.contains("Tensor G5"))

            val eRes = AtlasTpuEngines.runOneShot(
                ctx, "TPU #5", AtlasTpuEngines.ENV_G5, AtlasTpuEngines.ENV_CPU, "atlas_env_fusion",
                AtlasTpuEngines.extractEnvFusionFeatures(EmfUiState(magnitudeUt = 140f, deltaUt = 95f, historyUt = listOf(120f, 160f, 125f, 155f)), ThermalPowerUiState(imuDieTempC = 44f), OpticalEnvUiState(), VibrationUiState(rmsMs2 = 2.0f), 74f),
                AtlasTpuEngines.ENV_LABELS, "EMI Index", "Anomaly"
            )
            assertTrue("TPU #5 must run on Tensor G5", eRes.backendLabel.contains("Tensor G5"))

            val nRes = AtlasTpuEngines.runOneShot(
                ctx, "TPU #6", AtlasTpuEngines.NETOPS_G5, AtlasTpuEngines.NETOPS_CPU, "atlas_netops_tpu",
                AtlasTpuEngines.extractNetOpsFeatures(NetOpsUiState(), BlueTeamUiState()),
                AtlasTpuEngines.NETOPS_LABELS, "Net Health", "Hardening"
            )
            assertTrue("TPU #6 must run on Tensor G5", nRes.backendLabel.contains("Tensor G5"))
            Log.i("AtlasSixTpuHW", "TPU4=${wRes.summaryDetail}")
            Log.i("AtlasSixTpuHW", "TPU5=${eRes.summaryDetail}")
            Log.i("AtlasSixTpuHW", "TPU6=${nRes.summaryDetail}")

            // 3. 8-Core ARMv9 CPU DSP & Hardware Crypto Suite
            val cpuRes = HeterogeneousComputeEngine.runCpuComputeSuite()
            assertTrue("Expected >= 4 CPU cores", cpuRes.cores.size >= 4)
            assertTrue("Expected fast multi-core FFT", (cpuRes.fftMultiCoreFftsPerSec ?: 0) > 100)
            assertTrue("Expected fast SHA-256", (cpuRes.sha256MbPerSec ?: 0f) > 50f)
            Log.i("AtlasSixTpuHW", "CPU_SUITE=${cpuRes.summary} | cores=${cpuRes.cores.size}")
        }
    }
}

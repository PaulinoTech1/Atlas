package dev.paulinotech.atlas

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.NetworkDiagnosticsToolkit
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerLabMonitor
import dev.paulinotech.atlas.acquisition.lab.TitanStrongBoxTools
import dev.paulinotech.atlas.acquisition.lab.TpuBenchmarkSuite
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pixel 10 Pro XL Phase 6 Hardware Verification:
 * 1) Titan M2 StrongBox HSM live EC P-256 KeyGen + ECDSA sign/verify + X.509 attestation chain.
 * 2) Thermal & Wattmeter Lab static probe (MLX90632 FIR sensor + Pixel Thermometer companion installed).
 * 3) Triple-Engine Tensor G5 TPU Live Benchmark (RF Brain + Ultrasonic + Vibration all on Tensor G5 NPU).
 * 4) Active Network / Wi-Fi PHY inspector.
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase6HardwareTest {

    @Test
    fun pixel10ProXlTitanStrongBoxThermalAndTripleTpuBenchmarkPass() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        // 1. Titan M2 StrongBox HSM self-test
        val titan = TitanStrongBoxTools.runTitanM2SelfTest(ctx)
        android.util.Log.i("AtlasPhase6Test", "TITAN_M2 level=${titan.securityLevelLabel} summary=${titan.attestationSummary} chain=${titan.certChainSummary}")
        assertNull("Expected no StrongBox error, got ${titan.error}", titan.error)
        assertTrue("Expected STRONGBOX security level, got ${titan.securityLevelLabel}", titan.securityLevelLabel.contains("STRONGBOX"))
        assertTrue("Expected VALID signature", titan.attestationSummary.contains("VALID"))

        // 2. Thermal Lab & MLX90632 FIR companion probe
        val thermal = ThermalPowerLabMonitor(ctx).inspectStatic()
        android.util.Log.i("AtlasPhase6Test", "THERMAL hasMlx90632=${thermal.hasMlx90632Hardware} pixelThermApp=${thermal.pixelThermometerInstalled}")
        assertTrue("Expected MLX90632 FIR hardware on Pixel 10 Pro XL", thermal.hasMlx90632Hardware)
        assertTrue("Expected Google Pixel Thermometer app installed", thermal.pixelThermometerInstalled)

        // 3. Triple-Engine Tensor G5 TPU Live Benchmark
        val bench = TpuBenchmarkSuite.runAllThreeEngines(ctx, iterations = 30)
        android.util.Log.i("AtlasPhase6Test", "TPU_BENCH summary=${bench.summaryLine} status=${bench.status}")
        bench.rows.forEach { r ->
            android.util.Log.i("AtlasPhase6Test", "  ENGINE ${r.engineName} backend=${r.backendLabel} p50=${"%.2f".format(r.p50Ms)}ms p95=${"%.2f".format(r.p95Ms)}ms ips=${r.throughputInfPerSec}")
        }
        assertEquals(3, bench.rows.size)
        assertTrue("Expected all 3 engines on Tensor G5 NPU", bench.rows.all { it.backendLabel.contains("Tensor G5") })

        // 4. Active Network Inspector
        val net = NetworkDiagnosticsToolkit.inspectActiveNetwork(ctx)
        android.util.Log.i("AtlasPhase6Test", "NET std=${net.wifiStandardLabel} summary=${net.linkSummary} ip=${net.localIpv4} gw=${net.gatewayIp}")
        assertTrue(net.linkSummary.isNotBlank())
    }
}

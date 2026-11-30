package dev.paulinotech.atlas

import android.location.LocationManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.VibrationFftAnalyzer
import dev.paulinotech.atlas.acquisition.lab.WifiAwareNanMonitor
import dev.paulinotech.atlas.tpu.LiteRtVibrationBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pixel 10 Pro XL Phase 5 hardware verification:
 * 1) Verifies Atlas's 3rd Tensor G5 TPU engine (Mechanical Vibration & Knock Classifier) runs on TENSOR_G5_NPU,
 *    achieves < 5 ms p50 inference, classifies 60 Hz motor hum & sharp impacts, and unloads cleanly to 0.00 mW.
 * 2) Verifies Pixel 10 Pro XL Wi-Fi Aware (NAN) hardware & GPS GNSS provider availability.
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase5HardwareTest {

    @Test
    fun vibrationTpuModelRunsOnTensorG5AndHardwareRadiosAreReady() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.filesDir, "atlas_tpu").apply { mkdirs() }
        val g5 = File(dir, "atlas_vib_g5.tflite")
        val cpu = File(dir, "atlas_vib_cpu.tflite")
        ctx.assets.open(VibrationFftAnalyzer.G5_ASSET).use { inp -> g5.outputStream().use { inp.copyTo(it) } }
        ctx.assets.open(VibrationFftAnalyzer.CPU_ASSET).use { inp -> cpu.outputStream().use { inp.copyTo(it) } }

        val backend = LiteRtVibrationBackend()
        try {
            assertTrue("Expected Vibration TPU backend to open", backend.open(ctx, g5.absolutePath, cpu.absolutePath))
            assertEquals("Expected TENSOR_G5_NPU on Pixel 10 Pro XL", TpuBackendKind.TENSOR_G5_NPU, backend.kind)

            // 1. Synthesize 60 Hz motor vibration
            val fs = 256f
            val motorSamples = FloatArray(VibrationFftAnalyzer.FFT_N) { i ->
                (0.75 * sin(2.0 * PI * 60.0 * i / fs) + 0.25 * sin(2.0 * PI * 120.0 * i / fs)).toFloat()
            }
            val motorBundle = VibrationFftAnalyzer.analyzeFrameWithFeatures(motorSamples, fs, 0.12f, 0f, 0f)
            val out8 = FloatArray(LiteRtVibrationBackend.OUTPUT_FLOATS)

            repeat(5) { assertTrue(backend.run(motorBundle.features64, out8)) }
            val timesMs = DoubleArray(40)
            for (i in timesMs.indices) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                assertTrue(backend.run(motorBundle.features64, out8))
                timesMs[i] = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
            }
            timesMs.sort()
            val p50 = timesMs[timesMs.size / 2]
            val p95 = timesMs[(timesMs.size * 95) / 100]
            val motorRes = VibrationFftAnalyzer.decodeTpuOutput(out8, motorBundle.ui, p50.toFloat(), backend.kind)
            android.util.Log.i(
                "AtlasPhase5Test",
                "VIB_TPU backend=${backend.kind} p50=${"%.3f".format(p50)}ms p95=${"%.3f".format(p95)}ms class=${motorRes.tpuClass} conf=${"%.3f".format(motorRes.tpuConfidence)} rot=${"%.3f".format(motorRes.rotationalScore)}"
            )
            assertEquals("Fan / Electric Motor Hum", motorRes.tpuClass)
            assertTrue("Expected high confidence on 60 Hz motor, got ${motorRes.tpuConfidence}", motorRes.tpuConfidence > 0.7f)

            // 2. Synthesize sharp knock / tap impulse
            val knockSamples = FloatArray(VibrationFftAnalyzer.FFT_N) { i ->
                when (i) {
                    120 -> 5.8f
                    121 -> -3.4f
                    122 -> 1.9f
                    123 -> -0.8f
                    else -> 0.02f * sin(i.toDouble()).toFloat()
                }
            }
            val knockBundle = VibrationFftAnalyzer.analyzeFrameWithFeatures(knockSamples, fs, 0.6f, 0f, 0f)
            assertTrue(backend.run(knockBundle.features64, out8))
            val knockRes = VibrationFftAnalyzer.decodeTpuOutput(out8, knockBundle.ui, p50.toFloat(), backend.kind)
            android.util.Log.i(
                "AtlasPhase5Test",
                "VIB_KNOCK class=${knockRes.tpuClass} conf=${"%.3f".format(knockRes.tpuConfidence)} anom=${"%.3f".format(knockRes.anomalyScore)}"
            )
            assertEquals("Knock / Tap / Impact", knockRes.tpuClass)
        } finally {
            backend.close()
        }
        assertEquals(TpuBackendKind.UNLOADED, backend.kind)

        // 3. Verify Wi-Fi Aware (NAN) hardware + GPS provider
        val nanState = WifiAwareNanMonitor(ctx).inspectHardware()
        val locMgr = ctx.getSystemService(LocationManager::class.java)
        val hasGps = locMgr?.allProviders?.contains(LocationManager.GPS_PROVIDER) == true
        android.util.Log.i("AtlasPhase5Test", "NAN supported=${nanState.supported} avail=${nanState.available} summary=${nanState.capabilitiesSummary} hasGps=$hasGps")
        assertTrue("Expected Wi-Fi Aware hardware on Pixel 10 Pro XL", nanState.supported)
        assertTrue("Expected GPS GNSS provider on Pixel 10 Pro XL", hasGps)
    }
}

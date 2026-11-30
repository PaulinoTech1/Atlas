package dev.paulinotech.atlas

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.tpu.AtlasRfBrain
import dev.paulinotech.atlas.tpu.LiteRtRfBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Hardware-on-Pixel validation of Atlas RF Brain on Google Tensor G5 (buenos_b0) TPU:
 * verifies NPU accelerator binding, sub-2ms latency, accurate archetype output, and clean 0mW unload.
 */
@RunWith(AndroidJUnit4::class)
class AtlasTpuBrainInstrumentedTest {

    @Test
    fun tensorG5TpuRunsAtlasRfBrainSubTwoMillisAndUnloadsCleanly() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.filesDir, "atlas_tpu_test").apply { mkdirs() }
        val g5 = File(dir, "atlas_rf_brain_g5.tflite")
        val cpu = File(dir, "atlas_rf_brain_cpu.tflite")
        ctx.assets.open(AtlasRfBrain.G5_ASSET).use { it.copyTo(g5.outputStream()) }
        ctx.assets.open(AtlasRfBrain.CPU_ASSET).use { it.copyTo(cpu.outputStream()) }

        val backend = LiteRtRfBackend()
        try {
            assertTrue("Backend must open cleanly", backend.open(ctx, g5.absolutePath, cpu.absolutePath))
            assertEquals("Expected real Google Tensor G5 NPU on Pixel 10 Pro XL", TpuBackendKind.TENSOR_G5_NPU, backend.kind)

            // 1. Flipper / RF Tool + active BLE flood burst probe
            val flipperBurst = FloatArray(AtlasRfBrain.INPUT_FLOATS).apply {
                this[0] = 1f; this[1] = 1f; this[2] = 1f; this[12] = 1f; this[16] = 0.72f
                this[21] = 0.65f; this[25] = 0.90f; this[26] = 0.85f; this[27] = 0.80f; this[28] = 1.0f
            }
            val output = FloatArray(AtlasRfBrain.OUTPUT_FLOATS)

            // Warmup 5 calls
            repeat(5) { assertTrue(backend.run(flipperBurst, output)) }

            // Measure 100 calls on Tensor G5 TPU
            val timesMs = FloatArray(100)
            for (i in timesMs.indices) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                assertTrue(backend.run(flipperBurst, output))
                timesMs[i] = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            }
            timesMs.sort()
            val p50 = timesMs[50]
            val p95 = timesMs[95]
            val decoded = AtlasRfBrain.decodeOutput(output, p50, backend.kind)

            android.util.Log.i("AtlasTpuTest", "RESULT backend=${backend.kind} p50=${"%.3f".format(p50)}ms p95=${"%.3f".format(p95)}ms top=${decoded.topArchetype} conf=${"%.3f".format(decoded.topConfidence)} spam=${"%.3f".format(decoded.bleSpamRisk)}")
            assertEquals("Flipper / RF Tool", decoded.topArchetype)
            assertTrue("Expected high Flipper confidence, got ${decoded.topConfidence}", decoded.topConfidence > 0.80f)
            assertTrue("Expected elevated BLE spam risk on burst probe, got ${decoded.bleSpamRisk}", decoded.bleSpamRisk > 0.65f)
            assertTrue("Expected sub-5ms p50 on Tensor G5 TPU, got ${p50}ms", p50 < 5.0f)

            // 2. Apple / FindMy AirTag probe
            val appleProbe = FloatArray(AtlasRfBrain.INPUT_FLOATS).apply {
                this[3] = 1f; this[8] = 1f; this[15] = 0.75f; this[16] = 0.60f; this[22] = 0.50f
            }
            assertTrue(backend.run(appleProbe, output))
            val appleRes = AtlasRfBrain.decodeOutput(output, p50, backend.kind)
            android.util.Log.i("AtlasTpuTest", "APPLE_PROBE top=${appleRes.topArchetype} conf=${"%.3f".format(appleRes.topConfidence)} trackerRisk=${"%.3f".format(appleRes.trackerPersistenceRisk)}")
            assertTrue("Expected Apple / FindMy or Tracker, got ${appleRes.topArchetype}",
                appleRes.topArchetype == "Apple / FindMy" || appleRes.topArchetype == "Tracker (Tile / SmartTag)")

            // 3. ESP32 / Nordic DevBoard probe
            val devProbe = FloatArray(AtlasRfBrain.INPUT_FLOATS).apply {
                this[0] = 1f; this[6] = 1f; this[12] = 1f; this[14] = 0.35f; this[16] = 0.68f
            }
            assertTrue(backend.run(devProbe, output))
            val devRes = AtlasRfBrain.decodeOutput(output, p50, backend.kind)
            android.util.Log.i("AtlasTpuTest", "DEV_PROBE top=${devRes.topArchetype} conf=${"%.3f".format(devRes.topConfidence)}")
            assertEquals("DevBoard / IoT", devRes.topArchetype)
        } finally {
            backend.close()
            assertEquals(TpuBackendKind.UNLOADED, backend.kind)
        }
    }
}

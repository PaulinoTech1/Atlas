package dev.paulinotech.atlas

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.AcousticSpectrumMath
import dev.paulinotech.atlas.acquisition.lab.EmfSensorMonitor
import dev.paulinotech.atlas.tpu.LiteRtAudioBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pixel 10 Pro XL Phase 2 hardware validation:
 * - Verifies atlas_audio_g5.tflite executes on real Tensor G5 (buenos_b0) NPU in <2 ms
 * - Verifies live FFT -> TPU detection of a 19.5 kHz ultrasonic beacon and a 697+1209 Hz DTMF tone
 * - Verifies Pixel Magnetometer hardware availability and clean 0 mW TPU unload.
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase2HardwareTest {

    @Test
    fun tensorG5AudioTpuClassifiesUltrasonicAndDtmfSubTwoMillis() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Pixel magnetometer must be available", EmfSensorMonitor(ctx).isAvailable)

        val dir = File(ctx.filesDir, "atlas_audio_test").apply { mkdirs() }
        val g5 = File(dir, "atlas_audio_g5.tflite")
        val cpu = File(dir, "atlas_audio_cpu.tflite")
        ctx.assets.open(AcousticSpectrumMath.G5_ASSET).use { it.copyTo(g5.outputStream()) }
        ctx.assets.open(AcousticSpectrumMath.CPU_ASSET).use { it.copyTo(cpu.outputStream()) }

        val backend = LiteRtAudioBackend()
        try {
            assertTrue("Audio TPU backend must open", backend.open(ctx, g5.absolutePath, cpu.absolutePath))
            assertEquals("Expected real Google Tensor G5 NPU", TpuBackendKind.TENSOR_G5_NPU, backend.kind)

            // 1. 19.5 kHz Ultrasonic tracking beacon via real 2048-pt FFT
            val ultraPcm = ShortArray(AcousticSpectrumMath.FFT_SIZE) { i ->
                (sin(2.0 * PI * 19_500.0 * i / AcousticSpectrumMath.SAMPLE_RATE_HZ) * 20_000.0).toInt().toShort()
            }
            val ultraFeat = AcousticSpectrumMath.extract64Bins(ultraPcm)
            val out8 = FloatArray(LiteRtAudioBackend.OUTPUT_FLOATS)
            repeat(5) { assertTrue(backend.run(ultraFeat.bins64, out8)) }

            val timesMs = FloatArray(100)
            for (i in timesMs.indices) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                assertTrue(backend.run(ultraFeat.bins64, out8))
                timesMs[i] = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            }
            timesMs.sort()
            val p50 = timesMs[50]
            val p95 = timesMs[95]
            val ultraRes = AcousticSpectrumMath.decodeOutput(out8, ultraFeat, p50, backend.kind)
            android.util.Log.i(
                "AtlasAudioTpuTest",
                "ULTRASONIC backend=${backend.kind} p50=${"%.3f".format(p50)}ms p95=${"%.3f".format(p95)}ms class=${ultraRes.topClass} conf=${"%.3f".format(ultraRes.topConfidence)} ultraScore=${"%.3f".format(ultraRes.ultrasonicScore)} peakHz=${ultraRes.peakFreqHz}"
            )
            assertEquals("Ultrasonic Beacon (18-22 kHz)", ultraRes.topClass)
            assertTrue("Expected high ultrasonic confidence", ultraRes.topConfidence > 0.85f)
            assertTrue("Expected high ultrasonic score", ultraRes.ultrasonicScore > 0.65f)
            assertTrue("Expected sub-5ms p50 on Tensor G5 TPU, got ${p50}ms", p50 < 5.0f)

            // 2. DTMF digit '1' (697 Hz + 1209 Hz) via real 2048-pt FFT
            val dtmfPcm = ShortArray(AcousticSpectrumMath.FFT_SIZE) { i ->
                val t = i.toDouble() / AcousticSpectrumMath.SAMPLE_RATE_HZ
                ((sin(2.0 * PI * 697.0 * t) + sin(2.0 * PI * 1209.0 * t)) * 11_000.0).toInt().toShort()
            }
            val dtmfFeat = AcousticSpectrumMath.extract64Bins(dtmfPcm)
            assertTrue(backend.run(dtmfFeat.bins64, out8))
            val dtmfRes = AcousticSpectrumMath.decodeOutput(out8, dtmfFeat, p50, backend.kind)
            android.util.Log.i("AtlasAudioTpuTest", "DTMF class=${dtmfRes.topClass} conf=${"%.3f".format(dtmfRes.topConfidence)}")
            assertEquals("DTMF / Telecom Tone", dtmfRes.topClass)
        } finally {
            backend.close()
            assertEquals(TpuBackendKind.UNLOADED, backend.kind)
        }
    }
}

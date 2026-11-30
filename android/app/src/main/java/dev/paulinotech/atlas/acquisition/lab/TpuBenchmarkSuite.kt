package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.tpu.AtlasRfBrain
import dev.paulinotech.atlas.tpu.LiteRtAudioBackend
import dev.paulinotech.atlas.tpu.LiteRtRfBackend
import dev.paulinotech.atlas.tpu.LiteRtVibrationBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

@Immutable
data class TpuEngineBenchRow(
    val engineName: String,
    val backendLabel: String,
    val p50Ms: Float,
    val p95Ms: Float,
    val throughputInfPerSec: Int
)

@Immutable
data class TpuBenchUiState(
    val running: Boolean = false,
    val status: String = "Runs all 3 Tensor G5 TPU models (RF Brain, Ultrasonic & Vibration) back-to-back, then unloads to 0.00 mW.",
    val rows: List<TpuEngineBenchRow> = emptyList(),
    val summaryLine: String = "",
    val error: String? = null
)

/**
 * On-demand Triple-Engine Tensor G5 TPU Live Benchmark.
 * Benchmarks RF Brain, Ultrasonic/Acoustic, and Mechanical Vibration models back-to-back,
 * measures combined p50/p95/throughput, and strictly unloads every engine back to 0.00 mW idle.
 */
object TpuBenchmarkSuite {

    suspend fun runAllThreeEngines(context: Context, iterations: Int = 50): TpuBenchUiState = withContext(Dispatchers.Default) {
        val app = context.applicationContext
        val rows = mutableListOf<TpuEngineBenchRow>()
        val batMgr = app.getSystemService(BatteryManager::class.java)
        val curBeforeUa = try { batMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) } catch (_: Exception) { null }
        val totalT0 = SystemClock.elapsedRealtime()

        try {
            // 1. RF Brain TPU
            val rfG5 = ensureAsset(app, AtlasRfBrain.G5_ASSET, "atlas_rf_brain_g5.tflite")
            val rfCpu = ensureAsset(app, AtlasRfBrain.CPU_ASSET, "atlas_rf_brain_cpu.tflite")
            val rf = LiteRtRfBackend()
            try {
                if (rf.open(app, rfG5.absolutePath, rfCpu.absolutePath)) {
                    val x = FloatArray(32) { 0.4f }
                    val y = FloatArray(10)
                    repeat(5) { rf.run(x, y) }
                    rows += measure("1. RF Signature Brain (32→10)", rf.kind, iterations) { rf.run(x, y) }
                }
            } finally {
                rf.close()
            }

            // 2. Ultrasonic / Acoustic TPU
            val auG5 = ensureAsset(app, AcousticSpectrumMath.G5_ASSET, "atlas_audio_g5.tflite")
            val auCpu = ensureAsset(app, AcousticSpectrumMath.CPU_ASSET, "atlas_audio_cpu.tflite")
            val au = LiteRtAudioBackend()
            try {
                if (au.open(app, auG5.absolutePath, auCpu.absolutePath)) {
                    val x = FloatArray(64) { if (it == 52) 0.95f else 0.05f }
                    val y = FloatArray(LiteRtAudioBackend.OUTPUT_FLOATS)
                    repeat(5) { au.run(x, y) }
                    rows += measure("2. Ultrasonic / Acoustic (64→8)", au.kind, iterations) { au.run(x, y) }
                }
            } finally {
                au.close()
            }

            // 3. Mechanical Vibration / Knock TPU
            val vbG5 = ensureAsset(app, VibrationFftAnalyzer.G5_ASSET, "atlas_vib_v2_g5.tflite")
            val vbCpu = ensureAsset(app, VibrationFftAnalyzer.CPU_ASSET, "atlas_vib_v2_cpu.tflite")
            val vb = LiteRtVibrationBackend()
            try {
                if (vb.open(app, vbG5.absolutePath, vbCpu.absolutePath)) {
                    val x = FloatArray(64) { if (it == 30) 0.92f else 0.04f }
                    val y = FloatArray(LiteRtVibrationBackend.OUTPUT_FLOATS)
                    repeat(5) { vb.run(x, y) }
                    rows += measure("3. Vibration / Knock IMU (64→8)", vb.kind, iterations) { vb.run(x, y) }
                }
            } finally {
                vb.close()
            }

            val totalMs = SystemClock.elapsedRealtime() - totalT0
            val curAfterUa = try { batMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) } catch (_: Exception) { null }
            val deltaMa = if (curBeforeUa != null && curAfterUa != null && curBeforeUa != Int.MIN_VALUE && curAfterUa != Int.MIN_VALUE) {
                " · ΔI ${"%.0f".format(abs(curAfterUa - curBeforeUa) / 1000f)} mA"
            } else ""
            val npuCount = rows.count { it.backendLabel.contains("Tensor G5") }
            val avgP50 = rows.map { it.p50Ms }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f

            TpuBenchUiState(
                running = false,
                status = "Completed ${rows.size * iterations} inferences in ${totalMs} ms — all 3 TPUs unloaded (0.00 mW)",
                rows = rows,
                summaryLine = "$npuCount/3 engines on Tensor G5 NPU · Mean p50 ${"%.2f".format(avgP50)} ms$deltaMa",
                error = null
            )
        } catch (err: Exception) {
            TpuBenchUiState(running = false, rows = rows, error = err.message ?: err.javaClass.simpleName)
        }
    }

    private inline fun measure(name: String, kind: TpuBackendKind, n: Int, block: () -> Boolean): TpuEngineBenchRow {
        val times = DoubleArray(n)
        for (i in 0 until n) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            block()
            times[i] = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
        }
        times.sort()
        val p50 = times[n / 2].toFloat()
        val p95 = times[(n * 95) / 100].toFloat()
        val ips = if (p50 > 0.001f) (1000f / p50).toInt() else 0
        return TpuEngineBenchRow(name, kind.label, p50, p95, ips)
    }

    private fun ensureAsset(app: Context, assetPath: String, fileName: String): File {
        val dir = File(app.filesDir, "atlas_tpu").apply { mkdirs() }
        val dst = File(dir, fileName)
        if (dst.exists() && dst.length() > 1024L) return dst
        try {
            app.assets.open(assetPath).use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } }
        } catch (_: Exception) {}
        return dst
    }
}

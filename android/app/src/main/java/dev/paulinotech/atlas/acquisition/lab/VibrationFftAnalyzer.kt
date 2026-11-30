package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.tpu.TpuBackendKind
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
data class VibrationUiState(
    val running: Boolean = false,
    val rmsMs2: Float = 0f,
    val peakG: Float = 0f,
    val dominantHz: Float = 0f,
    val equivalentRpm: Int = 0,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val sampleRateHz: Float = 0f,
    val spectrumBins: List<Float> = List(32) { 0f },
    val waveform: List<Float> = emptyList(),
    val assessment: String = "Idle",
    val tpuClass: String = "Idle",
    val tpuConfidence: Float = 0f,
    val anomalyScore: Float = 0f,
    val rotationalScore: Float = 0f,
    val tpuLatencyMs: Float? = null,
    val tpuBackend: TpuBackendKind = TpuBackendKind.UNLOADED,
    val tpuStatus: String = "Vibration Tensor G5 TPU unloaded (model released)"
)

data class VibrationFrameBundle(
    val ui: VibrationUiState,
    val features64: FloatArray
)

/**
 * 200-400 Hz Seismometer, Mechanical Vibration FFT Analyzer (Hz / RPM), Digital Spirit Level,
 * and 64-float Feature Extractor for Atlas's 3rd Tensor G5 TPU Model (Mechanical Vibration & Knock Classifier).
 * Uses Pixel 10 Pro XL's InvenSense ICM45631 HiFi IMU (zero runtime permissions).
 */
class VibrationFftAnalyzer(context: Context) {
    private val mgr = context.applicationContext.getSystemService(SensorManager::class.java)
    private var listener: SensorEventListener? = null
    private val ring = FloatArray(FFT_N)
    private var writeIdx = 0
    private var filled = 0
    private var peakG = 0f
    private var lastNs = 0L
    private var avgDtNs = 5_000_000.0 // ~200 Hz initial
    private var lastEmitMs = 0L
    private var pitchDeg = 0f
    private var rollDeg = 0f

    fun resetPeak() { peakG = 0f }

    fun start(onUpdate: (VibrationFrameBundle) -> Unit): Boolean {
        stop()
        val manager = mgr ?: return false
        val linAcc = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return false
        val grav = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        writeIdx = 0; filled = 0; peakG = 0f; lastNs = 0L

        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type == Sensor.TYPE_GRAVITY) {
                    val gx = event.values[0].toDouble()
                    val gy = event.values[1].toDouble()
                    val gz = event.values[2].toDouble()
                    pitchDeg = Math.toDegrees(atan2(gy, sqrt(gx * gx + gz * gz))).toFloat()
                    rollDeg = Math.toDegrees(atan2(-gx, gz)).toFloat()
                    return
                }
                val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                val mag = sqrt(x * x + y * y + z * z)
                if (lastNs > 0L) {
                    val dt = (event.timestamp - lastNs).coerceIn(1_000_000L, 50_000_000L)
                    avgDtNs = avgDtNs * 0.92 + dt * 0.08
                }
                lastNs = event.timestamp
                ring[writeIdx] = mag
                writeIdx = (writeIdx + 1) % FFT_N
                if (filled < FFT_N) filled++
                val g = mag / 9.80665f
                if (g > peakG) peakG = g

                val now = System.currentTimeMillis()
                if (filled >= 64 && now - lastEmitMs >= 100L) {
                    lastEmitMs = now
                    val ordered = FloatArray(FFT_N)
                    for (i in 0 until FFT_N) ordered[i] = ring[(writeIdx + i) % FFT_N]
                    val fs = (1e9 / avgDtNs).toFloat().coerceIn(20f, 450f)
                    onUpdate(analyzeFrameWithFeatures(ordered, fs, peakG, pitchDeg, rollDeg))
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        listener = l
        manager.registerListener(l, linAcc, SensorManager.SENSOR_DELAY_FASTEST)
        if (grav != null) manager.registerListener(l, grav, SensorManager.SENSOR_DELAY_UI)
        return true
    }

    fun stop() {
        val l = listener
        listener = null
        if (l != null) {
            try { mgr?.unregisterListener(l) } catch (_: Exception) {}
        }
    }

    companion object {
        const val FFT_N = 256
        const val G5_ASSET = "tpu/atlas_vib_g5.tflite"
        const val CPU_ASSET = "tpu/atlas_vib_cpu.tflite"

        val VIB_CLASSES = listOf(
            "Surface Calm / Stationary",
            "Fan / Electric Motor Hum",
            "Knock / Tap / Impact",
            "Vehicle / Engine Idle",
            "Bearing / Mechanical Roughness",
            "Footsteps / Structural Sway"
        )

        fun analyzeFrame(samples: FloatArray, sampleRateHz: Float, peakG: Float, pitchDeg: Float, rollDeg: Float): VibrationUiState =
            analyzeFrameWithFeatures(samples, sampleRateHz, peakG, pitchDeg, rollDeg).ui

        fun analyzeFrameWithFeatures(samples: FloatArray, sampleRateHz: Float, peakG: Float, pitchDeg: Float, rollDeg: Float): VibrationFrameBundle {
            val n = minOf(samples.size, FFT_N)
            val mean = samples.take(n).average().toFloat()
            val re = FloatArray(FFT_N)
            val im = FloatArray(FFT_N)
            var sumSq = 0f
            var framePeak = 0f
            var spikes = 0
            for (i in 0 until n) {
                val centered = samples[i] - mean
                val absC = kotlin.math.abs(centered)
                if (absC > framePeak) framePeak = absC
                sumSq += centered * centered
                val w = (0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))).toFloat()
                re[i] = centered * w
            }
            val rms = sqrt(sumSq / n.coerceAtLeast(1))
            val thresh = (rms * 2.5f).coerceAtLeast(0.15f)
            for (i in 0 until n) {
                if (kotlin.math.abs(samples[i] - mean) > thresh) spikes++
            }
            fftInPlace(re, im)

            val half = FFT_N / 2 // 128 bins up to fs/2
            val mags = FloatArray(half)
            var peakBin = 1
            var peakMag = 0f
            for (k in 1 until half) {
                val m = sqrt(re[k] * re[k] + im[k] * im[k]) / (FFT_N / 2f)
                mags[k] = m
                if (m > peakMag) { peakMag = m; peakBin = k }
            }
            val domHz = if (rms > 0.03f) (peakBin * sampleRateHz) / FFT_N else 0f
            val rpm = (domHz * 60f).toInt()
            val normScale = peakMag.coerceAtLeast(0.15f)

            // Compress 128 bins into 32 display bars
            val bins32 = List(32) { b ->
                var mx = 0f
                for (k in b * 4 until (b + 1) * 4) if (mags[k] > mx) mx = mags[k]
                (mx / normScale).coerceIn(0f, 1f)
            }

            // Build 64-float Tensor G5 TPU input vector:
            // [0..55] = 56 frequency bins spanning 0..112 Hz (~2 Hz/bin)
            // [56..63] = 8 kinematic features [rms, crest, domHz, lowR, midR, highR, flatness, impulse]
            val feat64 = FloatArray(64)
            val hzPerBin = sampleRateHz / FFT_N.toFloat()
            for (b in 0 until 56) {
                val fLo = b * 2f
                val fHi = (b + 1) * 2f
                val kLo = (fLo / hzPerBin).toInt().coerceIn(1, half - 1)
                val kHi = (fHi / hzPerBin).toInt().coerceIn(kLo, half - 1)
                var mx = 0f
                for (k in kLo..kHi) if (mags[k] > mx) mx = mags[k]
                feat64[b] = (mx / normScale).coerceIn(0f, 1f)
            }
            var tot = 1e-5f; var low = 0f; var mid = 0f; var high = 0f; var logSum = 0.0
            for (b in 0 until 56) {
                val v = feat64[b]
                tot += v
                when {
                    b < 6 -> low += v
                    b < 23 -> mid += v
                    else -> high += v
                }
                logSum += ln(v.toDouble() + 1e-4)
            }
            val geom = exp(logSum / 56.0).toFloat()
            val arith = (tot / 56f) + 1e-4f
            feat64[56] = (rms / 3.0f).coerceIn(0f, 1f)
            feat64[57] = ((framePeak / rms.coerceAtLeast(0.01f)) / 10.0f).coerceIn(0f, 1f)
            feat64[58] = (domHz / 120.0f).coerceIn(0f, 1f)
            feat64[59] = (low / tot).coerceIn(0f, 1f)
            feat64[60] = (mid / tot).coerceIn(0f, 1f)
            feat64[61] = (high / tot).coerceIn(0f, 1f)
            feat64[62] = (geom / arith).coerceIn(0f, 1f)
            feat64[63] = (spikes.toFloat() / 18f).coerceIn(0f, 1f)

            val wave = samples.takeLast(64)
            val assessment = when {
                rms >= 1.5f -> "Heavy vibration / impact"
                rms >= 0.35f -> "Active motor / mechanical vibration"
                rms >= 0.06f -> "Subtle surface tremor"
                else -> "Surface calm / level"
            }
            val ui = VibrationUiState(
                running = true,
                rmsMs2 = rms,
                peakG = peakG,
                dominantHz = domHz,
                equivalentRpm = rpm,
                pitchDeg = pitchDeg,
                rollDeg = rollDeg,
                sampleRateHz = sampleRateHz,
                spectrumBins = bins32,
                waveform = wave,
                assessment = assessment
            )
            return VibrationFrameBundle(ui, feat64)
        }

        fun decodeTpuOutput(out8: FloatArray, base: VibrationUiState, latencyMs: Float, backend: TpuBackendKind): VibrationUiState {
            var maxLogit = Float.NEGATIVE_INFINITY
            for (i in 0 until 6) if (out8[i] > maxLogit) maxLogit = out8[i]
            var sumExp = 0.0
            val probs = FloatArray(6)
            for (i in 0 until 6) {
                val e = exp((out8[i] - maxLogit).toDouble())
                probs[i] = e.toFloat()
                sumExp += e
            }
            var bestIdx = 0
            for (i in 0 until 6) {
                probs[i] = (probs[i] / sumExp.coerceAtLeast(1e-9)).toFloat()
                if (probs[i] > probs[bestIdx]) bestIdx = i
            }
            val cls = VIB_CLASSES[bestIdx]
            val conf = probs[bestIdx]
            val anom = out8[6].coerceIn(0f, 1f)
            val rot = out8[7].coerceIn(0f, 1f)
            return base.copy(
                tpuClass = cls,
                tpuConfidence = conf,
                anomalyScore = anom,
                rotationalScore = rot,
                tpuLatencyMs = latencyMs,
                tpuBackend = backend,
                tpuStatus = "${backend.label} · ${"%.2f".format(latencyMs)} ms · $cls (${(conf * 100).toInt()}%)"
            )
        }

        private fun fftInPlace(re: FloatArray, im: FloatArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2.0 * PI / len
                val wlenRe = cos(ang).toFloat(); val wlenIm = sin(ang).toFloat()
                var i = 0
                while (i < n) {
                    var wRe = 1f; var wIm = 0f
                    val half = len shr 1
                    for (k in 0 until half) {
                        val uRe = re[i + k]; val uIm = im[i + k]
                        val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                        val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                        re[i + k] = uRe + vRe; im[i + k] = uIm + vIm
                        re[i + k + half] = uRe - vRe; im[i + k + half] = uIm - vIm
                        val nw = wRe * wlenRe - wIm * wlenIm
                        wIm = wRe * wlenIm + wIm * wlenRe
                        wRe = nw
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}

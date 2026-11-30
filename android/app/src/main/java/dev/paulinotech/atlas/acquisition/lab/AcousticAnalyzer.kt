package dev.paulinotech.atlas.acquisition.lab

import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.tpu.TpuBackendKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

@Immutable
data class AcousticUiState(
    val running: Boolean = false,
    val backend: TpuBackendKind = TpuBackendKind.UNLOADED,
    val status: String = "Acoustic / ultrasonic analyzer idle (TPU unloaded, 0.00 mW)",
    val topClass: String = "Idle",
    val topConfidence: Float = 0f,
    val ultrasonicScore: Float = 0f,
    val tonalPurity: Float = 0f,
    val peakFreqHz: Int = 0,
    val ultrasonicPeakHz: Int = 0,
    val ultrasonicPeakDb: Float = -90f,
    val latencyMs: Float? = null,
    val bins64: List<Float> = List(64) { 0f },
    val error: String? = null
)

/**
 * Pure-Kotlin Radix-2 2048-point FFT + 64-bin log-magnitude spectrogram (0..24 kHz at 48 kHz sample rate)
 * feeding Atlas's Tensor G5 TPU Audio/Ultrasonic Classifier. Processes RAM-only PCM frames; never saves audio.
 */
object AcousticSpectrumMath {
    const val SAMPLE_RATE_HZ = 48_000
    const val FFT_SIZE = 2048
    const val NUM_BINS = 64
    const val G5_ASSET = "tpu/atlas_audio_g5.tflite"
    const val CPU_ASSET = "tpu/atlas_audio_cpu.tflite"

    val CLASSES = listOf(
        "Ambient / Quiet",
        "Ultrasonic Beacon (18-22 kHz)",
        "DTMF / Telecom Tone",
        "FSK / Digital Chirp",
        "Coil Whine / Switching PSU",
        "Voice / Broadband Audio"
    )

    private val hann = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }

    data class FrameFeatures(
        val bins64: FloatArray,
        val peakFreqHz: Int,
        val ultrasonicPeakHz: Int,
        val ultrasonicPeakDb: Float
    )

    fun extract64Bins(pcm: ShortArray): FrameFeatures {
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        val n = minOf(pcm.size, FFT_SIZE)
        for (i in 0 until n) {
            re[i] = (pcm[i] / 32768f) * hann[i]
        }
        fftInPlace(re, im)

        val half = FFT_SIZE / 2 // 1024 bins covering 0..24,000 Hz (23.4375 Hz/bin)
        val groupSize = half / NUM_BINS // 16 FFT bins per output bin (375 Hz/bin)
        val out = FloatArray(NUM_BINS)
        var maxMag = 1e-9f
        var peakBin = 0
        var ultraMaxDb = -90f
        var ultraPeakHz = 0

        for (b in 0 until NUM_BINS) {
            var binMax = 1e-9f
            val start = b * groupSize
            val end = start + groupSize
            for (k in start until end) {
                val mag = sqrt(re[k] * re[k] + im[k] * im[k]) / (FFT_SIZE / 2f)
                if (mag > binMax) binMax = mag
                if (mag > maxMag && k >= 2) {
                    maxMag = mag
                    peakBin = k
                }
                val freqHz = (k * SAMPLE_RATE_HZ) / FFT_SIZE
                if (freqHz in 18_000..22_500) {
                    val db = (20.0 * log10(mag.toDouble().coerceAtLeast(1e-5))).toFloat()
                    if (db > ultraMaxDb) {
                        ultraMaxDb = db
                        ultraPeakHz = freqHz
                    }
                }
            }
            val db = (20.0 * log10(binMax.toDouble().coerceAtLeast(1e-5))).toFloat()
            out[b] = ((db + 90f) / 90f).coerceIn(0f, 1f)
        }
        val peakFreqHz = (peakBin * SAMPLE_RATE_HZ) / FFT_SIZE
        return FrameFeatures(out, peakFreqHz, ultraPeakHz, ultraMaxDb)
    }

    fun decodeOutput(raw8: FloatArray, features: FrameFeatures, latencyMs: Float, backend: TpuBackendKind): AcousticUiState {
        val logits = FloatArray(6) { raw8.getOrElse(it) { 0f } }
        val maxL = logits.maxOrNull() ?: 0f
        val exps = FloatArray(6) { exp((logits[it] - maxL).toDouble()).toFloat() }
        val sum = exps.sum().coerceAtLeast(1e-6f)
        var bestIdx = 0
        var bestProb = 0f
        for (i in 0 until 6) {
            val p = exps[i] / sum
            if (p > bestProb) { bestProb = p; bestIdx = i }
        }
        return AcousticUiState(
            running = true,
            backend = backend,
            status = "${backend.label} · ${"%.2f".format(latencyMs)} ms · ${CLASSES[bestIdx]}",
            topClass = CLASSES[bestIdx],
            topConfidence = bestProb,
            ultrasonicScore = raw8.getOrElse(6) { 0f }.coerceIn(0f, 1f),
            tonalPurity = raw8.getOrElse(7) { 0f }.coerceIn(0f, 1f),
            peakFreqHz = features.peakFreqHz,
            ultrasonicPeakHz = features.ultrasonicPeakHz,
            ultrasonicPeakDb = features.ultrasonicPeakDb,
            latencyMs = latencyMs,
            bins64 = features.bins64.toList(),
            error = null
        )
    }

    fun fallbackClassify(features: FrameFeatures): AcousticUiState {
        val b = features.bins64
        val ultraMax = (48..59).maxOf { b[it] }
        val coilMax = (27..46).maxOf { b[it] }
        val lowMax = (1..6).maxOf { b[it] }
        val raw = FloatArray(8)
        val idx = when {
            ultraMax > 0.48f -> 1
            coilMax > 0.45f -> 4
            lowMax > 0.55f -> 2
            b.maxOrNull() ?: 0f > 0.35f -> 5
            else -> 0
        }
        raw[idx] = 3.0f
        raw[6] = if (idx == 1) ultraMax else (ultraMax * 0.3f)
        raw[7] = (b.maxOrNull() ?: 0f)
        return decodeOutput(raw, features, 0.05f, TpuBackendKind.FALLBACK_RULES)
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
            val wlenRe = cos(ang).toFloat()
            val wlenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}

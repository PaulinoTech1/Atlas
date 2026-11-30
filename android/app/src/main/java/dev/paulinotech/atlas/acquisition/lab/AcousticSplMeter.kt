package dev.paulinotech.atlas.acquisition.lab

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.sqrt

@Immutable
data class AcousticSplUiState(
    val running: Boolean = false,
    val splDb: Float = 0f,
    val peakDb: Float = 0f,
    val minDb: Float = 0f,
    val avgDb: Float = 0f,
    val noiseLabel: String = "Idle",
    val rt60Seconds: Float? = null,
    val roomAcousticLabel: String = "Clap loudly to measure room echo / RT60 decay",
    val historyDb: List<Float> = emptyList(),
    val error: String? = null
)

/**
 * RAM-only Acoustic Sound Level (dB SPL) Meter & Impulse Clap RT60 Echo Estimator.
 * Reuses Atlas's existing RECORD_AUDIO permission — never records or saves audio to disk.
 */
object AcousticSplMeter {
    private const val SAMPLE_RATE = 48_000
    private const val FRAME_SAMPLES = 2400 // 50 ms frame
    // Calibration offset mapping 16-bit full-scale RMS (0 dBFS) to approx ~112 dB SPL on Pixel MEMS microphones
    private const val PIXEL_MIC_REF_DB = 112.0f

    @SuppressLint("MissingPermission")
    suspend fun runLiveMeter(onUpdate: (AcousticSplUiState) -> Unit) = withContext(Dispatchers.IO) {
        var recorder: AudioRecord? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_SAMPLES * 2)
            recorder = AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
                )
            }
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone failed to initialize for SPL meter." }
            recorder.startRecording()

            val buf = ShortArray(FRAME_SAMPLES)
            val hist = ArrayDeque<Float>(64)
            var peak = 0f
            var minVal = 130f
            var sumDb = 0.0
            var frames = 0
            var noiseFloor = 40f
            var clapPeakDb = 0f
            var clapStartMs = 0L
            var trackingDecay = false
            var lastRt60: Float? = null
            var roomLabel = "Clap sharply to measure room echo / RT60 decay"

            while (isActive) {
                val read = recorder.read(buf, 0, buf.size)
                if (read <= 0) { delay(20); continue }
                val spl = computeSplDb(buf, read)
                if (spl > peak) peak = spl
                if (spl < minVal) minVal = spl
                sumDb += spl
                frames++
                if (hist.size >= 60) hist.removeFirst()
                hist.addLast(spl)

                // Track ambient noise floor & clap impulse RT60 decay (T20 extrapolated to T60 = 3x T20)
                val now = System.currentTimeMillis()
                if (!trackingDecay) {
                    noiseFloor = noiseFloor * 0.94f + spl * 0.06f
                    if (spl > noiseFloor + 18f && spl > 68f) {
                        trackingDecay = true
                        clapPeakDb = spl
                        clapStartMs = now
                    }
                } else {
                    if (spl > clapPeakDb) {
                        clapPeakDb = spl
                        clapStartMs = now
                    } else if (spl <= (clapPeakDb - 20f).coerceAtLeast(noiseFloor + 3f)) {
                        val drop = (clapPeakDb - spl).coerceAtLeast(10f)
                        val dtSec = ((now - clapStartMs).coerceAtLeast(30L)) / 1000f
                        val rt60 = (dtSec * (60f / drop)).coerceIn(0.10f, 5.0f)
                        lastRt60 = rt60
                        roomLabel = classifyRoomRt60(rt60)
                        trackingDecay = false
                    } else if (now - clapStartMs > 2500L) {
                        trackingDecay = false
                    }
                }

                onUpdate(
                    AcousticSplUiState(
                        running = true,
                        splDb = spl,
                        peakDb = peak,
                        minDb = if (minVal > 125f) spl else minVal,
                        avgDb = (sumDb / frames).toFloat(),
                        noiseLabel = classifyNoise(spl),
                        rt60Seconds = lastRt60,
                        roomAcousticLabel = roomLabel,
                        historyDb = hist.toList(),
                        error = null
                    )
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (sec: SecurityException) {
            onUpdate(AcousticSplUiState(running = false, error = "Grant Microphone permission to run live SPL & RT60 meter."))
        } catch (err: Exception) {
            onUpdate(AcousticSplUiState(running = false, error = err.message ?: err.javaClass.simpleName))
        } finally {
            try { recorder?.stop() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
        }
    }

    fun computeSplDb(pcm: ShortArray, length: Int = pcm.size): Float {
        if (length <= 0) return 20f
        var sumSq = 0.0
        for (i in 0 until length) {
            val norm = pcm[i] / 32768.0
            sumSq += norm * norm
        }
        val rms = sqrt(sumSq / length).coerceAtLeast(1e-5)
        val dbfs = (20.0 * log10(rms)).toFloat()
        return (dbfs + PIXEL_MIC_REF_DB).coerceIn(20f, 120f)
    }

    fun classifyNoise(db: Float): String = when {
        db < 35f -> "Whisper / Quiet Studio"
        db < 50f -> "Quiet Room / Library"
        db < 65f -> "Normal Conversation / Office"
        db < 80f -> "Busy Street / Loud Audio"
        db < 92f -> "Heavy Machinery / Very Loud"
        else -> "Hazard Level — Hearing Protection!"
    }

    fun classifyRoomRt60(rt60Sec: Float): String = when {
        rt60Sec < 0.35f -> "RT60 ${"%.2f".format(rt60Sec)}s · Acoustically Dead / Treated"
        rt60Sec < 0.75f -> "RT60 ${"%.2f".format(rt60Sec)}s · Normal Living Room / Office"
        rt60Sec < 1.40f -> "RT60 ${"%.2f".format(rt60Sec)}s · Reflective / Live Room"
        else -> "RT60 ${"%.2f".format(rt60Sec)}s · High Reverb / Hall or Garage"
    }
}

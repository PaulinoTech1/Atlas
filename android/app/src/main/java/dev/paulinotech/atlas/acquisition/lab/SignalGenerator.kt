package dev.paulinotech.atlas.acquisition.lab

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.sin

enum class WaveShape(val label: String) { SINE("Sine"), SQUARE("Square") }

@Immutable
data class SignalGenUiState(
    val playing: Boolean = false,
    val freqHz: Int = 1000,
    val shape: WaveShape = WaveShape.SINE,
    val status: String = "Signal generator idle (20 Hz – 21 kHz + DTMF)"
)

/**
 * Pocket Audio / Ultrasonic Function Generator & DTMF Synthesizer (zero runtime permissions).
 * Uses 48 kHz AudioTrack so tones up to 21,000 Hz (ultrasonic beacon testing) synthesize cleanly without aliasing.
 */
class SignalGenerator {
    private var track: AudioTrack? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    fun startTone(freqHz: Int, shape: WaveShape = WaveShape.SINE) {
        stop()
        val clamped = freqHz.coerceIn(20, 21_000)
        running = true
        thread = Thread {
            val sr = SAMPLE_RATE
            val chunk = 4800 // 100 ms buffer
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val at = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, chunk * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = at
            try {
                at.play()
                val buf = ShortArray(chunk)
                var phase = 0.0
                val step = 2.0 * PI * clamped / sr
                while (running) {
                    for (i in buf.indices) {
                        val s = sin(phase)
                        val v = if (shape == WaveShape.SQUARE) (if (s >= 0.0) 0.35 else -0.35) else (s * 0.45)
                        buf[i] = (v * 32767.0).toInt().toShort()
                        phase += step
                        if (phase > 2.0 * PI) phase -= 2.0 * PI
                    }
                    at.write(buf, 0, buf.size)
                }
            } catch (_: Exception) {
            } finally {
                try { at.stop() } catch (_: Exception) {}
                try { at.release() } catch (_: Exception) {}
                if (track === at) track = null
            }
        }.apply { isDaemon = true; start() }
    }

    fun playDtmfBurst(digit: Char, durationMs: Int = 220) {
        stop()
        val pair = DTMF_TABLE[digit] ?: return
        val samples = (SAMPLE_RATE * durationMs) / 1000
        val buf = generateDtmfPcm(pair.first, pair.second, samples)
        Thread {
            try {
                val at = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(buf.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                at.write(buf, 0, buf.size)
                at.play()
                Thread.sleep(durationMs + 40L)
                at.stop()
                at.release()
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { thread?.join(250) } catch (_: Exception) {}
        thread = null
        try { track?.stop() } catch (_: Exception) {}
        try { track?.release() } catch (_: Exception) {}
        track = null
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        val DTMF_TABLE = mapOf(
            '1' to (697 to 1209), '2' to (697 to 1336), '3' to (697 to 1477), 'A' to (697 to 1633),
            '4' to (770 to 1209), '5' to (770 to 1336), '6' to (770 to 1477), 'B' to (770 to 1633),
            '7' to (852 to 1209), '8' to (852 to 1336), '9' to (852 to 1477), 'C' to (852 to 1633),
            '*' to (941 to 1209), '0' to (941 to 1336), '#' to (941 to 1477), 'D' to (941 to 1633)
        )

        fun generateDtmfPcm(f1: Int, f2: Int, numSamples: Int): ShortArray = ShortArray(numSamples) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val v = (sin(2.0 * PI * f1 * t) + sin(2.0 * PI * f2 * t)) * 0.25
            (v * 32767.0).toInt().toShort()
        }
    }
}

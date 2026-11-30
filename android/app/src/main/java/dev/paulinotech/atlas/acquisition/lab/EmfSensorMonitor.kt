package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.sqrt

@Immutable
data class EmfUiState(
    val running: Boolean = false,
    val available: Boolean = true,
    val xUt: Float = 0f,
    val yUt: Float = 0f,
    val zUt: Float = 0f,
    val magnitudeUt: Float = 0f,
    val baselineUt: Float? = null,
    val deltaUt: Float = 0f,
    val peakUt: Float = 0f,
    val classification: String = "Idle",
    val historyUt: List<Float> = emptyList()
)

/**
 * 3-axis Magnetometer EMF / Hidden-Coil / Magnet Detector (zero runtime permissions).
 * Earth's background geomagnetic field is ~25–65 uT; tapping Zero Baseline isolates nearby magnets, coils, or electronics.
 */
class EmfSensorMonitor(context: Context) {
    private val manager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private var listener: SensorEventListener? = null
    private var baseline: Float? = null
    private var peak: Float = 0f
    private val ring = ArrayDeque<Float>()
    private var lastEmitMs = 0L

    val isAvailable: Boolean get() = sensor != null

    fun zeroBaseline(currentMag: Float) {
        baseline = currentMag
        peak = 0f
    }

    fun start(onUpdate: (EmfUiState) -> Unit): Boolean {
        stop()
        val mgr = manager ?: return false
        val magSensor = sensor ?: return false
        peak = 0f
        ring.clear()
        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val now = System.currentTimeMillis()
                if (now - lastEmitMs < 60L) return
                lastEmitMs = now
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val mag = sqrt(x * x + y * y + z * z)
                if (baseline == null) baseline = mag
                val delta = abs(mag - (baseline ?: mag))
                if (mag > peak) peak = mag
                ring.addLast(mag)
                if (ring.size > 64) ring.removeFirst()
                val label = classifyField(mag, delta)
                onUpdate(
                    EmfUiState(
                        running = true, available = true,
                        xUt = x, yUt = y, zUt = z,
                        magnitudeUt = mag, baselineUt = baseline, deltaUt = delta, peakUt = peak,
                        classification = label, historyUt = ring.toList()
                    )
                )
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        listener = l
        return mgr.registerListener(l, magSensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        val l = listener
        listener = null
        if (l != null) {
            try { manager?.unregisterListener(l) } catch (_: Exception) {}
        }
    }

    companion object {
        fun classifyField(magUt: Float, deltaUt: Float): String = when {
            deltaUt >= 120f || magUt >= 200f -> "Strong magnet / energized coil"
            deltaUt >= 35f || magUt >= 95f -> "Elevated EMF / ferromagnetic anomaly"
            deltaUt >= 12f -> "Mild magnetic perturbation"
            else -> "Geomagnetic baseline"
        }
    }
}

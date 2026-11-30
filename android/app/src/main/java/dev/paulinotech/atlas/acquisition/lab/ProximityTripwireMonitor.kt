package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Immutable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow
import kotlin.math.sqrt

@Immutable
data class TripwireUiState(
    val armed: Boolean = false,
    val proximityNear: Boolean = false,
    val proximityCm: Float? = null,
    val tripCount: Int = 0,
    val lastTripReason: String = "Standby — place phone facing doorway or on gear to detect proximity/motion tampering.",
    val recentEvents: List<String> = emptyList(),
    val cctKelvin: Int? = null,
    val lightSourceLabel: String = "—",
    val redNorm: Float = 0f,
    val greenNorm: Float = 0f,
    val blueNorm: Float = 0f
)

/**
 * Pixel Proximity + Motion Tamper Tripwire & TMD3743 Optical Color Temperature (Kelvin CCT) Analyzer.
 * Uses TMD3743 Proximity (type 8), TMD3743 RGB Color (type 65544), and ICM45631 Linear Acceleration (zero permissions).
 */
class ProximityTripwireMonitor(context: Context) {
    private val mgr = context.applicationContext.getSystemService(SensorManager::class.java)
    private var listener: SensorEventListener? = null
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var tripCount = 0
    private var wasNear = false
    private var lastMotionTripMs = 0L
    private var maxProxRange = 5f
    private var curState = TripwireUiState()

    fun resetCount(onUpdate: (TripwireUiState) -> Unit) {
        tripCount = 0
        curState = curState.copy(tripCount = 0, recentEvents = emptyList(), lastTripReason = "Trip counter cleared")
        onUpdate(curState)
    }

    fun start(onUpdate: (TripwireUiState) -> Unit): Boolean {
        stop()
        val m = mgr ?: return false
        val prox = m.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        val linAcc = m.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val colorSensor = m.getSensorList(Sensor.TYPE_ALL).firstOrNull { it.type == PixelOpticalEnvMonitor.TYPE_PIXEL_COLOR }
        maxProxRange = prox?.maximumRange?.takeIf { it > 0f } ?: 5f
        wasNear = false
        curState = TripwireUiState(armed = true, lastTripReason = "Armed — monitoring TMD3743 Proximity, ICM45631 Motion & Color Temp (CCT)")
        onUpdate(curState)

        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val now = System.currentTimeMillis()
                when (event.sensor.type) {
                    Sensor.TYPE_PROXIMITY -> {
                        val cm = event.values[0]
                        val near = cm < maxProxRange && cm < 4.5f
                        if (near && !wasNear) {
                            tripCount++
                            val msg = "${timeFmt.format(Date(now))} · PROXIMITY TRIP (${"%.1f".format(cm)} cm)"
                            curState = curState.copy(
                                armed = true,
                                proximityNear = true,
                                proximityCm = cm,
                                tripCount = tripCount,
                                lastTripReason = msg,
                                recentEvents = (listOf(msg) + curState.recentEvents).take(12)
                            )
                        } else {
                            curState = curState.copy(armed = true, proximityNear = near, proximityCm = cm)
                        }
                        wasNear = near
                        onUpdate(curState)
                    }
                    Sensor.TYPE_LINEAR_ACCELERATION -> {
                        val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                        val mag = sqrt(x * x + y * y + z * z)
                        if (mag > 1.8f && now - lastMotionTripMs > 1200L) {
                            lastMotionTripMs = now
                            tripCount++
                            val msg = "${timeFmt.format(Date(now))} · MOTION / TAMPER (${"%.2f".format(mag)} m/s²)"
                            curState = curState.copy(
                                armed = true,
                                tripCount = tripCount,
                                lastTripReason = msg,
                                recentEvents = (listOf(msg) + curState.recentEvents).take(12)
                            )
                            onUpdate(curState)
                        }
                    }
                    PixelOpticalEnvMonitor.TYPE_PIXEL_COLOR -> {
                        if (event.values.size >= 3) {
                            val r = event.values[0].coerceAtLeast(0f)
                            val g = event.values[1].coerceAtLeast(0f)
                            val b = event.values[2].coerceAtLeast(0f)
                            val mx = maxOf(r, g, b, 1e-3f)
                            val cct = estimateCctKelvin(r, g, b)
                            curState = curState.copy(
                                armed = true,
                                cctKelvin = cct,
                                lightSourceLabel = classifyCct(cct),
                                redNorm = (r / mx).coerceIn(0f, 1f),
                                greenNorm = (g / mx).coerceIn(0f, 1f),
                                blueNorm = (b / mx).coerceIn(0f, 1f)
                            )
                            onUpdate(curState)
                        }
                    }
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        listener = l
        if (prox != null) m.registerListener(l, prox, SensorManager.SENSOR_DELAY_UI)
        if (linAcc != null) m.registerListener(l, linAcc, SensorManager.SENSOR_DELAY_NORMAL)
        if (colorSensor != null) m.registerListener(l, colorSensor, SensorManager.SENSOR_DELAY_UI)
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
        /** McCamy's cubic approximation for Correlated Color Temperature (CCT in Kelvin) from linear RGB sensor counts. */
        fun estimateCctKelvin(r: Float, g: Float, b: Float): Int? {
            if (r + g + b < 1f) return null
            // Approximate CIE XYZ from RGB sensor primaries
            val x = 0.4124f * r + 0.3576f * g + 0.1805f * b
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val z = 0.0193f * r + 0.1192f * g + 0.9505f * b
            val sum = x + y + z
            if (sum <= 1e-4f) return null
            val cx = x / sum
            val cy = y / sum
            val n = (cx - 0.3320f) / (0.1858f - cy)
            val cct = (449.0 * n.toDouble().pow(3.0) + 3525.0 * n.toDouble().pow(2.0) + 6823.3 * n + 5520.33).toInt()
            return cct.coerceIn(1500, 12000)
        }

        fun classifyCct(kelvin: Int?): String = when {
            kelvin == null -> "Dark / No light"
            kelvin < 2600 -> "Candle / Sodium / Very Warm"
            kelvin < 3400 -> "Warm White / Incandescent (2700–3200K)"
            kelvin < 4500 -> "Neutral White LED / Fluorescent (3500–4400K)"
            kelvin < 5800 -> "Daylight / Sun (4500–5800K)"
            else -> "Cool Daylight / Overcast / Screen (>5800K)"
        }
    }
}

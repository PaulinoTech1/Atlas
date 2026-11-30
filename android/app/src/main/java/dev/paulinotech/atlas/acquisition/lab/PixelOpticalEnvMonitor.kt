package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Immutable
import kotlin.math.pow

@Immutable
data class OpticalEnvUiState(
    val running: Boolean = false,
    val lux: Float? = null,
    val frontColorRaw: List<Float> = emptyList(),
    val rearSpectralRaw: List<Float> = emptyList(),
    val rearSensorName: String? = null,
    val pressureHpa: Float? = null,
    val altitudeMeters: Float? = null,
    val baselineAltitudeMeters: Float? = null,
    val relativeFloorMeters: Float = 0f,
    val gyroTempC: Float? = null,
    val baroTempC: Float? = null,
    val lightFlickerHint: String = "Idle"
)

/**
 * Unlocks Pixel 10 Pro XL's unrestricted (perm: n/a) optical, spectral, barometric, and internal thermal sensors:
 * - STMicro VD6282 Rear Spectral / Flicker Sensor (type 65545)
 * - AMS TMD3743 Front Ambient Light (type 5) + RGB Color (type 65544)
 * - Goermicro SPL07003 Precision Barometer (type 6) + Baro Die Temp (type 65539)
 * - InvenSense ICM45631 Gyro Die Temp (type 65538)
 */
class PixelOpticalEnvMonitor(context: Context) {
    private val mgr = context.applicationContext.getSystemService(SensorManager::class.java)
    private var listener: SensorEventListener? = null
    private var state = OpticalEnvUiState()
    private var lastEmitMs = 0L
    private val rearRing = ArrayDeque<Float>()

    fun zeroElevation() {
        val alt = state.altitudeMeters ?: return
        state = state.copy(baselineAltitudeMeters = alt, relativeFloorMeters = 0f)
    }

    fun start(onUpdate: (OpticalEnvUiState) -> Unit): Boolean {
        stop()
        val manager = mgr ?: return false
        val all = manager.getSensorList(Sensor.TYPE_ALL)
        val light = manager.getDefaultSensor(Sensor.TYPE_LIGHT)
        val pressure = manager.getDefaultSensor(Sensor.TYPE_PRESSURE)
        val frontColor = all.firstOrNull { it.type == TYPE_PIXEL_COLOR || it.stringType == "com.google.sensor.color" }
        val rearLight = all.firstOrNull { it.type == TYPE_PIXEL_REAR_LIGHT || it.stringType == "com.google.sensor.rear_light" }
        val gyroTemp = all.firstOrNull { it.type == TYPE_PIXEL_GYRO_TEMP || it.stringType == "com.google.sensor.gyro_temperature" }
        val baroTemp = all.firstOrNull { it.type == TYPE_PIXEL_BARO_TEMP || it.stringType == "com.google.sensor.pressure_temp" }

        rearRing.clear()
        state = OpticalEnvUiState(running = true, rearSensorName = rearLight?.name)
        onUpdate(state)

        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_LIGHT -> {
                        state = state.copy(lux = event.values.firstOrNull())
                    }
                    Sensor.TYPE_PRESSURE -> {
                        val hpa = event.values.firstOrNull() ?: return
                        val alt = pressureToAltitudeMeters(hpa)
                        val base = state.baselineAltitudeMeters ?: alt
                        state = state.copy(
                            pressureHpa = hpa,
                            altitudeMeters = alt,
                            baselineAltitudeMeters = base,
                            relativeFloorMeters = alt - base
                        )
                    }
                    TYPE_PIXEL_COLOR -> {
                        state = state.copy(frontColorRaw = event.values.take(6).map { it })
                    }
                    TYPE_PIXEL_REAR_LIGHT -> {
                        val vals = event.values.take(8).map { it }
                        val first = vals.firstOrNull() ?: 0f
                        rearRing.addLast(first)
                        if (rearRing.size > 32) rearRing.removeFirst()
                        val hint = analyzeOpticalModulation(rearRing.toList())
                        state = state.copy(rearSpectralRaw = vals, lightFlickerHint = hint)
                    }
                    TYPE_PIXEL_GYRO_TEMP -> {
                        state = state.copy(gyroTempC = event.values.firstOrNull())
                    }
                    TYPE_PIXEL_BARO_TEMP -> {
                        state = state.copy(baroTempC = event.values.firstOrNull())
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastEmitMs >= 100L) {
                    lastEmitMs = now
                    onUpdate(state)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        listener = l
        listOfNotNull(light, pressure, frontColor, rearLight, gyroTemp, baroTemp).forEach { s ->
            try { manager.registerListener(l, s, SensorManager.SENSOR_DELAY_UI) } catch (_: Exception) {}
        }
        return true
    }

    fun stop() {
        val l = listener
        listener = null
        if (l != null) {
            try { mgr?.unregisterListener(l) } catch (_: Exception) {}
        }
        state = state.copy(running = false)
    }

    companion object {
        const val TYPE_PIXEL_GYRO_TEMP = 65538
        const val TYPE_PIXEL_BARO_TEMP = 65539
        const val TYPE_PIXEL_COLOR = 65544
        const val TYPE_PIXEL_REAR_LIGHT = 65545

        /** International Barometric Formula (meters above sea level at 1013.25 hPa standard). */
        fun pressureToAltitudeMeters(hpa: Float): Float =
            (44330.0 * (1.0 - (hpa.toDouble() / 1013.25).pow(1.0 / 5.255))).toFloat()

        fun analyzeOpticalModulation(samples: List<Float>): String {
            if (samples.size < 8) return "Sampling rear optical channel…"
            val mean = samples.average().toFloat().coerceAtLeast(1e-3f)
            val maxV = samples.maxOrNull() ?: mean
            val minV = samples.minOrNull() ?: mean
            val modDepth = ((maxV - minV) / mean).coerceAtLeast(0f)
            return when {
                modDepth > 0.35f -> "Strong optical modulation / flicker (${(modDepth * 100).toInt()}%)"
                modDepth > 0.10f -> "Mild light ripple (${(modDepth * 100).toInt()}%)"
                else -> "Steady illumination"
            }
        }
    }
}

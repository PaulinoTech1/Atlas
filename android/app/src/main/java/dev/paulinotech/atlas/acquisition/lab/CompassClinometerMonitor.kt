package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Immutable
data class CompassUiState(
    val running: Boolean = false,
    val magneticHeadingDeg: Float = 0f,
    val trueHeadingDeg: Float? = null,
    val declinationDeg: Float? = null,
    val cardinalLabel: String = "N",
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val fieldStrengthUt: Float = 0f,
    val magneticAnomalyWarning: Boolean = false,
    val lockedTargetDeg: Float? = null,
    val turnDeltaDeg: Float? = null
)

/**
 * Pixel 360° Precision Magnetic & True-North Compass, Clinometer & Target Bearing Lock.
 * Uses Geomagnetic Rotation Vector (type 20) + MMC5616 Magnetometer (zero permissions).
 */
class CompassClinometerMonitor(context: Context) {
    private val mgr = context.applicationContext.getSystemService(SensorManager::class.java)
    private var listener: SensorEventListener? = null
    private var rotMatrix = FloatArray(9)
    private var orient = FloatArray(3)
    private var lastFieldUt = 0f
    private var lockedDeg: Float? = null
    private var declination: Float? = null
    private var lastEmitMs = 0L

    fun setDeclinationFromLocation(lat: Double, lon: Double, altMeters: Double = 0.0) {
        val gmf = GeomagneticField(lat.toFloat(), lon.toFloat(), altMeters.toFloat(), System.currentTimeMillis())
        declination = gmf.declination
    }

    fun lockTarget(deg: Float?) {
        lockedDeg = deg
    }

    fun start(onUpdate: (CompassUiState) -> Unit): Boolean {
        stop()
        val m = mgr ?: return false
        val rot = m.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: m.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
            ?: return false
        val mag = m.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
                    val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                    lastFieldUt = sqrt(x * x + y * y + z * z)
                    return
                }
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.getOrientation(rotMatrix, orient)
                val now = System.currentTimeMillis()
                if (now - lastEmitMs < 60L) return
                lastEmitMs = now

                val magDeg = normalizeDeg(Math.toDegrees(orient[0].toDouble()).toFloat())
                val pitch = Math.toDegrees(orient[1].toDouble()).toFloat()
                val roll = Math.toDegrees(orient[2].toDouble()).toFloat()
                val dec = declination
                val trueDeg = dec?.let { normalizeDeg(magDeg + it) }
                val activeHeading = trueDeg ?: magDeg
                val delta = lockedDeg?.let { shortestSignedDeltaDeg(activeHeading, it) }
                // Normal Earth field is ~25..65 uT; outside 18..85 uT warns of ferrous/EMF compass distortion
                val anomaly = lastFieldUt > 0f && (lastFieldUt < 18f || lastFieldUt > 85f)

                onUpdate(
                    CompassUiState(
                        running = true,
                        magneticHeadingDeg = magDeg,
                        trueHeadingDeg = trueDeg,
                        declinationDeg = dec,
                        cardinalLabel = cardinalOf(activeHeading),
                        pitchDeg = pitch,
                        rollDeg = roll,
                        fieldStrengthUt = lastFieldUt,
                        magneticAnomalyWarning = anomaly,
                        lockedTargetDeg = lockedDeg,
                        turnDeltaDeg = delta
                    )
                )
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        listener = l
        m.registerListener(l, rot, SensorManager.SENSOR_DELAY_UI)
        if (mag != null) m.registerListener(l, mag, SensorManager.SENSOR_DELAY_UI)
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
        private val CARDINALS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

        fun normalizeDeg(deg: Float): Float = ((deg % 360f) + 360f) % 360f

        fun shortestSignedDeltaDeg(fromDeg: Float, toDeg: Float): Float {
            var d = normalizeDeg(toDeg) - normalizeDeg(fromDeg)
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }

        fun cardinalOf(deg: Float): String {
            val idx = ((normalizeDeg(deg) + 22.5f) / 45f).toInt() % 8
            return CARDINALS[idx]
        }
    }
}

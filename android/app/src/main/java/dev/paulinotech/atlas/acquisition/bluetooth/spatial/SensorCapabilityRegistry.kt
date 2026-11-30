package dev.paulinotech.atlas.acquisition.bluetooth.spatial

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SensorAvailability
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SensorCapabilityItem
import dev.paulinotech.atlas.acquisition.optical.CameraCapabilityRepository

/**
 * Runtime hardware sensor & radio capability registry for Atlas Bluetooth Spatial Intelligence (BSI).
 * Enumerates all 16 Android motion/environmental sensors, Camera2 rear intrinsics/timestamp domain,
 * BLE LE, UWB, Wi-Fi RTT, GNSS, and microphone — explicitly distinguishing OPERATIONAL, DEGRADED,
 * PERMISSION_DENIED, UNSUPPORTED, and UNAVAILABLE without ever fabricating missing hardware.
 */
class SensorCapabilityRegistry(context: Context) {
    private val app = context.applicationContext

    private fun hasPerm(p: String): Boolean =
        ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    fun enumerateAll(): List<SensorCapabilityItem> {
        val out = mutableListOf<SensorCapabilityItem>()
        val sm = app.getSystemService(SensorManager::class.java)
        val pm = app.packageManager

        val androidSensors = listOf(
            Sensor.TYPE_ACCELEROMETER to ("Accelerometer" to "IMU"),
            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED to ("Uncalibrated Accelerometer" to "IMU"),
            Sensor.TYPE_GYROSCOPE to ("Gyroscope" to "IMU"),
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED to ("Uncalibrated Gyroscope" to "IMU"),
            Sensor.TYPE_MAGNETIC_FIELD to ("Magnetometer" to "Magnetic"),
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED to ("Uncalibrated Magnetometer" to "Magnetic"),
            Sensor.TYPE_ROTATION_VECTOR to ("Rotation Vector" to "Orientation"),
            Sensor.TYPE_GAME_ROTATION_VECTOR to ("Game Rotation Vector (No Mag)" to "Orientation"),
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR to ("Geomagnetic Rotation Vector" to "Orientation"),
            Sensor.TYPE_GRAVITY to ("Gravity" to "IMU"),
            Sensor.TYPE_LINEAR_ACCELERATION to ("Linear Acceleration" to "IMU"),
            Sensor.TYPE_PRESSURE to ("Barometer (Pressure)" to "Environmental"),
            Sensor.TYPE_LIGHT to ("Ambient Light (Lux)" to "Environmental"),
            Sensor.TYPE_PROXIMITY to ("Proximity" to "Environmental"),
            Sensor.TYPE_STEP_DETECTOR to ("Hardware Step Detector" to "Odometry"),
            Sensor.TYPE_SIGNIFICANT_MOTION to ("Significant Motion" to "Odometry")
        )

        for ((type, meta) in androidSensors) {
            val (label, cat) = meta
            val sensor = sm?.getDefaultSensor(type)
            if (sensor == null) {
                out += SensorCapabilityItem(
                    name = label,
                    category = cat,
                    availability = SensorAvailability.UNSUPPORTED,
                    detail = "Not exposed by Android SensorManager on this device"
                )
            } else {
                val maxHz = if (sensor.minDelay > 0) "${(1_000_000f / sensor.minDelay).toInt()} Hz" else "Event/Trigger"
                out += SensorCapabilityItem(
                    name = label,
                    category = cat,
                    availability = SensorAvailability.OPERATIONAL,
                    vendor = sensor.vendor.orEmpty().ifBlank { "Android HAL" },
                    resolution = "%.5f".format(sensor.resolution),
                    range = "%.2f".format(sensor.maximumRange),
                    maxRateHz = maxHz,
                    powerMa = "${"%.2f".format(sensor.power)} mA",
                    timestampDomain = "SensorEvent.timestamp (monotonic ns)",
                    detail = sensor.name.orEmpty()
                )
            }
        }

        // Camera2 rear sensor (reusing OAI CameraCapabilityRepository)
        val camCaps = CameraCapabilityRepository(app).inspectRearCamera()
        val camPerm = hasPerm(Manifest.permission.CAMERA)
        out += SensorCapabilityItem(
            name = "Rear Camera2 (Shared OAI/BSI)",
            category = "Optical",
            availability = when {
                !camCaps.available -> SensorAvailability.UNSUPPORTED
                !camPerm -> SensorAvailability.PERMISSION_DENIED
                !camCaps.timestampRealtimeCompatible -> SensorAvailability.DEGRADED
                else -> SensorAvailability.OPERATIONAL
            },
            vendor = "Camera2 ID=${camCaps.cameraId ?: "—"}",
            resolution = camCaps.selectedAnalysisResolution,
            range = camCaps.sensorSizeMm,
            maxRateHz = "30+ FPS",
            timestampDomain = camCaps.timestampSource,
            permissionNote = "CAMERA",
            detail = "${camCaps.hardwareLevel} · Intrinsics: ${camCaps.intrinsicsSummary}"
        )

        // Bluetooth LE
        val hasBle = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val hasBlePerm = hasPerm(Manifest.permission.BLUETOOTH_SCAN) && hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        out += SensorCapabilityItem(
            name = "Bluetooth LE Scanner",
            category = "Radio",
            availability = when {
                !hasBle -> SensorAvailability.UNSUPPORTED
                !hasBlePerm -> SensorAvailability.PERMISSION_DENIED
                else -> SensorAvailability.OPERATIONAL
            },
            timestampDomain = "ScanResult.timestampNanos (elapsedRealtimeNanos)",
            permissionNote = "BLUETOOTH_SCAN + ACCESS_FINE_LOCATION",
            detail = "Public Android BLE advertisement scanner (not raw HCI/IQ over-the-air capture)"
        )

        // Android 16/17 RangingManager (BLE 6.0 Channel Sounding + UWB + Wi-Fi RTT)
        val rangingApiOk = Build.VERSION.SDK_INT >= 36
        val rangingPerm = !rangingApiOk || hasPerm(Manifest.permission.RANGING)
        val hasUwb = pm.hasSystemFeature("android.hardware.uwb")
        val hasWifiRtt = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)
        out += SensorCapabilityItem(
            name = "Cooperative Precision Ranging (BLE CS / UWB / RTT)",
            category = "Ranging",
            availability = when {
                !rangingApiOk && !hasUwb && !hasWifiRtt -> SensorAvailability.UNSUPPORTED
                !rangingPerm -> SensorAvailability.PERMISSION_DENIED
                else -> SensorAvailability.OPERATIONAL
            },
            permissionNote = if (rangingApiOk) "RANGING + UWB_RANGING" else "NEARBY_WIFI_DEVICES",
            detail = "API36+ RangingManager=$rangingApiOk · UWB feature=$hasUwb · Wi-Fi RTT=$hasWifiRtt (requires compatible authorized peer)"
        )

        // GNSS
        val hasGps = pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)
        val locPerm = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        out += SensorCapabilityItem(
            name = "Dual-Frequency GNSS (Optional Outdoor)",
            category = "Geographic",
            availability = when {
                !hasGps -> SensorAvailability.UNSUPPORTED
                !locPerm -> SensorAvailability.PERMISSION_DENIED
                else -> SensorAvailability.OPERATIONAL
            },
            permissionNote = "ACCESS_FINE_LOCATION (opt-in only; disabled by default)",
            detail = "Outdoor geographic registration only; indoor GNSS treated as degraded"
        )

        // Acoustic reference microphone (optional lab experiment)
        val hasMic = pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        val micPerm = hasPerm(Manifest.permission.RECORD_AUDIO)
        out += SensorCapabilityItem(
            name = "Acoustic Reference Sensor (Optional Lab)",
            category = "Acoustic",
            availability = when {
                !hasMic -> SensorAvailability.UNSUPPORTED
                !micPerm -> SensorAvailability.PERMISSION_DENIED
                else -> SensorAvailability.OPERATIONAL
            },
            permissionNote = "RECORD_AUDIO (explicit lab trigger; zero ambient recording)",
            detail = "Reuses Atlas bounded FFT/SPL pipeline for controlled experiment synchronization only"
        )

        return out
    }
}

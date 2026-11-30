package dev.paulinotech.atlas.acquisition.bluetooth.spatial.model

import androidx.compose.runtime.Immutable

enum class SpatialOperationalState(val label: String, val badgeCode: String) {
    FULL_FUSION("Full Multimodal Fusion", "FULL"),
    VISUAL_INERTIAL_ONLY("Visual-Inertial Only", "VIO"),
    RF_ONLY("RF-Only (No Pose Lock)", "RF"),
    COOPERATIVE_RANGING_ONLY("Cooperative Ranging", "RNG"),
    DEGRADED("Degraded Sensor Health", "DEG"),
    UNAVAILABLE("Unavailable / Idle", "OFF")
}

enum class SensorAvailability(val label: String, val code: String) {
    OPERATIONAL("Operational", "OK"),
    DEGRADED("Degraded", "DEG"),
    PERMISSION_DENIED("Permission Denied", "PRM"),
    UNSUPPORTED("Unsupported", "NOSUP"),
    UNAVAILABLE("Unavailable", "UNAV")
}

@Immutable
data class SensorCapabilityItem(
    val name: String,
    val category: String,
    val availability: SensorAvailability,
    val vendor: String = "—",
    val resolution: String = "—",
    val range: String = "—",
    val maxRateHz: String = "—",
    val powerMa: String = "—",
    val timestampDomain: String = "elapsedRealtimeNanos",
    val permissionNote: String = "None",
    val detail: String = ""
)

@Immutable
data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    fun norm(): Float = kotlin.math.sqrt(x * x + y * y + z * z)
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
}

@Immutable
data class Quaternion(val w: Float = 1f, val x: Float = 0f, val y: Float = 0f, val z: Float = 0f)

@Immutable
data class PoseEstimate(
    val positionMeters: Vec3 = Vec3(),
    val velocityMps: Vec3 = Vec3(),
    val orientation: Quaternion = Quaternion(),
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val angularVelocityRad: Vec3 = Vec3(),
    val timestampNanos: Long = 0L,
    val positionUncertaintyMeters: Float = 0.25f,
    val orientationUncertaintyDeg: Float = 3.0f,
    val trackingQuality: Float = 0f,
    val stationary: Boolean = true,
    val magneticFieldUt: Float? = null,
    val magneticDisturbanceDetected: Boolean = false,
    val magneticTrustFactor: Float = 1f,
    val relativeAltitudeMeters: Float? = null,
    val pressureHpa: Float? = null,
    val ambientLux: Float? = null,
    val proximityCm: Float? = null,
    val stepCount: Int = 0,
    val gnssEnabled: Boolean = false,
    val gnssSummary: String = "Geographic recording disabled"
)

@Immutable
data class FilteredRssiState(
    val address: String,
    val displayName: String,
    val rawRssiDbm: Int,
    val medianRssiDbm: Float,
    val hampelFilteredDbm: Float,
    val emaRssiDbm: Float,
    val kalmanRssiDbm: Float,
    val varianceDbSq: Float,
    val stabilityScore: Float,
    val sampleCount: Int,
    val outliersRejected: Int,
    val estimatedRangeMeters: Float,
    val rangeUncertaintyMeters: Float,
    val pathLossModelLabel: String,
    val lastObservedNanos: Long,
    val ageMs: Long
)

enum class RangingTechnology(val label: String) {
    BLE_CHANNEL_SOUNDING("BLE 6.0 Channel Sounding"),
    UWB("Ultra-Wideband (UWB)"),
    WIFI_RTT("Wi-Fi RTT (802.11mc/az)"),
    BLE_RSSI_FALLBACK("BLE RSSI Estimate (Uncalibrated Fallback)")
}

@Immutable
data class CooperativeRangeObservation(
    val peerId: String,
    val technology: RangingTechnology,
    val distanceMeters: Float,
    val stdMeters: Float,
    val timestampNanos: Long,
    val authorized: Boolean,
    val lineOfSightHint: String = "Unknown",
    val qualityNote: String = ""
)

@Immutable
data class SpatiallyRegisteredRfPoint(
    val timestampNanos: Long,
    val pose: Vec3,
    val orientation: Quaternion,
    val address: String,
    val rawRssiDbm: Int,
    val filteredRssiDbm: Float,
    val cooperativeRangeMeters: Float? = null,
    val measurementStdMeters: Float = 2.0f
)

@Immutable
data class LocalizedTargetEstimate(
    val targetAddress: String,
    val displayLabel: String,
    val positionMeters: Vec3?,
    val uncertaintyRadiusMeters: Float,
    val majorAxisMeters: Float,
    val minorAxisMeters: Float,
    val sampleCount: Int,
    val uniquePositionCount: Int,
    val gdop: Float,
    val underconstrained: Boolean,
    val methodLabel: String,
    val residualRmsMeters: Float,
    val confidenceNote: String
)

@Immutable
data class SpatialHeatmapCell(
    val xMeters: Float,
    val yMeters: Float,
    val predictedRssiDbm: Float,
    val uncertaintyDb: Float,
    val directlySampled: Boolean,
    val sampleCount: Int
)

@Immutable
data class OpticalRfCorrelationSummary(
    val samplePairs: Int = 0,
    val pearsonR: Float = 0f,
    val bestLagMs: Long = 0L,
    val statisticallyConsistent: Boolean = false,
    val summary: String = "Idle — run controlled LED/BLE experiment or load Replay fixture."
)

@Immutable
data class SpatialCalibrationProfile(
    val version: String = "atlas-bsi-cal-v1 (uncalibrated default — run bench calibration)",
    val referenceRssiAt1m: Float = -59f,
    val pathLossExponentN: Float = 2.4f,
    val environmentPreset: String = "Office / Mixed Indoor",
    val gyroBias: Vec3 = Vec3(),
    val accelBias: Vec3 = Vec3(),
    val baroBaselineHpa: Float? = null,
    val calibratedAtMillis: Long = 0L,
    val isDeviceCalibrated: Boolean = false
)

@Immutable
data class SpatialAblationRow(
    val configuration: String,
    val maeMeters: Float,
    val medianErrorMeters: Float,
    val rmseMeters: Float,
    val p95ErrorMeters: Float,
    val uncertaintyCoveragePct: Int,
    val note: String
)

@Immutable
data class SpatialDiagnostics(
    val imuHz: Float = 0f,
    val bleObsHz: Float = 0f,
    val fusionHz: Float = 0f,
    val queueDepth: Int = 0,
    val maxQueueDepth: Int = 512,
    val droppedObservations: Long = 0L,
    val activeBackend: String = "ARMv9 CPU (Deterministic EKF/NLS/Quaternion)",
    val syncUncertaintyMs: Float = 0f,
    val thermalStatus: String = "Nominal",
    val heapUsedMb: Float = 0f,
    val healthWarnings: List<String> = emptyList()
)

package dev.paulinotech.atlas.acquisition.optical

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import dev.paulinotech.atlas.acquisition.optical.model.CameraCapabilityReport

/**
 * Enumerates Pixel rear camera hardware capabilities via Camera2 API:
 * - Hardware level (LEGACY / LIMITED / FULL / LEVEL_3)
 * - Timestamp clock domain (REALTIME vs UNKNOWN — critical for visual-inertial & RF sync)
 * - Intrinsics, physical sensor dimensions, focal lengths, macro focus diopters, flash & exposure range
 * - Supported YUV_420_888 analysis resolutions
 */
class CameraCapabilityRepository(context: Context) {
    private val app = context.applicationContext

    fun inspectRearCamera(): CameraCapabilityReport {
        val mgr = app.getSystemService(CameraManager::class.java)
            ?: return CameraCapabilityReport(available = false, statusNote = "CameraManager unavailable")
        return try {
            val rearId = mgr.cameraIdList.firstOrNull { id ->
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: mgr.cameraIdList.firstOrNull()
                ?: return CameraCapabilityReport(available = false, statusNote = "No camera sensor enumerated")

            val ch = mgr.getCameraCharacteristics(rearId)
            val hwLevel = when (ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3 (Full RAW + YUV + Reprocessing)"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL (Per-frame manual control)"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                else -> "LEGACY"
            }
            val tsSource = ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
            val tsRealtime = tsSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            val tsLabel = if (tsRealtime) "REALTIME (monotonic elapsedRealtimeNanos-compatible)" else "UNKNOWN (offset required)"

            val physSize = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val sizeStr = if (physSize != null) "${"%.2f".format(physSize.width)} × ${"%.2f".format(physSize.height)} mm" else "—"
            val focals = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()
            val minDiopters = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val macroSupported = minDiopters >= 5.0f // <= 20 cm focus distance
            val flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val aeRange = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val aeStep = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            val aeStr = if (aeRange != null && aeStep != null) {
                "[${aeRange.lower}..+${aeRange.upper}] (step ${aeStep.numerator}/${aeStep.denominator} EV)"
            } else "Unavailable"

            val intrinsics = if (Build.VERSION.SDK_INT >= 23) ch.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION) else null
            val intrOk = intrinsics != null && intrinsics.size >= 5 && intrinsics[0] > 0f
            val intrStr = if (intrOk) {
                "fx=${"%.1f".format(intrinsics!![0])}, fy=${"%.1f".format(intrinsics[1])}, cx=${"%.1f".format(intrinsics[2])}, cy=${"%.1f".format(intrinsics[3])}"
            } else "Not exposed by HAL"

            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.sortedByDescending { it.width * it.height }
                ?.take(8)
                ?.map { "${it.width}x${it.height}" }
                .orEmpty()
            val selected = selectOptimalAnalysisSize(map?.getOutputSizes(ImageFormat.YUV_420_888))
            val orientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

            CameraCapabilityReport(
                available = true,
                cameraId = rearId,
                hardwareLevel = hwLevel,
                timestampSource = tsLabel,
                timestampRealtimeCompatible = tsRealtime,
                sensorSizeMm = sizeStr,
                focalLengthsMm = focals,
                minFocusDistanceDiopters = minDiopters,
                macroSupported = macroSupported,
                flashSupported = flash,
                exposureCompRange = aeStr,
                intrinsicsAvailable = intrOk,
                intrinsicsSummary = intrStr,
                supportedYuvResolutions = yuvSizes,
                selectedAnalysisResolution = "${selected.first}x${selected.second}",
                sensorOrientationDeg = orientation,
                statusNote = "Camera2 ID=$rearId · $hwLevel · ${if (macroSupported) "Macro ready" else "Standard AF"}"
            )
        } catch (e: Exception) {
            CameraCapabilityReport(
                available = false,
                statusNote = "Camera inspection failed: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    companion object {
        fun selectOptimalAnalysisSize(sizes: Array<android.util.Size>?): Pair<Int, Int> {
            if (sizes.isNullOrEmpty()) return 1280 to 720
            val preferred = sizes
                .filter { it.width in 960..1920 && it.height in 540..1080 }
                .minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) }
            return if (preferred != null) preferred.width to preferred.height else 1280 to 720
        }
    }
}

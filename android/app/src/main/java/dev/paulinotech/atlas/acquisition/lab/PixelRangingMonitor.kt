package dev.paulinotech.atlas.acquisition.lab

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.ranging.RangingCapabilities
import android.ranging.RangingManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

@Immutable
data class RangingTechRow(
    val name: String,
    val statusLabel: String,
    val enabled: Boolean,
    val detail: String
)

@Immutable
data class PixelRangingUiState(
    val apiSupported: Boolean = Build.VERSION.SDK_INT >= 36,
    val probing: Boolean = false,
    val status: String = "Android 17 Unified Ranging idle (BLE 6.0 Channel Sounding · UWB · Wi-Fi RTT)",
    val technologies: List<RangingTechRow> = emptyList(),
    val error: String? = null
)

/**
 * Android 16/17 Unified RangingManager probe for Pixel 10 Pro XL:
 * Inspects live hardware capabilities & regulatory availability of Bluetooth 6.0 Channel Sounding (BLE_CS),
 * Ultra-Wideband (UWB AoA / channels / DL-TDoA), Wi-Fi STA RTT, Wi-Fi NAN RTT, Wi-Fi PD, and BLE RSSI.
 */
class PixelRangingMonitor(context: Context) {
    private val app = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private var activeCallback: RangingManager.RangingCapabilitiesCallback? = null

    fun hasRangingPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 36) return true
        return ContextCompat.checkSelfPermission(app, Manifest.permission.RANGING) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun probe(onUpdate: (PixelRangingUiState) -> Unit): Boolean {
        stop()
        if (Build.VERSION.SDK_INT < 36) {
            onUpdate(PixelRangingUiState(apiSupported = false, status = "Unified RangingManager requires Android 16+ (API 36+)"))
            return false
        }
        val mgr = app.getSystemService(RangingManager::class.java)
        if (mgr == null) {
            onUpdate(PixelRangingUiState(apiSupported = false, error = "RangingManager service unavailable on this build"))
            return false
        }
        if (!hasRangingPermission()) {
            onUpdate(PixelRangingUiState(apiSupported = true, probing = false, error = "Grant Ranging permission to query live BLE 6.0 CS, UWB & Wi-Fi RTT capabilities."))
            return false
        }

        onUpdate(PixelRangingUiState(apiSupported = true, probing = true, status = "Querying Pixel 10 Pro XL RangingManager (BLE 6.0 CS · UWB · Wi-Fi RTT)…"))

        val cb = RangingManager.RangingCapabilitiesCallback { caps ->
            onUpdate(formatCapabilities(caps))
        }
        return try {
            activeCallback = cb
            mgr.registerCapabilitiesCallback(executor, cb)
            true
        } catch (sec: SecurityException) {
            activeCallback = null
            onUpdate(PixelRangingUiState(apiSupported = true, probing = false, error = "Ranging permission denied: ${sec.message}"))
            false
        } catch (err: Exception) {
            activeCallback = null
            onUpdate(PixelRangingUiState(apiSupported = true, probing = false, error = err.message ?: err.javaClass.simpleName))
            false
        }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= 36) {
            val cb = activeCallback
            activeCallback = null
            if (cb != null) {
                try { app.getSystemService(RangingManager::class.java)?.unregisterCapabilitiesCallback(cb) } catch (_: Exception) {}
            }
        }
    }

    companion object {
        @RequiresApi(36)
        fun availabilityLabel(code: Int): Pair<String, Boolean> = when (code) {
            RangingCapabilities.ENABLED -> "ENABLED" to true
            RangingCapabilities.DISABLED_USER -> "Disabled by user" to false
            RangingCapabilities.DISABLED_REGULATORY -> "Disabled (regulatory)" to false
            RangingCapabilities.DISABLED_USER_RESTRICTIONS -> "Restricted" to false
            else -> "Not supported" to false
        }

        @RequiresApi(36)
        @SuppressLint("InlinedApi")
        fun formatCapabilities(caps: RangingCapabilities): PixelRangingUiState {
            val avail = caps.technologyAvailability
            val rows = mutableListOf<RangingTechRow>()

            // 1. BLE 6.0 Channel Sounding
            val csCode = avail[RangingManager.BLE_CS] ?: RangingCapabilities.NOT_SUPPORTED
            val (csLabel, csOn) = availabilityLabel(csCode)
            val csCaps = caps.csCapabilities
            val csDetail = if (csCaps != null) {
                val lvls = csCaps.supportedSecurityLevels.sorted().joinToString(", ") { "L$it" }.ifEmpty { "default" }
                "Phase-based sub-meter BLE 6.0 ranging · Security levels: $lvls"
            } else "Bluetooth 6.0 Channel Sounding"
            rows += RangingTechRow("BLE 6.0 Channel Sounding", csLabel, csOn, csDetail)

            // 2. Ultra-Wideband (UWB)
            val uwbCode = avail[RangingManager.UWB] ?: RangingCapabilities.NOT_SUPPORTED
            val (uwbLabel, uwbOn) = availabilityLabel(uwbCode)
            val uwb = caps.uwbCapabilities
            val uwbDetail = if (uwb != null) {
                val chs = uwb.supportedChannels.joinToString(",")
                val dlTdoa = if (Build.VERSION.SDK_INT >= 37) uwb.isDlTdoaSupported else false
                val aoa = listOfNotNull(
                    if (uwb.isAzimuthalAngleSupported) "Az-AoA" else null,
                    if (uwb.isElevationAngleSupported) "El-AoA" else null,
                    if (dlTdoa) "DL-TDoA" else null
                ).joinToString(" · ").ifEmpty { "Distance" }
                val minMs = try { "${uwb.minimumRangingInterval.toMillis()} ms min" } catch (_: Exception) { "" }
                "Channels [$chs] · $aoa · $minMs"
            } else "Impulse-radio UWB centimeter ranging"
            rows += RangingTechRow("Ultra-Wideband (UWB)", uwbLabel, uwbOn, uwbDetail)

            // 3. Wi-Fi STA RTT (802.11mc/az)
            val staCode = avail[RangingManager.WIFI_STA_RTT] ?: RangingCapabilities.NOT_SUPPORTED
            val (staLabel, staOn) = availabilityLabel(staCode)
            val rtt = caps.rttRangingCapabilities
            val staDetail = if (rtt != null) {
                "802.11mc/az FTM · Periodic HW: ${if (rtt.hasPeriodicRangingHardwareFeature()) "YES" else "NO"}"
            } else "Wi-Fi AP FTM ranging"
            rows += RangingTechRow("Wi-Fi STA RTT (802.11mc/az)", staLabel, staOn, staDetail)

            // 4. Wi-Fi NAN RTT
            val nanCode = avail[RangingManager.WIFI_NAN_RTT] ?: RangingCapabilities.NOT_SUPPORTED
            val (nanLabel, nanOn) = availabilityLabel(nanCode)
            rows += RangingTechRow("Wi-Fi Aware NAN RTT", nanLabel, nanOn, "Router-less peer-to-peer Wi-Fi ranging")

            // 5. Wi-Fi Proximity Detection (API 37+)
            if (Build.VERSION.SDK_INT >= 37) {
                val pdCode = avail[RangingManager.WIFI_PD] ?: RangingCapabilities.NOT_SUPPORTED
                val (pdLabel, pdOn) = availabilityLabel(pdCode)
                rows += RangingTechRow("Wi-Fi Proximity Detection", pdLabel, pdOn, "Hardware proximity trigger")
            }

            // 6. BLE RSSI
            val rssiCode = avail[RangingManager.BLE_RSSI] ?: RangingCapabilities.NOT_SUPPORTED
            val (rssiLabel, rssiOn) = availabilityLabel(rssiCode)
            rows += RangingTechRow("BLE RSSI Ranging", rssiLabel, rssiOn, "Fallback RSSI distance estimator")

            val enabledCount = rows.count { it.enabled }
            return PixelRangingUiState(
                apiSupported = true,
                probing = true,
                status = "$enabledCount / ${rows.size} ranging technologies live on Pixel 10 Pro XL",
                technologies = rows,
                error = null
            )
        }
    }
}

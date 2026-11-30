package dev.paulinotech.atlas.acquisition.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import androidx.compose.runtime.Immutable
import java.util.concurrent.Executors

@Immutable
data class WifiRttMeasurement(
    val bssid: String,
    val distanceMeters: Float,
    val stdDevMeters: Float,
    val rssiDbm: Int,
    val attempted: Int,
    val successful: Int
)

@Immutable
data class WifiRttState(
    val supported: Boolean = false,
    val available: Boolean = false,
    val busy: Boolean = false,
    val responderCount: Int = 0,
    val status: String = "Wi-Fi RTT (802.11mc) ready",
    val results: List<WifiRttMeasurement> = emptyList(),
    val error: String? = null
)

/**
 * Pixel-native Wi-Fi RTT (IEEE 802.11mc / 802.11az) meter-level distance ranging against RTT-capable APs.
 * Uses Atlas's existing ACCESS_FINE_LOCATION + ACCESS_WIFI_STATE + CHANGE_WIFI_STATE permissions.
 */
class WifiRttRanger(context: Context) {
    private val app = context.applicationContext
    private val pm = app.packageManager
    private val wifiManager = app.getSystemService(WifiManager::class.java)
    private val rttManager = app.getSystemService(WifiRttManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    fun checkCapability(): WifiRttState {
        val supported = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)
        val available = supported && (rttManager?.isAvailable == true)
        return WifiRttState(
            supported = supported,
            available = available,
            status = when {
                !supported -> "Wi-Fi RTT hardware feature not reported"
                !available -> "Wi-Fi RTT hardware present — enable Wi-Fi & Location to range"
                else -> "Pixel Wi-Fi RTT (802.11mc) hardware active — tap Range to measure distance"
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun rangeOnce(onResult: (WifiRttState) -> Unit) {
        val cap = checkCapability()
        try {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.assertActiveRfTxAllowed("Wi-Fi RTT 802.11mc FTM")
        } catch (e: SecurityException) {
            onResult(cap.copy(busy = false, status = "Blocked by App TX/Net Lock", error = e.message))
            return
        }
        if (!cap.available || wifiManager == null || rttManager == null) {
            onResult(cap.copy(error = "Wi-Fi RTT unavailable right now."))
            return
        }
        try {
            val responders = wifiManager.scanResults.filter { it.is80211mcResponder }
                .take(RangingRequest.getMaxPeers())
            if (responders.isEmpty()) {
                onResult(
                    cap.copy(
                        responderCount = 0,
                        status = "No 802.11mc RTT responder APs found in current Wi-Fi scan (Google Nest / Ubiquiti / enterprise Wi-Fi 6+ APs support RTT).",
                        results = emptyList(),
                        error = null
                    )
                )
                return
            }
            val request = RangingRequest.Builder().addAccessPoints(responders).build()
            onResult(cap.copy(busy = true, responderCount = responders.size, status = "Ranging ${responders.size} RTT responder AP(s)…"))
            rttManager.startRanging(request, executor, object : RangingResultCallback() {
                override fun onRangingFailure(code: Int) {
                    onResult(cap.copy(busy = false, responderCount = responders.size, error = "RTT ranging failed (Android code $code)."))
                }

                override fun onRangingResults(results: List<RangingResult>) {
                    val ok = results.filter { it.status == RangingResult.STATUS_SUCCESS }.map { r ->
                        WifiRttMeasurement(
                            bssid = r.macAddress?.toString()?.uppercase() ?: "Unknown",
                            distanceMeters = r.distanceMm / 1000f,
                            stdDevMeters = r.distanceStdDevMm / 1000f,
                            rssiDbm = r.rssi,
                            attempted = r.numAttemptedMeasurements,
                            successful = r.numSuccessfulMeasurements
                        )
                    }.sortedBy { it.distanceMeters }
                    onResult(
                        cap.copy(
                            busy = false,
                            responderCount = responders.size,
                            status = if (ok.isEmpty()) "RTT responders replied without valid distance fix."
                            else "Ranged ${ok.size}/${responders.size} AP(s) via 802.11mc FTM",
                            results = ok,
                            error = null
                        )
                    )
                }
            })
        } catch (sec: SecurityException) {
            onResult(cap.copy(busy = false, error = "Grant Wi-Fi / Precise Location permission before RTT ranging."))
        } catch (err: Exception) {
            onResult(cap.copy(busy = false, error = err.message ?: err.javaClass.simpleName))
        }
    }
}

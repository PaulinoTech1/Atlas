package dev.paulinotech.atlas.acquisition.lab

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

@Immutable
data class SatelliteInfo(
    val svid: Int,
    val constellation: String,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val cn0DbHz: Float,
    val usedInFix: Boolean,
    val bandLabel: String
)

@Immutable
data class GnssSkyplotState(
    val running: Boolean = false,
    val status: String = "GNSS skyplot idle (uses Pixel dual-frequency L1/L5 receiver)",
    val satellites: List<SatelliteInfo> = emptyList(),
    val usedInFixCount: Int = 0,
    val dualFreqL5Count: Int = 0,
    val meanCn0DbHz: Float = 0f,
    val ttffSeconds: Float? = null,
    val fixLat: Double? = null,
    val fixLon: Double? = null,
    val fixAltMeters: Double? = null,
    val fixAccuracyMeters: Float? = null,
    val fixSpeedMps: Float? = null,
    val error: String? = null
)

/**
 * Pixel dual-frequency (L1/E1 + L5/E5a) GNSS constellation monitor (GPS, Galileo, GLONASS, BeiDou, QZSS, NavIC, SBAS).
 *
 * IMPORTANT: On Android, registerGnssStatusCallback() alone does NOT power on the GNSS baseband!
 * We actively request LocationManager.GPS_PROVIDER updates while running so the Pixel's L1+L5 receiver wakes up,
 * streams live satellite azimuth/elevation/C/N0, and stops cleanly when the user taps Stop or leaves Lab.
 */
class GnssSkyplotMonitor(context: Context) {
    private val app = context.applicationContext
    private val locManager = app.getSystemService(LocationManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()
    private var statusCallback: GnssStatus.Callback? = null
    private var locationListener: LocationListener? = null
    @Volatile private var latestState = GnssSkyplotState()

    @SuppressLint("MissingPermission")
    fun start(onUpdate: (GnssSkyplotState) -> Unit): Boolean {
        stop()
        val mgr = locManager ?: run {
            onUpdate(GnssSkyplotState(running = false, error = "LocationManager unavailable"))
            return false
        }
        val fineGranted = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted) {
            onUpdate(GnssSkyplotState(running = false, error = "Grant Precise Location permission to wake Pixel's L1/L5 GNSS receiver."))
            return false
        }
        if (!mgr.isLocationEnabled) {
            onUpdate(GnssSkyplotState(running = false, error = "System Location is turned OFF in Android Quick Settings. Enable Location and try again."))
            return false
        }
        if (!mgr.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            onUpdate(GnssSkyplotState(running = false, error = "GPS hardware provider is disabled in system settings."))
            return false
        }

        fun publish(next: GnssSkyplotState) {
            latestState = next
            onUpdate(next)
        }

        publish(GnssSkyplotState(running = true, status = "Waking Pixel L1/L5 GNSS receiver — acquiring satellites (best near a window or outdoors)…"))

        val cb = object : GnssStatus.Callback() {
            override fun onStarted() {
                publish(latestState.copy(running = true, status = "GNSS receiver active — listening for GPS / Galileo / GLONASS / BeiDou L1+L5…", error = null))
            }

            override fun onFirstFix(ttffMillis: Int) {
                val sec = ttffMillis / 1000f
                publish(latestState.copy(running = true, ttffSeconds = sec))
            }

            override fun onSatelliteStatusChanged(status: GnssStatus) {
                val list = ArrayList<SatelliteInfo>(status.satelliteCount)
                for (i in 0 until status.satelliteCount) {
                    val freqMhz = if (status.hasCarrierFrequencyHz(i)) status.getCarrierFrequencyHz(i) / 1_000_000f else 0f
                    list += SatelliteInfo(
                        svid = status.getSvid(i),
                        constellation = constellationName(status.getConstellationType(i)),
                        azimuthDeg = status.getAzimuthDegrees(i),
                        elevationDeg = status.getElevationDegrees(i),
                        cn0DbHz = status.getCn0DbHz(i),
                        usedInFix = status.usedInFix(i),
                        bandLabel = classifyBand(freqMhz)
                    )
                }
                val used = list.count { it.usedInFix }
                val l5 = list.count { it.bandLabel == "L5 / E5a" }
                val avgCn0 = list.filter { it.cn0DbHz > 0f }.takeIf { it.isNotEmpty() }?.map { it.cn0DbHz }?.average()?.toFloat() ?: 0f
                val statusText = if (list.isEmpty()) {
                    "GNSS receiver awake · 0 satellites tracked yet (move near window/sky for L1+L5 lock)"
                } else {
                    "${list.size} visible · $used in fix · $l5 L5/E5a · avg ${"%.1f".format(avgCn0)} dB-Hz"
                }
                publish(
                    latestState.copy(
                        running = true,
                        status = statusText,
                        satellites = list.sortedByDescending { it.cn0DbHz },
                        usedInFixCount = used,
                        dualFreqL5Count = l5,
                        meanCn0DbHz = avgCn0,
                        error = null
                    )
                )
            }

            override fun onStopped() {
                publish(latestState.copy(running = false, status = "GNSS skyplot stopped"))
            }
        }

        val locListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                publish(
                    latestState.copy(
                        running = true,
                        fixLat = location.latitude,
                        fixLon = location.longitude,
                        fixAltMeters = if (location.hasAltitude()) location.altitude else latestState.fixAltMeters,
                        fixAccuracyMeters = if (location.hasAccuracy()) location.accuracy else latestState.fixAccuracyMeters,
                        fixSpeedMps = if (location.hasSpeed()) location.speed else latestState.fixSpeedMps
                    )
                )
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {
                publish(latestState.copy(error = "GPS provider was disabled while monitoring."))
            }
        }

        return try {
            statusCallback = cb
            locationListener = locListener
            val ok = mgr.registerGnssStatusCallback(executor, cb)
            if (!ok) {
                stop()
                publish(GnssSkyplotState(running = false, error = "Android declined GNSS status registration (enable Location services)."))
                return false
            }
            // Actively request 1 Hz GPS fixes to power on the GNSS hardware!
            mgr.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                0f,
                locListener,
                Looper.getMainLooper()
            )
            true
        } catch (sec: SecurityException) {
            stop()
            publish(GnssSkyplotState(running = false, error = "Grant Precise Location permission to inspect GNSS satellites."))
            false
        } catch (err: Exception) {
            stop()
            publish(GnssSkyplotState(running = false, error = err.message ?: err.javaClass.simpleName))
            false
        }
    }

    fun stop() {
        val cb = statusCallback
        statusCallback = null
        val ll = locationListener
        locationListener = null
        if (ll != null) {
            try { locManager?.removeUpdates(ll) } catch (_: Exception) {}
        }
        if (cb != null) {
            try { locManager?.unregisterGnssStatusCallback(cb) } catch (_: Exception) {}
        }
    }

    companion object {
        fun constellationName(type: Int): String = when (type) {
            GnssStatus.CONSTELLATION_GPS -> "GPS"
            GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
            GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
            GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
            GnssStatus.CONSTELLATION_QZSS -> "QZSS"
            GnssStatus.CONSTELLATION_IRNSS -> "NavIC"
            GnssStatus.CONSTELLATION_SBAS -> "SBAS"
            else -> "Other"
        }

        fun classifyBand(freqMhz: Float): String = when {
            freqMhz in 1160f..1200f -> "L5 / E5a"
            freqMhz in 1200f..1260f -> "L2 / G2"
            freqMhz in 1555f..1615f -> "L1 / E1"
            else -> "L1"
        }
    }
}

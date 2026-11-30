package dev.paulinotech.atlas.acquisition.wifi

import androidx.compose.runtime.Immutable

@Immutable
data class WifiRoamEvent(
    val atMillis: Long,
    val summary: String,
    val detail: String
)

@Immutable
data class WifiRoamingSnapshot(
    val currentSsid: String? = null,
    val currentBssid: String? = null,
    val currentBand: String? = null,
    val currentChannel: Int? = null,
    val currentRssiDbm: Int? = null,
    val currentLinkMbps: Int? = null,
    val minRssiDbm: Int? = null,
    val maxRssiDbm: Int? = null,
    val roamCount: Int = 0,
    val stickyClientAlert: String? = null,
    val roamEvents: List<WifiRoamEvent> = emptyList()
)

/**
 * Pure-Kotlin Enterprise Wi-Fi Roaming & Sticky-Client Walk-Test Analyzer.
 * Tracks every BSSID/Band/Channel transition and detects when the client sticks to a weak AP
 * despite a significantly stronger AP on the exact same SSID being visible.
 */
object WifiRoamingTracker {

    fun update(
        previous: WifiRoamingSnapshot,
        connection: WifiConnection?,
        scannedRows: List<WifiObservation>
    ): WifiRoamingSnapshot {
        if (connection == null) return previous
        val bssid = connection.bssid
        val ssid = connection.ssid
        val band = WifiValues.band(connection.frequencyMhz)
        val ch = connection.channel
        val rssi = connection.rssiDbm
        val speed = connection.linkSpeedMbps

        val events = previous.roamEvents.toMutableList()
        var roamCount = previous.roamCount

        if (bssid != null && previous.currentBssid == null) {
            events.add(
                0,
                WifiRoamEvent(
                    atMillis = connection.observedAtMillis,
                    summary = "Connected to ${ssid ?: "Wi-Fi"} ($band Ch ${ch ?: "?"})",
                    detail = "BSSID $bssid · RSSI ${rssi ?: "?"} dBm · Link ${speed ?: "?"} Mbps"
                )
            )
        } else if (bssid != null && previous.currentBssid != null && !bssid.equals(previous.currentBssid, ignoreCase = true)) {
            roamCount++
            events.add(
                0,
                WifiRoamEvent(
                    atMillis = connection.observedAtMillis,
                    summary = "AP Roam #$roamCount: ${previous.currentBand ?: "?"} Ch ${previous.currentChannel ?: "?"} → $band Ch ${ch ?: "?"}",
                    detail = "${previous.currentBssid.takeLast(8)} → ${bssid.takeLast(8)} · RSSI ${rssi ?: "?"} dBm · ${speed ?: "?"} Mbps"
                )
            )
        } else if (ch != null && previous.currentChannel != null && ch != previous.currentChannel) {
            events.add(
                0,
                WifiRoamEvent(
                    atMillis = connection.observedAtMillis,
                    summary = "Band / Channel Shift: ${previous.currentBand} Ch ${previous.currentChannel} → $band Ch $ch",
                    detail = "BSSID ${bssid ?: "—"} · RSSI ${rssi ?: "?"} dBm · ${speed ?: "?"} Mbps"
                )
            )
        }

        // Sticky-client check: connected RSSI <= -72 dBm while another AP on same SSID is >= 15 dB stronger!
        val stickyAlert = if (!ssid.isNullOrBlank() && bssid != null && rssi != null && rssi <= -72) {
            val better = scannedRows
                .filter { it.ssid == ssid && it.bssid != null && !it.bssid.equals(bssid, ignoreCase = true) && it.rssiDbm != null }
                .maxByOrNull { it.rssiDbm ?: Int.MIN_VALUE }
            if (better != null && (better.rssiDbm!! - rssi) >= 15) {
                "STICKY CLIENT: Holding ${bssid.takeLast(8)} at $rssi dBm while ${better.bssid?.takeLast(8)} (${WifiValues.band(better.frequencyMhz)} Ch ${better.channel ?: "?"}) on \"$ssid\" is ${better.rssiDbm} dBm (+${better.rssiDbm - rssi} dB stronger)!"
            } else null
        } else null

        val minRssi = listOfNotNull(previous.minRssiDbm, rssi).minOrNull()
        val maxRssi = listOfNotNull(previous.maxRssiDbm, rssi).maxOrNull()

        return WifiRoamingSnapshot(
            currentSsid = ssid,
            currentBssid = bssid,
            currentBand = band,
            currentChannel = ch,
            currentRssiDbm = rssi,
            currentLinkMbps = speed,
            minRssiDbm = minRssi,
            maxRssiDbm = maxRssi,
            roamCount = roamCount,
            stickyClientAlert = stickyAlert,
            roamEvents = events.take(40)
        )
    }
}

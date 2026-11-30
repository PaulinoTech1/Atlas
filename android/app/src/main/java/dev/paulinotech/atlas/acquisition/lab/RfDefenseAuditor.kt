package dev.paulinotech.atlas.acquisition.lab

import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation
import java.util.Locale

@Immutable
data class WifiDefenseReport(
    val totalAps: Int = 0,
    val wpa3Count: Int = 0,
    val wpa2Count: Int = 0,
    val legacyWeakCount: Int = 0,
    val openCount: Int = 0,
    val hiddenCount: Int = 0,
    val findings: List<AuditFinding> = emptyList()
)

@Immutable
data class BleTrackerCandidate(
    val label: String,
    val address: String,
    val rssiDbm: Int?,
    val seenCount: Long,
    val macType: String,
    val reason: String
)

@Immutable
data class BleDefenseReport(
    val totalDevices: Int = 0,
    val randomizedMacCount: Int = 0,
    val publicStaticMacCount: Int = 0,
    val trackerCandidates: List<BleTrackerCandidate> = emptyList(),
    val findings: List<AuditFinding> = emptyList()
)

/**
 * 100% Passive RF Defensive Security Auditor for already-scanned Wi-Fi & BLE telemetry.
 * Zero transmission, zero deauth, zero packet injection — pure Blue-Team situational awareness.
 */
object RfDefenseAuditor {

    private enum class SecTier { OPEN, WEAK_LEGACY, WPA2, WPA3 }

    private fun classifyWifiSecurity(capabilities: String?): SecTier {
        val c = capabilities.orEmpty().uppercase(Locale.US)
        return when {
            c.contains("SAE") || c.contains("WPA3") || c.contains("OWE") -> SecTier.WPA3
            c.contains("WEP") || (c.contains("TKIP") && !c.contains("CCMP")) || (c.contains("WPA-") && !c.contains("WPA2") && !c.contains("RSN")) -> SecTier.WEAK_LEGACY
            c.contains("WPA2") || c.contains("RSN") || c.contains("PSK") || c.contains("EAP") -> SecTier.WPA2
            else -> SecTier.OPEN
        }
    }

    fun auditWifi(rows: List<WifiObservation>): WifiDefenseReport {
        if (rows.isEmpty()) return WifiDefenseReport()
        var wpa3 = 0
        var wpa2 = 0
        var weak = 0
        var open = 0
        var hidden = 0

        val openSsids = mutableListOf<String>()
        val weakSsids = mutableListOf<String>()

        rows.forEach { row ->
            if (row.ssid.isNullOrBlank()) hidden++
            when (classifyWifiSecurity(row.capabilities)) {
                SecTier.WPA3 -> wpa3++
                SecTier.WPA2 -> wpa2++
                SecTier.WEAK_LEGACY -> {
                    weak++
                    weakSsids += (row.ssid ?: row.bssid ?: "Hidden")
                }
                SecTier.OPEN -> {
                    open++
                    openSsids += (row.ssid ?: row.bssid ?: "Hidden")
                }
            }
        }

        val findings = mutableListOf<AuditFinding>()

        // Evil-Twin / Security Downgrade Clone heuristic: same non-blank SSID broadcast with BOTH Open and Encrypted (WPA2/WPA3)!
        val bySsid = rows.filter { !it.ssid.isNullOrBlank() }.groupBy { it.ssid!! }
        bySsid.forEach { (ssid, aps) ->
            val tiers = aps.map { classifyWifiSecurity(it.capabilities) }.toSet()
            if (SecTier.OPEN in tiers && (SecTier.WPA2 in tiers || SecTier.WPA3 in tiers)) {
                findings += AuditFinding(
                    AuditSeverity.WARNING,
                    "Evil-Twin / Security Mismatch on \"$ssid\"",
                    "SSID \"$ssid\" is broadcast simultaneously as OPEN (unencrypted) and WPA2/WPA3 across ${aps.size} BSSID(s). Classic rogue-AP/captive-portal pattern — verify before connecting."
                )
            }
            val ouis = aps.mapNotNull { it.bssid?.uppercase(Locale.US)?.take(8) }.toSet()
            if (ouis.size >= 3 && aps.size <= 6) {
                findings += AuditFinding(
                    AuditSeverity.NOTICE,
                    "Multi-Vendor BSSID Spread on \"$ssid\" (${ouis.size} OUIs)",
                    "SSID \"$ssid\" appears across ${ouis.size} distinct hardware OUI prefixes (${ouis.take(3).joinToString(", ")}). Common in mesh/multi-vendor deployments, or indicates an unauthorized repeater."
                )
            }
        }

        if (weak > 0) {
            findings += AuditFinding(
                AuditSeverity.WARNING,
                "Legacy WEP / WPA1-TKIP AP(s) Nearby ($weak)",
                "Deprecated encryption detected on: ${weakSsids.distinct().take(4).joinToString(", ")}. Upgrade routers to WPA2-AES / WPA3-SAE."
            )
        }
        if (open > 0) {
            findings += AuditFinding(
                AuditSeverity.NOTICE,
                "Open / Unencrypted Network(s) ($open)",
                "Unencrypted SSIDs: ${openSsids.distinct().take(4).joinToString(", ")}. Traffic over open Wi-Fi without OWE/VPN can be passively observed."
            )
        }
        if (findings.isEmpty()) {
            findings += AuditFinding(
                AuditSeverity.PASS,
                "Clean Passive Wi-Fi Posture",
                "All ${rows.size} observed AP(s) use WPA2/WPA3 ($wpa3 WPA3 · $wpa2 WPA2) with no open-clone security mismatches."
            )
        }

        return WifiDefenseReport(
            totalAps = rows.size,
            wpa3Count = wpa3,
            wpa2Count = wpa2,
            legacyWeakCount = weak,
            openCount = open,
            hiddenCount = hidden,
            findings = findings
        )
    }

    /** Checks IEEE 802 locally-administered bit (bit 1 of first octet): 1 = randomized/private MAC, 0 = public static factory MAC. */
    fun isRandomizedMac(address: String): Boolean {
        val firstHex = address.trim().substringBefore(':').take(2)
        val b = firstHex.toIntOrNull(16) ?: return false
        return (b and 0x02) != 0
    }

    fun auditBle(devices: List<BleDeviceHistory>): BleDefenseReport {
        if (devices.isEmpty()) return BleDefenseReport()
        var randomized = 0
        var publicStatic = 0
        val trackers = mutableListOf<BleTrackerCandidate>()

        devices.forEach { d ->
            val isRand = isRandomizedMac(d.latest.address)
            if (isRand) randomized++ else publicStatic++
            val macLabel = if (isRand) "Randomized / Private MAC" else "Public Static MAC"
            val adv = d.latest.advertisement
            val uuids = adv.serviceUuids.map { it.uppercase(Locale.US) }
            val mfg = adv.manufacturerData

            val appleFindMy = mfg.any { it.companyId == 0x004C && (it.payloadHex.startsWith("12", true) || it.payloadHex.startsWith("0719", true)) } ||
                uuids.any { it.contains("FD44") }
            val tile = uuids.any { it.contains("FEED") || it.contains("FEEC") }
            val smartTag = uuids.any { it.contains("FD5A") || it.contains("FD59") }
            val googleFind = uuids.any { it.contains("FEAA") || it.contains("FEF3") || it.contains("FE2C") }
            val chipolo = uuids.any { it.contains("FE33") || it.contains("FE65") }

            val trackerLabel = when {
                appleFindMy -> "Apple FindMy / AirTag Beacon"
                tile -> "Tile Tracker Beacon"
                smartTag -> "Samsung SmartTag Beacon"
                chipolo -> "Chipolo / Pebblebee Tracker"
                googleFind -> "Google Find Hub / Fast Pair Beacon"
                else -> null
            }

            if (trackerLabel != null) {
                trackers += BleTrackerCandidate(
                    label = trackerLabel,
                    address = d.latest.address,
                    rssiDbm = d.latest.rssiDbm,
                    seenCount = d.receivedCount,
                    macType = macLabel,
                    reason = "Standard tracker advertisement signature observed ${d.receivedCount}x"
                )
            } else if (!isRand && d.receivedCount >= 5 && (d.latest.rssiDbm ?: -120) >= -72) {
                trackers += BleTrackerCandidate(
                    label = adv.name ?: "Persistent Public-MAC Peripheral",
                    address = d.latest.address,
                    rssiDbm = d.latest.rssiDbm,
                    seenCount = d.receivedCount,
                    macType = macLabel,
                    reason = "Non-rotating public MAC transmitting nearby (${d.latest.rssiDbm} dBm · ${d.receivedCount}x)"
                )
            }
        }

        val findings = mutableListOf<AuditFinding>()
        val knownTrackers = trackers.filter { !it.reason.startsWith("Non-rotating") }
        if (knownTrackers.isNotEmpty()) {
            findings += AuditFinding(
                AuditSeverity.NOTICE,
                "${knownTrackers.size} Location Tracker Signature(s) Nearby",
                knownTrackers.take(4).joinToString(" · ") { "${it.label} (${it.rssiDbm ?: "?"} dBm)" } +
                    ". Use Atlas's 3D Orientation Scanner if an unfamiliar tracker appears to follow you."
            )
        }
        val staticRatio = if (devices.isNotEmpty()) (publicStatic * 100) / devices.size else 0
        if (publicStatic > 0) {
            findings += AuditFinding(
                AuditSeverity.NOTICE,
                "$publicStatic/${devices.size} Device(s) Broadcasting Public Static MACs ($staticRatio%)",
                "Non-rotating factory MAC addresses can be passively tracked across locations; modern phones rotate private MACs."
            )
        }
        if (findings.isEmpty()) {
            findings += AuditFinding(
                AuditSeverity.PASS,
                "Clean BLE Privacy Baseline",
                "All ${devices.size} nearby BLE transmitter(s) use randomized private MACs with no recognized tracker beacons."
            )
        }

        return BleDefenseReport(
            totalDevices = devices.size,
            randomizedMacCount = randomized,
            publicStaticMacCount = publicStatic,
            trackerCandidates = trackers.sortedByDescending { it.rssiDbm ?: Int.MIN_VALUE }.take(12),
            findings = findings
        )
    }
}

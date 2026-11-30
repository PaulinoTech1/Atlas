package dev.paulinotech.atlas.acquisition.wifi

/**
 * Offline Wi-Fi MAC OUI vendor lookup (plus locally-administered / randomized MAC detection)
 * and 2.4 GHz / 5 GHz channel congestion advisor.
 */
object WifiProAnalyzer {
    data class ChannelRecommendation(
        val band: String,
        val recommendedChannel: Int,
        val score: Int,
        val crowdingNote: String
    )

    private val OUI_VENDORS = mapOf(
        "00:03:93" to "Apple", "28:CF:E9" to "Apple", "3C:06:30" to "Apple", "A4:83:E7" to "Apple", "F0:18:98" to "Apple",
        "00:1A:11" to "Google", "3C:5A:B4" to "Google Nest", "54:60:09" to "Google", "F4:F5:D8" to "Google Nest", "D4:F5:47" to "Google",
        "18:E8:29" to "Ubiquiti", "24:5A:4C" to "Ubiquiti", "44:D9:E7" to "Ubiquiti", "68:D7:9A" to "Ubiquiti", "74:83:C2" to "Ubiquiti", "80:2A:A8" to "Ubiquiti", "B4:FB:E4" to "Ubiquiti", "DC:9F:DB" to "Ubiquiti", "E0:63:DA" to "Ubiquiti", "F0:9F:C2" to "Ubiquiti",
        "00:1B:D5" to "Cisco", "00:26:0B" to "Cisco", "34:6F:90" to "Cisco", "58:AC:78" to "Cisco", "A4:6C:2A" to "Cisco", "F4:CF:E2" to "Cisco",
        "00:0B:86" to "Aruba / HPE", "20:4C:03" to "Aruba / HPE", "6C:F3:7F" to "Aruba / HPE", "94:B4:0F" to "Aruba / HPE", "AC:A3:1E" to "Aruba / HPE",
        "00:14:6C" to "Netgear", "20:E5:2A" to "Netgear", "28:C6:8E" to "Netgear", "A0:40:A0" to "Netgear", "C0:3F:0E" to "Netgear", "E0:46:9A" to "Netgear",
        "14:CC:20" to "TP-Link", "50:C7:BF" to "TP-Link", "60:32:B1" to "TP-Link", "70:4F:57" to "TP-Link", "98:DA:C4" to "TP-Link", "B0:BE:76" to "TP-Link", "C0:25:E9" to "TP-Link", "E8:DE:27" to "TP-Link",
        "04:92:26" to "ASUS", "1C:87:2C" to "ASUS", "2C:FD:A1" to "ASUS", "38:D5:47" to "ASUS", "50:46:5D" to "ASUS", "AC:9E:17" to "ASUS",
        "00:24:D7" to "Intel", "3C:A9:F4" to "Intel", "68:05:CA" to "Intel", "A4:C4:94" to "Intel",
        "24:0A:C4" to "Espressif (ESP32)", "30:AE:A4" to "Espressif (ESP32)", "7C:9E:BD" to "Espressif (ESP32)", "A4:CF:12" to "Espressif (ESP32)", "CC:50:E3" to "Espressif (ESP32)", "EC:62:60" to "Espressif (ESP32)",
        "B8:27:EB" to "Raspberry Pi", "DC:A6:32" to "Raspberry Pi", "E4:5F:01" to "Raspberry Pi", "28:CD:C1" to "Raspberry Pi",
        "00:0E:58" to "Sonos", "34:7E:5C" to "Sonos", "5C:AA:FD" to "Sonos", "78:28:CA" to "Sonos", "B8:E9:37" to "Sonos",
        "68:9A:87" to "Amazon / Eero", "74:C2:46" to "Amazon / Eero", "A0:02:DC" to "Amazon / Eero", "F0:27:2D" to "Amazon / Eero",
        "00:1E:7D" to "Samsung", "34:23:BA" to "Samsung", "88:32:9B" to "Samsung", "CC:07:AB" to "Samsung",
        "C0:56:27" to "Linksys / Belkin", "E8:9F:80" to "Linksys / Belkin", "00:18:F8" to "Linksys",
        "00:1F:C6" to "ASUSTeK", "00:22:6B" to "Cisco-Linksys", "48:F8:B3" to "Linksys",
        "00:24:A5" to "Buffalo", "00:1D:7E" to "Cisco-Linksys", "74:DA:38" to "Edimax",
        "40:B0:76" to "ASUSTeK", "0C:80:63" to "TP-Link", "D8:0D:17" to "TP-Link",
        "44:07:0B" to "Google", "30:FD:38" to "Google", "58:CB:52" to "Google"
    )

    fun vendorOf(bssid: String?): String? {
        if (bssid.isNullOrBlank()) return null
        val norm = bssid.trim().uppercase()
        val parts = norm.split(":")
        if (parts.size < 3) return null
        val prefix = "${parts[0]}:${parts[1]}:${parts[2]}"
        OUI_VENDORS[prefix]?.let { return it }
        val firstOctet = parts[0].toIntOrNull(16) ?: return null
        // Bit 1 (0x02) of the first MAC octet marks a Locally Administered / Randomized MAC (mesh / virtual BSSID / private Wi-Fi)
        return if ((firstOctet and 0x02) != 0) "Locally administered / Virtual BSSID" else null
    }

    /** Recommend cleanest non-overlapping channels on 2.4 GHz (1, 6, 11) and 5 GHz (36..165). */
    fun recommendChannels(rows: List<WifiObservation>): List<ChannelRecommendation> {
        if (rows.isEmpty()) return emptyList()
        val out = mutableListOf<ChannelRecommendation>()

        val rows24 = rows.filter { WifiValues.band(it.frequencyMhz) == "2.4 GHz" && it.channel != null }
        if (rows24.isNotEmpty()) {
            val candidates24 = listOf(1, 6, 11)
            var bestCh = 1
            var bestCost = Int.MAX_VALUE
            for (ch in candidates24) {
                var cost = 0
                for (ap in rows24) {
                    val dist = kotlin.math.abs((ap.channel ?: ch) - ch)
                    val weight = ((ap.rssiDbm ?: -85) + 100).coerceIn(5, 65)
                    if (dist == 0) cost += weight * 3
                    else if (dist <= 3) cost += weight * (4 - dist)
                }
                if (cost < bestCost) { bestCost = cost; bestCh = ch }
            }
            val onBest = rows24.count { it.channel == bestCh }
            val score = (100 - (bestCost / 6)).coerceIn(5, 100)
            out += ChannelRecommendation("2.4 GHz", bestCh, score, "$onBest co-channel APs out of ${rows24.size} observed")
        }

        val rows5 = rows.filter { WifiValues.band(it.frequencyMhz) == "5 GHz" && it.channel != null }
        if (rows5.isNotEmpty()) {
            val candidates5 = listOf(36, 40, 44, 48, 149, 153, 157, 161, 165)
            var bestCh = 36
            var bestCost = Int.MAX_VALUE
            for (ch in candidates5) {
                var cost = 0
                for (ap in rows5) {
                    val dist = kotlin.math.abs((ap.channel ?: ch) - ch)
                    val weight = ((ap.rssiDbm ?: -85) + 100).coerceIn(5, 65)
                    if (dist == 0) cost += weight * 3
                    else if (dist <= 4) cost += weight
                }
                if (cost < bestCost) { bestCost = cost; bestCh = ch }
            }
            val onBest = rows5.count { it.channel == bestCh }
            val score = (100 - (bestCost / 5)).coerceIn(10, 100)
            out += ChannelRecommendation("5 GHz", bestCh, score, "$onBest co-channel APs out of ${rows5.size} observed")
        }
        return out
    }
}

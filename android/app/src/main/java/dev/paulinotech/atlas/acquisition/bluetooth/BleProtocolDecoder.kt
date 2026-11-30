package dev.paulinotech.atlas.acquisition.bluetooth

/**
 * Human-readable Bluetooth LE protocol, SIG Company ID, Service UUID, beacon, and environment flood decoder.
 * Advertised fields are self-reported and spoofable; all labels are diagnostic hints, never cryptographic identity.
 */
object BleProtocolDecoder {
    data class DecodedAd(
        val vendorName: String?,
        val summary: String,
        val tags: List<String>,
        val details: List<String>
    )

    data class EnvironmentStats(
        val uniqueAddresses: Int,
        val packetsPerSecond: Float,
        val unnamedRatio: Float,
        val dominantCompanyName: String?,
        val dominantCompanyRatio: Float,
        val burstWarning: Boolean
    )

    private val COMPANY_IDS = mapOf(
        0x0006 to "Microsoft",
        0x004C to "Apple",
        0x0059 to "Nordic Semiconductor",
        0x0075 to "Samsung",
        0x0087 to "Garmin",
        0x009E to "Bose",
        0x00E0 to "Google",
        0x0105 to "Ubiquiti",
        0x012D to "Sony",
        0x0157 to "Huami / Zepp",
        0x0171 to "Amazon",
        0x01AB to "Meta",
        0x02E5 to "Espressif (ESP32)",
        0x038F to "Xiaomi",
        0x0499 to "Ruuvi",
        0x067C to "Tile",
        0x0822 to "Shenzhen Goodix",
        0x000D to "Texas Instruments",
        0x000A to "Qualcomm",
        0x0030 to "STMicroelectronics"
    )

    private val SIG_UUID16 = mapOf(
        "00001800" to "Generic Access",
        "00001801" to "Generic Attribute",
        "0000180a" to "Device Information",
        "0000180d" to "Heart Rate",
        "0000180f" to "Battery Service",
        "00001812" to "HID (Keyboard / Mouse)",
        "0000181a" to "Environmental Sensing",
        "0000181c" to "User Data",
        "00001826" to "Fitness Machine",
        "0000fe2c" to "Google Fast Pair",
        "0000fe9f" to "Google Nearby",
        "0000feaa" to "Eddystone Beacon",
        "0000feed" to "Tile Tracker",
        "0000fd5a" to "Samsung SmartTag",
        "0000fd6f" to "Exposure Notification",
        "0000fd96" to "Meta / Ray-Ban",
        "0000fcf1" to "Google Pixel / Wear",
        "0000fe07" to "Sonos",
        "0000fe0f" to "Philips Hue",
        "0000fe8f" to "Philips / Signify",
        "0000fe59" to "Nordic DFU"
    )

    private val GATT_CHAR16 = mapOf(
        "00002a00" to "Device Name",
        "00002a01" to "Appearance",
        "00002a19" to "Battery Level",
        "00002a24" to "Model Number",
        "00002a25" to "Serial Number",
        "00002a26" to "Firmware Revision",
        "00002a27" to "Hardware Revision",
        "00002a29" to "Manufacturer Name",
        "00002a37" to "Heart Rate Measurement",
        "00002a6e" to "Temperature",
        "00002a6f" to "Humidity"
    )

    fun companyName(companyId: Int): String? = COMPANY_IDS[companyId]

    fun uuidLabel(uuid: String): String {
        val lower = uuid.lowercase()
        if (lower == FlipperSignature.SERIAL_SERVICE) return "Flipper Zero BLE Serial"
        if (lower.endsWith("-0000-1000-8000-00805f9b34fb") && lower.length >= 8) {
            val prefix = lower.substring(0, 8)
            SIG_UUID16[prefix]?.let { return "$it (0x${prefix.substring(4).uppercase()})" }
            GATT_CHAR16[prefix]?.let { return "$it (0x${prefix.substring(4).uppercase()})" }
        }
        return uuid
    }

    fun decode(obs: BleObservation): DecodedAd {
        val ad = obs.advertisement
        val tags = linkedSetOf<String>()
        val details = mutableListOf<String>()
        var vendor: String? = null

        for (mfg in ad.manufacturerData) {
            val name = COMPANY_IDS[mfg.companyId]
            if (vendor == null && name != null) vendor = name
            val bytes = hexToBytes(mfg.payloadHex)
            when (mfg.companyId) {
                0x004C -> decodeApple(bytes, tags, details)
                0x0006 -> decodeMicrosoft(bytes, tags, details)
                0x0075 -> { tags += "Samsung"; details += "Samsung Mfg (${bytes.size}B)" }
                0x02E5 -> { tags += "Espressif DevBoard"; details += "ESP32 manufacturer frame" }
                0x0059 -> { tags += "Nordic DevBoard"; details += "Nordic Semiconductor frame" }
                0x067C -> { tags += "Tile Tracker"; details += "Tile BLE beacon" }
                0x00E0 -> { tags += "Google"; details += "Google Mfg (${bytes.size}B)" }
                0x012D, 0x009E -> { tags += "Audio"; details += "${name ?: "Audio"} peripheral" }
                0x0087, 0x0157 -> { tags += "Wearable"; details += "${name ?: "Wearable"} fitness device" }
                else -> if (name != null) tags += name
            }
        }

        for (uuid in ad.serviceUuids) {
            val lower = uuid.lowercase()
            when {
                lower == FlipperSignature.SERIAL_SERVICE -> {
                    tags += "Flipper Zero"
                    details += "Flipper firmware serial UUID"
                }
                lower.startsWith("0000fe2c") -> { tags += "Google Fast Pair"; details += "Fast Pair service (0xFE2C)" }
                lower.startsWith("0000feaa") -> { tags += "Eddystone Beacon"; details += "Eddystone beacon (0xFEAA)" }
                lower.startsWith("0000feed") -> { tags += "Tile Tracker"; details += "Tile tracker service (0xFEED)" }
                lower.startsWith("0000fd5a") -> { tags += "Samsung SmartTag"; details += "SmartTag service (0xFD5A)" }
                lower.startsWith("0000fe59") -> { tags += "Nordic DevBoard"; details += "Nordic OTA DFU (0xFE59)" }
                lower.startsWith("0000180d") -> { tags += "Wearable"; details += "Heart Rate service (0x180D)" }
                lower.startsWith("00001812") -> { tags += "HID Peripheral"; details += "BLE HID service (0x1812)" }
                lower.startsWith("0000181a") -> { tags += "Sensor"; details += "Environmental Sensing (0x181A)" }
                lower.startsWith("0000fe0f") || lower.startsWith("0000fe8f") -> { tags += "Smart Home"; details += "Smart lighting service" }
            }
        }

        val adName = ad.name.orEmpty()
        if (adName.contains("flipper", true)) tags += "Flipper Zero"
        if (adName.contains("esp32", true) || adName.contains("arduino", true) || adName.contains("nordic", true)) tags += "Espressif DevBoard"
        if (adName.contains("airpods", true) || adName.contains("buds", true) || adName.contains("bose", true) || adName.contains("sony", true) || adName.contains("headphone", true)) tags += "Audio"
        if (adName.contains("watch", true) || adName.contains("band", true) || adName.contains("garmin", true) || adName.contains("fitbit", true)) tags += "Wearable"

        val summary = when {
            tags.isNotEmpty() -> tags.take(3).joinToString(" · ")
            vendor != null -> vendor
            else -> "Unclassified BLE advertiser"
        }
        return DecodedAd(vendor, summary, tags.toList(), details)
    }

    private fun decodeApple(bytes: ByteArray, tags: MutableSet<String>, details: MutableList<String>) {
        tags += "Apple"
        if (bytes.size < 2) return
        val subtype = bytes[0].toInt() and 0xFF
        val subLen = bytes[1].toInt() and 0xFF
        when (subtype) {
            0x02 -> if (subLen == 0x15 && bytes.size >= 23) {
                tags += "iBeacon"
                val major = ((bytes[18].toInt() and 0xFF) shl 8) or (bytes[19].toInt() and 0xFF)
                val minor = ((bytes[20].toInt() and 0xFF) shl 8) or (bytes[21].toInt() and 0xFF)
                val tx = bytes[22].toInt()
                details += "iBeacon major=$major minor=$minor tx=${tx}dBm"
            }
            0x05 -> { tags += "Apple Continuity"; details += "Apple AirDrop" }
            0x06 -> { tags += "Smart Home"; details += "Apple HomeKit" }
            0x07 -> { tags += "AirPods / Audio"; tags += "Apple Continuity"; details += "Apple Proximity Pairing (AirPods / Beats)" }
            0x09 -> { tags += "Apple Continuity"; details += "Apple AirPlay Target" }
            0x0C -> { tags += "Apple Continuity"; details += "Apple Handoff" }
            0x0F -> { tags += "Apple Continuity"; details += "Apple Nearby Action" }
            0x10 -> { tags += "Apple Continuity"; details += "Apple Nearby Info" }
            0x12 -> {
                tags += "Apple FindMy / AirTag"
                val status = if (bytes.size >= 3) bytes[2].toInt() and 0xFF else 0
                details += "Apple FindMy / Offline Finding (status 0x${status.toString(16).padStart(2, '0').uppercase()})"
            }
            else -> details += "Apple Continuity type 0x${subtype.toString(16).padStart(2, '0').uppercase()}"
        }
    }

    private fun decodeMicrosoft(bytes: ByteArray, tags: MutableSet<String>, details: MutableList<String>) {
        tags += "Microsoft"
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) == 0x03) {
            tags += "Swift Pair"
            details += "Microsoft Swift Pair beacon"
        } else {
            details += "Microsoft CDP / BLE frame (${bytes.size}B)"
        }
    }

    fun assessEnvironment(history: List<BleObservation>): EnvironmentStats {
        if (history.isEmpty()) return EnvironmentStats(0, 0f, 0f, null, 0f, false)
        val recent = history.take(200)
        val newest = recent.maxOf { it.observedAtMillis }
        val oldest = recent.minOf { it.observedAtMillis }
        val spanSec = ((newest - oldest).coerceAtLeast(1000L)) / 1000f
        val pps = recent.size / spanSec
        val uniqueAddrs = recent.map { it.address }.distinct().size
        val unnamedRatio = recent.count { it.advertisement.name.isNullOrBlank() } / recent.size.toFloat()
        val companyCounts = recent.flatMap { it.advertisement.manufacturerData }.groupingBy { it.companyId }.eachCount()
        val topCompany = companyCounts.maxByOrNull { it.value }
        val domRatio = if (topCompany != null) (topCompany.value / recent.size.toFloat()).coerceIn(0f, 1f) else 0f
        val domName = topCompany?.let { COMPANY_IDS[it.key] ?: "0x${it.key.toString(16).padStart(4, '0').uppercase()}" }
        // High packet rate + many unnamed rotating addresses indicates possible BLE flood / spam activity
        val burstWarning = pps >= 25f && uniqueAddrs >= 18 && unnamedRatio >= 0.70f
        return EnvironmentStats(uniqueAddrs, pps, unnamedRatio, domName, domRatio, burstWarning)
    }

    private fun hexToBytes(hex: String): ByteArray {
        if (hex.length < 2) return ByteArray(0)
        val len = hex.length / 2
        return ByteArray(len) { i ->
            val hi = hex[i * 2].digitToIntOrNull(16) ?: 0
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: 0
            ((hi shl 4) or lo).toByte()
        }
    }
}

package dev.paulinotech.atlas.acquisition.bluetooth

/**
 * Pure-Kotlin Bluetooth SIG GATT Service / Characteristic Directory & Live Payload Decoder.
 * Decodes standard BLE profiles (Battery, Heart Rate, Environmental Sensing, Device Info, Nordic UART NUS)
 * plus smart UTF-8 / integer fallback previews alongside raw hex.
 */
object GattProfileDecoder {
    private val KNOWN_SERVICES = mapOf(
        "1800" to "Generic Access (GAP)",
        "1801" to "Generic Attribute (GATT)",
        "1802" to "Immediate Alert",
        "1803" to "Link Loss",
        "1804" to "Tx Power",
        "1805" to "Current Time",
        "180A" to "Device Information",
        "180D" to "Heart Rate",
        "180F" to "Battery Service",
        "1810" to "Blood Pressure",
        "1812" to "Human Interface Device (HID)",
        "1816" to "Cycling Speed & Cadence",
        "181A" to "Environmental Sensing",
        "181C" to "User Data",
        "1826" to "Fitness Machine",
        "FE9F" to "Google Fast Pair",
        "FE2C" to "Google Fast Pair",
        "FD6F" to "Exposure Notification",
        "FEE7" to "Tencent / WeChat",
        "FE95" to "Xiaomi Mi",
        "FD5A" to "Samsung SmartTag"
    )

    private val KNOWN_CHARS = mapOf(
        "2A00" to "Device Name",
        "2A01" to "Appearance",
        "2A04" to "Peripheral Preferred Conn Params",
        "2A05" to "Service Changed",
        "2A07" to "Tx Power Level",
        "2A19" to "Battery Level",
        "2A23" to "System ID",
        "2A24" to "Model Number",
        "2A25" to "Serial Number",
        "2A26" to "Firmware Revision",
        "2A27" to "Hardware Revision",
        "2A28" to "Software Revision",
        "2A29" to "Manufacturer Name",
        "2A37" to "Heart Rate Measurement",
        "2A38" to "Body Sensor Location",
        "2A6D" to "Pressure",
        "2A6E" to "Temperature",
        "2A6F" to "Humidity",
        "2A4D" to "HID Report",
        "2A4E" to "HID Protocol Mode"
    )

    private val FULL_UUID_NAMES = mapOf(
        "6e400001-b5a3-f393-e0a9-e50e24dcca9e" to "Nordic UART Service (NUS)",
        "6e400002-b5a3-f393-e0a9-e50e24dcca9e" to "Nordic UART RX (Write)",
        "6e400003-b5a3-f393-e0a9-e50e24dcca9e" to "Nordic UART TX (Notify)",
        "8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000" to "Flipper Zero Serial Service",
        "19ed82ae-ed21-4c9d-4145-228e61fe0000" to "Flipper Zero Serial RX",
        "19ed82ae-ed21-4c9d-4145-228e62fe0000" to "Flipper Zero Serial TX"
    )

    fun short16(uuid: String): String? {
        val low = uuid.lowercase()
        if (low.length == 4) return low.uppercase()
        if (low.startsWith("0000") && low.endsWith("-0000-1000-8000-00805f9b34fb") && low.length == 36) {
            return low.substring(4, 8).uppercase()
        }
        return null
    }

    fun serviceName(uuid: String): String {
        FULL_UUID_NAMES[uuid.lowercase()]?.let { return "$it ($uuid)" }
        val s16 = short16(uuid)
        val known = s16?.let { KNOWN_SERVICES[it] }
        return if (known != null) "$known (0x$s16)" else uuid
    }

    fun characteristicName(uuid: String): String {
        FULL_UUID_NAMES[uuid.lowercase()]?.let { return "$it ($uuid)" }
        val s16 = short16(uuid)
        val known = s16?.let { KNOWN_CHARS[it] }
        return if (known != null) "$known (0x$s16)" else uuid
    }

    fun decodeHexPayload(charUuid: String, hex: String): String {
        val bytes = hexToBytes(hex)
        if (bytes.isEmpty()) return "(empty)"
        val s16 = short16(charUuid)
        return when (s16) {
            "2A19" -> "Battery: ${bytes[0].toInt() and 0xFF}%"
            "2A07" -> "Tx Power: ${bytes[0].toInt()} dBm"
            "2A37" -> {
                val flags = bytes[0].toInt() and 0xFF
                val is16Bit = (flags and 0x01) != 0
                val bpm = if (is16Bit && bytes.size >= 3) {
                    (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
                } else if (bytes.size >= 2) {
                    bytes[1].toInt() and 0xFF
                } else 0
                "Heart Rate: $bpm bpm"
            }
            "2A6E" -> if (bytes.size >= 2) {
                val raw = ((bytes[1].toInt() shl 8) or (bytes[0].toInt() and 0xFF)).toShort().toInt()
                "Temperature: ${"%.2f".format(raw / 100f)} °C"
            } else fallbackDecode(bytes)
            "2A6F" -> if (bytes.size >= 2) {
                val raw = ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[0].toInt() and 0xFF)
                "Humidity: ${"%.2f".format(raw / 100f)}%"
            } else fallbackDecode(bytes)
            "2A6D" -> if (bytes.size >= 4) {
                val raw = ((bytes[3].toLong() and 0xFF) shl 24) or
                    ((bytes[2].toLong() and 0xFF) shl 16) or
                    ((bytes[1].toLong() and 0xFF) shl 8) or
                    (bytes[0].toLong() and 0xFF)
                "Pressure: ${"%.2f".format(raw / 1000.0)} hPa"
            } else fallbackDecode(bytes)
            "2A00", "2A24", "2A25", "2A26", "2A27", "2A28", "2A29" ->
                "UTF-8: \"${bytes.toString(Charsets.UTF_8).replace(Regex("[\\x00-\\x1F]"), "")}\""
            else -> fallbackDecode(bytes)
        }
    }

    private fun fallbackDecode(bytes: ByteArray): String {
        val printable = bytes.count { it in 32..126 || it == 10.toByte() || it == 13.toByte() }
        if (bytes.size >= 2 && printable * 100 / bytes.size >= 80) {
            val txt = bytes.toString(Charsets.UTF_8).replace(Regex("[\\x00-\\x1F]"), " ").trim()
            return "ASCII: \"$txt\""
        }
        return when (bytes.size) {
            1 -> "uint8=${bytes[0].toInt() and 0xFF} / int8=${bytes[0].toInt()}"
            2 -> {
                val le = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
                "uint16 LE=$le (${bytes.size} B)"
            }
            4 -> {
                val le = (bytes[0].toLong() and 0xFF) or ((bytes[1].toLong() and 0xFF) shl 8) or
                    ((bytes[2].toLong() and 0xFF) shl 16) or ((bytes[3].toLong() and 0xFF) shl 24)
                "uint32 LE=$le (4 B)"
            }
            else -> "${bytes.size} bytes binary"
        }
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        if (clean.length < 2) return ByteArray(0)
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}

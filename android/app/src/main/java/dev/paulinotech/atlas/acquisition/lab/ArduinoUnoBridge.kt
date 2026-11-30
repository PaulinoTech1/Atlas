package dev.paulinotech.atlas.acquisition.lab

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

@Immutable
data class ArduinoI2cDevice(val addressHex: String, val knownChip: String)

@Immutable
data class ArduinoLogicCapture(
    val triggered: Boolean = false,
    val dtNs: Long = 1000L,
    val samples: List<Int> = emptyList() // 6-bit bitmask (bit0=D2 .. bit5=D7)
)

@Immutable
data class ArduinoTurboScopeCapture(
    val channel: Int = 0,
    val sampleRateHz: Int = 55_000,
    val vccMv: Int = 5000,
    val samples8Bit: List<Int> = emptyList(),
    val fftSpectrumNorm: List<Float> = emptyList(),
    val dominantHz: Float = 0f,
    val peakToPeakVolts: Float = 0f
)

@Immutable
data class ArduinoCableResult(
    val groundedPins: List<String> = emptyList(),
    val connectedPairs: List<String> = emptyList(),
    val summary: String = ""
)

@Immutable
data class ArduinoBaudResult(
    val pulses: Int = 0,
    val minPulseUs: Long = 0L,
    val estimatedBaud: Long = 0L
)

@Immutable
data class ArduinoSpiIdResult(
    val mfgHex: String = "",
    val typeHex: String = "",
    val capHex: String = "",
    val description: String = ""
)

@Immutable
data class ArduinoUnoUiState(
    val detectedDevices: List<UsbDeviceSummary> = emptyList(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val deviceLabel: String? = null,
    val trustBadge: String = "",
    val firmware: String? = null,
    val vccMv: Int? = null,
    val dieTempC: Float? = null,
    val uptimeMs: Long? = null,
    val adcMillivolts: List<Int> = List(6) { 0 },
    val scopeChannel: Int = 0,
    val scopeDtUs: Int = 112,
    val scopeSamples: List<Int> = emptyList(),
    val turboScope: ArduinoTurboScopeCapture? = null,
    val logicCapture: ArduinoLogicCapture? = null,
    val cableResult: ArduinoCableResult? = null,
    val baudResult: ArduinoBaudResult? = null,
    val spiIdResult: ArduinoSpiIdResult? = null,
    val eepromStatus: String = "Encrypts a secret inside Pixel Titan M2 (AES-256-GCM) and stores ciphertext in the Uno's 1 KB non-volatile EEPROM.",
    val eepromDecryptedText: String? = null,
    val digitalStates: Map<Int, Boolean> = emptyMap(),
    val freqHz: Float? = null,
    val freqHighUs: Long? = null,
    val freqLowUs: Long? = null,
    val freqDutyPct: Float? = null,
    val i2cDevices: List<ArduinoI2cDevice> = emptyList(),
    val i2cScanned: Boolean = false,
    val terminalLines: List<String> = emptyList(),
    val status: String = "Plug your flashed Arduino Uno R3 (v2.0) into Pixel's USB-C port (via OTG) and tap Scan USB-C.",
    val error: String? = null
)

/**
 * Pure-Kotlin parsers, JEDEC SPI Flash decoder, I2C chip recognizer & 256-pt ARMv9 Electrical FFT
 * for Atlas's Arduino Uno R3 v2.0 USB-C OTG protocol (115200 8N1).
 */
object ArduinoUnoProtocol {

    private val KNOWN_I2C_CHIPS = mapOf(
        0x20 to "PCF8574 / MCP23017 I/O Expander",
        0x27 to "PCF8574 I2C LCD Backpack",
        0x38 to "AHT10/AHT20 Temp/Humidity",
        0x3C to "SSD1306 / SH1106 OLED Display",
        0x3D to "SSD1306 OLED Display (Alt)",
        0x40 to "INA219 Current Sensor / PCA9685 PWM / HTU21D",
        0x48 to "ADS1115 16-bit ADC / TMP102 / PCF8591",
        0x50 to "AT24Cxx I2C EEPROM",
        0x53 to "ADXL345 Accelerometer",
        0x57 to "MAX30102 Pulse Oximeter / EEPROM",
        0x5A to "MLX90614 IR Thermometer / MPR121",
        0x68 to "MPU6050 IMU / DS3231 RTC / DS1307",
        0x69 to "MPU6050 IMU (AD0=1) / AMG8833 Thermal",
        0x70 to "TCA9548A I2C Mux / HT16K33 LED",
        0x76 to "BME280 / BMP280 / MS5611 Barometer",
        0x77 to "BME280 / BMP280 / BMP180 Barometer (Alt)"
    )

    private val JEDEC_MFG = mapOf(
        0xEF to "Winbond (W25Qxx)",
        0xC2 to "Macronix (MX25Lxx)",
        0xC8 to "GigaDevice (GD25Qxx)",
        0x20 to "Micron / STMicro (M25P/N25Q)",
        0x9D to "ISSI (IS25LPxx)",
        0xBF to "Microchip / SST (SST25/26)",
        0x01 to "Infineon / Spansion (S25FL)",
        0x1F to "Renesas / Adesto (AT25)"
    )

    fun identifyI2cChip(addrHex: String): String {
        val v = addrHex.removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: return "Unknown I2C Device"
        return KNOWN_I2C_CHIPS[v] ?: "I2C Peripheral ($addrHex)"
    }

    data class InfoParsed(val fw: String, val mcu: String, val vccMv: Int?, val tempC: Float?, val uptimeMs: Long?)

    fun parseInfo(line: String): InfoParsed? {
        if (!line.startsWith("INFO ")) return null
        val kv = parseKv(line.removePrefix("INFO "))
        return InfoParsed(
            fw = kv["fw"] ?: "1.0",
            mcu = kv["mcu"] ?: "ATmega328P",
            vccMv = kv["vcc_mv"]?.toIntOrNull(),
            tempC = kv["temp_c"]?.toFloatOrNull(),
            uptimeMs = kv["uptime_ms"]?.toLongOrNull()
        )
    }

    fun parseAdc(line: String): Pair<Int?, List<Int>>? {
        if (!line.startsWith("ADC ")) return null
        val kv = parseKv(line.removePrefix("ADC "))
        val vcc = kv["vcc_mv"]?.toIntOrNull()
        val vals = (0..5).map { ch -> kv["A$ch"]?.toIntOrNull() ?: 0 }
        return vcc to vals
    }

    data class ScopeParsed(val channel: Int, val dtUs: Int, val vccMv: Int?, val samples: List<Int>)

    fun parseScope(line: String): ScopeParsed? {
        if (!line.startsWith("SCOPE ")) return null
        val kv = parseKv(line.removePrefix("SCOPE "))
        val samples = kv["samples"]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        if (samples.isEmpty()) return null
        return ScopeParsed(
            channel = kv["ch"]?.toIntOrNull() ?: 0,
            dtUs = kv["dt_us"]?.toIntOrNull()?.coerceAtLeast(1) ?: 112,
            vccMv = kv["vcc_mv"]?.toIntOrNull(),
            samples = samples
        )
    }

    /** Decodes TSCOPE 256-sample ~55 kS/s burst and computes Hann-windowed 256-pt Radix-2 FFT on Pixel CPU! */
    fun parseTurboScopeWithFft(line: String): ArduinoTurboScopeCapture? {
        if (!line.startsWith("TSCOPE ")) return null
        val kv = parseKv(line.removePrefix("TSCOPE "))
        val hex = kv["hex"] ?: return null
        val samples = decodeHexBytes(hex)
        if (samples.size < 16) return null
        val srHz = kv["sr_hz"]?.toIntOrNull()?.coerceAtLeast(1000) ?: 55_000
        val vccMv = kv["vcc_mv"]?.toIntOrNull()?.coerceAtLeast(1000) ?: 5000

        val minS = samples.minOrNull() ?: 0
        val maxS = samples.maxOrNull() ?: 0
        val vpp = ((maxS - minS) / 255f) * (vccMv / 1000f)

        // Pad/trim to 256 samples, remove DC offset, apply Hann window, run ARMv9 Radix-2 FFT
        val n = 256
        val mean = samples.average()
        val re = DoubleArray(n) { i ->
            val v = if (i < samples.size) (samples[i] - mean) else 0.0
            val w = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            v * w
        }
        val im = DoubleArray(n)
        HeterogeneousComputeEngine.radix2Fft(re, im)

        val mags = DoubleArray(n / 2) { k -> if (k == 0) 0.0 else hypot(re[k], im[k]) }
        val peakBin = mags.indices.maxByOrNull { mags[it] } ?: 0
        val maxMag = mags[peakBin].coerceAtLeast(1e-6)
        val domHz = if (vpp > 0.03f && peakBin > 0) peakBin * (srHz.toFloat() / n) else 0f

        // Downsample 128 bins -> 64 crisp bars for Canvas display
        val bars = (0 until 64).map { b ->
            val m = maxOf(mags[b * 2], mags[b * 2 + 1])
            (m / maxMag).toFloat().coerceIn(0f, 1f)
        }

        return ArduinoTurboScopeCapture(
            channel = kv["ch"]?.toIntOrNull() ?: 0,
            sampleRateHz = srHz,
            vccMv = vccMv,
            samples8Bit = samples,
            fftSpectrumNorm = bars,
            dominantHz = domHz,
            peakToPeakVolts = vpp
        )
    }

    fun parseLogic(line: String): ArduinoLogicCapture? {
        if (!line.startsWith("LOGIC ")) return null
        val kv = parseKv(line.removePrefix("LOGIC "))
        val hex = kv["hex"] ?: return null
        val samples = decodeHexBytes(hex)
        if (samples.isEmpty()) return null
        return ArduinoLogicCapture(
            triggered = kv["trig"] == "1",
            dtNs = kv["dt_ns"]?.toLongOrNull()?.coerceAtLeast(100L) ?: 2000L,
            samples = samples
        )
    }

    fun parseCable(line: String): ArduinoCableResult? {
        if (!line.startsWith("CABLE ")) return null
        val kv = parseKv(line.removePrefix("CABLE "))
        val gndRaw = kv["gnd"] ?: "NONE"
        val pairsRaw = kv["pairs"] ?: "OPEN"
        val gnd = if (gndRaw.equals("NONE", true)) emptyList() else gndRaw.split(',').filter { it.isNotBlank() }
        val pairs = if (pairsRaw.equals("OPEN", true)) emptyList() else pairsRaw.split(',').filter { it.isNotBlank() }
        val summary = when {
            gnd.isEmpty() && pairs.isEmpty() -> "All D2–D9 conductors OPEN (no shorts or continuity links detected)."
            else -> buildString {
                if (pairs.isNotEmpty()) append("Connected pairs: ${pairs.joinToString(", ")}")
                if (gnd.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("Shorted to GND: ${gnd.joinToString(", ")}")
                }
            }
        }
        return ArduinoCableResult(gnd, pairs, summary)
    }

    fun parseBaud(line: String): ArduinoBaudResult? {
        if (!line.startsWith("BAUD ")) return null
        val kv = parseKv(line.removePrefix("BAUD "))
        return ArduinoBaudResult(
            pulses = kv["pulses"]?.toIntOrNull() ?: 0,
            minPulseUs = kv["min_us"]?.toLongOrNull() ?: 0L,
            estimatedBaud = kv["est"]?.toLongOrNull() ?: 0L
        )
    }

    fun parseEeRead(line: String): String? {
        if (!line.startsWith("EEREAD ")) return null
        val kv = parseKv(line.removePrefix("EEREAD "))
        if (kv["empty"] == "1") return ""
        return kv["hex"]?.takeUnless { it.equals("NONE", true) } ?: ""
    }

    fun parseSpiId(line: String): ArduinoSpiIdResult? {
        if (!line.startsWith("SPIID ")) return null
        val kv = parseKv(line.removePrefix("SPIID "))
        val mfgHex = kv["mfg"] ?: "0x00"
        val typeHex = kv["type"] ?: "0x00"
        val capHex = kv["cap"] ?: "0x00"
        val mfg = mfgHex.removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: 0
        val cap = capHex.removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: 0
        val desc = if ((mfg == 0x00 || mfg == 0xFF) && (cap == 0x00 || cap == 0xFF)) {
            "No SPI Flash detected on D10–D13 (bus idle: $mfgHex $typeHex $capHex)"
        } else {
            val vendor = JEDEC_MFG[mfg] ?: "JEDEC Mfg $mfgHex"
            val density = if (cap in 0x10..0x20) {
                val bytes = 1L shl cap
                if (bytes >= 1024 * 1024) "${bytes / (1024 * 1024)} MB (${(bytes * 8) / (1024 * 1024)} Mbit)"
                else "${bytes / 1024} KB"
            } else "Cap $capHex"
            "$vendor · $density (Type $typeHex)"
        }
        return ArduinoSpiIdResult(mfgHex, typeHex, capHex, desc)
    }

    fun parseDig(line: String): Map<Int, Boolean>? {
        if (!line.startsWith("DIG ")) return null
        val kv = parseKv(line.removePrefix("DIG "))
        val map = linkedMapOf<Int, Boolean>()
        for (p in 2..13) {
            kv["D$p"]?.let { map[p] = (it == "1") }
        }
        return map.takeIf { it.isNotEmpty() }
    }

    data class FreqParsed(val hz: Float, val highUs: Long, val lowUs: Long, val dutyPct: Float)

    fun parseFreq(line: String): FreqParsed? {
        if (!line.startsWith("FREQ ")) return null
        val kv = parseKv(line.removePrefix("FREQ "))
        return FreqParsed(
            hz = kv["hz"]?.toFloatOrNull() ?: 0f,
            highUs = kv["high_us"]?.toLongOrNull() ?: 0L,
            lowUs = kv["low_us"]?.toLongOrNull() ?: 0L,
            dutyPct = kv["duty"]?.toFloatOrNull() ?: 0f
        )
    }

    fun parseI2c(line: String): List<ArduinoI2cDevice>? {
        if (!line.startsWith("I2C ")) return null
        val kv = parseKv(line.removePrefix("I2C "))
        val raw = kv["addrs"] ?: return emptyList()
        if (raw.equals("NONE", ignoreCase = true)) return emptyList()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { hex ->
            ArduinoI2cDevice(hex, identifyI2cChip(hex))
        }
    }

    private fun decodeHexBytes(hex: String): List<Int> {
        val n = hex.length / 2
        val out = ArrayList<Int>(n)
        for (i in 0 until n) {
            val v = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: continue
            out += v
        }
        return out
    }

    private fun parseKv(s: String): Map<String, String> = s.trim().split(Regex("\\s+")).mapNotNull { token ->
        val idx = token.indexOf('=')
        if (idx > 0) token.substring(0, idx) to token.substring(idx + 1) else null
    }.toMap()
}

/**
 * Stock Android USB-C OTG Host CDC-ACM Bridge for Genuine Arduino Uno R3 (VID 2341 / PID 0043).
 */
class ArduinoUnoBridge(context: Context) {
    private val app = context.applicationContext
    private val usbManager = app.getSystemService(UsbManager::class.java)
    private var connection: UsbDeviceConnection? = null
    private var claimedInterfaces = mutableListOf<UsbInterface>()
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private val rxAccumulator = StringBuilder()

    @Volatile
    var lastConnectedTrustBadge: String = ""
        private set

    val isConnected: Boolean get() = connection != null && epIn != null && epOut != null

    private fun isOfficialUnoVidPid(vid: Int, pid: Int): Boolean =
        (vid == 0x2341 || vid == 0x2A03) && (pid == 0x0043 || pid == 0x0001 || pid == 0x0243)

    fun scanDevices(): List<UsbDeviceSummary> {
        val mgr = usbManager ?: return emptyList()
        return mgr.deviceList.values.sortedBy { it.deviceName }.map { dev ->
            val vidHex = dev.vendorId.toString(16).padStart(4, '0').uppercase(Locale.US)
            val pidHex = dev.productId.toString(16).padStart(4, '0').uppercase(Locale.US)
            val isUno = (dev.vendorId == 0x2341 || dev.vendorId == 0x2A03) && (dev.productId == 0x0043 || dev.productId == 0x0001 || dev.productId == 0x0243)
            val label = if (isUno) "Arduino Uno R3 (ATmega16U2 CDC-ACM)" else UsbSerialConsole.recognizeHardware(dev.vendorId, dev.productId)
            UsbDeviceSummary(
                deviceName = dev.deviceName,
                vidPid = "$vidHex:$pidHex",
                productLabel = dev.productName ?: dev.manufacturerName ?: "USB Device $vidHex:$pidHex",
                recognizedAs = label,
                interfaceCount = dev.interfaceCount,
                hasPermission = mgr.hasPermission(dev),
                serialCapable = findBulkEndpoints(dev) != null
            )
        }
    }

    fun requestPermission(deviceName: String): Boolean {
        val mgr = usbManager ?: return false
        val dev = mgr.deviceList[deviceName] ?: return false
        val pi = PendingIntent.getBroadcast(
            app, 42, Intent(ACTION_USB_PERMISSION).setPackage(app.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mgr.requestPermission(dev, pi)
        return true
    }

    @Synchronized
    fun connect(deviceName: String, baudRate: Int = 115200): Result<String> {
        disconnect()
        val mgr = usbManager ?: return Result.failure(IllegalStateException("Android UsbManager unavailable"))
        val dev = mgr.deviceList[deviceName] ?: return Result.failure(IllegalStateException("Arduino disconnected — check USB-C OTG cable"))
        if (!mgr.hasPermission(dev)) return Result.failure(SecurityException("Tap 'Grant USB Permission' first"))
        val triple = findBulkEndpoints(dev) ?: return Result.failure(IllegalStateException("No USB CDC-ACM bulk endpoints found"))
        val conn = mgr.openDevice(dev) ?: return Result.failure(IllegalStateException("Failed to open USB device"))

        val (dataIf, inEp, outEp) = triple
        val claimed = mutableListOf<UsbInterface>()
        for (i in 0 until dev.interfaceCount) {
            val iface = dev.getInterface(i)
            if (iface == dataIf || iface.interfaceClass == UsbConstants.USB_CLASS_COMM) {
                if (conn.claimInterface(iface, true)) claimed += iface
            }
        }
        if (dataIf !in claimed) {
            claimed.forEach { try { conn.releaseInterface(it) } catch (_: Exception) {} }
            conn.close()
            return Result.failure(IllegalStateException("Could not claim CDC-ACM data interface"))
        }

        val lineCoding = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(baudRate).put(0).put(0).put(8).array()
        conn.controlTransfer(0x21, 0x20, 0, 0, lineCoding, lineCoding.size, 500)
        conn.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, 500)

        connection = conn
        claimedInterfaces = claimed
        epIn = inEp
        epOut = outEp
        rxAccumulator.setLength(0)

        try { Thread.sleep(1_750) } catch (_: InterruptedException) { }
        drainRx(120)
        val pong = sendAndReadLine("PING", timeoutMs = 1_500)
            ?: sendAndReadLine("PING", timeoutMs = 1_500)
        val vidHex = dev.vendorId.toString(16).padStart(4, '0').uppercase(Locale.US)
        val pidHex = dev.productId.toString(16).padStart(4, '0').uppercase(Locale.US)
        lastConnectedTrustBadge = if (isOfficialUnoVidPid(dev.vendorId, dev.productId)) {
            "Verified Official Arduino Uno R3 ($vidHex:$pidHex)"
        } else {
            "Unverified Generic USB Serial ($vidHex:$pidHex)"
        }
        val name = dev.productName ?: "Arduino Uno R3"
        return if (pong != null && pong.startsWith("PONG")) {
            Result.success("Connected to $name @ $baudRate baud ($pong)")
        } else {
            Result.success("Connected to $name @ $baudRate baud (awaiting Atlas firmware reply)")
        }
    }

    @Synchronized
    fun sendAndReadLine(command: String, timeoutMs: Int = 2_000): String? {
        val conn = connection ?: return null
        val out = epOut ?: return null
        val inp = epIn ?: return null
        val bytes = (command.trim() + "\n").toByteArray(Charsets.UTF_8)
        if (conn.bulkTransfer(out, bytes, bytes.size, 800) < 0) return null

        val deadline = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(512)
        while (System.currentTimeMillis() < deadline) {
            val existing = popLine()
            if (existing != null) return existing
            val remaining = (deadline - System.currentTimeMillis()).toInt().coerceIn(20, 250)
            val n = conn.bulkTransfer(inp, buf, buf.size, remaining)
            if (n > 0) {
                for (i in 0 until n) {
                    val c = (buf[i].toInt() and 0xFF).toChar()
                    if (c == '\n' || c == '\r' || c in ' '..'~') rxAccumulator.append(c)
                }
            }
        }
        return popLine()
    }

    private fun popLine(): String? {
        val nl = rxAccumulator.indexOf('\n')
        if (nl < 0) return null
        val rawLine = rxAccumulator.substring(0, nl)
        rxAccumulator.delete(0, nl + 1)
        val clean = AtlasSecurityGuards.sanitizeSerialLine(rawLine)
        return clean.takeIf { it.isNotEmpty() } ?: popLine()
    }

    private fun drainRx(windowMs: Long) {
        val conn = connection ?: return
        val inp = epIn ?: return
        val buf = ByteArray(256)
        val end = System.currentTimeMillis() + windowMs
        while (System.currentTimeMillis() < end) {
            val n = conn.bulkTransfer(inp, buf, buf.size, 40)
            if (n <= 0) break
        }
        rxAccumulator.setLength(0)
    }

    @Synchronized
    fun disconnect() {
        val conn = connection
        val out = epOut
        if (conn != null && out != null) {
            // Safe disconnect hygiene: silence any active buzzer/alarm LED before releasing USB bus
            try {
                val safeStop = "ALERT 0\n".toByteArray(Charsets.US_ASCII)
                conn.bulkTransfer(out, safeStop, safeStop.size, 150)
            } catch (_: Exception) {}
        }
        connection = null
        epIn = null
        epOut = null
        lastConnectedTrustBadge = ""
        rxAccumulator.setLength(0)
        if (conn != null) {
            claimedInterfaces.forEach { try { conn.releaseInterface(it) } catch (_: Exception) {} }
            claimedInterfaces.clear()
            try { conn.close() } catch (_: Exception) {}
        }
    }

    private fun findBulkEndpoints(dev: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
        for (i in 0 until dev.interfaceCount) {
            val iface = dev.getInterface(i)
            var inEp: UsbEndpoint? = null
            var outEp: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT) outEp = ep
                }
            }
            if (inEp != null && outEp != null) return Triple(iface, inEp, outEp)
        }
        return null
    }

    companion object {
        const val ACTION_USB_PERMISSION = "dev.paulinotech.atlas.ARDUINO_USB_PERMISSION"
    }
}

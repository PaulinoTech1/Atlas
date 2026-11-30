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
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Immutable
data class UsbDeviceSummary(
    val deviceName: String,
    val vidPid: String,
    val productLabel: String,
    val recognizedAs: String,
    val interfaceCount: Int,
    val hasPermission: Boolean,
    val serialCapable: Boolean
)

@Immutable
data class UsbConsoleState(
    val devices: List<UsbDeviceSummary> = emptyList(),
    val connectedDevice: String? = null,
    val baudRate: Int = 115200,
    val status: String = "No USB-C OTG hardware connected. Plug in a Flipper Zero, ESP32, Arduino, FTDI/CP210x, or RTL-SDR.",
    val rxLines: List<String> = emptyList(),
    val error: String? = null
)

/**
 * Stock Android USB-C OTG Hardware Inspector & CDC-ACM/Bulk UART Serial Console (zero root).
 */
class UsbSerialConsole(context: Context) {
    private val app = context.applicationContext
    private val usbManager = app.getSystemService(UsbManager::class.java)
    private var connection: UsbDeviceConnection? = null
    private var dataInterface: UsbInterface? = null
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null

    fun scanDevices(): List<UsbDeviceSummary> {
        val mgr = usbManager ?: return emptyList()
        return mgr.deviceList.values.sortedBy { it.deviceName }.map { dev ->
            val vidHex = dev.vendorId.toString(16).padStart(4, '0').uppercase()
            val pidHex = dev.productId.toString(16).padStart(4, '0').uppercase()
            val known = recognizeHardware(dev.vendorId, dev.productId)
            val serialCapable = findBulkEndpoints(dev) != null
            UsbDeviceSummary(
                deviceName = dev.deviceName,
                vidPid = "$vidHex:$pidHex",
                productLabel = dev.productName ?: dev.manufacturerName ?: "USB Device $vidHex:$pidHex",
                recognizedAs = known,
                interfaceCount = dev.interfaceCount,
                hasPermission = mgr.hasPermission(dev),
                serialCapable = serialCapable
            )
        }
    }

    fun requestPermission(deviceName: String): Boolean {
        val mgr = usbManager ?: return false
        val dev = mgr.deviceList[deviceName] ?: return false
        val pi = PendingIntent.getBroadcast(
            app, 0, Intent("dev.paulinotech.atlas.USB_PERMISSION").setPackage(app.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mgr.requestPermission(dev, pi)
        return true
    }

    fun connect(deviceName: String, baudRate: Int = 115200): Result<String> {
        disconnect()
        val mgr = usbManager ?: return Result.failure(IllegalStateException("UsbManager unavailable"))
        val dev = mgr.deviceList[deviceName] ?: return Result.failure(IllegalStateException("USB device disconnected"))
        if (!mgr.hasPermission(dev)) return Result.failure(SecurityException("Grant USB host permission first"))
        val triple = findBulkEndpoints(dev) ?: return Result.failure(IllegalStateException("No bulk IN/OUT serial endpoints found"))
        val conn = mgr.openDevice(dev) ?: return Result.failure(IllegalStateException("Failed to open USB device"))
        val (iface, inEp, outEp) = triple
        if (!conn.claimInterface(iface, true)) {
            conn.close()
            return Result.failure(IllegalStateException("Could not claim USB data interface"))
        }
        // Standard CDC-ACM SET_LINE_CODING (115200 8N1) + SET_CONTROL_LINE_STATE (DTR | RTS)
        val lineCoding = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(baudRate).put(0).put(0).put(8).array()
        conn.controlTransfer(0x21, 0x20, 0, 0, lineCoding, lineCoding.size, 500)
        conn.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, 500)

        connection = conn
        dataInterface = iface
        epIn = inEp
        epOut = outEp
        return Result.success("Connected to ${dev.productName ?: dev.deviceName} @ $baudRate baud (8N1)")
    }

    fun writeLine(text: String): Boolean {
        val conn = connection ?: return false
        val out = epOut ?: return false
        val bytes = (text + "\r\n").toByteArray(Charsets.UTF_8)
        return conn.bulkTransfer(out, bytes, bytes.size, 500) >= 0
    }

    fun readChunk(timeoutMs: Int = 150): String? {
        val conn = connection ?: return null
        val inp = epIn ?: return null
        val buf = ByteArray(512)
        val n = conn.bulkTransfer(inp, buf, buf.size, timeoutMs)
        if (n <= 0) return null
        return buf.copyOfRange(0, n).toString(Charsets.UTF_8)
            .filter { it == '\n' || it == '\r' || !it.isISOControl() }
    }

    fun disconnect() {
        val conn = connection
        val iface = dataInterface
        connection = null; dataInterface = null; epIn = null; epOut = null
        if (conn != null) {
            if (iface != null) { try { conn.releaseInterface(iface) } catch (_: Exception) {} }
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
        fun recognizeHardware(vid: Int, pid: Int): String = when {
            vid == 0x0483 && pid == 0x5740 -> "Flipper Zero / STM32 Virtual COM"
            vid == 0x303A -> "Espressif ESP32-S3 / C3 USB Serial"
            vid == 0x0403 -> "FTDI USB-UART Bridge"
            vid == 0x10C4 -> "Silicon Labs CP210x USB-UART"
            vid == 0x1A86 -> "WCH CH340 / CH9102 USB-UART"
            vid == 0x2341 || vid == 0x2A03 -> "Arduino USB Serial"
            vid == 0x0BDA && (pid == 0x2838 || pid == 0x2832) -> "RTL-SDR Sub-GHz Receiver"
            vid == 0x1D50 && pid == 0x6089 -> "Great Scott Gadgets HackRF One"
            vid == 0x1D50 && pid == 0x6018 -> "Black Magic Probe"
            vid == 0x2E8A -> "Raspberry Pi Pico / RP2040"
            else -> "Generic USB OTG Peripheral"
        }
    }
}

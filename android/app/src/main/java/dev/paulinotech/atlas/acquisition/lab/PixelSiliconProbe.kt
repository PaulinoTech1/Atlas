package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Immutable

@Immutable
data class SiliconCapabilityRow(val name: String, val available: Boolean, val detail: String)

@Immutable
data class PixelSiliconReport(
    val deviceTitle: String = "",
    val sensorCount: Int = 0,
    val thermalStatusLabel: String = "Nominal",
    val thermalHeadroom: Float? = null,
    val rows: List<SiliconCapabilityRow> = emptyList()
)

/**
 * Live hardware capability probe surfacing Pixel 10 Pro XL's flagship silicon & radio inventory (zero root).
 */
object PixelSiliconProbe {
    fun inspect(context: Context): PixelSiliconReport {
        val app = context.applicationContext
        val pm = app.packageManager
        val sm = app.getSystemService(SensorManager::class.java)
        val pw = app.getSystemService(PowerManager::class.java)
        val allSensors = sm?.getSensorList(Sensor.TYPE_ALL).orEmpty()

        val thermalStatus = when (pw?.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal (0)"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light (1)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate (2)"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe (3)"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical (4)"
            else -> "Unknown"
        }
        val headroom = try { pw?.getThermalHeadroom(10)?.takeIf { !it.isNaN() } } catch (_: Exception) { null }

        fun feat(f: String) = pm.hasSystemFeature(f)
        val hasRearSpectral = allSensors.any { it.type == PixelOpticalEnvMonitor.TYPE_PIXEL_REAR_LIGHT }
        val hasFir = allSensors.any { it.stringType?.contains("fir_temperature", true) == true }

        val rows = listOf(
            SiliconCapabilityRow("Bluetooth 6.0 Channel Sounding", feat("android.hardware.bluetooth_le.channel_sounding"), "Sub-meter phase-based BLE ranging hardware"),
            SiliconCapabilityRow("Ultra-Wideband (UWB)", feat("android.hardware.uwb"), "Impulse-radio centimeter ranging + AoA"),
            SiliconCapabilityRow("Thread / 802.15.4 Radio", feat("android.hardware.thread_network"), "Low-power Matter / mesh radio silicon"),
            SiliconCapabilityRow("Wi-Fi Aware (NAN) & RTT", feat("android.hardware.wifi.aware") && feat("android.hardware.wifi.rtt"), "Peer-to-peer NAN + 802.11mc FTM ranging"),
            SiliconCapabilityRow("Titan M2 StrongBox & NFC eSE", feat("android.hardware.strongbox_keystore") && feat("android.hardware.nfc.ese"), "Hardware security module + NFC secure element"),
            SiliconCapabilityRow("NFC HCE + HCE-F (FeliCa)", feat("android.hardware.nfc.hce") && feat("android.hardware.nfc.hcef"), "Host Card Emulation ISO-DEP & Type-F"),
            SiliconCapabilityRow("STMicro VD6282 Rear Spectral", hasRearSpectral, "62.5 Hz rear optical / flicker sensor (perm: n/a)"),
            SiliconCapabilityRow("Melexis MLX90632 FIR Thermo", hasFir, "Far-infrared non-contact thermometer hardware (restricted perm)"),
            SiliconCapabilityRow("Android Virtualization (AVF)", feat("android.software.virtualization_framework"), "pKVM hardware-isolated VM hypervisor")
        )
        return PixelSiliconReport(
            deviceTitle = "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            sensorCount = allSensors.size,
            thermalStatusLabel = thermalStatus,
            thermalHeadroom = headroom,
            rows = rows
        )
    }
}

package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.midi.MidiManager
import android.os.Build
import androidx.compose.runtime.Immutable

@Immutable
data class UsbPeripheralInfo(
    val title: String,
    val vidPid: String,
    val className: String,
    val detail: String
)

@Immutable
data class AudioRouteSummary(
    val name: String,
    val direction: String,
    val typeLabel: String,
    val ratesSummary: String
)

@Immutable
data class UsbAudioUiState(
    val usbDevices: List<UsbPeripheralInfo> = emptyList(),
    val audioRoutes: List<AudioRouteSummary> = emptyList(),
    val midiCount: Int = 0,
    val summary: String = "Tap Refresh to inspect connected USB-C peripherals, audio routes & MIDI devices."
)

/**
 * Passive zero-permission USB-C Descriptor, Audio I/O Route & MIDI Peripheral Inspector.
 * Safely enumerates connected USB-C DACs/HIDs/hubs/serial adapters and all active Pixel audio sinks/sources.
 */
object UsbAudioInspector {

    fun inspect(context: Context): UsbAudioUiState {
        val app = context.applicationContext
        val usbMgr = app.getSystemService(UsbManager::class.java)
        val audioMgr = app.getSystemService(AudioManager::class.java)
        val midiMgr = app.getSystemService(MidiManager::class.java)

        val usbList = try {
            usbMgr?.deviceList?.values.orEmpty().map { d ->
                val vidPid = "%04X:%04X".format(d.vendorId, d.productId)
                val title = listOfNotNull(d.manufacturerName, d.productName).joinToString(" ").ifBlank { d.deviceName }
                val cls = usbClassName(d.deviceClass)
                UsbPeripheralInfo(
                    title = title,
                    vidPid = vidPid,
                    className = cls,
                    detail = "VID:PID $vidPid · $cls · ${d.interfaceCount} interface(s) · ${d.deviceName}"
                )
            }
        } catch (_: Exception) { emptyList() }

        val audioList = try {
            audioMgr?.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS).orEmpty().map { dev ->
                val dir = when {
                    dev.isSink && dev.isSource -> "I/O"
                    dev.isSink -> "OUT"
                    else -> "IN"
                }
                val rates = dev.sampleRates.takeIf { it.isNotEmpty() }
                    ?.sorted()?.let { "${it.first() / 1000}–${it.last() / 1000} kHz" } ?: "Auto"
                AudioRouteSummary(
                    name = dev.productName?.toString()?.takeIf { it.isNotBlank() } ?: audioTypeName(dev.type),
                    direction = dir,
                    typeLabel = audioTypeName(dev.type),
                    ratesSummary = rates
                )
            }.distinctBy { "${it.direction}-${it.typeLabel}-${it.name}" }
        } catch (_: Exception) { emptyList() }

        val midiCount = try {
            if (Build.VERSION.SDK_INT >= 33) {
                midiMgr?.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM)?.size ?: 0
            } else {
                @Suppress("DEPRECATION")
                midiMgr?.devices?.size ?: 0
            }
        } catch (_: Exception) { 0 }

        return UsbAudioUiState(
            usbDevices = usbList,
            audioRoutes = audioList,
            midiCount = midiCount,
            summary = "${usbList.size} USB-C peripheral(s) · ${audioList.size} audio endpoint(s) · $midiCount MIDI port(s)"
        )
    }

    fun usbClassName(cls: Int): String = when (cls) {
        UsbConstants.USB_CLASS_AUDIO -> "USB Audio / DAC"
        UsbConstants.USB_CLASS_COMM, UsbConstants.USB_CLASS_CDC_DATA -> "USB CDC Serial"
        UsbConstants.USB_CLASS_HID -> "USB HID (Keyboard/Mouse)"
        UsbConstants.USB_CLASS_MASS_STORAGE -> "USB Mass Storage"
        UsbConstants.USB_CLASS_HUB -> "USB Hub"
        UsbConstants.USB_CLASS_VIDEO -> "USB Video (UVC)"
        UsbConstants.USB_CLASS_PER_INTERFACE -> "Composite USB"
        else -> "USB Class $cls"
    }

    fun audioTypeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Stereo Speakers"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Pixel MEMS Mic"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Audio Headset"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE Audio Speaker"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-C Audio Device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C Headset/DAC"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI / DisplayPort"
        AudioDeviceInfo.TYPE_TELEPHONY -> "Modem Telephony"
        else -> "Audio Endpoint ($type)"
    }
}

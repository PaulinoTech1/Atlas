package com.example.atlas.acquisition.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import androidx.compose.runtime.Immutable
import java.nio.ByteBuffer
import java.util.UUID

@Immutable
data class BleBeaconState(
    val active: Boolean = false,
    val status: String = "Beacon sandbox idle",
    val modeLabel: String = "Atlas Diagnostic",
    val error: String? = null
)

/**
 * Foreground-only BLE Diagnostic Beacon / Peripheral Sandbox for testing your own BLE receivers.
 * Uses Manufacturer ID 0xFFFF (SIG test/internal ID) or custom Atlas diagnostic service UUID.
 */
class BlePeripheralSandbox(context: Context) {
    private val app = context.applicationContext
    private var advertiser: BluetoothLeAdvertiser? = null
    private var activeCallback: AdvertiseCallback? = null

    @SuppressLint("MissingPermission")
    fun start(
        label: String,
        major: Int,
        minor: Int,
        onState: (BleBeaconState) -> Unit
    ) {
        stop()
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onState(BleBeaconState(active = false, status = "Bluetooth disabled", error = "Enable Bluetooth before starting the BLE beacon sandbox."))
            return
        }
        val adv = adapter.bluetoothLeAdvertiser
        if (adv == null) {
            onState(BleBeaconState(active = false, status = "Advertising unsupported", error = "This adapter does not expose BluetoothLeAdvertiser."))
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(false)
            .setTimeout(60_000)
            .build()

        // 0xFFFF is the official Bluetooth SIG reserved Company ID for internal/interoperability tests.
        val payload = ByteBuffer.allocate(8)
            .put(0x41.toByte()).put(0x54.toByte()).put(0x4C.toByte()).put(0x53.toByte()) // "ATLS"
            .putShort((major and 0xFFFF).toShort())
            .putShort((minor and 0xFFFF).toShort())
            .array()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(true)
            .addServiceUuid(ParcelUuid(ATLAS_TEST_SERVICE_UUID))
            .addManufacturerData(0xFFFF, payload)
            .build()

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                onState(
                    BleBeaconState(
                        active = true,
                        status = "Broadcasting Atlas test beacon ($label · Major $major / Minor $minor) — auto-stops in 60s",
                        modeLabel = label,
                        error = null
                    )
                )
            }
            override fun onStartFailure(errorCode: Int) {
                activeCallback = null
                advertiser = null
                onState(BleBeaconState(active = false, status = "Advertise failed", error = "Android BLE advertise error code $errorCode"))
            }
        }
        try {
            com.example.atlas.security.AtlasSecurityGuards.assertActiveRfTxAllowed("BLE Beacon Advertiser")
            advertiser = adv
            activeCallback = callback
            adv.startAdvertising(settings, data, callback)
        } catch (sec: SecurityException) {
            advertiser = null
            activeCallback = null
            val isLock = sec.message?.contains("App TX/Net Lock", ignoreCase = true) == true
            onState(
                BleBeaconState(
                    active = false,
                    status = if (isLock) "Blocked by App TX/Net Lock" else "Permission required",
                    error = if (isLock) sec.message else "Grant Nearby devices (BLUETOOTH_ADVERTISE) permission first."
                )
            )
        } catch (err: Exception) {
            advertiser = null
            activeCallback = null
            onState(BleBeaconState(active = false, status = "Advertise error", error = err.message ?: err.javaClass.simpleName))
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        val cb = activeCallback
        val adv = advertiser
        activeCallback = null
        advertiser = null
        if (cb != null && adv != null) {
            try { adv.stopAdvertising(cb) } catch (_: Exception) {}
        }
    }

    companion object {
        val ATLAS_TEST_SERVICE_UUID: UUID = UUID.fromString("7a1a5001-4154-4c53-8000-000000000001")
    }
}

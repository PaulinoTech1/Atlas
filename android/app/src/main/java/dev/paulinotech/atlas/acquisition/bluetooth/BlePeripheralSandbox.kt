package dev.paulinotech.atlas.acquisition.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import java.nio.ByteBuffer

@Immutable
data class BleBeaconState(
    val active: Boolean = false,
    val status: String = "Beacon sandbox idle",
    val modeLabel: String = "Atlas Diagnostic",
    val error: String? = null
)

/**
 * Foreground-only BLE Diagnostic Beacon / Peripheral Sandbox for testing your own BLE receivers.
 * Uses Manufacturer ID 0xFFFF (SIG test/internal ID).
 */
class BlePeripheralSandbox(context: Context) {
    private val app = context.applicationContext
    private var advertiser: BluetoothLeAdvertiser? = null
    private var activeCallback: AdvertiseCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null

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
        require(major in 0..65535 && minor in 0..65535) { "Beacon Major and Minor must be 0–65535." }
        val payload = diagnosticPayload(major, minor)
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(0xFFFF, payload)
            .build()

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                if (activeCallback !== this) return
                onState(
                    BleBeaconState(
                        active = true,
                        status = "Broadcasting Atlas test beacon ($label · Major $major / Minor $minor) — auto-stops in 60s",
                        modeLabel = label,
                        error = null
                    )
                )
                timeout = Runnable {
                    if (activeCallback === this) {
                        stop()
                        onState(BleBeaconState(active = false, status = "Beacon sandbox finished after 60 seconds"))
                    }
                }.also { mainHandler.postDelayed(it, 60_000L) }
            }
            override fun onStartFailure(errorCode: Int) {
                if (activeCallback !== this) return
                activeCallback = null
                advertiser = null
                onState(BleBeaconState(active = false, status = "Advertise failed",
                    error = when (errorCode) {
                        AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "Android BLE advertise error code 1: data exceeds 31 bytes."
                        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "Android BLE advertise error code 2: no advertiser slot is available."
                        AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "Android BLE advertise error code 3: advertising already started."
                        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "Android BLE advertise error code 4: internal error."
                        AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "Android BLE advertise error code 5: feature unsupported."
                        else -> "Android BLE advertise error code $errorCode."
                    }))
            }
        }
        try {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.assertActiveRfTxAllowed("BLE Beacon Advertiser")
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
        timeout?.let(mainHandler::removeCallbacks)
        timeout = null
        val cb = activeCallback
        val adv = advertiser
        activeCallback = null
        advertiser = null
        if (cb != null && adv != null) {
            try { adv.stopAdvertising(cb) } catch (_: Exception) {}
        }
    }

    companion object {
        /** 3-byte flags + 2-byte AD header + 2-byte company ID + 8-byte payload = 15 bytes. */
        internal fun diagnosticPayload(major: Int, minor: Int): ByteArray {
            require(major in 0..65535 && minor in 0..65535)
            return ByteBuffer.allocate(8)
                .put(0x41.toByte()).put(0x54.toByte()).put(0x4C.toByte()).put(0x53.toByte())
                .putShort(major.toShort()).putShort(minor.toShort()).array()
        }
    }
}

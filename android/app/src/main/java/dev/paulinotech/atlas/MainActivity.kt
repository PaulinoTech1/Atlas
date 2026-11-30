package dev.paulinotech.atlas

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import androidx.core.content.ContextCompat
import java.util.function.Consumer
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.bluetooth.AndroidBleScanner
import dev.paulinotech.atlas.acquisition.bluetooth.AndroidGattClient
import dev.paulinotech.atlas.acquisition.bluetooth.BluetoothViewModel
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialViewModel
import dev.paulinotech.atlas.acquisition.wifi.AndroidWifiSurveyRepository
import dev.paulinotech.atlas.acquisition.wifi.WifiViewModel
import dev.paulinotech.atlas.acquisition.wifi.TcpScanViewModel
import dev.paulinotech.atlas.acquisition.wifi.LanDiscoveryViewModel
import dev.paulinotech.atlas.acquisition.cellular.AndroidCellularRepository
import dev.paulinotech.atlas.acquisition.cellular.CellularViewModel
import dev.paulinotech.atlas.acquisition.nfc.AndroidNfcReader
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.acquisition.nfc.NfcViewModel
import dev.paulinotech.atlas.data.AndroidCapabilityRepository
import dev.paulinotech.atlas.permissions.RadioPermissionManager
import dev.paulinotech.atlas.ui.AtlasApp
import dev.paulinotech.atlas.ui.DashboardViewModel
import dev.paulinotech.atlas.ui.theme.AtlasTheme
import dev.paulinotech.atlas.telemetry.TelemetryRepository
import dev.paulinotech.atlas.replay.ReplayViewModel
import dev.paulinotech.atlas.telemetry.TelemetryViewModel
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetViewModel
import dev.paulinotech.atlas.security.AtlasBiometricGate
import dev.paulinotech.atlas.security.AtlasRuntimeDefense
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.tpu.RfBrainViewModel

class MainActivity : FragmentActivity() {
    private lateinit var permissions: RadioPermissionManager
    private lateinit var dashboard: DashboardViewModel
    private lateinit var bluetooth: BluetoothViewModel
    private lateinit var wifiSurvey: WifiViewModel
    private lateinit var tcpScan: TcpScanViewModel
    private lateinit var lanDiscovery: LanDiscoveryViewModel
    private lateinit var cellular: CellularViewModel
    private lateinit var nfc: NfcViewModel
    private lateinit var telemetry: TelemetryViewModel
    private lateinit var replay: ReplayViewModel
    private lateinit var rfBrain: RfBrainViewModel
    private lateinit var hardwareLab: HardwareLabViewModel
    private lateinit var opticalAsset: OpticalAssetViewModel
    private lateinit var bluetoothSpatial: BluetoothSpatialViewModel
    private var exportRedacted = true
    private var exportEncrypted = false
    private var pendingEncryptedExportUri by mutableStateOf<Uri?>(null)
    private val exportDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (exportEncrypted) {
            if (uri == null) {
                telemetry.export(null, exportRedacted, requireEncryption = true, passphraseChars = null)
            } else {
                // Collect passphrase AFTER the full-screen SAF picker returns (never stored across onStop!)
                pendingEncryptedExportUri = uri
            }
        } else {
            telemetry.export(uri, exportRedacted, requireEncryption = false, passphraseChars = null)
        }
    }
    private var blePermissionsMissing by mutableStateOf(emptyList<String>())
    private var wifiPermissionsMissing by mutableStateOf(emptyList<String>())
    private var localNetworkPermissionsMissing by mutableStateOf(emptyList<String>())
    private var cellularPermissionsMissing by mutableStateOf(emptyList<String>())
    private var micPermissionGranted by mutableStateOf(false)
    private var advertisePermissionGranted by mutableStateOf(false)
    private var locationPermissionGranted by mutableStateOf(false)
    private var nearbyWifiPermissionGranted by mutableStateOf(false)
    private var rangingPermissionGranted by mutableStateOf(false)
    private var cameraPermissionGranted by mutableStateOf(false)
    private var displayManager: DisplayManager? = null
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) {
                if (::hardwareLab.isInitialized) {
                    hardwareLab.hideRevealedSecrets()
                    hardwareLab.refreshRuntimeDefense()
                }
                if (::opticalAsset.isInitialized) opticalAsset.clearSensitiveState()
                AtlasSecurityAuditLog.recordScreenCaptureDetected("External/Virtual display #$displayId attached")
            }
        }
        override fun onDisplayRemoved(displayId: Int) {
            if (::hardwareLab.isInitialized) hardwareLab.refreshRuntimeDefense()
        }
        override fun onDisplayChanged(displayId: Int) {}
    }
    private val screenCaptureCallback: Any? = if (Build.VERSION.SDK_INT >= 34) {
        android.app.Activity.ScreenCaptureCallback {
            AtlasBiometricGate.lockNow("Screenshot detected — vault locked")
            if (::hardwareLab.isInitialized) {
                hardwareLab.hideRevealedSecrets()
                hardwareLab.refreshRuntimeDefense()
            }
            if (::opticalAsset.isInitialized) opticalAsset.clearSensitiveState()
            AtlasSecurityAuditLog.recordScreenCaptureDetected("Android 14+ screenshot callback")
        }
    } else null
    private val screenRecordingCallback: Consumer<Int>? = if (Build.VERSION.SDK_INT >= 35) {
        Consumer<Int> { state ->
            val active = state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
            AtlasRuntimeDefense.setScreenRecordingActive(active)
            if (active) {
                AtlasBiometricGate.lockNow("Screen recording active — vault locked")
                if (::hardwareLab.isInitialized) {
                    hardwareLab.hideRevealedSecrets()
                    hardwareLab.refreshRuntimeDefense()
                }
                if (::opticalAsset.isInitialized) opticalAsset.clearSensitiveState()
            } else if (::hardwareLab.isInitialized) {
                hardwareLab.refreshRuntimeDefense()
            }
        }
    } else null
    private var screenOffReceiverRegistered = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                AtlasBiometricGate.invalidateOnDeviceLock("Screen off / device lock — biometric session invalidated")
                if (::hardwareLab.isInitialized) {
                    hardwareLab.hideRevealedSecrets()
                }
            }
        }
    }
    private fun hasPerm(p: String) = ContextCompat.checkSelfPermission(applicationContext, p) == PackageManager.PERMISSION_GRANTED
    private fun refreshLabPerms() {
        micPermissionGranted = hasPerm(Manifest.permission.RECORD_AUDIO)
        advertisePermissionGranted = hasPerm(Manifest.permission.BLUETOOTH_ADVERTISE)
        locationPermissionGranted = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        nearbyWifiPermissionGranted = if (android.os.Build.VERSION.SDK_INT >= 33) hasPerm(Manifest.permission.NEARBY_WIFI_DEVICES) else locationPermissionGranted
        rangingPermissionGranted = if (android.os.Build.VERSION.SDK_INT >= 36) hasPerm(Manifest.permission.RANGING) else true
        cameraPermissionGranted = hasPerm(Manifest.permission.CAMERA)
    }
    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        blePermissionsMissing = permissions.missingForBleScan()
        wifiPermissionsMissing = permissions.missingForWifiSurvey()
        localNetworkPermissionsMissing = permissions.missingForLocalNetwork()
        cellularPermissionsMissing = permissions.missingForCellular()
        refreshLabPerms()
        dashboard.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var recentsOk = Build.VERSION.SDK_INT < 33
        if (Build.VERSION.SDK_INT >= 33) {
            recentsOk = try {
                setRecentsScreenshotEnabled(false)
                true
            } catch (e: Exception) {
                AtlasRuntimeDefense.recordControlDegraded("Recents screenshot privacy", e)
                false
            }
        }
        // Android 12+ anti-tapjacking & overlay defense: hides non-system overlays and ignores obscured touches
        val overlayOk = try {
            window.setHideOverlayWindows(true)
            window.decorView.filterTouchesWhenObscured = true
            true
        } catch (e: Exception) {
            AtlasRuntimeDefense.recordControlDegraded("Overlay/tapjacking shield", e)
            false
        }
        AtlasRuntimeDefense.updateControlHealth {
            it.copy(overlayShieldActive = overlayOk, recentsPrivacyActive = recentsOk)
        }
        displayManager = getSystemService(DisplayManager::class.java)
        exportRedacted = savedInstanceState?.getBoolean("exportRedacted", true) ?: true
        exportEncrypted = savedInstanceState?.getBoolean("exportEncrypted", false) ?: false
        permissions = RadioPermissionManager(applicationContext)
        dashboard = ViewModelProvider(this, DashboardViewModel.Factory(
            AndroidCapabilityRepository(applicationContext, permissions)
        ))[DashboardViewModel::class.java]
        bluetooth = ViewModelProvider(this, BluetoothViewModel.Factory(
            AndroidBleScanner(applicationContext, permissions), AndroidGattClient(applicationContext)
        ))[BluetoothViewModel::class.java]
        wifiSurvey = ViewModelProvider(this, WifiViewModel.Factory(
            AndroidWifiSurveyRepository(applicationContext, permissions)
        ))[WifiViewModel::class.java]
        tcpScan = ViewModelProvider(this, TcpScanViewModel.Factory(applicationContext))[TcpScanViewModel::class.java]
        lanDiscovery = ViewModelProvider(this, LanDiscoveryViewModel.Factory(applicationContext))[LanDiscoveryViewModel::class.java]
        cellular = ViewModelProvider(this, CellularViewModel.Factory(
            AndroidCellularRepository(applicationContext, permissions)
        ))[CellularViewModel::class.java]
        nfc = ViewModelProvider(this, NfcViewModel.Factory(AndroidNfcReader(applicationContext)))[NfcViewModel::class.java]
        NfcHceVault.init(applicationContext)
        val telemetryRepo = TelemetryRepository.get(applicationContext)
        telemetry = ViewModelProvider(this, TelemetryViewModel.Factory(telemetryRepo))[TelemetryViewModel::class.java]
        // Audit ONLY measured, verified runtime state (after SQLCipher mount & window hardening)
        val sqlCipherVerified = telemetryRepo.encryptedStorageActive
        val allBootOk = sqlCipherVerified && overlayOk && recentsOk
        AtlasSecurityAuditLog.record(
            if (allBootOk) "APP_BOOT_VERIFIED" else "APP_BOOT_DEGRADED",
            "Verified: sqlCipher=$sqlCipherVerified · overlayShield=$overlayOk · recentsPrivacy=$recentsOk"
        )
        // V5: read-only Demo replay, separate from every live ViewModel; plain memory, so off after process death.
        replay = ViewModelProvider(this, ReplayViewModel.Factory(TelemetryRepository.get(applicationContext)))[ReplayViewModel::class.java]
        rfBrain = ViewModelProvider(this, RfBrainViewModel.Factory(applicationContext))[RfBrainViewModel::class.java]
        hardwareLab = ViewModelProvider(this, HardwareLabViewModel.Factory(applicationContext))[HardwareLabViewModel::class.java]
        opticalAsset = ViewModelProvider(this, OpticalAssetViewModel.Factory(applicationContext))[OpticalAssetViewModel::class.java]
        bluetoothSpatial = ViewModelProvider(this, BluetoothSpatialViewModel.Factory(applicationContext))[BluetoothSpatialViewModel::class.java]
        refreshLabPerms()
        enableEdgeToEdge()
        setContent {
            AtlasTheme {
                AtlasApp(dashboard, bluetooth, wifiSurvey, tcpScan, lanDiscovery, cellular, nfc, telemetry, blePermissionsMissing, wifiPermissionsMissing, localNetworkPermissionsMissing, cellularPermissionsMissing,
                    onExport = { redact ->
                        launchTelemetryExport(redact, requireEncryption = false)
                    },
                    onEncryptedExport = { redact ->
                        launchTelemetryExport(redact, requireEncryption = true)
                    },
                    onCellularPermissions = {
                        val missing = permissions.missingForCellular()
                        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
                        cellularPermissionsMissing = permissions.missingForCellular()
                    },
                    onWifiPermissions = {
                        val missing = permissions.missingForWifiSurvey()
                        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
                        wifiPermissionsMissing = permissions.missingForWifiSurvey()
                    },
                    onLocalNetworkPermissions = {
                        val missing = permissions.missingForLocalNetwork()
                        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
                        localNetworkPermissionsMissing = permissions.missingForLocalNetwork()
                    },
                    onBlePermissions = {
                        val missing = permissions.missingForBleScan()
                        if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
                        blePermissionsMissing = permissions.missingForBleScan()
                    }, onRequestPermission = { type ->
                    val missing = permissions.missingForState(type)
                    if (missing.isNotEmpty()) permissionRequest.launch(missing.toTypedArray())
                    else dashboard.refresh()
                }, onAppSettings = {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)))
                }, replay = replay, rfBrain = rfBrain, hardwareLab = hardwareLab, opticalAsset = opticalAsset, bluetoothSpatial = bluetoothSpatial,
                    micPermissionGranted = micPermissionGranted,
                    advertisePermissionGranted = advertisePermissionGranted,
                    locationPermissionGranted = locationPermissionGranted,
                    nearbyWifiPermissionGranted = nearbyWifiPermissionGranted,
                    rangingPermissionGranted = rangingPermissionGranted,
                    cameraPermissionGranted = cameraPermissionGranted,
                    onRequestMicPermission = { permissionRequest.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) },
                    onRequestAdvertisePermission = { permissionRequest.launch(arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE)) },
                    onRequestLocationPermission = { permissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
                    onRequestNearbyWifiPermission = {
                        val p = if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.ACCESS_FINE_LOCATION)
                        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
                        permissionRequest.launch(p)
                    },
                    onRequestRangingPermission = {
                        if (android.os.Build.VERSION.SDK_INT >= 36) {
                            permissionRequest.launch(arrayOf(Manifest.permission.RANGING, Manifest.permission.UWB_RANGING))
                        }
                    },
                    onRequestCameraPermission = { permissionRequest.launch(arrayOf(Manifest.permission.CAMERA)) }
                )
                val encUri = pendingEncryptedExportUri
                if (encUri != null) {
                    var pass by remember { mutableStateOf("") }
                    var confirm by remember { mutableStateOf("") }
                    DisposableEffect(encUri) {
                        AtlasSecurityGuards.setSecureWindowToken(window, "export-pass", true)
                        onDispose { AtlasSecurityGuards.setSecureWindowToken(window, "export-pass", false) }
                    }
                    AlertDialog(
                        onDismissRequest = {
                            pass = ""; confirm = ""
                            pendingEncryptedExportUri = null
                            telemetry.export(null, exportRedacted, requireEncryption = true, passphraseChars = null)
                        },
                        title = { Text("Encrypt Export (AES-256-GCM)") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Enter a passphrase (min 8 chars) to encrypt this export into an ATLS_EXP1 envelope before writing to the chosen document provider.")
                                OutlinedTextField(
                                    value = pass,
                                    onValueChange = { pass = it.take(128) },
                                    label = { Text("Passphrase (min 8 chars)") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = confirm,
                                    onValueChange = { confirm = it.take(128) },
                                    label = { Text("Confirm passphrase") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = pass.length >= 8 && pass == confirm,
                                onClick = {
                                    val chars = pass.toCharArray()
                                    pass = ""; confirm = ""
                                    pendingEncryptedExportUri = null
                                    telemetry.export(encUri, exportRedacted, requireEncryption = true, passphraseChars = chars)
                                }
                            ) { Text("Encrypt & Write") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                pass = ""; confirm = ""
                                pendingEncryptedExportUri = null
                                telemetry.export(null, exportRedacted, requireEncryption = true, passphraseChars = null)
                            }) { Text("Cancel") }
                        }
                    )
                }
            }
        }
    }
    private fun launchTelemetryExport(redact: Boolean, requireEncryption: Boolean) {
        val startPicker = {
            exportRedacted = redact
            exportEncrypted = requireEncryption
            val suffix = if (requireEncryption) ".atlasenc.json" else ".json"
            try { exportDocument.launch("atlas-rf-${System.currentTimeMillis()}$suffix") }
            catch (_: android.content.ActivityNotFoundException) {
                exportEncrypted = false
                telemetry.exportUnavailable()
            }
        }
        if (!redact) {
            // Unredacted exports include raw RF identifiers and leave the app sandbox — require fresh authentication!
            AtlasBiometricGate.requireFreshUnlock(
                context = this,
                title = "Authorize Unredacted Export",
                subtitle = "Fresh biometric/PIN authentication is required before exporting raw device/network identifiers.",
                onUnlocked = startPicker,
                onDenied = { reason ->
                    telemetry.exportAuthDenied(reason)
                }
            )
        } else {
            startPicker()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("exportRedacted", exportRedacted)
        outState.putBoolean("exportEncrypted", exportEncrypted)
        super.onSaveInstanceState(outState)
    }
    override fun onStart() {
        super.onStart()
        val dispOk = try {
            val dm = displayManager
            if (dm != null) { dm.registerDisplayListener(displayListener, null); true } else false
        } catch (e: Exception) {
            AtlasRuntimeDefense.recordControlDegraded("DisplayManager listener", e)
            false
        }
        var capOk = Build.VERSION.SDK_INT < 34
        if (Build.VERSION.SDK_INT >= 34) {
            val cb = screenCaptureCallback as? android.app.Activity.ScreenCaptureCallback
            capOk = if (cb != null) {
                try { registerScreenCaptureCallback(mainExecutor, cb); true }
                catch (e: Exception) {
                    AtlasRuntimeDefense.recordControlDegraded("ScreenCaptureCallback", e)
                    false
                }
            } else false
        }
        var recOk = Build.VERSION.SDK_INT < 35
        if (Build.VERSION.SDK_INT >= 35) {
            val rcb = screenRecordingCallback
            recOk = if (rcb != null) {
                try {
                    val initial = windowManager.addScreenRecordingCallback(mainExecutor, rcb)
                    val active = initial == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
                    AtlasRuntimeDefense.setScreenRecordingActive(active)
                    if (active) {
                        AtlasBiometricGate.lockNow("Screen recording active on start — vault locked")
                        if (::hardwareLab.isInitialized) hardwareLab.hideRevealedSecrets()
                    }
                    true
                } catch (e: Exception) {
                    AtlasRuntimeDefense.recordControlDegraded("ScreenRecordingCallback", e)
                    false
                }
            } else false
        }
        try {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
            screenOffReceiverRegistered = true
        } catch (e: Exception) {
            AtlasRuntimeDefense.recordControlDegraded("Screen-off lock receiver", e)
            screenOffReceiverRegistered = false
        }
        AtlasRuntimeDefense.updateControlHealth {
            it.copy(
                displayWatchdogRegistered = dispOk,
                screenCaptureWatchdogRegistered = capOk,
                screenRecordingWatchdogRegistered = recOk
            )
        }
        if (::hardwareLab.isInitialized) hardwareLab.refreshRuntimeDefense()
    }

    override fun onResume() {
        super.onResume()
        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isDeviceLocked == true) {
            AtlasBiometricGate.invalidateOnDeviceLock("Device locked on resume")
        }
        if (::permissions.isInitialized) blePermissionsMissing = permissions.missingForBleScan()
        if (::permissions.isInitialized) wifiPermissionsMissing = permissions.missingForWifiSurvey()
        if (::permissions.isInitialized) localNetworkPermissionsMissing = permissions.missingForLocalNetwork()
        if (::permissions.isInitialized) cellularPermissionsMissing = permissions.missingForCellular()
        refreshLabPerms()
        if (::dashboard.isInitialized) dashboard.refresh()
    }

    override fun onStop() {
        if (screenOffReceiverRegistered) {
            try { unregisterReceiver(screenOffReceiver) } catch (e: Exception) {
                AtlasRuntimeDefense.recordControlDegraded("Unregister screen-off receiver", e)
            }
            screenOffReceiverRegistered = false
        }
        try { displayManager?.unregisterDisplayListener(displayListener) } catch (e: Exception) {
            AtlasRuntimeDefense.recordControlDegraded("Unregister DisplayListener", e)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val cb = screenCaptureCallback as? android.app.Activity.ScreenCaptureCallback
            if (cb != null) {
                try { unregisterScreenCaptureCallback(cb) } catch (e: Exception) {
                    AtlasRuntimeDefense.recordControlDegraded("Unregister ScreenCaptureCallback", e)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 35) {
            val rcb = screenRecordingCallback
            if (rcb != null) {
                try { windowManager.removeScreenRecordingCallback(rcb) } catch (e: Exception) {
                    AtlasRuntimeDefense.recordControlDegraded("Unregister ScreenRecordingCallback", e)
                }
            }
        }
        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isDeviceLocked == true) {
            AtlasBiometricGate.invalidateOnDeviceLock("Device locked on stop")
        }
        if (::bluetooth.isInitialized) bluetooth.stopAll()
        if (::tcpScan.isInitialized) tcpScan.stop()
        if (::lanDiscovery.isInitialized) lanDiscovery.stop()
        if (::wifiSurvey.isInitialized) wifiSurvey.stop("Stopped — app inactive")
        if (::cellular.isInitialized) cellular.stop("Stopped — app inactive")
        if (::nfc.isInitialized) nfc.stop("Stopped — app inactive")
        NfcHceVault.setEnabled(false)
        if (::rfBrain.isInitialized) rfBrain.release("TPU unloaded — app inactive (model released)")
        if (::hardwareLab.isInitialized) {
            // Scrub any revealed plaintext from ViewModel RAM on app switch
            hardwareLab.hideRevealedSecrets()
            hardwareLab.stopAll()
        }
        if (::opticalAsset.isInitialized) {
            opticalAsset.clearSensitiveState()
            opticalAsset.stopLiveAcquisition("Rear camera released — app inactive")
        }
        if (::bluetoothSpatial.isInitialized) {
            bluetoothSpatial.stopSpatialAcquisition("Spatial sensors released — app inactive")
        }
        if (::dashboard.isInitialized) dashboard.pause()
        super.onStop()
    }
}

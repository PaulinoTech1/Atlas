package dev.paulinotech.atlas.ui

import android.os.Build
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import dev.paulinotech.atlas.model.PermissionState
import dev.paulinotech.atlas.model.Availability
import dev.paulinotech.atlas.model.RadioCapability
import dev.paulinotech.atlas.model.RadioState
import dev.paulinotech.atlas.model.RadioType
import dev.paulinotech.atlas.acquisition.bluetooth.BluetoothViewModel
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialUiState
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialViewModel
import dev.paulinotech.atlas.acquisition.wifi.WifiViewModel
import dev.paulinotech.atlas.acquisition.wifi.TcpScanViewModel
import dev.paulinotech.atlas.acquisition.wifi.LanDiscoveryViewModel
import dev.paulinotech.atlas.acquisition.cellular.CellularViewModel
import dev.paulinotech.atlas.acquisition.nfc.NfcViewModel
import dev.paulinotech.atlas.telemetry.TelemetryViewModel
import dev.paulinotech.atlas.telemetry.UnsavedData
import dev.paulinotech.atlas.replay.ReplayState
import dev.paulinotech.atlas.replay.ReplayViewModel
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetUiState
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetViewModel
import dev.paulinotech.atlas.tpu.RfBrainUiState
import dev.paulinotech.atlas.tpu.RfBrainViewModel
import dev.paulinotech.atlas.ui.viz.DemoReplaySettings
import dev.paulinotech.atlas.ui.viz.ReplayBanner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.remember
import dev.paulinotech.atlas.ui.viz.PulseIndicator
import dev.paulinotech.atlas.ui.viz.PulseMode
import kotlinx.coroutines.delay
import java.text.DateFormat

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AtlasApp(
    viewModel: DashboardViewModel,
    bluetooth: BluetoothViewModel,
    wifiSurvey: WifiViewModel,
    tcpScan: TcpScanViewModel,
    lanDiscovery: LanDiscoveryViewModel,
    cellular: CellularViewModel,
    nfc: NfcViewModel,
    telemetry: TelemetryViewModel,
    blePermissionsMissing: List<String>,
    wifiPermissionsMissing: List<String>,
    localNetworkPermissionsMissing: List<String>,
    cellularPermissionsMissing: List<String>,
    onExport: (Boolean) -> Unit,
    onEncryptedExport: (Boolean) -> Unit = { _ -> },
    onCellularPermissions: () -> Unit,
    onWifiPermissions: () -> Unit,
    onLocalNetworkPermissions: () -> Unit,
    onBlePermissions: () -> Unit,
    onRequestPermission: (RadioType) -> Unit,
    onAppSettings: () -> Unit,
    replay: ReplayViewModel? = null,
    rfBrain: RfBrainViewModel? = null,
    hardwareLab: HardwareLabViewModel? = null,
    opticalAsset: OpticalAssetViewModel? = null,
    bluetoothSpatial: BluetoothSpatialViewModel? = null,
    micPermissionGranted: Boolean = false,
    advertisePermissionGranted: Boolean = false,
    locationPermissionGranted: Boolean = false,
    nearbyWifiPermissionGranted: Boolean = false,
    rangingPermissionGranted: Boolean = false,
    cameraPermissionGranted: Boolean = false,
    onRequestMicPermission: () -> Unit = {},
    onRequestAdvertisePermission: () -> Unit = {},
    onRequestLocationPermission: () -> Unit = {},
    onRequestNearbyWifiPermission: () -> Unit = {},
    onRequestRangingPermission: () -> Unit = {},
    onRequestCameraPermission: () -> Unit = {}
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val ble by bluetooth.state.collectAsStateWithLifecycle()
    val gatt by bluetooth.gatt.state.collectAsStateWithLifecycle()
    val wifi by wifiSurvey.state.collectAsStateWithLifecycle()
    val tcp by tcpScan.state.collectAsStateWithLifecycle()
    val lan by lanDiscovery.state.collectAsStateWithLifecycle()
    val cell by cellular.state.collectAsStateWithLifecycle()
    val nfcState by nfc.state.collectAsStateWithLifecycle()
    val storage by telemetry.state.collectAsStateWithLifecycle()
    val savedHistory by telemetry.history.collectAsStateWithLifecycle()
    val replayFlow: StateFlow<ReplayState> = remember(replay) { replay?.state ?: MutableStateFlow(ReplayState()) }
    val replayState by replayFlow.collectAsStateWithLifecycle()
    val replayOn = replayState.enabled.takeIf { it }?.let { replayState }
    val rfBrainFlow: StateFlow<RfBrainUiState> = remember(rfBrain) { rfBrain?.state ?: MutableStateFlow(RfBrainUiState()) }
    val rfBrainState by rfBrainFlow.collectAsStateWithLifecycle()
    val labFlow: StateFlow<HardwareLabUiState> = remember(hardwareLab) { hardwareLab?.state ?: MutableStateFlow(HardwareLabUiState()) }
    val labState by labFlow.collectAsStateWithLifecycle()
    val opticalFlow: StateFlow<OpticalAssetUiState> = remember(opticalAsset) { opticalAsset?.state ?: MutableStateFlow(OpticalAssetUiState()) }
    val opticalState by opticalFlow.collectAsStateWithLifecycle()
    val bsiFlow: StateFlow<BluetoothSpatialUiState> = remember(bluetoothSpatial) { bluetoothSpatial?.state ?: MutableStateFlow(BluetoothSpatialUiState()) }
    val bsiState by bsiFlow.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf("Dashboard") }
    var bleDeviceLimit by rememberSaveable { mutableStateOf(25) }
    var bleHistoryLimit by rememberSaveable { mutableStateOf(25) }
    var wifiApLimit by rememberSaveable { mutableStateOf(25) }
    var labCategory by rememberSaveable { mutableStateOf("All") }
    var labShowExperimental by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(page, storage.loaded) {
        if (storage.loaded && (page == "History" || page == "Settings")) telemetry.refresh()
    }
    // B6: each page keeps its own (saveable) scroll position; returning to Overview no longer resets it.
    val pageStates = rememberSaveableStateHolder()
    val topBarScroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
    BackHandler(page != "Dashboard") { page = "Dashboard" }
    val selected = state.radios.firstOrNull { it.type.name == page }
    val bluetoothVisible = selected?.type == RadioType.BLUETOOTH
    DisposableEffect(bluetoothVisible) {
        onDispose {
            if (bluetoothVisible) {
                bluetooth.stopAll()
                bluetoothSpatial?.stopSpatialAcquisition("Spatial sensors released — left Bluetooth screen")
                rfBrain?.release("TPU unloaded — Bluetooth screen inactive (model released)")
            }
        }
    }
    LaunchedEffect(bluetoothSpatial, ble.receivedCount, ble.selectedAddress) {
        if (bluetoothVisible && bluetoothSpatial != null && ble.history.isNotEmpty()) {
            bluetoothSpatial.ingestBleObservations(ble.devices, ble.history, ble.selectedAddress)
        }
    }
    // Zero-idle-drain TPU lifecycle: classify live BLE targets while scanning, release immediately when scan stops.
    LaunchedEffect(rfBrain, ble.scanning, ble.receivedCount, ble.selectedAddress) {
        val brain = rfBrain ?: return@LaunchedEffect
        if (ble.scanning && ble.devices.isNotEmpty()) {
            brain.analyzeBatch(ble.devices, ble.history, wifi, cell, ble.selectedAddress)
        } else if (!ble.scanning && !rfBrainState.busy && rfBrainState.backend != dev.paulinotech.atlas.tpu.TpuBackendKind.UNLOADED) {
            brain.release("Scan finished — TPU unloaded (model released)")
        }
    }
    val wifiVisible = selected?.type == RadioType.WIFI
    DisposableEffect(wifiVisible) {
        onDispose { if (wifiVisible) { wifiSurvey.stop("Stopped — Wi-Fi screen inactive"); tcpScan.stop(); lanDiscovery.stop() } }
    }
    val cellularVisible = selected?.type == RadioType.CELLULAR
    DisposableEffect(cellularVisible) {
        onDispose { if (cellularVisible) cellular.stop("Stopped — Cellular screen inactive") }
    }
    val nfcVisible = selected?.type == RadioType.NFC
    DisposableEffect(nfcVisible) {
        onDispose { if (nfcVisible) nfc.stop("Stopped — NFC screen inactive") }
    }
    val labVisible = page == "Lab"
    DisposableEffect(labVisible) {
        onDispose { if (labVisible) hardwareLab?.stopAll() }
    }
    val opticalVisible = page == "Optical"
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(opticalVisible, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (opticalVisible && event == Lifecycle.Event.ON_STOP) {
                opticalAsset?.stopLiveAcquisition("Rear camera released — app in background")
                opticalAsset?.clearSensitiveState()
                bluetooth.stop("Optical BLE overlay stopped — app in background")
            }
        }
        if (opticalVisible) lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            if (opticalVisible) {
                lifecycleOwner.lifecycle.removeObserver(observer)
                opticalAsset?.stopLiveAcquisition("Rear camera released — left Optical Intelligence")
                opticalAsset?.clearSensitiveState()
                bluetooth.stop("Optical BLE overlay stopped — left Optical Intelligence")
            }
        }
    }
    LaunchedEffect(opticalVisible, opticalState.cameraActive, blePermissionsMissing) {
        if (opticalVisible && opticalState.cameraActive && blePermissionsMissing.isEmpty()) {
            bluetooth.startLiveOverlay()
        } else if (opticalVisible && !opticalState.cameraActive) {
            bluetooth.stop("Optical BLE overlay stopped — camera inactive")
        }
    }
    LaunchedEffect(opticalVisible, lan.progress, lan.services, wifi.rows, ble.devices, labState.netOps.discovery.services) {
        if (opticalVisible && opticalAsset != null) {
            opticalAsset.syncDigitalObservations(
                lanState = lan,
                wifiState = wifi,
                bleDevices = ble.devices,
                netOpsServices = labState.netOps.discovery.services
            )
        }
    }
    val freshnessVisible = wifiVisible || cellularVisible
    val activity = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
    // B8: kept as a State and read through lambdas inside the rows, so the 1 s tick no longer recomposes AtlasApp.
    val wifiNowMicros = produceState(SystemClock.elapsedRealtimeNanos() / 1000, freshnessVisible, lifecycleOwner) {
        if (freshnessVisible) lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = SystemClock.elapsedRealtimeNanos() / 1000
                delay(1000) // UI freshness labels only; never polls hardware.
            }
        }
    }
    // B3: what is newer than the last successful save, per radio. Drives the radio-screen cue and the History badge.
    val unsavedCounts = SessionSave.unsavedCounts(ble, wifi, cell, nfcState, storage.savedThroughMillis)
    val saveAll = {
        saveSessionMeasurements(telemetry, bluetooth, wifiSurvey, cellular, nfc,
            blePermissionsMissing, wifiPermissionsMissing, cellularPermissionsMissing)
    }
    fun cue(radio: RadioType) = UnsavedCue(unsavedCounts[radio.name] ?: 0, storage.busy, storage.loaded && storage.error == null)
    val pageTitle = when {
        selected != null -> selected.type.title
        page == "Optical" -> "Optical Intelligence"
        else -> AtlasSection.entries.firstOrNull { it.page == page }?.label ?: page
    }
    Scaffold(modifier = Modifier.nestedScroll(topBarScroll.nestedScrollConnection), topBar = {
        Column {
            AtlasTopBar(pageTitle, onUp = if (selected != null || page == "Optical") ({ page = "Dashboard" }) else null, scrollBehavior = topBarScroll)
            // V5: persistent on every page while replay is on.
            if (replayOn != null) ReplayBanner(replayOn) { replay?.setEnabled(false) }
        }
    }, bottomBar = {
        AtlasNavigation(page, historyBadge = unsavedCounts.values.any { it > 0 }) { page = it }
    }) { padding ->
        pageStates.SaveableStateProvider(page) {
            val pageListState = rememberLazyListState()
            LazyColumn(
                state = pageListState,
                // B9: edge-to-edge (API 35+) does not resize for the keyboard, so pad the list for the IME beyond the Scaffold insets.
                modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().testTag("atlas-content"),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Active sessions are announced on every page (the "Leaving X stops…" copy is a safety notice). When idle, only
                // Overview and the radio screens get a one-line note; History, Settings and Project show nothing.
                val sessionMessage = when {
                    nfcState.reading -> "NFC reader active. Leaving NFC stops reader mode."
                    cell.collecting -> "Cellular collection active. Leaving Cellular stops app collection."
                    wifi.collecting || tcp.running || lan.running -> "Wi-Fi work active. Leaving Wi-Fi stops collection."
                    ble.scanning -> if (opticalVisible) "BLE overlay active. Leaving Optical stops collection."
                        else "BLE collection active. Leaving Bluetooth stops collection."
                    gatt.ready -> "Bluetooth connected. Leaving Bluetooth disconnects the device."
                    else -> null
                }
                val idleMessage = when {
                    sessionMessage != null -> null
                    page == "Dashboard" -> "All collectors idle. Choose a radio to begin."
                    else -> when (selected?.type) {
                        RadioType.BLUETOOTH -> "Bluetooth idle. Nothing is collected until you start a BLE scan."
                        RadioType.WIFI -> "Wi-Fi idle. Start a survey, device discovery, or TCP host check to collect data."
                        RadioType.CELLULAR -> "Cellular idle. Nothing is collected until you start collection."
                        RadioType.NFC -> "NFC idle. Tags are read only after you start the reader."
                        null -> null
                    }
                }
                // B1: on a radio screen the same line sits inside that screen's control card, next to Start/Stop.
                val radioNotice = sessionMessage ?: idleMessage.orEmpty()
                val radioScreen = selected?.type != null && page != "Project"
                if (!radioScreen && (sessionMessage != null || idleMessage != null)) item(key = "session-banner") {
                    AtlasSessionBanner(active = sessionMessage != null, message = sessionMessage ?: idleMessage.orEmpty())
                }
                if (state.refreshing) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                state.error?.let { error -> item { DiagnosticNotice("STATE", error) } }
                when {
                    page == "Project" -> projectContent()
                    page == "Optical" && opticalAsset != null -> opticalIntelligenceContent(
                        viewModel = opticalAsset,
                        state = opticalState,
                        bleState = ble,
                        blePermissionsMissing = blePermissionsMissing,
                        cameraPermissionGranted = cameraPermissionGranted,
                        onRequestCameraPermission = onRequestCameraPermission,
                        onRequestBlePermissions = onBlePermissions,
                        onStartLiveCamera = { opticalAsset.startLiveAcquisition() },
                        onStopLiveCamera = {
                            opticalAsset.stopLiveAcquisition()
                            bluetooth.stop("Optical BLE overlay stopped — camera inactive")
                        },
                        onStartBleOverlay = { bluetooth.startLiveOverlay() },
                        onRefreshDigitalPool = {
                            opticalAsset.syncDigitalObservations(
                                lanState = lan,
                                wifiState = wifi,
                                bleDevices = ble.devices,
                                netOpsServices = labState.netOps.discovery.services
                            )
                        },
                        externalDisplays = labState.runtimeDefense.externalDisplays
                    )
                    page == "Lab" && hardwareLab != null -> hardwareLabContent(
                        hardwareLab, labState,
                        micPermissionGranted = micPermissionGranted,
                        advertisePermissionGranted = advertisePermissionGranted,
                        locationPermissionGranted = locationPermissionGranted,
                        nearbyWifiPermissionGranted = nearbyWifiPermissionGranted,
                        rangingPermissionGranted = rangingPermissionGranted,
                        cameraPermissionGranted = cameraPermissionGranted,
                        onRequestMicPermission = onRequestMicPermission,
                        onRequestAdvertisePermission = onRequestAdvertisePermission,
                        onRequestLocationPermission = onRequestLocationPermission,
                        onRequestNearbyWifiPermission = onRequestNearbyWifiPermission,
                        onRequestRangingPermission = onRequestRangingPermission,
                        onRequestCameraPermission = onRequestCameraPermission,
                        selectedCategory = labCategory, onSelectCategory = { labCategory = it },
                        showExperimental = labShowExperimental, onShowExperimentalChange = { labShowExperimental = it }
                    )
                    selected?.type == RadioType.BLUETOOTH -> bluetoothContent(
                        selected, bluetooth, ble, gatt, blePermissionsMissing, radioNotice, cue(RadioType.BLUETOOTH), saveAll, onBlePermissions,
                        { onRequestPermission(RadioType.BLUETOOTH) }, onAppSettings, replayOn,
                        rfBrainState = if (rfBrain != null) rfBrainState else null,
                        onTpuSelfTest = rfBrain?.let { brain -> { brain.runSelfTest() } },
                        onTpuRelease = rfBrain?.let { brain -> { brain.release() } },
                        deviceVisibleLimit = bleDeviceLimit,
                        onDeviceVisibleLimitChange = { bleDeviceLimit = it },
                        historyVisibleLimit = bleHistoryLimit,
                        onHistoryVisibleLimitChange = { bleHistoryLimit = it },
                        spatialVm = bluetoothSpatial,
                        spatialState = if (bluetoothSpatial != null) bsiState else null,
                        opticalState = if (opticalAsset != null) opticalState else null,
                        onOpenOpticalScreen = { page = "Optical" },
                        rangingPermissionGranted = rangingPermissionGranted,
                        onRequestRangingPermission = onRequestRangingPermission
                    )
                    selected?.type == RadioType.WIFI -> wifiContent(
                        selected, wifiSurvey, wifi, tcpScan, tcp, lanDiscovery, lan, wifiPermissionsMissing,
                        localNetworkPermissionsMissing, { wifiNowMicros.value }, radioNotice, cue(RadioType.WIFI), saveAll,
                        onWifiPermissions, onLocalNetworkPermissions, onAppSettings, replayOn,
                        apVisibleLimit = wifiApLimit,
                        onApVisibleLimitChange = { wifiApLimit = it }
                    )
                    selected?.type == RadioType.CELLULAR -> cellularContent(
                        selected, cellular, cell, cellularPermissionsMissing, { wifiNowMicros.value / 1000 }, radioNotice, cue(RadioType.CELLULAR), saveAll,
                        onCellularPermissions, onAppSettings, replayOn
                    )
                    selected?.type == RadioType.NFC -> nfcContent(selected, nfc, nfcState, activity, radioNotice, cue(RadioType.NFC), saveAll)
                    selected != null -> item {
                        ItemColumn {
                            RadioDetails(selected)
                            if (selected.type == RadioType.BLUETOOTH && selected.permission == PermissionState.REQUIRED) {
                                Explanation("Nearby devices permission is used here only to read Bluetooth enabled state. Denial leaves state unknown.")
                                Button(onClick = { onRequestPermission(selected.type) }) { Text("Check Bluetooth state") }
                            }
                            OutlinedButton(onClick = viewModel::refresh, enabled = !state.refreshing) { Text("Refresh state") }
                            TextButton(onClick = onAppSettings) { Text("App permission settings") }
                        }
                    }
                    page == "History" -> telemetryHistory(storage, savedHistory, telemetry, UnsavedData.summary(unsavedCounts), saveAll,
                        openOverview = { page = "Dashboard" }, openExport = { page = "Settings" })
                    page == "Settings" -> {
                        storageSettings(storage, telemetry, onExport, onAppSettings, onEncryptedExport)
                        if (replay != null) item(key = "settings-demo-replay") {
                            SectionCard {
                                SectionTitle("Demo replay")
                                DemoReplaySettings(replayState.enabled) { replay.setEnabled(it) }
                            }
                        }
                        // B5: About this device, expandable. App permission settings now has its own Permissions section.
                        item(key = "settings-about") {
                            var showDetails by rememberSaveable { mutableStateOf(false) }
                            ItemColumn {
                                TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Hide device details" else "About this device") }
                                if (showDetails) {
                                    Text("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
                                    Text("Minimum API 31 · Target API 37 · Development preview")
                                    Explanation("No background collector, cloud dependency or network listener. Internet and local network access support only explicitly started Wi-Fi device discovery and TCP host checks. App backup is disabled.")
                                    Explanation("BLE controls are on the Bluetooth screen. Temporary history is bounded to 256 addresses and 1,024 observations. Save from History to retain measurements.")
                                    Explanation("Wi-Fi uses explicit 60-second foreground sessions, bounded 1,024-sample history and scan rate limits. Stop cancels Atlas collection; an OS Wi-Fi scan already requested cannot be cancelled by public APIs.")
                                    Explanation("Cellular uses explicit 60-second sessions, 64 cell-report and 128 signal-report history limits. No protected subscriber identifiers are requested.")
                                    Explanation("NFC reader mode uses explicit 60-second foreground sessions. Up to 32 tag reports and 20 APDU exchanges remain in memory; APDU payloads are never saved to telemetry.")
                                }
                            }
                        }
                    }
                    else -> {
                        // B7: one-line intro; the saved count is a link to History.
                        item(key = "overview-intro") {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                SectionTitle("Choose a radio")
                                when {
                                    storage.error != null -> Text("Saved history unavailable", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.error)
                                    !storage.loaded -> Text("Opening saved history…", style = MaterialTheme.typography.labelLarge)
                                    else -> TextButton(onClick = { page = "History" }) { Text(UiText.records(storage.count) + " saved") }
                                }
                            }
                        }
                        items(state.radios.sortedBy { it.type == RadioType.NFC }, key = { it.type }) { radio ->
                            val accessReady = when (radio.type) {
                                RadioType.BLUETOOTH -> blePermissionsMissing.isEmpty()
                                RadioType.WIFI -> wifiPermissionsMissing.isEmpty()
                                RadioType.CELLULAR -> cellularPermissionsMissing.isEmpty()
                                RadioType.NFC -> true
                            }
                            val collecting = when (radio.type) {
                                RadioType.BLUETOOTH -> ble.scanning
                                RadioType.WIFI -> wifi.collecting
                                RadioType.CELLULAR -> cell.collecting
                                RadioType.NFC -> nfcState.reading
                            }
                            val lastMeasurement = when (radio.type) {
                                RadioType.BLUETOOTH -> ble.history.firstOrNull()?.observedAtMillis
                                RadioType.WIFI -> (wifi.rows.map { it.observedAtMillis } + wifi.connections.map { it.observedAtMillis }).maxOrNull()
                                RadioType.CELLULAR -> listOfNotNull(cell.cells?.receivedAtMillis, cell.signal?.receivedAtMillis).maxOrNull()
                                RadioType.NFC -> nfcState.tags.firstOrNull()?.observedAtMillis
                            }
                            OverviewCard(
                                radio = radio,
                                status = RadioStatus.of(radio.availability, radio.state, accessReady, collecting),
                                summary = RadioStatus.summaryLine(radio.availability, radio.state, lastMeasurement?.let(::shortTime)),
                                open = { page = radio.type.name }
                            )
                        }
                        if (opticalAsset != null) {
                            item(key = "overview-optical-oai") {
                                val shape = MaterialTheme.shapes.medium
                                Surface(
                                    Modifier.fillMaxWidth().clip(shape).clickable(onClickLabel = "Open Optical Intelligence") { page = "Optical" },
                                    shape = shape, tonalElevation = 1.dp
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                            itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Text("Optical Asset Intelligence", style = MaterialTheme.typography.titleMedium)
                                            TextButton(onClick = { page = "Optical" }) { Text("Open Optical") }
                                        }
                                        Text(
                                            "Offline Camera2 + ML Kit OCR + ZXing barcodes + LAN/Wi-Fi/BLE asset correlation (${opticalState.inventory.size} saved)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        if (rfBrain != null) {
                            item(key = "overview-tpu-brain") {
                                RfBrainCard(
                                    state = rfBrainState,
                                    onRunSelfTest = { rfBrain.runSelfTest() },
                                    onRelease = { rfBrain.release() },
                                    compact = true
                                )
                            }
                        }
                        item {
                            OutlinedButton(onClick = viewModel::refresh, enabled = !state.refreshing) { Text("Refresh capabilities") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadioDetails(radio: RadioCapability) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Hardware: ${radio.availability.label}", style = MaterialTheme.typography.titleMedium)
        Text("Permission: ${radio.permission.label}")
        Text("State: ${radio.state.label}")
        Text(radio.detail)
        radio.error?.let { DiagnosticNotice("STATE", it) }
        HorizontalDivider()
        Text("Source: ${radio.sourceApi}", style = MaterialTheme.typography.bodySmall)
        Text("State checked: ${timeLabel(radio.checkedAtEpochMillis)}", style = MaterialTheme.typography.bodySmall)
        Text("Last measurement: ${timeLabel(radio.lastMeasurementEpochMillis)}")
        Text(when (radio.type) {
            RadioType.BLUETOOTH -> "BLE discovery, advertisement history and authorized GATT interactions use public Android APIs. Raw HCI is outside scope."
            RadioType.WIFI -> "Surveying is subject to Android location requirements and scan throttling. Monitor mode and injection are unsupported."
            RadioType.CELLULAR -> "LTE/NR metrics and neighboring cells depend on public Android APIs, permissions and network reporting. Protected subscriber identifiers are excluded."
            RadioType.NFC -> "Foreground tag reading and explicit APDU commands require compatible authorized tags. Secure-element credential extraction is unsupported."
        })
    }
}

/** Time of day for today, short date and time otherwise. */
private fun shortTime(epochMillis: Long): String =
    if (DateUtils.isToday(epochMillis)) TimeFormats.time(epochMillis, DateFormat.SHORT)
    else TimeFormats.dateTime(epochMillis, DateFormat.SHORT, DateFormat.SHORT)

/**
 * B7: compact Overview card. The whole card opens the radio (click label "Open X"); "Open X" also stays a visible,
 * separate TextButton, which is its own click/merge boundary, so DIT's onNodeWithText("Open X") still finds one node.
 */
@Composable
private fun OverviewCard(radio: RadioCapability, status: RadioStatus, summary: String, open: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Surface(
        Modifier.fillMaxWidth().clip(shape).clickable(onClickLabel = "Open ${radio.type.title}", onClick = open),
        shape = shape, tonalElevation = 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    PulseIndicator(when (status) {
                        RadioStatus.COLLECTING -> PulseMode.COLLECTING
                        RadioStatus.READY -> PulseMode.IDLE
                        else -> PulseMode.INACTIVE
                    })
                    Text(radio.type.title, style = MaterialTheme.typography.titleMedium)
                    StatusChip(status)
                }
                TextButton(onClick = open) { Text("Open ${radio.type.title}") }
            }
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            radio.error?.let { DiagnosticNotice("STATE", it) }
        }
    }
}

@Composable
private fun StatusChip(status: RadioStatus) {
    val (container, content) = when (status.tone) {
        RadioStatus.Tone.GOOD -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        RadioStatus.Tone.ATTENTION -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        RadioStatus.Tone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            when {
                status == RadioStatus.COLLECTING -> Canvas(Modifier.size(8.dp)) { drawCircle(content) }
                status.tone == RadioStatus.Tone.GOOD -> Icon(AtlasIcons.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                status.tone == RadioStatus.Tone.ATTENTION -> Icon(AtlasIcons.Warning, contentDescription = null, modifier = Modifier.size(14.dp))
                else -> Unit
            }
            Text(status.label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun timeLabel(epochMillis: Long?): String = epochMillis?.let {
    TimeFormats.dateTime(it)
} ?: "None"

package dev.paulinotech.atlas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.paulinotech.atlas.ui.viz.BleRadar
import dev.paulinotech.atlas.ui.viz.BleOrientationGlobe
import dev.paulinotech.atlas.ui.viz.BleSignalLocator
import dev.paulinotech.atlas.ui.viz.RadarMath
import dev.paulinotech.atlas.ui.viz.Sparkline
import dev.paulinotech.atlas.ui.viz.ReplayChart
import dev.paulinotech.atlas.replay.ReplayState
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.bluetooth.*
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothOperationalMode
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialUiState
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialViewModel
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetUiState
import dev.paulinotech.atlas.model.RadioCapability
import dev.paulinotech.atlas.model.PermissionState
import dev.paulinotech.atlas.tpu.RfBrainResult
import dev.paulinotech.atlas.tpu.RfBrainUiState

fun LazyListScope.bluetoothContent(
    radio: RadioCapability,
    viewModel: BluetoothViewModel,
    state: BluetoothUiState,
    gatt: GattState,
    missingPermissions: List<String>,
    sessionNotice: String,
    unsaved: UnsavedCue,
    onSave: () -> Unit,
    requestPermissions: () -> Unit,
    requestStatePermission: () -> Unit,
    openSettings: () -> Unit,
    replay: ReplayState? = null,
    rfBrainState: RfBrainUiState? = null,
    onTpuSelfTest: (() -> Unit)? = null,
    onTpuRelease: (() -> Unit)? = null,
    deviceVisibleLimit: Int = 25,
    onDeviceVisibleLimitChange: (Int) -> Unit = {},
    historyVisibleLimit: Int = 25,
    onHistoryVisibleLimitChange: (Int) -> Unit = {},
    spatialVm: BluetoothSpatialViewModel? = null,
    spatialState: BluetoothSpatialUiState? = null,
    opticalState: OpticalAssetUiState? = null,
    onOpenOpticalScreen: () -> Unit = {},
    rangingPermissionGranted: Boolean = false,
    onRequestRangingPermission: () -> Unit = {}
) {
    if (spatialVm != null && spatialState != null) {
        bluetoothSpatialModeBar(spatialVm, spatialState)
        if (spatialState.mode != BluetoothOperationalMode.DISCOVERY) {
            bluetoothSpatialModeContent(
                spatialVm = spatialVm,
                spatialState = spatialState,
                opticalState = opticalState,
                onOpenOpticalScreen = onOpenOpticalScreen,
                onRequestRangingPermission = onRequestRangingPermission,
                rangingPermissionGranted = rangingPermissionGranted
            )
            return
        }
    }
    val permissionsGranted = missingPermissions.isEmpty()
    // B1: control first (fixes "Start BLE scan" sitting below the first screen), then access, results, caveats.
    radioControlItem(state.scanning) {
        RadioControlCard(
            active = state.scanning, activity = "Scanning",
            startedAtMillis = state.sessionStartedAtMillis, limitMillis = state.sessionLimitMillis,
            counts = "${state.devices.size} devices · ${state.receivedCount} observations",
            notice = sessionNotice,
            unsaved = unsaved, onSave = onSave,
            summary = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Hardware: ${radio.availability.label}", style = MaterialTheme.typography.titleMedium)
                    Text("State: ${radio.state.label}", style = MaterialTheme.typography.titleMedium)
                }
            }
        ) {
            BleControls(state, viewModel, permissionsGranted)
            StatusText(state.status)
            state.error?.let { DiagnosticNotice("BLE", it) }
            WhatIsThisButton(AtlasToolGuide.BLE_SCANNER)
        }
    }
    item(key = "ble-access") {
            val missingLabels = buildList {
                if (missingPermissions.any { it.contains("BLUETOOTH_") }) add("Nearby devices")
                if (missingPermissions.any { it.endsWith("_LOCATION") }) add("Precise location")
            }
            val permissionLine = "Survey permissions: ${if (missingLabels.isEmpty()) "Granted" else "Needed: ${missingLabels.joinToString()}"}"
            if (permissionsGranted && radio.permission != PermissionState.REQUIRED) {
                AccessGrantedRow(permissionLine) {
                    TextButton(onClick = requestPermissions) { Text("Review BLE permissions") }
                }
            } else {
                SectionCard {
                    Text(permissionLine, style = MaterialTheme.typography.titleSmall)
                    if (radio.permission == PermissionState.REQUIRED) {
                        Button(onClick = requestStatePermission) { Text("Check Bluetooth state") }
                    }
                    ExpandableNotice(BLE_RATIONALE_SUMMARY, BLE_RATIONALE, showFull = missingPermissions.isNotEmpty())
                    OutlinedButton(onClick = requestPermissions) { Text("Review BLE permissions") }
                    TextButton(onClick = openSettings) { Text("App permission settings") }
                    if (missingPermissions.isNotEmpty()) PermissionGuidance()
                }
            }
    }
    item(key = "ble-results") {
        val env = remember(state.history) { BleProtocolDecoder.assessEnvironment(state.history) }
        ItemColumn {
            SectionTitle("BLE collection")
            Text("${state.devices.size} discovered addresses · ${state.receivedCount} received observations · ${state.history.size} retained history entries")
            if (env.uniqueAddresses > 0) {
                val floodNote = if (env.burstWarning) " · BURST / SPAM ACTIVITY DETECTED" else ""
                Text(
                    "Rate: ${"%.1f".format(env.packetsPerSecond)} pkt/s · Unnamed ${(env.unnamedRatio * 100).toInt()}%" +
                        (env.dominantCompanyName?.let { " · Top vendor: $it" } ?: "") + floodNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (env.burstWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ClearHistoryControl("Clear BLE history", state.history.isNotEmpty(), state.scanning, unsaved, viewModel::clearHistory)
        }
    }
    if (state.devices.isNotEmpty() && replay == null) {
        item(key = "ble-defense-watch") {
            BleDefenseAuditCard(state.devices)
        }
    }
    if (rfBrainState != null && onTpuSelfTest != null && onTpuRelease != null) {
        item(key = "ble-tpu-brain") {
            RfBrainCard(rfBrainState, onRunSelfTest = onTpuSelfTest, onRelease = onTpuRelease, compact = false)
        }
    }
    item(key = "ble-orientation-globe") {
        BleOrientationGlobe(state.history, state.scanning, state.selectedAddress, state.sessionStartedAtMillis, viewModel::select)
    }
    item {
        ItemColumn {
            SectionTitle("GATT: ${gatt.status}")
            gatt.address?.let { Text("Selected connection: $it") }
            gatt.error?.let { DiagnosticNotice("GATT", it) }
            if (gatt.address != null) OutlinedButton(onClick = viewModel.gatt::disconnect) { Text("Disconnect GATT") }
            ExpandableNotice("Connect only to a device you own or are authorized to inspect.",
                "Connect only to a device you own or are authorized to inspect. No app-driven pairing, writes to characteristic values or automatic reconnection. Protected reads may require Android authorization.")
            Pairs {
                gatt.serviceUuids.forEach { Text("Service: ${GattProfileDecoder.serviceName(it)}", style = MaterialTheme.typography.bodySmall) }
            }
            if (gatt.truncated) Explanation("Service/characteristic list capped at 128 services / 512 characteristics.")
            WhatIsThisButton(AtlasToolGuide.BLE_GATT_PRO)
        }
    }
    items(gatt.characteristics, key = { "gatt-${it.key}" }) { characteristic ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(GattProfileDecoder.characteristicName(characteristic.uuid), style = MaterialTheme.typography.titleSmall)
            Text("Service: ${GattProfileDecoder.serviceName(characteristic.serviceUuid)}", style = MaterialTheme.typography.bodySmall)
            Text("Read ${characteristic.readable} · Notify ${characteristic.notifiable} · Indicate ${characteristic.indicatable}")
            if (characteristic.readable) OutlinedButton(
                onClick = { viewModel.gatt.read(characteristic.key) }, enabled = gatt.ready && !gatt.busy
            ) { Text("Read characteristic") }
            if (characteristic.notifiable || characteristic.indicatable) {
                val enabled = characteristic.key in gatt.subscribed
                OutlinedButton(onClick = { viewModel.gatt.notifications(characteristic.key, !enabled) },
                    enabled = gatt.ready && !gatt.busy) { Text(if (enabled) "Disable notifications" else "Enable notifications") }
            }
            gatt.values.firstOrNull { it.key == characteristic.key }?.let {
                val decoded = GattProfileDecoder.decodeHexPayload(characteristic.uuid, it.hex)
                Text("Decoded: $decoded", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("${it.kind} at ${time(it.timestampMillis)}: ${it.hex.ifEmpty { "(empty value)" }}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    // Signal isolation banner when a BLE device is selected: removes all other signals from radar & list.
    val isolatedBle = state.selectedAddress?.let { addr -> state.devices.firstOrNull { it.latest.address == addr } }
    if (isolatedBle != null) {
        item(key = "ble-isolation-banner") {
            val label = isolatedBle.latest.advertisement.name?.takeIf { it.isNotBlank() }
                ?: BleProtocolDecoder.decode(isolatedBle.latest).vendorName?.let { "$it (${isolatedBle.latest.address})" }
                ?: isolatedBle.latest.address
            val hiddenCount = (state.devices.size - 1).coerceAtLeast(0)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.medium
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ISOLATED BLE SIGNATURE", style = MaterialTheme.typography.labelLarge)
                    Text("Focusing on $label · $hiddenCount other BLE signal(s) hidden from radar & list.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { viewModel.select(null) }) {
                        Text("Clear isolation · Show all (${state.devices.size})")
                    }
                }
            }
        }
    }
    // V2: radar above the device list; when a target is selected, isolate ONLY its dot to remove noise.
    item(key = "ble-radar") {
        if (replay != null) {
            // V5: saved data only, no sweep (nothing is scanning); the device list below stays live.
            ReplayChart(replay, "Bluetooth radar", { it.hasBle }) { frame -> BleRadar(frame.ble, false, null, {}, replay = true) }
        } else {
            val radarDevices = if (isolatedBle != null) listOf(isolatedBle) else state.devices
            val dots = remember(radarDevices) { RadarMath.dots(radarDevices) }
            BleRadar(dots, state.scanning, state.selectedAddress, onSelect = { viewModel.select(it.address) })
        }
    }
    item(key = "ble-signal-locator") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BleSignalLocator(state.history, state.selectedAddress, state.scanning, state.sessionStartedAtMillis,
                permissionsGranted, state.error, onStart = {
                    viewModel.configure(BleScanConfig(BleScanMode.LOW_LATENCY, 20))
                    viewModel.start()
                }, onStop = { viewModel.stop("Stopped BLE search") })
            WhatIsThisButton(AtlasToolGuide.BLE_ORIENTATION_LOCATOR)
        }
    }
    item {
        ItemColumn {
            SectionTitle("Nearby BLE observations")
            Text("Sort observed addresses; RSSI is signal strength, not distance.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BleDeviceSort.entries.forEach { sort ->
                    FilterChip(selected = state.sort == sort, leadingIcon = chipCheck(state.sort == sort),
                        onClick = { viewModel.sortBy(sort) }, label = { Text(sort.label) })
                }
            }
        }
    }
    if (state.devices.isEmpty()) item { Explanation("No BLE devices observed. Start a bounded scan; an empty scan is a valid outcome.") }
    val sparklines = RadarMath.sparklines(state.history)
    val sortedDevices = if (isolatedBle != null) listOf(isolatedBle) else state.sort.order(state.devices)
    val visibleDevices = sortedDevices.take(deviceVisibleLimit.coerceAtLeast(25))
    if (sortedDevices.isNotEmpty()) {
        item(key = "ble-device-count") {
            Text(
                if (isolatedBle != null) "Isolated 1 of ${state.devices.size} BLE devices"
                else "Showing ${visibleDevices.size} of ${sortedDevices.size} BLE devices",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    items(visibleDevices, key = { "device-${it.latest.address}" }) { device ->
        DeviceRow(device, sparklines[device.latest.address].orEmpty(), state.selectedAddress == device.latest.address,
            rfBrainState?.deviceResults?.get(device.latest.address),
            { viewModel.select(if (state.selectedAddress == device.latest.address) null else device.latest.address) },
            { viewModel.connect(device.latest.address) }, { viewModel.select(device.latest.address) })
    }
    if (sortedDevices.size > visibleDevices.size) {
        item(key = "ble-devices-more") {
            val remaining = sortedDevices.size - visibleDevices.size
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onDeviceVisibleLimitChange(visibleDevices.size + 25) }) {
                    Text("More BLE devices (+${minOf(25, remaining)})")
                }
                OutlinedButton(onClick = { onDeviceVisibleLimitChange(sortedDevices.size) }) {
                    Text("Show all (${sortedDevices.size})")
                }
            }
        }
    } else if (sortedDevices.size > 25) {
        item(key = "ble-devices-less") {
            TextButton(onClick = { onDeviceVisibleLimitChange(25) }) { Text("Show fewer BLE devices") }
        }
    }
    if (state.selectedAddress != null) {
        val selectedHistory = state.history.filter { it.address == state.selectedAddress }
        val visibleHistory = selectedHistory.take(historyVisibleLimit.coerceAtLeast(25))
        item { SectionTitle("Selected address history (${visibleHistory.size} of ${selectedHistory.size})") }
        items(visibleHistory, key = { "event-${it.eventId}" }) {
            Text("${time(it.observedAtMillis)} · ${it.rssiDbm?.let { rssi -> "$rssi dBm" } ?: "RSSI unavailable"} · source ${it.sourceElapsedNanos ?: "unavailable"} ns",
                style = MaterialTheme.typography.bodySmall)
        }
        if (selectedHistory.size > visibleHistory.size) {
            item(key = "ble-history-more") {
                val rem = selectedHistory.size - visibleHistory.size
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onHistoryVisibleLimitChange(visibleHistory.size + 25) }) {
                        Text("More history (+${minOf(25, rem)})")
                    }
                    TextButton(onClick = { onHistoryVisibleLimitChange(selectedHistory.size) }) {
                        Text("Show all (${selectedHistory.size})")
                    }
                }
            }
        } else if (selectedHistory.size > 25) {
            item(key = "ble-history-less") {
                TextButton(onClick = { onHistoryVisibleLimitChange(25) }) { Text("Show fewer history entries") }
            }
        }
    }
    aboutCollection("ble-about", buildList {
        if (permissionsGranted && radio.permission != PermissionState.REQUIRED) add(BLE_RATIONALE)
        add("No automatic restart. 10-second restart cooldown; Android may impose further limits. Addresses can rotate. This is not lossless packet capture.")
    })
}

private const val BLE_RATIONALE_SUMMARY = "Scanning needs Nearby devices and precise location."
private const val BLE_RATIONALE = "RF surveying uses Nearby devices and precise location. Granting permission does not start collection."

@Composable
private fun BleControls(state: BluetoothUiState, viewModel: BluetoothViewModel, permissionsGranted: Boolean) {
    if (state.scanning) {
        Button(onClick = { viewModel.stop() }) { Text("Stop BLE scan") }
        // Configuration collapses to one line while a scan runs; chips return when idle.
        Text("${state.config.seconds} s · ${state.config.mode.label}", style = MaterialTheme.typography.bodySmall)
    } else {
        Button(onClick = viewModel::start, enabled = permissionsGranted) { Text("Start BLE scan") }
        if (!permissionsGranted) Explanation("Grant survey permissions under Access to start.")
        // B1: one wrapping row instead of three stacked chips, so Start stays on the first screen.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(10, 20, 30).forEach { seconds ->
                FilterChip(selected = state.config.seconds == seconds, leadingIcon = chipCheck(state.config.seconds == seconds),
                    onClick = { viewModel.configure(state.config.copy(seconds = seconds)) }, label = { Text("${seconds}s") })
            }
            BleScanMode.entries.forEach { mode ->
                FilterChip(selected = state.config.mode == mode, leadingIcon = chipCheck(state.config.mode == mode),
                    onClick = { viewModel.configure(state.config.copy(mode = mode)) }, label = { Text(mode.label) })
            }
        }
    }
}

@Composable
private fun DeviceRow(device: BleDeviceHistory, spark: List<Int>, expanded: Boolean, tpuResult: RfBrainResult?,
                      select: () -> Unit, connect: () -> Unit, locate: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val event = device.latest
    val decoded = remember(event.eventId) { BleProtocolDecoder.decode(event) }
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(event.advertisement.name?.takeIf { it.isNotBlank() } ?: decoded.vendorName?.let { "$it BLE device" } ?: "Unnamed BLE device",
                style = MaterialTheme.typography.titleMedium)
            Text("${event.address} · ${decoded.summary}", style = MaterialTheme.typography.bodySmall)
            if (tpuResult != null) {
                Text(
                    "TPU: ${tpuResult.topArchetype} (${(tpuResult.topConfidence * 100).toInt()}%) · " +
                        "denoised ${tpuResult.denoisedRssiDbm} dBm (${"%.2f".format(tpuResult.latencyMs)} ms)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (decoded.details.isNotEmpty()) {
                Text(decoded.details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlipperSignature.assess(device)?.let { match ->
                Text(match.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.tertiary)
                Text(match.evidence.joinToString(" · ") + ". Advertisements can be spoofed; this does not identify or locate a device.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${event.rssiDbm?.let { "$it dBm" } ?: "RSSI unavailable"} · ${device.receivedCount} observations")
                Sparkline(spark)
            }
            Text("First: ${time(device.firstSeenMillis)} · Last: ${time(event.observedAtMillis)}", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = select) { Text(if (expanded) "Show all BLE devices" else "Isolate signal") }
                if (!expanded) TextButton(onClick = locate) { Text("Focus in 3D view") }
            }
            if (expanded) {
                Text("Source elapsed time: ${event.sourceElapsedNanos ?: "unavailable"} ns")
                Text("Age at arrival: ${event.ageMillis(event.receivedElapsedNanos)?.let { "${it}ms" } ?: "unavailable"}. Retained snapshot; not a live current signal.")
                Text("Connectable: ${event.connectable}")
                Text("Advertised services: ${event.advertisement.serviceUuids.joinToString { BleProtocolDecoder.uuidLabel(it) }.ifEmpty { "None reported" }}")
                event.advertisement.manufacturerData.forEach { mfg ->
                    val co = BleProtocolDecoder.companyName(mfg.companyId)?.let { " ($it)" } ?: ""
                    Text("Manufacturer 0x${mfg.companyId.toString(16).padStart(4, '0')}$co: ${mfg.payloadHex}")
                }
                Text("Advertised Tx power: ${event.advertisement.txPowerDbm?.let { "$it dBm" } ?: "Not reported"}")
                Text("Scan-result Tx power: ${event.resultTxPowerDbm?.let { "$it dBm" } ?: "Not reported"}; " +
                    "primary PHY code: ${event.primaryPhy ?: "unavailable"}; advertising SID: ${event.advertisingSid ?: "unavailable"}")
                Text("Phone orientation: ${event.phoneOrientation?.let { orientation ->
                    event.sourceElapsedNanos?.let { source -> "paired ${((source - orientation.elapsedNanos) / 1_000_000).coerceAtLeast(0)} ms before RF timestamp" }
                } ?: "unpaired"}; callback ordinal: ${event.scanSequence ?: "unavailable"}")
                if (event.advertisement.malformed) Text("Malformed or incomplete AD field detected.")
                if (event.advertisement.truncated) Text("Advertisement truncated by source or size cap.")
                Text("Raw advertisement: ${event.advertisement.rawHex.ifEmpty { "Not supplied" }}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { confirm = true }, enabled = event.connectable) { Text("Connect to authorized device") }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Authorize GATT connection") },
        text = { Text("Connect to ${event.address}? Continue only if you own this peripheral or have permission to inspect it. Service discovery begins after connection; reads and notification subscriptions require further actions.") },
        confirmButton = { TextButton(onClick = { confirm = false; connect() }) { Text("I have permission — connect") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

private fun time(millis: Long): String = TimeFormats.dateTime(millis)

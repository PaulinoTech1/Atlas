package dev.paulinotech.atlas.ui

import android.app.Activity
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceSort
import dev.paulinotech.atlas.acquisition.bluetooth.BluetoothUiState
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetUiState
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetViewModel
import dev.paulinotech.atlas.acquisition.optical.OpticalOperationalView
import dev.paulinotech.atlas.acquisition.optical.OpticalSecurityPolicy
import dev.paulinotech.atlas.acquisition.optical.OpticalTelemetry
import dev.paulinotech.atlas.acquisition.optical.model.AssociationState
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.ProvenanceState
import dev.paulinotech.atlas.security.AtlasBiometricGate
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Atlas Optical Asset Intelligence (OAI) — 5-view operational interface:
 * 1. Live Identification  2. Label Inspection  3. Network Correlation
 * 4. Asset Inventory      5. Performance Diagnostics
 *
 * Uses redundant text + 3-letter code badges (colorblind-accessible; never red/green alone),
 * ref-counted FLAG_SECURE when sensitive credentials/identifiers are revealed, and fresh biometric
 * authentication before unredacted inventory export.
 */
fun LazyListScope.opticalIntelligenceContent(
    viewModel: OpticalAssetViewModel,
    state: OpticalAssetUiState,
    bleState: BluetoothUiState,
    blePermissionsMissing: List<String>,
    cameraPermissionGranted: Boolean,
    onRequestCameraPermission: () -> Unit,
    onRequestBlePermissions: () -> Unit,
    onStartLiveCamera: () -> Unit,
    onStopLiveCamera: () -> Unit,
    onStartBleOverlay: () -> Unit,
    onRefreshDigitalPool: () -> Unit,
    externalDisplays: List<String> = emptyList()
) {
    // Ref-counted FLAG_SECURE whenever sensitive optical credentials/identifiers are present or revealed
    item(key = "oai-window-guard") {
        val ctx = LocalContext.current
        val protect = OpticalSecurityPolicy.shouldProtectWindow(
            state.latestObservation?.identifiers.orEmpty(),
            state.revealSensitiveIdentifiers
        )
        DisposableEffect(protect) {
            val win = (ctx as? Activity)?.window
            AtlasSecurityGuards.setSecureWindowToken(win, "oai-sensitive", protect)
            onDispose { AtlasSecurityGuards.setSecureWindowToken(win, "oai-sensitive", false) }
        }
    }

    item(key = "oai-header") {
        SectionCard {
            SectionTitle("Optical Asset Intelligence (OAI)")
            Text(
                "Offline rear-camera acquisition, ML Kit Latin OCR, ZXing barcodes, physical-to-digital correlation & Titan M2 ATLS1 encrypted inventory.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OpticalOperationalView.entries.forEach { v ->
                    FilterChip(
                        selected = state.activeView == v,
                        leadingIcon = chipCheck(state.activeView == v),
                        onClick = { viewModel.selectView(v) },
                        label = { Text(v.label) }
                    )
                }
            }
            StatusText(state.cameraStatus)
            state.cameraError?.let { DiagnosticNotice("CAMERA", it) }
            state.storageError?.let { DiagnosticNotice("STORAGE", it) }
            state.notice?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    when (state.activeView) {
        OpticalOperationalView.LIVE -> liveIdentificationView(
            viewModel, state, bleState, blePermissionsMissing, cameraPermissionGranted,
            onRequestCameraPermission, onRequestBlePermissions, onStartLiveCamera,
            onStopLiveCamera, onStartBleOverlay, externalDisplays
        )
        OpticalOperationalView.LABEL -> labelInspectionView(viewModel, state, externalDisplays)
        OpticalOperationalView.CORRELATION -> networkCorrelationView(viewModel, state, onRefreshDigitalPool)
        OpticalOperationalView.INVENTORY -> assetInventoryView(viewModel, state)
        OpticalOperationalView.DIAGNOSTICS -> performanceDiagnosticsView(viewModel, state)
    }
}

private fun LazyListScope.liveIdentificationView(
    viewModel: OpticalAssetViewModel,
    state: OpticalAssetUiState,
    bleState: BluetoothUiState,
    blePermissionsMissing: List<String>,
    cameraPermissionGranted: Boolean,
    onRequestCameraPermission: () -> Unit,
    onRequestBlePermissions: () -> Unit,
    onStartLiveCamera: () -> Unit,
    onStopLiveCamera: () -> Unit,
    onStartBleOverlay: () -> Unit,
    externalDisplays: List<String>
) {
    item(key = "oai-live-controls") {
        SectionCard {
            SectionTitle("1. Live Identification")
            if (!cameraPermissionGranted) {
                Explanation("Grant Camera permission to run live offline rear-camera acquisition (zero saved photos by default). You can also test full OAI correlation offline using deterministic Replay fixtures below.")
                Button(onClick = onRequestCameraPermission) { Text("Grant Camera permission") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!state.cameraActive) {
                    Button(onClick = onStartLiveCamera, enabled = cameraPermissionGranted) {
                        Text(if (blePermissionsMissing.isEmpty()) "Start Camera + BLE Overlay" else "Start Live Camera")
                    }
                } else {
                    OutlinedButton(onClick = onStopLiveCamera) {
                        Text("Stop Camera + BLE")
                    }
                }
                OutlinedButton(onClick = { viewModel.captureRectifiedLabelPreview() }, enabled = state.cameraActive) {
                    Text("Capture Label ROI")
                }
                OutlinedButton(onClick = { viewModel.saveActiveDraftToInventory() }, enabled = state.activePhysicalDraft != null) {
                    Text("Save Asset")
                }
            }
            if (state.cameraActive && blePermissionsMissing.isNotEmpty()) {
                Text("Nearby devices and location permissions are needed for the Bluetooth overlay.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onRequestBlePermissions) { Text("Grant BLE permissions") }
            } else if (state.cameraActive && !bleState.scanning) {
                OutlinedButton(onClick = onStartBleOverlay) { Text("Start Bluetooth overlay") }
            }
            if (state.cameraActive) {
                StatusText(bleState.status)
                bleState.error?.let { DiagnosticNotice("BLE", it) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = state.torchEnabled, onClick = { viewModel.toggleTorch() }, label = { Text("Torch") })
                FilterChip(
                    selected = state.macroEnabled,
                    enabled = state.capabilities.macroSupported,
                    onClick = { viewModel.toggleMacro() },
                    label = { Text(if (state.capabilities.macroSupported) "Macro AF" else "Macro N/A") }
                )
                OutlinedButton(onClick = { viewModel.adjustExposure(-1) }) { Text("EV -") }
                OutlinedButton(onClick = { viewModel.adjustExposure(+1) }) { Text("EV + (${state.exposureComp})") }
            }
            Text(
                "Backend: ${state.metrics.activeBackend} · AF: ${state.afState} · Model: ${state.metrics.modelVersion}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    item(key = "oai-live-preview") {
        SectionCard {
            val nowNanos by produceState(SystemClock.elapsedRealtimeNanos(), state.cameraActive, bleState.scanning) {
                while (state.cameraActive && bleState.scanning) {
                    value = SystemClock.elapsedRealtimeNanos()
                    delay(1000)
                }
            }
            val recentSignals = if (state.cameraActive && bleState.scanning) {
                BleDeviceSort.STRONGEST.order(bleState.devices.filter {
                    val age = nowNanos - it.latest.receivedElapsedNanos
                    age in 0L..5_000_000_000L
                }).take(3)
            } else emptyList()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .background(Color(0xFF101318))
                    .pointerInput(state.cameraActive) {
                        detectTapGestures { offset ->
                            if (state.cameraActive && size.width > 0 && size.height > 0) {
                                viewModel.tapToFocus(offset.x / size.width, offset.y / size.height)
                            }
                        }
                    }
            ) {
                if (state.cameraActive) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        val resolution = state.capabilities.selectedAnalysisResolution.split('x')
                                        st.setDefaultBufferSize(
                                            resolution.getOrNull(0)?.toIntOrNull() ?: 1280,
                                            resolution.getOrNull(1)?.toIntOrNull() ?: 720
                                        )
                                        viewModel.attachPreviewSurface(Surface(st))
                                    }
                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                        viewModel.attachPreviewSurface(null)
                                        return true
                                    }
                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                                }
                            }
                        }
                    )
                } else {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            if (state.activeReplayFixtureId != null) "REPLAY MODE: ${state.activeReplayFixtureId}" else "CAMERA PREVIEW IDLE",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFFB8C4D4)
                        )
                        Text(
                            "Tap preview when active to trigger tap-to-focus on equipment label.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF8896A8)
                        )
                    }
                }
                // Overlay ROI box + detected identifier bounding boxes (colorblind-safe cyan/amber stroke + text)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val roi = state.roiBox
                    drawRect(
                        color = Color(0xFF4FC3F7),
                        topLeft = Offset(roi.left * size.width, roi.top * size.height),
                        size = Size(roi.width * size.width, roi.height * size.height),
                        style = Stroke(width = 3f)
                    )
                    state.latestObservation?.identifiers?.forEach { id ->
                        val b = id.boundingBox ?: return@forEach
                        drawRect(
                            color = if (id.containsSensitiveSecret) Color(0xFFFFB74D) else Color(0xFF81D4FA),
                            topLeft = Offset(b.left * size.width, b.top * size.height),
                            size = Size(b.width * size.width, b.height * size.height),
                            style = Stroke(width = 2f)
                        )
                    }
                }
                if (state.cameraActive) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp),
                        color = Color.Black.copy(alpha = 0.78f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Nearby Bluetooth • RSSI only, no direction",
                                color = Color.White, style = MaterialTheme.typography.labelSmall)
                            if (!bleState.scanning) {
                                Text("BLE overlay off", color = Color.White, style = MaterialTheme.typography.bodySmall)
                            } else if (recentSignals.isEmpty()) {
                                Text("Scanning • no signals in the last 5 s", color = Color.White,
                                    style = MaterialTheme.typography.bodySmall)
                            } else recentSignals.forEach { device ->
                                val latest = device.latest
                                val label = latest.advertisement.name?.takeIf(String::isNotBlank)?.take(22)
                                    ?: latest.address
                                val ageSeconds = ((nowNanos - latest.receivedElapsedNanos) / 1_000_000_000L)
                                    .coerceAtLeast(0L)
                                Text("$label  ${latest.rssiDbm?.let { "$it dBm" } ?: "RSSI unavailable"}  ${ageSeconds}s ago",
                                    color = Color.White, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            val obs = state.latestObservation
            if (obs != null) {
                Text(
                    "Frame quality: ${(obs.quality.qualityScore * 100).roundToInt()}% · ${obs.quality.qualityNote}",
                    style = MaterialTheme.typography.bodySmall
                )
                obs.detections.forEach { det ->
                    Text(
                        "[${det.provenance.label.uppercase()}] ${det.category.displayName} (${(det.classificationConfidence * 100).roundToInt()}% cue conf)",
                        style = MaterialTheme.typography.titleSmall
                    )
                    if (det.evidenceSummary.isNotBlank()) {
                        Text(det.evidenceSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (obs.identifiers.isNotEmpty()) {
                    HorizontalDivider()
                    val hasSecrets = obs.identifiers.any { it.containsSensitiveSecret }
                    if (hasSecrets) {
                        OutlinedButton(onClick = { viewModel.setRevealSensitive(!state.revealSensitiveIdentifiers, externalDisplays) }) {
                            Text(if (state.revealSensitiveIdentifiers) "Mask Sensitive QR/Secrets" else "Reveal Masked Secret (FLAG_SECURE)")
                        }
                    }
                    obs.identifiers.forEach { id ->
                        val valueText = if (id.containsSensitiveSecret && !state.revealSensitiveIdentifiers) id.displayValue else id.normalizedValue
                        Text(
                            "${id.kind.displayName}: $valueText  [OCR ${(id.ocrConfidence * 100).roundToInt()}% · Val ${(id.validationConfidence * 100).roundToInt()}%]",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }

    item(key = "oai-live-replay") {
        SectionCard {
            SectionTitle("Deterministic Offline Replay Fixtures")
            Text(
                "Test OCR parsing, classification, secret masking, conflict detection & correlation deterministically without a physical camera or live LAN.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val fixtures = remember { OpticalTelemetry.builtInFixtures() }
            fixtures.forEach { f ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(f.title, style = MaterialTheme.typography.labelLarge)
                        Text(f.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { viewModel.loadReplayFixture(f.id) }) { Text("Load") }
                }
            }
        }
    }
}

private fun LazyListScope.labelInspectionView(
    viewModel: OpticalAssetViewModel,
    state: OpticalAssetUiState,
    externalDisplays: List<String>
) {
    item(key = "oai-label-preview") {
        SectionCard {
            SectionTitle("2. Label Inspection & Manual Correction")
            val bmp = state.inspectedLabelBitmap
            if (bmp != null) {
                Text("Rectified ROI Preview (Volatile RAM only — never written to disk)", style = MaterialTheme.typography.labelMedium)
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Perspective-corrected equipment label preview",
                    modifier = Modifier.fillMaxWidth().height(160.dp)
                )
            } else {
                Explanation("Tap 'Capture Label ROI' during Live Camera acquisition to rectify an oblique equipment label, or edit the active draft identifiers below.")
            }

            val ids = state.latestObservation?.identifiers.orEmpty()
            if (ids.isNotEmpty()) {
                HorizontalDivider()
                Text("Extracted Identifiers (OCR Confidence ≠ Identifier Validity)", style = MaterialTheme.typography.titleSmall)
                if (ids.any { it.containsSensitiveSecret }) {
                    OutlinedButton(onClick = { viewModel.setRevealSensitive(!state.revealSensitiveIdentifiers, externalDisplays) }) {
                        Text(if (state.revealSensitiveIdentifiers) "Mask Sensitive Payloads" else "Reveal Sensitive Payloads (FLAG_SECURE)")
                    }
                }
                ids.forEach { id ->
                    val shown = if (id.containsSensitiveSecret && !state.revealSensitiveIdentifiers) id.displayValue else id.normalizedValue
                    Text("${id.kind.displayName}: $shown", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Source: ${id.source.label} · OCR ${(id.ocrConfidence * 100).roundToInt()}% · Syntax ${if (id.syntaxValid) "VALID" else "INVALID"} · Val ${(id.validationConfidence * 100).roundToInt()}% · ${id.validationNote}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    item(key = "oai-label-editor") {
        val draft = state.activePhysicalDraft
        var selectedCategory by remember(draft?.atlasAssetId, draft?.category) { mutableStateOf(draft?.category ?: HardwareCategory.UNKNOWN) }
        var manufacturer by remember(draft?.atlasAssetId, draft?.manufacturer) { mutableStateOf(draft?.manufacturer.orEmpty()) }
        var model by remember(draft?.atlasAssetId, draft?.model) { mutableStateOf(draft?.model.orEmpty()) }
        var serial by remember(draft?.atlasAssetId, draft?.serialNumber) { mutableStateOf(draft?.serialNumber.orEmpty()) }
        var mac by remember(draft?.atlasAssetId, draft?.physicalMacs) { mutableStateOf(draft?.physicalMacs?.firstOrNull().orEmpty()) }
        var hostname by remember(draft?.atlasAssetId, draft?.observedHostnames) { mutableStateOf(draft?.observedHostnames?.firstOrNull().orEmpty()) }
        var assetTag by remember(draft?.atlasAssetId, draft?.assetTag) { mutableStateOf(draft?.assetTag.orEmpty()) }
        var notes by remember(draft?.atlasAssetId, draft?.operatorNotes) { mutableStateOf(draft?.operatorNotes.orEmpty()) }

        SectionCard {
            SectionTitle("Operator Identifier Verification / Override")
            Text("Category (select to override inferred class):", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HardwareCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat.shortTag) }
                    )
                }
            }
            OutlinedTextField(value = manufacturer, onValueChange = { manufacturer = it.take(64) }, label = { Text("Manufacturer") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = model, onValueChange = { model = it.take(64) }, label = { Text("Model Number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = mac, onValueChange = { mac = it.take(24) }, label = { Text("Physical MAC (AA:BB:CC:DD:EE:FF)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = serial, onValueChange = { serial = it.take(40) }, label = { Text("Serial Number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = hostname, onValueChange = { hostname = it.take(64) }, label = { Text("Hostname") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = assetTag, onValueChange = { assetTag = it.take(32) }, label = { Text("Asset Tag") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = notes, onValueChange = { notes = it.take(400) }, label = { Text("Operator Notes") }, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    viewModel.applyManualCorrection(selectedCategory, manufacturer, model, serial, mac, hostname, assetTag, notes)
                }) { Text("Apply Verification") }
                OutlinedButton(onClick = { viewModel.saveActiveDraftToInventory() }) { Text("Save Encrypted Record") }
            }
        }
    }
}

private fun LazyListScope.networkCorrelationView(
    viewModel: OpticalAssetViewModel,
    state: OpticalAssetUiState,
    onRefreshDigitalPool: () -> Unit
) {
    item(key = "oai-corr-header") {
        SectionCard {
            SectionTitle("3. Physical-to-Digital Network Correlation")
            Text(
                "Scores are uncalibrated interpretable evidence scores (not probabilities). Android restricts /proc/net/arp on API 30+, so LAN peer MACs are explicitly marked unavailable unless observed via Wi-Fi BSSID, BLE, or authorized inventory.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRefreshDigitalPool) { Text("Sync Atlas Digital Observations (${state.digitalCandidates.size})") }
                OutlinedButton(onClick = { viewModel.saveActiveDraftToInventory() }, enabled = state.activePhysicalDraft != null) {
                    Text("Save Physical Asset")
                }
            }
            val draft = state.activePhysicalDraft
            if (draft != null) {
                Text(
                    "Active Physical Draft: [${draft.categoryProvenance.label}] ${draft.category.displayName}" +
                        (draft.manufacturer?.let { " · $it" } ?: "") +
                        (draft.model?.let { " $it" } ?: "") +
                        (draft.physicalMacs.firstOrNull()?.let { " · MAC $it" } ?: ""),
                    style = MaterialTheme.typography.titleSmall
                )
            } else {
                Explanation("Acquire an equipment label, load a Replay fixture, or enter identifiers in Label Inspection to correlate against discovered network assets.")
            }
        }
    }

    if (state.associations.isEmpty()) {
        item(key = "oai-corr-empty") {
            Explanation("No candidate digital observations available yet. Run Wi-Fi / LAN Discovery, NetOps mDNS/SSDP, or BLE scan — or load a deterministic Replay fixture.")
        }
    } else {
        items(state.associations.take(25), key = { it.associationId }) { assoc ->
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("[${assoc.state.badgeCode}] ${assoc.digitalDisplayName}", style = MaterialTheme.typography.titleSmall)
                        Text(assoc.digitalSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                        Text(
                            "Score ${(assoc.evidenceScore * 100).roundToInt()}/100",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Text("Status: ${assoc.state.label}", style = MaterialTheme.typography.labelLarge)
                Text(
                    "Separate metrics: Optical ${(assoc.opticalClassificationConfidence * 100).roundToInt()}% · OCR ${(assoc.ocrConfidence * 100).roundToInt()}% · ID Val ${(assoc.identifierValidationConfidence * 100).roundToInt()}% · Net Rel ${(assoc.networkDiscoveryReliability * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(assoc.explanation, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.setAssociationDecision(assoc, confirm = true) },
                        enabled = assoc.state != AssociationState.OPERATOR_CONFIRMED
                    ) { Text("Confirm Association") }
                    OutlinedButton(onClick = { viewModel.setAssociationDecision(assoc, confirm = false) }) {
                        Text("Reject")
                    }
                }
            }
        }
    }
}

private fun LazyListScope.assetInventoryView(
    viewModel: OpticalAssetViewModel,
    state: OpticalAssetUiState
) {
    item(key = "oai-inv-controls") {
        val ctx = LocalContext.current
        SectionCard {
            SectionTitle("4. Encrypted Asset Inventory (${state.inventory.size})")
            Text(
                "Stored exclusively in Titan M2 StrongBox/TEE AES-256-GCM envelope (atlas_oai_inventory.atls1). Zero cloud sync; fail-closed on tamper.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = state.inventorySearch,
                onValueChange = { viewModel.updateInventoryFilter(it, state.showUnmatchedOnly) },
                label = { Text("Search MAC, model, serial, manufacturer, notes") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = state.showUnmatchedOnly,
                    onClick = { viewModel.updateInventoryFilter(state.inventorySearch, !state.showUnmatchedOnly) },
                    label = { Text("Unmatched Only") }
                )
                OutlinedButton(
                    onClick = { viewModel.copyInventoryJsonToClipboard(redact = true) },
                    enabled = state.inventory.isNotEmpty()
                ) { Text("Copy Redacted JSON") }
                OutlinedButton(
                    onClick = {
                        AtlasBiometricGate.requireFreshUnlock(
                            context = ctx,
                            title = "Authorize Unredacted OAI Export",
                            subtitle = "Fresh authentication required to copy raw hardware MACs, serials, and hostnames.",
                            onUnlocked = { viewModel.copyInventoryJsonToClipboard(redact = false) },
                            onDenied = { }
                        )
                    },
                    enabled = state.inventory.isNotEmpty()
                ) { Text("Copy Unredacted (Auth)") }
                TextButton(onClick = { viewModel.shredAllInventory() }, enabled = state.inventory.isNotEmpty()) {
                    Text("Shred Inventory")
                }
            }
        }
    }

    val q = state.inventorySearch.trim().lowercase()
    val filtered = state.inventory.filter { a ->
        val matchesUnmatched = !state.showUnmatchedOnly || a.associationState == AssociationState.UNMATCHED
        val matchesQuery = q.isEmpty() ||
            a.atlasAssetId.lowercase().contains(q) ||
            a.category.displayName.lowercase().contains(q) ||
            (a.manufacturer?.lowercase()?.contains(q) == true) ||
            (a.model?.lowercase()?.contains(q) == true) ||
            (a.serialNumber?.lowercase()?.contains(q) == true) ||
            a.physicalMacs.any { it.lowercase().contains(q) } ||
            a.operatorNotes.lowercase().contains(q)
        matchesUnmatched && matchesQuery
    }

    if (filtered.isEmpty()) {
        item(key = "oai-inv-empty") {
            Explanation("No persisted optical asset records match the current filter.")
        }
    } else {
        items(filtered, key = { it.atlasAssetId }) { asset ->
            SectionCard {
                Text(
                    "[${asset.associationState.badgeCode}] ${asset.category.displayName} (${asset.atlasAssetId})",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    "Provenance: ${asset.categoryProvenance.label} · Status: ${asset.associationState.label}",
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    buildString {
                        asset.manufacturer?.let { append("Mfg: $it · ") }
                        asset.model?.let { append("Model: $it · ") }
                        asset.serialNumber?.let { append("S/N: $it · ") }
                        if (asset.physicalMacs.isNotEmpty()) append("MAC: ${asset.physicalMacs.joinToString()}")
                    }.ifBlank { "No extracted identifiers yet" },
                    style = MaterialTheme.typography.bodySmall
                )
                if (asset.operatorNotes.isNotBlank()) {
                    Text("Notes: ${asset.operatorNotes}", style = MaterialTheme.typography.bodySmall)
                }
                if (asset.history.isNotEmpty()) {
                    Text("History (${asset.history.size} events — latest):", style = MaterialTheme.typography.labelSmall)
                    asset.history.take(3).forEach { h ->
                        Text(
                            "• ${h.eventType}: ${h.detail}" + (h.observedDigitalIp?.let { " [IP $it]" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.loadInventoryAssetForReview(asset) }) { Text("Inspect / Correlate") }
                    TextButton(onClick = { viewModel.deleteInventoryAsset(asset.atlasAssetId) }) { Text("Delete") }
                }
            }
        }
    }
}

private fun LazyListScope.performanceDiagnosticsView(
    viewModel: OpticalAssetViewModel,
    state: OpticalAssetUiState
) {
    item(key = "oai-diag-metrics") {
        val m = state.metrics
        SectionCard {
            SectionTitle("5. Performance & Hardware Diagnostics")
            Text("Execution Backend: ${m.activeBackend}", style = MaterialTheme.typography.titleSmall)
            Text(m.backendVerificationNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Model Version: ${m.modelVersion}", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text(
                "Camera FPS: ${"%.1f".format(m.cameraFps)} · Inference FPS: ${"%.1f".format(m.inferenceFps)} · Queue: ${m.queueDepth}/${m.maxQueueCapacity}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Pipeline Latency — P50: ${"%.1f".format(m.p50LatencyMs)} ms · P95: ${"%.1f".format(m.p95LatencyMs)} ms · P99: ${"%.1f".format(m.p99LatencyMs)} ms · OCR P95: ${"%.1f".format(m.ocrP95LatencyMs)} ms",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Frames Received: ${m.totalFramesReceived} · Analyzed: ${m.totalFramesAnalyzed} · Dropped (Backpressure): ${m.droppedFrames}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Thermal: ${m.thermalStatusLabel} · Adaptive Interval: ${m.adaptiveIntervalMs} ms · JVM Heap: ${"%.1f".format(m.heapUsedMb)} MB",
                style = MaterialTheme.typography.bodySmall
            )
            m.adaptiveThrottleReason?.let {
                Text("Throttle Policy: $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Button(onClick = { viewModel.runPerformanceBenchmark() }, enabled = !state.benchmarkRunning) {
                Text(if (state.benchmarkRunning) "Benchmarking CPU vs Tensor G5…" else "Run Reproducible CPU / TPU Benchmark")
            }
            if (state.benchmarkRows.isNotEmpty()) {
                HorizontalDivider()
                state.benchmarkRows.forEach { row ->
                    Text("${row.stage} [${row.backend}]", style = MaterialTheme.typography.labelLarge)
                    Text(
                        if (row.verified) "P50 ${"%.2f".format(row.p50Ms)} ms · P95 ${"%.2f".format(row.p95Ms)} ms · P99 ${"%.2f".format(row.p99Ms)} ms (${row.iterations} iters) — ${row.note}"
                        else "UNAVAILABLE — ${row.note}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    item(key = "oai-diag-camera") {
        val c = state.capabilities
        SectionCard {
            SectionTitle("Rear Camera2 Hardware Characterization")
            Text("Camera ID: ${c.cameraId ?: "—"} · Available: ${c.available}", style = MaterialTheme.typography.bodySmall)
            Text("Hardware Level: ${c.hardwareLevel}", style = MaterialTheme.typography.bodySmall)
            Text("Timestamp Domain: ${c.timestampSource}", style = MaterialTheme.typography.bodySmall)
            Text("Physical Sensor: ${c.sensorSizeMm} · Orientation: ${c.sensorOrientationDeg}°", style = MaterialTheme.typography.bodySmall)
            Text("Focal Lengths: ${c.focalLengthsMm.joinToString { "${"%.2f".format(it)}mm" }.ifEmpty { "—" }} · Min Focus: ${"%.1f".format(c.minFocusDistanceDiopters)} D (${if (c.macroSupported) "Macro OK" else "Standard"})", style = MaterialTheme.typography.bodySmall)
            Text("Intrinsics: ${c.intrinsicsSummary}", style = MaterialTheme.typography.bodySmall)
            Text("Flash: ${c.flashSupported} · AE Range: ${c.exposureCompRange}", style = MaterialTheme.typography.bodySmall)
            Text("Selected YUV Analysis: ${c.selectedAnalysisResolution}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

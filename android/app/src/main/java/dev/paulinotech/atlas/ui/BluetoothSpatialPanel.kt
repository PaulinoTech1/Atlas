package dev.paulinotech.atlas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothOperationalMode
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialUiState
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.BluetoothSpatialViewModel
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiPropagationModel
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialReplayEngine
import dev.paulinotech.atlas.acquisition.optical.OpticalAssetUiState
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Operational mode switcher & multimodal views for Atlas Bluetooth Spatial Intelligence (BSI),
 * embedded directly inside the existing Bluetooth screen (preserving Discovery as default).
 *
 * Uses colorblind-safe palette (cyan/blue/amber/purple + explicit text badges) and never fabricates
 * directional arrows or pinpoint locations when geometry is underconstrained.
 */
fun LazyListScope.bluetoothSpatialModeBar(
    spatialVm: BluetoothSpatialViewModel,
    spatialState: BluetoothSpatialUiState
) {
    item(key = "bsi-mode-switcher") {
        SectionCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Bluetooth Spatial Intelligence", style = MaterialTheme.typography.titleSmall)
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(
                        "[${spatialState.operationalState.badgeCode}] ${spatialState.operationalState.label}",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BluetoothOperationalMode.entries.forEach { m ->
                    FilterChip(
                        selected = spatialState.mode == m,
                        leadingIcon = chipCheck(spatialState.mode == m),
                        onClick = { spatialVm.selectMode(m) },
                        label = { Text(m.label) }
                    )
                }
            }
        }
    }
}

fun LazyListScope.bluetoothSpatialModeContent(
    spatialVm: BluetoothSpatialViewModel,
    spatialState: BluetoothSpatialUiState,
    opticalState: OpticalAssetUiState?,
    onOpenOpticalScreen: () -> Unit,
    onRequestRangingPermission: () -> Unit,
    rangingPermissionGranted: Boolean
) {
    when (spatialState.mode) {
        BluetoothOperationalMode.DISCOVERY -> Unit // Handled by existing BluetoothScreen
        BluetoothOperationalMode.SPATIAL_SURVEY -> bsiSpatialSurveyView(spatialVm, spatialState)
        BluetoothOperationalMode.ASSET_CORRELATE -> bsiAssetCorrelateView(spatialState, opticalState, onOpenOpticalScreen)
        BluetoothOperationalMode.PRECISION_RANGING -> bsiPrecisionRangingView(spatialVm, spatialState, rangingPermissionGranted, onRequestRangingPermission)
        BluetoothOperationalMode.SENSOR_LAB -> bsiSensorLabView(spatialVm, spatialState)
        BluetoothOperationalMode.OPTICAL_RF -> bsiOpticalRfView(spatialVm, spatialState)
        BluetoothOperationalMode.DIAGNOSTICS -> bsiDiagnosticsView(spatialVm, spatialState)
    }
}

private fun LazyListScope.bsiSpatialSurveyView(
    vm: BluetoothSpatialViewModel,
    state: BluetoothSpatialUiState
) {
    item(key = "bsi-survey-controls") {
        SectionCard {
            SectionTitle("Spatial Survey & Uncertainty Map")
            Text(state.status, style = MaterialTheme.typography.bodySmall)
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!state.active) {
                    Button(onClick = { vm.startSpatialAcquisition() }) { Text("Start Spatial Sensors") }
                } else {
                    OutlinedButton(onClick = { vm.stopSpatialAcquisition() }) { Text("Stop Spatial Sensors") }
                }
                OutlinedButton(onClick = { vm.anchorOriginHere() }) { Text("Anchor Origin (0,0)") }
                OutlinedButton(onClick = { vm.saveEncryptedSession() }, enabled = state.registeredPoints.isNotEmpty()) { Text("Save ATLS1") }
                TextButton(onClick = { vm.clearSpatialSession() }, enabled = state.registeredPoints.isNotEmpty()) { Text("Clear") }
            }
            Text(
                "Pose (ENU): X=${"%.2f".format(state.pose.positionMeters.x)} m · Y=${"%.2f".format(state.pose.positionMeters.y)} m · dZ=${"%.2f".format(state.pose.positionMeters.z)} m (±${"%.2f".format(state.pose.positionUncertaintyMeters)} m) · Yaw ${state.pose.yawDeg.roundToInt()}° · ${if (state.pose.stationary) "ZUPT Stationary" else "Moving"}",
                style = MaterialTheme.typography.bodySmall
            )
            if (state.pose.magneticDisturbanceDetected) {
                DiagnosticNotice("MAG-DISTURB", "Magnetic anomaly (${state.pose.magneticFieldUt?.toInt()} µT) — magnetic heading attenuated near steel/racks/PSUs.")
            }
        }
    }

    item(key = "bsi-survey-map") {
        SectionCard {
            SectionTitle("2D Registered RF Heatmap & Trajectory")
            Text(
                "Solid cyan cells = directly sampled · Translucent blue = IDW interpolated · Blank = unsampled (never fabricated). Dashed amber ellipse = 95% localization uncertainty.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SpatialSurveyCanvas(state)
            val est = state.localizedTarget
            if (est != null) {
                HorizontalDivider()
                Text("Target: ${est.displayLabel} (${est.methodLabel})", style = MaterialTheme.typography.titleSmall)
                if (est.underconstrained || est.positionMeters == null) {
                    Text(
                        "[UNDERCONSTRAINED] Direction/Point UNKNOWN — ${est.confidenceNote}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else {
                    Text(
                        "Estimated local coords: (${"%.2f".format(est.positionMeters.x)} m E, ${"%.2f".format(est.positionMeters.y)} m N) · ${est.confidenceNote}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    if (state.filteredRssi.isNotEmpty()) {
        item(key = "bsi-rssi-title") { SectionTitle("Filtered BLE RSSI & Path-Loss Uncertainty (${state.filteredRssi.size})") }
        items(state.filteredRssi.take(12), key = { "bsi-rssi-${it.address}" }) { r ->
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.displayName, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Raw ${r.rawRssiDbm} dBm · Median ${r.medianRssiDbm.roundToInt()} · Kalman ${"%.1f".format(r.kalmanRssiDbm)} dBm · Outliers cut: ${r.outliersRejected}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Est. range ~${"%.1f".format(r.estimatedRangeMeters)} m (±${"%.1f".format(r.rangeUncertaintyMeters)} m) · ${r.pathLossModelLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilterChip(
                        selected = state.selectedTargetAddress == r.address,
                        onClick = { vm.selectTarget(r.address) },
                        label = { Text("Track") }
                    )
                }
            }
        }
    }
}

@Composable
private fun SpatialSurveyCanvas(state: BluetoothSpatialUiState) {
    val pts = state.registeredPoints
    val heat = state.heatmapCells
    val est = state.localizedTarget
    val traj = state.trajectory

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .background(Color(0xFF0E131A))
    ) {
        val allX = buildList {
            pts.forEach { add(it.pose.x) }
            traj.forEach { add(it.x) }
            est?.positionMeters?.let { add(it.x) }
            add(0f)
        }
        val allY = buildList {
            pts.forEach { add(it.pose.y) }
            traj.forEach { add(it.y) }
            est?.positionMeters?.let { add(it.y) }
            add(0f)
        }
        val minX = (allX.minOrNull() ?: -3f) - 1.5f
        val maxX = (allX.maxOrNull() ?: 3f) + 1.5f
        val minY = (allY.minOrNull() ?: -3f) - 1.5f
        val maxY = (allY.maxOrNull() ?: 3f) + 1.5f
        val span = max(maxX - minX, maxY - minY).coerceAtLeast(4f)
        val scale = (minOf(size.width, size.height) * 0.86f) / span
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f

        fun toCanvas(x: Float, y: Float): Offset = Offset(
            x = size.width * 0.5f + (x - cx) * scale,
            y = size.height * 0.5f - (y - cy) * scale
        )

        // Subtle grid
        val origin = toCanvas(0f, 0f)
        drawLine(Color(0x33FFFFFF), Offset(0f, origin.y), Offset(size.width, origin.y), 1f)
        drawLine(Color(0x33FFFFFF), Offset(origin.x, 0f), Offset(origin.x, size.height), 1f)

        // Heatmap cells (colorblind-safe blue -> cyan -> amber scale; alpha differentiates directly sampled vs interpolated)
        val cellPx = (0.75f * scale).coerceAtLeast(6f)
        for (c in heat) {
            val pos = toCanvas(c.xMeters, c.yMeters)
            val norm = ((c.predictedRssiDbm + 95f) / 50f).coerceIn(0f, 1f)
            val baseColor = when {
                norm > 0.72f -> Color(0xFFFFB74D) // Strong (Amber)
                norm > 0.42f -> Color(0xFF4FC3F7) // Moderate (Cyan)
                else -> Color(0xFF3F51B5)         // Weak (Indigo)
            }
            val alpha = if (c.directlySampled) 0.55f else 0.22f
            drawRect(
                color = baseColor.copy(alpha = alpha),
                topLeft = Offset(pos.x - cellPx * 0.5f, pos.y - cellPx * 0.5f),
                size = Size(cellPx, cellPx)
            )
        }

        // Receiver trajectory polyline
        if (traj.size >= 2) {
            val path = Path()
            traj.forEachIndexed { i, p ->
                val o = toCanvas(p.x, p.y)
                if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            }
            drawPath(path, Color(0xFFE0F7FA), style = Stroke(width = 2.5f))
        }

        // Registered measurement dots
        for (p in pts.takeLast(128)) {
            drawCircle(Color(0xFF80DEEA), radius = 3.5f, center = toCanvas(p.pose.x, p.pose.y))
        }

        // Localized target & 95% uncertainty ellipse (ONLY drawn when geometrically constrained!)
        val targetPos = est?.positionMeters
        if (est != null && !est.underconstrained && targetPos != null) {
            val tc = toCanvas(targetPos.x, targetPos.y)
            val rx = (est.majorAxisMeters * scale).coerceIn(8f, size.width * 0.45f)
            val ry = (est.minorAxisMeters * scale).coerceIn(8f, size.height * 0.45f)
            drawOval(
                color = Color(0xFFFFCA28),
                topLeft = Offset(tc.x - rx, tc.y - ry),
                size = Size(rx * 2f, ry * 2f),
                style = Stroke(width = 2.5f)
            )
            drawCircle(Color(0xFFFFCA28), radius = 6f, center = tc)
        }
    }
}

private fun LazyListScope.bsiAssetCorrelateView(
    state: BluetoothSpatialUiState,
    opticalState: OpticalAssetUiState?,
    onOpenOpticalScreen: () -> Unit
) {
    item(key = "bsi-asset-bridge") {
        SectionCard {
            SectionTitle("Optical-to-Bluetooth Physical Asset Correlation")
            Text(
                "Reuses Atlas Optical Asset Intelligence (OAI) physical asset records & evidence scoring engine without duplicating camera pipelines. Visual recognition alone never proves active Bluetooth transmission.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onOpenOpticalScreen) { Text("Open Optical Asset Intelligence (Camera & Labels)") }
            val draft = opticalState?.activePhysicalDraft
            if (draft != null) {
                HorizontalDivider()
                Text("Active OAI Physical Asset: ${draft.category.displayName} (${draft.atlasAssetId})", style = MaterialTheme.typography.titleSmall)
                Text("MACs: ${draft.physicalMacs.joinToString().ifEmpty { "None" }} · Model: ${draft.model ?: "—"}", style = MaterialTheme.typography.bodySmall)
                val bleAssocs = opticalState.associations.filter { it.digitalSummary.contains("BLE", ignoreCase = true) || it.digitalAssetId.startsWith("ble-") }
                if (bleAssocs.isEmpty()) {
                    Explanation("No BLE candidates matched yet. Run a BLE scan in Discovery or load an OAI Replay fixture.")
                } else {
                    bleAssocs.take(6).forEach { a ->
                        Text("[${a.state.badgeCode}] ${a.digitalDisplayName} — Score ${(a.evidenceScore * 100).roundToInt()}/100 (${a.state.label})", style = MaterialTheme.typography.labelLarge)
                        Text(a.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                Explanation("No active OAI physical asset captured yet. Open Optical Intelligence to scan a BLE dev board, gateway, or beacon label.")
            }
        }
    }
}

private fun LazyListScope.bsiPrecisionRangingView(
    vm: BluetoothSpatialViewModel,
    state: BluetoothSpatialUiState,
    rangingPermissionGranted: Boolean,
    onRequestRangingPermission: () -> Unit
) {
    item(key = "bsi-ranging") {
        SectionCard {
            SectionTitle("Cooperative Precision Ranging (BLE 6.0 CS · UWB · Wi-Fi RTT)")
            Text(
                "All active ranging is strictly restricted to compatible, operator-authorized peers and respects App TX/Net Lock. Hardware/firmware support is verified live via Android RangingManager (never assumed from Bluetooth version).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!rangingPermissionGranted) {
                    Button(onClick = onRequestRangingPermission) { Text("Grant Ranging Permission") }
                }
                Button(onClick = { vm.probeCooperativeRangingCapabilities() }, enabled = rangingPermissionGranted) {
                    Text("Verify Pixel Ranging Capabilities")
                }
            }
            val rc = state.rangingCapabilities
            StatusText(rc.status)
            rc.error?.let { DiagnosticNotice("RANGING", it) }
            rc.technologies.forEach { row ->
                Text(
                    "[${if (row.enabled) "ENABLED" else "OFF"}] ${row.name}: ${row.statusLabel}",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun LazyListScope.bsiSensorLabView(
    vm: BluetoothSpatialViewModel,
    state: BluetoothSpatialUiState
) {
    item(key = "bsi-sensor-live") {
        val p = state.pose
        SectionCard {
            SectionTitle("Sensor Laboratory & Capability Registry")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (state.active) vm.stopSpatialAcquisition() else vm.startSpatialAcquisition() }) {
                    Text(if (state.active) "Stop Sensors" else "Start Sensors")
                }
                OutlinedButton(onClick = { vm.refreshCapabilities() }) { Text("Refresh Registry") }
            }
            Text("Orientation: Yaw ${"%.1f".format(p.yawDeg)}° · Pitch ${"%.1f".format(p.pitchDeg)}° · Roll ${"%.1f".format(p.rollDeg)}° (±${"%.1f".format(p.orientationUncertaintyDeg)}°)", style = MaterialTheme.typography.bodySmall)
            Text("Quaternion: w=${"%.3f".format(p.orientation.w)} x=${"%.3f".format(p.orientation.x)} y=${"%.3f".format(p.orientation.y)} z=${"%.3f".format(p.orientation.z)}", style = MaterialTheme.typography.bodySmall)
            Text("Magnetic Field: ${p.magneticFieldUt?.let { "${"%.1f".format(it)} µT (trust ${(p.magneticTrustFactor * 100).roundToInt()}%)" } ?: "—"} · Disturbed: ${p.magneticDisturbanceDetected}", style = MaterialTheme.typography.bodySmall)
            Text("Barometer: ${p.pressureHpa?.let { "${"%.2f".format(it)} hPa (dAlt ${"%.2f".format(p.relativeAltitudeMeters ?: 0f)} m)" } ?: "—"} · Lux: ${p.ambientLux?.roundToInt() ?: "—"} · Steps: ${p.stepCount}", style = MaterialTheme.typography.bodySmall)
            Text("GNSS: ${p.gnssSummary}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    items(state.capabilities, key = { "cap-${it.name}" }) { cap ->
        SectionCard {
            Text("[${cap.availability.code}] ${cap.name} (${cap.category})", style = MaterialTheme.typography.labelLarge)
            Text(
                "Status: ${cap.availability.label} · Rate: ${cap.maxRateHz} · Power: ${cap.powerMa} · Clock: ${cap.timestampDomain}",
                style = MaterialTheme.typography.bodySmall
            )
            if (cap.detail.isNotBlank()) {
                Text(cap.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun LazyListScope.bsiOpticalRfView(
    vm: BluetoothSpatialViewModel,
    state: BluetoothSpatialUiState
) {
    item(key = "bsi-opt-rf-exp") {
        SectionCard {
            SectionTitle("Optical-RF Synchronization & Deterministic Replay")
            Text(
                "Controlled firmware/hardware diagnostic timeline correlation (authorized test fixtures only; zero covert side-channel extraction) plus deterministic replay without physical hardware.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val s = state.opticalRfSummary
            Text(
                "Timeline Correlation: ${s.summary} (pairs=${s.samplePairs}, r=${"%.2f".format(s.pearsonR)}, lag=${s.bestLagMs} ms)",
                style = MaterialTheme.typography.titleSmall
            )
            HorizontalDivider()
            val fixtures = remember { SpatialReplayEngine.builtInFixtures() }
            fixtures.forEach { f ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.title, style = MaterialTheme.typography.labelLarge)
                        Text(f.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { vm.loadReplayFixture(f.id) }) { Text("Replay") }
                }
            }
        }
    }
}

private fun LazyListScope.bsiDiagnosticsView(
    vm: BluetoothSpatialViewModel,
    state: BluetoothSpatialUiState
) {
    item(key = "bsi-diag-main") {
        val d = state.diagnostics
        SectionCard {
            SectionTitle("BSI Diagnostics, Calibration & Ablation Study")
            Text("Backend: ${d.activeBackend}", style = MaterialTheme.typography.titleSmall)
            Text(
                "Rates — IMU: ${"%.1f".format(d.imuHz)} Hz · BLE: ${"%.1f".format(d.bleObsHz)} Hz · Fusion: ${"%.1f".format(d.fusionHz)} Hz",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Buffer: ${d.queueDepth}/${d.maxQueueDepth} · Dropped: ${d.droppedObservations} · Thermal: ${d.thermalStatus} · Heap: ${"%.1f".format(d.heapUsedMb)} MB",
                style = MaterialTheme.typography.bodySmall
            )
            d.healthWarnings.forEach { w -> DiagnosticNotice("HEALTH", w) }
            HorizontalDivider()
            Text("Path-Loss Calibration Preset (${state.calibration.version}):", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RssiPropagationModel.PRESETS.forEach { preset ->
                    FilterChip(
                        selected = state.calibration.environmentPreset == preset.label,
                        onClick = { vm.selectEnvironmentPreset(preset) },
                        label = { Text("${preset.label} (n=${preset.pathLossN})") }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.runAblationBenchmark() }, enabled = !state.ablationRunning) {
                    Text(if (state.ablationRunning) "Running Ablation…" else "Run Baseline A–F Ablation")
                }
                OutlinedButton(onClick = { vm.copyRedactedSessionJson() }, enabled = state.registeredPoints.isNotEmpty()) {
                    Text("Copy Redacted JSON")
                }
            }
            if (state.ablationRows.isNotEmpty()) {
                HorizontalDivider()
                state.ablationRows.forEach { row ->
                    Text(row.configuration, style = MaterialTheme.typography.labelLarge)
                    Text(
                        "MAE ${"%.2f".format(row.maeMeters)} m · Med ${"%.2f".format(row.medianErrorMeters)} m · RMSE ${"%.2f".format(row.rmseMeters)} m · P95 ${"%.2f".format(row.p95ErrorMeters)} m · 95% Cov ${row.uncertaintyCoveragePct}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(row.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

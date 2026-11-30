package dev.paulinotech.atlas.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.cellular.*
import dev.paulinotech.atlas.model.RadioCapability
import dev.paulinotech.atlas.replay.ReplayFrames
import dev.paulinotech.atlas.replay.ReplayState
import dev.paulinotech.atlas.ui.viz.CellGauges
import dev.paulinotech.atlas.ui.viz.GaugeMath
import dev.paulinotech.atlas.ui.viz.ReplayChart

fun LazyListScope.cellularContent(
    radio: RadioCapability, viewModel: CellularViewModel, state: CellularUiState,
    missingPermissions: List<String>, nowElapsedMillis: () -> Long, sessionNotice: String,
    unsaved: UnsavedCue, onSave: () -> Unit,
    requestPermissions: () -> Unit, openSettings: () -> Unit,
    replay: ReplayState? = null
) {
    val permissionsGranted = missingPermissions.isEmpty()
    val extendedSelected = state.sessionLimitMillis >= CellularViewModel.EXTENDED_SESSION_LIMIT_MILLIS
    radioControlItem(state.collecting) {
        RadioControlCard(
            active = state.collecting, activity = "Collecting",
            startedAtMillis = state.sessionStartedAtMillis, limitMillis = state.sessionLimitMillis,
            counts = "${state.cells?.rows?.size ?: 0} cells · ${state.handoffHistory.size} handoffs · ${state.eventCount} reports",
            notice = sessionNotice,
            unsaved = unsaved, onSave = onSave,
            summary = { Text("Hardware: ${radio.availability.label}", style = MaterialTheme.typography.titleMedium) }
        ) {
            if (state.collecting) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = { viewModel.stop() }) { Text("Stop cellular collection") }
                    OutlinedButton(onClick = viewModel::requestUpdate, enabled = state.selectedId != null && state.request?.status != CellRequestStatus.PENDING) { Text("Request cell update") }
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = viewModel::start, enabled = permissionsGranted) { Text("Start cellular collection") }
                    FilterChip(
                        selected = !extendedSelected,
                        onClick = { viewModel.setExtendedCapture(false) },
                        label = { Text("1 min") }
                    )
                    FilterChip(
                        selected = extendedSelected,
                        onClick = { viewModel.setExtendedCapture(true) },
                        label = { Text("5 min walk-test") }
                    )
                }
                if (!permissionsGranted) Explanation("Grant phone status and precise location under Access to start.")
            }
            StatusText(state.status)
            state.error?.let { DiagnosticNotice("CELL", it) }
            state.request?.let {
                if (it.status == CellRequestStatus.LOCAL_COOLDOWN || it.status == CellRequestStatus.TIMED_OUT || it.status == CellRequestStatus.MODEM_ERROR)
                    DiagnosticNotice("CELL", "${it.status.name}: ${it.message}")
                else Text(it.message)
            }
            WhatIsThisButton(AtlasToolGuide.CELLULAR_PRO)
        }
    }
    item(key = "cell-access") {
        val permissionLine = "Access: ${if (permissionsGranted) "Granted" else "Phone status and precise location required"}"
        if (permissionsGranted) {
            AccessGrantedRow(permissionLine) {
                TextButton(onClick = requestPermissions) { Text("Review cellular permissions") }
            }
        } else {
            SectionCard {
                Text(permissionLine, style = MaterialTheme.typography.titleSmall)
                ExpandableNotice(CELL_RATIONALE_SUMMARY, CELL_RATIONALE, showFull = true)
                OutlinedButton(onClick = requestPermissions) { Text("Review cellular permissions") }
                TextButton(onClick = openSettings) { Text("App permission settings") }
                PermissionGuidance()
            }
        }
    }
    item(key = "cell-gauges") {
        if (replay != null) {
            ReplayChart(replay, "Signal gauges", { it.hasCellular }) { frame ->
                val frames = replay.timeline?.frames.orEmpty()
                val set = remember(frame) { GaugeMath.current(frame.cells, frame.signal) }
                val series = remember(frame, frames) {
                    val past = ReplayFrames.historyAt(frames, replay.index)
                    GaugeMath.series(set, past.mapNotNull { it.cells }.distinctBy { it.receivedAtMillis },
                        past.mapNotNull { it.signal }.distinctBy { it.receivedAtMillis })
                }
                CellGauges(set, series, replay = true)
            }
        } else {
            val set = remember(state.cells, state.signal) { GaugeMath.current(state.cells, state.signal) }
            val series = remember(set, state.history, state.signalHistory) { GaugeMath.series(set, state.history, state.signalHistory) }
            CellGauges(set, series)
        }
    }

    // 1. Connected Serving Tower Dossier (now with live CQI/QAM modulation, beamformed CSI-RS, live SignalStrength SINR & TA!)
    if (state.cells != null || state.service != null || state.signal != null) {
        item(key = "cell-serving-dossier") {
            ServingTowerDossierCard(state)
        }
        item(key = "cell-tpu-wireless") {
            WirelessRfTpuCard(cellBatch = state.cells, cellSignal = state.signal)
        }
    }

    // 2. Deep Modem Radio Layer: Active Carrier Aggregation Physical Channels, Data Link/Capacity, Modem Profile & 3GPP Barring
    if (state.modemProfile != null || state.dataLink != null || state.physicalChannels.isNotEmpty() || state.barring != null) {
        item(key = "cell-deep-radio") {
            DeepModemRadioCard(state)
        }
    }

    // 3. RF Security Heuristic Watch & Live Tower Handoff Timeline
    if (state.securityFindings.isNotEmpty() || state.handoffHistory.isNotEmpty()) {
        item(key = "cell-security-handoff") {
            SecurityAndHandoffCard(state)
        }
    }

    item { ItemColumn {
        SectionTitle("Subscription context")
        Text(state.scopeMessage)
        if (state.subscriptions.isEmpty()) Explanation("No active slots loaded. Start with permission to inspect availability.")
        state.subscriptions.forEach { subscription ->
            FilterChip(selected = state.selectedId == subscription.id, leadingIcon = chipCheck(state.selectedId == subscription.id), onClick = { viewModel.select(subscription.id) },
                label = { Text("${if (subscription.slot >= 0) "Slot ${subscription.slot + 1}" else "Slot unavailable"} · local subscription ${subscription.id}") })
        }
        ExpandableNotice("Selecting a slot stops collection.",
            "Selecting a slot stops collection. Start again explicitly. Slot IDs are local context, not subscriber credentials.")
    } }
    item { ItemColumn {
        SectionTitle("Reported network and registration")
        state.display?.let {
            Text("Reported base technology: ${it.technology}${if (it.isRoaming) " · Roaming" else ""}")
            Text("Carrier display: ${it.carrierHint}")
            Text("Display snapshot: ${cellTime(it.receivedAtMillis)}", style = MaterialTheme.typography.bodySmall)
        } ?: Text("Network technology not delivered yet.")
        Explanation("A 5G display indicator does not prove NR metrics or active dual connectivity.")
        state.service?.let { service ->
            Text("Voice service: ${service.voiceState}" +
                (service.operatorName?.let { " · Operator: $it" } ?: "") +
                (if (service.manualSelection) " · Manual PLMN" else " · Auto PLMN"))
            service.registrations.forEach { reg ->
                val svcStr = if (reg.availableServices.isNotEmpty()) " · [${reg.availableServices.joinToString(",")}]" else ""
                val plmnStr = reg.registeredPlmn?.let { " · PLMN $it" } ?: ""
                val rejStr = if (reg.rejectCause != 0) " · REJECT #${reg.rejectCause}" else ""
                val ntnStr = if (reg.nonTerrestrial) " · SATELLITE NTN" else ""
                Text("${reg.domain} / ${reg.transport} · ${reg.technology} · reg=${reg.registered} · roam=${reg.roaming}$plmnStr$svcStr$rejStr$ntnStr")
            }
            if (service.registrations.isEmpty()) Text("Registration detail unavailable.")
            Text("Service snapshot: ${cellTime(service.receivedAtMillis)}", style = MaterialTheme.typography.bodySmall)
        } ?: Text("Service state not delivered yet.")
    } }
    item { ItemColumn {
        SectionTitle("Subscription signal report")
        ExpandableNotice("Signal values describe the subscription, not a specific cell row.",
            "SignalStrength values are not assigned to a specific CellInfo row. LTE and NR are shown separately; missing values stay unavailable.")
        state.signal?.let { report ->
            Text("Callback subscription context: ${report.subscriptionContext ?: "unavailable"}")
            Text("Received: ${cellTime(report.receivedAtMillis)} · source age ${CellularValues.age(report.sourceElapsedMillis, nowElapsedMillis())?.let { "${it}ms" } ?: "unavailable"}")
            if (report.signals.isEmpty()) Text("No signal strengths reported.")
            report.signals.forEach { signal ->
                Text(signal.rat, style = MaterialTheme.typography.titleMedium)
                Metrics(signal.metrics)
            }
            report.deepSignals.forEach { deep ->
                val cqiDec = deep.cqiReport.firstOrNull()?.let { CellularIntelligenceEngine.decodeCqi(it, deep.cqiTableIndex) }
                val taDist = CellularBandDecoder.estimateDistanceFromTa(deep.timingAdvance, deep.timingAdvanceIsMicros)
                if (cqiDec != null || deep.csiRsrpDbm != null || deep.lteRssiDbm != null || taDist != null || deep.asuLevel != null) {
                    Text("${deep.rat} Deep PHY Telemetry", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    cqiDec?.let { Text("Modulation / CQI: ${it.summary}", style = MaterialTheme.typography.bodySmall) }
                    if (deep.csiRsrpDbm != null || deep.csiRsrqDb != null || deep.csiSinrDb != null) {
                        Text(
                            "CSI-RS (Beamformed Data): RSRP ${deep.csiRsrpDbm?.let { "$it dBm" } ?: "—"} · " +
                                "RSRQ ${deep.csiRsrqDb?.let { "$it dB" } ?: "—"} · " +
                                "SINR ${deep.csiSinrDb?.let { "$it dB" } ?: "—"}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    deep.lteRssiDbm?.let { Text("LTE Wideband RSSI: $it dBm", style = MaterialTheme.typography.bodySmall) }
                    taDist?.let { Text("Live Signal Timing Advance: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                    if (deep.level != null || deep.asuLevel != null) {
                        Text("Signal Bars: ${deep.level ?: "—"}/4 · ASU: ${deep.asuLevel ?: "—"}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (report.signals.none { it.rat == "LTE" && it.metrics.any { metric -> metric.value != null } }) Text("LTE signal values were not supplied in this report.")
            if (report.signals.none { it.rat == "NR" && it.metrics.any { metric -> metric.value != null } }) Text("NR signal values unavailable. This does not establish lack of 5G hardware or network coverage.")
        } ?: Text("No signal callback delivered yet.")
    } }
    state.cells?.let { batch ->
        item(key = "cell-pro-list") {
            CellularProTowerSection(batch, nowElapsedMillis)
        }
    } ?: item { Explanation("No cell list delivered. Signal callbacks may still supply LTE/NR values without cell identities.") }
    item { ItemColumn {
        SectionTitle("In-memory report history")
        Text("${state.history.size}/64 cell reports · ${state.signalHistory.size}/128 signal reports retained. Repeated identical cell rows/context do not add history.")
        state.history.take(8).forEach { report ->
            Text("${cellTime(report.receivedAtMillis)} · ${report.rows.size} rows · ${if (report.delivery == CellDelivery.DEVICE_CACHE) "device-wide cache" else "subscription context ${report.subscriptionContext}"}", style = MaterialTheme.typography.bodySmall)
        }
        state.signalHistory.take(8).forEach { report ->
            Text("${cellTime(report.receivedAtMillis)} · subscription ${report.subscriptionContext ?: "unavailable"} · ${report.signals.joinToString { signal -> "${signal.rat}: ${signal.metrics.joinToString { metric -> "${metric.name} ${metric.value ?: "unavailable"} ${metric.unit}" }}" }}", style = MaterialTheme.typography.bodySmall)
        }
        ClearHistoryControl("Clear cellular history", state.history.isNotEmpty() || state.signalHistory.isNotEmpty() ||
            state.cells != null || state.signal != null, state.collecting, unsaved, viewModel::clear)
    } }
    aboutCollection("cell-about", buildList {
        if (permissionsGranted) add(CELL_RATIONALE)
        add("1-minute default or 5-minute walk-test sessions; explicit refresh requests at least 30 seconds apart. Android may rate-limit or return cache. Stopping unregisters all Atlas callbacks cleanly.")
    })
}

@Composable
private fun ServingTowerDossierCard(state: CellularUiState) {
    val ctx = LocalContext.current
    val rows = state.cells?.rows.orEmpty()
    val serving = rows.firstOrNull { it.connectionStatus == 1 || it.registered }
    val neighbors = rows.filter { it !== serving && !it.registered }
    val decoded = remember(serving) { serving?.let { CellularBandDecoder.decode(it) } }
    val srv = state.service

    val activeDeep = remember(state.signal, serving) {
        val rat = serving?.rat ?: "NR"
        state.signal?.deepSignals?.firstOrNull { it.rat == rat } ?: state.signal?.deepSignals?.firstOrNull()
    }
    val liveSinr = remember(state.signal, serving) {
        val rat = serving?.rat ?: "NR"
        state.signal?.signals?.firstOrNull { it.rat == rat }?.metrics
            ?.firstOrNull { it.name.contains("SINR", true) || it.name.contains("RSSNR", true) }?.value
    }
    val decodedCqi = remember(activeDeep, serving) {
        val cqi = activeDeep?.cqiReport?.firstOrNull() ?: serving?.cqiValues?.firstOrNull()
        val tbl = activeDeep?.cqiTableIndex ?: serving?.cqiTableIndex
        cqi?.let { CellularIntelligenceEngine.decodeCqi(it, tbl) }
    }
    val liveTaDist = remember(activeDeep, decoded) {
        activeDeep?.timingAdvance?.let { CellularBandDecoder.estimateDistanceFromTa(it, activeDeep.timingAdvanceIsMicros) }
            ?: decoded?.distanceEstimate
    }

    val modeLabel = remember(serving, srv, state.display) {
        val wwanRegs = srv?.registrations?.filter { it.transport.contains("WWAN") && it.registered }.orEmpty()
        val wlanReg = srv?.registrations?.any { it.transport.contains("WLAN") && it.registered } == true
        val hasNrServing = serving?.rat == "NR" || wwanRegs.any { it.technology == "NR" }
        val hasLteServing = serving?.rat == "LTE" || wwanRegs.any { it.technology.startsWith("LTE") }
        val base = when {
            hasNrServing && !hasLteServing -> "5G NR Standalone (SA)"
            hasNrServing && hasLteServing -> "5G Dual-Connectivity (NSA)"
            hasLteServing -> "4G LTE"
            else -> state.display?.technology ?: serving?.rat ?: "Cellular"
        }
        if (wlanReg) "$base + Wi-Fi Calling (IWLAN)" else base
    }

    val caSummary = remember(srv, serving, state.physicalChannels) {
        if (state.physicalChannels.isNotEmpty()) {
            val dlSum = state.physicalChannels.mapNotNull { it.dlBandwidthKhz }.sum()
            val ulSum = state.physicalChannels.mapNotNull { it.ulBandwidthKhz }.sum()
            val parts = state.physicalChannels.joinToString(" + ") { ch ->
                val b = ch.band?.let { if (ch.rat == "NR") "n$it" else "B$it" } ?: ch.rat
                val bw = ch.dlBandwidthKhz?.let { "${it / 1000}MHz" } ?: "?"
                "$b($bw)"
            }
            "${state.physicalChannels.size}CC Physical CA · DL ${dlSum / 1000} MHz / UL ${ulSum / 1000} MHz [$parts]"
        } else {
            srv?.cellBandwidthsKhz?.takeIf { it.isNotEmpty() }?.let { CellularBandDecoder.formatCaBandwidths(it) }
                ?: serving?.bandwidthKhz?.let { "Channel Width: ${it / 1000} MHz" }
        }
    }

    val dossierText = buildString {
        appendLine("=== ATLAS FULL FORENSIC CELLULAR CAPTURE ===")
        appendLine("Mode: $modeLabel")
        val simOp = srv?.operatorName ?: state.modemProfile?.simOperatorName
        val hostOp = decoded?.carrierName
        if (simOp != null && hostOp != null && !simOp.equals(hostOp, ignoreCase = true)) {
            appendLine("SIM Carrier: $simOp · Physical Tower Host: $hostOp (PLMN ${serving?.mcc ?: "—"}-${serving?.mnc ?: "—"})")
        } else {
            appendLine("Carrier / Host: ${hostOp ?: simOp ?: "Unknown"} (PLMN ${serving?.mcc ?: "—"}-${serving?.mnc ?: "—"})")
        }
        if (decoded != null) {
            appendLine("Band & Freq: ${decoded.bandLabel} · ${decoded.freqMhzLabel} · ${decoded.spectrumTier}")
            caSummary?.let { appendLine("Bandwidth / CA: $it${srv?.duplexMode?.let { d -> " · $d" } ?: ""}") }
            decoded.nodeLabel?.let { appendLine("Tower ID: $it · PCI ${serving?.pci ?: "—"} · TAC ${serving?.areaCode ?: "—"}") }
            liveTaDist?.let { appendLine("Est. Distance (Timing Advance): $it") }
            decoded.signalGrade?.let { appendLine("Signal Quality: $it (RSRP ${decoded.rsrpDbm ?: "—"} dBm · Live SINR ${liveSinr?.let { s -> "$s dB" } ?: "—"})") }
        }
        decodedCqi?.let { appendLine("Modulation / CQI: ${it.summary}") }
        activeDeep?.let { d ->
            if (d.csiRsrpDbm != null || d.csiRsrqDb != null) {
                appendLine("Beamformed CSI-RS: RSRP ${d.csiRsrpDbm ?: "—"} dBm · RSRQ ${d.csiRsrqDb ?: "—"} dB · SINR ${d.csiSinrDb ?: "—"} dB")
            }
        }
        state.dataLink?.let { dl ->
            appendLine("Data Link: ${dl.connectionState} (${dl.dataNetworkType}) · ${dl.activity} · Est. ${CellularIntelligenceEngine.formatBandwidthKbps(dl.dlCapacityKbps)} DL / ${CellularIntelligenceEngine.formatBandwidthKbps(dl.ulCapacityKbps)} UL · ${dl.interfaceName ?: "—"} MTU ${dl.mtu ?: "—"} ${dl.ipStack ?: ""}")
        }
        if (state.physicalChannels.isNotEmpty()) {
            appendLine("Physical Channels (${state.physicalChannels.size}):")
            state.physicalChannels.forEach { ch ->
                appendLine("  - ${ch.connectionRole}: ${ch.rat} Band ${ch.band ?: "?"} PCI ${ch.pci ?: "?"} DL ${CellularIntelligenceEngine.formatKhzToMhz(ch.dlFreqKhz)} (${CellularIntelligenceEngine.formatKhzToMhz(ch.dlBandwidthKhz)}) / UL ${CellularIntelligenceEngine.formatKhzToMhz(ch.ulFreqKhz)} (${CellularIntelligenceEngine.formatKhzToMhz(ch.ulBandwidthKhz)})")
            }
        }
        if (state.securityFindings.isNotEmpty()) {
            appendLine("RF Security Heuristics:")
            state.securityFindings.forEach { f -> appendLine("  [${f.severity}] ${f.title}: ${f.explanation}") }
        }
        if (state.handoffHistory.isNotEmpty()) {
            appendLine("Handoff Timeline (${state.handoffHistory.size}):")
            state.handoffHistory.take(10).forEach { h -> appendLine("  ${cellTime(h.atMillis)} | ${h.summary} — ${h.detail}") }
        }
        appendLine("Observed Neighbors: ${neighbors.size} standby tower(s)")
    }

    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        tonalElevation = 2.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Connected Serving Tower", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(modeLabel, style = MaterialTheme.typography.titleSmall)

            val simOp = srv?.operatorName ?: state.modemProfile?.simOperatorName
            val hostOp = decoded?.carrierName
            val carrierLine = when {
                simOp != null && hostOp != null && !simOp.equals(hostOp, ignoreCase = true) ->
                    "SIM Carrier: $simOp · Physical Tower Host: $hostOp (PLMN ${serving?.mcc ?: "—"}-${serving?.mnc ?: "—"})"
                hostOp != null || simOp != null ->
                    "Carrier: ${hostOp ?: simOp} · PLMN ${serving?.mcc ?: "—"}-${serving?.mnc ?: "—"}"
                else -> "Waiting for tower operator identity…"
            }
            Text(carrierLine, style = MaterialTheme.typography.bodySmall)

            if (serving != null && decoded != null) {
                Text(
                    "Band: ${decoded.bandLabel} · ${decoded.freqMhzLabel} · ${decoded.spectrumTier}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                caSummary?.let {
                    Text(it + (srv?.duplexMode?.let { d -> " · $d" } ?: ""), style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    buildString {
                        decoded.nodeLabel?.let { append("$it · ") }
                        append("PCI ${serving.pci ?: "—"} · TAC ${serving.areaCode ?: "—"}")
                        serving.channel?.let { append(" · Ch $it") }
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                decodedCqi?.let { cqi ->
                    Text("Live Modulation: ${cqi.summary}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                liveTaDist?.let { dist ->
                    Text("Est. Tower Distance (Timing Advance): $dist", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                }
                val rsrpLine = buildString {
                    append("Signal: ${decoded.signalGrade ?: "—"} · RSRP ${decoded.rsrpDbm ?: "—"} dBm")
                    liveSinr?.let { append(" · Live SINR $it dB") }
                    append(" · ${neighbors.size} neighbor(s)")
                }
                Text(rsrpLine, style = MaterialTheme.typography.bodySmall)
                if (activeDeep?.csiRsrpDbm != null || activeDeep?.csiRsrqDb != null) {
                    Text(
                        "Beamformed CSI-RS: RSRP ${activeDeep.csiRsrpDbm?.let { "$it dBm" } ?: "—"} · RSRQ ${activeDeep.csiRsrqDb?.let { "$it dB" } ?: "—"} · SINR ${activeDeep.csiSinrDb?.let { "$it dB" } ?: "—"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text("Start cellular collection to inspect your live serving tower's band, modulation/CQI, bandwidth, gNB/eNB ID & Timing Advance distance.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Atlas Forensic Cell Capture", dossierText))
                }) { Text("Copy Full Capture") }
                decoded?.cellMapperUrl?.let { url ->
                    OutlinedButton(onClick = {
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("CellMapper URL", url))
                    }) { Text("Copy CellMapper Link") }
                }
            }
        }
    }
}

@Composable
private fun DeepModemRadioCard(state: CellularUiState) {
    ItemColumn {
        SectionTitle("Deep Modem Radio Layer")

        // 1. Live Cellular Data Link, RRC Activity & Capacity
        state.dataLink?.let { dl ->
            Text("Data Link & RRC Activity", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("State: ${dl.connectionState} (${dl.dataNetworkType}) · Activity: ${dl.activity}", style = MaterialTheme.typography.bodySmall)
            if (dl.dlCapacityKbps != null || dl.ulCapacityKbps != null) {
                Text(
                    "Modem Link Capacity Est.: ↓ ${CellularIntelligenceEngine.formatBandwidthKbps(dl.dlCapacityKbps)} · ↑ ${CellularIntelligenceEngine.formatBandwidthKbps(dl.ulCapacityKbps)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            val ifaceLine = buildList {
                dl.interfaceName?.let { add("Interface: $it") }
                dl.mtu?.let { add("MTU $it") }
                dl.ipStack?.let { add(it) }
                dl.validated?.let { add(if (it) "Validated" else "Unvalidated") }
                if (dl.vpnActive == true) add("VPN Active")
            }.joinToString(" · ")
            if (ifaceLine.isNotEmpty()) Text(ifaceLine, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // 2. Active Physical Channels (Per-Carrier Aggregation DL/UL Frequencies & Bandwidths)
        if (state.physicalChannels.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Active Physical Channels (${state.physicalChannels.size} CC)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            state.physicalChannels.forEach { ch ->
                val bandStr = ch.band?.let { if (ch.rat == "NR") "n$it" else "B$it" } ?: ch.rat
                Text(
                    "${ch.connectionRole}: ${ch.rat} $bandStr · PCI ${ch.pci ?: "—"} · " +
                        "DL ${CellularIntelligenceEngine.formatKhzToMhz(ch.dlFreqKhz)} (${CellularIntelligenceEngine.formatKhzToMhz(ch.dlBandwidthKhz)}) · " +
                        "UL ${CellularIntelligenceEngine.formatKhzToMhz(ch.ulFreqKhz)} (${CellularIntelligenceEngine.formatKhzToMhz(ch.ulBandwidthKhz)})",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // 3. Modem & SIM Hardware Profile + Satellite NTN
        state.modemProfile?.let { p ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Modem, SIM & Satellite NTN Profile", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val simType = when (p.isEmbeddedSim) { true -> "eSIM (Embedded)"; false -> "Physical SIM"; null -> "SIM" }
            val modemStr = if (p.activeModemCount != null && p.supportedModemCount != null) "${p.activeModemCount}/${p.supportedModemCount} active modems" else null
            Text(
                listOfNotNull(
                    simType,
                    p.specificCarrierName ?: p.simOperatorName,
                    p.simCountryIso?.let { "SIM $it" },
                    p.networkCountryIso?.let { "Net $it" },
                    modemStr
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Voice RAT: ${p.voiceNetworkType} · Data RAT: ${p.dataNetworkType}" +
                    (p.isConcurrentVoiceData?.let { if (it) " · Simultaneous Voice+Data" else "" } ?: "") +
                    " · Satellite NTN: ${if (p.isSatelliteNtn) "ACTIVE" else if (p.satelliteEligible == true) "Eligible (Terrestrial)" else "Terrestrial"}",
                style = MaterialTheme.typography.bodySmall
            )
            if (p.enabledListeners.isNotEmpty()) {
                Text("Live Android 17 Streams: ${p.enabledListeners.joinToString(" · ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            if (p.restrictedListeners.isNotEmpty()) {
                Text("OS-Restricted on Stock Android: ${p.restrictedListeners.joinToString(" · ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 4. 3GPP Access Class Barring
        state.barring?.takeIf { it.entries.isNotEmpty() }?.let { b ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            val barredCount = b.entries.count { !it.status.startsWith("Open") }
            Text(
                "3GPP Tower Access Barring (${if (barredCount == 0) "All ${b.entries.size} Services Open" else "$barredCount Barred"})",
                style = MaterialTheme.typography.labelLarge,
                color = if (barredCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
            Text(
                b.entries.joinToString(" · ") { "${it.service}: ${if (it.status.startsWith("Open")) "Open" else it.status}" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SecurityAndHandoffCard(state: CellularUiState) {
    ItemColumn {
        SectionTitle("RF Security Watch & Tower Handoffs")
        state.securityFindings.forEach { f ->
            val color = when (f.severity) {
                SecuritySeverity.WARNING -> MaterialTheme.colorScheme.error
                SecuritySeverity.NOTICE -> MaterialTheme.colorScheme.tertiary
                SecuritySeverity.INFO -> MaterialTheme.colorScheme.primary
            }
            Text("[${f.severity.name}] ${f.title}", style = MaterialTheme.typography.labelLarge, color = color)
            Text(f.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Explanation("Heuristics flag RF anomalies worth inspecting (legacy 2G/3G downgrades, isolated strong cells, TAC jumps, barring). They are signal-layer indicators, not proof of surveillance.")

        if (state.handoffHistory.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Serving Tower Handoff Timeline (${state.handoffHistory.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            state.handoffHistory.take(10).forEach { ev ->
                Text("${cellTime(ev.atMillis)} · ${ev.summary}", style = MaterialTheme.typography.bodySmall)
                Text("  ${ev.detail}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CellularProTowerSection(batch: CellBatch, nowElapsedMillis: () -> Long) {
    var isolatedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var visibleLimit by rememberSaveable { mutableIntStateOf(15) }
    fun cellKey(row: CellRecord, idx: Int) = "${row.rat}-${row.pci ?: idx}-${row.channel ?: 0}-${row.cellId ?: 0}"

    val sortedRows = remember(batch) {
        batch.rows.sortedWith(
            compareByDescending<CellRecord> { it.connectionStatus == 1 }
                .thenByDescending { it.registered }
                .thenByDescending { row ->
                    row.metrics.firstOrNull { it.name.contains("RSRP", true) }?.value ?: Int.MIN_VALUE
                }
        )
    }
    val servingRsrp = remember(sortedRows) {
        sortedRows.firstOrNull { it.connectionStatus == 1 || it.registered }
            ?.metrics?.firstOrNull { it.name.contains("RSRP", true) }?.value
    }

    val allIndexed = sortedRows.mapIndexed { idx, row -> cellKey(row, idx) to row }
    val activeIsolation = isolatedKey?.takeIf { key -> allIndexed.any { it.first == key } }
    val filtered = if (activeIsolation != null) allIndexed.filter { it.first == activeIsolation } else allIndexed
    val shown = filtered.take(visibleLimit)

    val decodedAll = remember(sortedRows) { sortedRows.map { CellularBandDecoder.decode(it) } }
    val bandSummary = remember(decodedAll) {
        decodedAll.groupingBy { it.bandLabel }.eachCount().entries
            .sortedByDescending { it.value }.joinToString(" · ") { "${it.key} (${it.value})" }
    }
    val servingCount = sortedRows.count { it.registered || it.connectionStatus in 1..2 }
    val neighborCount = (sortedRows.size - servingCount).coerceAtLeast(0)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ItemColumn {
            SectionTitle("Serving & Neighbor Towers ($servingCount serving · $neighborCount neighbors)")
            Text("Sorted strongest first · Tap any tower to isolate its RF signature", style = MaterialTheme.typography.bodySmall)
            if (bandSummary.isNotEmpty()) {
                Text("Observed bands: $bandSummary", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text("Source: ${batch.sourceApi} · received ${cellTime(batch.receivedAtMillis)}", style = MaterialTheme.typography.bodySmall)
            if (batch.rows.isEmpty()) Text("Android returned an empty cell list. No cells or neighbors can be inferred from it.")
        }

        if (activeIsolation != null) {
            Surface(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "ISOLATED CELL TOWER · Hiding ${allIndexed.size - 1} other towers",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    OutlinedButton(onClick = { isolatedKey = null }) {
                        Text("Clear isolation · Show all (${allIndexed.size})")
                    }
                }
            }
        }

        shown.forEach { (key, row) ->
            val dec = remember(row) { CellularBandDecoder.decode(row) }
            val isServing = row.registered || row.connectionStatus in 1..2
            val isSelected = activeIsolation == key
            val deltaVsServing = if (!isServing && servingRsrp != null && dec.rsrpDbm != null) {
                val d = dec.rsrpDbm - servingRsrp
                when {
                    d >= 3 -> "+$d dB stronger than serving (handoff candidate!)"
                    d <= -3 -> "$d dB weaker than serving"
                    else -> "${if (d >= 0) "+$d" else "$d"} dB similar to serving"
                }
            } else null

            Surface(
                Modifier.fillMaxWidth().clickable {
                    isolatedKey = if (isSelected) null else key
                },
                shape = MaterialTheme.shapes.medium,
                tonalElevation = if (isSelected || isServing) 4.dp else 1.dp
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${if (isServing) "★ " else ""}${row.rat} · ${dec.bandLabel} (${dec.freqMhzLabel})",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isServing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                    Text(dec.rolePlainEnglish, style = MaterialTheme.typography.labelMedium)
                    Text(
                        buildString {
                            append(dec.spectrumTier)
                            dec.carrierName?.let { append(" · $it") }
                            dec.signalGrade?.let { append(" · $it") }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    dec.distanceEstimate?.let {
                        Text("Timing Advance Distance: $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                    }
                    deltaVsServing?.let {
                        Text("Relative to Serving: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    if (row.additionalPlmns.isNotEmpty()) {
                        Text("Shared Tower (MOCN): ${row.additionalPlmns.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    row.csgInfo?.let {
                        Text("Femtocell / CSG: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    dec.nodeLabel?.let {
                        Text("Tower: $it · PCI ${row.pci ?: "—"} · TAC ${row.areaCode ?: "—"}", style = MaterialTheme.typography.bodySmall)
                    } ?: Text("PCI: ${row.pci ?: "Unavailable"} · Cell ID: ${row.cellId ?: "Not broadcast for neighbor"} · TAC: ${row.areaCode ?: "—"}",
                        style = MaterialTheme.typography.bodySmall)
                    Text(
                        buildString {
                            append("Channel: ${row.channel ?: "Unavailable"} · PLMN: ${row.mcc ?: "—"}-${row.mnc ?: "—"}")
                            row.bandwidthKhz?.let { append(" · BW ${it / 1000} MHz") }
                            row.lteRssiDbm?.let { append(" · RSSI $it dBm") }
                            row.asuLevel?.let { append(" · ASU $it") }
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Metrics(row.metrics)
                    Text("${batch.freshness(row, nowElapsedMillis())} · source age ${CellularValues.age(row.sourceElapsedMillis, nowElapsedMillis())?.let { "${it}ms" } ?: "unavailable"}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (activeIsolation == null && filtered.size > visibleLimit) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { visibleLimit += 25 }) { Text("Show more (${filtered.size - visibleLimit} left)") }
                OutlinedButton(onClick = { visibleLimit = filtered.size }) { Text("Show all (${filtered.size})") }
            }
        } else if (activeIsolation == null && visibleLimit > 15 && filtered.size > 15) {
            OutlinedButton(onClick = { visibleLimit = 15 }) { Text("Show fewer") }
        }
    }
}

private const val CELL_RATIONALE_SUMMARY = "Cell measurements can reveal location; no phone numbers or SIM identifiers are requested."
private const val CELL_RATIONALE = "Cell measurements can reveal location. Phone status is used for subscription and radio callbacks. No phone numbers, IMSI, IMEI or ICCID are requested."

@Composable
private fun Metrics(metrics: List<CellularMetric>) {
    metrics.forEach { Text("${it.name}: ${it.value?.let { value -> "$value ${it.unit}" } ?: "Unavailable"}") }
}
private fun cellTime(millis: Long) = TimeFormats.dateTime(millis)

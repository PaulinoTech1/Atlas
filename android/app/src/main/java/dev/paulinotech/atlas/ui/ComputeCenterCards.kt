package dev.paulinotech.atlas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.cellular.CellBatch
import dev.paulinotech.atlas.acquisition.cellular.SignalReport
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.acquisition.wifi.WifiConnection
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation
import dev.paulinotech.atlas.acquisition.wifi.WifiRoamingSnapshot
import dev.paulinotech.atlas.tpu.AtlasTpuEngines
import dev.paulinotech.atlas.tpu.TpuTriageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HeterogeneousComputeCenterCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val cc = state.computeCenter
    var tab by rememberSaveable { mutableStateOf("Duel") }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tensor G5 TPU + 8-Core ARMv9 CPU Center", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    "Duel" to "6-TPU vs CPU Duel",
                    "CPU" to "8-Core DSP & Crypto",
                    "Sweep" to "8-Core Fast /24 Sweep"
                ).forEach { (id, label) ->
                    FilterChip(selected = tab == id, onClick = { tab = id }, label = { Text(label) })
                }
            }

            when (tab) {
                "Duel" -> {
                    Text(cc.duelStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { vm.runSixEngineTpuVsCpuDuel() }, enabled = !cc.duelRunning) {
                        Text(if (cc.duelRunning) "Running 6-Engine NPU vs CPU Duel…" else "Run 6-TPU vs ARMv9 CPU Duel")
                    }
                    if (cc.duelSummary.isNotEmpty()) {
                        Text(cc.duelSummary, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    if (cc.duelRows.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        cc.duelRows.forEach { row ->
                            Text(row.engineName, style = MaterialTheme.typography.labelLarge)
                            Text(
                                "${row.npuBackend}: ${"%.2f".format(row.npuP50Ms)} ms (${row.npuInfPerSec} inf/s) · " +
                                    "CPU XNNPACK: ${"%.2f".format(row.cpuP50Ms)} ms · Ratio: ${"%.2f".format(row.speedupX)}×",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }

                "CPU" -> {
                    val cb = cc.cpuBench
                    Text(cb.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.runCpuComputeSuite() }, enabled = !cb.running) {
                            Text(if (cb.running) "Running 8-Core Suite…" else "Run 8-Core FFT + Crypto Suite")
                        }
                        OutlinedButton(onClick = { vm.refreshCpuTopology() }) { Text("Refresh Clocks") }
                    }
                    if (cb.summary.isNotEmpty()) {
                        Text(cb.summary, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    if (cb.cores.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("Live Tensor G5 ARMv9 CPU Clusters (${cb.cores.size} cores):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        cb.cores.chunked(2).forEach { pair ->
                            Text(
                                pair.joinToString("   |   ") { c ->
                                    "cpu${c.coreIndex} ${c.cluster}: ${if (c.curMhz > 0) "${c.curMhz}/${c.maxMhz} MHz" else "max ${c.maxMhz} MHz"}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                "Sweep" -> {
                    val sw = cc.fastSweep
                    Text(sw.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { vm.runFastParallelLanSweep() }, enabled = !sw.running) {
                        Text(if (sw.running) "Sweeping /24 Across 8 Cores…" else "Run 8-Core Fast /24 LAN Sweep")
                    }
                    sw.error?.let { DiagnosticNotice("SWEEP", it) }
                    if (sw.hosts.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("Active Service Hosts on ${sw.subnetPrefix} (${sw.hosts.size} found):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        sw.hosts.take(18).forEach { h ->
                            Text(
                                "• ${h.ip} (${h.fastestRttMs} ms) — Open TCP: ${h.openPorts.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TpuTriageCard(
    title: String,
    subtitle: String,
    buttonLabel: String,
    result: TpuTriageResult,
    running: Boolean,
    onRun: () -> Unit
) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f),
        tonalElevation = 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(result.backendLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onRun, enabled = !running) {
                Text(if (running) "Inferring on Tensor G5…" else buttonLabel)
            }
            result.error?.let { DiagnosticNotice("TPU", it) }
            if (result.classScores.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text("${result.topLabel} (${result.confidencePct}% · ${"%.2f".format(result.inferenceMs)} ms)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("${result.primaryScoreLabel}: ${result.primaryScorePct}% · ${result.secondaryScoreLabel}: ${result.secondaryScorePct}%", style = MaterialTheme.typography.bodySmall)
                result.classScores.take(3).forEach { (lbl, prob) ->
                    Text("$lbl — ${(prob * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                    LinearProgressIndicator(progress = { prob.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
fun WirelessRfTpuCard(
    wifiRows: List<WifiObservation> = emptyList(),
    wifiConn: WifiConnection? = null,
    roaming: WifiRoamingSnapshot? = null,
    cellBatch: CellBatch? = null,
    cellSignal: SignalReport? = null
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(TpuTriageResult(engineTitle = "TPU #4 Wireless RF Brain")) }

    Column(Modifier.fillMaxWidth()) {
        TpuTriageCard(
            title = "Tensor G5 Wireless RF & Security Brain (TPU #4)",
            subtitle = "Fuses live Wi-Fi & 5G/LTE telemetry (48 features) on Tensor G5 NPU (~0.9 ms) to classify congestion, attenuation, rogue-AP, or cellular anomaly patterns — then unloads to 0.00 mW.",
            buttonLabel = "Run Tensor G5 Wireless Triage",
            result = result,
            running = running,
            onRun = {
                running = true
                scope.launch {
                    val features = AtlasTpuEngines.extractWirelessFeatures(wifiRows, wifiConn, roaming, cellBatch, cellSignal)
                    val next = withContext(Dispatchers.Default) {
                        AtlasTpuEngines.runOneShot(
                            context = ctx,
                            engineTitle = "TPU #4 Wireless RF Brain",
                            g5Asset = AtlasTpuEngines.WIRELESS_G5,
                            cpuAsset = AtlasTpuEngines.WIRELESS_CPU,
                            cachePrefix = "atlas_wireless_tpu",
                            features = features,
                            labels = AtlasTpuEngines.WIRELESS_LABELS,
                            primaryScoreLabel = "RF Health",
                            secondaryScoreLabel = "RF Risk"
                        )
                    }
                    result = next
                    running = false
                }
            }
        )
        WhatIsThisButton(AtlasToolGuide.TPU_WIRELESS_BRAIN)
    }
}

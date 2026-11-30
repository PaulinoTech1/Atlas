package dev.paulinotech.atlas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.tpu.RfBrainUiState
import dev.paulinotech.atlas.tpu.TpuBackendKind

@Composable
fun RfBrainCard(
    state: RfBrainUiState,
    onRunSelfTest: () -> Unit,
    onRelease: () -> Unit,
    compact: Boolean = false
) {
    val active = state.backend != TpuBackendKind.UNLOADED
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("tpu-rf-brain-card"),
        shape = MaterialTheme.shapes.medium,
        tonalElevation = if (active) 3.dp else 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text("Tensor G5 TPU · RF Brain", style = MaterialTheme.typography.titleMedium)
                Surface(
                    color = if (state.backend == TpuBackendKind.TENSOR_G5_NPU)
                        MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        state.backend.label,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Text(state.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            val metricsLine = buildList {
                if (state.modelBytes > 0L) add("${"%.2f".format(state.modelBytes / 1048576f)} MiB SRAM-resident INT8")
                state.p50LatencyMs?.let { add("p50 ${"%.2f".format(it)} ms") }
                if (state.totalInferences > 0L) add("${state.totalInferences} inferences")
            }.joinToString(" · ")
            if (metricsLine.isNotEmpty()) {
                Text(metricsLine, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }

            state.activeResult?.let { res ->
                Text(
                    "Signal archetype: ${res.topArchetype} (${(res.topConfidence * 100).toInt()}%) · " +
                        "Denoised RSSI ${res.denoisedRssiDbm} dBm",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (!compact) {
                    RiskMeterRow("BLE spam / flood risk", res.bleSpamRisk)
                    RiskMeterRow("Tracker persistence", res.trackerPersistenceRisk)
                    RiskMeterRow("Wi-Fi anomaly / congestion", res.wifiAnomalyRisk)
                    RiskMeterRow("Cellular signal / RAT risk", res.cellularAnomalyRisk)
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = onRunSelfTest, enabled = !state.busy, modifier = Modifier.testTag("tpu-self-test-btn")) {
                    Text(if (state.busy) "Running TPU…" else "Run TPU self-test (50×)")
                }
                if (active) {
                    OutlinedButton(onClick = onRelease, enabled = !state.busy) {
                        Text("Unload TPU (0 mW)")
                    }
                }
            }
            WhatIsThisButton(AtlasToolGuide.RF_BRAIN_TPU)
        }
    }
}

@Composable
private fun RiskMeterRow(label: String, score: Float) {
    val pct = (score.coerceIn(0f, 1f) * 100).toInt()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text("$pct%", style = MaterialTheme.typography.labelSmall)
        }
        LinearProgressIndicator(
            progress = { score.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

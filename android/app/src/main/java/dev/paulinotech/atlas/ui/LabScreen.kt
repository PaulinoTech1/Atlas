package dev.paulinotech.atlas.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.lab.FieldSnapshotNotebook
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerLabMonitor
import dev.paulinotech.atlas.acquisition.lab.WaveShape
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.security.AtlasBiometricGate
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.tpu.TpuBackendKind
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lab groups. [experimental] groups are hidden until the user turns on "Experimental tools":
 * Thermal & Power relies on a companion app and estimated values, Generators transmit
 * (audio tones, IR and optical Morse), and Silicon is low-level probing. None of them is part
 * of the verified feature set, so they are not shown by default.
 */
internal enum class LabCategory(val label: String, val experimental: Boolean = false) {
    ALL("All"),
    NET_OPS("NetOps / IT"),
    BLUE_TEAM("Blue Team"),
    THERMAL("Thermal & Power", experimental = true),
    RF_TPU("RF & TPU"),
    SENSORS("Sensors"),
    TOOLS_QR("Tools & QR"),
    NET_CRYPTO("Net & Crypto"),
    GENERATORS("Generators", experimental = true),
    SILICON("Silicon", experimental = true);

    companion object {
        /** Groups offered as filter chips for the current experimental setting. */
        fun visible(showExperimental: Boolean): List<LabCategory> = entries.filter { showExperimental || !it.experimental }

        /** The selected group, falling back to All when it is hidden or unknown. */
        fun resolve(label: String, showExperimental: Boolean): LabCategory =
            visible(showExperimental).firstOrNull { it.label == label } ?: ALL

        /** Whether tools of [cat] are listed while [active] is the selected filter. */
        fun shows(active: LabCategory, cat: LabCategory, showExperimental: Boolean): Boolean =
            (showExperimental || !cat.experimental) && (active == ALL || active == cat)
    }
}

fun LazyListScope.hardwareLabContent(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    micPermissionGranted: Boolean,
    advertisePermissionGranted: Boolean,
    locationPermissionGranted: Boolean = false,
    nearbyWifiPermissionGranted: Boolean = false,
    rangingPermissionGranted: Boolean = false,
    cameraPermissionGranted: Boolean = false,
    onRequestMicPermission: () -> Unit,
    onRequestAdvertisePermission: () -> Unit,
    onRequestLocationPermission: () -> Unit = {},
    onRequestNearbyWifiPermission: () -> Unit = {},
    onRequestRangingPermission: () -> Unit = {},
    onRequestCameraPermission: () -> Unit = {},
    selectedCategory: String = "All",
    onSelectCategory: (String) -> Unit = {},
    showExperimental: Boolean = false,
    onShowExperimentalChange: (Boolean) -> Unit = {}
) {
    val activeCat = LabCategory.resolve(selectedCategory, showExperimental)
    fun show(cat: LabCategory) = LabCategory.shows(activeCat, cat, showExperimental)

    item(key = "lab-intro") {
        val airGap by AtlasSecurityGuards.airGapMode.collectAsState()
        val noiseSnapshot = remember(
            state.thermalPower.chargeSource, state.thermalPower.powerWatts, state.thermalPower.running, state.thermalPower.imuDieTempC,
            state.emf.running, state.compass.running, state.signalGen.playing, state.acoustic.running, state.spl.running,
            state.vibration.running, state.morse.transmitting, state.opticalEnv.running, state.tripwire.armed,
            state.beacon.active, state.wifiAware.active, state.arduino.connected, state.tpuBench.running, state.computeCenter.duelRunning
        ) {
            dev.paulinotech.atlas.acquisition.lab.PhoneSelfNoiseArbitrator.evaluate(state)
        }
        ItemColumn {
            SectionTitle("Pixel Hardware Lab")
            Text(
                "Tools that read this Pixel's own sensors and radios and run small models on its Tensor G5 NPU, with the source of every value shown. Experimental tools are hidden until you turn them on.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (noiseSnapshot.advisories.isNotEmpty()) {
                Surface(
                    Modifier.fillMaxWidth().testTag("lab-self-noise-banner"),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Chassis Self-Noise Monitor: ${noiseSnapshot.overallQuality}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        noiseSnapshot.advisories.take(4).forEach { adv ->
                            Text(
                                "• [${adv.severity.name}] ${adv.source} → ${adv.affected}: ${adv.detail} (${adv.mitigation})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = airGap,
                    onClick = { vm.setAirGapMode(!airGap) },
                    label = { Text(if (airGap) "App TX/Net Lock: ON" else "App TX/Net Lock: OFF") }
                )
                LabCategory.visible(showExperimental).forEach { cat ->
                    FilterChip(
                        selected = activeCat == cat,
                        onClick = { onSelectCategory(cat.label) },
                        label = { Text(cat.label) }
                    )
                }
                FilterChip(
                    selected = showExperimental,
                    onClick = { onShowExperimentalChange(!showExperimental) },
                    label = { Text(if (showExperimental) "Experimental tools: ON" else "Experimental tools: OFF") },
                    modifier = Modifier.testTag("lab-experimental-toggle")
                )
            }
        }
    }

    if (show(LabCategory.NET_OPS)) {
        item(key = "lab-netops-tpu") {
            LabToolWithGuide(AtlasToolGuide.TPU_NETOPS_BRAIN) {
                TpuTriageCard(
                    title = "Tensor G5 NetOps & Security Triage",
                    subtitle = "Fuses your latest Gateway/ISP latency, HTTP waterfall, TLS, OWASP headers, DNS hygiene & NTP probes on Tensor G5 NPU (~0.9 ms) to diagnose root cause — then releases the models.",
                    buttonLabel = "Run Tensor G5 NetOps Triage",
                    result = state.netOpsTpu,
                    running = state.netOpsTpuBusy,
                    onRun = { vm.runNetOpsTriageTpu() }
                )
            }
        }
        item(key = "lab-netops-subnet") { LabToolWithGuide(AtlasToolGuide.NETOPS_SUBNET_CALC) { SubnetCalculatorCard(vm, state) } }
        item(key = "lab-netops-latency") { LabToolWithGuide(AtlasToolGuide.NETOPS_SPLIT_LATENCY) { SplitLatencyWaterfallCard(vm, state) } }
        item(key = "lab-netops-mdns") { LabToolWithGuide(AtlasToolGuide.NETOPS_MDNS_SSDP) { ServiceDiscoveryBrowserCard(vm, state) } }
        item(key = "lab-netops-egress") { LabToolWithGuide(AtlasToolGuide.NETOPS_EGRESS_RDAP) { PublicEgressRdapCard(vm, state) } }
        item(key = "lab-netops-sysadmin") { LabToolWithGuide(AtlasToolGuide.NETOPS_WOL_NTP_BANNER) { WolNtpBannerCard(vm, state) } }
        item(key = "lab-netops-ref") { LabToolWithGuide(AtlasToolGuide.NETOPS_OFFLINE_REF) { OfflineItReferenceCard(vm, state) } }
    }
    if (show(LabCategory.BLUE_TEAM)) {
        item(key = "lab-security-dossier") { LabToolWithGuide(AtlasToolGuide.SECURITY_DOSSIER) { SecurityDossierCard(vm, state) } }
        item(key = "lab-bt-tls") { LabToolWithGuide(AtlasToolGuide.BLUE_TEAM_TLS) { TlsAuditorCard(vm, state) } }
        item(key = "lab-bt-http") { LabToolWithGuide(AtlasToolGuide.BLUE_TEAM_HTTP_OWASP) { HttpHeaderAuditorCard(vm, state) } }
        item(key = "lab-bt-dns") { LabToolWithGuide(AtlasToolGuide.BLUE_TEAM_DNS_HYGIENE) { DnsHygieneCard(vm, state) } }
        item(key = "lab-bt-offline") { LabToolWithGuide(AtlasToolGuide.BLUE_TEAM_OFFLINE_POSTURE) { OfflineBlueTeamToolkitCard(vm, state) } }
    }
    if (show(LabCategory.THERMAL)) {
        item(key = "lab-thermal-power") { LabToolWithGuide(AtlasToolGuide.THERMAL_WATTMETER) { ThermalPowerLabCard(vm, state) } }
    }
    if (show(LabCategory.RF_TPU)) {
        item(key = "lab-compute-center") { LabToolWithGuide(AtlasToolGuide.COMPUTE_TPU_CPU_CENTER) { HeterogeneousComputeCenterCard(vm, state) } }
        item(key = "lab-env-fusion-tpu") {
            LabToolWithGuide(AtlasToolGuide.TPU_ENV_FUSION) {
                TpuTriageCard(
                    title = "Tensor G5 Multi-Sensor Environment Fusion",
                    subtitle = "Fuses live Magnetometer EMF, Thermal/Wattmeter, Optical/Flicker, Barometer, Vibration & SPL on Tensor G5 NPU (~0.9 ms) to classify server racks, power conduits, or concealed electronics.",
                    buttonLabel = "Run Tensor G5 Sensor-Fusion Scan",
                    result = state.envFusionTpu,
                    running = state.envFusionBusy,
                    onRun = { vm.runEnvFusionTpu() }
                )
            }
        }
        item(key = "lab-tpu-bench") { LabToolWithGuide(AtlasToolGuide.TPU_TRIPLE_BENCH) { TpuTripleBenchCard(vm, state) } }
        item(key = "lab-acoustic") { LabToolWithGuide(AtlasToolGuide.ACOUSTIC_TPU) { AcousticTpuCard(vm, state, micPermissionGranted, onRequestMicPermission) } }
        item(key = "lab-gnss") { LabToolWithGuide(AtlasToolGuide.GNSS_SKYPLOT) { GnssSkyplotCard(vm, state, locationPermissionGranted, onRequestLocationPermission) } }
        item(key = "lab-ranging") { LabToolWithGuide(AtlasToolGuide.UNIFIED_RANGING) { PixelRangingCard(vm, state, rangingPermissionGranted, onRequestRangingPermission) } }
        item(key = "lab-wifi-aware") { LabToolWithGuide(AtlasToolGuide.WIFI_AWARE_NAN) { WifiAwareNanCard(vm, state, nearbyWifiPermissionGranted, onRequestNearbyWifiPermission) } }
        item(key = "lab-ble-beacon") { LabToolWithGuide(AtlasToolGuide.BLE_BEACON_SANDBOX) { BleBeaconSandboxCard(vm, state, advertisePermissionGranted, onRequestAdvertisePermission) } }
    }
    if (show(LabCategory.SENSORS)) {
        item(key = "lab-spl") { LabToolWithGuide(AtlasToolGuide.ACOUSTIC_SPL_RT60) { AcousticSplCard(vm, state, micPermissionGranted, onRequestMicPermission) } }
        item(key = "lab-compass") { LabToolWithGuide(AtlasToolGuide.COMPASS_CLINOMETER) { CompassClinometerCard(vm, state) } }
        item(key = "lab-tripwire") { LabToolWithGuide(AtlasToolGuide.PROXIMITY_TRIPWIRE) { ProximityTripwireCard(vm, state) } }
        item(key = "lab-vibration") { LabToolWithGuide(AtlasToolGuide.VIBRATION_TPU) { VibrationFftCard(vm, state) } }
        item(key = "lab-ir-camera") { LabToolWithGuide(AtlasToolGuide.IR_CAMERA_DETECTOR) { IrCameraDetectorCard(vm, state, cameraPermissionGranted, onRequestCameraPermission) } }
        item(key = "lab-emf") { LabToolWithGuide(AtlasToolGuide.EMF_MAGNETOMETER) { EmfDetectorCard(vm, state) } }
        item(key = "lab-optical-env") { LabToolWithGuide(AtlasToolGuide.OPTICAL_BARO_ENV) { OpticalEnvCard(vm, state) } }
    }
    if (show(LabCategory.TOOLS_QR)) {
        item(key = "lab-arduino-uno") { LabToolWithGuide(AtlasToolGuide.ARDUINO_UNO_OTG) { ArduinoUnoExtensionCard(vm, state) } }
        item(key = "lab-notebook") { LabToolWithGuide(AtlasToolGuide.FIELD_NOTEBOOK) { FieldNotebookCard(vm, state) } }
        item(key = "lab-qr-nfc") { LabToolWithGuide(AtlasToolGuide.QR_NFC_BRIDGE) { QrBarcodeNfcBridgeCard(vm, state, cameraPermissionGranted, onRequestCameraPermission) } }
        item(key = "lab-usb-audio") { LabToolWithGuide(AtlasToolGuide.USB_AUDIO_INSPECTOR) { UsbAudioInspectorCard(vm, state) } }
    }
    if (show(LabCategory.NET_CRYPTO)) {
        item(key = "lab-titan-suite") { LabToolWithGuide(AtlasToolGuide.TITAN_M2_SUITE) { TitanM2SecuritySuiteCard(vm, state) } }
        item(key = "lab-net-toolkit") { LabToolWithGuide(AtlasToolGuide.NETWORK_TOOLKIT) { NetworkToolkitCard(vm, state) } }
        item(key = "lab-titan-m2") { LabToolWithGuide(AtlasToolGuide.TITAN_CRYPTO_TOOLS) { TitanStrongBoxCard(vm, state) } }
    }
    if (show(LabCategory.GENERATORS)) {
        item(key = "lab-siggen") { LabToolWithGuide(AtlasToolGuide.SIGNAL_GENERATOR) { SignalGeneratorCard(vm, state) } }
        item(key = "lab-morse") { LabToolWithGuide(AtlasToolGuide.OPTICAL_MORSE_TX) { OpticalMorseCard(vm, state) } }
    }
    if (show(LabCategory.SILICON)) {
        item(key = "lab-silicon") { LabToolWithGuide(AtlasToolGuide.PIXEL_SILICON_PROBE) { PixelSiliconCard(vm, state) } }
    }
}

@Composable
private fun LabToolWithGuide(guide: AtlasToolGuide, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        content()
        WhatIsThisButton(guide)
    }
}

@Composable
private fun ThermalPowerLabCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val tp = state.thermalPower
    val f = tp.useFahrenheit
    Surface(Modifier.fillMaxWidth().testTag("lab-thermal-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Thermal Sensors & Live Wattmeter", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (tp.running) ThermalPowerLabMonitor.formatTemp(tp.imuDieTempC ?: tp.baroDieTempC ?: tp.batteryTempC, f) else "Idle",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(tp.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (tp.running) {
                Text(
                    "IMU Die (ICM45631): ${ThermalPowerLabMonitor.formatTemp(tp.imuDieTempC, f)} · " +
                        "Baro Die (SPL07003): ${ThermalPowerLabMonitor.formatTemp(tp.baroDieTempC, f)} · " +
                        "Battery: ${ThermalPowerLabMonitor.formatTemp(tp.batteryTempC, f)}",
                    style = MaterialTheme.typography.bodySmall
                )
                val gradStr = tp.thermalGradientC?.let { "ΔT (IMU−Bat): ${if (it >= 0f) "+" else ""}${"%.2f".format(it)} °C" } ?: ""
                val slopeStr = tp.tempSlopeCPerMin?.let { " · Rate: ${if (it >= 0f) "+" else ""}${"%.2f".format(it)} °C/min" } ?: ""
                if (gradStr.isNotEmpty() || tp.throttleSummary.isNotEmpty()) {
                    Text("$gradStr$slopeStr${if (tp.throttleSummary.isNotEmpty()) " · ${tp.throttleSummary}" else ""}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                // Live Power / Battery Forensics readout
                val wStr = tp.powerWatts?.let { "${"%.2f".format(abs(it))} W (${if (it > 0f && tp.chargeSource != "Discharging") "IN" else "OUT"})" } ?: "—"
                val maStr = tp.currentMa?.let { "${"%.0f".format(it)} mA" } ?: "—"
                val vStr = tp.voltageV?.let { "${"%.3f".format(it)} V" } ?: "—"
                val cycStr = tp.cycleCount?.let { " · $it cycles" } ?: ""
                val mahStr = tp.chargeCounterMah?.let { " · $it mAh" } ?: ""
                Text("Power: $wStr · $maStr @ $vStr · ${tp.chargeSource} (${tp.batteryPct ?: "—"}%, ${tp.batteryHealth}$mahStr$cycStr)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

                if (tp.tempHistoryC.size >= 2) {
                    val tCol = MaterialTheme.colorScheme.tertiary
                    Canvas(Modifier.fillMaxWidth().height(48.dp)) {
                        val pts = tp.tempHistoryC
                        val mn = (pts.minOrNull() ?: 20f) - 1f
                        val mx = (pts.maxOrNull() ?: 45f).coerceAtLeast(mn + 3f)
                        val span = (mx - mn).coerceAtLeast(1f)
                        val sx = size.width / (pts.size - 1).coerceAtLeast(1)
                        for (i in 0 until pts.size - 1) {
                            val y0 = size.height * (1f - (pts[i] - mn) / span)
                            val y1 = size.height * (1f - (pts[i + 1] - mn) / span)
                            drawLine(tCol, Offset(i * sx, y0), Offset((i + 1) * sx, y1), strokeWidth = 2.dp.toPx())
                        }
                    }
                }
            }

            if (tp.hasMlx90632Hardware) {
                Text(
                    "Melexis MLX90632 rear non-contact IR sensor detected (Android restricts raw FIR permission to Google's signed Thermometer app on unrooted stock Pixels).",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (tp.running) {
                    Button(onClick = vm::stopThermalPower) { Text("Stop thermal lab") }
                } else {
                    Button(onClick = vm::startThermalPower) { Text("Start thermal & wattmeter") }
                }
                FilterChip(selected = f, onClick = vm::toggleThermalUnit, label = { Text(if (f) "°F" else "°C") })
                if (tp.pixelThermometerInstalled) {
                    OutlinedButton(onClick = { vm.launchPixelThermometer() }) { Text("Open Pixel MLX90632 IR") }
                }
            }
        }
    }
}

@Composable
private fun TpuTripleBenchCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val b = state.tpuBench
    Surface(Modifier.fillMaxWidth().testTag("lab-tpu-bench-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Tensor G5 Triple-TPU Benchmark", style = MaterialTheme.typography.titleMedium)
                Text(if (b.running) "RUNNING" else "IDLE", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(b.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (b.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (b.summaryLine.isNotEmpty()) {
                Text(b.summaryLine, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            b.rows.forEach { r ->
                Text(
                    "${r.engineName} · ${r.backendLabel} · p50 ${"%.2f".format(r.p50Ms)} ms · p95 ${"%.2f".format(r.p95Ms)} ms · ${r.throughputInfPerSec} inf/s",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            b.error?.let { DiagnosticNotice("TPU", it) }
            Button(onClick = vm::runTpuTripleBenchmark, enabled = !b.running) {
                Text(if (b.running) "Benchmarking 3 TPU engines…" else "Run 3-Engine Tensor G5 Benchmark")
            }
        }
    }
}

@Composable
private fun CompassClinometerCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val c = state.compass
    val heading = c.trueHeadingDeg ?: c.magneticHeadingDeg
    Surface(Modifier.fillMaxWidth().testTag("lab-compass-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("360° Compass & Azimuth Clinometer", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (c.running) "${heading.toInt()}° ${c.cardinalLabel}" else "Idle",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (c.running) {
                val trueTag = c.declinationDeg?.let { "True North (decl ${"%.1f".format(it)}°)" } ?: "Magnetic North (start GNSS for True North)"
                Text("$trueTag · Pitch ${"%.1f".format(c.pitchDeg)}° · Roll ${"%.1f".format(c.rollDeg)}° · |B| ${"%.1f".format(c.fieldStrengthUt)} µT",
                    style = MaterialTheme.typography.bodySmall)
                if (c.magneticAnomalyWarning) {
                    DiagnosticNotice("MAG", "Magnetic distortion detected (${"%.1f".format(c.fieldStrengthUt)} µT) — move away from metal/magnets.")
                }
                c.lockedTargetDeg?.let { target ->
                    val d = c.turnDeltaDeg ?: 0f
                    val dir = when {
                        abs(d) < 3f -> "ON TARGET ✓"
                        d > 0f -> "Turn RIGHT ${d.toInt()}°"
                        else -> "Turn LEFT ${(-d).toInt()}°"
                    }
                    Text("Locked Bearing: ${target.toInt()}° · $dir", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                }

                val ringCol = MaterialTheme.colorScheme.outlineVariant
                val northCol = MaterialTheme.colorScheme.tertiary
                val needleCol = MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                    val r = minOf(size.width, size.height) * 0.44f
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    drawCircle(ringCol, r, Offset(cx, cy), style = Stroke(2.dp.toPx()))
                    // Rotate compass dial opposite to heading so North points to real North
                    val northRad = (-heading - 90f) * (PI / 180.0)
                    val nx = cx + (r * 0.85f * cos(northRad)).toFloat()
                    val ny = cy + (r * 0.85f * sin(northRad)).toFloat()
                    val sx = cx - (r * 0.55f * cos(northRad)).toFloat()
                    val sy = cy - (r * 0.55f * sin(northRad)).toFloat()
                    drawLine(northCol, Offset(cx, cy), Offset(nx, ny), strokeWidth = 4.dp.toPx())
                    drawLine(ringCol, Offset(cx, cy), Offset(sx, sy), strokeWidth = 2.5.dp.toPx())
                    // Fixed lubber line at top (phone pointing direction)
                    drawLine(needleCol, Offset(cx, cy - r - 6f), Offset(cx, cy - r + 14f), strokeWidth = 3.dp.toPx())
                    // Locked target marker
                    c.lockedTargetDeg?.let { target ->
                        val tRad = ((target - heading) - 90f) * (PI / 180.0)
                        val tx = cx + (r * 0.92f * cos(tRad)).toFloat()
                        val ty = cy + (r * 0.92f * sin(tRad)).toFloat()
                        drawCircle(needleCol, 5.dp.toPx(), Offset(tx, ty))
                    }
                }
            } else {
                Text("MMC5616 + Geomagnetic Rotation Vector compass with True-North declination, bearing lock & EMF anomaly alert.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.running) {
                    Button(onClick = vm::stopCompass) { Text("Stop compass") }
                    OutlinedButton(onClick = vm::toggleCompassLock) {
                        Text(if (c.lockedTargetDeg == null) "Lock bearing" else "Clear lock")
                    }
                } else {
                    Button(onClick = vm::startCompass) { Text("Start 360° compass") }
                }
            }
        }
    }
}

@Composable
private fun ProximityTripwireCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val tw = state.tripwire
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(tw.tripCount) {
        if (tw.armed && tw.tripCount > 0) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    Surface(Modifier.fillMaxWidth().testTag("lab-tripwire-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Proximity Tripwire & Light Kelvin (CCT)", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (tw.armed) "${tw.tripCount} trips" else "Standby",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (tw.proximityNear) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
            Text(tw.lastTripReason, style = MaterialTheme.typography.bodySmall)
            if (tw.armed) {
                Text(
                    "Proximity: ${if (tw.proximityNear) "NEAR / BLOCKED" else "Clear"} (${tw.proximityCm?.let { "${"%.1f".format(it)} cm" } ?: "—"}) · " +
                        "Light CCT: ${tw.cctKelvin?.let { "${it}K" } ?: "—"} (${tw.lightSourceLabel})",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary
                )
                Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                    drawRect(Color(tw.redNorm, tw.greenNorm, tw.blueNorm, 1f), Offset.Zero, size)
                }
                tw.recentEvents.take(5).forEach { ev ->
                    Text("• $ev", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tw.armed) {
                    Button(onClick = vm::stopTripwire) { Text("Disarm tripwire") }
                    OutlinedButton(onClick = vm::resetTripwire) { Text("Clear trips") }
                } else {
                    Button(onClick = vm::startTripwire) { Text("Arm tripwire & CCT meter") }
                }
            }
        }
    }
}

@Composable
private fun NetworkToolkitCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val net = state.netToolkit
    var hostInput by rememberSaveable { mutableStateOf("1.1.1.1") }
    var visibleHosts by rememberSaveable { mutableIntStateOf(12) }
    Surface(Modifier.fillMaxWidth().testTag("lab-net-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Wi-Fi 7 PHY · Ping · DNS · LAN Sweeper", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = vm::refreshNetworkToolkit) { Text("Refresh") }
            }
            Text(net.linkSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Text(
                "IPv4: ${net.localIpv4 ?: "—"} · GW: ${net.gatewayIp ?: "—"} · MTU: ${net.mtu ?: "—"} · DNS: ${net.dnsServers.joinToString().ifEmpty { "—" }}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = hostInput, onValueChange = { hostInput = it.take(64) },
                label = { Text("Host or IP for Ping / DNS") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { vm.runPing(hostInput) }, enabled = !net.pingBusy) { Text(if (net.pingBusy) "Pinging…" else "Ping (5×)") }
                net.gatewayIp?.let { gw ->
                    OutlinedButton(onClick = { hostInput = gw; vm.runPing(gw) }, enabled = !net.pingBusy) { Text("Ping GW") }
                }
                OutlinedButton(onClick = { vm.runDnsLookup(hostInput) }, enabled = !net.dnsBusy) { Text("DNS Lookup") }
                OutlinedButton(onClick = vm::runLanSweep, enabled = !net.sweepBusy) { Text(if (net.sweepBusy) "Sweeping /24…" else "Sweep LAN /24") }
            }
            if (net.pingResult.isNotEmpty()) Text("PING: ${net.pingResult}", style = MaterialTheme.typography.bodySmall)
            if (net.dnsResult.isNotEmpty()) Text("DNS: ${net.dnsResult}", style = MaterialTheme.typography.bodySmall)
            if (net.sweepStatus.isNotEmpty()) Text(net.sweepStatus, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            if (net.sweepHosts.isNotEmpty()) {
                net.sweepHosts.take(visibleHosts).forEach { h ->
                    val namePart = h.hostName?.let { " ($it)" } ?: ""
                    Text("• ${h.ip}$namePart · ${h.rttMs} ms", style = MaterialTheme.typography.bodySmall)
                }
                if (net.sweepHosts.size > visibleHosts) {
                    OutlinedButton(onClick = { visibleHosts = net.sweepHosts.size }) { Text("Show all (${net.sweepHosts.size})") }
                }
            }
        }
    }
}

@Composable
private fun TitanStrongBoxCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val t = state.titan
    val ctx = LocalContext.current
    fun copy(label: String, txt: String) {
        dev.paulinotech.atlas.security.AtlasSecurityGuards.copyToClipboard(ctx, label, txt, sensitive = true)
    }
    Surface(Modifier.fillMaxWidth().testTag("lab-titan-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Titan M2 StrongBox HSM & Crypto Vault", style = MaterialTheme.typography.titleMedium)
                Text(if (t.strongBoxAvailable) "StrongBox ✓" else "TEE", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text("Hardware Security Level: ${t.securityLevelLabel}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(t.attestationSummary, style = MaterialTheme.typography.bodySmall)
            if (t.certChainSummary.isNotEmpty()) {
                Text(t.certChainSummary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            t.error?.let { DiagnosticNotice("HSM", it) }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = vm::runTitanM2Test, enabled = !t.busy) {
                    Text(if (t.busy) "Signing in Titan M2…" else "Run Titan M2 HSM Test")
                }
                OutlinedButton(onClick = { vm.generateSecret("PASS") }) { Text("Gen 24-ch Pass") }
                OutlinedButton(onClick = { vm.generateSecret("HEX256") }) { Text("Gen 256-bit Key") }
                OutlinedButton(onClick = { vm.generateSecret("UUID") }) { Text("Gen UUID") }
            }
            if (t.generatedSecret.isNotEmpty()) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("Secret: ${t.generatedSecret}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    OutlinedButton(onClick = { copy("Atlas Secret", t.generatedSecret) }) { Text("Copy") }
                }
            }
            OutlinedTextField(
                value = t.hashInput, onValueChange = vm::updateHashInput,
                label = { Text("Offline Hash / Base64 Encoder") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Text("SHA-256: ${t.sha256Hex}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Base64: ${t.base64Encoded}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EmfDetectorCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val emf = state.emf
    var geiger by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(geiger, emf.running, emf.deltaUt) {
        if (!geiger || !emf.running || emf.deltaUt < 15f) return@LaunchedEffect
        val strength = ((emf.deltaUt - 15f) / 140f).coerceIn(0f, 1f)
        val intervalMs = (750L - (strength * 620L).toLong()).coerceIn(120L, 750L)
        while (true) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            delay(intervalMs)
        }
    }
    Surface(Modifier.fillMaxWidth().testTag("lab-emf-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Magnetometer · EMF / Coil Detector", style = MaterialTheme.typography.titleMedium)
                Text(if (emf.running) "${"%.1f".format(emf.magnitudeUt)} µT" else "Idle",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("${emf.classification} · Δ|B| ${"%.1f".format(emf.deltaUt)} µT · Peak ${"%.1f".format(emf.peakUt)} µT",
                style = MaterialTheme.typography.bodySmall)
            if (emf.running) {
                Text("X ${"%.1f".format(emf.xUt)} · Y ${"%.1f".format(emf.yUt)} · Z ${"%.1f".format(emf.zUt)} µT",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(progress = { (emf.deltaUt / 150f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                if (emf.historyUt.size >= 2) {
                    val primary = MaterialTheme.colorScheme.primary
                    Canvas(Modifier.fillMaxWidth().height(56.dp)) {
                        val pts = emf.historyUt
                        val maxV = (pts.maxOrNull() ?: 100f).coerceAtLeast(80f)
                        val minV = (pts.minOrNull() ?: 0f).coerceAtMost(maxV - 20f)
                        val span = (maxV - minV).coerceAtLeast(1f)
                        val stepX = size.width / (pts.size - 1).coerceAtLeast(1)
                        for (i in 0 until pts.size - 1) {
                            val y0 = size.height * (1f - (pts[i] - minV) / span)
                            val y1 = size.height * (1f - (pts[i + 1] - minV) / span)
                            drawLine(primary, Offset(i * stepX, y0), Offset((i + 1) * stepX, y1), strokeWidth = 2.dp.toPx())
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (emf.running) {
                    Button(onClick = vm::stopEmf) { Text("Stop EMF") }
                    OutlinedButton(onClick = vm::zeroEmf) { Text("Zero baseline") }
                    FilterChip(selected = geiger, onClick = { geiger = !geiger },
                        label = { Text(if (geiger) "Geiger: ON" else "Geiger: OFF") })
                } else {
                    Button(onClick = vm::startEmf, enabled = emf.available) { Text("Start EMF meter") }
                }
            }
        }
    }
}

@Composable
private fun AcousticTpuCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    micGranted: Boolean,
    onRequestMic: () -> Unit
) {
    val ac = state.acoustic
    Surface(Modifier.fillMaxWidth().testTag("lab-acoustic-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Ultrasonic & Acoustic · Tensor G5 TPU", style = MaterialTheme.typography.titleMedium)
                Surface(
                    color = if (ac.backend == TpuBackendKind.TENSOR_G5_NPU) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(ac.backend.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
            Text(ac.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ac.topClass != "Idle") {
                Text(
                    "${ac.topClass} (${(ac.topConfidence * 100).toInt()}%) · Peak ${ac.peakFreqHz} Hz · " +
                        "18–22 kHz: ${ac.ultrasonicPeakHz} Hz (${"%.0f".format(ac.ultrasonicPeakDb)} dBFS)",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            val normalColor = MaterialTheme.colorScheme.primary
            val ultraColor = MaterialTheme.colorScheme.tertiary
            val bgUltra = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.25f)
            Canvas(Modifier.fillMaxWidth().height(72.dp)) {
                val n = ac.bins64.size.coerceAtLeast(1)
                val barW = size.width / n
                drawRect(bgUltra, Offset(48 * barW, 0f), Size(12 * barW, size.height))
                ac.bins64.forEachIndexed { idx, level ->
                    val h = (level.coerceIn(0f, 1f) * size.height).coerceAtLeast(2f)
                    drawRect(
                        color = if (idx in 48..59) ultraColor else normalColor,
                        topLeft = Offset(idx * barW + 1f, size.height - h),
                        size = Size((barW - 2f).coerceAtLeast(1f), h)
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("0 kHz", style = MaterialTheme.typography.labelSmall)
                Text("12 kHz", style = MaterialTheme.typography.labelSmall)
                Text("18–22 kHz Ultrasonic", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                Text("24 kHz", style = MaterialTheme.typography.labelSmall)
            }
            ac.error?.let { DiagnosticNotice("LAB", it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (ac.running) {
                    Button(onClick = vm::stopAcoustic) { Text("Stop mic analyzer") }
                } else {
                    if (micGranted) {
                        Button(onClick = vm::startAcoustic) { Text("Start 0–24 kHz analyzer") }
                    } else {
                        Button(onClick = onRequestMic) { Text("Allow microphone (RAM-only)") }
                    }
                    OutlinedButton(onClick = vm::runAcousticTpuSelfTest, modifier = Modifier.testTag("lab-audio-tpu-selftest")) {
                        Text("TPU self-test (19.5 kHz)")
                    }
                }
            }
            Text("Processes 48 kHz frames in RAM only; never records or saves audio. The model is released automatically on stop.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BleBeaconSandboxCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    advertiseGranted: Boolean,
    onRequestAdvertise: () -> Unit
) {
    val beacon = state.beacon
    var major by rememberSaveable { mutableStateOf("100") }
    var minor by rememberSaveable { mutableStateOf("1") }
    Surface(Modifier.fillMaxWidth().testTag("lab-beacon-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("BLE Diagnostic Beacon Sandbox", style = MaterialTheme.typography.titleMedium)
            Text("Broadcasts a non-connectable Atlas test frame (SIG Test Mfg ID 0xFFFF) for up to 60 s to test your own BLE scanners.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(beacon.status, style = MaterialTheme.typography.bodySmall)
            beacon.error?.let { DiagnosticNotice("BEACON", it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = major, onValueChange = { major = it.take(5).filter(Char::isDigit) },
                    label = { Text("Major (0–65535)") }, singleLine = true, enabled = !beacon.active)
                OutlinedTextField(value = minor, onValueChange = { minor = it.take(5).filter(Char::isDigit) },
                    label = { Text("Minor (0–65535)") }, singleLine = true, enabled = !beacon.active)
            }
            val majorValue = major.toIntOrNull()?.takeIf { it in 0..65535 }
            val minorValue = minor.toIntOrNull()?.takeIf { it in 0..65535 }
            if (majorValue == null || minorValue == null) {
                Text("Enter whole numbers from 0 to 65535 for both IDs.", color = MaterialTheme.colorScheme.error)
            }
            if (beacon.active) {
                Button(onClick = vm::stopBeacon) { Text("Stop test beacon") }
            } else if (advertiseGranted) {
                Button(onClick = { vm.startBeacon("Atlas Diagnostic", majorValue!!, minorValue!!) },
                    enabled = majorValue != null && minorValue != null) {
                    Text("Broadcast 60s test beacon")
                }
            } else {
                OutlinedButton(onClick = onRequestAdvertise) { Text("Allow BLE advertise permission") }
            }
        }
    }
}

@Composable
private fun GnssSkyplotCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    locationGranted: Boolean,
    onRequestLocation: () -> Unit
) {
    val gnss = state.gnss
    var visibleSatLimit by rememberSaveable { mutableIntStateOf(10) }
    Surface(Modifier.fillMaxWidth().testTag("lab-gnss-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("GNSS Satellite Skyplot · L1 / L5", style = MaterialTheme.typography.titleMedium)
                Text(if (gnss.running) "${gnss.usedInFixCount}/${gnss.satellites.size} fix" else "Idle",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(gnss.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (gnss.fixLat != null && gnss.fixLon != null) {
                val alt = gnss.fixAltMeters?.let { " · Alt ${"%.1f".format(it)} m" } ?: ""
                val acc = gnss.fixAccuracyMeters?.let { " · ±${"%.1f".format(it)} m" } ?: ""
                val ttff = gnss.ttffSeconds?.let { " · TTFF ${"%.1f".format(it)}s" } ?: ""
                Text("FIX: ${"%.5f".format(gnss.fixLat)}, ${"%.5f".format(gnss.fixLon)}$alt$acc$ttff",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            gnss.error?.let { DiagnosticNotice("LAB", it) }

            val ringColor = MaterialTheme.colorScheme.outlineVariant
            val fixColor = MaterialTheme.colorScheme.primary
            val l5Color = MaterialTheme.colorScheme.tertiary
            val trackColor = MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                Text("N (0°)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Canvas(Modifier.fillMaxWidth().height(180.dp)) {
                val radius = (minOf(size.width, size.height) * 0.45f)
                val cx = size.width / 2f
                val cy = size.height / 2f
                val stroke = Stroke(1.2.dp.toPx())
                drawCircle(ringColor, radius, Offset(cx, cy), style = stroke)
                drawCircle(ringColor, radius * 0.66f, Offset(cx, cy), style = stroke)
                drawCircle(ringColor, radius * 0.33f, Offset(cx, cy), style = stroke)
                drawLine(ringColor, Offset(cx - radius, cy), Offset(cx + radius, cy), strokeWidth = 1.dp.toPx())
                drawLine(ringColor, Offset(cx, cy - radius), Offset(cx, cy + radius), strokeWidth = 1.dp.toPx())

                gnss.satellites.forEach { sat ->
                    val r = ((90f - sat.elevationDeg.coerceIn(0f, 90f)) / 90f) * radius
                    val rad = (sat.azimuthDeg - 90f) * (PI / 180.0)
                    val px = cx + (r * cos(rad)).toFloat()
                    val py = cy + (r * sin(rad)).toFloat()
                    val col = when {
                        sat.bandLabel == "L5 / E5a" -> l5Color
                        sat.usedInFix -> fixColor
                        else -> trackColor
                    }
                    if (sat.usedInFix) {
                        drawCircle(col, 5.dp.toPx(), Offset(px, py))
                    } else {
                        drawCircle(col, 4.dp.toPx(), Offset(px, py), style = Stroke(1.5.dp.toPx()))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("W (270°) · Solid = In Fix", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text("L5 / E5a Dual-Freq", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                Text("E (90°)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (gnss.satellites.isNotEmpty()) {
                val byConst = gnss.satellites.groupingBy { it.constellation }.eachCount()
                    .entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key}: ${it.value}" }
                Text(byConst, style = MaterialTheme.typography.bodySmall)
                gnss.satellites.take(visibleSatLimit).forEach { sat ->
                    Text(
                        "${sat.constellation} #${sat.svid} (${sat.bandLabel}) · ${"%.1f".format(sat.cn0DbHz)} dB-Hz · " +
                            "El ${sat.elevationDeg.toInt()}° Az ${sat.azimuthDeg.toInt()}°" + if (sat.usedInFix) " · FIX" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (gnss.satellites.size > visibleSatLimit) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { visibleSatLimit += 15 }) {
                            Text("Show more (${gnss.satellites.size - visibleSatLimit} left)")
                        }
                        OutlinedButton(onClick = { visibleSatLimit = gnss.satellites.size }) {
                            Text("Show all (${gnss.satellites.size})")
                        }
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (gnss.running) {
                    Button(onClick = vm::stopGnss) { Text("Stop GNSS skyplot") }
                } else if (locationGranted) {
                    Button(onClick = vm::startGnss) { Text("Start GNSS skyplot") }
                } else {
                    Button(onClick = onRequestLocation) { Text("Allow Precise Location") }
                }
            }
        }
    }
}

@Composable
private fun PixelRangingCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    rangingGranted: Boolean,
    onRequestRanging: () -> Unit
) {
    val rng = state.ranging
    Surface(Modifier.fillMaxWidth().testTag("lab-ranging-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Android 17 Unified Ranging", style = MaterialTheme.typography.titleMedium)
                Text(if (rng.probing) "LIVE" else "Idle", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("Live hardware probe of Bluetooth 6.0 Channel Sounding, UWB (AoA / channels / DL-TDoA), Wi-Fi STA RTT & Wi-Fi NAN RTT.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(rng.status, style = MaterialTheme.typography.bodySmall)
            rng.error?.let { DiagnosticNotice("LAB", it) }
            rng.technologies.forEach { t ->
                Text(
                    "${if (t.enabled) "✓" else "○"} ${t.name}: ${t.statusLabel} — ${t.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (t.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rng.probing) {
                    Button(onClick = vm::stopRanging) { Text("Stop ranging probe") }
                    OutlinedButton(onClick = vm::probeRanging) { Text("Re-query") }
                } else if (rangingGranted) {
                    Button(onClick = vm::probeRanging, enabled = rng.apiSupported) { Text("Probe BLE 6.0 CS · UWB · RTT") }
                } else {
                    Button(onClick = onRequestRanging) { Text("Allow Ranging permission") }
                }
            }
        }
    }
}

@Composable
private fun WifiAwareNanCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    nearbyWifiGranted: Boolean,
    onRequestNearbyWifi: () -> Unit
) {
    val nan = state.wifiAware
    var msgText by rememberSaveable { mutableStateOf("Atlas NAN hello") }
    Surface(Modifier.fillMaxWidth().testTag("lab-wifi-aware-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Wi-Fi Aware (NAN) Peer Discovery", style = MaterialTheme.typography.titleMedium)
                Text(if (nan.active) "${nan.peers.size} peers" else if (nan.available) "Ready" else "Off",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(nan.capabilitiesSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(nan.status, style = MaterialTheme.typography.bodySmall)
            nan.error?.let { DiagnosticNotice("LAB", it) }
            if (nan.peers.isNotEmpty()) {
                nan.peers.forEach { p ->
                    val dist = p.distanceMm?.let { " · ${"%.2f".format(it / 1000f)} m" } ?: ""
                    Text("• Peer ${p.peerId.toString(16).takeLast(4)} (${p.info})$dist", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (nan.active) {
                OutlinedTextField(
                    value = msgText, onValueChange = { msgText = it.take(120) },
                    label = { Text("Direct P2P NAN message") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            }
            if (nan.messages.isNotEmpty()) {
                nan.messages.take(5).forEach { m ->
                    Text(m, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nan.active) {
                    Button(onClick = vm::stopWifiAware) { Text("Stop NAN") }
                    OutlinedButton(onClick = { vm.sendWifiAwarePing(msgText) }) { Text("Send NAN ping") }
                } else if (nearbyWifiGranted) {
                    Button(onClick = { vm.startWifiAware() }, enabled = nan.supported) { Text("Start Wi-Fi Aware NAN") }
                } else {
                    Button(onClick = onRequestNearbyWifi) { Text("Allow Nearby Wi-Fi Devices") }
                }
            }
        }
    }
}

@Composable
private fun IrCameraDetectorCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    cameraGranted: Boolean,
    onRequestCamera: () -> Unit
) {
    val ir = state.irDetector
    var useFront by rememberSaveable { mutableStateOf(true) }
    Surface(Modifier.fillMaxWidth().testTag("lab-ir-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Near-IR (940 nm) Remote & LED Detector", style = MaterialTheme.typography.titleMedium)
                Text(if (ir.running) "${(ir.hotspotPeak * 100).toInt()}%" else "Idle",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            Text(ir.detectedLabel, style = MaterialTheme.typography.bodySmall,
                color = if (ir.irPulseScore >= 0.28f) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface)
            Text(ir.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ir.error?.let { DiagnosticNotice("LAB", it) }

            if (ir.running && ir.heatmap.size == ir.gridW * ir.gridH) {
                val crossCol = MaterialTheme.colorScheme.tertiary
                Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                    val cw = size.width / ir.gridW
                    val ch = size.height / ir.gridH
                    for (y in 0 until ir.gridH) {
                        for (x in 0 until ir.gridW) {
                            val v = ir.heatmap[y * ir.gridW + x].coerceIn(0f, 1f)
                            val col = when {
                                v < 0.33f -> Color(0.05f, 0.08f + v * 0.9f, 0.20f + v * 1.6f)
                                v < 0.66f -> Color((v - 0.33f) * 3f, 0.40f + (v - 0.33f) * 1.4f, 0.75f - (v - 0.33f) * 1.8f)
                                else -> Color(1.0f, 0.85f - (v - 0.66f) * 1.8f, 0.15f + (v - 0.66f) * 2.4f)
                            }
                            drawRect(col, Offset(x * cw, y * ch), Size(cw + 0.5f, ch + 0.5f))
                        }
                    }
                    if (ir.peakCellX in 0 until ir.gridW && ir.peakCellY in 0 until ir.gridH && ir.hotspotPeak >= 0.35f) {
                        val px = (ir.peakCellX + 0.5f) * cw
                        val py = (ir.peakCellY + 0.5f) * ch
                        drawCircle(crossCol, 10.dp.toPx(), Offset(px, py), style = Stroke(2.dp.toPx()))
                    }
                }
                Text("IR Flicker Pulse: ${(ir.irPulseScore * 100).toInt()}% · Magenta Bias: ${(ir.irChromaBias * 100).toInt()}% · Tip: Front camera has less IR filtering for TV remotes.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = useFront, onClick = {
                    useFront = true
                    if (ir.running) vm.startIrDetector(true)
                }, label = { Text("Front Cam (Best IR)") })
                FilterChip(selected = !useFront, onClick = {
                    useFront = false
                    if (ir.running) vm.startIrDetector(false)
                }, label = { Text("Rear Cam") })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ir.running) {
                    Button(onClick = vm::stopIrDetector) { Text("Stop IR detector") }
                } else if (cameraGranted) {
                    Button(onClick = { vm.startIrDetector(useFront) }) { Text("Start 940 nm IR detector") }
                } else {
                    Button(onClick = onRequestCamera) { Text("Allow Camera (RAM-only IR)") }
                }
            }
        }
    }
}

@Composable
private fun OpticalEnvCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val env = state.opticalEnv
    Surface(Modifier.fillMaxWidth().testTag("lab-optical-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Optical, Barometer & Die Temps", style = MaterialTheme.typography.titleMedium)
                Text(env.pressureHpa?.let { "${"%.2f".format(it)} hPa" } ?: "Idle",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("Unlocks VD6282 Rear Spectral, TMD3743 Color/Lux, SPL07003 Barometer & Die Temp, and ICM45631 Gyro Temp (zero permissions).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (env.running) {
                Text("Front Light: ${env.lux?.let { "${"%.1f".format(it)} lux" } ?: "—"} · Rear Optical: ${env.lightFlickerHint}",
                    style = MaterialTheme.typography.bodySmall)
                if (env.altitudeMeters != null) {
                    val sign = if (env.relativeFloorMeters >= 0f) "+" else ""
                    Text("Altitude: ${"%.1f".format(env.altitudeMeters)} m · Relative Δh: $sign${"%.2f".format(env.relativeFloorMeters)} m",
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "Die Temps — Baro (SPL07003): ${env.baroTempC?.let { "${"%.2f".format(it)} °C" } ?: "—"} · " +
                        "IMU (ICM45631): ${env.gyroTempC?.let { "${"%.2f".format(it)} °C" } ?: "—"}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (env.rearSpectralRaw.isNotEmpty()) {
                    Text("${env.rearSensorName ?: "VD6282"} raw: ${env.rearSpectralRaw.joinToString { "%.1f".format(it) }}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (env.frontColorRaw.isNotEmpty()) {
                    Text("TMD3743 RGB/Clear: ${env.frontColorRaw.joinToString { "%.1f".format(it) }}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (env.running) {
                    Button(onClick = vm::stopOpticalEnv) { Text("Stop env sensors") }
                    OutlinedButton(onClick = vm::zeroElevation) { Text("Zero floor (Δh=0)") }
                } else {
                    Button(onClick = vm::startOpticalEnv) { Text("Start optical & env lab") }
                }
            }
        }
    }
}

@Composable
private fun VibrationFftCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val vib = state.vibration
    Surface(Modifier.fillMaxWidth().testTag("lab-vibration-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Seismometer & Vibration · Tensor G5 TPU", style = MaterialTheme.typography.titleMedium)
                Surface(
                    color = if (vib.tpuBackend == TpuBackendKind.TENSOR_G5_NPU) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(vib.tpuBackend.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
            Text(vib.tpuStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Text("${vib.assessment} · ${"%.1f".format(vib.dominantHz)} Hz (${vib.equivalentRpm} RPM) · " +
                "RMS ${"%.3f".format(vib.rmsMs2)} m/s² · Peak ${"%.2f".format(vib.peakG)} g · " +
                "Level Pitch ${"%.1f".format(vib.pitchDeg)}° / Roll ${"%.1f".format(vib.rollDeg)}°",
                style = MaterialTheme.typography.bodySmall)
            if (vib.tpuClass != "Idle") {
                Text("TPU Mechanical Class: ${vib.tpuClass} (${(vib.tpuConfidence * 100).toInt()}%) · " +
                    "Anomaly ${(vib.anomalyScore * 100).toInt()}% · Rotational ${(vib.rotationalScore * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (vib.running) {
                val barCol = MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(64.dp)) {
                    val n = vib.spectrumBins.size.coerceAtLeast(1)
                    val w = size.width / n
                    vib.spectrumBins.forEachIndexed { idx, v ->
                        val h = (v.coerceIn(0f, 1f) * size.height).coerceAtLeast(2f)
                        drawRect(barCol, Offset(idx * w + 1f, size.height - h), Size((w - 2f).coerceAtLeast(1f), h))
                    }
                }
                Text("Live 256-pt IMU FFT @ ${"%.0f".format(vib.sampleRateHz)} Hz (0 → ${"%.0f".format(vib.sampleRateHz / 2f)} Hz)",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (vib.running) {
                    Button(onClick = vm::stopVibration) { Text("Stop vibration FFT") }
                    OutlinedButton(onClick = vm::resetVibrationPeak) { Text("Reset peak g") }
                } else {
                    Button(onClick = vm::startVibration) { Text("Start 400 Hz vibration TPU") }
                    OutlinedButton(onClick = vm::runVibrationTpuSelfTest, modifier = Modifier.testTag("lab-vib-tpu-selftest")) {
                        Text("TPU self-test (60 Hz motor)")
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalGeneratorCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val gen = state.signalGen
    var freqText by rememberSaveable { mutableStateOf("1000") }
    var shape by rememberSaveable { mutableStateOf(WaveShape.SINE.name) }
    val activeShape = WaveShape.entries.firstOrNull { it.name == shape } ?: WaveShape.SINE

    Surface(Modifier.fillMaxWidth().testTag("lab-siggen-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Audio / Ultrasonic / DTMF Generator", style = MaterialTheme.typography.titleMedium)
            Text(gen.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(440 to "440 Hz", 1000 to "1 kHz", 10000 to "10 kHz", 19500 to "19.5 kHz Ultra").forEach { (hz, lbl) ->
                    FilterChip(
                        selected = freqText == hz.toString(),
                        onClick = {
                            freqText = hz.toString()
                            if (gen.playing) vm.startTone(hz, activeShape)
                        },
                        label = { Text(lbl) }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                WaveShape.entries.forEach { ws ->
                    FilterChip(selected = activeShape == ws, onClick = { shape = ws.name }, label = { Text(ws.label) })
                }
                OutlinedTextField(
                    value = freqText,
                    onValueChange = { freqText = it.take(5).filter(Char::isDigit) },
                    label = { Text("Hz (20–21000)") },
                    singleLine = true
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (gen.playing) Button(onClick = vm::stopTone) { Text("Stop tone") }
                else Button(onClick = { vm.startTone(freqText.toIntOrNull() ?: 1000, activeShape) }) { Text("Play tone") }
            }
            Text("DTMF Telecom Keypad", style = MaterialTheme.typography.titleSmall)
            listOf("123A", "456B", "789C", "*0#D").forEach { rowChars ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowChars.forEach { ch ->
                        OutlinedButton(onClick = { vm.playDtmf(ch) }, modifier = Modifier.weight(1f)) {
                            Text(ch.toString())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OpticalMorseCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val morse = state.morse
    var msg by rememberSaveable { mutableStateOf("SOS ATLAS") }
    var wpm by rememberSaveable { mutableIntStateOf(12) }

    Surface(Modifier.fillMaxWidth().testTag("lab-morse-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Optical Flash Morse Transmitter", style = MaterialTheme.typography.titleMedium)
                Text(if (morse.torchOn) "LED ON" else if (morse.transmitting) "TX" else "Idle",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (morse.torchOn) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(morse.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (morse.encodedMorse.isNotEmpty()) {
                Text(morse.encodedMorse, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            morse.error?.let { DiagnosticNotice("LAB", it) }
            OutlinedTextField(
                value = msg, onValueChange = { msg = it.take(48) },
                label = { Text("Message to flash (A–Z, 0–9)") },
                singleLine = true, enabled = !morse.transmitting, modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(8, 12, 18).forEach { speed ->
                    FilterChip(selected = wpm == speed, onClick = { wpm = speed }, label = { Text("$speed WPM") }, enabled = !morse.transmitting)
                }
            }
            if (morse.transmitting) Button(onClick = vm::stopMorse) { Text("Stop flash TX") }
            else Button(onClick = { vm.startMorse(msg, wpm) }, enabled = msg.isNotBlank()) { Text("Transmit optical Morse") }
        }
    }
}

@Composable
private fun PixelSiliconCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val si = state.silicon
    Surface(Modifier.fillMaxWidth().testTag("lab-silicon-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Pixel Silicon & Radio Inventory", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = vm::refreshSilicon) { Text("Refresh") }
            }
            Text(si.deviceTitle, style = MaterialTheme.typography.bodySmall)
            Text(
                "${si.sensorCount} hardware sensors · Thermal: ${si.thermalStatusLabel}" +
                    (si.thermalHeadroom?.let { " · Headroom ${"%.2f".format(it)}" } ?: ""),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            si.rows.forEach { row ->
                Text(
                    "${if (row.available) "✓" else "✗"} ${row.name} — ${row.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FieldNotebookCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val nb = state.notebook
    var noteText by rememberSaveable { mutableStateOf("") }
    var includeGps by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    fun copyText(label: String, text: String) {
        AtlasSecurityGuards.copyToClipboard(ctx, label, text, sensitive = includeGps)
    }
    Surface(Modifier.fillMaxWidth().testTag("lab-notebook-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("RF & Sensor Field Notebook", style = MaterialTheme.typography.titleMedium)
                Text("${nb.snapshots.size} saved", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(nb.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = noteText, onValueChange = { noteText = it.take(80) },
                label = { Text("Snapshot label / location note") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { vm.captureFieldSnapshot(noteText); noteText = "" }) { Text("Capture Field Snapshot") }
                if (nb.snapshots.isNotEmpty()) {
                    FilterChip(
                        selected = includeGps,
                        onClick = { includeGps = !includeGps },
                        label = { Text(if (includeGps) "Export: GPS Included" else "Export: GPS Redacted") }
                    )
                    OutlinedButton(onClick = { copyText("Atlas Field Report", FieldSnapshotNotebook.exportMarkdown(nb.snapshots, includeGps)) }) { Text("Copy Markdown") }
                    OutlinedButton(onClick = { copyText("Atlas Field JSON", FieldSnapshotNotebook.exportJson(nb.snapshots, includeGps)) }) { Text("Copy JSON") }
                    OutlinedButton(onClick = vm::clearFieldNotebook) { Text("Clear") }
                }
            }
            nb.snapshots.take(5).forEach { s ->
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text("Thermal: ${s.thermalLine}", style = MaterialTheme.typography.labelSmall)
                        Text("RF/Net: ${s.rfNetLine}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Sensors: ${s.sensorLine}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun QrBarcodeNfcBridgeCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    cameraGranted: Boolean,
    onRequestCamera: () -> Unit
) {
    val qr = state.qr
    val ctx = LocalContext.current
    val genIsSecret = remember(qr.genInput) {
        dev.paulinotech.atlas.acquisition.lab.QrBarcodeToolkit.parsePayload(qr.genInput).containsSecret
    }
    val protectQrWindow = (qr.lastScan?.containsSecret == true) || genIsSecret
    DisposableEffect(protectQrWindow) {
        val window = findHostActivity(ctx)?.window
        AtlasSecurityGuards.setSecureWindowToken(window, "qr", protectQrWindow)
        onDispose {
            AtlasSecurityGuards.setSecureWindowToken(window, "qr", false)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            vm.clearSensitiveQrScans()
        }
    }
    Surface(Modifier.fillMaxWidth().testTag("lab-qr-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("QR / Barcode Scanner · Generator · NFC Bridge", style = MaterialTheme.typography.titleMedium)
                Text(if (qr.scanning) "SCANNING" else "Ready", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(qr.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            qr.error?.let { DiagnosticNotice("QR", it) }
            qr.nfcBridgeNotice?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary) }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (qr.scanning) {
                    Button(onClick = vm::stopQrScan) { Text("Stop QR scanner") }
                } else if (cameraGranted) {
                    Button(onClick = vm::startQrScan) { Text("Scan QR / Barcode") }
                } else {
                    Button(onClick = onRequestCamera) { Text("Allow Camera (RAM-only QR)") }
                }
            }

            qr.lastScan?.let { scan ->
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${scan.kind} (${scan.format}): ${scan.title}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text(scan.summary, style = MaterialTheme.typography.bodySmall)
                        if (scan.containsSecret) {
                            Text(
                                "FLAG_SECURE active · Scanned credential is masked by default and scrubbed when leaving this view.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            if (qr.revealSecret) {
                                Text(scan.rawText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (scan.containsSecret) {
                                OutlinedButton(onClick = { vm.setQrSecretRevealed(!qr.revealSecret) }) {
                                    Text(if (qr.revealSecret) "Hide Secret" else "Reveal Secret")
                                }
                                OutlinedButton(onClick = vm::clearSensitiveQrScans) { Text("Clear") }
                            }
                            OutlinedButton(onClick = { vm.cloneToNfcHceVault(scan.title, scan.rawText) }) { Text("Clone to NFC HCE Vault") }
                            if (scan.rawText.startsWith("otpauth://totp/", ignoreCase = true)) {
                                Button(onClick = { vm.importTitanTotp(scan.rawText, scan.title) }) { Text("Import to Titan M2 2FA") }
                            }
                            OutlinedButton(onClick = { vm.updateQrGenerator(scan.rawText) }) { Text("Show as QR") }
                            OutlinedButton(onClick = {
                                AtlasSecurityGuards.copyToClipboard(ctx, "Atlas QR", scan.rawText, sensitive = scan.containsSecret)
                            }) { Text(if (scan.containsSecret) "Copy (30s Masked)" else "Copy") }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = qr.genInput, onValueChange = vm::updateQrGenerator,
                label = { Text("Generate QR (URL, Wi-Fi QR, or text)") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            qr.genMatrix?.let { mat ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    Canvas(Modifier.height(160.dp).fillMaxWidth(0.55f)) {
                        val side = minOf(size.width, size.height)
                        val ox = (size.width - side) / 2f
                        val oy = (size.height - side) / 2f
                        drawRect(Color.White, Offset(ox, oy), Size(side, side))
                        val pad = side * 0.06f
                        val cell = (side - pad * 2f) / mat.size
                        for (y in 0 until mat.size) {
                            for (x in 0 until mat.size) {
                                if (mat.bits[y * mat.size + x]) {
                                    drawRect(Color.Black, Offset(ox + pad + x * cell, oy + pad + y * cell), Size(cell + 0.4f, cell + 0.4f))
                                }
                            }
                        }
                    }
                }
                OutlinedButton(onClick = { vm.cloneToNfcHceVault("QR Export", qr.genInput) }) { Text("Save generated payload to NFC HCE Vault") }
            }
        }
    }
}

@Composable
private fun AcousticSplCard(
    vm: HardwareLabViewModel,
    state: HardwareLabUiState,
    micGranted: Boolean,
    onRequestMic: () -> Unit
) {
    val spl = state.spl
    Surface(Modifier.fillMaxWidth().testTag("lab-spl-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Sound Level Meter (dB SPL) & Room RT60", style = MaterialTheme.typography.titleMedium)
                Text(if (spl.running) "${"%.1f".format(spl.splDb)} dB" else "Idle",
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                if (spl.running) "${spl.noiseLabel} · Min ${"%.0f".format(spl.minDb)} / Avg ${"%.0f".format(spl.avgDb)} / Peak ${"%.0f".format(spl.peakDb)} dB"
                else "Calibrated MEMS dB SPL meter + clap impulse room echo (RT60) estimator. RAM-only, never records audio.",
                style = MaterialTheme.typography.bodySmall
            )
            if (spl.running) {
                Text(spl.roomAcousticLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                LinearProgressIndicator(progress = { ((spl.splDb - 20f) / 95f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                if (spl.historyDb.size >= 2) {
                    val col = MaterialTheme.colorScheme.primary
                    Canvas(Modifier.fillMaxWidth().height(50.dp)) {
                        val pts = spl.historyDb
                        val sx = size.width / (pts.size - 1).coerceAtLeast(1)
                        for (i in 0 until pts.size - 1) {
                            val y0 = size.height * (1f - ((pts[i] - 20f) / 95f).coerceIn(0f, 1f))
                            val y1 = size.height * (1f - ((pts[i + 1] - 20f) / 95f).coerceIn(0f, 1f))
                            drawLine(col, Offset(i * sx, y0), Offset((i + 1) * sx, y1), strokeWidth = 2.dp.toPx())
                        }
                    }
                }
            }
            spl.error?.let { DiagnosticNotice("SPL", it) }
            if (spl.running) {
                Button(onClick = vm::stopSplMeter) { Text("Stop SPL & RT60 meter") }
            } else if (micGranted) {
                Button(onClick = vm::startSplMeter) { Text("Start dB SPL & RT60 meter") }
            } else {
                Button(onClick = onRequestMic) { Text("Allow microphone (RAM-only)") }
            }
        }
    }
}

@Composable
private fun UsbAudioInspectorCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val ua = state.usbAudio
    Surface(Modifier.fillMaxWidth().testTag("lab-usb-audio-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("USB-C Peripherals & Audio/MIDI Routes", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = vm::refreshUsbAudio) { Text("Refresh") }
            }
            Text(ua.summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            if (ua.usbDevices.isEmpty()) {
                Text("USB-C Bus: No external USB peripherals currently attached.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                ua.usbDevices.forEach { d ->
                    Text("• USB: ${d.title} — ${d.detail}", style = MaterialTheme.typography.bodySmall)
                }
            }
            ua.audioRoutes.take(10).forEach { a ->
                Text("• [${a.direction}] ${a.typeLabel}: ${a.name} (${a.ratesSummary})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun findHostActivity(ctx: Context): Activity? {
    var cur: Context? = ctx
    while (cur is ContextWrapper) {
        if (cur is Activity) return cur
        cur = cur.baseContext
    }
    return cur as? Activity
}

@Composable
private fun TitanM2SecuritySuiteCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val ts = state.titanSuite
    var tab by rememberSaveable { mutableStateOf("Attest") }
    var vaultLabel by rememberSaveable { mutableStateOf("") }
    // RAM-only volatile state for secrets/TOTP seeds so they are never serialized into savedInstanceState Bundle!
    var vaultSecret by remember { mutableStateOf("") }
    var totpLabel by rememberSaveable { mutableStateOf("") }
    var totpSecret by remember { mutableStateOf("") }
    var signText by rememberSaveable { mutableStateOf("Atlas Pixel 10 Pro XL verified message") }
    var peerPubB64 by rememberSaveable { mutableStateOf("") }
    var confirmRotateSsh by rememberSaveable { mutableStateOf(false) }
    var confirmRotateEcdh by rememberSaveable { mutableStateOf(false) }
    var authNotice by remember { mutableStateOf<String?>(null) }
    var sessionTick by remember { mutableIntStateOf(0) }
    val vaultUnlocked by AtlasBiometricGate.unlocked.collectAsState()
    val ctx = LocalContext.current

    // Dynamic FLAG_SECURE: applied BEFORE rendering any unlocked vault/2FA content or decrypted plaintext.
    val showSensitiveOnScreen = vaultUnlocked || (ts.revealedPlaintext != null) ||
        (tab == "2FA TOTP" && ts.totpCodes.isNotEmpty())
    DisposableEffect(showSensitiveOnScreen) {
        val window = findHostActivity(ctx)?.window
        AtlasSecurityGuards.setSecureWindowToken(window, "titan", showSensitiveOnScreen)
        onDispose {
            AtlasSecurityGuards.setSecureWindowToken(window, "titan", false)
        }
    }

    LaunchedEffect(vaultUnlocked) {
        if (vaultUnlocked) {
            while (AtlasBiometricGate.isUnlocked()) {
                delay(1_000L)
                sessionTick++
            }
            vm.hideRevealedSecrets()
        }
    }

    fun copy(label: String, text: String) {
        AtlasSecurityGuards.copyToClipboard(ctx, label, text, sensitive = true)
        authNotice = "Copied '$label' (masked & auto-clears in 30s)."
    }

    fun unlockThen(reason: String, requireFresh: Boolean = false, action: () -> Unit) {
        authNotice = null
        val block = dev.paulinotech.atlas.security.AtlasRuntimeDefense.secretDisclosureBlockReason(state.runtimeDefense.externalDisplays)
        if (block != null) {
            authNotice = block
            return
        }
        if (requireFresh) {
            AtlasBiometricGate.requireFreshUnlock(
                context = ctx,
                title = "Fresh Authentication Required",
                subtitle = "$reason — fresh biometric/PIN confirmation required (auto-hides in 30s).",
                onUnlocked = { sessionTick++; action() },
                onDenied = { msg -> authNotice = "Authentication cancelled: $msg" }
            )
        } else {
            AtlasBiometricGate.requireUnlock(
                context = ctx,
                title = "Unlock Atlas Titan M2 Vault",
                subtitle = "$reason — 60s vault session (auto-locks on screen-off).",
                onUnlocked = { sessionTick++; action() },
                onDenied = { msg -> authNotice = "Biometric unlock cancelled: $msg" }
            )
        }
    }

    LaunchedEffect(ts.totpCodes.isNotEmpty(), tab, vaultUnlocked) {
        if (ts.totpCodes.isNotEmpty() && tab == "2FA TOTP" && vaultUnlocked) {
            while (true) {
                delay(1000L)
                vm.refreshTitanTotpCodes()
            }
        }
    }

    val sessionLabel = remember(vaultUnlocked, sessionTick) { AtlasBiometricGate.remainingLabel() }

    Surface(Modifier.fillMaxWidth().testTag("lab-titan-suite-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Titan M2 Hardware Security Suite", style = MaterialTheme.typography.titleMedium)
                Text(if (ts.strongBoxAvailable) "Titan M2 HSM" else "TEE HSM", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Vault Session: $sessionLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (vaultUnlocked) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (vaultUnlocked) {
                    OutlinedButton(onClick = {
                        AtlasBiometricGate.lockNow()
                        vm.hideRevealedSecrets()
                        authNotice = "Titan M2 vault session locked."
                    }) { Text("Lock Now") }
                } else {
                    OutlinedButton(onClick = { unlockThen("Unlock 60-second vault & 2FA session") {} }) {
                        Text("Unlock (60s)")
                    }
                }
                OutlinedButton(onClick = {
                    AtlasBiometricGate.lockNow()
                    AtlasSecurityGuards.clearClipboardNow(ctx)
                    NfcHceVault.setEnabled(false)
                    vm.hideRevealedSecrets()
                    vm.disconnectArduino()
                    authNotice = "Quick-Lock complete: vault locked, clipboard wiped, HCE off, USB-C disconnected."
                }) { Text("Quick-Lock / Panic") }
            }
            authNotice?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Attest", "AES Vault", "2FA TOTP", "SSH & Sign", "ECDH").forEach { t ->
                    FilterChip(selected = tab == t, onClick = { tab = t }, label = { Text(t) })
                }
            }
            if (ts.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            ts.error?.let { DiagnosticNotice("TITAN", it) }

            when (tab) {
                "Attest" -> {
                    Text(ts.attestationSummary, style = MaterialTheme.typography.bodySmall)
                    ts.attestation?.let { a ->
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                                    Text("Local Hardware Diagnostic · Grade ${a.grade} (${a.score}/100)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(a.tofuStatus, style = MaterialTheme.typography.labelSmall,
                                        color = if (a.tofuStatus.startsWith("CRITICAL")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary)
                                }
                                Text("Verified Boot: ${a.verifiedBootState} · Bootloader Locked: ${a.bootloaderLocked ?: "—"} · Origin: ${a.keyOrigin}",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text("Attestation: ${a.attestationSecurityLevel} (v${a.attestationVersion}) · KeyMint: ${a.keyMintSecurityLevel} (v${a.keyMintVersion})",
                                    style = MaterialTheme.typography.bodySmall)
                                Text("Root Provisioning: ${a.chainResult.rootProvisioningKind} (${a.chainResult.certCount} certs · Chain ${if (a.chainResult.signaturesValid) "VALID ✓" else "FAIL"})",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("OS: ${a.osVersionLabel ?: "—"} · OS Patch: ${a.osPatchLevel ?: "—"} · Boot: ${a.bootPatchLevel ?: "—"} · Vendor: ${a.vendorPatchLevel ?: "—"}",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                a.verifiedBootKeySha256?.let { k ->
                                    Text("Verified Boot Key: ${k.take(36)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                a.verifiedBootHashSha256?.let { h ->
                                    Text("AVB vbmeta Hash:  ${h.take(36)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                }
                                a.moduleHashSha256?.let { m ->
                                    Text("APEX Module [724]: ${m.take(36)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                }
                                a.chainResult.rootCertSha256?.let { r ->
                                    Text("Root Cert SHA-256: ${r.take(36)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (a.checks.isNotEmpty()) {
                            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 1.dp) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("14-Point Hardware Attestation + MVT-Inspired Sandboxed Triage", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    a.checks.forEach { f ->
                                        val col = when (f.severity) {
                                            dev.paulinotech.atlas.acquisition.lab.AuditSeverity.PASS -> MaterialTheme.colorScheme.primary
                                            dev.paulinotech.atlas.acquisition.lab.AuditSeverity.NOTICE -> MaterialTheme.colorScheme.tertiary
                                            dev.paulinotech.atlas.acquisition.lab.AuditSeverity.WARNING -> MaterialTheme.colorScheme.error
                                        }
                                        val badge = when (f.severity) {
                                            dev.paulinotech.atlas.acquisition.lab.AuditSeverity.PASS -> "PASS"
                                            dev.paulinotech.atlas.acquisition.lab.AuditSeverity.NOTICE -> "NOTE"
                                            dev.paulinotech.atlas.acquisition.lab.AuditSeverity.WARNING -> "WARN"
                                        }
                                        Text("[$badge] ${f.title}", style = MaterialTheme.typography.labelSmall, color = col)
                                        Text(f.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        Text(
                            "Honest Scope — Local Diagnostic Only (Not Independent Proof): (1) Local self-attestation cannot outrun a compromised OS kernel. Do NOT make trust decisions from this in-app score alone — export the Portable Bundle and run off-device `java tools/AtlasAttestationVerifier.java <bundle.txt>` on a separate trusted machine (checks fresh challenge, root pinning, cert validity, CRL revocation, and app/device binding). (2) Checks #12–#14 are MVT-inspired triage within an unrooted app sandbox (zero extra permissions): Android blocks dumpsys process lists, third-party app/SMS/Chrome STIX2 scans, and /sys/fs/selinux/enforce.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = vm::runTitanAttestationInspector, enabled = !ts.busy) {
                            Text("Run Deep Attestation & MVT Triage (14 Checks)")
                        }
                        ts.attestation?.let { a ->
                            OutlinedButton(onClick = vm::pinCurrentAttestationBaseline, enabled = !ts.busy) {
                                Text(if (a.hasPinnedBaseline) "Re-Pin TOFU Baseline" else "Pin TOFU Baseline")
                            }
                            if (a.hasPinnedBaseline) {
                                OutlinedButton(onClick = vm::clearAttestationBaseline, enabled = !ts.busy) { Text("Clear Pin") }
                            }
                            if (a.portableBundleText.isNotBlank()) {
                                OutlinedButton(onClick = { copy("Atlas Portable Attestation Bundle", a.portableBundleText) }) {
                                    Text("Copy Portable Bundle")
                                }
                            }
                        }
                    }
                }

                "AES Vault" -> {
                    Text("Encrypts secrets using a permanent AES-256-GCM key inside Titan M2 (${ts.vaultKeyLevel}). Ciphertext-only on disk; decrypting requires 2h biometric session & enables FLAG_SECURE.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilterChip(
                        selected = ts.hardwareBioBindEnabled,
                        onClick = { vm.setHardwareBioBind(!ts.hardwareBioBindEnabled) },
                        label = { Text(if (ts.hardwareBioBindEnabled) "KeyMint Silicon Bio-2h Lock: ON (Defeats Frida)" else "KeyMint Silicon Bio-2h Lock: Standard") }
                    )
                    OutlinedTextField(value = vaultLabel, onValueChange = { vaultLabel = it.take(48) },
                        label = { Text("Secret label (e.g. Wi-Fi Admin / API Key)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = vaultSecret,
                        onValueChange = { vaultSecret = it.take(512) },
                        label = { Text("Secret plaintext to encrypt in Titan M2") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        vm.saveTitanVaultSecret(vaultLabel, vaultSecret)
                        vaultLabel = ""; vaultSecret = ""
                    }, enabled = vaultSecret.isNotBlank() && !ts.busy) {
                        Text("Encrypt & Store in Titan M2 Vault")
                    }
                    ts.vaultEntries.forEach { e ->
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${e.label} · [${e.securityLevel}]", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                if (ts.revealedVaultId == e.id && ts.revealedPlaintext != null && vaultUnlocked) {
                                    Text("Decrypted: ${ts.revealedPlaintext}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                                } else {
                                    Text("AES-256-GCM Cipher: ${e.cipherB64.take(28)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = {
                                        if (ts.revealedVaultId == e.id) {
                                            vm.revealTitanVaultSecret(e)
                                        } else {
                                            unlockThen("Disclose '${e.label}' from Titan M2", requireFresh = true) { vm.revealTitanVaultSecret(e) }
                                        }
                                    }) {
                                        Text(if (ts.revealedVaultId == e.id && vaultUnlocked) "Hide" else "Decrypt in Titan M2")
                                    }
                                    if (ts.revealedVaultId == e.id && ts.revealedPlaintext != null && vaultUnlocked) {
                                        OutlinedButton(onClick = { copy(e.label, ts.revealedPlaintext) }) { Text("Copy") }
                                    }
                                    OutlinedButton(onClick = {
                                        unlockThen("Delete '${e.label}' from Vault") { vm.deleteTitanVaultSecret(e.id) }
                                    }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }

                "2FA TOTP" -> {
                    Text("Imports 2FA HMAC-SHA1 keys directly into Titan M2 / hardware keystore — secrets are NEVER saved to disk; live codes require 2h biometric unlock & enable FLAG_SECURE.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = totpLabel, onValueChange = { totpLabel = it.take(40) },
                        label = { Text("Account label (optional if otpauth:// URI)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = totpSecret,
                        onValueChange = { totpSecret = it.take(256) },
                        label = { Text("Base32 secret or otpauth://totp/... URI") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            vm.importTitanTotp(totpSecret, totpLabel)
                            totpLabel = ""; totpSecret = ""
                        }, enabled = totpSecret.isNotBlank() && !ts.busy) { Text("Lock Secret in Titan M2") }
                        OutlinedButton(onClick = {
                            vm.importTitanTotp("otpauth://totp/Atlas:DemoTitan2FA?secret=JBSWY3DPEHPK3PXP&issuer=Atlas", "Demo Titan 2FA")
                        }, enabled = !ts.busy) { Text("Add Demo 2FA") }
                    }
                    if (ts.totpCodes.isNotEmpty() && !vaultUnlocked) {
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("${ts.totpCodes.size} hardware 2FA account(s) locked inside Titan M2", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text("Authenticate once to reveal live 6-digit hardware TOTP codes for up to 2 hours.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Button(onClick = { unlockThen("Reveal live Titan M2 2FA codes") { vm.refreshTitanTotpCodes() } }) {
                                    Text("Unlock 2FA TOTP (2h Session)")
                                }
                            }
                        }
                    } else {
                        ts.totpCodes.forEach { item ->
                            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                                        Text("${item.meta.label} (${item.meta.issuer})", style = MaterialTheme.typography.titleSmall)
                                        Text("${item.code.chunked(3).joinToString(" ")}  (${item.secondsRemaining}s)",
                                            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Text("Hardware Key: ${item.meta.securityLevel}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(onClick = { copy("Atlas 2FA", item.code) }) { Text("Copy code") }
                                        OutlinedButton(onClick = {
                                            unlockThen("Delete 2FA account '${item.meta.label}'") { vm.deleteTitanTotp(item.meta.id) }
                                        }) { Text("Delete") }
                                    }
                                }
                            }
                        }
                    }
                }

                "SSH & Sign" -> {
                    Text("Persistent hardware EC P-256 identity (${ts.identityKeyLevel}). Export OpenSSH public key or sign text / Field Snapshots in Titan M2.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (ts.openSshPublicKey.isNotEmpty()) {
                        Text(ts.openSshPublicKey, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = vm::initTitanOpenSshIdentity, enabled = !ts.busy) {
                            Text(if (ts.openSshPublicKey.isEmpty()) "Generate Titan M2 SSH Key" else "Refresh Key Info")
                        }
                        if (ts.openSshPublicKey.isNotEmpty()) {
                            OutlinedButton(onClick = { copy("Titan M2 OpenSSH PubKey", ts.openSshPublicKey) }) { Text("Copy OpenSSH PubKey") }
                            OutlinedButton(onClick = { confirmRotateSsh = true }, enabled = !ts.busy) { Text("Rotate Key (New)") }
                        }
                        OutlinedButton(onClick = vm::signLatestFieldSnapshotInTitan, enabled = !ts.busy) { Text("Sign Field Snapshot") }
                    }
                    if (confirmRotateSsh) {
                        AlertDialog(
                            onDismissRequest = { confirmRotateSsh = false },
                            title = { Text("Rotate Titan M2 SSH Identity Key?") },
                            text = { Text("This deletes the current EC P-256 identity key inside Titan M2 and mints a brand-new hardware keypair. Any server or verifier trusting the old public key will need the new key.") },
                            confirmButton = {
                                Button(onClick = {
                                    confirmRotateSsh = false
                                    unlockThen("Rotate Titan M2 SSH identity key") { vm.rotateTitanOpenSshIdentity() }
                                }) { Text("Mint New Key") }
                            },
                            dismissButton = {
                                OutlinedButton(onClick = { confirmRotateSsh = false }) { Text("Cancel") }
                            }
                        )
                    }
                    OutlinedTextField(value = signText, onValueChange = { signText = it.take(256) },
                        label = { Text("Arbitrary text / challenge to sign in Titan M2") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { vm.signMessageWithTitan(signText) }, enabled = signText.isNotBlank() && !ts.busy) {
                        Text("Sign Text with Titan M2 ECDSA")
                    }
                    if (ts.signedMessageResult.isNotEmpty()) {
                        Text(ts.signedMessageResult, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    if (ts.signedFieldReportBundle.isNotEmpty()) {
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(ts.signedFieldReportBundle, style = MaterialTheme.typography.labelSmall)
                                OutlinedButton(onClick = { copy("Atlas Hardware-Signed Report", ts.signedFieldReportBundle) }) {
                                    Text("Copy Signed Forensic Bundle")
                                }
                            }
                        }
                    }
                }

                "ECDH" -> {
                    Text("Hardware ECDH Key Agreement (${ts.ecdhKeyLevel}): derive a 256-bit shared session key without your P-256 private key ever leaving Titan M2.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (ts.ecdhPublicKeyB64.isNotEmpty()) {
                        Text("Your Titan M2 P-256 Public Key: ${ts.ecdhPublicKeyB64.take(44)}…",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    OutlinedTextField(value = peerPubB64, onValueChange = { peerPubB64 = it.take(512) },
                        label = { Text("Peer Base64 X.509 P-256 Public Key (blank = local peer demo)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { vm.runTitanEcdh(peerPubB64) }, enabled = !ts.busy) {
                            Text(if (peerPubB64.isBlank()) "Run Titan M2 ECDH Demo" else "Derive Shared Key")
                        }
                        if (ts.ecdhPublicKeyB64.isNotEmpty()) {
                            OutlinedButton(onClick = { copy("Titan M2 ECDH PubKey", ts.ecdhPublicKeyB64) }) { Text("Copy My PubKey") }
                            OutlinedButton(onClick = { vm.updateQrGenerator(ts.ecdhPublicKeyB64) }) { Text("Share as QR") }
                            OutlinedButton(onClick = { confirmRotateEcdh = true }, enabled = !ts.busy) { Text("Rotate Key (New)") }
                        }
                    }
                    if (confirmRotateEcdh) {
                        AlertDialog(
                            onDismissRequest = { confirmRotateEcdh = false },
                            title = { Text("Rotate Titan M2 ECDH Keypair?") },
                            text = { Text("This replaces your persistent P-256 ECDH key inside Titan M2 with a freshly generated hardware keypair.") },
                            confirmButton = {
                                Button(onClick = {
                                    confirmRotateEcdh = false
                                    unlockThen("Rotate Titan M2 ECDH keypair") { vm.rotateTitanEcdhKey() }
                                }) { Text("Mint New ECDH Key") }
                            },
                            dismissButton = {
                                OutlinedButton(onClick = { confirmRotateEcdh = false }) { Text("Cancel") }
                            }
                        )
                    }
                    if (ts.ecdhResult.isNotEmpty()) {
                        Text(ts.ecdhResult, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        }
    }
}

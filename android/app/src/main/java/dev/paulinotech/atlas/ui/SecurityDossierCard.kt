package dev.paulinotech.atlas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards

@Composable
fun SecurityDossierCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val def = state.runtimeDefense
    val airGap by AtlasSecurityGuards.airGapMode.collectAsState()
    val auditEntries by AtlasSecurityAuditLog.entries.collectAsState()
    val captureEvents by AtlasSecurityAuditLog.screenCaptureCount.collectAsState()
    val chainValid = AtlasSecurityAuditLog.verifyChainIntegrity()
    var confirmShred by rememberSaveable { mutableStateOf(false) }

    Surface(Modifier.fillMaxWidth().testTag("lab-security-dossier-card"), shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Security & Trust Dossier (Paranoia HUD)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    if (def.riskCount == 0) "ZERO RISKS ✓" else "${def.riskCount} NOTICE(S)",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (def.riskCount == 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
            }
            Text(def.verdict, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (def.controlHealth.screenRecordingActive) {
                DiagnosticNotice("RECORDING", "Android 15+ Screen Recording ACTIVE — secret disclosure blocked & vault locked!")
            }
            if (def.controlHealth.degradedControls.isNotEmpty()) {
                DiagnosticNotice("DEGRADED", "Security control(s) degraded: ${def.controlHealth.degradedControls.joinToString("; ")}")
            }
            if (def.externalDisplays.isNotEmpty()) {
                DiagnosticNotice("DISPLAY", "External/Virtual Display detected (${def.externalDisplays.joinToString()}) — revealed secrets auto-hidden!")
            }
            if (def.legacyPlaintextDbPresent || def.legacyMigrationDetail != null) {
                DiagnosticNotice("LEGACY DB", def.legacyMigrationDetail ?: "Legacy plaintext telemetry database remains on disk — tap Retry Migration.")
                OutlinedButton(onClick = vm::retryLegacyTelemetryMigration) { Text("Retry Legacy DB Migration") }
            }
            state.shredNotice?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = airGap,
                    onClick = { vm.setAirGapMode(!airGap) },
                    label = { Text(if (airGap) "App TX/Net Lock: ON (App-Layer)" else "App TX/Net Lock: OFF (Direct NO_PROXY)") }
                )
                OutlinedButton(onClick = vm::refreshRuntimeDefense) { Text("Re-Audit Runtime") }
                OutlinedButton(onClick = { confirmShred = true }) { Text("Emergency Shred") }
            }

            if (airGap) {
                val txStr = def.uidTxBytesSinceLock?.let { "$it B" } ?: "unavailable"
                Text(
                    "App TX/Net Lock Active · Kernel UID TX Δ since lock: $txStr · OS Airplane Mode: " +
                        if (def.osAirplaneModeOn) "ON ✓" else "OFF (OS/modem/other apps may still emit; enable Android Airplane Mode for hardware silence)",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (def.osAirplaneModeOn && (def.uidTxBytesSinceLock ?: 0L) == 0L) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Runtime Self-Integrity Watchdog", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "• Build Mode: ${if (def.buildDebuggable) "DEBUG (debuggable=true / run-as active — use release build for field ops)" else "RELEASE (debuggable=false ✓)"}\n" +
                    "• Debugger / Ptrace TracerPid: ${if (!def.debuggerAttached && def.tracerPid == 0) "0 (Clean ✓)" else "Attached (TracerPid=${def.tracerPid})"}\n" +
                    "• External / Capture Displays: ${if (def.externalDisplays.isEmpty()) "None ✓" else def.externalDisplays.joinToString()}\n" +
                    "• User-Installed MITM Root CAs: ${if (def.userRootCaCount == 0) "0 (System CAs Only ✓)" else "${def.userRootCaCount} present (ignored by NSC)"}\n" +
                    "• System HTTP Proxy: ${def.activeHttpProxy?.let { "$it (Bypassed via NO_PROXY ✓)" } ?: "None ✓"}\n" +
                    "• Tapjacking & Overlay Shield: ${if (def.controlHealth.overlayShieldActive) "Active (HIDE_OVERLAY_WINDOWS + filterTouchesWhenObscured ✓)" else "DEGRADED / Inactive"}\n" +
                    "• Screen Capture & Recording Watchdogs: Display=${def.controlHealth.displayWatchdogRegistered} · Screenshot(34+)=${def.controlHealth.screenCaptureWatchdogRegistered} · Recording(35+)=${def.controlHealth.screenRecordingWatchdogRegistered} · RecordingNow=${def.controlHealth.screenRecordingActive}\n" +
                    "• OS Airplane Mode: ${if (def.osAirplaneModeOn) "ON ✓" else "OFF"}\n" +
                    "• APK Signing SHA-256: ${def.apkSigningSha256.take(47)}…",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("At-Rest Encryption Verification", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "• Telemetry SQLite DB: ${def.telemetryDbModeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = if (def.telemetryDbEncrypted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
            )
            def.encryptedFiles.forEach { row ->
                Text(
                    "• ${row.label}: ${row.status}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (row.encryptedOrEmpty) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Tamper-Evident HMAC-SHA256 Audit Chain (RAM-Only)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "Chain Integrity: ${if (chainValid) "VALID ✓" else "TAMPERED!"} (${auditEntries.size} event(s)) · Live Screen-Capture Alerts: $captureEvents",
                style = MaterialTheme.typography.labelSmall,
                color = if (chainValid && captureEvents == 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
            )
            auditEntries.take(8).forEach { e ->
                Text(
                    "• #${e.seq} ${e.timestampLabel} [${e.macTagHex.take(8)}] ${e.event}: ${e.detail}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Tight Scope & Known Failure Modes", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "• App TX/Net Lock ≠ Hardware Air-Gap: Blocks 100% of Atlas IP sockets (TCP/UDP/HTTP/DoH/mDNS/SSDP/WoL/NTP/Ping/Port-Scan/LAN-Sweep) & active RF emitters (BLE Beacon, BLE GATT, Wi-Fi NAN, Wi-Fi RTT FTM, NFC HCE). Does NOT stop Android OS, cellular baseband, or other apps (enable Android Airplane Mode). Wi-Fi/BLE scan APIs may still cause vendor firmware to emit 802.11 Probe Requests or BLE SCAN_REQ.\n" +
                    "• UFS Flash Overwrite Limit: File overwrite on flash is best-effort due to wear-leveling; true at-rest confidentiality relies on AES-256-GCM encryption (ATLS1 + SQLCipher) + Titan M2 key destruction (crypto-shredding).\n" +
                    "• Overlay & Capture Boundaries: FLAG_SECURE prevents non-privileged screenshots/recordings while sensitive views are open; Android 14+ ScreenCaptureCallback and Android 15+ ScreenRecordingCallback auto-lock & block disclosure. Does not prevent external cameras.\n" +
                    "• JVM/ART Plaintext Memory Boundary: Crypto byte/char buffers are zeroized immediately in finally blocks and revealed secrets auto-hide in 30s, but Compose Text uses immutable Strings whose heap collection timing is controlled by ART GC.\n" +
                    "• Vault Auth Policy: 60s monotonic vault session (invalidated immediately on screen-off/device-lock); fresh biometric auth enforced for secret disclosure and unredacted exports.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("Minimal Transparency SBOM (0 Trackers · 0 Background Services)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            def.sbomLibraries.forEach { lib ->
                Text("• $lib", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (confirmShred) {
        AlertDialog(
            onDismissRequest = { confirmShred = false },
            title = { Text("Emergency Shred All Local Atlas Data?") },
            text = {
                Text(
                    "This immediately overwrites and deletes ALL local encrypted files (Vault, 2FA metadata, Field Notebook, NFC HCE tokens, WoL hosts), wipes Room SQLite telemetry, clears the clipboard, disables HCE, disconnects USB-C, and destroys all Atlas Titan M2 / TEE hardware keys. This cannot be undone."
                )
            },
            confirmButton = {
                Button(
                    onClick = { confirmShred = false; vm.executeEmergencyShred() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Shred Everything") }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmShred = false }) { Text("Cancel") }
            }
        )
    }
}

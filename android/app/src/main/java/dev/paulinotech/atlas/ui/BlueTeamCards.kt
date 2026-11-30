package dev.paulinotech.atlas.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.lab.AuditFinding
import dev.paulinotech.atlas.acquisition.lab.AuditSeverity
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.acquisition.lab.RfDefenseAuditor
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation

@Composable
private fun FindingRow(finding: AuditFinding) {
    val color = when (finding.severity) {
        AuditSeverity.PASS -> MaterialTheme.colorScheme.primary
        AuditSeverity.NOTICE -> MaterialTheme.colorScheme.tertiary
        AuditSeverity.WARNING -> MaterialTheme.colorScheme.error
    }
    val tag = when (finding.severity) {
        AuditSeverity.PASS -> "PASS"
        AuditSeverity.NOTICE -> "NOTE"
        AuditSeverity.WARNING -> "WARN"
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("[$tag] ${finding.title}", style = MaterialTheme.typography.labelLarge, color = color)
        Text(finding.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TlsAuditorCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val ctx = LocalContext.current
    val bt = state.blueTeam
    val r = bt.tls
    var hostInput by rememberSaveable { mutableStateOf(bt.tlsHostInput) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("TLS / X.509 Certificate Auditor", style = MaterialTheme.typography.titleMedium)
                r.grade?.let {
                    Text("Grade $it (${r.score ?: 0}/100)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(r.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = hostInput,
                onValueChange = { hostInput = it.take(128) },
                label = { Text("Authorized HTTPS host (e.g. example.com or host:8443)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { vm.runTlsAudit(hostInput) }, enabled = hostInput.isNotBlank() && !r.running) {
                    Text(if (r.running) "Handshaking…" else "Audit TLS & Cert")
                }
                if (r.protocol != null) {
                    OutlinedButton(onClick = {
                        val txt = buildString {
                            appendLine("=== ATLAS TLS / X.509 AUDIT ===")
                            appendLine("Host: ${r.host}:${r.port} · Grade ${r.grade} (${r.score}/100)")
                            appendLine("Protocol: ${r.protocol} · Cipher: ${r.cipherSuite}")
                            appendLine("Subject: ${r.subjectCn} · Issuer: ${r.issuerCn}")
                            appendLine("Key: ${r.keyAlgorithm} · Sig: ${r.signatureAlgorithm}")
                            appendLine("Valid: ${r.validFrom} → ${r.validUntil} (${r.daysRemaining}d left)")
                            appendLine("SHA-256: ${r.sha256Fingerprint}")
                            r.findings.forEach { appendLine("[${it.severity}] ${it.title}: ${it.detail}") }
                        }
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("TLS Audit", txt))
                    }) { Text("Copy Report") }
                }
            }
            r.error?.let { DiagnosticNotice("TLS", it) }
            if (r.protocol != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text("${r.protocol} · ${r.cipherSuite}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Text("Subject: ${r.subjectCn ?: "—"} · Issuer: ${r.issuerCn ?: "—"}", style = MaterialTheme.typography.bodySmall)
                Text("Key: ${r.keyAlgorithm ?: "—"} · Sig: ${r.signatureAlgorithm ?: "—"}", style = MaterialTheme.typography.bodySmall)
                Text("Valid: ${r.validFrom ?: "—"} → ${r.validUntil ?: "—"} (${r.daysRemaining ?: "—"} days remaining)", style = MaterialTheme.typography.bodySmall)
                r.sha256Fingerprint?.let { Text("Cert SHA-256: ${it.take(47)}…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (r.sans.isNotEmpty()) {
                    Text("SANs (${r.sans.size}): ${r.sans.take(5).joinToString(", ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (r.chainSubjects.isNotEmpty()) {
                    Text("Chain (${r.chainSubjects.size}): ${r.chainSubjects.joinToString(" → ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                r.findings.forEach { FindingRow(it) }
            }
        }
    }
}

@Composable
fun HttpHeaderAuditorCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val ctx = LocalContext.current
    val bt = state.blueTeam
    val r = bt.http
    var urlInput by rememberSaveable { mutableStateOf(bt.httpUrlInput) }
    var allowLocalTarget by rememberSaveable { mutableStateOf(false) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("HTTP Security Header & OWASP Auditor", style = MaterialTheme.typography.titleMedium)
                r.grade?.let {
                    Text("Grade $it (${r.score ?: 0}/100)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(r.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it.take(256) },
                label = { Text("Authorized URL (e.g. https://example.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = allowLocalTarget,
                    onClick = { allowLocalTarget = !allowLocalTarget },
                    label = { Text(if (allowLocalTarget) "Mode: Local / LAN Allowed" else "Mode: Public Hosts Only (Strict)") }
                )
                Button(onClick = { vm.runHttpHeaderAudit(urlInput, allowPrivateTargets = allowLocalTarget) }, enabled = urlInput.isNotBlank() && !r.running) {
                    Text(if (r.running) "Auditing…" else "Audit OWASP Headers")
                }
                if (r.statusCode != null) {
                    OutlinedButton(onClick = {
                        val txt = buildString {
                            appendLine("=== ATLAS HTTP OWASP HEADER AUDIT ===")
                            appendLine("Final URL: ${r.finalUrl} (HTTP ${r.statusCode}, ${r.redirectCount} redirects)")
                            appendLine("Grade: ${r.grade} (${r.score}/100)")
                            r.findings.forEach { appendLine("[${it.severity}] ${it.title}: ${it.detail}") }
                        }
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("OWASP Header Audit", txt))
                    }) { Text("Copy Report") }
                }
            }
            r.error?.let { DiagnosticNotice("HTTP", it) }
            if (r.statusCode != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text("Final URL: ${r.finalUrl} · HTTP ${r.statusCode} · ${r.redirectCount} redirect(s)", style = MaterialTheme.typography.bodySmall)
                r.serverBanner?.let { Text("Exposed Banner: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                r.findings.forEach { FindingRow(it) }
            }
        }
    }
}

@Composable
fun DnsHygieneCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val ctx = LocalContext.current
    val bt = state.blueTeam
    val r = bt.dns
    var domainInput by rememberSaveable { mutableStateOf(bt.dnsDomainInput) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("DNS Security & Domain Hygiene (DoH)", style = MaterialTheme.typography.titleMedium)
                r.grade?.let {
                    Text("Grade $it (${r.score ?: 0}/100)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(r.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = domainInput,
                onValueChange = { domainInput = it.take(128) },
                label = { Text("Domain (e.g. cloudflare.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { vm.runDnsHygieneAudit(domainInput) }, enabled = domainInput.isNotBlank() && !r.running) {
                    Text(if (r.running) "Querying DoH…" else "Audit SPF / DMARC / CAA")
                }
                if (r.grade != null) {
                    OutlinedButton(onClick = {
                        val txt = buildString {
                            appendLine("=== ATLAS DNS HYGIENE AUDIT ===")
                            appendLine("Domain: ${r.domain} · Grade ${r.grade} (${r.score}/100) · Resolver: ${r.resolverUsed}")
                            appendLine("DNSSEC Validated: ${r.dnssecValidated}")
                            appendLine("SPF: ${r.spfRecord ?: "Missing"}")
                            appendLine("DMARC: ${r.dmarcRecord ?: "Missing"}")
                            appendLine("CAA: ${if (r.caaRecords.isEmpty()) "None" else r.caaRecords.joinToString(", ")}")
                            r.findings.forEach { appendLine("[${it.severity}] ${it.title}: ${it.detail}") }
                        }
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("DNS Audit", txt))
                    }) { Text("Copy Report") }
                }
            }
            r.error?.let { DiagnosticNotice("DNS", it) }
            if (r.grade != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text("Resolver: ${r.resolverUsed ?: "DoH"} · DNSSEC: ${if (r.dnssecValidated == true) "Validated (AD=1)" else "Unsigned / Unvalidated"}", style = MaterialTheme.typography.bodySmall)
                if (r.aRecords.isNotEmpty()) Text("A: ${r.aRecords.take(4).joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                if (r.mxRecords.isNotEmpty()) Text("MX: ${r.mxRecords.take(3).joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                if (r.nsRecords.isNotEmpty()) Text("NS: ${r.nsRecords.take(3).joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                r.findings.forEach { FindingRow(it) }
            }
        }
    }
}

@Composable
fun OfflineBlueTeamToolkitCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val bt = state.blueTeam
    var activeTab by rememberSaveable { mutableStateOf("Posture") }
    var jwtText by remember { mutableStateOf(bt.jwtInput) } // RAM-only: Bearer JWTs never enter savedInstanceState Bundle!
    var pwText by remember { mutableStateOf("") } // RAM-only, intentionally NOT rememberSaveable!

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Offline Blue-Team Workbench", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Posture" to "Pixel Posture", "JWT" to "JWT Audit", "Entropy" to "Passphrase Entropy").forEach { (id, label) ->
                    FilterChip(selected = activeTab == id, onClick = { activeTab = id }, label = { Text(label) })
                }
            }

            when (activeTab) {
                "Posture" -> {
                    val p = bt.posture
                    Text(p.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = { vm.refreshDevicePosture() }) { Text("Refresh Pixel Posture") }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    p.findings.forEach { FindingRow(it) }
                }

                "JWT" -> {
                    Text("100% offline Base64URL JWT decoder & security checker — tokens never leave your Pixel.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = jwtText,
                        onValueChange = { jwtText = it.take(4096) },
                        label = { Text("Paste JWT (eyJ...header.payload.sig)") },
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.inspectJwtOffline(jwtText) }, enabled = jwtText.isNotBlank()) { Text("Decode & Audit JWT") }
                        OutlinedButton(onClick = {
                            val demo = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJhdGxhcy1kZW1vIiwiaXNzIjoibG9jYWwtdGVzdCIsImV4cCI6MTcwMDAwMDAwMH0.demo-sig"
                            jwtText = demo
                            vm.inspectJwtOffline(demo)
                        }) { Text("Load Sample JWT") }
                    }
                    bt.jwt.error?.let { DiagnosticNotice("JWT", it) }
                    if (bt.jwt.validFormat) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("Header: ${bt.jwt.headerJson.take(200)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text("Payload: ${bt.jwt.payloadJson.take(360)}", style = MaterialTheme.typography.labelSmall)
                        bt.jwt.findings.forEach { FindingRow(it) }
                    }
                }

                "Entropy" -> {
                    Text("RAM-only passphrase strength & Shannon entropy estimator (masked, never saved or sent).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = pwText,
                        onValueChange = {
                            pwText = it.take(128)
                            vm.analyzePasswordOffline(pwText)
                        },
                        label = { Text("Test passphrase (RAM-only)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth()
                    )
                    val e = bt.entropy
                    Text(e.strengthTier, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    if (e.length > 0) {
                        Text(
                            "Length: ${e.length} · Pool: ${e.charsetSize} chars · Raw: ${"%.1f".format(e.rawEntropyBits)} bits · Effective: ${"%.1f".format(e.effectiveBits)} bits",
                            style = MaterialTheme.typography.bodySmall
                        )
                        e.findings.forEach { FindingRow(it) }
                        OutlinedButton(onClick = { pwText = ""; vm.analyzePasswordOffline("") }) { Text("Wipe Input from RAM") }
                    }
                }
            }
        }
    }
}

@Composable
fun WifiDefenseAuditCard(rows: List<WifiObservation>) {
    val report = remember(rows) { RfDefenseAuditor.auditWifi(rows) }
    if (report.totalAps == 0) return

    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        tonalElevation = 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Passive Wi-Fi Defense & Rogue-AP Watch", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                "WPA3: ${report.wpa3Count} · WPA2: ${report.wpa2Count} · Legacy Weak: ${report.legacyWeakCount} · Open: ${report.openCount} · Hidden: ${report.hiddenCount}",
                style = MaterialTheme.typography.bodySmall
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            report.findings.forEach { FindingRow(it) }
            WhatIsThisButton(AtlasToolGuide.WIFI_DEFENSE_WATCH)
        }
    }
}

@Composable
fun BleDefenseAuditCard(devices: List<BleDeviceHistory>) {
    val report = remember(devices) { RfDefenseAuditor.auditBle(devices) }
    if (report.totalDevices == 0) return

    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        tonalElevation = 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Passive BLE Tracker & Privacy Watch", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                "Analyzed ${report.totalDevices} transmitter(s) · Private/Random MACs: ${report.randomizedMacCount} · Public Static MACs: ${report.publicStaticMacCount} · Watchlist: ${report.trackerCandidates.size}",
                style = MaterialTheme.typography.bodySmall
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            report.findings.forEach { FindingRow(it) }
            if (report.trackerCandidates.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text("Observed Tracker / Persistent MAC Signatures:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                report.trackerCandidates.take(5).forEach { c ->
                    Text(
                        "• ${c.label} (${c.rssiDbm?.let { "$it dBm" } ?: "?"} · ${c.seenCount}x · ${c.macType}) — ${c.address}",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            WhatIsThisButton(AtlasToolGuide.BLE_PRIVACY_WATCH)
        }
    }
}

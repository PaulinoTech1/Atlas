package dev.paulinotech.atlas.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabViewModel
import dev.paulinotech.atlas.acquisition.wifi.WifiRoamingSnapshot

@Composable
fun SubnetCalculatorCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val ctx = LocalContext.current
    val net = state.netOps
    var tab by rememberSaveable { mutableStateOf("IPv4") }
    var cidrText by rememberSaveable { mutableStateOf(net.cidrInput) }
    var v6Text by rememberSaveable { mutableStateOf(net.ipv6Input) }
    var macText by rememberSaveable { mutableStateOf(net.macInput) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("IPv4 / IPv6 Subnet & MAC Calculator", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("IPv4" to "IPv4 CIDR", "IPv6" to "IPv6 Prefix", "MAC" to "MAC & EUI-64").forEach { (id, label) ->
                    FilterChip(selected = tab == id, onClick = { tab = id }, label = { Text(label) })
                }
            }

            when (tab) {
                "IPv4" -> {
                    OutlinedTextField(
                        value = cidrText,
                        onValueChange = { cidrText = it.take(40); vm.updateIpv4Cidr(cidrText) },
                        label = { Text("CIDR or IP + Mask (e.g. 10.42.18.130/26)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val r = net.ipv4Result
                    r.error?.let { DiagnosticNotice("CIDR", it) }
                    if (r.valid) {
                        Text("${r.cidrNotation} · ${r.ipClassAndScope}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text("Network: ${r.networkAddress} · Broadcast: ${r.broadcastAddress}", style = MaterialTheme.typography.bodySmall)
                        Text("Usable Range: ${r.firstUsable} – ${r.lastUsable} (${r.usableHosts} usable / ${r.totalAddresses} total)", style = MaterialTheme.typography.bodySmall)
                        Text("Subnet Mask: ${r.subnetMask} · Cisco Wildcard: ${r.wildcardMask}", style = MaterialTheme.typography.bodySmall)
                        Text("Binary IP: ${r.binaryIp}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (r.childSubnets.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            Text("Subnet Split (/${(r.prefixLength + 2).coerceAtMost(30)} blocks):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            r.childSubnets.take(4).forEach { s -> Text("• $s", style = MaterialTheme.typography.labelSmall) }
                        }
                        OutlinedButton(onClick = {
                            val txt = "CIDR ${r.cidrNotation}\nNet ${r.networkAddress} | Bcast ${r.broadcastAddress}\nRange ${r.firstUsable}-${r.lastUsable} (${r.usableHosts} usable)\nMask ${r.subnetMask} | Wildcard ${r.wildcardMask}"
                            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("IPv4 CIDR", txt))
                        }) { Text("Copy Subnet Summary") }
                    }
                }

                "IPv6" -> {
                    OutlinedTextField(
                        value = v6Text,
                        onValueChange = { v6Text = it.take(64); vm.updateIpv6Prefix(v6Text) },
                        label = { Text("IPv6 / Prefix (e.g. 2001:db8::1/64)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val r = net.ipv6Result
                    r.error?.let { DiagnosticNotice("IPv6", it) }
                    if (r.valid) {
                        Text(r.scope, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text("Network Prefix: ${r.networkPrefix}", style = MaterialTheme.typography.bodySmall)
                        Text("Compressed: ${r.compressed}", style = MaterialTheme.typography.bodySmall)
                        Text("Expanded: ${r.expanded}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Solicited-Node Multicast: ${r.solicitedNodeMulticast}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                }

                "MAC" -> {
                    OutlinedTextField(
                        value = macText,
                        onValueChange = { macText = it.take(32); vm.updateMacConvert(macText) },
                        label = { Text("Any MAC format (AA:BB:CC:DD:EE:FF or aabb.ccdd.eeff)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val r = net.macResult
                    r.error?.let { DiagnosticNotice("MAC", it) }
                    if (r.valid) {
                        Text("Vendor: ${r.vendor}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text("Linux/Colon: ${r.colonFormat} · Cisco: ${r.ciscoFormat}", style = MaterialTheme.typography.bodySmall)
                        Text("Windows: ${r.dashFormat} · Bare: ${r.bareHex}", style = MaterialTheme.typography.bodySmall)
                        Text(r.flags, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("IPv6 EUI-64 Link-Local: ${r.ipv6LinkLocalEui64}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        }
    }
}

@Composable
fun SplitLatencyWaterfallCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val sl = state.netOps.splitLatency
    val wf = state.netOps.waterfall
    var ispHost by rememberSaveable { mutableStateOf(sl.ispTarget) }
    var wfUrl by rememberSaveable { mutableStateOf(wf.url) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Gateway vs. ISP Latency & HTTP Waterfall", style = MaterialTheme.typography.titleMedium)
            Text(sl.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = ispHost,
                onValueChange = { ispHost = it.take(64) },
                label = { Text("Upstream target IP/host (e.g. 1.1.1.1 or 8.8.8.8)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(onClick = { vm.runSplitLatencyProbe(ispHost) }, enabled = ispHost.isNotBlank() && !sl.running) {
                Text(if (sl.running) "Probing Gateway & ISP…" else "Run Gateway vs ISP Diagnostic (8x)")
            }
            if (sl.verdict.isNotEmpty()) {
                Text(sl.verdict, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    "Local Gateway (${sl.gatewayIp ?: "N/A"}): avg ${sl.gatewayAvgMs?.let { "${"%.1f".format(it)} ms" } ?: "—"} · " +
                        "jitter ${sl.gatewayJitterMs?.let { "${"%.1f".format(it)} ms" } ?: "—"} · loss ${sl.gatewayLossPct}%",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Upstream (${sl.ispTarget}): avg ${sl.ispAvgMs?.let { "${"%.1f".format(it)} ms" } ?: "—"} · " +
                        "jitter ${sl.ispJitterMs?.let { "${"%.1f".format(it)} ms" } ?: "—"} · loss ${sl.ispLossPct}%",
                    style = MaterialTheme.typography.bodySmall
                )
                if (sl.ispSamplesMs.size >= 2 || sl.gatewaySamplesMs.size >= 2) {
                    DualLatencySparkline(sl.gatewaySamplesMs, sl.ispSamplesMs)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text("HTTP Waterfall Timing (DNS → TCP → TLS → TTFB)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            OutlinedTextField(
                value = wfUrl,
                onValueChange = { wfUrl = it.take(180) },
                label = { Text("Endpoint URL (e.g. https://cloudflare.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { vm.runHttpWaterfallProbe(wfUrl) }, enabled = wfUrl.isNotBlank() && !wf.running) {
                Text(if (wf.running) "Measuring…" else "Measure HTTP Waterfall")
            }
            wf.error?.let { DiagnosticNotice("HTTP", it) }
            if (wf.totalMs != null) {
                Text(
                    "DNS ${wf.dnsMs} ms → TCP ${wf.tcpMs} ms → TLS ${wf.tlsMs} ms → TTFB ${wf.ttfbMs} ms · Total ${wf.totalMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Text("Resolved IP: ${wf.resolvedIp ?: "—"} · ${wf.statusLine ?: ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DualLatencySparkline(gwSamples: List<Double>, ispSamples: List<Double>) {
    val gwColor = MaterialTheme.colorScheme.primary
    val ispColor = MaterialTheme.colorScheme.tertiary
    val maxMs = (gwSamples + ispSamples).maxOrNull()?.coerceAtLeast(10.0) ?: 50.0
    Canvas(Modifier.fillMaxWidth().height(54.dp)) {
        fun drawSeries(samples: List<Double>, color: Color) {
            if (samples.size < 2) return
            val dx = size.width / (samples.size - 1).coerceAtLeast(1)
            for (i in 0 until samples.size - 1) {
                val y1 = size.height - ((samples[i] / maxMs).toFloat().coerceIn(0f, 1f) * (size.height - 6f)) - 3f
                val y2 = size.height - ((samples[i + 1] / maxMs).toFloat().coerceIn(0f, 1f) * (size.height - 6f)) - 3f
                drawLine(color, Offset(i * dx, y1), Offset((i + 1) * dx, y2), strokeWidth = 4f)
            }
        }
        drawSeries(gwSamples, gwColor)
        drawSeries(ispSamples, ispColor)
    }
}

@Composable
fun ServiceDiscoveryBrowserCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val disc = state.netOps.discovery
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("mDNS / Bonjour & SSDP Service Browser", style = MaterialTheme.typography.titleMedium)
                Text("${disc.services.size} found", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(disc.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { vm.runLocalServiceDiscovery() }, enabled = !disc.running) {
                Text(if (disc.running) "Discovering LAN Services (3.5s)…" else "Discover LAN Services (mDNS + SSDP)")
            }
            disc.error?.let { DiagnosticNotice("MDNS", it) }
            if (disc.services.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                disc.services.take(16).forEach { svc ->
                    Text(
                        "[${svc.protocol}] ${svc.name} · ${svc.hostIp}${svc.port?.let { ":$it" } ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text("  ${svc.serviceType} · ${svc.detail}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun PublicEgressRdapCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val eg = state.netOps.egress
    var rdapQuery by rememberSaveable { mutableStateOf(eg.rdapQuery.ifBlank { "1.1.1.1" }) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Public Egress IP, CGNAT, ASN & RDAP", style = MaterialTheme.typography.titleMedium)
            Text(eg.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { vm.runPublicEgressInspect() }, enabled = !eg.running) {
                Text(if (eg.running) "Inspecting…" else "Check My Public IP / ASN / CGNAT")
            }
            eg.error?.let { DiagnosticNotice("EGRESS", it) }
            if (eg.publicIp != null) {
                Text("Public IP: ${eg.publicIp} · ${eg.asn ?: "ASN —"} · ${eg.ispOrg ?: "ISP —"}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                eg.location?.let { Text("Region: $it", style = MaterialTheme.typography.bodySmall) }
                eg.cgnatNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            OutlinedTextField(
                value = rdapQuery,
                onValueChange = { rdapQuery = it.take(128) },
                label = { Text("RDAP IP or Domain lookup (modern HTTPS WHOIS)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { vm.runRdapLookup(rdapQuery) }, enabled = rdapQuery.isNotBlank() && !eg.running) {
                Text("Query RDAP Ownership")
            }
            eg.rdapSummary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun WolNtpBannerCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    val net = state.netOps
    var tab by rememberSaveable { mutableStateOf("WoL") }
    var wolName by rememberSaveable { mutableStateOf("") }
    var wolMac by rememberSaveable { mutableStateOf("") }
    var ntpServer by rememberSaveable { mutableStateOf(net.ntp.server) }
    var bannerHost by rememberSaveable { mutableStateOf(net.banner.host) }
    var bannerPort by rememberSaveable { mutableStateOf(net.banner.port.toString()) }

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("SysAdmin Field Tools (WoL · NTP · Banner)", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("WoL" to "Wake-on-LAN", "NTP" to "NTP Clock Drift", "Banner" to "TCP Banner").forEach { (id, label) ->
                    FilterChip(selected = tab == id, onClick = { tab = id }, label = { Text(label) })
                }
            }

            when (tab) {
                "WoL" -> {
                    Text(net.wol.lastStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = wolMac,
                        onValueChange = { wolMac = it.take(32) },
                        label = { Text("Target MAC (e.g. AA:BB:CC:DD:EE:FF)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = wolName,
                        onValueChange = { wolName = it.take(40) },
                        label = { Text("Optional host label (to save profile)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.sendWolPacket(wolMac) }, enabled = wolMac.isNotBlank()) { Text("Send Magic Packet") }
                        OutlinedButton(
                            onClick = { vm.saveWolProfile(wolName.ifBlank { "Host" }, wolMac); wolName = "" },
                            enabled = wolMac.isNotBlank()
                        ) { Text("Save Host") }
                    }
                    if (net.wol.savedHosts.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Text("Saved WoL Hosts:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        net.wol.savedHosts.forEach { host ->
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                                Text("${host.name} (${host.mac})", style = MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = { vm.sendWolPacket(host.mac) }) { Text("Wake") }
                                    OutlinedButton(onClick = { vm.removeWolProfile(host.mac) }) { Text("Del") }
                                }
                            }
                        }
                    }
                }

                "NTP" -> {
                    val n = net.ntp
                    Text(n.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = ntpServer,
                        onValueChange = { ntpServer = it.take(64) },
                        label = { Text("NTP server (UDP 123, e.g. time.google.com)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = { vm.runNtpDriftCheck(ntpServer) }, enabled = ntpServer.isNotBlank() && !n.running) {
                        Text(if (n.running) "Querying UDP 123…" else "Check Clock Drift (SNTP)")
                    }
                    n.error?.let { DiagnosticNotice("NTP", it) }
                    n.offsetMs?.let { off ->
                        Text("Clock Offset: ${if (off >= 0) "+$off" else "$off"} ms · RTT: ${n.rttMs} ms · Stratum ${n.stratum}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    n.verdict?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                }

                "Banner" -> {
                    val b = net.banner
                    Text(b.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = bannerHost,
                        onValueChange = { bannerHost = it.take(128) },
                        label = { Text("Authorized LAN / Lab Host (IP or hostname)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = bannerPort,
                        onValueChange = { bannerPort = it.filter(Char::isDigit).take(5) },
                        label = { Text("TCP Port (22 SSH · 80 HTTP · 25 SMTP · 6379 Redis)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { vm.runTcpBannerGrab(bannerHost, bannerPort.toIntOrNull() ?: 22) },
                        enabled = bannerHost.isNotBlank() && !b.running
                    ) { Text(if (b.running) "Connecting…" else "Read Service Banner") }
                    b.error?.let { DiagnosticNotice("BANNER", it) }
                    b.banner?.let {
                        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                            Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(10.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun OfflineItReferenceCard(vm: HardwareLabViewModel, state: HardwareLabUiState) {
    var query by rememberSaveable { mutableStateOf(state.netOps.refQuery) }
    val matches = state.netOps.refMatches

    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Offline Port, HTTP Status & Cron Decoder", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(64); vm.searchItReference(query) },
                label = { Text("Type port (445, 3389), HTTP (502), or cron (*/15 9-17 * * 1-5)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (matches.isEmpty()) {
                Text("No offline reference match for \"$query\".", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                matches.take(8).forEach { m ->
                    Text("[${m.category} ${m.key}] ${m.title}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(m.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun WifiRoamingWalkTestCard(roaming: WifiRoamingSnapshot) {
    if (roaming.currentBssid == null && roaming.roamEvents.isEmpty()) return
    val ctx = LocalContext.current

    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        tonalElevation = 1.dp
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Wi-Fi Roaming & Sticky-Client Walk-Test", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(
                "Connected: ${roaming.currentSsid ?: "Wi-Fi"} · ${roaming.currentBand ?: "—"} Ch ${roaming.currentChannel ?: "—"} · " +
                    "RSSI ${roaming.currentRssiDbm ?: "—"} dBm · ${roaming.currentLinkMbps ?: "—"} Mbps",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "BSSID: ${roaming.currentBssid ?: "—"} · Session RSSI Range: ${roaming.minRssiDbm ?: "—"} to ${roaming.maxRssiDbm ?: "—"} dBm · AP Roams: ${roaming.roamCount}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            roaming.stickyClientAlert?.let { alert ->
                Text(alert, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
            }
            if (roaming.roamEvents.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text("Roam & Channel Log (${roaming.roamEvents.size}):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                roaming.roamEvents.take(6).forEach { ev ->
                    Text("${TimeFormats.dateTime(ev.atMillis)} · ${ev.summary}", style = MaterialTheme.typography.bodySmall)
                    Text("  ${ev.detail}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = {
                    val txt = buildString {
                        appendLine("=== ATLAS WI-FI ROAMING WALK-TEST ===")
                        appendLine("SSID: ${roaming.currentSsid} · Roams: ${roaming.roamCount} · RSSI ${roaming.minRssiDbm}..${roaming.maxRssiDbm} dBm")
                        roaming.stickyClientAlert?.let { appendLine("ALERT: $it") }
                        roaming.roamEvents.forEach { appendLine("${TimeFormats.dateTime(it.atMillis)} | ${it.summary} — ${it.detail}") }
                    }
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Wi-Fi Roam Log", txt))
                }) { Text("Copy Roam Walk-Test Log") }
            }
            WhatIsThisButton(AtlasToolGuide.WIFI_ROAMING_WALKTEST)
        }
    }
}

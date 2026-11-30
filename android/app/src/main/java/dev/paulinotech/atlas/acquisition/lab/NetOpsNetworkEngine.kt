package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.abs

@Immutable
data class SplitLatencyReport(
    val running: Boolean = false,
    val status: String = "Compare Local Gateway vs Upstream ISP latency side-by-side to isolate Wi-Fi vs ISP issues.",
    val gatewayIp: String? = null,
    val gatewayAvgMs: Double? = null,
    val gatewayJitterMs: Double? = null,
    val gatewayLossPct: Int = 0,
    val gatewaySamplesMs: List<Double> = emptyList(),
    val ispTarget: String = "1.1.1.1",
    val ispAvgMs: Double? = null,
    val ispJitterMs: Double? = null,
    val ispLossPct: Int = 0,
    val ispSamplesMs: List<Double> = emptyList(),
    val verdict: String = "",
    val error: String? = null
)

@Immutable
data class HttpWaterfallReport(
    val running: Boolean = false,
    val url: String = "https://cloudflare.com",
    val resolvedIp: String? = null,
    val dnsMs: Long? = null,
    val tcpMs: Long? = null,
    val tlsMs: Long? = null,
    val ttfbMs: Long? = null,
    val totalMs: Long? = null,
    val statusLine: String? = null,
    val error: String? = null
)

@Immutable
data class DiscoveredService(
    val protocol: String,
    val name: String,
    val serviceType: String,
    val hostIp: String,
    val port: Int?,
    val detail: String
)

@Immutable
data class ServiceDiscoveryReport(
    val running: Boolean = false,
    val status: String = "Scan local Wi-Fi for mDNS/Bonjour (_http, _ssh, _smb, _ipp) & SSDP/UPnP devices.",
    val services: List<DiscoveredService> = emptyList(),
    val error: String? = null
)

@Immutable
data class PublicEgressReport(
    val running: Boolean = false,
    val status: String = "Inspect public egress IP, ASN/ISP, CGNAT status & RDAP domain/IP ownership.",
    val publicIp: String? = null,
    val localIpv4: String? = null,
    val asn: String? = null,
    val ispOrg: String? = null,
    val location: String? = null,
    val cgnatNote: String? = null,
    val rdapQuery: String = "",
    val rdapSummary: String? = null,
    val error: String? = null
)

@Immutable
data class WolHostProfile(
    val name: String,
    val mac: String,
    val ipHint: String = ""
)

@Immutable
data class WolReport(
    val savedHosts: List<WolHostProfile> = emptyList(),
    val lastStatus: String = "Enter target MAC (and optional IP to verify online) to broadcast a Wake-on-LAN magic packet.",
    val broadcastAddress: String = "255.255.255.255"
)

@Immutable
data class NtpDriftReport(
    val running: Boolean = false,
    val server: String = "time.google.com",
    val status: String = "Query UDP 123 (RFC 5905 SNTP) to measure millisecond clock skew for Kerberos/TOTP/TLS.",
    val offsetMs: Long? = null,
    val rttMs: Long? = null,
    val stratum: Int? = null,
    val verdict: String? = null,
    val error: String? = null
)

@Immutable
data class TcpBannerReport(
    val running: Boolean = false,
    val host: String = "",
    val port: Int = 22,
    val rttMs: Long? = null,
    val banner: String? = null,
    val status: String = "Connect to an authorized LAN/lab host:port to read its greeting banner.",
    val error: String? = null
)

@Immutable
data class NetOpsUiState(
    val cidrInput: String = "10.42.18.130/26",
    val ipv4Result: Ipv4SubnetResult = NetOpsCalculators.calculateIpv4Cidr("10.42.18.130/26"),
    val ipv6Input: String = "2001:db8:85a3::8a2e:370:7334/64",
    val ipv6Result: Ipv6PrefixResult = NetOpsCalculators.calculateIpv6("2001:db8:85a3::8a2e:370:7334/64"),
    val macInput: String = "74:83:C2:11:22:33",
    val macResult: MacConvertResult = NetOpsCalculators.convertMac("74:83:C2:11:22:33"),
    val refQuery: String = "",
    val refMatches: List<ReferenceEntry> = NetOpsCalculators.searchReference(""),
    val splitLatency: SplitLatencyReport = SplitLatencyReport(),
    val waterfall: HttpWaterfallReport = HttpWaterfallReport(),
    val discovery: ServiceDiscoveryReport = ServiceDiscoveryReport(),
    val egress: PublicEgressReport = PublicEgressReport(),
    val wol: WolReport = WolReport(),
    val ntp: NtpDriftReport = NtpDriftReport(),
    val banner: TcpBannerReport = TcpBannerReport()
)

/**
 * Active IT & Network Engineering Probes (100% stock Android sockets & HTTPS, zero root):
 * - Gateway vs ISP split-view latency/jitter + HTTP Waterfall Timing
 * - mDNS/Bonjour (NsdManager) + SSDP/UPnP multicast browser
 * - Public Egress IP / CGNAT / ASN + RDAP lookup
 * - Wake-on-LAN (UDP 9 magic packet) + local saved hosts
 * - RFC 5905 NTP Clock-Drift Checker (UDP 123)
 * - Authorized TCP Service Banner Reader
 */
object NetOpsNetworkEngine {

    private const val WOL_FILE = "atlas_wol_hosts.tsv"

    fun detectGatewayAndLocalIp(context: Context): Pair<String?, String?> {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null to null
            val lp = cm.activeNetwork?.let { cm.getLinkProperties(it) } ?: return null to null
            val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                ?: lp.routes.firstOrNull { it.gateway is Inet4Address }?.gateway?.hostAddress
            val local = lp.linkAddresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
            gw to local
        } catch (_: Exception) { null to null }
    }

    fun detectBroadcastAddress(context: Context): String {
        val (_, local) = detectGatewayAndLocalIp(context)
        if (local != null) {
            val parts = local.split('.')
            if (parts.size == 4) return "${parts[0]}.${parts[1]}.${parts[2]}.255"
        }
        return "255.255.255.255"
    }

    /** Side-by-side Gateway vs Upstream ISP RTT & Jitter diagnostic. */
    fun probeSplitLatency(context: Context, ispTarget: String = "1.1.1.1", rounds: Int = 8): SplitLatencyReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe") } catch (e: SecurityException) {
            return SplitLatencyReport(ispTarget = ispTarget, status = "Blocked by App TX/Net Lock", error = e.message)
        }
        val (gw, _) = detectGatewayAndLocalIp(context)
        return probeSplitLatencyInternal(gatewayIp = gw, ispTarget = ispTarget, rounds = rounds)
    }

    internal fun probeSplitLatencyInternal(
        gatewayIp: String?,
        ispTarget: String = "1.1.1.1",
        rounds: Int = 8,
        rttProbe: (host: String, ports: List<Int>) -> Double? = { h, p -> measureHostRttMs(h, p) },
        interRoundPauseMs: Long = 150L
    ): SplitLatencyReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe") } catch (e: SecurityException) {
            return SplitLatencyReport(gatewayIp = gatewayIp, ispTarget = ispTarget, status = "Blocked by App TX/Net Lock", error = e.message)
        }
        val gwSamples = mutableListOf<Double>()
        val ispSamples = mutableListOf<Double>()
        var gwFailed = 0
        var ispFailed = 0
        val cancelLatch = CountDownLatch(1)
        val lockListener = AtlasSecurityGuards.registerOnAirGapEnabled { cancelLatch.countDown() }

        try {
            for (round in 0 until rounds) {
                if (Thread.currentThread().isInterrupted) {
                    return SplitLatencyReport(
                        gatewayIp = gatewayIp,
                        ispTarget = ispTarget,
                        gatewaySamplesMs = gwSamples,
                        ispSamplesMs = ispSamples,
                        status = "Cancelled after $round/$rounds rounds",
                        error = "Split latency probe cancelled"
                    )
                }
                AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe")
                if (gatewayIp != null) {
                    val ms = rttProbe(gatewayIp, listOf(80, 443, 53))
                    if (ms != null) gwSamples += ms else gwFailed++
                }
                AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe")
                val ispMs = rttProbe(ispTarget, listOf(443, 53, 80))
                if (ispMs != null) ispSamples += ispMs else ispFailed++
                if (round + 1 < rounds && interRoundPauseMs > 0L) {
                    try {
                        if (cancelLatch.await(interRoundPauseMs, TimeUnit.MILLISECONDS)) {
                            AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe")
                        }
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return SplitLatencyReport(
                            gatewayIp = gatewayIp,
                            ispTarget = ispTarget,
                            gatewaySamplesMs = gwSamples,
                            ispSamplesMs = ispSamples,
                            status = "Cancelled after ${round + 1}/$rounds rounds",
                            error = "Split latency probe interrupted"
                        )
                    }
                }
            }
        } catch (sec: SecurityException) {
            return SplitLatencyReport(
                gatewayIp = gatewayIp,
                ispTarget = ispTarget,
                gatewaySamplesMs = gwSamples,
                ispSamplesMs = ispSamples,
                status = "Stopped by App TX/Net Lock",
                error = sec.message ?: "App TX/Net Lock enabled during split latency probe"
            )
        } finally {
            AtlasSecurityGuards.unregisterOnAirGapEnabled(lockListener)
        }

        val gwAvg = gwSamples.takeIf { it.isNotEmpty() }?.average()
        val gwJitter = computeJitter(gwSamples)
        val gwLoss = if (gatewayIp == null) 0 else (gwFailed * 100) / rounds
        val ispAvg = ispSamples.takeIf { it.isNotEmpty() }?.average()
        val ispJitter = computeJitter(ispSamples)
        val ispLoss = (ispFailed * 100) / rounds

        val verdict = when {
            ispAvg == null -> "Upstream ($ispTarget) unreachable — check internet/WAN or firewall."
            gatewayIp != null && gwAvg != null && gwAvg > 25.0 -> "HIGH LOCAL LAN/WI-FI LATENCY (${"%.1f".format(gwAvg)} ms to gateway) — problem is local Wi-Fi/AP/router."
            gatewayIp != null && gwLoss >= 25 -> "LOCAL PACKET LOSS ($gwLoss% to gateway $gatewayIp) — check Wi-Fi interference or switch port."
            ispAvg > 80.0 || (ispJitter ?: 0.0) > 25.0 -> "LOCAL LAN HEALTHY · HIGH UPSTREAM ISP LATENCY/JITTER (${"%.1f".format(ispAvg)} ms avg) — upstream congestion."
            else -> "Both Local Gateway (${gwAvg?.let { "${"%.1f".format(it)} ms" } ?: "cellular/no-gw"}) and Upstream (${"%.1f".format(ispAvg)} ms) are healthy."
        }

        return SplitLatencyReport(
            status = "Completed $rounds rounds · $verdict",
            gatewayIp = gatewayIp,
            gatewayAvgMs = gwAvg,
            gatewayJitterMs = gwJitter,
            gatewayLossPct = gwLoss,
            gatewaySamplesMs = gwSamples,
            ispTarget = ispTarget,
            ispAvgMs = ispAvg,
            ispJitterMs = ispJitter,
            ispLossPct = ispLoss,
            ispSamplesMs = ispSamples,
            verdict = verdict
        )
    }

    internal fun measureHostRttMs(
        host: String,
        ports: List<Int>,
        connectAttempt: (String, Int) -> Double? = { h, p ->
            val t0 = System.nanoTime()
            AtlasSecurityGuards.createDirectSocket().use { s ->
                val closeListener = AtlasSecurityGuards.registerOnAirGapEnabled { try { s.close() } catch (_: Exception) { } }
                try {
                    AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe")
                    s.connect(InetSocketAddress(h, p), 1_500)
                } finally {
                    AtlasSecurityGuards.unregisterOnAirGapEnabled(closeListener)
                }
            }
            (System.nanoTime() - t0) / 1_000_000.0
        },
        icmpFallback: (String) -> Double? = { h ->
            val t0 = System.nanoTime()
            if (InetAddress.getByName(h).isReachable(1_500)) (System.nanoTime() - t0) / 1_000_000.0 else null
        }
    ): Double? {
        for (port in ports) {
            if (Thread.currentThread().isInterrupted) return null
            AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe")
            try {
                val ms = connectAttempt(host, port)
                if (ms != null) return ms
            } catch (sec: SecurityException) {
                throw sec
            } catch (_: Exception) { }
        }
        // Fallback ICMP/echo reachable
        if (Thread.currentThread().isInterrupted) return null
        AtlasSecurityGuards.assertNetworkAllowed("Split Latency Probe")
        return try {
            icmpFallback(host)
        } catch (sec: SecurityException) {
            throw sec
        } catch (_: Exception) { null }
    }

    fun computeJitter(samples: List<Double>): Double? {
        if (samples.size < 2) return null
        var sumDiff = 0.0
        for (i in 1 until samples.size) sumDiff += abs(samples[i] - samples[i - 1])
        return sumDiff / (samples.size - 1)
    }

    /** Exact DNS → TCP → TLS → TTFB HTTP Waterfall Timing probe (hardened against CRLF, scheme & proxy MITM). */
    fun probeHttpWaterfall(urlInput: String): HttpWaterfallReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe") } catch (e: SecurityException) {
            return HttpWaterfallReport(url = urlInput, error = e.message)
        }
        val norm = urlInput.trim().let {
            if (it.isBlank()) return HttpWaterfallReport(error = "Enter a URL (e.g. https://cloudflare.com)")
            if (it.contains("://")) it else "https://$it"
        }
        val uri = AtlasSecurityGuards.validateHttpUrl(norm)
            ?: return HttpWaterfallReport(url = norm, error = "Invalid URL: only http:// or https:// without control characters is allowed.")
        val rawSocket = java.util.concurrent.atomic.AtomicReference<Socket?>(null)
        val activeSocket = java.util.concurrent.atomic.AtomicReference<Socket?>(null)
        var lockListener: (() -> Unit)? = null
        return try {
            val host = AtlasSecurityGuards.sanitizeHttpToken(uri.host)
            val isHttps = uri.scheme.equals("https", true)
            val port = if (uri.port > 0) uri.port else if (isHttps) 443 else 80
            val rawPath = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val path = AtlasSecurityGuards.sanitizeHttpToken(rawPath)

            val tStart = System.nanoTime()
            AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")
            val addr = InetAddress.getByName(host)
            val tDns = System.nanoTime()

            AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")
            val raw = AtlasSecurityGuards.createDirectSocket()
            rawSocket.set(raw)
            activeSocket.set(raw)
            lockListener = AtlasSecurityGuards.registerOnAirGapEnabled {
                try { activeSocket.get()?.close() } catch (_: Exception) { }
                try { rawSocket.get()?.close() } catch (_: Exception) { }
            }
            AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")
            raw.soTimeout = 6_000
            raw.connect(InetSocketAddress(addr, port), 6_000)
            val tTcp = System.nanoTime()

            AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")
            val active: Socket = if (isHttps) {
                val sf = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = sf.createSocket(raw, host, port, true) as SSLSocket
                activeSocket.set(ssl)
                AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")
                ssl.soTimeout = 6_000
                val p = ssl.sslParameters
                p.serverNames = listOf(SNIHostName(host))
                p.endpointIdentificationAlgorithm = "HTTPS"
                ssl.sslParameters = p
                ssl.startHandshake()
                ssl
            } else raw
            val tTls = System.nanoTime()

            AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")
            val req = "HEAD $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: Atlas-NetOps/1.0\r\nConnection: close\r\n\r\n"
            active.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            active.getOutputStream().flush()
            val statusLine = BufferedReader(InputStreamReader(active.getInputStream())).readLine()
            val tTtfb = System.nanoTime()
            AtlasSecurityGuards.assertNetworkAllowed("HTTP Waterfall Probe")

            HttpWaterfallReport(
                url = norm,
                resolvedIp = addr.hostAddress,
                dnsMs = (tDns - tStart) / 1_000_000L,
                tcpMs = (tTcp - tDns) / 1_000_000L,
                tlsMs = if (isHttps) (tTls - tTcp) / 1_000_000L else 0L,
                ttfbMs = (tTtfb - tTls) / 1_000_000L,
                totalMs = (tTtfb - tStart) / 1_000_000L,
                statusLine = statusLine ?: "No status line"
            )
        } catch (e: Exception) {
            HttpWaterfallReport(url = norm, error = "${e.javaClass.simpleName}: ${e.message ?: "probe failed"}")
        } finally {
            try { activeSocket.get()?.close() } catch (_: Exception) { }
            try { rawSocket.get()?.close() } catch (_: Exception) { }
            lockListener?.let(AtlasSecurityGuards::unregisterOnAirGapEnabled)
        }
    }

    /** Discovers local LAN services via Android NsdManager (mDNS/Bonjour) + UDP SSDP M-SEARCH (UPnP). */
    fun discoverLocalServices(context: Context, durationMs: Long = 3_500L): ServiceDiscoveryReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("Local mDNS/SSDP Discovery") } catch (e: SecurityException) {
            return ServiceDiscoveryReport(status = "Blocked by App TX/Net Lock", error = e.message)
        }
        val found = CopyOnWriteArrayList<DiscoveredService>()
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = try { wifi?.createMulticastLock("AtlasNetOpsDiscovery")?.apply { setReferenceCounted(false); acquire() } } catch (_: Exception) { null }
        val nsd = context.getSystemService(NsdManager::class.java)
        val listeners = CopyOnWriteArrayList<NsdManager.DiscoveryListener>()
        val activeSsdpSocket = java.util.concurrent.atomic.AtomicReference<DatagramSocket?>(null)
        val abortedByLock = java.util.concurrent.atomic.AtomicBoolean(false)
        val latch = CountDownLatch(1)

        val lockListener = AtlasSecurityGuards.registerOnAirGapEnabled {
            abortedByLock.set(true)
            try { activeSsdpSocket.getAndSet(null)?.close() } catch (_: Exception) { }
            listeners.forEach { dl -> try { nsd?.stopServiceDiscovery(dl) } catch (_: Exception) { } }
            latch.countDown()
        }

        try {
            // 1. Android NsdManager mDNS/Bonjour
            val serviceTypes = listOf("_http._tcp.", "_ssh._tcp.", "_smb._tcp.", "_ipp._tcp.", "_googlecast._tcp.", "_airplay._tcp.", "_workstation._tcp.")
            if (nsd != null) {
                for (stype in serviceTypes) {
                    if (abortedByLock.get() || Thread.currentThread().isInterrupted) break
                    AtlasSecurityGuards.assertNetworkAllowed("Local mDNS Discovery")
                    val dl = object : NsdManager.DiscoveryListener {
                        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                        override fun onDiscoveryStarted(serviceType: String?) {}
                        override fun onDiscoveryStopped(serviceType: String?) {}
                        override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
                        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                            if (abortedByLock.get() || AtlasSecurityGuards.isAirGapEnabled()) return
                            try {
                                AtlasSecurityGuards.assertNetworkAllowed("Local mDNS Resolve")
                                @Suppress("DEPRECATION")
                                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(si: NsdServiceInfo?, err: Int) {
                                        if (si != null) {
                                            found += DiscoveredService("mDNS", si.serviceName ?: "Service", stype.trimEnd('.'), "unresolved", null, "Advertised on LAN")
                                        }
                                    }
                                    override fun onServiceResolved(si: NsdServiceInfo) {
                                        @Suppress("DEPRECATION")
                                        val ip = si.host?.hostAddress ?: "—"
                                        val txt = si.attributes.entries.take(3).joinToString(" · ") { (k, v) ->
                                            "$k=${v?.let { String(it, Charsets.UTF_8) } ?: ""}"
                                        }
                                        found += DiscoveredService("mDNS", si.serviceName ?: "Service", stype.trimEnd('.'), ip, si.port.takeIf { it > 0 }, txt.ifBlank { "Resolved mDNS" })
                                    }
                                })
                            } catch (_: Exception) { }
                        }
                    }
                    try {
                        AtlasSecurityGuards.assertNetworkAllowed("Local mDNS Discovery")
                        nsd.discoverServices(stype, NsdManager.PROTOCOL_DNS_SD, dl)
                        listeners += dl
                    } catch (sec: SecurityException) {
                        abortedByLock.set(true)
                        break
                    } catch (_: Exception) { }
                }
            }

            // 2. UDP SSDP M-SEARCH (UPnP routers, NAS, cameras, TVs, printers)
            if (!abortedByLock.get() && !AtlasSecurityGuards.isAirGapEnabled()) {
                val ssdpThread = Thread {
                    sendSsdpSearchInternal(
                        durationMs = durationMs,
                        activeSocketRef = activeSsdpSocket,
                        abortedByLock = abortedByLock,
                        found = found
                    )
                }
                ssdpThread.start()
                try {
                    latch.await(durationMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    try { activeSsdpSocket.getAndSet(null)?.close() } catch (_: Exception) { }
                }
                try { activeSsdpSocket.getAndSet(null)?.close() } catch (_: Exception) { }
                try { ssdpThread.join(400) } catch (_: Exception) { }
            }
        } catch (_: SecurityException) {
            abortedByLock.set(true)
        } finally {
            AtlasSecurityGuards.unregisterOnAirGapEnabled(lockListener)
            try { activeSsdpSocket.getAndSet(null)?.close() } catch (_: Exception) { }
            listeners.forEach { dl -> try { nsd?.stopServiceDiscovery(dl) } catch (_: Exception) { } }
            try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) { }
        }

        val deduped = found
            .distinctBy { "${it.protocol}|${it.hostIp}|${it.port}|${it.name.lowercase(Locale.US)}" }
            .sortedWith(compareBy<DiscoveredService> { it.protocol }.thenBy { it.hostIp }.thenBy { it.name })
            .take(50)

        if (abortedByLock.get() || AtlasSecurityGuards.isAirGapEnabled()) {
            return ServiceDiscoveryReport(
                status = "Stopped by App TX/Net Lock",
                services = deduped,
                error = "App TX/Net Lock enabled — halted mDNS/SSDP discovery immediately."
            )
        }

        return ServiceDiscoveryReport(
            status = if (deduped.isEmpty()) "No mDNS or SSDP services responded on this LAN (may be client-isolated Wi-Fi or cellular)."
            else "Discovered ${deduped.size} local service(s) (${deduped.count { it.protocol == "mDNS" }} mDNS · ${deduped.count { it.protocol.startsWith("SSDP") }} SSDP/UPnP)",
            services = deduped
        )
    }

    internal fun sendSsdpSearchInternal(
        durationMs: Long,
        activeSocketRef: java.util.concurrent.atomic.AtomicReference<DatagramSocket?> = java.util.concurrent.atomic.AtomicReference(null),
        abortedByLock: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        found: CopyOnWriteArrayList<DiscoveredService> = CopyOnWriteArrayList(),
        sendPacket: ((DatagramSocket, DatagramPacket) -> Unit)? = null
    ): Boolean {
        try {
            if (abortedByLock.get() || Thread.currentThread().isInterrupted) return false
            AtlasSecurityGuards.assertNetworkAllowed("Local SSDP M-SEARCH")
            DatagramSocket().use { sock ->
                activeSocketRef.set(sock)
                sock.soTimeout = 400
                val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n".toByteArray()
                val group = InetAddress.getByName("239.255.255.250")
                val outPkt = DatagramPacket(msg, msg.size, group, 1900)
                if (abortedByLock.get() || Thread.currentThread().isInterrupted) return false
                // Check and send under the transmit gate so the lock cannot engage between them.
                AtlasSecurityGuards.transmitGuarded("Local SSDP M-SEARCH Send") {
                    if (sendPacket != null) sendPacket(sock, outPkt) else sock.send(outPkt)
                }
                val end = System.currentTimeMillis() + (durationMs - 400L).coerceAtLeast(1000L)
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end && !abortedByLock.get() && !AtlasSecurityGuards.isAirGapEnabled() && !Thread.currentThread().isInterrupted) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val resp = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val ip = pkt.address.hostAddress ?: "—"
                        val server = Regex("^SERVER:\\s*(.+)$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).find(resp)?.groupValues?.get(1)?.trim()
                        val st = Regex("^ST:\\s*(.+)$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).find(resp)?.groupValues?.get(1)?.trim()
                        val loc = Regex("^LOCATION:\\s*(.+)$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).find(resp)?.groupValues?.get(1)?.trim()
                        val port = loc?.let { Regex(":(\\d+)/").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                        found += DiscoveredService(
                            protocol = "SSDP/UPnP",
                            name = server?.take(48) ?: "UPnP Device",
                            serviceType = st?.substringAfterLast(':')?.take(32) ?: "UPnP",
                            hostIp = ip,
                            port = port,
                            detail = loc?.take(80) ?: (st ?: "SSDP response")
                        )
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        break
                    }
                }
                return true
            }
        } catch (_: SecurityException) {
            abortedByLock.set(true)
            return false
        } catch (_: Exception) {
            return false
        } finally {
            activeSocketRef.set(null)
        }
    }

    /** Public Egress IP, ASN/ISP, CGNAT detector & RDAP lookup. */
    fun inspectPublicEgress(context: Context): PublicEgressReport {
        val (_, localIp) = detectGatewayAndLocalIp(context)
        return try {
            val body = httpGetText("https://ipwho.is/")
            val ip = extractJsonStr(body, "ip")
            val isp = extractJsonStr(body, "isp") ?: extractJsonStr(body, "org")
            val asn = Regex("\"asn\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.let { "AS$it" }
            val city = extractJsonStr(body, "city")
            val region = extractJsonStr(body, "region")
            val country = extractJsonStr(body, "country")
            val loc = listOfNotNull(city, region, country).joinToString(", ")

            val cgnat = when {
                localIp == null -> "Active local IPv4 unavailable (possibly IPv6-only)"
                localIp.startsWith("100.") -> {
                    val second = localIp.split('.').getOrNull(1)?.toIntOrNull() ?: -1
                    if (second in 64..127) "Carrier-Grade NAT (CGNAT 100.64.0.0/10) detected on local interface ($localIp)"
                    else "Local $localIp → Public ${ip ?: "?"}"
                }
                ip != null && localIp == ip -> "Direct Public IP (No NAT)"
                else -> "Standard NAT ($localIp → ${ip ?: "?"})"
            }
            PublicEgressReport(
                status = "Public Egress Verified (${ip ?: "unknown"})",
                publicIp = ip,
                localIpv4 = localIp,
                asn = asn,
                ispOrg = isp,
                location = loc.ifBlank { null },
                cgnatNote = cgnat
            )
        } catch (e: Exception) {
            PublicEgressReport(localIpv4 = localIp, status = "Public IP lookup failed", error = "${e.javaClass.simpleName}: ${e.message ?: "offline"}")
        }
    }

    fun queryRdap(rawQuery: String): String {
        val q = rawQuery.trim().removePrefix("https://").removePrefix("http://").substringBefore("/")
        if (q.isBlank()) return "Enter an IP address or domain name for RDAP lookup."
        val isIp = q.matches(Regex("^[0-9.]+$")) || q.contains(':')
        val url = if (isIp) "https://rdap.org/ip/$q" else "https://rdap.org/domain/$q"
        return try {
            val body = httpGetText(url)
            val handle = extractJsonStr(body, "handle")
            val name = extractJsonStr(body, "name") ?: extractJsonStr(body, "ldhName")
            val start = extractJsonStr(body, "startAddress")
            val end = extractJsonStr(body, "endAddress")
            val country = extractJsonStr(body, "country")
            val statusList = Regex("\"status\"\\s*:\\s*\\[([^\\]]+)\\]").find(body)?.groupValues?.get(1)
                ?.replace("\"", "")?.take(80)
            buildString {
                appendLine("RDAP (${if (isIp) "IP / RIR" else "Domain"}): ${name ?: q}")
                handle?.let { appendLine("Handle: $it${country?.let { c -> " · Country: $c" } ?: ""}") }
                if (start != null && end != null) appendLine("Range: $start – $end")
                statusList?.let { appendLine("Status: $it") }
            }.trim()
        } catch (e: Exception) {
            "RDAP query failed (${e.javaClass.simpleName}: ${e.message ?: "unavailable"})"
        }
    }

    /** Wake-on-LAN Magic Packet builder + UDP broadcast sender. */
    fun buildMagicPacket(macInput: String): ByteArray? {
        val hex = macInput.trim().uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (hex.length != 12) return null
        val macBytes = ByteArray(6) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (rep in 0 until 16) System.arraycopy(macBytes, 0, packet, 6 + rep * 6, 6)
        return packet
    }

    fun sendWolMagicPacket(context: Context, macInput: String, port: Int = 9): String {
        try { AtlasSecurityGuards.assertNetworkAllowed("Wake-on-LAN Broadcast") } catch (e: SecurityException) {
            return e.message ?: "Blocked by Air-Gap Mode"
        }
        val magic = buildMagicPacket(macInput) ?: return "Invalid MAC address (need 12 hex digits)."
        val directed = detectBroadcastAddress(context)
        val targets = listOf(directed, "255.255.255.255").distinct()
        return try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                targets.forEach { bcast ->
                    AtlasSecurityGuards.assertNetworkAllowed("Wake-on-LAN Broadcast")
                    val addr = InetAddress.getByName(bcast)
                    AtlasSecurityGuards.transmitGuarded("Wake-on-LAN Broadcast") {
                        sock.send(DatagramPacket(magic, magic.size, addr, port))
                    }
                }
            }
            "Sent 102-byte WoL magic packet for ${NetOpsCalculators.convertMac(macInput).colonFormat} → ${targets.joinToString(" & ")} (UDP/$port)."
        } catch (e: Exception) {
            "WoL failed: ${e.javaClass.simpleName}: ${e.message ?: "network error"}"
        }
    }

    fun loadWolHosts(context: Context): List<WolHostProfile> {
        val f = File(context.filesDir, WOL_FILE)
        val raw = dev.paulinotech.atlas.security.TitanFileEnvelope.readTextWithLegacyMigration(context, f) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            raw.lines().mapNotNull { line ->
                val p = line.split('\t')
                if (p.size >= 2) WolHostProfile(p[0], p[1], p.getOrElse(2) { "" }) else null
            }
        } catch (_: Exception) { emptyList() }
    }

    fun saveWolHosts(context: Context, hosts: List<WolHostProfile>) {
        try {
            val f = File(context.filesDir, WOL_FILE)
            val text = hosts.take(24).joinToString("\n") {
                "${it.name.replace('\t', ' ')}\t${it.mac.replace('\t', ' ')}\t${it.ipHint.replace('\t', ' ')}"
            }
            dev.paulinotech.atlas.security.TitanFileEnvelope.writeEncryptedText(context, f, text)
        } catch (_: Exception) { }
    }

    /** Unauthenticated SNTP clock-offset estimate; never a certificate of trusted device time. */
    fun checkNtpDrift(server: String = "time.google.com"): NtpDriftReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("NTP Clock-Drift Check") } catch (e: SecurityException) {
            return NtpDriftReport(server = server, status = "Blocked by Air-Gap Mode", error = e.message)
        }
        val host = server.trim().ifBlank { "time.google.com" }
        return try {
            val request = ByteArray(48)
            request[0] = 0x23 // LI=0, VN=4, Mode=3 (Client)
            val addr = InetAddress.getByName(host)
            DatagramSocket().use { sock ->
                val lockListener = AtlasSecurityGuards.registerOnAirGapEnabled { sock.close() }
                try {
                    sock.soTimeout = 4_000
                    sock.connect(addr, 123) // Kernel filters replies from other addresses and ports.
                    val t1 = System.currentTimeMillis()
                    val ntpSeconds = t1 / 1_000L + 2_208_988_800L
                    for (i in 0..3) request[40 + i] = (ntpSeconds ushr (24 - 8 * i)).toByte()
                    val nonce = ByteArray(4)
                    java.security.SecureRandom().nextBytes(nonce)
                    System.arraycopy(nonce, 0, request, 44, 4)
                    AtlasSecurityGuards.transmitGuarded("NTP Clock-Drift Check") {
                        sock.send(DatagramPacket(request, request.size, addr, 123))
                    }
                    val response = ByteArray(512)
                    val packet = DatagramPacket(response, response.size)
                    sock.receive(packet)
                    val t4 = System.currentTimeMillis()
                    val stratum = validateNtpResponse(request, response, packet.length, packet.address, packet.port, addr)
                    AtlasSecurityGuards.assertNetworkAllowed("NTP Clock-Drift Check")

                    val t2 = parseNtpTimestampMillis(response, 32)
                    val t3 = parseNtpTimestampMillis(response, 40)
                    val rtt = (t4 - t1) - (t3 - t2)
                    val offset = ((t2 - t1) + (t3 - t4)) / 2L
                    val absOff = abs(offset)
                    val verdict = when {
                        absOff <= 50 -> "Small estimated offset (±${absOff} ms). SNTP is unauthenticated; verify trusted device time separately."
                        absOff <= 500 -> "Estimated clock skew ${offset} ms. Verify trusted device time before security decisions."
                        else -> "Large estimated clock skew ${offset} ms. Check device time with a trusted source."
                    }
                    NtpDriftReport(
                        server = host,
                        status = "Unauthenticated SNTP reply (Stratum $stratum · RTT ${rtt.coerceAtLeast(0)} ms)",
                        offsetMs = offset,
                        rttMs = rtt.coerceAtLeast(0),
                        stratum = stratum,
                        verdict = verdict
                    )
                } finally {
                    sock.close()
                    AtlasSecurityGuards.unregisterOnAirGapEnabled(lockListener)
                }
            }
        } catch (e: Exception) {
            NtpDriftReport(server = host, status = "NTP query failed", error = "${e.javaClass.simpleName}: ${e.message ?: "UDP 123 blocked or unreachable"}")
        }
    }

    internal fun validateNtpResponse(
        request: ByteArray, response: ByteArray, length: Int,
        source: InetAddress, sourcePort: Int, expectedSource: InetAddress
    ): Int {
        if (request.size < 48 || length < 48 || length > response.size) throw java.io.IOException("Short or malformed NTP reply")
        if (source != expectedSource || sourcePort != 123) throw java.io.IOException("NTP reply from unexpected peer")
        val flags = response[0].toInt() and 0xFF
        val leap = flags ushr 6
        val version = (flags ushr 3) and 0x07
        val mode = flags and 0x07
        if (leap == 3 || version !in 3..4 || mode != 4) throw java.io.IOException("Invalid NTP reply flags")
        val stratum = response[1].toInt() and 0xFF
        if (stratum !in 1..15) throw java.io.IOException("Invalid NTP stratum")
        if (!(0..7).all { response[24 + it] == request[40 + it] }) throw java.io.IOException("NTP originate timestamp mismatch")
        if ((32..39).all { response[it] == 0.toByte() } || (40..47).all { response[it] == 0.toByte() }) {
            throw java.io.IOException("Missing NTP server timestamp")
        }
        return stratum
    }

    fun parseNtpTimestampMillis(buf: ByteArray, offset: Int): Long {
        var secs = 0L
        var frac = 0L
        for (i in 0..3) secs = (secs shl 8) or (buf[offset + i].toLong() and 0xFFL)
        for (i in 4..7) frac = (frac shl 8) or (buf[offset + i].toLong() and 0xFFL)
        val unixSecs = secs - 2_208_988_800L
        val millis = (frac * 1000L) ushr 32
        return unixSecs * 1000L + millis
    }

    /** Authorized TCP service banner reader (SSH, SMTP, IMAP, FTP, Redis, HTTP). */
    fun grabTcpBanner(hostInput: String, port: Int): TcpBannerReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("TCP Banner Probe") } catch (e: SecurityException) {
            return TcpBannerReport(host = hostInput, port = port, status = "Blocked by Air-Gap Mode", error = e.message)
        }
        val host = hostInput.trim()
        if (host.isBlank() || port !in 1..65535) {
            return TcpBannerReport(host = host, port = port, error = "Enter valid authorized host and port (1..65535).")
        }
        return try {
            val t0 = System.nanoTime()
            AtlasSecurityGuards.createDirectSocket().use { s ->
                s.soTimeout = 3_000
                AtlasSecurityGuards.assertNetworkAllowed("TCP Banner Probe")
                s.connect(InetSocketAddress(host, port), 4_000)
                val rtt = (System.nanoTime() - t0) / 1_000_000L
                val inp = s.getInputStream()
                val buf = ByteArray(512)
                var read = try { inp.read(buf) } catch (_: Exception) { -1 }
                if (read <= 0 && port in listOf(80, 8080, 8000, 8008, 8888)) {
                    AtlasSecurityGuards.assertNetworkAllowed("TCP Banner Probe")
                    s.getOutputStream().write("HEAD / HTTP/1.0\r\nHost: $host\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().flush()
                    read = try { inp.read(buf) } catch (_: Exception) { -1 }
                }
                val rawBanner = if (read > 0) {
                    String(buf, 0, read, Charsets.US_ASCII)
                        .map { ch -> if (ch == '\r' || ch == '\n' || ch in ' '..'~') ch else '.' }
                        .joinToString("").trim().take(280)
                } else "(Connected in ${rtt} ms; service did not send an unsolicited greeting banner)"
                TcpBannerReport(
                    host = host,
                    port = port,
                    rttMs = rtt,
                    banner = rawBanner,
                    status = "TCP connected to $host:$port in $rtt ms"
                )
            }
        } catch (e: Exception) {
            TcpBannerReport(host = host, port = port, status = "Banner read failed", error = "${e.javaClass.simpleName}: ${e.message ?: "connection refused"}")
        }
    }

    private fun httpGetText(urlStr: String): String {
        AtlasSecurityGuards.assertNetworkAllowed("NetOps HTTPS Lookup")
        val safeUri = AtlasSecurityGuards.validateHttpUrl(urlStr)
            ?: throw IllegalArgumentException("Blocked invalid HTTP URL")
        val conn = AtlasSecurityGuards.openDirectConnection(safeUri).apply {
            connectTimeout = 6_000
            readTimeout = 6_000
            setRequestProperty("User-Agent", "Atlas-NetOps/1.0")
            setRequestProperty("Accept", "application/json")
        }
        val lockListener = AtlasSecurityGuards.registerOnAirGapEnabled { conn.disconnect() }
        return try {
            AtlasSecurityGuards.assertNetworkAllowed("NetOps HTTPS Lookup")
            val body = conn.inputStream.use { AtlasSecurityGuards.readBoundedUtf8(it) }
            AtlasSecurityGuards.assertNetworkAllowed("NetOps HTTPS Lookup")
            body
        } finally {
            conn.disconnect()
            AtlasSecurityGuards.unregisterOnAirGapEnabled(lockListener)
        }
    }

    private fun extractJsonStr(json: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.takeIf { it.isNotBlank() }
}

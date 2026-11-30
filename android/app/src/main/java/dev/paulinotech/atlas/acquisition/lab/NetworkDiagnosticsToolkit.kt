package dev.paulinotech.atlas.acquisition.lab

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

@Immutable
data class LiveLanHost(val ip: String, val hostName: String?, val rttMs: Int)

@Immutable
data class NetworkToolkitUiState(
    val wifiStandardLabel: String = "Unknown",
    val linkSummary: String = "Tap Refresh to inspect active Wi-Fi 7 / 6E PHY, MLO links, IP, Gateway & DNS.",
    val localIpv4: String? = null,
    val localIpv6: String? = null,
    val gatewayIp: String? = null,
    val dnsServers: List<String> = emptyList(),
    val mtu: Int? = null,
    val mloLinksCount: Int = 0,
    val pingBusy: Boolean = false,
    val pingResult: String = "",
    val dnsBusy: Boolean = false,
    val dnsResult: String = "",
    val sweepBusy: Boolean = false,
    val sweepStatus: String = "",
    val sweepHosts: List<LiveLanHost> = emptyList()
)

/**
 * Pixel Wi-Fi 7 MLO / PHY Link Inspector + Interactive Ping/Jitter, DNS Resolver & Fast Local /24 LAN Sweeper.
 * Reuses Atlas's existing ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE & INTERNET permissions — zero new permissions.
 */
object NetworkDiagnosticsToolkit {

    @SuppressLint("MissingPermission")
    fun inspectActiveNetwork(context: Context): NetworkToolkitUiState {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wm = context.getSystemService(WifiManager::class.java)
        val activeNet = cm?.activeNetwork
        val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
        val props = activeNet?.let { cm.getLinkProperties(it) }

        val ipv4 = props?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        val ipv6 = props?.linkAddresses?.map { it.address }?.firstOrNull { it !is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        val gw = props?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
            ?: props?.routes?.firstOrNull { it.gateway != null && it.gateway?.isAnyLocalAddress == false }?.gateway?.hostAddress
        val dns = props?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
        val mtu = props?.mtu?.takeIf { it > 0 }

        @Suppress("DEPRECATION")
        val wifiInfo: WifiInfo? = (caps?.transportInfo as? WifiInfo) ?: try { wm?.connectionInfo } catch (_: Exception) { null }

        val stdLabel = wifiInfo?.let { wifiStandardName(it.wifiStandard) } ?: "No active Wi-Fi"
        val mloCount = if (Build.VERSION.SDK_INT >= 34 && wifiInfo != null) {
            try { wifiInfo.associatedMloLinks.size } catch (_: Exception) { 0 }
        } else 0

        val summary = if (wifiInfo != null && wifiInfo.frequency > 0) {
            val band = when {
                wifiInfo.frequency >= 5925 -> "6 GHz"
                wifiInfo.frequency >= 4900 -> "5 GHz"
                else -> "2.4 GHz"
            }
            val tx = wifiInfo.txLinkSpeedMbps
            val rx = wifiInfo.rxLinkSpeedMbps
            val maxTx = wifiInfo.maxSupportedTxLinkSpeedMbps
            val mloPart = if (mloCount > 1) " · Wi-Fi 7 MLO ($mloCount links)" else ""
            "$stdLabel · $band (${wifiInfo.frequency} MHz) · RSSI ${wifiInfo.rssi} dBm · TX $tx / RX $rx Mbps (max $maxTx)$mloPart"
        } else if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) {
            "Active transport: Cellular WWAN · IP ${ipv4 ?: ipv6 ?: "—"}"
        } else {
            "No active Wi-Fi link detected"
        }

        return NetworkToolkitUiState(
            wifiStandardLabel = stdLabel,
            linkSummary = summary,
            localIpv4 = ipv4,
            localIpv6 = ipv6,
            gatewayIp = gw,
            dnsServers = dns,
            mtu = mtu,
            mloLinksCount = mloCount
        )
    }

    fun wifiStandardName(std: Int): String = when (std) {
        ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7 (802.11be)"
        ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6/6E (802.11ax)"
        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5 (802.11ac)"
        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4 (802.11n)"
        ScanResult.WIFI_STANDARD_LEGACY -> "Legacy 802.11a/b/g"
        else -> "Wi-Fi ($std)"
    }

    /** Sends 5 RTT probes (ICMP isReachable + TCP 443/80/53 fallback) and computes min/avg/max/jitter/loss. */
    suspend fun runPing(host: String, count: Int = 5): String = withContext(Dispatchers.IO) {
        try { dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("Ping Probe") } catch (e: SecurityException) {
            return@withContext e.message ?: "Blocked by Air-Gap Mode"
        }
        val target = host.trim().ifEmpty { "1.1.1.1" }
        val addr = try { InetAddress.getByName(target) } catch (e: Exception) {
            return@withContext "DNS error for '$target': ${e.message}"
        }
        val rtts = mutableListOf<Long>()
        try {
            repeat(count.coerceIn(1, 10)) {
                dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("Ping Probe")
                val rtt = probeHostRttMs(addr, 1200)
                if (rtt != null) rtts += rtt
            }
        } catch (sec: SecurityException) {
            return@withContext (sec.message ?: "Stopped by App TX/Net Lock")
        }
        if (rtts.isEmpty()) {
            return@withContext "$target (${addr.hostAddress}): 100% loss ($count/$count failed)"
        }
        val min = rtts.min()
        val max = rtts.max()
        val avg = rtts.average()
        val jitter = if (rtts.size >= 2) {
            rtts.zipWithNext { a, b -> kotlin.math.abs(a - b) }.average()
        } else 0.0
        val lossPct = ((count - rtts.size) * 100) / count
        "$target (${addr.hostAddress}) · ${rtts.size}/$count ok (${lossPct}% loss) · " +
            "min ${min}ms / avg ${"%.1f".format(avg)}ms / max ${max}ms · jitter ${"%.1f".format(jitter)}ms"
    }

    suspend fun resolveDns(host: String): String = withContext(Dispatchers.IO) {
        try { dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("DNS Lookup") } catch (e: SecurityException) {
            return@withContext e.message ?: "Blocked by Air-Gap Mode"
        }
        val target = host.trim().ifEmpty { "google.com" }
        val t0 = SystemClock.elapsedRealtime()
        try {
            val all = InetAddress.getAllByName(target)
            val ms = SystemClock.elapsedRealtime() - t0
            val ips = all.mapNotNull { it.hostAddress }.distinct().joinToString(", ")
            "$target (${ms}ms) -> $ips"
        } catch (e: Exception) {
            "DNS lookup failed for '$target': ${e.message}"
        }
    }

    /** Fast parallel sweep of the local /24 subnet (only runs on private RFC-1918 local IPv4!). */
    suspend fun sweepLocalSubnet(localIpv4: String?): Pair<String, List<LiveLanHost>> = withContext(Dispatchers.IO) {
        try { dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("LAN /24 Sweep") } catch (e: SecurityException) {
            return@withContext ((e.message ?: "Blocked by Air-Gap Mode") to emptyList())
        }
        val prefix = extractPrivate24Prefix(localIpv4)
            ?: return@withContext ("Connect to a private IPv4 Wi-Fi network (192.168.x.x / 10.x.x.x / 172.16-31.x.x) to sweep LAN." to emptyList())
        val t0 = SystemClock.elapsedRealtime()
        val found = try {
            coroutineScope {
                (1..254).chunked(32).flatMap { batch ->
                    batch.map { host ->
                        async(Dispatchers.IO) {
                            dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("LAN /24 Sweep")
                            val ip = "$prefix.$host"
                            val addr = InetAddress.getByName(ip)
                            val rtt = probeHostRttMs(addr, 220)
                            if (rtt != null) {
                                val name = try {
                                    val hn = addr.canonicalHostName
                                    if (hn != ip) hn else null
                                } catch (_: Exception) { null }
                                LiveLanHost(ip, name, rtt.toInt())
                            } else null
                        }
                    }.awaitAll().filterNotNull()
                }
            }.sortedBy { it.ip.substringAfterLast('.').toIntOrNull() ?: 0 }
        } catch (sec: SecurityException) {
            return@withContext ((sec.message ?: "Stopped by App TX/Net Lock") to emptyList())
        }
        val elapsed = (SystemClock.elapsedRealtime() - t0) / 1000f
        "Swept $prefix.1–254 in ${"%.1f".format(elapsed)}s · ${found.size} live host(s) responded" to found
    }

    fun extractPrivate24Prefix(ipv4: String?): String? {
        if (ipv4.isNullOrBlank()) return null
        val parts = ipv4.split(".")
        if (parts.size != 4) return null
        val a = parts[0].toIntOrNull() ?: return null
        val b = parts[1].toIntOrNull() ?: return null
        val isPrivate = (a == 10) || (a == 192 && b == 168) || (a == 172 && b in 16..31)
        return if (isPrivate) "${parts[0]}.${parts[1]}.${parts[2]}" else null
    }

    private fun probeHostRttMs(addr: InetAddress, timeoutMs: Int): Long? {
        dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("Host RTT Probe")
        val t0 = SystemClock.elapsedRealtime()
        try {
            if (addr.isReachable(timeoutMs)) return (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        } catch (_: Exception) {}
        // Fallback TCP SYN probe on common local/public ports (443, 80, 53)
        for (port in intArrayOf(443, 80, 53)) {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("Host RTT Probe")
            val s0 = SystemClock.elapsedRealtime()
            try {
                dev.paulinotech.atlas.security.AtlasSecurityGuards.createDirectSocket().use { sock ->
                    sock.connect(InetSocketAddress(addr, port), timeoutMs / 2)
                    return (SystemClock.elapsedRealtime() - s0).coerceAtLeast(1L)
                }
            } catch (connRefused: java.net.ConnectException) {
                // RST received = host IS alive on LAN!
                return (SystemClock.elapsedRealtime() - s0).coerceAtLeast(1L)
            } catch (sec: SecurityException) {
                throw sec
            } catch (_: Exception) {}
        }
        return null
    }
}

package dev.paulinotech.atlas.acquisition.lab

import androidx.compose.runtime.Immutable
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

@Immutable
data class Ipv4SubnetResult(
    val valid: Boolean = false,
    val input: String = "",
    val cidrNotation: String = "",
    val networkAddress: String = "",
    val broadcastAddress: String = "",
    val subnetMask: String = "",
    val wildcardMask: String = "",
    val firstUsable: String = "",
    val lastUsable: String = "",
    val totalAddresses: Long = 0,
    val usableHosts: Long = 0,
    val ipClassAndScope: String = "",
    val binaryIp: String = "",
    val binaryMask: String = "",
    val prefixLength: Int = 24,
    val childSubnets: List<String> = emptyList(),
    val error: String? = null
)

@Immutable
data class Ipv6PrefixResult(
    val valid: Boolean = false,
    val compressed: String = "",
    val expanded: String = "",
    val networkPrefix: String = "",
    val scope: String = "",
    val solicitedNodeMulticast: String = "",
    val error: String? = null
)

@Immutable
data class MacConvertResult(
    val valid: Boolean = false,
    val colonFormat: String = "",
    val ciscoFormat: String = "",
    val dashFormat: String = "",
    val bareHex: String = "",
    val vendor: String = "",
    val flags: String = "",
    val ipv6LinkLocalEui64: String = "",
    val error: String? = null
)

@Immutable
data class ReferenceEntry(
    val key: String,
    val category: String,
    val title: String,
    val detail: String
)

/**
 * 100% Offline Network Engineer & IT Math / Reference Toolkit:
 * - IPv4 CIDR / VLSM / Cisco Wildcard Mask + Subnet Splitter
 * - IPv6 Prefix Expander / Compressor / Solicited-Node Multicast
 * - MAC Format Converter (Linux / Cisco / Windows) + OUI Vendor + EUI-64
 * - Offline Searchable Ports, HTTP Status Codes & 5-Field Cron Decoder
 */
object NetOpsCalculators {

    private val OUI_VENDORS = mapOf(
        "00:0C:29" to "VMware",
        "00:50:56" to "VMware ESXi",
        "00:15:5D" to "Microsoft Hyper-V",
        "52:54:00" to "QEMU / KVM",
        "08:00:27" to "Oracle VirtualBox",
        "B8:27:EB" to "Raspberry Pi",
        "DC:A6:32" to "Raspberry Pi",
        "E4:5F:01" to "Raspberry Pi",
        "2C:CF:67" to "Raspberry Pi 5",
        "00:1A:2B" to "Ayecom",
        "00:1B:63" to "Apple",
        "3C:22:FB" to "Apple",
        "F0:18:98" to "Apple",
        "00:00:0C" to "Cisco Systems",
        "00:1B:D5" to "Cisco Systems",
        "F4:CF:E2" to "Cisco Systems",
        "00:1E:13" to "Cisco Meraki",
        "0C:8D:DB" to "Cisco Meraki",
        "74:83:C2" to "Ubiquiti UniFi",
        "F0:9F:C2" to "Ubiquiti Networks",
        "24:5A:4C" to "Ubiquiti Networks",
        "80:2A:A8" to "Ubiquiti Networks",
        "00:04:96" to "Extreme Networks",
        "00:17:A4" to "HPE / Aruba",
        "24:DE:C6" to "Aruba / HPE",
        "D8:C7:C8" to "Aruba / HPE",
        "00:05:85" to "Juniper Networks",
        "00:10:DB" to "Juniper Networks",
        "00:09:0F" to "Fortinet",
        "90:6C:AC" to "Fortinet",
        "00:1B:17" to "Palo Alto Networks",
        "D4:F4:BE" to "Palo Alto Networks",
        "00:1E:C9" to "Dell",
        "F8:B1:56" to "Dell",
        "00:11:32" to "Synology NAS",
        "24:5E:BE" to "QNAP NAS",
        "00:25:90" to "Supermicro",
        "AC:1F:6B" to "Supermicro",
        "3C:FD:FE" to "Intel Corporate",
        "00:1B:21" to "Intel Corporate",
        "44:07:0B" to "Google",
        "F4:F5:D8" to "Google",
        "D4:3A:2C" to "Google Pixel",
        "00:17:88" to "Philips Hue",
        "18:B4:30" to "Nest / Google"
    )

    private val PORT_REFERENCE = listOf(
        ReferenceEntry("20/21", "Port", "FTP (Data / Control)", "File Transfer Protocol (cleartext credentials — prefer SFTP/22)."),
        ReferenceEntry("22", "Port", "SSH / SFTP / SCP", "Secure Shell encrypted remote administration and file transfer."),
        ReferenceEntry("23", "Port", "Telnet", "Legacy unencrypted remote terminal (disable in favor of SSH)."),
        ReferenceEntry("25", "Port", "SMTP", "Simple Mail Transfer Protocol (server-to-server mail relay)."),
        ReferenceEntry("53", "Port", "DNS (UDP/TCP)", "Domain Name System; UDP for standard queries, TCP for >512B/AXFR."),
        ReferenceEntry("67/68", "Port", "DHCP (UDP)", "Dynamic Host Configuration Protocol (67 server, 68 client)."),
        ReferenceEntry("69", "Port", "TFTP (UDP)", "Trivial FTP used for PXE boot and network switch firmware."),
        ReferenceEntry("80", "Port", "HTTP", "Unencrypted web traffic (should 301 redirect to 443)."),
        ReferenceEntry("88", "Port", "Kerberos (TCP/UDP)", "Active Directory authentication tickets (sensitive to >5 min clock skew)."),
        ReferenceEntry("123", "Port", "NTP (UDP)", "Network Time Protocol for millisecond clock synchronization."),
        ReferenceEntry("135", "Port", "MS-RPC", "Microsoft Endpoint Mapper / DCOM."),
        ReferenceEntry("137-139", "Port", "NetBIOS", "Legacy Windows name resolution and SMB session service."),
        ReferenceEntry("161/162", "Port", "SNMP (UDP)", "Network monitoring queries (161) and traps (162) — prefer SNMPv3."),
        ReferenceEntry("179", "Port", "BGP (TCP)", "Border Gateway Protocol inter-AS internet routing."),
        ReferenceEntry("389", "Port", "LDAP", "Directory queries (Active Directory/OpenLDAP; prefer LDAPS 636)."),
        ReferenceEntry("443", "Port", "HTTPS / QUIC", "TLS-encrypted HTTP (TCP) and HTTP/3 QUIC (UDP)."),
        ReferenceEntry("445", "Port", "SMB / CIFS", "Windows file sharing & AD SYSVOL (block at internet perimeter!)."),
        ReferenceEntry("514", "Port", "Syslog (UDP)", "Standard network gear & Linux log forwarding (TCP 6514 for TLS)."),
        ReferenceEntry("587", "Port", "SMTP Submission", "Authenticated mail submission with STARTTLS."),
        ReferenceEntry("636", "Port", "LDAPS", "TLS-encrypted LDAP directory queries."),
        ReferenceEntry("853", "Port", "DNS-over-TLS (DoT)", "Encrypted DNS transport used by Android Private DNS."),
        ReferenceEntry("1433", "Port", "Microsoft SQL Server", "TDS database engine default port."),
        ReferenceEntry("1812/1813", "Port", "RADIUS (UDP)", "802.1X / Wi-Fi Enterprise authentication (1812) & accounting (1813)."),
        ReferenceEntry("2049", "Port", "NFS", "Network File System (Linux/UNIX/VMware datastores)."),
        ReferenceEntry("3306", "Port", "MySQL / MariaDB", "Relational database default port."),
        ReferenceEntry("3389", "Port", "RDP", "Microsoft Remote Desktop Protocol (never expose directly to internet)."),
        ReferenceEntry("5060/5061", "Port", "SIP / SIPS", "VoIP call signaling (5061 TLS)."),
        ReferenceEntry("5353", "Port", "mDNS / Bonjour (UDP)", "Multicast local service discovery (224.0.0.251)."),
        ReferenceEntry("5432", "Port", "PostgreSQL", "PostgreSQL relational database."),
        ReferenceEntry("5900", "Port", "VNC / RFB", "Remote framebuffer screen sharing."),
        ReferenceEntry("6379", "Port", "Redis", "In-memory key-value store (bind localhost/auth required)."),
        ReferenceEntry("6443", "Port", "Kubernetes API", "HTTPS control-plane API server."),
        ReferenceEntry("8080/8443", "Port", "Alt HTTP / HTTPS", "Common reverse proxy, Tomcat, UniFi, and admin dashboard ports."),
        ReferenceEntry("9100", "Port", "HP JetDirect / RAW Print", "Direct TCP network printer spooler port."),
        ReferenceEntry("51820", "Port", "WireGuard (UDP)", "Modern kernel-space VPN tunnel default port.")
    )

    private val HTTP_STATUS_REFERENCE = listOf(
        ReferenceEntry("200", "HTTP", "200 OK", "Standard successful response."),
        ReferenceEntry("204", "HTTP", "204 No Content", "Success with intentionally empty response body."),
        ReferenceEntry("301", "HTTP", "301 Moved Permanently", "Permanent redirect (cached aggressively by browsers)."),
        ReferenceEntry("302", "HTTP", "302 Found", "Temporary redirect (often used in SSO/OAuth login flows)."),
        ReferenceEntry("304", "HTTP", "304 Not Modified", "Client cache is still fresh via ETag/If-Modified-Since."),
        ReferenceEntry("400", "HTTP", "400 Bad Request", "Malformed syntax, invalid JSON, or oversized header."),
        ReferenceEntry("401", "HTTP", "401 Unauthorized", "Missing or invalid authentication credentials / expired token."),
        ReferenceEntry("403", "HTTP", "403 Forbidden", "Authenticated or IP-matched, but permission/ACL denied."),
        ReferenceEntry("404", "HTTP", "404 Not Found", "Resource does not exist (or hidden intentionally)."),
        ReferenceEntry("429", "HTTP", "429 Too Many Requests", "Rate limiter / WAF throttling triggered (check Retry-After)."),
        ReferenceEntry("500", "HTTP", "500 Internal Server Error", "Unhandled backend application exception."),
        ReferenceEntry("502", "HTTP", "502 Bad Gateway", "Reverse proxy (Nginx/ALB/Cloudflare) got invalid response from upstream."),
        ReferenceEntry("503", "HTTP", "503 Service Unavailable", "Backend overloaded, down, or in maintenance mode."),
        ReferenceEntry("504", "HTTP", "504 Gateway Timeout", "Reverse proxy timed out waiting for upstream server to reply.")
    )

    fun calculateIpv4Cidr(rawInput: String): Ipv4SubnetResult {
        val cleaned = rawInput.trim()
        if (cleaned.isEmpty()) return Ipv4SubnetResult(error = "Enter CIDR (e.g. 10.42.18.130/26) or IP + mask.")
        val (ipStr, prefix) = when {
            cleaned.contains('/') -> {
                val p = cleaned.substringAfter('/').trim().toIntOrNull()
                    ?: return Ipv4SubnetResult(input = cleaned, error = "Prefix must be 0..32.")
                cleaned.substringBefore('/').trim() to p
            }
            cleaned.contains(' ') -> {
                val parts = cleaned.split(Regex("\\s+"))
                val maskInt = parseIpv4(parts.getOrNull(1).orEmpty())
                    ?: return Ipv4SubnetResult(input = cleaned, error = "Invalid subnet mask.")
                val p = maskToPrefix(maskInt)
                    ?: return Ipv4SubnetResult(input = cleaned, error = "Non-contiguous subnet mask.")
                parts[0] to p
            }
            else -> cleaned to 24
        }
        if (prefix !in 0..32) return Ipv4SubnetResult(input = cleaned, error = "Prefix /$prefix must be in 0..32.")
        val ip = parseIpv4(ipStr) ?: return Ipv4SubnetResult(input = cleaned, error = "Invalid IPv4 address: $ipStr")

        val mask: Long = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val wildcard: Long = mask.inv() and 0xFFFFFFFFL
        val network: Long = ip and mask
        val broadcast: Long = network or wildcard
        val total: Long = 1L shl (32 - prefix)
        val (usable, first, last) = when (prefix) {
            32 -> Triple(1L, network, network)
            31 -> Triple(2L, network, broadcast) // RFC 3021 P2P link
            else -> Triple((total - 2L).coerceAtLeast(0L), network + 1L, broadcast - 1L)
        }
        val childPrefix = (prefix + 2).coerceAtMost(30)
        val children = if (prefix < 30) splitSubnets(network, prefix, childPrefix, maxCount = 8) else emptyList()

        return Ipv4SubnetResult(
            valid = true,
            input = cleaned,
            cidrNotation = "${formatIpv4(network)}/$prefix",
            networkAddress = formatIpv4(network),
            broadcastAddress = formatIpv4(broadcast),
            subnetMask = formatIpv4(mask),
            wildcardMask = formatIpv4(wildcard),
            firstUsable = formatIpv4(first),
            lastUsable = formatIpv4(last),
            totalAddresses = total,
            usableHosts = usable,
            ipClassAndScope = classifyIpv4Scope(ip),
            binaryIp = formatBinaryIpv4(ip),
            binaryMask = formatBinaryIpv4(mask),
            prefixLength = prefix,
            childSubnets = children
        )
    }

    fun splitSubnets(network: Long, parentPrefix: Int, childPrefix: Int, maxCount: Int = 8): List<String> {
        if (childPrefix <= parentPrefix || childPrefix > 32) return emptyList()
        val count = (1L shl (childPrefix - parentPrefix)).coerceAtMost(maxCount.toLong()).toInt()
        val step = 1L shl (32 - childPrefix)
        return (0 until count).map { idx ->
            val net = (network + idx * step) and 0xFFFFFFFFL
            val bcast = (net + step - 1L) and 0xFFFFFFFFL
            "${formatIpv4(net)}/$childPrefix (${formatIpv4(net + 1)} – ${formatIpv4(bcast - 1)})"
        }
    }

    fun calculateIpv6(rawInput: String): Ipv6PrefixResult {
        val cleaned = rawInput.trim()
        if (cleaned.isEmpty()) return Ipv6PrefixResult(error = "Enter an IPv6 address or prefix (e.g. 2001:db8::1/64).")
        val addrStr = cleaned.substringBefore('/').trim()
        val prefix = cleaned.substringAfter('/', "64").trim().toIntOrNull()?.takeIf { it in 0..128 }
            ?: return Ipv6PrefixResult(error = "IPv6 prefix must be 0..128.")
        return try {
            val inet = InetAddress.getByName(addrStr) as? Inet6Address
                ?: return Ipv6PrefixResult(error = "Not a valid IPv6 address.")
            val bytes = inet.address
            val groups = (0 until 8).map { i ->
                ((bytes[i * 2].toInt() and 0xFF) shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF)
            }
            val expanded = groups.joinToString(":") { "%04x".format(it) }
            val compressed = inet.hostAddress?.substringBefore('%') ?: expanded

            // Mask prefix bytes
            val netBytes = ByteArray(16)
            for (bit in 0 until prefix) {
                val byteIdx = bit / 8
                val mask = 1 shl (7 - (bit % 8))
                netBytes[byteIdx] = (netBytes[byteIdx].toInt() or (bytes[byteIdx].toInt() and mask)).toByte()
            }
            val netAddr = InetAddress.getByAddress(netBytes).hostAddress ?: expanded

            val scope = when {
                inet.isLoopbackAddress -> "Loopback (::1)"
                inet.isLinkLocalAddress -> "Link-Local Unicast (fe80::/10)"
                inet.isMulticastAddress -> "Multicast (ff00::/8)"
                (bytes[0].toInt() and 0xFE) == 0xFC -> "Unique Local Address — ULA (fc00::/7)"
                (bytes[0].toInt() and 0xE0) == 0x20 -> "Global Unicast (2000::/3)"
                else -> "Special / Reserved"
            }
            val solicited = "ff02::1:ff%02x:%02x%02x".format(
                bytes[13].toInt() and 0xFF,
                bytes[14].toInt() and 0xFF,
                bytes[15].toInt() and 0xFF
            )
            Ipv6PrefixResult(
                valid = true,
                compressed = "$compressed/$prefix",
                expanded = expanded,
                networkPrefix = "$netAddr/$prefix",
                scope = scope,
                solicitedNodeMulticast = solicited
            )
        } catch (e: Exception) {
            Ipv6PrefixResult(error = "Invalid IPv6: ${e.message ?: addrStr}")
        }
    }

    fun convertMac(rawInput: String): MacConvertResult {
        val hex = rawInput.trim().uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (hex.length != 12) return MacConvertResult(error = "Enter a 12-hex-digit MAC (e.g. AA:BB:CC:DD:EE:FF or aabb.ccdd.eeff).")
        val octets = (0 until 12 step 2).map { hex.substring(it, it + 2) }
        val colon = octets.joinToString(":")
        val dash = octets.joinToString("-")
        val cisco = "${hex.substring(0, 4)}.${hex.substring(4, 8)}.${hex.substring(8, 12)}".lowercase(Locale.US)
        val b0 = octets[0].toInt(16)
        val isMulticast = (b0 and 0x01) != 0
        val isLocal = (b0 and 0x02) != 0
        val oui = octets.take(3).joinToString(":")
        val vendor = OUI_VENDORS[oui] ?: if (isLocal) "Locally Administered / Randomized" else "OUI $oui (Unlisted)"
        val flags = "${if (isMulticast) "Multicast" else "Unicast"} · ${if (isLocal) "Locally Administered (Randomized/Virtual)" else "Universally Administered (Factory OUI)"}"

        // Modified EUI-64 link-local IPv6
        val flippedB0 = "%02x".format(b0 xor 0x02)
        val eui64 = "fe80::$flippedB0${octets[1].lowercase(Locale.US)}:${octets[2].lowercase(Locale.US)}ff:fe${octets[3].lowercase(Locale.US)}:${octets[4].lowercase(Locale.US)}${octets[5].lowercase(Locale.US)}"

        return MacConvertResult(
            valid = true,
            colonFormat = colon,
            ciscoFormat = cisco,
            dashFormat = dash,
            bareHex = hex,
            vendor = vendor,
            flags = flags,
            ipv6LinkLocalEui64 = eui64
        )
    }

    fun searchReference(query: String): List<ReferenceEntry> {
        val q = query.trim()
        if (q.isEmpty()) return (PORT_REFERENCE.take(6) + HTTP_STATUS_REFERENCE.take(4))
        // Check if query looks like a 5-field cron expression
        val cronExplanation = explainCron(q)
        val all = PORT_REFERENCE + HTTP_STATUS_REFERENCE
        val matches = all.filter {
            it.key.contains(q, true) || it.title.contains(q, true) || it.detail.contains(q, true)
        }.take(12)
        return if (cronExplanation != null) {
            listOf(ReferenceEntry(q, "Cron", "Cron Schedule Decoded", cronExplanation)) + matches
        } else matches
    }

    fun explainCron(expr: String): String? {
        val parts = expr.trim().split(Regex("\\s+"))
        if (parts.size != 5) return null
        val allowed = Regex("^[0-9*,/-]+$")
        if (parts.any { !allowed.matches(it) }) return null
        val (min, hour, dom, mon, dow) = parts
        val minDesc = when {
            min == "*" -> "every minute"
            min.startsWith("*/") -> "every ${min.drop(2)} minutes"
            else -> "at minute $min"
        }
        val hourDesc = when {
            hour == "*" -> "of every hour"
            hour.startsWith("*/") -> "every ${hour.drop(2)} hours"
            hour.contains('-') -> "during hours $hour"
            else -> "at hour ${hour.padStart(2, '0')}:xx"
        }
        val domDesc = if (dom == "*") "" else ", on day-of-month $dom"
        val monDesc = if (mon == "*") "" else ", in month $mon"
        val dowDesc = when (dow) {
            "*" -> ""
            "1-5" -> ", Monday–Friday"
            "0,6", "6,0" -> ", weekends (Sat–Sun)"
            else -> ", day-of-week $dow (0=Sun)"
        }
        return "Runs $minDesc $hourDesc$domDesc$monDesc$dowDesc."
    }

    private fun parseIpv4(s: String): Long? {
        val parts = s.split('.')
        if (parts.size != 4) return null
        var acc = 0L
        for (p in parts) {
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            acc = (acc shl 8) or v.toLong()
        }
        return acc
    }

    private fun maskToPrefix(mask: Long): Int? {
        var seenZero = false
        var ones = 0
        for (bit in 31 downTo 0) {
            val isOne = ((mask ushr bit) and 1L) == 1L
            if (isOne) {
                if (seenZero) return null
                ones++
            } else {
                seenZero = true
            }
        }
        return ones
    }

    private fun formatIpv4(ip: Long): String =
        "${(ip ushr 24) and 255}.${(ip ushr 16) and 255}.${(ip ushr 8) and 255}.${ip and 255}"

    private fun formatBinaryIpv4(ip: Long): String =
        listOf(24, 16, 8, 0).joinToString(".") { shift ->
            ((ip ushr shift) and 255).toString(2).padStart(8, '0')
        }

    private fun classifyIpv4Scope(ip: Long): String {
        val a = ((ip ushr 24) and 255).toInt()
        val b = ((ip ushr 16) and 255).toInt()
        return when {
            a == 10 -> "RFC 1918 Private (Class A · 10.0.0.0/8)"
            a == 172 && b in 16..31 -> "RFC 1918 Private (Class B · 172.16.0.0/12)"
            a == 192 && b == 168 -> "RFC 1918 Private (Class C · 192.168.0.0/16)"
            a == 100 && b in 64..127 -> "RFC 6598 Carrier-Grade NAT (CGNAT · 100.64.0.0/10)"
            a == 127 -> "Loopback (127.0.0.0/8)"
            a == 169 && b == 254 -> "Link-Local / APIPA (169.254.0.0/16)"
            a in 224..239 -> "Multicast (224.0.0.0/4)"
            a >= 240 -> "Reserved / Experimental"
            else -> "Publicly Routable Internet Space"
        }
    }
}

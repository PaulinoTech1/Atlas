package dev.paulinotech.atlas.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.Process
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.util.Arrays
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Centralized OWASP MASVS v2.1 (L2) defensive security guards for Atlas:
 * - CWE-400: Bounded network stream reading (prevents OOM DoS)
 * - CWE-113 / CWE-918: Strict http/https validation, CRLF blocking & redirect-boundary SSRF defense
 * - MASVS-NETWORK-1: Explicit TLS hostname verification for raw SSLSocket handshakes
 * - MASVS-STORAGE-1: Android 13+ EXTRA_IS_SENSITIVE clipboard masking, 30s auto-clear & 0600 file perms
 * - Hardware Bus Hygiene: USB serial ANSI escape stripping & line-length bounding
 */
object AtlasSecurityGuards {

    const val DEFAULT_MAX_HTTP_BYTES = 256 * 1024 // 256 KiB cap
    const val SENSITIVE_CLIPBOARD_TTL_MS = 30_000L

    private val _airGapMode = MutableStateFlow(false)
    val airGapMode = _airGapMode.asStateFlow()

    @Volatile
    private var lockBaselineUidTxBytes: Long = TrafficStats.UNSUPPORTED.toLong()

    private val airGapEnabledListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun registerOnAirGapEnabled(listener: () -> Unit): () -> Unit {
        airGapEnabledListeners.add(listener)
        if (_airGapMode.value) {
            try { listener() } catch (_: Exception) { }
        }
        return listener
    }

    fun unregisterOnAirGapEnabled(listener: () -> Unit) {
        airGapEnabledListeners.remove(listener)
    }

    private var mainHandler: Handler? = null
    private var pendingClipClear: Runnable? = null
    private val ANSI_CSI_REGEX = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
    private val secureWindowTokens = LinkedHashSet<String>()

    /**
     * Ref-counted FLAG_SECURE coordinator so Titan Vault, Arduino EEPROM, and sensitive QR screens
     * never accidentally clear each other's screenshot protection when disposed.
     */
    @Synchronized
    fun setSecureWindowToken(window: Window?, token: String, active: Boolean) {
        if (active) secureWindowTokens.add(token) else secureWindowTokens.remove(token)
        if (secureWindowTokens.isNotEmpty()) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    @Synchronized
    fun activeSecureWindowTokens(): Set<String> = secureWindowTokens.toSet()

    /**
     * Makes "check the lock, then transmit" atomic with respect to [setAirGapMode].
     *
     * Without it a sender can pass [assertNetworkAllowed], the lock engages and records its
     * UID TX baseline, and the packet then leaves after the baseline. That is how a single
     * 122-byte SSDP M-SEARCH (94-byte payload + UDP + IPv4 headers) could appear after the lock.
     * Senders hold the read lock across the check and one short send; enabling the lock takes
     * the write lock, so in-flight sends finish first and every later send is refused.
     */
    private val transmitGate = java.util.concurrent.locks.ReentrantReadWriteLock()

    /**
     * Runs [send] only if App TX/Net Lock is off, and keeps the lock from engaging until it returns.
     * Use it for a single short, non-blocking transmission such as one UDP datagram. Do not wrap a
     * blocking connect or read: enabling the lock waits for the gate and may run on the UI thread.
     */
    fun <T> transmitGuarded(feature: String, send: () -> T): T {
        val gate = transmitGate.readLock()
        gate.lock()
        try {
            assertNetworkAllowed(feature)
            return send()
        } finally {
            gate.unlock()
        }
    }

    fun setAirGapMode(enabled: Boolean) {
        if (_airGapMode.value != enabled) {
            if (enabled && transmitGate.readHoldCount > 0) {
                // Called from inside this thread's own guarded send. A read lock cannot be upgraded,
                // so waiting would deadlock; that send has already happened, so flip immediately.
                _airGapMode.value = true
                lockBaselineUidTxBytes = readCurrentUidTxBytes()
            } else if (enabled) {
                // Wait for in-flight guarded sends, then flip the flag and take the baseline together.
                val gate = transmitGate.writeLock()
                gate.lock()
                try {
                    _airGapMode.value = true
                    lockBaselineUidTxBytes = readCurrentUidTxBytes()
                } finally {
                    gate.unlock()
                }
            } else {
                _airGapMode.value = false
                lockBaselineUidTxBytes = TrafficStats.UNSUPPORTED.toLong()
            }
            if (enabled) {
                airGapEnabledListeners.forEach { listener ->
                    try { listener() } catch (_: Exception) { }
                }
            }
            AtlasSecurityAuditLog.record(
                if (enabled) "APP_TX_NET_LOCK_ON" else "APP_TX_NET_LOCK_OFF",
                if (enabled) "App-layer IP sockets & active RF TX blocked (not an OS/hardware air-gap)"
                else "App-layer direct NO_PROXY audits & active RF TX re-enabled"
            )
        }
    }

    fun isAirGapEnabled(): Boolean = _airGapMode.value

    /** Kernel-measured UID egress bytes since App TX/Net Lock was enabled (null if unsupported / lock off). */
    fun uidTxBytesSinceLock(): Long? {
        if (!_airGapMode.value) return null
        val base = lockBaselineUidTxBytes
        if (base < 0L) return null
        val now = readCurrentUidTxBytes()
        if (now < 0L) return null
        return (now - base).coerceAtLeast(0L)
    }

    private fun readCurrentUidTxBytes(): Long = try {
        TrafficStats.getUidTxBytes(Process.myUid())
    } catch (_: Throwable) {
        TrafficStats.UNSUPPORTED.toLong()
    }

    fun isOsAirplaneModeOn(context: Context): Boolean = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    } catch (_: Exception) {
        false
    }

    /** Enforces App TX/Net Lock at every Atlas IP/UDP/TCP/mDNS/HTTP chokepoint. */
    fun assertNetworkAllowed(feature: String) {
        if (_airGapMode.value) {
            AtlasSecurityAuditLog.record("APP_NET_BLOCKED", "Blocked Atlas network call: $feature")
            throw SecurityException("App TX/Net Lock is ON — blocked Atlas network call for $feature.")
        }
    }

    /** Enforces App TX/Net Lock at every Atlas active RF transmitter (BLE Adv, Wi-Fi NAN, Wi-Fi RTT, NFC HCE). */
    fun assertActiveRfTxAllowed(feature: String) {
        if (_airGapMode.value) {
            AtlasSecurityAuditLog.record("APP_RF_TX_BLOCKED", "Blocked Atlas active RF TX: $feature")
            throw SecurityException("App TX/Net Lock is ON — blocked Atlas active RF transmit ($feature).")
        }
    }

    /** Opens a direct HTTP/HTTPS connection bypassing any untrusted Wi-Fi/captive-portal HTTP proxy. */
    fun openDirectConnection(uri: URI): HttpURLConnection =
        uri.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection

    /**
     * Resolves [rawHost] ONCE and validates ALL returned addresses against private/loopback/link-local/CGNAT ranges
     * when [requirePublic] is true. Returns the validated addresses so the caller can pin the exact resolved IP
     * at connect time — eliminating DNS-rebinding TOCTOU windows.
     */
    fun resolveAndValidateAddresses(
        rawHost: String,
        requirePublic: Boolean,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }
    ): List<InetAddress> {
        val h = rawHost.trim().lowercase(Locale.US).removeSurrounding("[", "]")
        if (h.isEmpty()) throw SecurityException("Empty hostname.")
        if (requirePublic && (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local"))) {
            throw SecurityException("Blocked redirect to local hostname ($h).")
        }
        val resolved = resolver(h).toList()
        if (resolved.isEmpty()) throw SecurityException("No DNS records resolved for $h.")
        if (requirePublic) {
            val bad = resolved.firstOrNull { isPrivateOrLocalAddress(it) }
            if (bad != null) {
                throw SecurityException("Blocked redirect to private/loopback IP (${bad.hostAddress}) for $h.")
            }
        }
        return resolved
    }

    /**
     * Opens a direct NO_PROXY HTTP/HTTPS connection pinned to a single pre-validated [pinnedAddress].
     * - HTTPS: uses a custom [SSLSocketFactory] that opens the raw TCP socket directly to [pinnedAddress]
     *   (zero second DNS lookup), then wraps TLS with original [uri.host] SNI and HostnameVerifier.
     * - HTTP: connects directly to the literal IP URL while preserving the original Host header.
     */
    fun openPinnedSafeConnection(uri: URI, pinnedAddress: InetAddress, connectTimeoutMs: Int = 6_000): HttpURLConnection {
        val scheme = uri.scheme?.lowercase(Locale.US) ?: throw IllegalArgumentException("Missing scheme")
        val origHost = uri.host ?: throw IllegalArgumentException("Missing host")
        val defaultPort = if (scheme == "https") 443 else 80
        val port = if (uri.port > 0) uri.port else defaultPort

        if (scheme == "https") {
            val conn = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection
            val defaultFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            conn.sslSocketFactory = PinnedIpSSLSocketFactory(defaultFactory, pinnedAddress, origHost, connectTimeoutMs)
            return conn
        }

        val ipLiteral = if (pinnedAddress is Inet6Address) "[${pinnedAddress.hostAddress}]" else pinnedAddress.hostAddress
        val rawPath = uri.rawPath.orEmpty().ifEmpty { "/" }
        val rawQuery = uri.rawQuery?.let { "?$it" }.orEmpty()
        val pinnedUrl = URL("http://$ipLiteral:$port$rawPath$rawQuery")
        val conn = pinnedUrl.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        val hostHeader = if (uri.port > 0 && uri.port != 80) "$origHost:${uri.port}" else origHost
        conn.setRequestProperty("Host", hostHeader)
        return conn
    }

    data class PinnedHttpHeaderResponse(
        val statusCode: Int,
        val headersLower: Map<String, List<String>>,
        val connectedIp: String
    )

    /**
     * Direct DNS-rebinding-proof HTTP/1.1 GET header reader that NEVER invokes OkHttp/HttpURLConnection DNS lookup.
     * Connects a raw [Socket(Proxy.NO_PROXY)] directly to [InetSocketAddress(pinnedAddress, port)], layers TLS with
     * explicit SNI + HTTPS endpoint identification + [verifyTlsHostname] when scheme=="https", sends a minimal GET
     * with `Connection: close`, and reads bounded response headers (max 32 KiB).
     */
    fun performPinnedHttpGetHeaders(
        uri: URI,
        pinnedAddress: InetAddress,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 6_000,
        userAgent: String = "Atlas-BlueTeam-Audit/1.0"
    ): PinnedHttpHeaderResponse {
        val scheme = uri.scheme?.lowercase(Locale.US) ?: throw IllegalArgumentException("Missing scheme")
        val origHost = uri.host ?: throw IllegalArgumentException("Missing host")
        val defaultPort = if (scheme == "https") 443 else 80
        val port = if (uri.port > 0) uri.port else defaultPort
        val hostHeader = if (uri.port > 0 && uri.port != defaultPort) "$origHost:${uri.port}" else origHost
        val rawPath = uri.rawPath.orEmpty().ifEmpty { "/" }
        val rawQuery = uri.rawQuery?.let { "?$it" }.orEmpty()
        val requestTarget = sanitizeHttpToken("$rawPath$rawQuery").ifEmpty { "/" }

        val raw = Socket(Proxy.NO_PROXY)
        val activeSocket = java.util.concurrent.atomic.AtomicReference<Socket>(raw)
        val lockListener = registerOnAirGapEnabled {
            try { activeSocket.get().close() } catch (_: Exception) {}
            try { raw.close() } catch (_: Exception) {}
        }
        try {
            assertNetworkAllowed("HTTP Header Audit")
            raw.connect(InetSocketAddress(pinnedAddress, port), connectTimeoutMs)
            assertNetworkAllowed("HTTP Header Audit")
            raw.soTimeout = readTimeoutMs
            // Double-check connected peer address matches pinnedAddress before transmitting any byte
            if (raw.inetAddress != pinnedAddress) {
                throw SecurityException("Socket peer IP mismatch: connected=${raw.inetAddress?.hostAddress}, expected=${pinnedAddress.hostAddress}")
            }
            if (scheme == "https") {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(raw, origHost, port, true) as SSLSocket
                activeSocket.set(ssl)
                assertNetworkAllowed("HTTP Header Audit")
                ssl.soTimeout = readTimeoutMs
                val params = ssl.sslParameters
                if (!origHost.contains(':') && !origHost.all { it.isDigit() || it == '.' }) {
                    params.serverNames = listOf(SNIHostName(origHost))
                }
                params.endpointIdentificationAlgorithm = "HTTPS"
                ssl.sslParameters = params
                ssl.startHandshake()
                if (!verifyTlsHostname(origHost, ssl.session)) {
                    throw SecurityException("TLS hostname verification failed for $origHost")
                }
            }

            val req = "GET $requestTarget HTTP/1.1\r\n" +
                "Host: ${sanitizeHttpToken(hostHeader)}\r\n" +
                "User-Agent: ${sanitizeHttpToken(userAgent)}\r\n" +
                "Accept: */*\r\n" +
                "Connection: close\r\n\r\n"
            assertNetworkAllowed("HTTP Header Audit")
            val out = activeSocket.get().getOutputStream()
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()

            // Read strictly bounded HTTP response header block (max 32 KiB)
            val inp = activeSocket.get().getInputStream()
            val headerBuf = ByteArrayOutputStream()
            val maxHeaderBytes = 32 * 1024
            var tail = 0
            while (headerBuf.size() < maxHeaderBytes) {
                val b = inp.read()
                if (b < 0) break
                headerBuf.write(b)
                tail = ((tail shl 8) or (b and 0xFF)) and 0xFFFFFFFF.toInt()
                if (tail == 0x0D0A0D0A) break // \r\n\r\n
            }
            val headerText = headerBuf.toString(Charsets.ISO_8859_1.name())
            val lines = headerText.split("\r\n")
            val statusLine = lines.firstOrNull().orEmpty()
            val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw java.io.IOException("Malformed HTTP status line: ${statusLine.take(64)}")
            val headers = linkedMapOf<String, MutableList<String>>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase(Locale.US)
                    val v = line.substring(colon + 1).trim()
                    headers.getOrPut(k) { mutableListOf() }.add(v)
                }
            }
            return PinnedHttpHeaderResponse(statusCode, headers, pinnedAddress.hostAddress ?: "")
        } finally {
            unregisterOnAirGapEnabled(lockListener)
            try { activeSocket.get().close() } catch (_: Exception) {}
            try { raw.close() } catch (_: Exception) {}
        }
    }

    /** Custom SSLSocketFactory that enforces [pinnedIp] on BOTH direct AND layered (OkHttp RealConnection) socket overloads! */
    private class PinnedIpSSLSocketFactory(
        private val delegate: SSLSocketFactory,
        private val pinnedIp: InetAddress,
        private val sniHost: String,
        private val connectTimeoutMs: Int
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        private fun connectPinned(port: Int): Socket {
            val raw = Socket(Proxy.NO_PROXY)
            raw.connect(InetSocketAddress(pinnedIp, port), connectTimeoutMs)
            return delegate.createSocket(raw, sniHost, port, true)
        }

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            val peer = s.inetAddress
            if (peer == null || peer != pinnedIp) {
                try { s.close() } catch (_: Exception) {}
                throw SecurityException(
                    "Blocked layered TLS socket IP mismatch (DNS-rebinding defense): peer=${peer?.hostAddress}, expected=${pinnedIp.hostAddress}"
                )
            }
            return delegate.createSocket(s, sniHost, port, autoClose)
        }
        override fun createSocket(host: String, port: Int): Socket = connectPinned(port)
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = connectPinned(port)
        override fun createSocket(host: InetAddress, port: Int): Socket = connectPinned(port)
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket = connectPinned(port)
    }

    /** Exact IP-range check covering loopback, RFC 1918, link-local/IMDS (169.254.x.x), CGNAT (100.64/10), IPv6 ULA/LL & IPv4-mapped IPv6. */
    fun isPrivateOrLocalAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress) {
            return true
        }
        val b = addr.address
        if (addr is Inet4Address && b.size == 4) {
            return isPrivateIpv4Octets(b[0].toInt() and 0xFF, b[1].toInt() and 0xFF)
        }
        if (addr is Inet6Address && b.size == 16) {
            val first = b[0].toInt() and 0xFF
            if ((first and 0xFE) == 0xFC) return true // fc00::/7 Unique Local
            // IPv4-mapped IPv6 ::ffff:a.b.c.d
            val isV4Mapped = (0..9).all { b[it].toInt() == 0 } &&
                (b[10].toInt() and 0xFF) == 0xFF && (b[11].toInt() and 0xFF) == 0xFF
            if (isV4Mapped) {
                return isPrivateIpv4Octets(b[12].toInt() and 0xFF, b[13].toInt() and 0xFF)
            }
        }
        return false
    }

    private fun isPrivateIpv4Octets(a: Int, b: Int): Boolean =
        a == 0 || a == 10 || a == 127 ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127) ||
            (a == 198 && b in 18..19) // RFC 2544 benchmark networks are not public targets

    /** Creates a direct TCP socket bypassing any system SOCKS/HTTP proxy. */
    fun createDirectSocket(): Socket = Socket(Proxy.NO_PROXY)

    fun wipeBytes(buf: ByteArray?) {
        if (buf != null) Arrays.fill(buf, 0.toByte())
    }

    fun wipeChars(buf: CharArray?) {
        if (buf != null) Arrays.fill(buf, '\u0000')
    }

    /** Best-effort overwrite-then-unlink for emergency shred & legacy plaintext cleanup. */
    fun secureDeleteFile(file: File) {
        try {
            if (file.isFile) {
                val len = file.length().coerceIn(0L, 4L * 1024L * 1024L).toInt()
                if (len > 0) {
                    val noise = ByteArray(len)
                    SecureRandom().nextBytes(noise)
                    file.writeBytes(noise)
                    Arrays.fill(noise, 0.toByte())
                    file.writeBytes(ByteArray(len))
                }
                file.delete()
            }
        } catch (_: Exception) {
            try { file.delete() } catch (_: Exception) { }
        }
    }

    fun readBoundedUtf8(stream: InputStream, maxBytes: Int = DEFAULT_MAX_HTTP_BYTES): String {
        val cap = maxBytes.coerceIn(1024, 2 * 1024 * 1024)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < cap) {
            val toRead = minOf(buf.size, cap - total)
            val n = stream.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun validateHttpUrl(rawUrl: String): URI? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        if (trimmed.any { it == '\r' || it == '\n' || it == '\u0000' || it.code < 0x20 }) return null
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host ?: return null
            if (host.isBlank() || host.any { it.isWhitespace() || it == '\r' || it == '\n' }) return null
            uri
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Redirect-Boundary SSRF Guard (CWE-918):
     * Allows users to directly audit their own LAN/router IP when entered explicitly,
     * while blocking any public website from redirecting (301/302/307/308) into loopback,
     * link-local/cloud metadata (169.254.x.x), or private RFC 1918 LAN addresses.
     */
    fun isSafeRedirectTarget(initialHost: String, redirectUri: URI): Boolean {
        val targetHost = redirectUri.host?.lowercase(Locale.US) ?: return false
        val startedPrivate = isPrivateOrLocalHost(initialHost)
        if (startedPrivate) return true // User explicitly initiated a local LAN audit
        return !isPrivateOrLocalHost(targetHost)
    }

    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        val h = rawHost.trim().lowercase(Locale.US).removeSurrounding("[", "]")
        if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        // Numeric IPv4 literal check (fast offline path)
        val ipv4 = h.split('.')
        if (ipv4.size == 4 && ipv4.all { it.toIntOrNull() in 0..255 }) {
            val a = ipv4[0].toInt()
            val b = ipv4[1].toInt()
            return isPrivateIpv4Octets(a, b)
        }
        // IPv6 literal check
        if (h.contains(':')) {
            if (h == "::1" || h == "::" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return true
        }
        // Fallback DNS resolution check when online
        return try {
            val addr = InetAddress.getByName(h)
            isPrivateOrLocalAddress(addr)
        } catch (_: Exception) {
            false
        }
    }

    fun sanitizeHttpToken(value: String): String =
        value.filter { it != '\r' && it != '\n' && it != '\u0000' && it.code >= 0x20 }

    /** Strips ANSI CSI terminal escape sequences and control bytes from external USB-C serial input. */
    fun sanitizeSerialLine(raw: String, maxLen: Int = 1024): String =
        ANSI_CSI_REGEX.replace(raw, "")
            .filter { it in ' '..'~' }
            .take(maxLen)
            .trim()

    fun verifyTlsHostname(host: String, session: SSLSession): Boolean = try {
        HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
    } catch (_: Exception) {
        false
    }

    /**
     * Copies text to Android Clipboard. When [sensitive] is true:
     * - Marks ClipDescription.EXTRA_IS_SENSITIVE = true on Android 13+ (API 33+)
     * - Automatically clears the clipboard after 30 seconds if Atlas's clip is still active!
     */
    fun copyToClipboard(context: Context, label: String, text: String, sensitive: Boolean = false) {
        val app = context.applicationContext
        val cm = app.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        if (sensitive && Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        if (sensitive) {
            AtlasSecurityAuditLog.record("CLIPBOARD_SENSITIVE", "Masked copy '$label' (auto-clears in 30s)")
            try {
                val handler = mainHandler ?: Handler(Looper.getMainLooper()).also { mainHandler = it }
                pendingClipClear?.let { handler.removeCallbacks(it) }
                val task = Runnable {
                    try {
                        val curLabel = cm.primaryClipDescription?.label?.toString()
                        if (curLabel == label) {
                            cm.clearPrimaryClip()
                            AtlasSecurityAuditLog.record("CLIPBOARD_30S_WIPED", "Auto-cleared sensitive clip '$label'")
                        }
                    } catch (_: Exception) { }
                }
                pendingClipClear = task
                handler.postDelayed(task, SENSITIVE_CLIPBOARD_TTL_MS)
            } catch (_: Exception) { }
        }
    }

    fun clearClipboardNow(context: Context) {
        try {
            pendingClipClear?.let { mainHandler?.removeCallbacks(it) }
            pendingClipClear = null
            context.applicationContext.getSystemService(ClipboardManager::class.java)?.clearPrimaryClip()
        } catch (_: Exception) { }
    }

    fun hardenPrivateFilePermissions(file: File) {
        try {
            if (file.exists()) {
                file.setReadable(false, false)
                file.setWritable(false, false)
                file.setExecutable(false, false)
                file.setReadable(true, true)
                file.setWritable(true, true)
            }
        } catch (_: Exception) { }
    }
}

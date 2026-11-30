package dev.paulinotech.atlas.acquisition.lab

import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class AuditSeverity { PASS, NOTICE, WARNING }

@Immutable
data class AuditFinding(
    val severity: AuditSeverity,
    val title: String,
    val detail: String
)

@Immutable
data class TlsAuditReport(
    val host: String = "",
    val port: Int = 443,
    val running: Boolean = false,
    val status: String = "Enter any authorized HTTPS hostname to inspect its TLS handshake & X.509 chain.",
    val protocol: String? = null,
    val cipherSuite: String? = null,
    val subjectCn: String? = null,
    val issuerCn: String? = null,
    val keyAlgorithm: String? = null,
    val signatureAlgorithm: String? = null,
    val validFrom: String? = null,
    val validUntil: String? = null,
    val daysRemaining: Long? = null,
    val sha256Fingerprint: String? = null,
    val sans: List<String> = emptyList(),
    val chainSubjects: List<String> = emptyList(),
    val score: Int? = null,
    val grade: String? = null,
    val findings: List<AuditFinding> = emptyList(),
    val error: String? = null
)

@Immutable
data class HttpHeaderAuditReport(
    val targetUrl: String = "",
    val finalUrl: String? = null,
    val running: Boolean = false,
    val status: String = "Enter any authorized URL to audit OWASP defensive HTTP response headers.",
    val statusCode: Int? = null,
    val redirectCount: Int = 0,
    val upgradedToHttps: Boolean = false,
    val serverBanner: String? = null,
    val score: Int? = null,
    val grade: String? = null,
    val findings: List<AuditFinding> = emptyList(),
    val rawHeadersSummary: List<String> = emptyList(),
    val error: String? = null
)

@Immutable
data class DnsHygieneReport(
    val domain: String = "",
    val running: Boolean = false,
    val status: String = "Enter a domain to inspect SPF, DMARC, CAA, DNSSEC, MX & IPv6 security posture via DoH.",
    val resolverUsed: String? = null,
    val dnssecValidated: Boolean? = null,
    val aRecords: List<String> = emptyList(),
    val aaaaRecords: List<String> = emptyList(),
    val mxRecords: List<String> = emptyList(),
    val nsRecords: List<String> = emptyList(),
    val spfRecord: String? = null,
    val dmarcRecord: String? = null,
    val caaRecords: List<String> = emptyList(),
    val score: Int? = null,
    val grade: String? = null,
    val findings: List<AuditFinding> = emptyList(),
    val error: String? = null
)

/**
 * 100% Defensive Blue-Team Network Posture Auditor:
 * - Passive TLS / X.509 handshake inspection
 * - Read-only HTTP OWASP security header grading
 * - DNS-over-HTTPS (SPF / DMARC / CAA / DNSSEC) hygiene inspection
 */
object BlueTeamSecurityEngine {

    fun cleanHost(input: String): Pair<String, Int>? {
        val raw = input.trim().removePrefix("https://").removePrefix("http://").substringBefore("/")
        if (raw.isBlank()) return null
        val hostPart = raw.substringBefore(":").lowercase(Locale.US)
        val portPart = raw.substringAfter(":", "").toIntOrNull()?.takeIf { it in 1..65535 } ?: 443
        if (!hostPart.matches(Regex("^[a-z0-9._-]+$"))) return null
        return hostPart to portPart
    }

    fun cleanDomain(input: String): String? {
        val raw = input.trim().removePrefix("https://").removePrefix("http://")
            .substringBefore("/").substringBefore(":").lowercase(Locale.US).trimEnd('.')
        return raw.takeIf { it.contains('.') && it.matches(Regex("^[a-z0-9.-]+$")) && it.length <= 253 }
    }

    /** Passive TLS handshake & X.509 certificate chain audit. Sends zero application payload. */
    fun auditTls(hostInput: String): TlsAuditReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("TLS Audit") } catch (e: SecurityException) {
            return TlsAuditReport(host = hostInput, status = "Blocked by Air-Gap Mode", error = e.message)
        }
        val (host, port) = cleanHost(hostInput)
            ?: return TlsAuditReport(host = hostInput, error = "Invalid hostname. Example: example.com or example.com:443")
        var socket: SSLSocket? = null
        var lockListener: (() -> Unit)? = null
        return try {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val tlsSocket = factory.createSocket() as SSLSocket
            socket = tlsSocket
            lockListener = AtlasSecurityGuards.registerOnAirGapEnabled {
                try { tlsSocket.close() } catch (_: Exception) { }
            }
            AtlasSecurityGuards.assertNetworkAllowed("TLS Audit")
            tlsSocket.soTimeout = 6_000
            val params = tlsSocket.sslParameters
            params.serverNames = listOf(SNIHostName(host))
            tlsSocket.sslParameters = params
            tlsSocket.connect(InetSocketAddress(host, port), 6_000)
            AtlasSecurityGuards.assertNetworkAllowed("TLS Audit")
            tlsSocket.startHandshake()
            AtlasSecurityGuards.assertNetworkAllowed("TLS Audit")
            val session = tlsSocket.session
            val protocol = session.protocol ?: "Unknown"
            val cipher = session.cipherSuite ?: "Unknown"
            val certs = session.peerCertificates.filterIsInstance<X509Certificate>()
            val leaf = certs.firstOrNull()
                ?: return TlsAuditReport(host = host, port = port, protocol = protocol, cipherSuite = cipher, error = "No X.509 peer certificate presented.")

            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val nowMs = System.currentTimeMillis()
            val daysRem = (leaf.notAfter.time - nowMs) / 86_400_000L
            val pubKey = leaf.publicKey
            val (keyDesc, keyBits) = when (pubKey) {
                is RSAPublicKey -> "RSA ${pubKey.modulus.bitLength()}-bit" to pubKey.modulus.bitLength()
                is ECPublicKey -> "ECDSA ${pubKey.params.order.bitLength()}-bit" to pubKey.params.order.bitLength()
                else -> "${pubKey.algorithm} (${pubKey.encoded.size * 8}-bit)" to (pubKey.encoded.size * 8)
            }
            val sha256 = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                .joinToString(":") { "%02X".format(it) }
            val sans = try {
                leaf.subjectAlternativeNames?.mapNotNull { entry ->
                    if (entry.size >= 2 && (entry[0] == 2 || entry[0] == 7)) entry[1]?.toString() else null
                }?.take(12).orEmpty()
            } catch (_: Exception) { emptyList() }

            val (score, grade, findings) = gradeTls(
                protocol = protocol,
                cipher = cipher,
                daysRemaining = daysRem,
                keyAlgorithm = keyDesc,
                keyBits = keyBits,
                sigAlg = leaf.sigAlgName ?: "",
                chainDepth = certs.size,
                hostnameMatches = AtlasSecurityGuards.verifyTlsHostname(host, session)
            )

            TlsAuditReport(
                host = host,
                port = port,
                status = "Handshake complete ($protocol · Grade $grade)",
                protocol = protocol,
                cipherSuite = cipher,
                subjectCn = extractCn(leaf.subjectX500Principal.name),
                issuerCn = extractCn(leaf.issuerX500Principal.name),
                keyAlgorithm = keyDesc,
                signatureAlgorithm = leaf.sigAlgName,
                validFrom = fmt.format(leaf.notBefore),
                validUntil = fmt.format(leaf.notAfter),
                daysRemaining = daysRem,
                sha256Fingerprint = sha256,
                sans = sans,
                chainSubjects = certs.map { extractCn(it.subjectX500Principal.name) },
                score = score,
                grade = grade,
                findings = findings
            )
        } catch (e: Exception) {
            TlsAuditReport(host = host, port = port, status = "TLS audit failed", error = "${e.javaClass.simpleName}: ${e.message ?: "connection refused / handshake error"}")
        } finally {
            try { socket?.close() } catch (_: Exception) { }
            lockListener?.let(AtlasSecurityGuards::unregisterOnAirGapEnabled)
        }
    }

    fun gradeTls(
        protocol: String,
        cipher: String,
        daysRemaining: Long,
        keyAlgorithm: String,
        keyBits: Int,
        sigAlg: String,
        chainDepth: Int,
        hostnameMatches: Boolean = true
    ): Triple<Int, String, List<AuditFinding>> {
        var score = 100
        val findings = mutableListOf<AuditFinding>()
        if (!hostnameMatches) {
            score -= 40
            findings += AuditFinding(AuditSeverity.WARNING, "Hostname Mismatch (MITM / Misconfiguration Risk)", "Presented X.509 certificate CN/SAN does not match the requested hostname.")
        }
        when {
            protocol.contains("1.3") -> findings += AuditFinding(AuditSeverity.PASS, "Modern TLS 1.3", "Negotiated TLS 1.3 with mandatory Perfect Forward Secrecy and AEAD encryption.")
            protocol.contains("1.2") -> {
                score -= 10
                findings += AuditFinding(AuditSeverity.NOTICE, "TLS 1.2 Negotiated", "TLS 1.2 is acceptable with AEAD/ECDHE, though enabling TLS 1.3 reduces handshake latency and eliminates legacy cipher surfaces.")
            }
            else -> {
                score -= 45
                findings += AuditFinding(AuditSeverity.WARNING, "Deprecated Protocol ($protocol)", "Legacy TLS/SSL protocols (< 1.2) have known cryptographic weaknesses and should be disabled.")
            }
        }
        val up = cipher.uppercase(Locale.US)
        val hasAead = up.contains("GCM") || up.contains("CHACHA20") || up.contains("CCM")
        val hasPfs = protocol.contains("1.3") || up.contains("ECDHE") || up.contains("DHE")
        if (hasAead && hasPfs) {
            findings += AuditFinding(AuditSeverity.PASS, "Strong AEAD + Forward Secrecy", "Cipher $cipher protects past traffic even if the server's private key is later compromised.")
        } else {
            if (!hasAead) {
                score -= 20
                findings += AuditFinding(AuditSeverity.WARNING, "Non-AEAD Cipher ($cipher)", "Prefer AES-GCM or ChaCha20-Poly1305 over legacy CBC/RC4 modes.")
            }
            if (!hasPfs) {
                score -= 20
                findings += AuditFinding(AuditSeverity.WARNING, "No Perfect Forward Secrecy", "Cipher $cipher lacks ephemeral key exchange (ECDHE/DHE).")
            }
        }
        when {
            daysRemaining < 0 -> {
                score -= 50
                findings += AuditFinding(AuditSeverity.WARNING, "Certificate EXPIRED (${-daysRemaining}d ago)", "Clients will reject this certificate or face MITM warnings.")
            }
            daysRemaining <= 21 -> {
                score -= 15
                findings += AuditFinding(AuditSeverity.NOTICE, "Certificate Expiring Soon ($daysRemaining days left)", "Renew certificate promptly (or verify automated ACME/Let's Encrypt renewal).")
            }
            else -> findings += AuditFinding(AuditSeverity.PASS, "Certificate Valid ($daysRemaining days remaining)", "Leaf certificate is within its valid time window.")
        }
        val isEc = keyAlgorithm.startsWith("EC", ignoreCase = true)
        if ((isEc && keyBits >= 256) || (!isEc && keyBits >= 2048)) {
            findings += AuditFinding(AuditSeverity.PASS, "Strong Public Key ($keyAlgorithm)", "Meets current NIST/CA-Browser Forum minimum key strength.")
        } else {
            score -= 25
            findings += AuditFinding(AuditSeverity.WARNING, "Weak Public Key ($keyAlgorithm)", "Use at least RSA 2048-bit or ECDSA P-256.")
        }
        if (sigAlg.contains("SHA1", ignoreCase = true) || sigAlg.contains("MD5", ignoreCase = true)) {
            score -= 30
            findings += AuditFinding(AuditSeverity.WARNING, "Weak Signature Hash ($sigAlg)", "SHA-1/MD5 certificate signatures are deprecated; migrate to SHA-256/384.")
        }
        if (chainDepth <= 1) {
            findings += AuditFinding(AuditSeverity.NOTICE, "Short Chain ($chainDepth cert)", "Server sent only 1 certificate; verify intermediate CA certs are served for all clients.")
        }
        val clamped = score.coerceIn(0, 100)
        return Triple(clamped, scoreToGrade(clamped), findings)
    }

    /**
     * Safe read-only HTTP OWASP security header audit.
     * - Default mode ([allowPrivateTargets] = false): STRICT PUBLIC MODE — validates EVERY hop (including hop #0!)
     *   against loopback, RFC 1918, link-local/IMDS, CGNAT & IPv4-mapped IPv6 so a public-looking hostname resolving
     *   to a private IP can NEVER reach internal networks.
     * - Explicit local mode ([allowPrivateTargets] = true): operator explicitly opted in to audit an authorized local/LAN target.
     */
    fun auditHttpHeaders(
        urlInput: String,
        allowPrivateTargets: Boolean = false
    ): HttpHeaderAuditReport = auditHttpHeadersInternal(
        urlInput = urlInput,
        allowPrivateTargets = allowPrivateTargets
    )

    internal fun auditHttpHeadersInternal(
        urlInput: String,
        allowPrivateTargets: Boolean = false,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
        fetcher: (URI, InetAddress) -> AtlasSecurityGuards.PinnedHttpHeaderResponse = { uri, ip ->
            AtlasSecurityGuards.performPinnedHttpGetHeaders(
                uri = uri,
                pinnedAddress = ip,
                connectTimeoutMs = 6_000,
                readTimeoutMs = 6_000
            )
        }
    ): HttpHeaderAuditReport {
        try { AtlasSecurityGuards.assertNetworkAllowed("HTTP Header Audit") } catch (e: SecurityException) {
            return HttpHeaderAuditReport(targetUrl = urlInput, status = "Blocked by App TX/Net Lock", error = e.message)
        }
        val normalized = urlInput.trim().let {
            if (it.isBlank()) return HttpHeaderAuditReport(error = "Enter a URL or domain, e.g. https://example.com")
            if (it.contains("://")) it else "https://$it"
        }
        val initialUri = AtlasSecurityGuards.validateHttpUrl(normalized)
            ?: return HttpHeaderAuditReport(targetUrl = normalized, error = "Invalid URL: only http:// or https:// without control characters is allowed.")
        if (allowPrivateTargets) {
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record("HTTP_AUDIT_LOCAL_MODE", "Operator explicitly enabled local/private HTTP audit for ${initialUri.host}")
        }
        return try {
            val initialHost = initialUri.host.orEmpty()
            var current = initialUri.toString()
            var redirects = 0
            val startedHttp = current.startsWith("http://", ignoreCase = true)
            var code = 0
            val headers = linkedMapOf<String, MutableList<String>>()

            while (redirects < 5) {
                AtlasSecurityGuards.assertNetworkAllowed("HTTP Header Audit")
                val safeUri = AtlasSecurityGuards.validateHttpUrl(current)
                    ?: return HttpHeaderAuditReport(targetUrl = normalized, error = "Blocked unsafe redirect target scheme/URL.")
                val hopHost = safeUri.host.orEmpty()
                // Validate EVERY hop (including hop #0!) in public mode; never infer local authorization from DNS!
                val requirePublic = !allowPrivateTargets
                val pinnedIp = try {
                    AtlasSecurityGuards.resolveAndValidateAddresses(
                        rawHost = hopHost,
                        requirePublic = requirePublic,
                        resolver = resolver
                    ).first()
                } catch (sec: SecurityException) {
                    val hopLabel = if (redirects == 0) "first hop" else "redirect hop #$redirects"
                    dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record("SSRF_TARGET_BLOCKED", "Blocked $hopLabel $initialHost -> $hopHost")
                    return HttpHeaderAuditReport(
                        targetUrl = normalized,
                        error = "Blocked private/loopback IP on $hopLabel for '$hopHost'. Enable 'Allow Private / LAN Target' explicitly to audit an authorized local host."
                    )
                }
                AtlasSecurityGuards.assertNetworkAllowed("HTTP Header Audit")
                // Direct raw-socket + TLS SNI pinned GET (zero OkHttp/HttpURLConnection second DNS lookup!)
                val resp = fetcher(safeUri, pinnedIp)
                code = resp.statusCode
                if (code in 301..308) {
                    val loc = resp.headersLower["location"]?.firstOrNull()
                    if (loc.isNullOrBlank()) break
                    current = safeUri.resolve(AtlasSecurityGuards.sanitizeHttpToken(loc)).toString()
                    redirects++
                } else {
                    resp.headersLower.forEach { (k, v) ->
                        headers.getOrPut(k) { mutableListOf() }.addAll(v)
                    }
                    break
                }
            }
            val upgraded = startedHttp && current.startsWith("https://", ignoreCase = true)
            val graded = gradeHttpHeaders(current, code, headers, redirects, upgraded)
            graded.copy(targetUrl = normalized)
        } catch (e: Exception) {
            HttpHeaderAuditReport(
                targetUrl = normalized,
                status = "HTTP header audit failed",
                error = "${e.javaClass.simpleName}: ${e.message ?: "unable to reach endpoint"}"
            )
        }
    }

    fun gradeHttpHeaders(
        finalUrl: String,
        statusCode: Int,
        headersLower: Map<String, List<String>>,
        redirectCount: Int = 0,
        upgradedToHttps: Boolean = false
    ): HttpHeaderAuditReport {
        var score = 100
        val findings = mutableListOf<AuditFinding>()
        fun h(name: String) = headersLower[name.lowercase(Locale.US)]?.firstOrNull()?.trim()

        val isHttps = finalUrl.startsWith("https://", ignoreCase = true)
        if (!isHttps) {
            score -= 25
            findings += AuditFinding(AuditSeverity.WARNING, "Served Over Unencrypted HTTP", "Final URL is not HTTPS; transport traffic is visible in cleartext.")
        } else if (upgradedToHttps) {
            findings += AuditFinding(AuditSeverity.PASS, "Automatic HTTP → HTTPS Redirect", "Endpoint automatically upgraded cleartext HTTP to HTTPS.")
        }

        // 1. HSTS
        val hsts = h("strict-transport-security")
        if (hsts == null) {
            score -= 18
            findings += AuditFinding(AuditSeverity.WARNING, "Missing HSTS (Strict-Transport-Security)", "Add 'Strict-Transport-Security: max-age=31536000; includeSubDomains' to prevent SSL-strip downgrades.")
        } else {
            val maxAge = Regex("max-age=(\\d+)", RegexOption.IGNORE_CASE).find(hsts)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            if (maxAge >= 15_768_000L) {
                findings += AuditFinding(AuditSeverity.PASS, "HSTS Configured", hsts)
            } else {
                score -= 8
                findings += AuditFinding(AuditSeverity.NOTICE, "Short HSTS max-age ($maxAge s)", "Recommend at least 15768000s (6 months) or 31536000s (1 year).")
            }
        }

        // 2. CSP
        val csp = h("content-security-policy")
        if (csp == null) {
            score -= 18
            findings += AuditFinding(AuditSeverity.WARNING, "Missing Content-Security-Policy (CSP)", "CSP restricts script/frame origins and is the primary browser defense against XSS.")
        } else {
            val weakCsp = csp.contains("'unsafe-inline'", true) || csp.contains("'unsafe-eval'", true)
            if (weakCsp) {
                score -= 8
                findings += AuditFinding(AuditSeverity.NOTICE, "CSP Present (Contains unsafe-inline/eval)", "Tightening CSP with nonces or hashes strengthens XSS protection.")
            } else {
                findings += AuditFinding(AuditSeverity.PASS, "Strict CSP Present", csp.take(120))
            }
        }

        // 3. Clickjacking
        val xfo = h("x-frame-options")
        val hasFrameAnc = csp?.contains("frame-ancestors", true) == true
        if (xfo != null || hasFrameAnc) {
            findings += AuditFinding(AuditSeverity.PASS, "Clickjacking Defense Active", xfo ?: "CSP frame-ancestors")
        } else {
            score -= 12
            findings += AuditFinding(AuditSeverity.WARNING, "Missing X-Frame-Options / frame-ancestors", "Set 'X-Frame-Options: DENY' (or CSP frame-ancestors) to block clickjacking iframes.")
        }

        // 4. MIME sniffing
        val xcto = h("x-content-type-options")
        if (xcto.equals("nosniff", ignoreCase = true)) {
            findings += AuditFinding(AuditSeverity.PASS, "X-Content-Type-Options: nosniff", "Blocks browser MIME-type sniffing attacks.")
        } else {
            score -= 10
            findings += AuditFinding(AuditSeverity.WARNING, "Missing X-Content-Type-Options: nosniff", "Add 'X-Content-Type-Options: nosniff'.")
        }

        // 5. Referrer-Policy
        val ref = h("referrer-policy")
        if (ref != null) {
            findings += AuditFinding(AuditSeverity.PASS, "Referrer-Policy Set", ref)
        } else {
            score -= 7
            findings += AuditFinding(AuditSeverity.NOTICE, "Missing Referrer-Policy", "Recommend 'strict-origin-when-cross-origin' to limit URL path leakage.")
        }

        // 6. Permissions-Policy
        val perm = h("permissions-policy")
        if (perm != null) {
            findings += AuditFinding(AuditSeverity.PASS, "Permissions-Policy Set", perm.take(100))
        } else {
            score -= 5
            findings += AuditFinding(AuditSeverity.NOTICE, "Missing Permissions-Policy", "Explicitly disable unused browser APIs (camera, geolocation, microphone).")
        }

        // 7. Overly broad CORS
        val acao = h("access-control-allow-origin")
        if (acao == "*") {
            score -= 6
            findings += AuditFinding(AuditSeverity.NOTICE, "Wildcard CORS (Access-Control-Allow-Origin: *)", "Fine for public read-only APIs; dangerous if serving authenticated or private data.")
        }

        // 8. Cookie flags
        val cookies = headersLower["set-cookie"].orEmpty()
        if (cookies.isNotEmpty()) {
            val insecure = cookies.count { !it.contains("secure", true) || !it.contains("httponly", true) }
            if (insecure > 0) {
                score -= 10
                findings += AuditFinding(AuditSeverity.WARNING, "Cookie Hygiene ($insecure/${cookies.size} missing Secure/HttpOnly)", "Mark session cookies with Secure, HttpOnly, and SameSite=Lax/Strict.")
            } else {
                findings += AuditFinding(AuditSeverity.PASS, "Cookies Properly Hardened (${cookies.size})", "All observed Set-Cookie headers include Secure and HttpOnly.")
            }
        }

        // 9. Verbose Server/Powered-By banner
        val server = h("server")
        val powered = h("x-powered-by")
        val banner = listOfNotNull(server?.let { "Server: $it" }, powered?.let { "X-Powered-By: $it" }).joinToString(" · ").takeIf { it.isNotEmpty() }
        if (powered != null) {
            score -= 4
            findings += AuditFinding(AuditSeverity.NOTICE, "Technology Banner Exposed ($powered)", "Removing X-Powered-By reduces passive stack fingerprinting.")
        }

        val clamped = score.coerceIn(0, 100)
        val grade = scoreToGrade(clamped)
        val rawSummary = listOf("strict-transport-security", "content-security-policy", "x-frame-options",
            "x-content-type-options", "referrer-policy", "permissions-policy", "cross-origin-opener-policy", "server")
            .mapNotNull { key -> h(key)?.let { "$key: ${it.take(90)}" } }

        return HttpHeaderAuditReport(
            finalUrl = finalUrl,
            status = "HTTP $statusCode · Grade $grade ($clamped/100)",
            statusCode = statusCode,
            redirectCount = redirectCount,
            upgradedToHttps = upgradedToHttps,
            serverBanner = banner,
            score = clamped,
            grade = grade,
            findings = findings,
            rawHeadersSummary = rawSummary
        )
    }

    /** DNS-over-HTTPS (DoH) domain security hygiene inspection (SPF, DMARC, CAA, DNSSEC, MX, AAAA). */
    fun auditDnsHygiene(domainInput: String): DnsHygieneReport {
        val domain = cleanDomain(domainInput)
            ?: return DnsHygieneReport(domain = domainInput, error = "Invalid domain name. Example: example.com")
        return try {
            val aRes = queryDoh(domain, "A")
            val aaaaRes = queryDoh(domain, "AAAA")
            val mxRes = queryDoh(domain, "MX")
            val nsRes = queryDoh(domain, "NS")
            val txtRes = queryDoh(domain, "TXT")
            val dmarcRes = queryDoh("_dmarc.$domain", "TXT")
            val caaRes = queryDoh(domain, "CAA")

            val spf = txtRes.answers.map { it.trim('"') }.firstOrNull { it.startsWith("v=spf1", ignoreCase = true) }
            val dmarc = dmarcRes.answers.map { it.trim('"') }.firstOrNull { it.startsWith("v=DMARC1", ignoreCase = true) }
            val dnssec = aRes.adBit || txtRes.adBit

            gradeDnsHygiene(
                domain = domain,
                resolverUsed = aRes.resolver,
                dnssecValidated = dnssec,
                aRecords = aRes.answers,
                aaaaRecords = aaaaRes.answers,
                mxRecords = mxRes.answers,
                nsRecords = nsRes.answers,
                spfRecord = spf,
                dmarcRecord = dmarc,
                caaRecords = caaRes.answers
            )
        } catch (e: Exception) {
            DnsHygieneReport(domain = domain, status = "DNS hygiene audit failed", error = "${e.javaClass.simpleName}: ${e.message ?: "DoH lookup failed"}")
        }
    }

    fun gradeDnsHygiene(
        domain: String,
        resolverUsed: String,
        dnssecValidated: Boolean,
        aRecords: List<String>,
        aaaaRecords: List<String>,
        mxRecords: List<String>,
        nsRecords: List<String>,
        spfRecord: String?,
        dmarcRecord: String?,
        caaRecords: List<String>
    ): DnsHygieneReport {
        var score = 100
        val findings = mutableListOf<AuditFinding>()

        // 1. SPF
        when {
            spfRecord == null -> {
                score -= 22
                findings += AuditFinding(AuditSeverity.WARNING, "Missing SPF Record", "No TXT 'v=spf1' record found; mail receivers cannot verify authorized sending servers.")
            }
            spfRecord.contains("+all", true) -> {
                score -= 25
                findings += AuditFinding(AuditSeverity.WARNING, "Permissive SPF (+all)", "'+all' authorizes ANY IP on the internet to spoof email from $domain.")
            }
            spfRecord.contains("-all", true) -> findings += AuditFinding(AuditSeverity.PASS, "Strict SPF Hardfail (-all)", spfRecord.take(120))
            spfRecord.contains("~all", true) -> {
                score -= 5
                findings += AuditFinding(AuditSeverity.PASS, "SPF Softfail (~all)", spfRecord.take(120))
            }
            else -> {
                score -= 10
                findings += AuditFinding(AuditSeverity.NOTICE, "SPF Neutral / Incomplete", spfRecord.take(120))
            }
        }

        // 2. DMARC
        when {
            dmarcRecord == null -> {
                score -= 25
                findings += AuditFinding(AuditSeverity.WARNING, "Missing DMARC (_dmarc.$domain)", "Without DMARC, attackers can spoof your domain's From: header without enforcement.")
            }
            dmarcRecord.contains("p=reject", true) -> findings += AuditFinding(AuditSeverity.PASS, "Enforced DMARC (p=reject)", dmarcRecord.take(120))
            dmarcRecord.contains("p=quarantine", true) -> {
                score -= 5
                findings += AuditFinding(AuditSeverity.PASS, "Enforced DMARC (p=quarantine)", dmarcRecord.take(120))
            }
            else -> {
                score -= 15
                findings += AuditFinding(AuditSeverity.NOTICE, "DMARC Monitor-Only (p=none)", "p=none logs failures but does not block spoofed emails; move toward quarantine/reject.")
            }
        }

        // 3. CAA
        if (caaRecords.isNotEmpty()) {
            findings += AuditFinding(AuditSeverity.PASS, "CAA Records Restrict Cert Issuance (${caaRecords.size})", caaRecords.take(3).joinToString(" · "))
        } else {
            score -= 12
            findings += AuditFinding(AuditSeverity.NOTICE, "No CAA Records Published", "Adding CAA records restricts which Certificate Authorities are allowed to issue TLS certs for $domain.")
        }

        // 4. DNSSEC
        if (dnssecValidated) {
            findings += AuditFinding(AuditSeverity.PASS, "DNSSEC Validated (AD=1)", "Resolver cryptographically verified DNSSEC signatures for $domain.")
        } else {
            score -= 10
            findings += AuditFinding(AuditSeverity.NOTICE, "DNSSEC Not Signed / Unvalidated", "Enabling DNSSEC protects DNS answers against cache poisoning and forged responses.")
        }

        // 5. IPv6
        if (aaaaRecords.isNotEmpty()) {
            findings += AuditFinding(AuditSeverity.PASS, "IPv6 Ready (${aaaaRecords.size} AAAA record(s))", aaaaRecords.take(2).joinToString(", "))
        } else {
            findings += AuditFinding(AuditSeverity.NOTICE, "IPv4-Only (No AAAA records)", "No IPv6 addresses published.")
        }

        val clamped = score.coerceIn(0, 100)
        val grade = scoreToGrade(clamped)
        return DnsHygieneReport(
            domain = domain,
            status = "DNS Audit Complete · Grade $grade ($clamped/100)",
            resolverUsed = resolverUsed,
            dnssecValidated = dnssecValidated,
            aRecords = aRecords,
            aaaaRecords = aaaaRecords,
            mxRecords = mxRecords,
            nsRecords = nsRecords,
            spfRecord = spfRecord,
            dmarcRecord = dmarcRecord,
            caaRecords = caaRecords,
            score = clamped,
            grade = grade,
            findings = findings
        )
    }

    private data class DohResult(val resolver: String, val adBit: Boolean, val answers: List<String>)

    private fun queryDoh(name: String, type: String): DohResult {
        AtlasSecurityGuards.assertNetworkAllowed("DNS-over-HTTPS Audit")
        val encName = URLEncoder.encode(name, "UTF-8")
        val endpoints = listOf(
            "Cloudflare DoH" to "https://cloudflare-dns.com/dns-query?name=$encName&type=$type",
            "Google DoH" to "https://dns.google/resolve?name=$encName&type=$type"
        )
        var lastErr: Exception? = null
        for ((label, urlStr) in endpoints) {
            AtlasSecurityGuards.assertNetworkAllowed("DNS-over-HTTPS Audit")
            var conn: HttpURLConnection? = null
            var lockListener: (() -> Unit)? = null
            try {
                val connection = AtlasSecurityGuards.openDirectConnection(URI(urlStr)).apply {
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("Accept", "application/dns-json")
                    setRequestProperty("User-Agent", "Atlas-BlueTeam-Audit/1.0")
                }
                conn = connection
                lockListener = AtlasSecurityGuards.registerOnAirGapEnabled { connection.disconnect() }
                AtlasSecurityGuards.assertNetworkAllowed("DNS-over-HTTPS Audit")
                if (connection.responseCode != 200) continue
                val body = connection.inputStream.use { AtlasSecurityGuards.readBoundedUtf8(it, maxBytes = 128 * 1024) }
                AtlasSecurityGuards.assertNetworkAllowed("DNS-over-HTTPS Audit")
                val ad = Regex("\"AD\"\\s*:\\s*true", RegexOption.IGNORE_CASE).containsMatchIn(body)
                val answerBlock = body.substringAfter("\"Answer\"", "")
                val answers = if (answerBlock.isNotEmpty()) {
                    Regex("\"data\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(answerBlock)
                        .map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }
                        .distinct().take(12).toList()
                } else emptyList()
                return DohResult(label, ad, answers)
            } catch (sec: SecurityException) {
                throw sec
            } catch (e: Exception) {
                lastErr = e
            } finally {
                try { conn?.disconnect() } catch (_: Exception) { }
                lockListener?.let(AtlasSecurityGuards::unregisterOnAirGapEnabled)
            }
        }
        throw lastErr ?: IllegalStateException("DoH query failed for $name $type")
    }

    private fun extractCn(dn: String): String {
        val m = Regex("CN=([^,]+)", RegexOption.IGNORE_CASE).find(dn)
        return m?.groupValues?.get(1)?.trim() ?: dn.take(64)
    }

    private fun scoreToGrade(score: Int): String = when {
        score >= 95 -> "A+"
        score >= 88 -> "A"
        score >= 78 -> "B"
        score >= 65 -> "C"
        score >= 50 -> "D"
        else -> "F"
    }
}

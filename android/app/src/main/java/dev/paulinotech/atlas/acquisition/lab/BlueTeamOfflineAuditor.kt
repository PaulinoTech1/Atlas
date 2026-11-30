package dev.paulinotech.atlas.acquisition.lab

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.security.NetworkSecurityPolicy
import androidx.compose.runtime.Immutable
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.log2

@Immutable
data class JwtAuditResult(
    val validFormat: Boolean = false,
    val headerJson: String = "",
    val payloadJson: String = "",
    val algorithm: String? = null,
    val subject: String? = null,
    val issuer: String? = null,
    val expiresAt: String? = null,
    val findings: List<AuditFinding> = emptyList(),
    val error: String? = null
)

@Immutable
data class PasswordEntropyResult(
    val length: Int = 0,
    val charsetSize: Int = 0,
    val rawEntropyBits: Double = 0.0,
    val effectiveBits: Double = 0.0,
    val strengthTier: String = "Enter a test passphrase (RAM-only, never stored)",
    val findings: List<AuditFinding> = emptyList()
)

@Immutable
data class DevicePostureReport(
    val score: Int = 0,
    val grade: String = "—",
    val summary: String = "Tap Refresh Posture to audit your Pixel's local security baseline.",
    val findings: List<AuditFinding> = emptyList()
)

@Immutable
data class BlueTeamUiState(
    val tlsHostInput: String = "google.com",
    val tls: TlsAuditReport = TlsAuditReport(),
    val httpUrlInput: String = "https://example.com",
    val http: HttpHeaderAuditReport = HttpHeaderAuditReport(),
    val dnsDomainInput: String = "cloudflare.com",
    val dns: DnsHygieneReport = DnsHygieneReport(),
    val jwtInput: String = "",
    val jwt: JwtAuditResult = JwtAuditResult(),
    val entropy: PasswordEntropyResult = PasswordEntropyResult(),
    val posture: DevicePostureReport = DevicePostureReport()
)

/**
 * 100% Offline Blue-Team Auditing Engine:
 * - Offline JWT Decoder & Security Hygiene Checker (never sends tokens over the network)
 * - RAM-only Passphrase Entropy & Strength Estimator
 * - Local Pixel Android 17 Device Security Posture Auditor
 */
object BlueTeamOfflineAuditor {

    private val COMMON_PATTERNS = listOf(
        "password", "qwerty", "123456", "admin", "letmein", "welcome", "dragon", "baseball", "football", "iloveyou", "abc123", "pixel"
    )

    fun inspectJwt(rawToken: String, nowEpochSec: Long = System.currentTimeMillis() / 1000L): JwtAuditResult {
        val token = rawToken.trim().removePrefix("Bearer ").trim()
        if (token.isEmpty()) return JwtAuditResult(error = "Paste a JWT (header.payload.signature) to decode & audit offline.")
        val parts = token.split('.')
        if (parts.size != 3) {
            return JwtAuditResult(error = "Not a 3-part JWS token (found ${parts.size} segment(s)).")
        }
        return try {
            val header = decodeBase64Url(parts[0]).trim()
            val payload = decodeBase64Url(parts[1]).trim()
            if (!header.startsWith("{") || !header.endsWith("}") || !payload.startsWith("{") || !payload.endsWith("}")) {
                return JwtAuditResult(error = "Malformed JWT: header and payload must decode to valid JSON objects.")
            }
            val sig = parts[2]
            val alg = extractJsonString(header, "alg")
            val sub = extractJsonString(payload, "sub")
            val iss = extractJsonString(payload, "iss")
            val exp = extractJsonLong(payload, "exp")
            val iat = extractJsonLong(payload, "iat")

            val findings = mutableListOf<AuditFinding>()
            when {
                alg.equals("none", ignoreCase = true) || sig.isBlank() -> {
                    findings += AuditFinding(AuditSeverity.WARNING, "CRITICAL: Unsigned Token (alg=none or empty signature)", "Tokens with alg=none or an empty signature can be forged if the server fails to reject them.")
                }
                alg != null && alg.startsWith("HS", ignoreCase = true) -> {
                    findings += AuditFinding(AuditSeverity.NOTICE, "Symmetric HMAC Algorithm ($alg)", "Ensure the server enforces a high-entropy secret (>= 256 bits) and rejects asymmetric/symmetric algorithm confusion.")
                }
                alg != null && (alg.startsWith("ES", true) || alg.startsWith("RS", true) || alg.startsWith("PS", true) || alg.equals("EdDSA", true)) -> {
                    findings += AuditFinding(AuditSeverity.PASS, "Asymmetric Signature ($alg)", "Public-key verification separates signing from verification.")
                }
                else -> findings += AuditFinding(AuditSeverity.NOTICE, "Unrecognized Algorithm (${alg ?: "missing"})", "Verify server allowlists an explicit signature algorithm.")
            }

            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val expStr = exp?.let { fmt.format(Date(it * 1000L)) }
            if (exp == null) {
                findings += AuditFinding(AuditSeverity.WARNING, "No Expiration Claim (exp)", "Tokens without an 'exp' claim stay valid forever unless explicitly revoked server-side.")
            } else if (exp < nowEpochSec) {
                findings += AuditFinding(AuditSeverity.WARNING, "Token EXPIRED ($expStr)", "Token expired ${(nowEpochSec - exp) / 60} minute(s) ago.")
            } else {
                val remHours = (exp - nowEpochSec) / 3600.0
                if (iat != null && (exp - iat) > 30L * 86400L) {
                    findings += AuditFinding(AuditSeverity.NOTICE, "Long-Lived Token (> 30 days)", "Prefer short-lived access tokens (< 1 hr) paired with rotating refresh tokens.")
                } else {
                    findings += AuditFinding(AuditSeverity.PASS, "Valid Expiration Window", "Expires $expStr (~${"%.1f".format(remHours)} hr left).")
                }
            }

            val sensitiveKeys = listOf("password", "passwd", "secret", "ssn", "credit_card", "cvv", "private_key")
            val leaked = sensitiveKeys.filter { Regex("\"$it\"\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(payload) }
            if (leaked.isNotEmpty()) {
                findings += AuditFinding(AuditSeverity.WARNING, "Sensitive Key(s) in Plaintext JWT Payload", "JWT payloads are Base64-encoded, NOT encrypted! Found: ${leaked.joinToString(", ")}.")
            } else {
                findings += AuditFinding(AuditSeverity.PASS, "No Obvious Secret Keys in Payload", "Remember: JWT claims are readable by anyone holding the token.")
            }

            JwtAuditResult(
                validFormat = true,
                headerJson = header,
                payloadJson = payload,
                algorithm = alg,
                subject = sub,
                issuer = iss,
                expiresAt = expStr,
                findings = findings
            )
        } catch (e: Exception) {
            JwtAuditResult(error = "Base64URL decode failed: ${e.message ?: "malformed token"}")
        }
    }

    fun analyzePasswordStrength(input: String): PasswordEntropyResult {
        if (input.isEmpty()) return PasswordEntropyResult()
        val hasLower = input.any { it in 'a'..'z' }
        val hasUpper = input.any { it in 'A'..'Z' }
        val hasDigit = input.any { it in '0'..'9' }
        val hasSymbol = input.any { !it.isLetterOrDigit() }
        val pool = (if (hasLower) 26 else 0) + (if (hasUpper) 26 else 0) + (if (hasDigit) 10 else 0) + (if (hasSymbol) 33 else 0)
        val rawBits = if (pool > 1) input.length * log2(pool.toDouble()) else 0.0

        // Shannon entropy of observed characters
        val counts = input.groupingBy { it }.eachCount()
        val shannonPerChar = counts.values.sumOf { c ->
            val p = c.toDouble() / input.length
            -p * log2(p)
        }
        val shannonTotal = shannonPerChar * input.length

        var penalty = 0.0
        val findings = mutableListOf<AuditFinding>()
        if (input.length < 12) {
            penalty += 20.0
            findings += AuditFinding(AuditSeverity.WARNING, "Short Length (${input.length} chars)", "Use at least 14–16+ characters or a 4+ random-word passphrase.")
        } else {
            findings += AuditFinding(AuditSeverity.PASS, "Good Length (${input.length} chars)", "Length dominates brute-force resistance exponentially.")
        }
        val lower = input.lowercase(Locale.US)
        val hitCommon = COMMON_PATTERNS.firstOrNull { lower.contains(it) }
        if (hitCommon != null) {
            penalty += 30.0
            findings += AuditFinding(AuditSeverity.WARNING, "Common Dictionary / Keyboard Pattern", "Contains a predictable token that GPU dictionary rules test first.")
        }
        val uniqueRatio = counts.size.toDouble() / input.length
        if (uniqueRatio < 0.5 && input.length >= 6) {
            penalty += 18.0
            findings += AuditFinding(AuditSeverity.NOTICE, "High Character Repetition", "Only ${counts.size} unique characters across ${input.length} positions.")
        }
        if (pool < 36) {
            findings += AuditFinding(AuditSeverity.NOTICE, "Narrow Character Pool ($pool chars)", "Mixing character classes or adding extra random words increases search space.")
        }

        val effective = (minOf(rawBits, shannonTotal * 1.65) - penalty).coerceAtLeast(0.0)
        val tier = when {
            effective < 32.0 -> "Weak (Vulnerable to fast offline cracking)"
            effective < 50.0 -> "Fair (OK for rate-limited logins, weak offline)"
            effective < 72.0 -> "Strong (Resists standard offline attacks)"
            effective < 95.0 -> "Very Strong (High-grade secret)"
            else -> "Passphrase-Grade (Cryptographically robust)"
        }
        return PasswordEntropyResult(
            length = input.length,
            charsetSize = pool,
            rawEntropyBits = rawBits,
            effectiveBits = effective,
            strengthTier = tier,
            findings = findings
        )
    }

    fun auditDevicePosture(context: Context): DevicePostureReport {
        var score = 100
        val findings = mutableListOf<AuditFinding>()

        // 1. Android Security Patch Level
        val patch = Build.VERSION.SECURITY_PATCH
        findings += AuditFinding(
            AuditSeverity.PASS,
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · Patch $patch",
            "Model: ${Build.MODEL} (${Build.DEVICE}) · Build: ${Build.DISPLAY}"
        )

        // 2. Hardware StrongBox (Titan M2)
        val hasStrongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (hasStrongBox) {
            findings += AuditFinding(AuditSeverity.PASS, "Titan M2 StrongBox HSM Active", "Dedicated hardware security module available for cryptographic keys & Verified Boot attestation.")
        } else {
            score -= 15
            findings += AuditFinding(AuditSeverity.NOTICE, "No StrongBox HSM", "Keys rely on TEE only.")
        }

        // 3. Keyguard / Screen Lock
        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isDeviceSecure == true) {
            findings += AuditFinding(AuditSeverity.PASS, "Hardware-Backed Screen Lock Active", "PIN/Pattern/Password + File-Based Encryption (FBE) gate is enabled.")
        } else {
            score -= 30
            findings += AuditFinding(AuditSeverity.WARNING, "No Secure Screen Lock Set", "Device is unprotected against physical access and cannot bind StrongBox keys to user auth.")
        }

        // 4. Private DNS (DoT) & VPN
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val activeNet = cm?.activeNetwork
        val lp = activeNet?.let { cm.getLinkProperties(it) }
        val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
        if (lp != null) {
            if (lp.isPrivateDnsActive) {
                val host = lp.privateDnsServerName ?: "Opportunistic DoT"
                findings += AuditFinding(AuditSeverity.PASS, "Encrypted Private DNS Active ($host)", "DNS lookups are encrypted over TLS (DoT), blocking local LAN DNS snooping/spoofing.")
            } else {
                score -= 10
                findings += AuditFinding(AuditSeverity.NOTICE, "Private DNS Not Active on Current Link", "Enable Settings → Network → Private DNS (e.g. dns.google or one.one.one.one) to encrypt DNS.")
            }
        }
        val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        findings += AuditFinding(
            if (vpn) AuditSeverity.PASS else AuditSeverity.NOTICE,
            if (vpn) "VPN Tunnel Active" else "No Active VPN Tunnel",
            if (vpn) "Active network traffic is routed through an Android VPN interface." else "Optional: use a trusted WireGuard/VPN when auditing on untrusted public Wi-Fi."
        )

        // 5. USB Debugging / ADB & Developer Options
        val adbOn = try { Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1 } catch (_: Exception) { false }
        val devOn = try { Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 } catch (_: Exception) { false }
        if (adbOn) {
            score -= 10
            findings += AuditFinding(AuditSeverity.NOTICE, "USB / Wireless Debugging (ADB) Enabled", "Expected during development; disable ADB when traveling or handing your phone off.")
        } else {
            findings += AuditFinding(AuditSeverity.PASS, "ADB Debugging Disabled", "Reduces physical USB/wireless attack surface.")
        }
        if (devOn && !adbOn) {
            findings += AuditFinding(AuditSeverity.NOTICE, "Developer Options Enabled", "ADB is off, though developer settings are unlocked.")
        }

        // 6. Cleartext App Traffic Policy
        val cleartextAllowed = try { NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted } catch (_: Exception) { false }
        if (!cleartextAllowed) {
            findings += AuditFinding(AuditSeverity.PASS, "Atlas Cleartext Traffic Blocked", "Manifest enforces usesCleartextTraffic=false for app-managed connections.")
        } else {
            score -= 5
            findings += AuditFinding(AuditSeverity.NOTICE, "Cleartext Traffic Permitted", "Restrict cleartext HTTP where not strictly required.")
        }

        val clamped = score.coerceIn(0, 100)
        val grade = when {
            clamped >= 90 -> "A"
            clamped >= 78 -> "B"
            clamped >= 65 -> "C"
            else -> "D"
        }
        return DevicePostureReport(
            score = clamped,
            grade = grade,
            summary = "Pixel Defense Posture: Grade $grade ($clamped/100) · ${findings.count { it.severity == AuditSeverity.PASS }}/${findings.size} checks green",
            findings = findings
        )
    }

    private fun decodeBase64Url(segment: String): String {
        val decoded = Base64.getUrlDecoder().decode(segment)
        return String(decoded, Charsets.UTF_8)
    }

    private fun extractJsonString(json: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)

    private fun extractJsonLong(json: String, key: String): Long? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()
}

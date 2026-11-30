package dev.paulinotech.atlas.security

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Immutable
data class SecurityAuditEntry(
    val seq: Long,
    val timestampLabel: String,
    val event: String,
    val detail: String,
    val prevTagHex: String,
    val macTagHex: String
)

/**
 * In-RAM Tamper-Evident HMAC-SHA256 Chained Security Audit Trail.
 *
 * Uses a fresh 256-bit CSPRNG session key generated in volatile memory on process boot (zero disk footprint).
 * Every recorded security event cryptographically chains to the previous entry's HMAC-SHA256 tag so any
 * in-memory modification breaks [verifyChainIntegrity].
 */
object AtlasSecurityAuditLog {
    private const val MAX_ENTRIES = 64
    private const val GENESIS_TAG = "0000000000000000"

    private val lock = Any()
    private var sessionKey: ByteArray = freshKey()
    private var anchorTagHex: String = GENESIS_TAG
    private var nextSeq: Long = 1L
    private val ring = ArrayDeque<SecurityAuditEntry>(MAX_ENTRIES)

    private val _entries = MutableStateFlow<List<SecurityAuditEntry>>(emptyList())
    val entries = _entries.asStateFlow()

    private val _screenCaptureCount = MutableStateFlow(0)
    val screenCaptureCount = _screenCaptureCount.asStateFlow()

    private fun freshKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }

    fun record(event: String, detail: String): SecurityAuditEntry = synchronized(lock) {
        val cleanEvent = event.trim().take(36)
        val cleanDetail = detail.trim().take(140)
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val prev = ring.lastOrNull()?.macTagHex ?: anchorTagHex
        val seq = nextSeq++
        val tag = computeTag(sessionKey, prev, seq, ts, cleanEvent, cleanDetail)
        val entry = SecurityAuditEntry(seq, ts, cleanEvent, cleanDetail, prev, tag)
        if (ring.size >= MAX_ENTRIES) {
            val evicted = ring.removeFirst()
            anchorTagHex = evicted.macTagHex
        }
        ring.addLast(entry)
        _entries.value = ring.toList().asReversed()
        entry
    }

    fun recordScreenCaptureDetected(source: String) {
        _screenCaptureCount.value = _screenCaptureCount.value + 1
        record("SCREEN_CAPTURE_DETECTED", "$source — revealed secrets auto-scrubbed")
    }

    /** Cryptographically verifies every link in the active HMAC-SHA256 chain. */
    fun verifyChainIntegrity(): Boolean = synchronized(lock) {
        verifyChain(ring.toList(), anchorTagHex, sessionKey)
    }

    /** Pure verification helper (directly unit-testable with tampered entries). */
    fun verifyChain(
        chronological: List<SecurityAuditEntry>,
        initialAnchorHex: String,
        keyBytes: ByteArray
    ): Boolean {
        var expectedPrev = initialAnchorHex
        for (e in chronological) {
            if (e.prevTagHex != expectedPrev) return false
            val expectedTag = computeTag(keyBytes, e.prevTagHex, e.seq, e.timestampLabel, e.event, e.detail)
            if (e.macTagHex != expectedTag) return false
            expectedPrev = e.macTagHex
        }
        return true
    }

    fun computeTag(
        keyBytes: ByteArray,
        prevTagHex: String,
        seq: Long,
        ts: String,
        event: String,
        detail: String
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        val payload = "$prevTagHex|$seq|$ts|$event|$detail".toByteArray(Charsets.UTF_8)
        return mac.doFinal(payload).take(8).joinToString("") { "%02x".format(it) }
    }

    /** Exports a formatted, self-verifying snapshot of the HMAC-SHA256 chained RAM audit trail. */
    fun exportVerifiedAuditReport(): String = synchronized(lock) {
        val snapshot = ring.toList()
        val ok = verifyChain(snapshot, anchorTagHex, sessionKey)
        buildString {
            appendLine("=== ATLAS HMAC-SHA256 CHAINED SECURITY AUDIT LOG ===")
            appendLine("ChainIntegrity: ${if (ok) "VERIFIED_PASS" else "TAMPERED_FAIL"}")
            appendLine("AnchorTagHex:   $anchorTagHex")
            appendLine("EntryCount:     ${snapshot.size}")
            appendLine("ScreenCaptures: ${_screenCaptureCount.value}")
            snapshot.forEach { e ->
                appendLine("#${e.seq} ${e.timestampLabel} prev=${e.prevTagHex} mac=${e.macTagHex} [${e.event}] ${e.detail}")
            }
        }
    }

    fun resetForEmergencyShred() = synchronized(lock) {
        AtlasSecurityGuards.wipeBytes(sessionKey)
        sessionKey = freshKey()
        anchorTagHex = GENESIS_TAG
        nextSeq = 1L
        ring.clear()
        _screenCaptureCount.value = 0
        _entries.value = emptyList()
    }
}

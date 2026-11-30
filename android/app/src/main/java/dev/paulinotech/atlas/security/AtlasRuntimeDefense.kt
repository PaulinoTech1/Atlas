package dev.paulinotech.atlas.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Debug
import android.view.Display
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.telemetry.TelemetryRepository
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest

@Immutable
data class EncryptedFileAuditRow(
    val label: String,
    val status: String,
    val encryptedOrEmpty: Boolean
)

@Immutable
data class RuntimeControlHealth(
    val overlayShieldActive: Boolean = false,
    val recentsPrivacyActive: Boolean = false,
    val displayWatchdogRegistered: Boolean = false,
    val screenCaptureWatchdogRegistered: Boolean = false,
    val screenRecordingWatchdogRegistered: Boolean = false,
    val screenRecordingActive: Boolean = false,
    val degradedControls: List<String> = emptyList()
)

@Immutable
data class RuntimeDefenseReport(
    val apkSigningSha256: String = "—",
    val debuggerAttached: Boolean = false,
    val tracerPid: Int = 0,
    val externalDisplays: List<String> = emptyList(),
    val userRootCaCount: Int = 0,
    val activeHttpProxy: String? = null,
    val telemetryDbEncrypted: Boolean = true,
    val telemetryDbModeLabel: String = "SQLCipher AES-256 + Titan M2",
    val legacyPlaintextDbPresent: Boolean = false,
    val legacyMigrationDetail: String? = null,
    val tapjackingShieldActive: Boolean = true,
    val controlHealth: RuntimeControlHealth = RuntimeControlHealth(),
    val airGapActive: Boolean = false,
    val uidTxBytesSinceLock: Long? = null,
    val osAirplaneModeOn: Boolean = false,
    val buildDebuggable: Boolean = false,
    val encryptedFiles: List<EncryptedFileAuditRow> = emptyList(),
    val sbomLibraries: List<String> = DEFAULT_SBOM,
    val riskCount: Int = 0,
    val verdict: String = "Tap Refresh to run live runtime integrity & at-rest encryption self-audit."
) {
    companion object {
        val DEFAULT_SBOM = listOf(
            "AndroidX Core / Activity / Fragment / Lifecycle / Biometric",
            "Jetpack Compose Material3 (UI & GPU Canvas)",
            "AndroidX Room + SQLCipher Android 4.20 (AES-256, 16KB aligned)",
            "Kotlin Coroutines & Kotlinx Serialization",
            "Google LiteRT 2.3.2 + Tensor G5 NPU Runtime (0.00 mW idle)",
            "ZXing Core 3.5.3 (pure-Java offline QR/Barcode)",
            "Zero Ad SDKs · Zero Analytics · Zero Crashlytics · Zero Embedded Browser Engines"
        )
    }
}

/**
 * Non-blocking Runtime Self-Integrity Watchdog & Transparency Dossier (Paranoia HUD).
 * Inspects ptrace/debugger, APK signing cert SHA-256, virtual/screen-capture displays,
 * user-installed MITM root CAs, system HTTP proxies, and live ATLS1 / SQLCipher at-rest encryption.
 * Never bricks RF tools — warns transparently and lets the UI tighten vault locks automatically.
 */
object AtlasRuntimeDefense {

    @Volatile
    private var controlHealth: RuntimeControlHealth = RuntimeControlHealth()

    @Synchronized
    fun updateControlHealth(transform: (RuntimeControlHealth) -> RuntimeControlHealth) {
        val next = transform(controlHealth)
        val degraded = buildList {
            if (!next.overlayShieldActive) add("Overlay shield inactive")
            if (Build.VERSION.SDK_INT >= 33 && !next.recentsPrivacyActive) add("Recents screenshot privacy inactive")
            if (!next.displayWatchdogRegistered) add("External display watchdog not registered")
            if (Build.VERSION.SDK_INT >= 34 && !next.screenCaptureWatchdogRegistered) add("Screenshot callback not registered")
            if (Build.VERSION.SDK_INT >= 35 && !next.screenRecordingWatchdogRegistered) add("Screen recording callback not registered")
        }
        controlHealth = next.copy(degradedControls = degraded)
    }

    @Synchronized
    fun recordControlDegraded(controlName: String, error: Throwable) {
        val reason = "$controlName failed (${error.javaClass.simpleName})"
        val merged = (controlHealth.degradedControls + reason).distinct()
        controlHealth = controlHealth.copy(degradedControls = merged)
        AtlasSecurityAuditLog.record("SECURITY_CONTROL_DEGRADED", reason)
    }

    @Synchronized
    fun setScreenRecordingActive(active: Boolean) {
        if (controlHealth.screenRecordingActive != active) {
            controlHealth = controlHealth.copy(screenRecordingActive = active)
            AtlasSecurityAuditLog.record(
                if (active) "SCREEN_RECORDING_ACTIVE" else "SCREEN_RECORDING_STOPPED",
                if (active) "Android 15+ screen recording detected — secret disclosure blocked & vault locked"
                else "Screen recording ended"
            )
        }
    }

    fun currentControlHealth(): RuntimeControlHealth = controlHealth

    /**
     * Returns a human-readable denial reason if secret disclosure must be blocked due to active
     * screen recording, attached external display, or degraded capture/overlay defenses; null if clear.
     */
    fun secretDisclosureBlockReason(externalDisplays: List<String> = emptyList()): String? {
        val h = controlHealth
        if (h.screenRecordingActive) {
            return "Blocked: active screen recording detected by Android 15+ WindowManager."
        }
        if (externalDisplays.isNotEmpty()) {
            return "Blocked: external/virtual display active (${externalDisplays.joinToString()})."
        }
        if (h.degradedControls.any { it.contains("failed", ignoreCase = true) }) {
            return "Blocked: required security defense degraded (${h.degradedControls.joinToString("; ")})."
        }
        return null
    }

    @Synchronized
    internal fun resetControlHealthForTest() {
        controlHealth = RuntimeControlHealth()
    }

    /** Pure JVM-testable parser for Linux /proc/self/status TracerPid field. */
    fun parseTracerPid(procSelfStatus: String): Int {
        val line = procSelfStatus.lineSequence()
            .firstOrNull { it.startsWith("TracerPid:", ignoreCase = true) }
            ?: return 0
        return line.substringAfter(':').trim().toIntOrNull() ?: 0
    }

    fun inspect(context: Context): RuntimeDefenseReport {
        val app = context.applicationContext
        val certSha = readApkSigningSha256(app)
        val dbg = Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        val tracerPid = try {
            val f = File("/proc/self/status")
            if (f.isFile) parseTracerPid(f.readText()) else 0
        } catch (_: Exception) { 0 }

        val extDisplays = detectExternalOrVirtualDisplays(app)
        val userCas = countUserInstalledRootCas()
        val proxyHost = System.getProperty("https.proxyHost")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("http.proxyHost")?.takeIf { it.isNotBlank() }
        val proxyPort = System.getProperty("https.proxyPort")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("http.proxyPort")?.takeIf { it.isNotBlank() }
        val proxyStr = proxyHost?.let { if (proxyPort != null) "$it:$proxyPort" else it }

        val dir = app.filesDir
        val files = listOf(
            "Field Notebook" to File(dir, "atlas_field_notebook.tsv"),
            "NFC HCE Token Vault" to File(dir, "atlas_nfc_hce_vault.json"),
            "Wake-on-LAN Hosts" to File(dir, "atlas_wol_hosts.tsv"),
            "Titan Vault Metadata" to File(dir, "atlas_titan_vault.tsv"),
            "Titan 2FA Metadata" to File(dir, "atlas_titan_totp.tsv"),
            "Attestation TOFU Pin" to File(dir, "atlas_attest_tofu.atls1"),
            "SQLCipher Sealed Key" to File(dir, "atlas_db_key.atls1")
        ).map { (label, file) ->
            val st = TitanFileEnvelope.auditFileEncryptionStatus(file)
            EncryptedFileAuditRow(
                label = label,
                status = st,
                encryptedOrEmpty = st.startsWith("ATLS1") || st.startsWith("Empty")
            )
        }

        val dbEncrypted = TelemetryRepository.isEncryptedStorageActive(app)
        val dbLabel = if (dbEncrypted) "SQLCipher AES-256 + Titan M2 ✓" else "Standard SQLite Fallback"
        val legacyPresent = TelemetryRepository.isLegacyPlaintextDbPresent(app)
        val migrationReport = TelemetryRepository.legacyMigrationReport(app)
        val legacyDetail = if (legacyPresent || migrationReport.status == dev.paulinotech.atlas.telemetry.LegacyMigrationStatus.FAILED_LEGACY_RETAINED) {
            migrationReport.detail
        } else null
        val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val airplaneOn = AtlasSecurityGuards.isOsAirplaneModeOn(app)
        val uidTxDelta = AtlasSecurityGuards.uidTxBytesSinceLock()

        val health = controlHealth
        var risks = 0
        if (dbg || tracerPid != 0) risks++
        if (extDisplays.isNotEmpty()) risks++
        if (health.screenRecordingActive) risks++
        if (health.degradedControls.isNotEmpty()) risks++
        if (userCas > 0) risks++
        if (proxyStr != null) risks++
        if (!dbEncrypted) risks++
        if (legacyPresent) risks++
        if (debuggable) risks++

        val verdict = when {
            health.screenRecordingActive -> "ALERT: Screen recording active — secret disclosure blocked & vault locked"
            extDisplays.isNotEmpty() -> "CAUTION: External/Virtual display active (${extDisplays.joinToString()}) — secret disclosure blocked"
            health.degradedControls.isNotEmpty() -> "DEGRADED: ${health.degradedControls.joinToString("; ")}"
            dbg || tracerPid != 0 -> "NOTICE: Debugger/ptrace attached (TracerPid=$tracerPid) — expected only during local dev"
            risks == 0 -> "ALL RUNTIME & AT-REST CONTROLS GREEN (Release build · 0 anomalies detected)"
            debuggable && risks == 1 -> "DEV BUILD (debuggable=true): All runtime & encryption controls active; switch to release-signed build before field deployment."
            else -> "$risks runtime environment notice(s) detected — review Security Dossier details below."
        }

        return RuntimeDefenseReport(
            apkSigningSha256 = certSha,
            debuggerAttached = dbg,
            tracerPid = tracerPid,
            externalDisplays = extDisplays,
            userRootCaCount = userCas,
            activeHttpProxy = proxyStr,
            telemetryDbEncrypted = dbEncrypted,
            telemetryDbModeLabel = dbLabel,
            legacyPlaintextDbPresent = legacyPresent,
            legacyMigrationDetail = legacyDetail,
            tapjackingShieldActive = health.overlayShieldActive,
            controlHealth = health,
            airGapActive = AtlasSecurityGuards.isAirGapEnabled(),
            uidTxBytesSinceLock = uidTxDelta,
            osAirplaneModeOn = airplaneOn,
            buildDebuggable = debuggable,
            encryptedFiles = files,
            riskCount = risks,
            verdict = verdict
        )
    }

    fun detectExternalOrVirtualDisplays(context: Context): List<String> {
        return try {
            val dm = context.getSystemService(DisplayManager::class.java) ?: return emptyList()
            dm.displays
                .filter { it.displayId != Display.DEFAULT_DISPLAY }
                .map { d -> "${d.name ?: "External"} (id=${d.displayId})" }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun countUserInstalledRootCas(): Int {
        return try {
            val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            var count = 0
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val a = aliases.nextElement()
                if (a.startsWith("user:", ignoreCase = true)) count++
            }
            count
        } catch (_: Exception) {
            0
        }
    }

    private fun readApkSigningSha256(context: Context): String {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
            val sig = pi.signingInfo?.apkContentsSigners?.firstOrNull()
                ?: pi.signingInfo?.signingCertificateHistory?.firstOrNull()
                ?: return "Unavailable"
            val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            digest.joinToString(":") { "%02X".format(it) }
        } catch (_: Exception) {
            "Unavailable"
        }
    }
}

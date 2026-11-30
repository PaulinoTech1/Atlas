package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.optical.model.ExtractedIdentifier
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierKind
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import dev.paulinotech.atlas.security.AtlasRuntimeDefense
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog

/**
 * Security & privacy policy governing Atlas Optical Asset Intelligence (OAI):
 * - Zero cloud uploads, zero external telemetry, zero raw image retention by default.
 * - Explicit consent required before persisting any encrypted ROI thumbnail.
 * - Sensitive credential/QR values masked by default and blocked when screen recording / external display active.
 * - Redacted-by-default inventory export; unredacted export requires fresh biometric authentication.
 * - Untrusted OCR/barcode strings are NEVER auto-executed, opened as URLs, or used to initiate connections.
 */
object OpticalSecurityPolicy {
    const val DEFAULT_RETAIN_RAW_IMAGES = false
    const val DEFAULT_RETENTION_DAYS = 30
    const val MAX_INVENTORY_ASSETS = 500
    const val MAX_OBSERVATION_HISTORY_PER_ASSET = 40

    fun shouldProtectWindow(identifiers: List<ExtractedIdentifier>, revealSensitive: Boolean): Boolean =
        revealSensitive || identifiers.any { it.containsSensitiveSecret }

    fun canRevealSensitiveOpticalData(externalDisplays: List<String> = emptyList()): Pair<Boolean, String?> {
        val block = AtlasRuntimeDefense.secretDisclosureBlockReason(externalDisplays)
        return if (block != null) false to block else true to null
    }

    fun redactMac(mac: String): String {
        val clean = mac.trim().uppercase()
        if (clean.length < 8) return "••:••:••"
        return "${clean.take(8)}:••:••:••"
    }

    fun redactSerial(serial: String): String {
        val s = serial.trim()
        return if (s.length <= 4) "••••" else "${s.take(2)}••••${s.takeLast(2)}"
    }

    fun redactIp(ip: String): String {
        val parts = ip.split('.')
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.x.x" else "•••"
    }

    fun redactAssetForExport(asset: PhysicalAsset): PhysicalAsset = asset.copy(
        serialNumber = asset.serialNumber?.let(::redactSerial),
        assetTag = asset.assetTag?.let(::redactSerial),
        physicalMacs = asset.physicalMacs.map(::redactMac),
        observedHostnames = asset.observedHostnames.map { "redacted-host" },
        observedIps = asset.observedIps.map(::redactIp),
        operatorNotes = if (asset.operatorNotes.isNotBlank()) "[REDACTED]" else "",
        associatedDigitalIds = emptyList(),
        lastConfirmedDigitalIp = asset.lastConfirmedDigitalIp?.let(::redactIp),
        history = asset.history.map { entry ->
            entry.copy(
                detail = if (entry.detail.isNotBlank()) "[REDACTED]" else "",
                observedDigitalIp = entry.observedDigitalIp?.let(::redactIp)
            )
        },
        retainedEvidenceImagePath = null
    )

    fun sanitizeUntrustedText(raw: String, maxLen: Int = 256): String =
        raw.filter { it == '\n' || it in ' '..'~' }.trim().take(maxLen)

    fun auditSessionStart(cameraId: String?) {
        AtlasSecurityAuditLog.record(
            "OAI_SESSION_START",
            "Optical acquisition started (camera=${cameraId ?: "replay"}, rawImageRetention=false, offlineOnly=true)"
        )
    }

    fun auditSessionStop(framesAnalyzed: Long, droppedFrames: Long) {
        AtlasSecurityAuditLog.record(
            "OAI_SESSION_STOP",
            "Optical acquisition stopped (analyzed=$framesAnalyzed, dropped=$droppedFrames, cameraReleased=true)"
        )
    }

    fun auditAssociationDecision(assetId: String, digitalId: String, confirmed: Boolean) {
        AtlasSecurityAuditLog.record(
            if (confirmed) "OAI_ASSOC_CONFIRMED" else "OAI_ASSOC_REJECTED",
            "Physical=$assetId Digital=$digitalId"
        )
    }

    fun auditInventoryMutation(event: String, detail: String) {
        AtlasSecurityAuditLog.record(event, detail)
    }

    fun isPotentiallySensitiveKind(kind: IdentifierKind): Boolean =
        kind == IdentifierKind.SERIAL_NUMBER ||
            kind == IdentifierKind.MAC_ADDRESS ||
            kind == IdentifierKind.QR_CODE ||
            kind == IdentifierKind.ASSET_TAG
}

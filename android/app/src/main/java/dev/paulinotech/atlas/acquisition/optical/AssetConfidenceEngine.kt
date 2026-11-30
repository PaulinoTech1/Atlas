package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.optical.model.AssetAssociation
import dev.paulinotech.atlas.acquisition.optical.model.AssociationState
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAsset
import dev.paulinotech.atlas.acquisition.optical.model.EvidenceFactor
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Interpretable evidence-based physical-to-digital correlation confidence engine.
 *
 * Explicitly outputs an **uncalibrated evidence score** (0.0..1.0) — NOT a calibrated probability —
 * and keeps optical classification confidence, OCR confidence, identifier validation confidence,
 * and network discovery reliability as distinct, separately reported quantities.
 *
 * Anti-error invariants:
 * - Never infers identity from manufacturer similarity alone.
 * - Never treats an IP address as a permanent hardware identifier.
 * - Avoids double-counting correlated manufacturer signals (OUI vs label text).
 * - Accounts for MAC randomization / locally-administered MACs, stale DHCP observations,
 *   contradictory MAC/vendor/hostname evidence, and Android ARP/MAC visibility limits.
 */
object AssetConfidenceEngine {

    private const val STALE_MS = 15 * 60 * 1000L // 15 minutes

    fun evaluateAssociation(
        physical: PhysicalAsset,
        digital: DigitalAsset,
        nowMillis: Long = System.currentTimeMillis(),
        previouslyConfirmed: Boolean = false,
        previousConfirmedIp: String? = null
    ): AssetAssociation {
        val positives = mutableListOf<EvidenceFactor>()
        val contradictions = mutableListOf<EvidenceFactor>()
        val uncertainties = mutableListOf<EvidenceFactor>()

        // 1. Exact normalized MAC address comparison (strongest hardware evidence when non-randomized)
        val physMacs = physical.physicalMacs.mapNotNull { AssetIdentifierParser.normalizeMacAddress(it) }.toSet()
        val digMac = digital.macAddress?.let { AssetIdentifierParser.normalizeMacAddress(it) }
        var hasStrongIdentifierMatch = false

        if (physMacs.isNotEmpty() && digMac != null) {
            if (digMac in physMacs) {
                val randomized = digital.isRandomizedMac || AssetIdentifierParser.isLocallyAdministeredMac(digMac)
                if (randomized) {
                    positives += EvidenceFactor(
                        "Locally-administered MAC match",
                        "Normalized MAC $digMac matches, but LAA bit indicates virtual/randomized interface",
                        0.32f,
                        true
                    )
                    uncertainties += EvidenceFactor(
                        "Randomized / virtual MAC caveat",
                        "Locally-administered MACs may rotate or be shared by virtual interfaces",
                        -0.12f,
                        false
                    )
                } else {
                    hasStrongIdentifierMatch = true
                    positives += EvidenceFactor(
                        "Exact normalized MAC match",
                        "Physical label MAC $digMac exactly matches digitally observed unicast MAC",
                        0.62f,
                        true
                    )
                }
            } else {
                // Multi-interface equipment (switches/routers) can have adjacent/multiple MACs; still penalize mismatch!
                val sameOui = physMacs.any { it.take(8) == digMac.take(8) }
                if (sameOui && physical.category in setOf(HardwareCategory.ETHERNET_SWITCH, HardwareCategory.ROUTER, HardwareCategory.WIRELESS_AP, HardwareCategory.FIREWALL, HardwareCategory.SERVER)) {
                    uncertainties += EvidenceFactor(
                        "Different MAC on same OUI",
                        "Digital MAC $digMac differs from label MAC(s) ${physMacs.joinToString()} (multi-NIC/VLAN interface possible)",
                        -0.18f,
                        false
                    )
                } else {
                    contradictions += EvidenceFactor(
                        "Conflicting MAC address",
                        "Digital MAC $digMac does not match label MAC(s) ${physMacs.joinToString()}",
                        -0.60f,
                        false
                    )
                }
            }
        } else if (digMac == null) {
            uncertainties += EvidenceFactor(
                "Digital MAC unavailable",
                "Android network discovery does not expose peer ARP/MAC for this target",
                -0.08f,
                false
            )
        }

        // 2. Serial number match against authorized inventory / service metadata
        val physSerial = physical.serialNumber?.trim()?.uppercase(Locale.US)
        val digSerial = digital.serialHint?.trim()?.uppercase(Locale.US)
        if (!physSerial.isNullOrBlank() && !digSerial.isNullOrBlank()) {
            if (physSerial == digSerial) {
                hasStrongIdentifierMatch = true
                positives += EvidenceFactor(
                    "Exact serial number match",
                    "Label S/N $physSerial matches authorized digital record",
                    0.55f,
                    true
                )
            } else {
                contradictions += EvidenceFactor(
                    "Conflicting serial number",
                    "Label S/N $physSerial conflicts with digital S/N $digSerial",
                    -0.55f,
                    false
                )
            }
        }

        // 3. Explicit hostname match
        val physHosts = physical.observedHostnames.map { it.lowercase(Locale.US).removeSuffix(".local") }.toSet()
        val digHosts = digital.hostnames.map { it.lowercase(Locale.US).removeSuffix(".local") }.toSet()
        if (physHosts.isNotEmpty() && digHosts.isNotEmpty()) {
            val shared = physHosts.intersect(digHosts)
            if (shared.isNotEmpty()) {
                hasStrongIdentifierMatch = true
                positives += EvidenceFactor(
                    "Explicit hostname match",
                    "Label hostname '${shared.first()}' matches advertised/discovered hostname",
                    0.34f,
                    true
                )
            } else {
                contradictions += EvidenceFactor(
                    "Different hostname",
                    "Label hostname(s) ${physHosts.joinToString()} differ from digital ${digHosts.joinToString()}",
                    -0.20f,
                    false
                )
            }
        }

        // 4. IP address overlap (explicitly non-permanent: DHCP/VLAN can reassign!)
        val physIps = physical.observedIps.toSet()
        val digIps = digital.ipAddresses.toSet()
        val sharedIps = physIps.intersect(digIps)
        if (sharedIps.isNotEmpty()) {
            positives += EvidenceFactor(
                "Observed IP match (non-permanent)",
                "Label IP ${sharedIps.first()} matches discovered IP (subject to DHCP reassignment / VLAN scope)",
                0.20f,
                true
            )
        }

        // 5. Manufacturer consistency (single consolidated check — avoids double-counting OUI + text vendor!)
        val physMfg = normalizeVendor(physical.manufacturer)
        val digMfg = normalizeVendor(digital.vendorName)
        if (physMfg != null && digMfg != null) {
            if (physMfg == digMfg) {
                positives += EvidenceFactor(
                    "Manufacturer consistency",
                    "Both physical and digital observations indicate $digMfg (supporting only, never sufficient alone)",
                    0.12f,
                    true
                )
            } else {
                contradictions += EvidenceFactor(
                    "Manufacturer contradiction",
                    "Physical manufacturer '$physMfg' conflicts with digital vendor '$digMfg'",
                    -0.30f,
                    false
                )
            }
        }

        // 6. Model hint consistency
        val physModel = physical.model?.trim()?.uppercase(Locale.US)
        val digModel = digital.modelHint?.trim()?.uppercase(Locale.US)
        if (!physModel.isNullOrBlank() && !digModel.isNullOrBlank()) {
            if (digModel.contains(physModel) || physModel.contains(digModel)) {
                positives += EvidenceFactor(
                    "Hardware model consistency",
                    "Label model '$physModel' aligns with digital hint '$digModel'",
                    0.18f,
                    true
                )
            }
        }

        // 7. Compatible advertised services / network role for physical hardware category
        val compat = evaluateCategoryServiceCompatibility(physical.category, digital)
        if (compat != null) {
            if (compat.isPositive) positives += compat else contradictions += compat
        }

        // 8. Observation recency / staleness penalty
        val ageMs = (nowMillis - digital.lastSeenMillis).coerceAtLeast(0L)
        if (ageMs > STALE_MS) {
            uncertainties += EvidenceFactor(
                "Stale digital observation",
                "Last digital observation was ${ageMs / 60_000L} min ago (DHCP or topology may have changed)",
                -0.12f,
                false
            )
        }

        // 9. Low OCR quality uncertainty penalty
        if (physical.ocrConfidence in 0.01f..0.64f) {
            uncertainties += EvidenceFactor(
                "Low OCR confidence (${(physical.ocrConfidence * 100).roundToInt()}%)",
                "Label text recognition had reduced certainty; inspect label before confirming",
                -0.10f,
                false
            )
        }

        val rawSum = positives.sumOf { it.scoreDelta.toDouble() } +
            contradictions.sumOf { it.scoreDelta.toDouble() } +
            uncertainties.sumOf { it.scoreDelta.toDouble() }

        // Guardrail: manufacturer/service consistency alone (with NO MAC, serial, hostname, or IP match)
        // is strictly capped below STRONG_CANDIDATE so Atlas NEVER infers identity from vendor alone!
        val cappedScore = if (!hasStrongIdentifierMatch && sharedIps.isEmpty()) {
            rawSum.toFloat().coerceIn(0f, 0.34f)
        } else {
            rawSum.toFloat().coerceIn(0f, 1.0f)
        }

        val currentPrimaryIp = digital.ipAddresses.firstOrNull()
        val ipChangedSinceConfirm = previouslyConfirmed &&
            !previousConfirmedIp.isNullOrBlank() &&
            !currentPrimaryIp.isNullOrBlank() &&
            previousConfirmedIp != currentPrimaryIp

        val state = when {
            previouslyConfirmed && (ipChangedSinceConfirm || contradictions.isNotEmpty() || ageMs > STALE_MS * 4) ->
                AssociationState.PREVIOUSLY_CONFIRMED_STALE
            previouslyConfirmed -> AssociationState.OPERATOR_CONFIRMED
            contradictions.isNotEmpty() && positives.isNotEmpty() -> AssociationState.CONFLICTING_EVIDENCE
            contradictions.isNotEmpty() -> AssociationState.UNMATCHED
            cappedScore >= 0.62f && hasStrongIdentifierMatch -> AssociationState.STRONG_CANDIDATE
            cappedScore >= 0.25f -> AssociationState.POSSIBLE_MATCH
            else -> AssociationState.UNMATCHED
        }

        val idValConf = when {
            hasStrongIdentifierMatch -> ((physical.ocrConfidence.coerceAtLeast(0.5f) + digital.discoveryReliability) * 0.5f).coerceIn(0f, 1f)
            sharedIps.isNotEmpty() -> 0.55f
            else -> 0.25f
        }

        val explanation = buildHumanReadableExplanation(physical, digital, state, cappedScore, positives, contradictions, uncertainties)

        return AssetAssociation(
            associationId = "${physical.atlasAssetId}::${digital.digitalId}",
            physicalAssetId = physical.atlasAssetId,
            digitalAssetId = digital.digitalId,
            digitalDisplayName = digital.displayName,
            digitalSummary = buildString {
                append(digital.source.label)
                digital.ipAddresses.firstOrNull()?.let { append(" · $it") }
                digital.macAddress?.let { append(" · $it") }
            },
            state = state,
            evidenceScore = cappedScore,
            opticalClassificationConfidence = physical.classificationConfidence,
            ocrConfidence = physical.ocrConfidence,
            identifierValidationConfidence = idValConf,
            networkDiscoveryReliability = digital.discoveryReliability,
            positiveEvidence = positives,
            contradictoryEvidence = contradictions,
            uncertaintyPenalties = uncertainties,
            explanation = explanation,
            evaluatedAtMillis = nowMillis,
            confirmedAtMillis = if (previouslyConfirmed) nowMillis else null,
            operatorConfirmed = state == AssociationState.OPERATOR_CONFIRMED,
            observedDigitalIpAtConfirm = previousConfirmedIp ?: currentPrimaryIp
        )
    }

    private fun evaluateCategoryServiceCompatibility(category: HardwareCategory, digital: DigitalAsset): EvidenceFactor? {
        val services = digital.advertisedServices.joinToString(" ").lowercase(Locale.US)
        val ports = digital.openPorts.toSet()
        val role = digital.networkRole.orEmpty().lowercase(Locale.US)
        return when (category) {
            HardwareCategory.ROUTER, HardwareCategory.FIREWALL -> when {
                role.contains("gateway") || 53 in ports || 443 in ports || 22 in ports ->
                    EvidenceFactor("Compatible network role/services", "Gateway role or management ports (${ports.take(4).joinToString()}) fit ${category.displayName}", 0.10f, true)
                else -> null
            }
            HardwareCategory.ETHERNET_SWITCH -> when {
                22 in ports || 80 in ports || 443 in ports || 161 in ports || services.contains("ssh") || services.contains("http") ->
                    EvidenceFactor("Compatible switch management services", "Observed management ports/services match managed switch profile", 0.10f, true)
                else -> null
            }
            HardwareCategory.WIRELESS_AP -> when {
                digital.source == dev.paulinotech.atlas.acquisition.optical.model.DigitalAssetSource.WIFI_AP ->
                    EvidenceFactor("Wi-Fi AP BSSID observation", "Directly observed as active Wi-Fi Access Point", 0.12f, true)
                else -> null
            }
            HardwareCategory.SERVER, HardwareCategory.RASPBERRY_PI -> when {
                22 in ports || 445 in ports || services.contains("_ssh") || services.contains("_smb") || services.contains("_workstation") ->
                    EvidenceFactor("Compatible host services", "SSH/SMB/Workstation announcements align with ${category.displayName}", 0.10f, true)
                else -> null
            }
            else -> null
        }
    }

    private fun normalizeVendor(raw: String?): String? {
        val s = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
        return when {
            s.contains("cisco") -> "cisco"
            s.contains("ubiquiti") || s.contains("unifi") -> "ubiquiti"
            s.contains("aruba") || s.contains("hpe") || s.contains("hewlett") -> "hpe"
            s.contains("mikrotik") -> "mikrotik"
            s.contains("juniper") -> "juniper"
            s.contains("fortinet") -> "fortinet"
            s.contains("netgear") -> "netgear"
            s.contains("tp-link") || s.contains("tplink") -> "tp-link"
            s.contains("raspberry") -> "raspberry pi"
            s.contains("espressif") -> "espressif"
            s.contains("synology") -> "synology"
            s.contains("dell") -> "dell"
            s.contains("supermicro") -> "supermicro"
            s.contains("google") -> "google"
            s.contains("apple") -> "apple"
            else -> s
        }
    }

    private fun buildHumanReadableExplanation(
        physical: PhysicalAsset,
        digital: DigitalAsset,
        state: AssociationState,
        score: Float,
        positives: List<EvidenceFactor>,
        contradictions: List<EvidenceFactor>,
        uncertainties: List<EvidenceFactor>
    ): String = buildString {
        appendLine("Physical asset: ${physical.category.displayName}")
        physical.manufacturer?.let { appendLine("Observed manufacturer: $it") }
        physical.physicalMacs.firstOrNull()?.let { appendLine("Observed MAC: $it") }
        physical.model?.let { appendLine("Observed model: $it") }
        appendLine("Candidate network asset: ${digital.displayName} (${digital.ipAddresses.firstOrNull() ?: digital.macAddress ?: digital.source.label})")
        appendLine("Evidence score (uncalibrated): ${(score * 100).roundToInt()}/100")
        appendLine("Positive evidence:")
        if (positives.isEmpty()) appendLine("- None observed")
        else positives.forEach { appendLine("- ${it.title}: ${it.detail}") }
        appendLine("Contradictory evidence:")
        if (contradictions.isEmpty()) appendLine("- None observed")
        else contradictions.forEach { appendLine("- ${it.title}: ${it.detail}") }
        if (uncertainties.isNotEmpty()) {
            appendLine("Uncertainty notes:")
            uncertainties.forEach { appendLine("- ${it.title}: ${it.detail}") }
        }
        append("Association status: ${state.label}")
        if (!state.name.contains("CONFIRMED") && state == AssociationState.STRONG_CANDIDATE) {
            append(" (Operator confirmation pending)")
        }
    }
}

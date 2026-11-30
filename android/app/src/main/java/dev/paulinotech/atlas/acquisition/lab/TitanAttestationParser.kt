package dev.paulinotech.atlas.acquisition.lab

import androidx.compose.runtime.Immutable
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlin.math.pow

@Immutable
data class AttestationTofuBaseline(
    val pinnedAtMs: Long,
    val verifiedBootKeySha256: String,
    val verifiedBootHashSha256: String,
    val rootCertSha256: String,
    val osPatchLevel: String,
    val bootPatchLevel: String,
    val vendorPatchLevel: String,
    val moduleHashSha256: String
)

@Immutable
data class X509ChainVerifyResult(
    val certCount: Int = 0,
    val signaturesValid: Boolean = false,
    val validityWindowsOk: Boolean = false,
    val rootSelfSignedValid: Boolean = false,
    val rootSubjectDn: String? = null,
    val rootCertSha256: String? = null,
    val rootProvisioningKind: String = "Unknown",
    val detail: String = ""
)

@Immutable
data class MvtSandboxedTriage(
    val packageVerifierEnabled: Boolean? = null,
    val adbVerifyInstallsEnabled: Boolean? = null,
    val adbEnabled: Boolean? = null,
    val adbWifiEnabled: Boolean? = null,
    val devOptionsEnabled: Boolean? = null,
    val globalHttpProxy: String? = null,
    val defaultInputMethod: String? = null,
    val enabledAccessibilityServices: List<String> = emptyList(),
    val activeDeviceAdmins: List<String> = emptyList(),
    val buildTags: String = "",
    val rootBinaryPathsFound: List<String> = emptyList(),
    val suspiciousMappedLibs: List<String> = emptyList(),
    val userRootCaCount: Int = 0
)

@Immutable
data class ParsedTitanAttestation(
    val attestationVersion: Int? = null,
    val attestationSecurityLevel: String = "Unknown",
    val attestationSecurityLevelCode: Int? = null,
    val keyMintVersion: Int? = null,
    val keyMintSecurityLevel: String = "Unknown",
    val keyMintSecurityLevelCode: Int? = null,
    val challengeMatched: Boolean? = null,
    val verifiedBootState: String = "Unknown",
    val verifiedBootStateCode: Int? = null,
    val bootloaderLocked: Boolean? = null,
    val verifiedBootKeySha256: String? = null,
    val verifiedBootHashSha256: String? = null,
    val osVersionLabel: String? = null,
    val osPatchLevel: String? = null,
    val bootPatchLevel: String? = null,
    val vendorPatchLevel: String? = null,
    val keyOrigin: String = "Unknown",
    val keyOriginCode: Int? = null,
    val rollbackResistant: Boolean = false,
    val moduleHashSha256: String? = null,
    val creationDateTimeMs: Long? = null,
    val attestedPackages: List<String> = emptyList(),
    val attestedSignerDigests: List<String> = emptyList(),
    val appBindingMatched: Boolean? = null,
    val chainResult: X509ChainVerifyResult = X509ChainVerifyResult(),
    val dualEnclaveAgreed: Boolean? = null,
    val dualEnclaveNote: String? = null,
    val tofuStatus: String = "Not Pinned",
    val tofuDetail: String? = null,
    val hasPinnedBaseline: Boolean = false,
    val mvtTriage: MvtSandboxedTriage? = null,
    val score: Int = 0,
    val grade: String = "—",
    val checks: List<AuditFinding> = emptyList(),
    val portableBundleText: String = ""
)

@Immutable
data class ParsedTotpUri(
    val label: String,
    val issuer: String,
    val secretBytes: ByteArray,
    val digits: Int = 6,
    val periodSec: Int = 30
)

/**
 * Pure-Kotlin cryptographic formatters, parsers & GrapheneOS-inspired Hardware Attestation Evaluator (100% JVM unit-testable):
 * 1) Full Android Key Attestation ASN.1 DER parser (OID 1.3.6.1.4.1.11129.2.1.17 — KeyMint 1.0–4.0):
 *    - Nonce challenge echo verification, RootOfTrust (BootKey + Locked + State + AVB vbmeta verifiedBootHash),
 *      Key Origin [702], Rollback Resistance [303], OS/Boot/Vendor Patch Levels [705/706/718/719],
 *      KeyMint 4.0 APEX/System moduleHash [724], and nested AttestationApplicationId [709].
 * 2) Full X.509 certificate chain cryptographic verification (leaf -> intermediate -> root + RKP vs Factory root ID).
 * 3) GrapheneOS Auditor-style TOFU baseline drift comparison (Exact Match / OS Update / Critical Tamper).
 * 4) RFC 4648 Base32 & otpauth://totp URI parser + RFC 6238 TOTP truncation.
 * 5) RFC 5656 OpenSSH ecdsa-sha2-nistp256 public key formatter.
 */
object TitanAttestationParser {
    const val KEY_ATTESTATION_OID = "1.3.6.1.4.1.11129.2.1.17"

    // --- 1. Minimal DER/ASN.1 TLV Reader for Android Key Attestation Extension ---
    private data class DerNode(val tagClass: Int, val constructed: Boolean, val tagNumber: Int, val content: ByteArray, val nextPos: Int)

    private fun readNode(data: ByteArray, offset: Int): DerNode? {
        if (offset >= data.size) return null
        var p = offset
        val first = data[p++].toInt() and 0xFF
        val tagClass = (first ushr 6) and 0x03
        val constructed = (first and 0x20) != 0
        var tagNum = first and 0x1F
        if (tagNum == 0x1F) {
            tagNum = 0
            while (p < data.size) {
                val b = data[p++].toInt() and 0xFF
                tagNum = (tagNum shl 7) or (b and 0x7F)
                if ((b and 0x80) == 0) break
            }
        }
        if (p >= data.size) return null
        val lenByte = data[p++].toInt() and 0xFF
        val len = if ((lenByte and 0x80) == 0) {
            lenByte
        } else {
            val count = lenByte and 0x7F
            if (count == 0 || count > 4 || p + count > data.size) return null
            var v = 0
            repeat(count) { v = (v shl 8) or (data[p++].toInt() and 0xFF) }
            v
        }
        if (len < 0 || len > data.size - p) return null
        val content = data.copyOfRange(p, p + len)
        return DerNode(tagClass, constructed, tagNum, content, p + len)
    }

    private fun readChildren(data: ByteArray): List<DerNode> {
        val out = mutableListOf<DerNode>()
        var p = 0
        while (p < data.size) {
            val node = readNode(data, p) ?: break
            out += node
            p = node.nextPos
        }
        return out
    }

    private fun parseInt(node: DerNode?): Int? {
        val c = node?.content ?: return null
        if (c.isEmpty()) return null
        return BigInteger(c).toInt()
    }

    private fun parseLong(node: DerNode?): Long? {
        val c = node?.content ?: return null
        if (c.isEmpty()) return null
        return BigInteger(c).toLong()
    }

    private fun ByteArray.toHexLower(): String = joinToString("") { "%02x".format(it) }

    fun parseFromCertificate(cert: X509Certificate, expectedChallenge: ByteArray? = null): ParsedTitanAttestation? {
        val extVal = cert.getExtensionValue(KEY_ATTESTATION_OID) ?: return null
        val outerOctet = readNode(extVal, 0) ?: return null
        return parseKeyDescriptionDer(outerOctet.content, expectedChallenge)
    }

    fun parseKeyDescriptionDer(der: ByteArray, expectedChallenge: ByteArray? = null): ParsedTitanAttestation? {
        val seq = readNode(der, 0) ?: return null
        val fields = readChildren(seq.content)
        if (fields.size < 8) return null

        val attVer = parseInt(fields[0])
        val attLvlCode = parseInt(fields[1])
        val kmVer = parseInt(fields[2])
        val kmLvlCode = parseInt(fields[3])
        val challengeBytes = fields[4].content
        val challengeMatched = expectedChallenge?.let { challengeBytes.contentEquals(it) }

        val swTags = readChildren(fields[6].content)
        val teeTags = readChildren(fields[7].content)

        var bootState = "Unknown"
        var bootStateCode: Int? = null
        var bootLocked: Boolean? = null
        var bootKeyHex: String? = null
        var bootHashHex: String? = null
        var osVer: String? = null
        var osPatch: String? = null
        var bootPatch: String? = null
        var vendorPatch: String? = null
        var originCode: Int? = null
        var rollbackResistant = false
        var moduleHashHex: String? = null
        var creationMs: Long? = null
        var packages = emptyList<String>()
        var signerDigests = emptyList<String>()

        fun scanAuthList(tags: List<DerNode>, isHardwareEnforced: Boolean) {
            for (tag in tags) {
                if (tag.tagClass != 2) continue
                when (tag.tagNumber) {
                    303 -> if (isHardwareEnforced) rollbackResistant = true
                    701 -> if (creationMs == null) creationMs = parseLong(readNode(tag.content, 0))
                    702 -> if (isHardwareEnforced) originCode = parseInt(readNode(tag.content, 0))
                    704 -> if (isHardwareEnforced) {
                        val rotSeq = readNode(tag.content, 0)
                        val rotFields = rotSeq?.let { readChildren(it.content) }.orEmpty()
                        if (rotFields.size >= 3) {
                            bootKeyHex = rotFields[0].content.toHexLower()
                            bootLocked = rotFields[1].content.firstOrNull()?.let { it.toInt() != 0 }
                            bootStateCode = parseInt(rotFields[2])
                            bootState = verifiedBootStateName(bootStateCode)
                        }
                        if (rotFields.size >= 4 && rotFields[3].content.isNotEmpty()) {
                            bootHashHex = rotFields[3].content.toHexLower()
                        }
                    }
                    705 -> if (isHardwareEnforced) parseInt(readNode(tag.content, 0))?.let { osVer = formatOsVersion(it) }
                    706 -> if (isHardwareEnforced) parseInt(readNode(tag.content, 0))?.let { osPatch = formatPatchLevel(it) }
                    709 -> {
                        val innerOctet = readNode(tag.content, 0)
                        if (innerOctet != null) {
                            val (pkgs, sigs) = parseAttestationApplicationId(innerOctet.content)
                            if (pkgs.isNotEmpty()) packages = pkgs
                            if (sigs.isNotEmpty()) signerDigests = sigs
                        }
                    }
                    718 -> if (isHardwareEnforced) parseInt(readNode(tag.content, 0))?.let { vendorPatch = formatPatchLevel(it) }
                    719 -> if (isHardwareEnforced) parseInt(readNode(tag.content, 0))?.let { bootPatch = formatPatchLevel(it) }
                    724 -> if (isHardwareEnforced) {
                        val hashOctet = readNode(tag.content, 0)
                        if (hashOctet != null && hashOctet.content.isNotEmpty()) {
                            moduleHashHex = hashOctet.content.toHexLower()
                        }
                    }
                }
            }
        }

        scanAuthList(swTags, isHardwareEnforced = false)
        scanAuthList(teeTags, isHardwareEnforced = true)

        return ParsedTitanAttestation(
            attestationVersion = attVer,
            attestationSecurityLevel = securityLevelName(attLvlCode),
            attestationSecurityLevelCode = attLvlCode,
            keyMintVersion = kmVer,
            keyMintSecurityLevel = securityLevelName(kmLvlCode),
            keyMintSecurityLevelCode = kmLvlCode,
            challengeMatched = challengeMatched,
            verifiedBootState = bootState,
            verifiedBootStateCode = bootStateCode,
            bootloaderLocked = bootLocked,
            verifiedBootKeySha256 = bootKeyHex,
            verifiedBootHashSha256 = bootHashHex,
            osVersionLabel = osVer,
            osPatchLevel = osPatch,
            bootPatchLevel = bootPatch,
            vendorPatchLevel = vendorPatch,
            keyOrigin = keyOriginName(originCode),
            keyOriginCode = originCode,
            rollbackResistant = rollbackResistant,
            moduleHashSha256 = moduleHashHex,
            creationDateTimeMs = creationMs,
            attestedPackages = packages,
            attestedSignerDigests = signerDigests
        )
    }

    /** Parses nested DER AttestationApplicationId [709]: SEQUENCE { SET OF PackageInfo, SET OF SignatureDigest }. */
    fun parseAttestationApplicationId(der: ByteArray): Pair<List<String>, List<String>> {
        val root = readNode(der, 0) ?: return emptyList<String>() to emptyList()
        val parts = readChildren(root.content)
        if (parts.size < 2) return emptyList<String>() to emptyList()
        val pkgs = readChildren(parts[0].content).mapNotNull { pkgSeq ->
            val pkgFields = readChildren(pkgSeq.content)
            pkgFields.firstOrNull()?.content?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
        }
        val digests = readChildren(parts[1].content).mapNotNull { digNode ->
            digNode.content.takeIf { it.isNotEmpty() }?.toHexLower()
        }
        return pkgs to digests
    }

    /** Cryptographically verifies every X.509 signature link from leaf -> intermediate(s) -> root. */
    fun verifyX509Chain(chain: List<X509Certificate>): X509ChainVerifyResult {
        if (chain.isEmpty()) {
            return X509ChainVerifyResult(detail = "Empty certificate chain returned by Keystore.")
        }
        var sigsOk = true
        var validityOk = true
        var failDetail = ""
        for (i in chain.indices) {
            try {
                chain[i].checkValidity()
            } catch (e: Exception) {
                validityOk = false
                if (failDetail.isEmpty()) failDetail = "Cert[$i] validity error: ${e.message}"
            }
            if (i + 1 < chain.size) {
                try {
                    chain[i].verify(chain[i + 1].publicKey)
                } catch (e: Exception) {
                    sigsOk = false
                    if (failDetail.isEmpty()) failDetail = "Broken signature link Cert[$i] -> Cert[${i + 1}]: ${e.message}"
                }
            }
        }
        val root = chain.last()
        val rootSelfOk = try {
            root.verify(root.publicKey)
            true
        } catch (_: Exception) {
            false
        }
        val rootSha = try {
            MessageDigest.getInstance("SHA-256").digest(root.encoded).toHexLower()
        } catch (_: Exception) { null }
        val provKind = when (val pk = root.publicKey) {
            is ECPublicKey -> "ECDSA P-${pk.params.order.bitLength()} (Modern RKP / StrongBox Root)"
            is RSAPublicKey -> "RSA-${pk.modulus.bitLength()} (Factory-Provisioned Root)"
            else -> pk.algorithm
        }
        val summary = if (sigsOk && rootSelfOk && validityOk) {
            "All ${chain.size} X.509 signature links + root self-signature & validity windows verified."
        } else {
            failDetail.ifBlank { "Chain check notice: sigs=$sigsOk, rootSelf=$rootSelfOk, validity=$validityOk" }
        }
        return X509ChainVerifyResult(
            certCount = chain.size,
            signaturesValid = sigsOk,
            validityWindowsOk = validityOk,
            rootSelfSignedValid = rootSelfOk,
            rootSubjectDn = root.subjectX500Principal.name,
            rootCertSha256 = rootSha,
            rootProvisioningKind = provKind,
            detail = summary
        )
    }

    /** GrapheneOS Auditor-style TOFU baseline drift check. */
    fun compareToTofuBaseline(
        current: ParsedTitanAttestation,
        pinned: AttestationTofuBaseline?
    ): Pair<String, String> {
        if (pinned == null) {
            return "Not Pinned" to "Tap 'Pin TOFU Baseline' to lock your verified boot key, vbmeta hash & root CA for future tamper detection."
        }
        val bootKeyMatch = !current.verifiedBootKeySha256.isNullOrBlank() &&
            current.verifiedBootKeySha256.equals(pinned.verifiedBootKeySha256, ignoreCase = true)
        val rootMatch = !current.chainResult.rootCertSha256.isNullOrBlank() &&
            current.chainResult.rootCertSha256.equals(pinned.rootCertSha256, ignoreCase = true)

        if (!bootKeyMatch || !rootMatch || current.bootloaderLocked != true || current.verifiedBootStateCode != 0) {
            val reasons = buildList {
                if (!bootKeyMatch) add("Verified Boot Key CHANGED")
                if (!rootMatch) add("Hardware Attestation Root CA CHANGED")
                if (current.bootloaderLocked != true) add("Bootloader UNLOCKED")
                if (current.verifiedBootStateCode != 0) add("Boot State = ${current.verifiedBootState}")
            }
            return "CRITICAL DRIFT / TAMPER!" to reasons.joinToString(" · ")
        }

        val patchRollback = (current.osPatchLevel ?: "") < pinned.osPatchLevel ||
            (current.bootPatchLevel ?: "") < pinned.bootPatchLevel
        if (patchRollback) {
            return "CRITICAL DRIFT / TAMPER!" to "Security patch level rolled back (pinned OS ${pinned.osPatchLevel} -> live ${current.osPatchLevel})!"
        }

        val vbmetaMatch = (current.verifiedBootHashSha256 ?: "").equals(pinned.verifiedBootHashSha256, ignoreCase = true)
        val modMatch = (current.moduleHashSha256 ?: "").equals(pinned.moduleHashSha256, ignoreCase = true)
        val patchSame = (current.osPatchLevel ?: "") == pinned.osPatchLevel &&
            (current.bootPatchLevel ?: "") == pinned.bootPatchLevel &&
            (current.vendorPatchLevel ?: "") == pinned.vendorPatchLevel

        return if (vbmetaMatch && modMatch && patchSame) {
            "MATCHED PINNED BASELINE ✓" to "Boot key, AVB vbmeta hash, root CA, module hash & patch levels are bit-identical to pinned baseline."
        } else {
            "OS / APEX UPDATE DETECTED" to "Same Verified Boot Key & Root CA, but OS/vbmeta/module digest changed (OS ${pinned.osPatchLevel} → ${current.osPatchLevel ?: "—"}). Re-pin after verifying expected OTA."
        }
    }

    /** Pure JVM-testable scanner for injected instrumentation libraries in Linux /proc/self/maps. */
    fun scanProcMapsForInjectedLibs(procSelfMaps: String): List<String> {
        val indicators = listOf("frida", "gadget", "xposed", "lsposed", "edxposed", "substrate", "cycript")
        return procSelfMaps.lineSequence()
            .map { it.trim() }
            .filter { line ->
                val low = line.lowercase()
                indicators.any { token -> low.contains(token) }
            }
            .map { line -> line.substringAfterLast(' ').ifBlank { line.take(80) } }
            .distinct()
            .take(10)
            .toList()
    }

    /** Produces the complete 14-point GrapheneOS-grade Hardware Attestation + MVT-Inspired Sandboxed Triage scorecard. */
    fun evaluateDeepAttestation(
        parsed: ParsedTitanAttestation,
        expectedPackage: String,
        expectedSignerSha256Lower: String?,
        buildSecurityPatch: String?,
        chainResult: X509ChainVerifyResult,
        dualEnclaveAgreed: Boolean?,
        dualEnclaveNote: String?,
        pinnedBaseline: AttestationTofuBaseline?,
        mvtTriage: MvtSandboxedTriage? = null,
        portableBundleText: String = ""
    ): ParsedTitanAttestation {
        var score = 100
        val findings = mutableListOf<AuditFinding>()

        // 1. Fresh 32-byte CSPRNG challenge echo match
        when (parsed.challengeMatched) {
            true -> findings += AuditFinding(AuditSeverity.PASS, "1. Fresh 32B Nonce Challenge Echo Verified", "ASN.1 attestationChallenge matches our freshly generated CSPRNG nonce bit-for-bit (defeats replay).")
            false -> {
                score -= 35
                findings += AuditFinding(AuditSeverity.WARNING, "1. Challenge Nonce Mismatch", "Attestation certificate did not echo our 32-byte nonce — possible stale/replayed chain.")
            }
            null -> {
                score -= 10
                findings += AuditFinding(AuditSeverity.NOTICE, "1. Challenge Not Checked", "No expected nonce provided for comparison.")
            }
        }

        // 2. Full X.509 Certificate Chain Cryptographic Verification
        if (chainResult.signaturesValid && chainResult.rootSelfSignedValid && chainResult.validityWindowsOk && chainResult.certCount >= 2) {
            findings += AuditFinding(AuditSeverity.PASS, "2. X.509 Chain Verified (${chainResult.certCount} certs)", "${chainResult.rootProvisioningKind} · Root SHA-256 ${chainResult.rootCertSha256?.take(20) ?: "—"}…")
        } else if (chainResult.signaturesValid && chainResult.certCount >= 2) {
            score -= 10
            findings += AuditFinding(AuditSeverity.NOTICE, "2. X.509 Chain Signatures Valid (Validity/Root Notice)", chainResult.detail)
        } else {
            score -= 30
            findings += AuditFinding(AuditSeverity.WARNING, "2. X.509 Chain Verification Failed", chainResult.detail)
        }

        // 3. Hardware Enclave Level (StrongBox / Titan M2 vs TEE vs Software)
        val isStrongBox = parsed.attestationSecurityLevelCode == 2 && parsed.keyMintSecurityLevelCode == 2
        val isTee = (parsed.attestationSecurityLevelCode ?: 0) >= 1 && (parsed.keyMintSecurityLevelCode ?: 0) >= 1
        when {
            isStrongBox -> findings += AuditFinding(AuditSeverity.PASS, "3. Discrete StrongBox (Titan M2) Enclave", "Attestation v${parsed.attestationVersion} · KeyMint v${parsed.keyMintVersion} both hardware-enforced in StrongBox (level 2).")
            isTee -> {
                score -= 8
                findings += AuditFinding(AuditSeverity.NOTICE, "3. TEE Hardware Enclave (Non-StrongBox)", "Attestation=${parsed.attestationSecurityLevel}, KeyMint=${parsed.keyMintSecurityLevel}.")
            }
            else -> {
                score -= 35
                findings += AuditFinding(AuditSeverity.WARNING, "3. Software-Only Attestation", "Key is NOT hardware-attested (${parsed.attestationSecurityLevel}).")
            }
        }

        // 4. Key Origin [702] & Hardware Rollback Resistance [303]
        if (parsed.keyOriginCode == 0) {
            val rbStr = if (parsed.rollbackResistant) "Hardware rollback resistance [303] active." else "Rollback resistance tag [303] not advertised (normal on some RKP ephemeral keys)."
            findings += AuditFinding(AuditSeverity.PASS, "4. Hardware-Generated Key Origin (GENERATED)", rbStr)
        } else {
            score -= 15
            findings += AuditFinding(AuditSeverity.WARNING, "4. Unexpected Key Origin (${parsed.keyOrigin})", "Expected GENERATED (0) inside secure hardware.")
        }

        // 5. Verified Boot State & Bootloader Lock (RootOfTrust [704])
        if (parsed.bootloaderLocked == true && parsed.verifiedBootStateCode == 0) {
            findings += AuditFinding(AuditSeverity.PASS, "5. Verified Boot GREEN & Bootloader LOCKED", "Boot Key SHA-256: ${parsed.verifiedBootKeySha256?.take(24) ?: "—"}…")
        } else {
            score -= 40
            findings += AuditFinding(AuditSeverity.WARNING, "5. Verified Boot Compromised / Unlocked", "State=${parsed.verifiedBootState} · Locked=${parsed.bootloaderLocked}.")
        }

        // 6. AVB Partition Digest (verifiedBootHash)
        if (!parsed.verifiedBootHashSha256.isNullOrBlank()) {
            findings += AuditFinding(AuditSeverity.PASS, "6. AVB vbmeta Digest (verifiedBootHash) Present", "Partition digest: ${parsed.verifiedBootHashSha256.take(32)}…")
        } else {
            score -= 5
            findings += AuditFinding(AuditSeverity.NOTICE, "6. verifiedBootHash Absent", "Bootloader did not populate optional vbmeta digest in RootOfTrust.")
        }

        // 7. KeyMint 4.0 APEX / System Module Hash [724]
        if (!parsed.moduleHashSha256.isNullOrBlank()) {
            findings += AuditFinding(AuditSeverity.PASS, "7. KeyMint Module/APEX Hash [724] Attested", "Module SHA-256: ${parsed.moduleHashSha256.take(32)}…")
        } else {
            findings += AuditFinding(AuditSeverity.NOTICE, "7. Module Hash [724] Not Populated", "Optional KeyMint 4.0 APEX digest not present in this chain (standard on KeyMint 3.0).")
        }

        // 8. Patch-Level Coherence (OS / Boot / Vendor vs Build.VERSION.SECURITY_PATCH)
        val osPatch = parsed.osPatchLevel
        val buildPrefix = buildSecurityPatch?.take(7)
        val patchMatchesBuild = buildPrefix == null || osPatch == null || osPatch.startsWith(buildPrefix)
        if (osPatch != null && patchMatchesBuild) {
            findings += AuditFinding(AuditSeverity.PASS, "8. Patch-Level Coherence Verified", "OS $osPatch · Boot ${parsed.bootPatchLevel ?: "—"} · Vendor ${parsed.vendorPatchLevel ?: "—"} (matches OS build).")
        } else {
            score -= 12
            findings += AuditFinding(AuditSeverity.WARNING, "8. Patch-Level Mismatch / Missing", "Hardware OS patch ($osPatch) differs from Android Build.SECURITY_PATCH ($buildSecurityPatch).")
        }

        // 9. Attestation Application ID Binding [709]
        val pkgOk = parsed.attestedPackages.contains(expectedPackage)
        val sigOk = expectedSignerSha256Lower == null || parsed.attestedSignerDigests.any { it.equals(expectedSignerSha256Lower, ignoreCase = true) }
        val appBound = pkgOk && sigOk
        if (appBound) {
            findings += AuditFinding(AuditSeverity.PASS, "9. App Identity Binding [709] Verified", "Keystore daemon bound chain to $expectedPackage & exact APK signing digest.")
        } else if (parsed.attestedPackages.isEmpty()) {
            score -= 8
            findings += AuditFinding(AuditSeverity.NOTICE, "9. AttestationApplicationId [709] Not Present", "Software-enforced [709] tag was absent.")
        } else {
            score -= 25
            findings += AuditFinding(AuditSeverity.WARNING, "9. App Identity Binding Mismatch", "Attested packages=${parsed.attestedPackages.joinToString()} (expected $expectedPackage).")
        }

        // 10. Dual-Enclave Cross-Check (Titan M2 StrongBox <-> SoC TEE)
        when (dualEnclaveAgreed) {
            true -> findings += AuditFinding(AuditSeverity.PASS, "10. Dual-Enclave Cross-Check (StrongBox ↔ TEE)", dualEnclaveNote ?: "Both discrete Titan M2 and SoC TEE agree on lock state, boot state & boot key.")
            false -> {
                score -= 35
                findings += AuditFinding(AuditSeverity.WARNING, "10. Dual-Enclave Disagreement!", dualEnclaveNote ?: "StrongBox and TEE reported conflicting RootOfTrust values!")
            }
            null -> findings += AuditFinding(AuditSeverity.NOTICE, "10. Single-Enclave Attestation Only", dualEnclaveNote ?: "Secondary TEE comparison unavailable.")
        }

        // 11. GrapheneOS-Style TOFU Baseline Drift Check
        val withChain = parsed.copy(chainResult = chainResult)
        val (tofuStatus, tofuDetail) = compareToTofuBaseline(withChain, pinnedBaseline)
        when {
            tofuStatus.startsWith("MATCHED") -> findings += AuditFinding(AuditSeverity.PASS, "11. TOFU Baseline Pin: $tofuStatus", tofuDetail)
            tofuStatus.startsWith("CRITICAL") -> {
                score -= 40
                findings += AuditFinding(AuditSeverity.WARNING, "11. TOFU Baseline Pin: $tofuStatus", tofuDetail)
            }
            else -> findings += AuditFinding(AuditSeverity.NOTICE, "11. TOFU Baseline Pin: $tofuStatus", tofuDetail)
        }

        // --- MVT-Inspired Sandboxed OS Triage (Limited App-Sandbox Scope — Zero Extra Permissions) ---
        if (mvtTriage != null) {
            // 12. MVT-Inspired OS Settings Posture (Play Protect / Proxy / Debug / IME — Honest Tri-State)
            val settingWarnings = mutableListOf<String>()
            val settingNotices = mutableListOf<String>()
            val hiddenFlags = mutableListOf<String>()
            when (mvtTriage.packageVerifierEnabled) {
                false -> {
                    score -= 15
                    settingWarnings += "package_verifier_enable=0 (APK verification disabled)"
                }
                null -> hiddenFlags += "APK verifier unset/restricted"
                true -> {}
            }
            if (!mvtTriage.globalHttpProxy.isNullOrBlank()) {
                score -= 12
                settingWarnings += "Global HTTP proxy set (${mvtTriage.globalHttpProxy})"
            }
            if (mvtTriage.adbEnabled == true) settingNotices += "USB ADB enabled"
            if (mvtTriage.adbWifiEnabled == true) settingNotices += "Wireless ADB enabled"
            if (mvtTriage.adbEnabled == null && mvtTriage.adbWifiEnabled == null) {
                hiddenFlags += "ADB flags hidden by OS sandbox"
            }
            val ime = mvtTriage.defaultInputMethod ?: "unknown"
            val isGoogleOrAospIme = ime.startsWith("com.google.android.inputmethod", true) ||
                ime.startsWith("com.android.inputmethod", true)
            if (!isGoogleOrAospIme && ime != "unknown") {
                settingNotices += "Third-party IME active ($ime)"
            }
            val verifierLabel = when (mvtTriage.packageVerifierEnabled) {
                true -> "APK verifier ON"
                false -> "APK verifier OFF"
                null -> "APK verifier unset/restricted"
            }
            val adbLabel = when {
                mvtTriage.adbEnabled == true || mvtTriage.adbWifiEnabled == true -> "ADB active"
                mvtTriage.adbEnabled == false && mvtTriage.adbWifiEnabled == false -> "ADB not reported (OS may mask from sandbox)"
                else -> "ADB unreadable in app sandbox"
            }
            when {
                settingWarnings.isNotEmpty() -> findings += AuditFinding(
                    AuditSeverity.WARNING,
                    "12. MVT-Inspired OS Settings Triage (Tamper Indicator)",
                    (settingWarnings + settingNotices).joinToString(" · ")
                )
                settingNotices.isNotEmpty() -> findings += AuditFinding(
                    AuditSeverity.NOTICE,
                    "12. MVT-Inspired OS Settings Triage (Review Active Flags)",
                    "${settingNotices.joinToString(" · ")} · No global proxy · IME: $ime"
                )
                hiddenFlags.isNotEmpty() -> findings += AuditFinding(
                    AuditSeverity.NOTICE,
                    "12. MVT-Inspired OS Settings Triage (Partial Sandbox Visibility)",
                    "$verifierLabel · No global proxy · $adbLabel · IME: $ime (verify Developer Options / Play Protect in Android Settings)."
                )
                else -> findings += AuditFinding(
                    AuditSeverity.PASS,
                    "12. MVT-Inspired OS Settings Triage Clean",
                    "$verifierLabel · No global proxy · $adbLabel · IME: $ime"
                )
            }

            // 13. MVT-Inspired Accessibility Services & Device Admin Surface
            val acc = mvtTriage.enabledAccessibilityServices
            val admins = mvtTriage.activeDeviceAdmins
            if (acc.isEmpty() && admins.isEmpty()) {
                findings += AuditFinding(
                    AuditSeverity.PASS,
                    "13. MVT-Inspired Accessibility & Device Admin Surface Clean",
                    "0 enabled Accessibility Services · 0 active Device Administrators."
                )
            } else {
                val parts = mutableListOf<String>()
                if (acc.isNotEmpty()) parts += "Accessibility (${acc.size}): ${acc.take(4).joinToString(", ")}"
                if (admins.isNotEmpty()) parts += "Device Admins (${admins.size}): ${admins.take(4).joinToString(", ")}"
                findings += AuditFinding(
                    AuditSeverity.NOTICE,
                    "13. MVT-Inspired Accessibility / Admin Active — Verify Expected",
                    "${parts.joinToString(" · ")}. Confirm each entry is intentional (common spyware persistence surface)."
                )
            }

            // 14. MVT-Inspired User-Space Root Binaries & /proc/self/maps Hygiene (Explicitly Sandboxed Best-Effort)
            val testKeys = mvtTriage.buildTags.contains("test-keys", ignoreCase = true)
            val badBins = mvtTriage.rootBinaryPathsFound
            val badLibs = mvtTriage.suspiciousMappedLibs
            if (testKeys || badBins.isNotEmpty() || badLibs.isNotEmpty()) {
                score -= 25
                val hits = buildList {
                    if (testKeys) add("Build.TAGS=test-keys")
                    if (badBins.isNotEmpty()) add("Visible root binaries: ${badBins.joinToString()}")
                    if (badLibs.isNotEmpty()) add("Injected /proc/self/maps libs: ${badLibs.joinToString()}")
                }
                findings += AuditFinding(
                    AuditSeverity.WARNING,
                    "14. MVT-Inspired User-Space Binary / Memory Map Alert",
                    hits.joinToString(" · ")
                )
            } else {
                findings += AuditFinding(
                    AuditSeverity.PASS,
                    "14. MVT-Inspired User-Space Hygiene Clean (Sandboxed Scope)",
                    "Build.TAGS=${mvtTriage.buildTags.ifBlank { "release-keys" }} · 0 visible su binaries · 0 injected libs in /proc/self/maps. (Limited by Android SELinux; rely on Titan M2 #5/#6 for kernel integrity.)"
                )
            }
        }

        val clamped = score.coerceIn(0, 100)
        val grade = when {
            clamped >= 95 -> "A+"
            clamped >= 88 -> "A"
            clamped >= 78 -> "B"
            clamped >= 65 -> "C"
            clamped >= 50 -> "D"
            else -> "F"
        }

        return withChain.copy(
            appBindingMatched = appBound,
            dualEnclaveAgreed = dualEnclaveAgreed,
            dualEnclaveNote = dualEnclaveNote,
            tofuStatus = tofuStatus,
            tofuDetail = tofuDetail,
            hasPinnedBaseline = pinnedBaseline != null,
            mvtTriage = mvtTriage,
            score = clamped,
            grade = grade,
            checks = findings,
            portableBundleText = portableBundleText
        )
    }

    fun formatPortableVerifierBundle(
        challenge: ByteArray,
        signature: ByteArray,
        chain: List<X509Certificate>,
        parsed: ParsedTitanAttestation
    ): String {
        val b64 = Base64.getEncoder()
        fun jEsc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
        return buildString {
            appendLine("=== ATLAS PORTABLE TITAN M2 ATTESTATION & MVT-INSPIRED TRIAGE BUNDLE ===")
            appendLine("NOTICE: In-app scores are a local diagnostic only — NOT independent proof of device integrity.")
            appendLine("Verify off-device on a separate trusted machine: java tools/AtlasAttestationVerifier.java <bundle.txt>")
            appendLine("LocalDiagnostic: Grade ${parsed.grade} (${parsed.score}/100) · Boot: ${parsed.verifiedBootState} · Locked: ${parsed.bootloaderLocked}")
            appendLine("Attestation: ${parsed.attestationSecurityLevel} (v${parsed.attestationVersion}) · KeyMint: ${parsed.keyMintSecurityLevel} (v${parsed.keyMintVersion})")
            appendLine("VerifiedBootKey:  ${parsed.verifiedBootKeySha256 ?: "—"}")
            appendLine("VerifiedBootHash: ${parsed.verifiedBootHashSha256 ?: "—"}")
            parsed.moduleHashSha256?.let { appendLine("ModuleHash[724]:  $it") }
            appendLine("RootCertSHA256:   ${parsed.chainResult.rootCertSha256 ?: "—"}")
            appendLine("ChallengeB64:     ${b64.encodeToString(challenge)}")
            appendLine("SignatureB64:     ${b64.encodeToString(signature)}")
            parsed.mvtTriage?.let { t ->
                appendLine("=== MVT-INSPIRED SANDBOXED TRIAGE JSON (LIMITED APP SCOPE) ===")
                appendLine("{")
                appendLine("  \"package_verifier_enable\": ${t.packageVerifierEnabled},")
                appendLine("  \"adb_enabled\": ${t.adbEnabled}, \"adb_wifi_enabled\": ${t.adbWifiEnabled}, \"dev_options\": ${t.devOptionsEnabled},")
                appendLine("  \"global_http_proxy\": ${t.globalHttpProxy?.let { "\"${jEsc(it)}\"" } ?: "null"},")
                appendLine("  \"default_ime\": ${t.defaultInputMethod?.let { "\"${jEsc(it)}\"" } ?: "null"},")
                appendLine("  \"accessibility_services\": [${t.enabledAccessibilityServices.joinToString { "\"${jEsc(it)}\"" }}],")
                appendLine("  \"device_admins\": [${t.activeDeviceAdmins.joinToString { "\"${jEsc(it)}\"" }}],")
                appendLine("  \"user_root_ca_count\": ${t.userRootCaCount}, \"build_tags\": \"${jEsc(t.buildTags)}\",")
                appendLine("  \"visible_root_binaries\": [${t.rootBinaryPathsFound.joinToString { "\"${jEsc(it)}\"" }}],")
                appendLine("  \"injected_proc_maps_libs\": [${t.suspiciousMappedLibs.joinToString { "\"${jEsc(it)}\"" }}],")
                appendLine("  \"scope_limitations\": [\"Unrooted app sandbox cannot run dumpsys, inspect other apps/SMS/Chrome DBs, or read /sys/fs/selinux/enforce; run off-device mvt-android check-bugreport for full forensic acquisition.\"]")
                appendLine("}")
            }
            chain.forEachIndexed { idx, cert ->
                appendLine("-----BEGIN CERTIFICATE [$idx]-----")
                appendLine(b64.encodeToString(cert.encoded).chunked(64).joinToString("\n"))
                appendLine("-----END CERTIFICATE [$idx]-----")
            }
        }
    }

    private fun securityLevelName(code: Int?): String = when (code) {
        0 -> "Software (0)"
        1 -> "Trusted Environment / TEE (1)"
        2 -> "StrongBox / Titan M2 (2)"
        else -> "Unknown ($code)"
    }

    private fun verifiedBootStateName(code: Int?): String = when (code) {
        0 -> "VERIFIED (GREEN)"
        1 -> "SELF_SIGNED (YELLOW)"
        2 -> "UNVERIFIED (ORANGE)"
        3 -> "FAILED (RED)"
        else -> "Unknown ($code)"
    }

    private fun keyOriginName(code: Int?): String = when (code) {
        0 -> "GENERATED (0)"
        1 -> "DERIVED (1)"
        2 -> "IMPORTED (2)"
        3 -> "UNKNOWN (3)"
        4 -> "SECURELY_IMPORTED (4)"
        else -> "Unknown ($code)"
    }

    fun formatOsVersion(v: Int): String {
        val major = v / 10000
        val minor = (v % 10000) / 100
        val patch = v % 100
        return "Android $major.$minor.$patch"
    }

    fun formatPatchLevel(v: Int): String {
        val s = v.toString()
        return when (s.length) {
            6 -> "${s.substring(0, 4)}-${s.substring(4, 6)}"
            8 -> "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
            else -> s
        }
    }

    // --- 2. RFC 4648 Base32 + otpauth://totp Parser + RFC 6238 TOTP ---
    fun decodeBase32(input: String): ByteArray {
        val clean = input.uppercase().filter { it in 'A'..'Z' || it in '2'..'7' }
        if (clean.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bitsLeft = 0
        for (ch in clean) {
            val v = if (ch in 'A'..'Z') ch - 'A' else (ch - '2') + 26
            buffer = (buffer shl 5) or v
            bitsLeft += 5
            if (bitsLeft >= 8) {
                out.write((buffer ushr (bitsLeft - 8)) and 0xFF)
                bitsLeft -= 8
            }
        }
        return out.toByteArray()
    }

    fun parseTotpInput(raw: String, fallbackLabel: String = "Titan 2FA"): ParsedTotpUri? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("otpauth://totp/", ignoreCase = true)) {
            val withoutScheme = trimmed.substringAfter("://totp/", "")
            val rawLabel = withoutScheme.substringBefore("?").replace("%20", " ").replace("%3A", ":")
            val query = withoutScheme.substringAfter("?", "")
            val params = query.split("&").mapNotNull { kv ->
                val i = kv.indexOf('=')
                if (i <= 0) null else kv.substring(0, i).lowercase() to kv.substring(i + 1)
            }.toMap()
            val secret = decodeBase32(params["secret"].orEmpty())
            if (secret.isEmpty()) return null
            val issuer = params["issuer"]?.replace("%20", " ") ?: rawLabel.substringBefore(":", "2FA")
            val digits = params["digits"]?.toIntOrNull()?.coerceIn(6, 8) ?: 6
            val period = params["period"]?.toIntOrNull()?.coerceIn(15, 60) ?: 30
            return ParsedTotpUri(rawLabel.ifBlank { fallbackLabel }, issuer, secret, digits, period)
        }
        val secret = decodeBase32(trimmed)
        if (secret.size < 8) return null
        return ParsedTotpUri(fallbackLabel.ifBlank { "Titan 2FA" }, "Custom", secret, 6, 30)
    }

    fun counterBytesForEpoch(epochSec: Long, periodSec: Int = 30): ByteArray {
        val counter = epochSec / periodSec.coerceAtLeast(1)
        return ByteBuffer.allocate(8).putLong(counter).array()
    }

    fun truncateHmacToTotp(hmac20: ByteArray, digits: Int = 6): String {
        if (hmac20.size < 20) return "000000"
        val offset = hmac20[hmac20.size - 1].toInt() and 0x0F
        val binCode = ((hmac20[offset].toInt() and 0x7F) shl 24) or
            ((hmac20[offset + 1].toInt() and 0xFF) shl 16) or
            ((hmac20[offset + 2].toInt() and 0xFF) shl 8) or
            (hmac20[offset + 3].toInt() and 0xFF)
        val mod = 10.0.pow(digits.coerceIn(6, 8)).toInt()
        return (binCode % mod).toString().padStart(digits, '0')
    }

    // --- 3. RFC 5656 OpenSSH ecdsa-sha2-nistp256 Public Key Formatter ---
    fun formatOpenSshNistP256(publicKey: ECPublicKey, comment: String = "atlas@pixel-titan-m2"): String {
        fun writeSshString(out: ByteArrayOutputStream, bytes: ByteArray) {
            out.write(ByteBuffer.allocate(4).putInt(bytes.size).array())
            out.write(bytes)
        }
        fun fixed32(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            val out = ByteArray(32)
            if (raw.size >= 32) {
                System.arraycopy(raw, raw.size - 32, out, 0, 32)
            } else {
                System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
            }
            return out
        }
        val q = ByteArray(65)
        q[0] = 0x04 // Uncompressed EC point
        System.arraycopy(fixed32(publicKey.w.affineX), 0, q, 1, 32)
        System.arraycopy(fixed32(publicKey.w.affineY), 0, q, 33, 32)

        val blob = ByteArrayOutputStream()
        writeSshString(blob, "ecdsa-sha2-nistp256".toByteArray(Charsets.US_ASCII))
        writeSshString(blob, "nistp256".toByteArray(Charsets.US_ASCII))
        writeSshString(blob, q)
        val b64 = Base64.getEncoder().encodeToString(blob.toByteArray())
        return "ecdsa-sha2-nistp256 $b64 $comment"
    }
}

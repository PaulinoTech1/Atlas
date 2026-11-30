package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.AttestationTofuBaseline
import dev.paulinotech.atlas.acquisition.lab.AuditSeverity
import dev.paulinotech.atlas.acquisition.lab.MvtSandboxedTriage
import dev.paulinotech.atlas.acquisition.lab.ParsedTitanAttestation
import dev.paulinotech.atlas.acquisition.lab.TitanAttestationParser
import dev.paulinotech.atlas.acquisition.lab.X509ChainVerifyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class Phase8TitanM2Test {

    // Minimal DER builder helpers to construct spec-compliant Android Key Attestation ASN.1 test vectors
    private fun derLen(len: Int): ByteArray = when {
        len < 128 -> byteArrayOf(len.toByte())
        len < 256 -> byteArrayOf(0x81.toByte(), len.toByte())
        else -> byteArrayOf(0x82.toByte(), (len ushr 8).toByte(), (len and 0xFF).toByte())
    }
    private fun derTlv(tag: Int, body: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + derLen(body.size) + body
    private fun derCtxExplicit(tagNum: Int, inner: ByteArray): ByteArray {
        val tagBytes = if (tagNum < 31) {
            byteArrayOf((0xA0 or tagNum).toByte())
        } else {
            val out = ByteArrayOutputStream()
            out.write(0xBF)
            val tmp = mutableListOf<Int>()
            var n = tagNum
            while (n > 0) { tmp.add(n and 0x7F); n = n ushr 7 }
            for (i in tmp.indices.reversed()) {
                out.write(tmp[i] or if (i > 0) 0x80 else 0)
            }
            out.toByteArray()
        }
        return tagBytes + derLen(inner.size) + inner
    }
    private fun derInt(v: Int): ByteArray = derTlv(0x02, BigInteger.valueOf(v.toLong()).toByteArray())
    private fun derEnum(v: Int): ByteArray = derTlv(0x0A, BigInteger.valueOf(v.toLong()).toByteArray())
    private fun derBool(v: Boolean): ByteArray = derTlv(0x01, byteArrayOf(if (v) 0xFF.toByte() else 0x00))
    private fun derOctet(b: ByteArray): ByteArray = derTlv(0x04, b)
    private fun derSeq(vararg parts: ByteArray): ByteArray = derTlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun derSet(vararg parts: ByteArray): ByteArray = derTlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })

    @Test
    fun base32AndTotpMatchRfc6238OfficialTestVector() {
        // RFC 6238 official SHA1 seed = "12345678901234567890" -> Base32 "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        val parsed = TitanAttestationParser.parseTotpInput("otpauth://totp/Atlas:pixel?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Atlas&digits=8")
        assertNotNull(parsed)
        assertEquals("Atlas", parsed!!.issuer)
        assertEquals("12345678901234567890", parsed.secretBytes.toString(Charsets.US_ASCII))

        // At epoch = 59s (counter = 1), RFC 6238 Table 1 official 8-digit TOTP-SHA1 output is "94287082"
        val counter = TitanAttestationParser.counterBytesForEpoch(59L, 30)
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(parsed.secretBytes, "HmacSHA1")) }
        val code8 = TitanAttestationParser.truncateHmacToTotp(mac.doFinal(counter), digits = 8)
        assertEquals("94287082", code8)
    }

    @Test
    fun openSshNistP256FormatterProducesValidAuthorizedKeysLine() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val line = TitanAttestationParser.formatOpenSshNistP256(kp.public as ECPublicKey, "atlas@pixel")
        assertTrue(line.startsWith("ecdsa-sha2-nistp256 AAAA"))
        assertTrue(line.endsWith(" atlas@pixel"))
    }

    @Test
    fun osVersionAndPatchLevelFormatCleanly() {
        assertEquals("Android 17.0.0", TitanAttestationParser.formatOsVersion(170000))
        assertEquals("2026-11", TitanAttestationParser.formatPatchLevel(202611))
        assertEquals("2026-11-05", TitanAttestationParser.formatPatchLevel(20261105))
    }

    @Test
    fun deepKeyDescriptionParserExtractsChallengeVbmetaHashModuleHashOriginRollbackAndAppId() {
        val nonce = ByteArray(32) { (it + 1).toByte() }
        val bootKey = ByteArray(32) { 0xAA.toByte() }
        val vbmetaHash = ByteArray(32) { 0x55.toByte() }
        val moduleHash = ByteArray(32) { 0x33.toByte() }
        val signerDigest = ByteArray(32) { 0x77.toByte() }

        val appIdDer = derSeq(
            derSet(derSeq(derOctet("dev.paulinotech.atlas".toByteArray()), derInt(3))),
            derSet(derOctet(signerDigest))
        )
        val swList = derSeq(
            derCtxExplicit(709, derOctet(appIdDer))
        )
        val rootOfTrust = derSeq(
            derOctet(bootKey),
            derBool(true),
            derEnum(0), // VERIFIED (GREEN)
            derOctet(vbmetaHash)
        )
        val teeList = derSeq(
            derCtxExplicit(303, derTlv(0x05, ByteArray(0))), // rollbackResistance NULL
            derCtxExplicit(702, derInt(0)),                  // GENERATED
            derCtxExplicit(704, rootOfTrust),
            derCtxExplicit(705, derInt(170000)),
            derCtxExplicit(706, derInt(202611)),
            derCtxExplicit(718, derInt(20261105)),
            derCtxExplicit(719, derInt(20261105)),
            derCtxExplicit(724, derOctet(moduleHash))
        )
        val keyDesc = derSeq(
            derInt(400), // Attestation v400 (KeyMint 4.0)
            derEnum(2),  // StrongBox
            derInt(400), // KeyMint 4.0
            derEnum(2),  // StrongBox
            derOctet(nonce),
            derOctet(ByteArray(0)),
            swList,
            teeList
        )

        val parsed = TitanAttestationParser.parseKeyDescriptionDer(keyDesc, expectedChallenge = nonce)
        assertNotNull(parsed)
        parsed!!
        assertEquals(true, parsed.challengeMatched)
        assertEquals(true, parsed.bootloaderLocked)
        assertEquals("VERIFIED (GREEN)", parsed.verifiedBootState)
        assertEquals("GENERATED (0)", parsed.keyOrigin)
        assertTrue(parsed.rollbackResistant)
        assertEquals("aa".repeat(32), parsed.verifiedBootKeySha256)
        assertEquals("55".repeat(32), parsed.verifiedBootHashSha256)
        assertEquals("33".repeat(32), parsed.moduleHashSha256)
        assertEquals(listOf("dev.paulinotech.atlas"), parsed.attestedPackages)
        assertEquals(listOf("77".repeat(32)), parsed.attestedSignerDigests)

        // Wrong challenge must fail challenge echo verification!
        val wrongNonce = ByteArray(32) { 0xFF.toByte() }
        val mismatched = TitanAttestationParser.parseKeyDescriptionDer(keyDesc, expectedChallenge = wrongNonce)!!
        assertEquals(false, mismatched.challengeMatched)

        // Full 11-point evaluation with matching TOFU pin + valid chain + dual enclave agreement must score A+ (100)
        val chainOk = X509ChainVerifyResult(
            certCount = 4,
            signaturesValid = true,
            validityWindowsOk = true,
            rootSelfSignedValid = true,
            rootCertSha256 = "99".repeat(32),
            rootProvisioningKind = "ECDSA P-384 (Modern RKP / StrongBox Root)"
        )
        val pinned = AttestationTofuBaseline(
            pinnedAtMs = 1000L,
            verifiedBootKeySha256 = "aa".repeat(32),
            verifiedBootHashSha256 = "55".repeat(32),
            rootCertSha256 = "99".repeat(32),
            osPatchLevel = "2026-11",
            bootPatchLevel = "2026-11-05",
            vendorPatchLevel = "2026-11-05",
            moduleHashSha256 = "33".repeat(32)
        )
        val eval = TitanAttestationParser.evaluateDeepAttestation(
            parsed = parsed,
            expectedPackage = "dev.paulinotech.atlas",
            expectedSignerSha256Lower = "77".repeat(32),
            buildSecurityPatch = "2026-11-05",
            chainResult = chainOk,
            dualEnclaveAgreed = true,
            dualEnclaveNote = "StrongBox & TEE agree",
            pinnedBaseline = pinned
        )
        assertEquals(100, eval.score)
        assertEquals("A+", eval.grade)
        assertEquals(11, eval.checks.size)
        assertTrue(eval.checks.all { it.severity == AuditSeverity.PASS })
    }

    @Test
    fun tofuBaselineDetectsOsUpdatesAndCriticalTamperDrift() {
        val base = AttestationTofuBaseline(
            pinnedAtMs = 1L,
            verifiedBootKeySha256 = "aa".repeat(32),
            verifiedBootHashSha256 = "55".repeat(32),
            rootCertSha256 = "99".repeat(32),
            osPatchLevel = "2026-11",
            bootPatchLevel = "2026-11-05",
            vendorPatchLevel = "2026-11-05",
            moduleHashSha256 = "33".repeat(32)
        )
        val chainOk = X509ChainVerifyResult(rootCertSha256 = "99".repeat(32))
        val otaUpdate = ParsedTitanAttestation(
            bootloaderLocked = true,
            verifiedBootStateCode = 0,
            verifiedBootState = "VERIFIED (GREEN)",
            verifiedBootKeySha256 = "aa".repeat(32),
            verifiedBootHashSha256 = "66".repeat(32), // new vbmeta after OTA
            osPatchLevel = "2026-12",
            bootPatchLevel = "2026-12-05",
            vendorPatchLevel = "2026-12-05",
            moduleHashSha256 = "33".repeat(32),
            chainResult = chainOk
        )
        val (otaStatus, _) = TitanAttestationParser.compareToTofuBaseline(otaUpdate, base)
        assertTrue("Expected OS update notice, got $otaStatus", otaStatus.contains("UPDATE"))

        // Changed Verified Boot Key MUST trigger CRITICAL DRIFT / TAMPER!
        val tampered = otaUpdate.copy(verifiedBootKeySha256 = "bb".repeat(32))
        val (tamperStatus, _) = TitanAttestationParser.compareToTofuBaseline(tampered, base)
        assertTrue("Changed boot key must flag CRITICAL tamper, got $tamperStatus", tamperStatus.contains("CRITICAL"))

        // Patch-level rollback MUST trigger CRITICAL DRIFT / TAMPER!
        val rollback = otaUpdate.copy(osPatchLevel = "2026-09", bootPatchLevel = "2026-09-05")
        val (rbStatus, _) = TitanAttestationParser.compareToTofuBaseline(rollback, base)
        assertTrue("Patch rollback must flag CRITICAL tamper, got $rbStatus", rbStatus.contains("CRITICAL"))
        assertFalse(rbStatus.contains("MATCHED"))
    }

    @Test
    fun mvtInspiredSandboxedTriageDetectsInjectedLibsTamperedSettingsAndScopesHonesty() {
        val cleanMaps = "70000000-70010000 r-xp 00000000 00:00 0 /system/lib64/libc.so\n70020000-70030000 r-xp 00000000 00:00 0 /data/app/dev.paulinotech.atlas/lib/arm64/libsqlcipher.so\n"
        assertTrue(TitanAttestationParser.scanProcMapsForInjectedLibs(cleanMaps).isEmpty())

        val dirtyMaps = cleanMaps + "70040000-70050000 r-xp 00000000 00:00 0 /data/local/tmp/re.frida.server/frida-agent-64.so\n"
        val hits = TitanAttestationParser.scanProcMapsForInjectedLibs(dirtyMaps)
        assertEquals(1, hits.size)
        assertTrue(hits.first().contains("frida-agent"))

        val cleanTriage = MvtSandboxedTriage(
            packageVerifierEnabled = true,
            adbEnabled = false,
            adbWifiEnabled = false,
            defaultInputMethod = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME",
            buildTags = "release-keys"
        )
        val baseParsed = ParsedTitanAttestation(
            attestationVersion = 400,
            attestationSecurityLevelCode = 2,
            keyMintVersion = 400,
            keyMintSecurityLevelCode = 2,
            challengeMatched = true,
            bootloaderLocked = true,
            verifiedBootStateCode = 0,
            verifiedBootState = "VERIFIED (GREEN)",
            verifiedBootKeySha256 = "aa".repeat(32),
            verifiedBootHashSha256 = "55".repeat(32),
            osPatchLevel = "2026-11",
            bootPatchLevel = "2026-11-05",
            vendorPatchLevel = "2026-11-05",
            keyOriginCode = 0,
            moduleHashSha256 = "33".repeat(32),
            attestedPackages = listOf("dev.paulinotech.atlas"),
            attestedSignerDigests = listOf("77".repeat(32))
        )
        val chainOk = X509ChainVerifyResult(certCount = 4, signaturesValid = true, validityWindowsOk = true, rootSelfSignedValid = true, rootCertSha256 = "99".repeat(32))
        val evalClean = TitanAttestationParser.evaluateDeepAttestation(
            parsed = baseParsed,
            expectedPackage = "dev.paulinotech.atlas",
            expectedSignerSha256Lower = "77".repeat(32),
            buildSecurityPatch = "2026-11-05",
            chainResult = chainOk,
            dualEnclaveAgreed = true,
            dualEnclaveNote = "Agree",
            pinnedBaseline = null,
            mvtTriage = cleanTriage
        )
        assertEquals("Expected all 14 checks (11 hardware + 3 MVT-inspired)", 14, evalClean.checks.size)
        assertEquals(AuditSeverity.PASS, evalClean.checks[11].severity)
        assertEquals(AuditSeverity.PASS, evalClean.checks[12].severity)
        assertEquals(AuditSeverity.PASS, evalClean.checks[13].severity)

        val tamperedTriage = MvtSandboxedTriage(
            packageVerifierEnabled = false,
            globalHttpProxy = "10.0.0.9:8080",
            enabledAccessibilityServices = listOf("com.suspicious.spy/.KeyService"),
            suspiciousMappedLibs = hits,
            buildTags = "release-keys"
        )
        val evalDirty = TitanAttestationParser.evaluateDeepAttestation(
            parsed = baseParsed,
            expectedPackage = "dev.paulinotech.atlas",
            expectedSignerSha256Lower = "77".repeat(32),
            buildSecurityPatch = "2026-11-05",
            chainResult = chainOk,
            dualEnclaveAgreed = true,
            dualEnclaveNote = "Agree",
            pinnedBaseline = null,
            mvtTriage = tamperedTriage
        )
        assertEquals(AuditSeverity.WARNING, evalDirty.checks[11].severity)
        assertEquals(AuditSeverity.NOTICE, evalDirty.checks[12].severity)
        assertEquals(AuditSeverity.WARNING, evalDirty.checks[13].severity)

        val bundle = TitanAttestationParser.formatPortableVerifierBundle(ByteArray(32), ByteArray(64), emptyList(), evalDirty)
        assertTrue(bundle.contains("MVT-INSPIRED SANDBOXED TRIAGE JSON"))
        assertTrue(bundle.contains("scope_limitations"))
        assertTrue(bundle.contains("com.suspicious.spy/.KeyService"))

        // Android 17+ partial sandbox visibility: null Settings.Global flags must NEVER falsely claim "ADB off" or "APK verifier ON"
        val partialTriage = MvtSandboxedTriage(
            packageVerifierEnabled = null,
            adbEnabled = null,
            adbWifiEnabled = null,
            defaultInputMethod = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME",
            buildTags = "release-keys"
        )
        val evalPartial = TitanAttestationParser.evaluateDeepAttestation(
            parsed = baseParsed,
            expectedPackage = "dev.paulinotech.atlas",
            expectedSignerSha256Lower = "77".repeat(32),
            buildSecurityPatch = "2026-11-05",
            chainResult = chainOk,
            dualEnclaveAgreed = true,
            dualEnclaveNote = "Agree",
            pinnedBaseline = null,
            mvtTriage = partialTriage
        )
        assertEquals(AuditSeverity.NOTICE, evalPartial.checks[11].severity)
        assertFalse("Must never claim 'ADB off' when OS sandbox hides ADB flags", evalPartial.checks[11].detail.contains("ADB off"))
        assertFalse("Must never claim 'APK verifier ON' when setting is null", evalPartial.checks[11].detail.contains("APK verifier ON"))
    }
}

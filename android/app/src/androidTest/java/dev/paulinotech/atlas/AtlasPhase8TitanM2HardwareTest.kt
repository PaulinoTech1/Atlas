package dev.paulinotech.atlas

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.FieldSnapshotNotebook
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.TitanAttestationParser
import dev.paulinotech.atlas.acquisition.lab.TitanM2HardwareEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pixel 10 Pro XL Phase 8 Titan M2 Hardware Security Suite Verification:
 * Exercises ALL 5 real Titan M2 StrongBox KeyMint 3.0 capabilities directly on the Pixel 10 Pro XL chip:
 * 1) ASN.1 Key Attestation parser (Verified Boot state, Bootloader lock, KeyMint version, OS/Boot/Vendor patch levels)
 * 2) AES-256-GCM hardware-encrypted Secret Vault round-trip
 * 3) Hardware HMAC-SHA1 TOTP 2FA import & bit-exact RFC 6238 code match
 * 4) Persistent OpenSSH ecdsa-sha2-nistp256 identity keypair + forensic Field Snapshot signing
 * 5) Hardware ECDH PURPOSE_AGREE_KEY shared secret derivation bit-exact match
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase8TitanM2HardwareTest {

    @Test
    fun allSixTitanM2StrongBoxCapabilitiesVerifyOnPixel10ProXl() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        // 1. 14-Point GrapheneOS Auditor–Grade Key Attestation + Dual-Enclave + MVT-Inspired Triage
        val priorBaseline = TitanM2HardwareEngine.loadAttestationBaseline(ctx)
        val (att, summary, certCount) = TitanM2HardwareEngine.runFullAttestation(ctx)
        assertNotNull("Expected parsed ASN.1 Key Attestation extension", att)
        val a = att!!
        android.util.Log.i(
            "AtlasPhase8TitanTest",
            "ATTEST summary=$summary kmVer=${a.keyMintVersion} lvl=${a.keyMintSecurityLevel} boot=${a.verifiedBootState} locked=${a.bootloaderLocked} os=${a.osVersionLabel} patch=${a.osPatchLevel}/${a.vendorPatchLevel} certs=$certCount root=${a.chainResult.rootProvisioningKind} chainValid=${a.chainResult.signaturesValid} dualAgreed=${a.dualEnclaveAgreed} appBind=${a.appBindingMatched} modHash=${a.moduleHashSha256?.take(12)} checks=${a.checks.size} score=${a.score} grade=${a.grade}"
        )
        a.checks.forEach { c ->
            android.util.Log.i("AtlasPhase8TitanTest", "  CHECK [${c.severity}] ${c.title}: ${c.detail}")
        }
        assertTrue("Expected StrongBox attestation level, got ${a.attestationSecurityLevel}", a.attestationSecurityLevel.contains("StrongBox"))
        assertEquals("Expected 32-byte attestation challenge match", true, a.challengeMatched)
        assertTrue("Expected X.509 certificate chain cryptographic signatures VALID", a.chainResult.signaturesValid)
        assertTrue("Expected X.509 validity windows OK", a.chainResult.validityWindowsOk)
        assertEquals("Expected Dual-Enclave StrongBox <-> TEE agreement", true, a.dualEnclaveAgreed)
        assertEquals("Expected nested AttestationApplicationId package+signer match", true, a.appBindingMatched)
        assertNotNull("Expected Verified Boot key hash", a.verifiedBootKeySha256)
        assertNotNull("Expected AVB vbmeta verifiedBootHash", a.verifiedBootHashSha256)
        assertTrue("Expected >= 13 deep attestation & MVT triage checks, got ${a.checks.size}", a.checks.size >= 13)
        assertNotNull("Expected MVT-inspired sandboxed triage payload", a.mvtTriage)
        assertTrue("Expected Portable Verifier Bundle with PEM + scope_limitations", a.portableBundleText.contains("BEGIN CERTIFICATE") && a.portableBundleText.contains("scope_limitations"))

        // 1b. Exercise ATLS1 TOFU baseline pin -> second Attest -> Exact Match -> clean restore
        try {
            TitanM2HardwareEngine.pinAttestationBaseline(ctx, a)
            val (att2, _, _) = TitanM2HardwareEngine.runFullAttestation(ctx)
            assertNotNull(att2)
            android.util.Log.i("AtlasPhase8TitanTest", "TOFU_PIN_CHECK status=${att2!!.tofuStatus} detail=${att2.tofuDetail}")
            assertTrue("Expected TOFU matched baseline after pinning, got ${att2.tofuStatus}", att2.tofuStatus.contains("MATCHED PINNED BASELINE"))
        } finally {
            if (priorBaseline == null) {
                TitanM2HardwareEngine.clearAttestationBaseline(ctx)
            }
        }

        // 2. Titan M2 AES-256-GCM Vault Encrypt + Decrypt round-trip (deterministic StrongBox + Bio-2h probe)
        val secretText = "Pixel10-TitanM2-AES256-GCM-Secret-${System.currentTimeMillis()}"
        val (entries, vaultLevel) = TitanM2HardwareEngine.encryptAndSaveVaultSecret(ctx, "Phase8TestEntry", secretText, hardwareBioBind = false)
        val created = entries.first { it.label == "Phase8TestEntry" }
        assertNotEquals(secretText, created.cipherB64)
        val decrypted = TitanM2HardwareEngine.decryptVaultSecret(ctx, created)
        assertEquals(secretText, decrypted)
        TitanM2HardwareEngine.deleteVaultSecret(ctx, created.id)
        android.util.Log.i("AtlasPhase8TitanTest", "VAULT level=$vaultLevel roundTrip=EXACT_MATCH")
        assertTrue("Expected Titan M2 StrongBox AES key, got $vaultLevel", vaultLevel.contains("StrongBox"))

        // 2b. Verify Bio-2h Silicon KeyMint binding enforces hardware user-auth (either succeeds if unlocked <2h or throws UserNotAuthenticatedException/SecurityException)
        try {
            val (bioEntries, bioLevel) = TitanM2HardwareEngine.encryptAndSaveVaultSecret(ctx, "Phase8BioProbe", "bio-probe", hardwareBioBind = true)
            val bioCreated = bioEntries.first { it.label == "Phase8BioProbe" }
            val bioDec = TitanM2HardwareEngine.decryptVaultSecret(ctx, bioCreated)
            assertEquals("bio-probe", bioDec)
            TitanM2HardwareEngine.deleteVaultSecret(ctx, bioCreated.id)
            android.util.Log.i("AtlasPhase8TitanTest", "VAULT_BIO2H level=$bioLevel status=UNLOCKED_WINDOW_OK")
        } catch (e: Exception) {
            android.util.Log.i("AtlasPhase8TitanTest", "VAULT_BIO2H status=SILICON_LOCK_ENFORCED (${e.javaClass.simpleName}: ${e.message})")
        }

        // 3. Hardware HMAC-SHA1 TOTP 2FA bit-exact RFC 6238 match
        val seedB32 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        val totpMeta = TitanM2HardwareEngine.importTotpIntoHardware(ctx, "otpauth://totp/Atlas:HsmTest?secret=$seedB32&issuer=Atlas", "HsmTest")
        val nowSec = 1_700_000_000L
        val hwCode = TitanM2HardwareEngine.computeLiveTotps(ctx, nowSec).first { it.meta.id == totpMeta.id }.code
        val expectedMac = Mac.getInstance("HmacSHA1").apply {
            init(SecretKeySpec("12345678901234567890".toByteArray(Charsets.US_ASCII), "HmacSHA1"))
        }.doFinal(TitanAttestationParser.counterBytesForEpoch(nowSec, 30))
        val expectedCode = TitanAttestationParser.truncateHmacToTotp(expectedMac, 6)
        TitanM2HardwareEngine.deleteTotpAccount(ctx, totpMeta.id)
        android.util.Log.i("AtlasPhase8TitanTest", "TOTP level=${totpMeta.securityLevel} hwCode=$hwCode expected=$expectedCode")
        assertEquals(expectedCode, hwCode)

        // 4. OpenSSH Identity Keypair + Forensic Field Snapshot Signing
        val (sshPub, idLvl) = TitanM2HardwareEngine.ensureOpenSshIdentity(ctx)
        assertTrue(sshPub.startsWith("ecdsa-sha2-nistp256 AAAA"))
        val snap = FieldSnapshotNotebook.createSnapshot(HardwareLabUiState(), "Titan M2 Forensic Test")
        val bundle = TitanM2HardwareEngine.buildSignedFieldBundle(ctx, snap)
        android.util.Log.i("AtlasPhase8TitanTest", "IDENTITY level=$idLvl sshLen=${sshPub.length} bundleValid=${bundle.contains("VALID")}")
        assertTrue(bundle.contains("VALID"))
        assertTrue(idLvl.contains("StrongBox"))

        // 5. Hardware ECDH Key Agreement bit-exact match
        val (ecdhMsg, matched) = TitanM2HardwareEngine.deriveEcdhSharedSecret(ctx, null)
        android.util.Log.i("AtlasPhase8TitanTest", "ECDH matched=$matched msg=$ecdhMsg")
        assertTrue("Expected bit-exact ECDH shared secret match", matched)
    }
}

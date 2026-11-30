package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.Immutable
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID

@Immutable
data class TitanStrongBoxUiState(
    val strongBoxAvailable: Boolean = false,
    val busy: Boolean = false,
    val attestationSummary: String = "Tap 'Run Titan M2 HSM Test' to generate, sign & verify an EC P-256 key inside Pixel's StrongBox chip.",
    val securityLevelLabel: String = "Untested",
    val signLatencyMs: Float? = null,
    val certChainSummary: String = "",
    val generatedSecret: String = "",
    val hashInput: String = "Atlas-Pixel-10",
    val sha256Hex: String = "",
    val sha512Hex: String = "",
    val base64Encoded: String = "",
    val error: String? = null
)

/**
 * Pixel Titan M2 StrongBox HSM Self-Test, Hardware-Seeded Secret Generator & Offline Crypto/Hash Utility.
 * Zero permissions required; ephemeral test alias is deleted after verification to keep keystore clean.
 */
object TitanStrongBoxTools {
    private const val TEST_ALIAS = "atlas_titan_m2_self_test_ec256"

    fun initialState(context: Context): TitanStrongBoxUiState {
        val hasSb = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        val initHashes = computeDigests("Atlas-Pixel-10")
        return TitanStrongBoxUiState(
            strongBoxAvailable = hasSb,
            sha256Hex = initHashes.first,
            sha512Hex = initHashes.second,
            base64Encoded = initHashes.third
        )
    }

    /** Generates an EC P-256 key directly inside Pixel's Titan M2 StrongBox, signs a random challenge, verifies it, and reports hardware timing & cert chain. */
    fun runTitanM2SelfTest(context: Context): TitanStrongBoxUiState {
        val base = initialState(context)
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(TEST_ALIAS)) ks.deleteEntry(TEST_ALIAS)

            val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                TEST_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setAttestationChallenge(challenge)
                .setIsStrongBoxBacked(base.strongBoxAvailable)
                .build()

            val tGen0 = SystemClock.elapsedRealtimeNanos()
            kpg.initialize(spec)
            val pair = kpg.generateKeyPair()
            val genMs = (SystemClock.elapsedRealtimeNanos() - tGen0) / 1_000_000f

            // Verify hardware security level via KeyInfo
            val kf = KeyFactory.getInstance(pair.private.algorithm, "AndroidKeyStore")
            val info = kf.getKeySpec(pair.private, KeyInfo::class.java)
            val secLevel = when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> "TITAN M2 STRONGBOX (Hardware HSM)"
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE Hardware Keystore"
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> "Software"
                else -> "Hardware (${info.securityLevel})"
            }

            // Sign & verify 32-byte random challenge inside Titan M2
            val tSign0 = SystemClock.elapsedRealtimeNanos()
            val signer = Signature.getInstance("SHA256withECDSA").apply {
                initSign(pair.private)
                update(challenge)
            }
            val sigBytes = signer.sign()
            val signMs = (SystemClock.elapsedRealtimeNanos() - tSign0) / 1_000_000f

            val verified = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(pair.public)
                update(challenge)
            }.verify(sigBytes)

            val chain = ks.getCertificateChain(TEST_ALIAS)?.filterIsInstance<X509Certificate>().orEmpty()
            val rootSubject = chain.lastOrNull()?.subjectX500Principal?.name?.take(80) ?: "Unavailable"
            val chainSummary = "${chain.size} X.509 attestation certs · Root: $rootSubject"

            // Clean up ephemeral test key
            ks.deleteEntry(TEST_ALIAS)

            base.copy(
                busy = false,
                securityLevelLabel = secLevel,
                signLatencyMs = signMs,
                certChainSummary = chainSummary,
                attestationSummary = "EC P-256 KeyGen ${"%.1f".format(genMs)} ms · ECDSA Sign ${"%.1f".format(signMs)} ms · Signature Verify: ${if (verified) "VALID ✓" else "FAILED"}",
                error = null
            )
        } catch (err: Exception) {
            base.copy(busy = false, error = "StrongBox test error: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    fun generateSecret(mode: String): String {
        val rng = SecureRandom()
        return when (mode) {
            "HEX256" -> ByteArray(32).also { rng.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            "UUID" -> UUID.randomUUID().toString()
            else -> {
                val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#%^&*-_=+"
                CharArray(24) { alphabet[rng.nextInt(alphabet.length)] }.concatToString()
            }
        }
    }

    fun computeDigests(input: String): Triple<String, String, String> {
        val bytes = input.toByteArray(Charsets.UTF_8)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val sha512 = MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }
        val b64 = try {
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (_: Exception) {
            java.util.Base64.getEncoder().encodeToString(bytes)
        }
        return Triple(sha256, sha512, b64)
    }
}

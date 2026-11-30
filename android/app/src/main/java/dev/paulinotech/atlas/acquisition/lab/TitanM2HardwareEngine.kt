package dev.paulinotech.atlas.acquisition.lab

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.security.keystore.UserNotAuthenticatedException
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.TitanFileEnvelope
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Immutable
data class VaultEntryMeta(
    val id: String,
    val label: String,
    val ivB64: String,
    val cipherB64: String,
    val createdAtMs: Long,
    val securityLevel: String
)

@Immutable
data class TotpAccountMeta(
    val id: String,
    val alias: String,
    val label: String,
    val issuer: String,
    val digits: Int,
    val periodSec: Int,
    val securityLevel: String
)

@Immutable
data class LiveTotpCode(
    val meta: TotpAccountMeta,
    val code: String,
    val secondsRemaining: Int
)

@Immutable
data class TitanSuiteUiState(
    val strongBoxAvailable: Boolean = false,
    val busy: Boolean = false,
    // 1. Verified Boot & ASN.1 Hardware Attestation (Local Diagnostic)
    val attestation: ParsedTitanAttestation? = null,
    val attestationSummary: String = "Local Hardware Diagnostic: tap 'Run Deep Attestation' to inspect Verified Boot, Bootloader Lock & KeyMint patch levels. Export the Portable Bundle for independent off-device trust verification.",
    val certChainCount: Int = 0,
    // 2. AES-256-GCM Hardware-Encrypted Secret Vault
    val vaultKeyLevel: String = "Ready",
    val hardwareBioBindEnabled: Boolean = true,
    val vaultEntries: List<VaultEntryMeta> = emptyList(),
    val revealedVaultId: String? = null,
    val revealedPlaintext: String? = null,
    // 3. Hardware TOTP / 2FA Authenticator
    val totpCodes: List<LiveTotpCode> = emptyList(),
    // 4. OpenSSH Identity Keypair & Forensic Signer
    val openSshPublicKey: String = "",
    val identityKeyLevel: String = "Not initialized",
    val signedMessageResult: String = "",
    val signedFieldReportBundle: String = "",
    // 5. Hardware ECDH Key Agreement
    val ecdhPublicKeyB64: String = "",
    val ecdhKeyLevel: String = "Not initialized",
    val ecdhResult: String = "",
    val error: String? = null
)

/**
 * Complete Pixel Titan M2 StrongBox KeyMint 3.0 Hardware Security Engine:
 * 1) Verified Boot & Hardware Attestation ASN.1 Inspector
 * 2) AES-256-GCM Hardware-Encrypted Secret Vault (ciphertext-only on disk)
 * 3) Hardware HMAC-SHA1 TOTP / 2FA Authenticator (secret locked inside Titan M2 / TEE, never on disk)
 * 4) Persistent OpenSSH ecdsa-sha2-nistp256 Identity Keypair + Forensic Snapshot Signer
 * 5) Hardware ECDH Key Agreement (PURPOSE_AGREE_KEY)
 */
object TitanM2HardwareEngine {
    private const val KS_PROVIDER = "AndroidKeyStore"
    private const val ATTEST_ALIAS = "atlas_titan_m2_attest_ephemeral"
    private const val ATTEST_TEE_ALIAS = "atlas_titan_tee_crosscheck_ephemeral"
    private const val VAULT_AES_ALIAS = "atlas_titan_m2_vault_aes256"
    private const val VAULT_BIO_AES_ALIAS = "atlas_titan_m2_vault_bio2h_aes256"
    private const val VAULT_BIO_V2_AES_ALIAS = "atlas_titan_m2_vault_bio2h_v2_aes256"
    private const val IDENTITY_EC_ALIAS = "atlas_titan_m2_identity_ec256"
    private const val ECDH_EC_ALIAS = "atlas_titan_m2_ecdh_p256"
    private const val BIO_KEY_AUTH_WINDOW_SECONDS = 7_200 // 2-hour hardware KeyMint authentication validity

    private fun isDeviceLockConfigured(ctx: Context): Boolean = try {
        ctx.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    } catch (_: Exception) { false }

    internal fun requireSecureDeviceLock(ctx: Context, deviceSecure: Boolean = isDeviceLockConfigured(ctx)) {
        if (!deviceSecure) throw SecurityException("Set a secure device screen lock before using the Atlas vault.")
    }

    private fun hasStrongBox(ctx: Context): Boolean =
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    private fun vaultFile(ctx: Context) = File(ctx.applicationContext.filesDir, "atlas_titan_vault.tsv")
    private fun totpFile(ctx: Context) = File(ctx.applicationContext.filesDir, "atlas_titan_totp.tsv")
    private fun tofuBaselineFile(ctx: Context) = File(ctx.applicationContext.filesDir, "atlas_attest_tofu.atls1")

    fun loadInitialState(ctx: Context): TitanSuiteUiState {
        val sb = hasStrongBox(ctx)
        val entries = loadVaultMeta(ctx)
        val totps = computeLiveTotps(ctx)
        val (sshPub, idLvl) = inspectExistingIdentity(ctx)
        val (ecdhPub, ecdhLvl) = inspectExistingEcdh(ctx)
        return TitanSuiteUiState(
            strongBoxAvailable = sb,
            vaultEntries = entries,
            totpCodes = totps,
            openSshPublicKey = sshPub,
            identityKeyLevel = idLvl,
            ecdhPublicKeyB64 = ecdhPub,
            ecdhKeyLevel = ecdhLvl
        )
    }

    // --- 1. GrapheneOS Auditor–Grade Deep Hardware Attestation & Dual-Enclave Cross-Check ---
    fun runFullAttestation(ctx: Context): Triple<ParsedTitanAttestation?, String, Int> {
        val sb = hasStrongBox(ctx)
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        if (ks.containsAlias(ATTEST_ALIAS)) ks.deleteEntry(ATTEST_ALIAS)

        val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KS_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(ATTEST_ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)
            .setIsStrongBoxBacked(sb)
            .build()

        val t0 = SystemClock.elapsedRealtimeNanos()
        kpg.initialize(spec)
        val pair = kpg.generateKeyPair()
        val genMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f

        val tSign0 = SystemClock.elapsedRealtimeNanos()
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private)
            update(challenge)
        }.sign()
        val signMs = (SystemClock.elapsedRealtimeNanos() - tSign0) / 1_000_000f
        val valid = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(pair.public)
            update(challenge)
        }.verify(sig)

        val chain = ks.getCertificateChain(ATTEST_ALIAS)?.filterIsInstance<X509Certificate>().orEmpty()
        ks.deleteEntry(ATTEST_ALIAS)

        val chainResult = TitanAttestationParser.verifyX509Chain(chain)
        val rawParsed = chain.firstOrNull()?.let { TitanAttestationParser.parseFromCertificate(it, expectedChallenge = challenge) }

        // Dual-Enclave Cross-Check: when StrongBox is present, run a secondary SoC TEE attestation
        // and verify BOTH independent enclaves agree on Verified Boot State, Lock State & Verified Boot Key!
        var dualAgreed: Boolean? = null
        var dualNote: String? = null
        if (sb && rawParsed != null) {
            try {
                if (ks.containsAlias(ATTEST_TEE_ALIAS)) ks.deleteEntry(ATTEST_TEE_ALIAS)
                val teeSpec = KeyGenParameterSpec.Builder(ATTEST_TEE_ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(challenge)
                    .setIsStrongBoxBacked(false)
                    .build()
                kpg.initialize(teeSpec)
                kpg.generateKeyPair()
                val teeChain = ks.getCertificateChain(ATTEST_TEE_ALIAS)?.filterIsInstance<X509Certificate>().orEmpty()
                ks.deleteEntry(ATTEST_TEE_ALIAS)
                val teeParsed = teeChain.firstOrNull()?.let { TitanAttestationParser.parseFromCertificate(it, expectedChallenge = challenge) }
                if (teeParsed != null) {
                    val agreeLock = rawParsed.bootloaderLocked == teeParsed.bootloaderLocked
                    val agreeState = rawParsed.verifiedBootStateCode == teeParsed.verifiedBootStateCode
                    val agreeKey = rawParsed.verifiedBootKeySha256.equals(teeParsed.verifiedBootKeySha256, ignoreCase = true)
                    dualAgreed = agreeLock && agreeState && agreeKey
                    dualNote = if (dualAgreed == true) {
                        "Discrete Titan M2 StrongBox (KM v${rawParsed.keyMintVersion}) & SoC TEE (KM v${teeParsed.keyMintVersion}) independently agree on Boot Key, Lock & State."
                    } else {
                        "DISAGREEMENT: StrongBox(locked=${rawParsed.bootloaderLocked}, state=${rawParsed.verifiedBootState}) vs TEE(locked=${teeParsed.bootloaderLocked}, state=${teeParsed.verifiedBootState})"
                    }
                }
            } catch (e: Exception) {
                dualAgreed = null
                dualNote = "Secondary TEE cross-check skipped: ${e.javaClass.simpleName}"
            } finally {
                try { if (ks.containsAlias(ATTEST_TEE_ALIAS)) ks.deleteEntry(ATTEST_TEE_ALIAS) } catch (_: Exception) {}
            }
        }

        val apkSignerLower = readOwnApkSigningDigestLower(ctx)
        val pinned = loadAttestationBaseline(ctx)
        val mvtTriage = collectMvtSandboxedTriage(ctx)

        val evaluated = rawParsed?.let { p ->
            val preBundle = TitanAttestationParser.evaluateDeepAttestation(
                parsed = p,
                expectedPackage = ctx.packageName,
                expectedSignerSha256Lower = apkSignerLower,
                buildSecurityPatch = Build.VERSION.SECURITY_PATCH,
                chainResult = chainResult,
                dualEnclaveAgreed = dualAgreed,
                dualEnclaveNote = dualNote,
                pinnedBaseline = pinned,
                mvtTriage = mvtTriage
            )
            val bundle = TitanAttestationParser.formatPortableVerifierBundle(challenge, sig, chain, preBundle)
            preBundle.copy(portableBundleText = bundle)
        }

        val gradeStr = evaluated?.let { "Grade ${it.grade} (${it.score}/100)" } ?: "Unparsed"
        dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
            "TITAN_DEEP_ATTEST",
            "$gradeStr · ${evaluated?.verifiedBootState ?: "?"} · Chain=${chainResult.signaturesValid} · TOFU=${evaluated?.tofuStatus ?: "—"}"
        )
        val summary = "Local Diagnostic · $gradeStr · KeyGen ${"%.1f".format(genMs)} ms · Sign ${"%.1f".format(signMs)} ms · Sig ${if (valid) "VALID ✓" else "FAIL"} · ${chain.size} X.509 certs"
        return Triple(evaluated, summary, chain.size)
    }

    fun loadAttestationBaseline(ctx: Context): AttestationTofuBaseline? {
        val raw = TitanFileEnvelope.readTextWithLegacyMigration(ctx, tofuBaselineFile(ctx)) ?: return null
        val p = raw.trimEnd('\r', '\n').split("\t")
        if (p.size < 8) return null
        return AttestationTofuBaseline(
            pinnedAtMs = p[0].toLongOrNull() ?: 0L,
            verifiedBootKeySha256 = p[1],
            verifiedBootHashSha256 = p[2],
            rootCertSha256 = p[3],
            osPatchLevel = p[4],
            bootPatchLevel = p[5],
            vendorPatchLevel = p[6],
            moduleHashSha256 = p[7]
        )
    }

    fun pinAttestationBaseline(ctx: Context, att: ParsedTitanAttestation): AttestationTofuBaseline {
        val base = AttestationTofuBaseline(
            pinnedAtMs = System.currentTimeMillis(),
            verifiedBootKeySha256 = att.verifiedBootKeySha256.orEmpty(),
            verifiedBootHashSha256 = att.verifiedBootHashSha256.orEmpty(),
            rootCertSha256 = att.chainResult.rootCertSha256.orEmpty(),
            osPatchLevel = att.osPatchLevel.orEmpty(),
            bootPatchLevel = att.bootPatchLevel.orEmpty(),
            vendorPatchLevel = att.vendorPatchLevel.orEmpty(),
            moduleHashSha256 = att.moduleHashSha256.orEmpty()
        )
        val encoded = listOf(
            base.pinnedAtMs.toString(),
            base.verifiedBootKeySha256,
            base.verifiedBootHashSha256,
            base.rootCertSha256,
            base.osPatchLevel,
            base.bootPatchLevel,
            base.vendorPatchLevel,
            base.moduleHashSha256
        ).joinToString("\t")
        TitanFileEnvelope.writeEncryptedText(ctx, tofuBaselineFile(ctx), encoded)
        dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record("ATTEST_TOFU_PINNED", "Pinned Verified Boot Key & vbmeta baseline in ATLS1")
        return base
    }

    fun clearAttestationBaseline(ctx: Context) {
        AtlasSecurityGuards.secureDeleteFile(tofuBaselineFile(ctx))
        dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record("ATTEST_TOFU_CLEARED", "Cleared pinned TOFU attestation baseline")
    }

    /**
     * Collects MVT-inspired OS settings, accessibility/admin surface, and user-space hygiene signals
     * strictly within Android's unrooted app sandbox (zero extra permissions).
     */
    fun collectMvtSandboxedTriage(ctx: Context): MvtSandboxedTriage {
        val cr = ctx.applicationContext.contentResolver
        fun globalInt(key: String): Int? = try { Settings.Global.getInt(cr, key) } catch (_: Exception) { null }
        fun globalStr(key: String): String? = try { Settings.Global.getString(cr, key)?.takeIf { it.isNotBlank() && it != ":0" } } catch (_: Exception) { null }
        fun secureStr(key: String): String? = try { Settings.Secure.getString(cr, key)?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }

        val pkgVerifier = globalInt("package_verifier_enable")?.let { it != 0 }
        val adbVerify = globalInt("verifier_verify_adb_installs")?.let { it != 0 }
        val adbOn = globalInt(Settings.Global.ADB_ENABLED)?.let { it != 0 }
        val adbWifiOn = globalInt("adb_wifi_enabled")?.let { it != 0 }
        val devOn = globalInt(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)?.let { it != 0 }
        val proxy = globalStr(Settings.Global.HTTP_PROXY) ?: globalStr("global_http_proxy_host")
        val ime = secureStr(Settings.Secure.DEFAULT_INPUT_METHOD)

        val accessibility = try {
            val am = ctx.getSystemService(AccessibilityManager::class.java)
            am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.mapNotNull { it.id?.takeIf { id -> id.isNotBlank() } }
                ?.distinct()
                .orEmpty()
        } catch (_: Exception) { emptyList() }

        val admins = try {
            val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
            dpm?.activeAdmins?.map { it.flattenToShortString() }.orEmpty()
        } catch (_: Exception) { emptyList() }

        val candidateSuPaths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/vendor/bin/su", "/system/app/Superuser.apk", "/data/local/tmp/frida-server"
        )
        val visibleRootBins = candidateSuPaths.filter { p ->
            try { File(p).exists() } catch (_: Exception) { false }
        }

        val mappedLibs = try {
            val mapsFile = File("/proc/self/maps")
            if (mapsFile.isFile) TitanAttestationParser.scanProcMapsForInjectedLibs(mapsFile.readText()) else emptyList()
        } catch (_: Exception) { emptyList() }

        val userCas = try {
            val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            ks.aliases().toList().count { it.startsWith("user:", ignoreCase = true) }
        } catch (_: Exception) { 0 }

        return MvtSandboxedTriage(
            packageVerifierEnabled = pkgVerifier,
            adbVerifyInstallsEnabled = adbVerify,
            adbEnabled = adbOn,
            adbWifiEnabled = adbWifiOn,
            devOptionsEnabled = devOn,
            globalHttpProxy = proxy,
            defaultInputMethod = ime,
            enabledAccessibilityServices = accessibility,
            activeDeviceAdmins = admins,
            buildTags = Build.TAGS.orEmpty(),
            rootBinaryPathsFound = visibleRootBins,
            suspiciousMappedLibs = mappedLibs,
            userRootCaCount = userCas
        )
    }

    private fun readOwnApkSigningDigestLower(ctx: Context): String? = try {
        val pi = if (Build.VERSION.SDK_INT >= 33) {
            ctx.packageManager.getPackageInfo(
                ctx.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
        val sig = pi.signingInfo?.apkContentsSigners?.firstOrNull()
            ?: pi.signingInfo?.signingCertificateHistory?.firstOrNull()
        sig?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }
    } catch (_: Exception) { null }

    enum class BioKeyBindingStatus {
        NOT_CREATED,
        AUTH_BOUND_OK,
        UNBOUND_LEGACY_MIGRATION_REQUIRED
    }

    /**
     * Read-only diagnostic check for any existing biometric vault key alias.
     * Never creates, modifies, or deletes Keystore material or vault ciphertext.
     */
    fun inspectBioVaultKeyBinding(ctx: Context): BioKeyBindingStatus {
        return try {
            val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
            val v2 = ks.getKey(VAULT_BIO_V2_AES_ALIAS, null) as? SecretKey
            if (v2 != null) {
                val info = SecretKeyFactory.getInstance(v2.algorithm, KS_PROVIDER)
                    .getKeySpec(v2, KeyInfo::class.java) as KeyInfo
                if (info.isUserAuthenticationRequired) return BioKeyBindingStatus.AUTH_BOUND_OK
            }
            val legacy = ks.getKey(VAULT_BIO_AES_ALIAS, null) as? SecretKey ?: return BioKeyBindingStatus.NOT_CREATED
            val info = SecretKeyFactory.getInstance(legacy.algorithm, KS_PROVIDER)
                .getKeySpec(legacy, KeyInfo::class.java) as KeyInfo
            if (info.isUserAuthenticationRequired) BioKeyBindingStatus.AUTH_BOUND_OK
            else BioKeyBindingStatus.UNBOUND_LEGACY_MIGRATION_REQUIRED
        } catch (_: Exception) {
            BioKeyBindingStatus.NOT_CREATED
        }
    }

    /**
     * Controlled, authenticated two-phase migration for an existing unbound biometric vault key:
     * 1. Requires secure screen lock, explicit operator confirmation, and active biometric unlock session.
     * 2. Verifies the legacy alias exists and lacks KeyMint user-authentication binding.
     * 3. Creates a NEW verified auth-bound StrongBox key under [VAULT_BIO_V2_AES_ALIAS] BEFORE modifying data.
     * 4. Decrypts legacy Bio-2h entries, re-encrypts under v2 (wiping plaintext bytes), atomically writes vault file,
     *    and verifies the saved entries BEFORE removing the old unbound alias.
     * On any failure, the legacy alias and existing vault ciphertext remain completely untouched.
     */
    fun migrateUnboundBioVaultKey(
        ctx: Context,
        confirmedAfterBiometricAuth: Boolean,
        deviceSecure: Boolean = isDeviceLockConfigured(ctx)
    ): Int {
        requireSecureDeviceLock(ctx, deviceSecure)
        check(confirmedAfterBiometricAuth && dev.paulinotech.atlas.security.AtlasBiometricGate.isUnlocked()) {
            "Controlled biometric key migration requires an active biometric unlock session and explicit confirmation."
        }
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        val legacyKey = ks.getKey(VAULT_BIO_AES_ALIAS, null) as? SecretKey
            ?: throw IllegalStateException("No legacy biometric vault key exists to migrate.")
        val legacyInfo = SecretKeyFactory.getInstance(legacyKey.algorithm, KS_PROVIDER)
            .getKeySpec(legacyKey, KeyInfo::class.java) as KeyInfo
        check(!legacyInfo.isUserAuthenticationRequired) {
            "Existing biometric vault key is already authentication-bound; migration is unnecessary."
        }

        // Phase 1: Provision & verify new auth-bound v2 key before touching any ciphertext
        val (newKey, newLevel) = getOrCreateVaultKey(ctx, bioBound = true, useV2BioAlias = true, deviceSecure = deviceSecure)
        val existingEntries = loadVaultMeta(ctx)
        var migratedCount = 0
        val updatedEntries = existingEntries.map { entry ->
            val isLegacyBio = entry.securityLevel.contains("Bio-2h") && !entry.securityLevel.contains("Bio-2h-v2")
            if (!isLegacyBio) {
                entry
            } else {
                val iv = Base64.getDecoder().decode(entry.ivB64)
                val ct = Base64.getDecoder().decode(entry.cipherB64)
                val decCipher = Cipher.getInstance("AES/GCM/NoPadding")
                decCipher.init(Cipher.DECRYPT_MODE, legacyKey, GCMParameterSpec(128, iv))
                val plainBytes = decCipher.doFinal(ct)
                try {
                    val encCipher = Cipher.getInstance("AES/GCM/NoPadding")
                    encCipher.init(Cipher.ENCRYPT_MODE, newKey)
                    val newIv = encCipher.iv
                    val newCt = encCipher.doFinal(plainBytes)
                    migratedCount++
                    entry.copy(
                        ivB64 = Base64.getEncoder().encodeToString(newIv),
                        cipherB64 = Base64.getEncoder().encodeToString(newCt),
                        securityLevel = newLevel
                    )
                } finally {
                    AtlasSecurityGuards.wipeBytes(plainBytes)
                }
            }
        }

        // Phase 2: Atomic encrypted write + read-back verification before deleting legacy unbound alias
        saveVaultMeta(ctx, updatedEntries)
        val readBack = loadVaultMeta(ctx)
        check(readBack.size == updatedEntries.size) {
            "Migrated vault metadata verification mismatch; legacy key retained untouched."
        }
        ks.deleteEntry(VAULT_BIO_AES_ALIAS)
        dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
            "VAULT_BIO_KEY_MIGRATED",
            "Re-encrypted $migratedCount entry(s) under verified auth-bound Bio-2h-v2 key and retired unbound legacy alias"
        )
        return migratedCount
    }

    // --- 2. Titan M2 AES-256-GCM Hardware-Encrypted Secret Vault ---
    internal fun getOrCreateVaultKey(
        ctx: Context,
        bioBound: Boolean = false,
        deviceSecure: Boolean = isDeviceLockConfigured(ctx),
        useV2BioAlias: Boolean = false
    ): Pair<SecretKey, String> {
        if (!deviceSecure) {
            throw SecurityException("Set a secure device screen lock before using the vault key.")
        }
        val useBio = bioBound
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        val preferV2 = useBio && (useV2BioAlias || ks.containsAlias(VAULT_BIO_V2_AES_ALIAS))
        val alias = when {
            preferV2 -> VAULT_BIO_V2_AES_ALIAS
            useBio -> VAULT_BIO_AES_ALIAS
            else -> VAULT_AES_ALIAS
        }
        val existing = ks.getKey(alias, null) as? SecretKey
        val key = existing ?: run {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS_PROVIDER)
            fun buildSpec(strongBox: Boolean) = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setIsStrongBoxBacked(strongBox)
                .apply {
                    if (useBio) {
                        // Hardware KeyMint enforcement: Titan M2 silicon itself refuses to decrypt unless
                        // Android Gatekeeper/Biometric HAL attested user presence within the last 2 hours!
                        setUserAuthenticationRequired(true)
                        setUserAuthenticationParameters(
                            BIO_KEY_AUTH_WINDOW_SECONDS,
                            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                        )
                    }
                }
                .build()
            try {
                kg.init(buildSpec(hasStrongBox(ctx)))
                kg.generateKey()
            } catch (_: Exception) {
                kg.init(buildSpec(false))
                kg.generateKey()
            }
        }
        if (useBio) {
            val info = SecretKeyFactory.getInstance(key.algorithm, KS_PROVIDER)
                .getKeySpec(key, KeyInfo::class.java) as KeyInfo
            check(info.isUserAuthenticationRequired) {
                "Existing biometric vault key is not authentication-bound; vault data was left untouched."
            }
        }
        val baseLabel = secretKeyLevelLabel(key)
        val label = when {
            preferV2 -> "$baseLabel · KeyMint Bio-2h-v2"
            useBio -> "$baseLabel · KeyMint Bio-2h"
            else -> baseLabel
        }
        return key to label
    }

    fun encryptAndSaveVaultSecret(
        ctx: Context,
        label: String,
        plaintext: String,
        hardwareBioBind: Boolean = true
    ): Pair<List<VaultEntryMeta>, String> {
        requireSecureDeviceLock(ctx)
        val cleanLabel = label.trim().ifBlank { "Secret" }.replace('\t', ' ').replace('\n', ' ').take(48)
        val (key, level) = getOrCreateVaultKey(ctx, bioBound = hardwareBioBind)
        val plainBytes = plaintext.toByteArray(Charsets.UTF_8)
        val iv: ByteArray
        val ct: ByteArray
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            iv = cipher.iv
            ct = cipher.doFinal(plainBytes)
        } finally {
            AtlasSecurityGuards.wipeBytes(plainBytes)
        }

        val entry = VaultEntryMeta(
            id = "v-${System.currentTimeMillis()}",
            label = cleanLabel,
            ivB64 = Base64.getEncoder().encodeToString(iv),
            cipherB64 = Base64.getEncoder().encodeToString(ct),
            createdAtMs = System.currentTimeMillis(),
            securityLevel = level
        )
        val next = (listOf(entry) + loadVaultMeta(ctx)).take(40)
        saveVaultMeta(ctx, next)
        return next to level
    }

    fun decryptVaultSecret(ctx: Context, entry: VaultEntryMeta): String {
        requireSecureDeviceLock(ctx)
        val isBioEntry = entry.securityLevel.contains("Bio-2h")
        val isBioV2 = entry.securityLevel.contains("Bio-2h-v2")
        val (key, _) = getOrCreateVaultKey(ctx, bioBound = isBioEntry, useV2BioAlias = isBioV2)
        val iv = Base64.getDecoder().decode(entry.ivB64)
        val ct = Base64.getDecoder().decode(entry.cipherB64)
        val plainBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        } catch (e: UserNotAuthenticatedException) {
            throw SecurityException("Titan M2 hardware KeyMint requires fresh biometric unlock (2h silicon window expired).", e)
        }
        return try {
            plainBytes.toString(Charsets.UTF_8)
        } finally {
            AtlasSecurityGuards.wipeBytes(plainBytes)
        }
    }

    fun deleteVaultSecret(ctx: Context, id: String): List<VaultEntryMeta> {
        requireSecureDeviceLock(ctx)
        val next = loadVaultMeta(ctx).filterNot { it.id == id }
        saveVaultMeta(ctx, next)
        return next
    }

    /** Encrypts short secret (max 88 UTF-8 bytes) using Titan M2 StrongBox AES-256-GCM into IV||CT hex for external EEPROM dead-drop. */
    fun encryptHexForExternalVault(ctx: Context, plaintext: String): Pair<String, String> {
        val bytes = plaintext.toByteArray(Charsets.UTF_8)
        return try {
            require(bytes.isNotEmpty() && bytes.size <= 88) { "Secret must be 1..88 UTF-8 bytes for Uno EEPROM." }
            val (key, level) = getOrCreateVaultKey(ctx, bioBound = false)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val blob = cipher.iv + cipher.doFinal(bytes) // 12-byte IV + ct + 16-byte tag
            val hex = blob.joinToString("") { "%02X".format(it) }
            hex to level
        } finally {
            AtlasSecurityGuards.wipeBytes(bytes)
        }
    }

    /** Decrypts IV||CT hex blob read back from Arduino Uno EEPROM using Pixel's Titan M2 StrongBox AES-256-GCM key. */
    fun decryptHexFromExternalVault(ctx: Context, hexBlob: String): Pair<String, String> {
        val clean = hexBlob.trim()
        require(clean.length >= 60 && clean.length % 2 == 0) { "Corrupt or empty EEPROM ciphertext." }
        val raw = ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        val iv = raw.copyOfRange(0, 12)
        val ct = raw.copyOfRange(12, raw.size)
        val (key, level) = getOrCreateVaultKey(ctx, bioBound = false)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(ct)
        return try {
            plain.toString(Charsets.UTF_8) to level
        } finally {
            AtlasSecurityGuards.wipeBytes(plain)
            AtlasSecurityGuards.wipeBytes(raw)
        }
    }

    private fun loadVaultMeta(ctx: Context): List<VaultEntryMeta> {
        val f = vaultFile(ctx)
        val raw = TitanFileEnvelope.readTextWithLegacyMigration(ctx, f) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            raw.lines().mapNotNull { line ->
                val p = line.split("\t")
                if (p.size < 6) null else VaultEntryMeta(p[0], p[1], p[2], p[3], p[4].toLongOrNull() ?: 0L, p[5])
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveVaultMeta(ctx: Context, list: List<VaultEntryMeta>) {
        val txt = list.joinToString("\n") { e ->
            listOf(e.id, e.label, e.ivB64, e.cipherB64, e.createdAtMs.toString(), e.securityLevel).joinToString("\t")
        }
        TitanFileEnvelope.writeEncryptedText(ctx, vaultFile(ctx), txt)
    }

    // --- 3. Titan M2 Hardware HMAC-SHA1 TOTP / 2FA Authenticator ---
    fun importTotpIntoHardware(ctx: Context, rawInput: String, customLabel: String): TotpAccountMeta {
        val parsed = TitanAttestationParser.parseTotpInput(rawInput, customLabel)
            ?: throw IllegalArgumentException("Provide a valid Base32 secret (min 13 chars) or otpauth://totp/ URI.")
        val id = "t${System.currentTimeMillis()}"
        val alias = "atlas_titan_totp_$id"
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        val entry = KeyStore.SecretKeyEntry(SecretKeySpec(parsed.secretBytes, KeyProperties.KEY_ALGORITHM_HMAC_SHA1))

        fun prot(strongBox: Boolean) = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA1)
            .setIsStrongBoxBacked(strongBox)
            .build()

        try {
            ks.setEntry(alias, entry, prot(hasStrongBox(ctx)))
        } catch (_: Exception) {
            ks.setEntry(alias, entry, prot(false))
        } finally {
            AtlasSecurityGuards.wipeBytes(parsed.secretBytes)
        }

        val hwKey = ks.getKey(alias, null) as SecretKey
        val level = secretKeyLevelLabel(hwKey)
        val meta = TotpAccountMeta(
            id = id,
            alias = alias,
            label = parsed.label.replace('\t', ' ').take(48),
            issuer = parsed.issuer.replace('\t', ' ').take(32),
            digits = parsed.digits,
            periodSec = parsed.periodSec,
            securityLevel = level
        )
        val next = (listOf(meta) + loadTotpMeta(ctx)).take(20)
        try {
            saveTotpMeta(ctx, next)
        } catch (e: Exception) {
            try { ks.deleteEntry(alias) } catch (cleanup: Exception) { e.addSuppressed(cleanup) }
            throw e
        }
        return meta
    }

    fun computeLiveTotps(ctx: Context, nowEpochSec: Long = System.currentTimeMillis() / 1000L): List<LiveTotpCode> {
        val metas = loadTotpMeta(ctx)
        if (metas.isEmpty()) return emptyList()
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        return metas.mapNotNull { m ->
            try {
                val key = ks.getKey(m.alias, null) as? SecretKey ?: return@mapNotNull null
                val counter = TitanAttestationParser.counterBytesForEpoch(nowEpochSec, m.periodSec)
                val mac = Mac.getInstance("HmacSHA1").apply { init(key) }
                val hmac = mac.doFinal(counter)
                val code = TitanAttestationParser.truncateHmacToTotp(hmac, m.digits)
                val rem = (m.periodSec - (nowEpochSec % m.periodSec)).toInt()
                LiveTotpCode(m, code, rem)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun deleteTotpAccount(ctx: Context, id: String) {
        val all = loadTotpMeta(ctx)
        val meta = all.firstOrNull { it.id == id } ?: return
        saveTotpMeta(ctx, all.filterNot { it.id == id })
        try {
            val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
            if (ks.containsAlias(meta.alias)) ks.deleteEntry(meta.alias)
        } catch (e: Exception) {
            try { saveTotpMeta(ctx, all) } catch (rollback: Exception) { e.addSuppressed(rollback) }
            throw e
        }
    }

    private fun loadTotpMeta(ctx: Context): List<TotpAccountMeta> {
        val f = totpFile(ctx)
        val raw = TitanFileEnvelope.readTextWithLegacyMigration(ctx, f) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            raw.lines().mapNotNull { line ->
                val p = line.split("\t")
                if (p.size < 7) null else TotpAccountMeta(p[0], p[1], p[2], p[3], p[4].toIntOrNull() ?: 6, p[5].toIntOrNull() ?: 30, p[6])
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveTotpMeta(ctx: Context, list: List<TotpAccountMeta>) {
        val txt = list.joinToString("\n") { m ->
            listOf(m.id, m.alias, m.label, m.issuer, m.digits.toString(), m.periodSec.toString(), m.securityLevel).joinToString("\t")
        }
        TitanFileEnvelope.writeEncryptedText(ctx, totpFile(ctx), txt)
    }

    /**
     * 2-Step Emergency Shred: destroys all Atlas Titan M2 / TEE Keystore aliases and securely overwrites
     * all local encrypted private files (Vault, 2FA metadata, Field Notebook, NFC HCE Vault, WoL Hosts).
     */
    fun emergencyShredAllHardwareKeysAndFiles(ctx: Context): Int {
        var keysDeleted = 0
        try {
            val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
            val aliases = ks.aliases().toList().filter { it.startsWith("atlas_titan_") }
            aliases.forEach { alias ->
                try { ks.deleteEntry(alias); keysDeleted++ } catch (_: Exception) { }
            }
        } catch (_: Exception) { }
        val dir = ctx.applicationContext.filesDir
        listOf(
            "atlas_titan_vault.tsv",
            "atlas_titan_totp.tsv",
            "atlas_attest_tofu.atls1",
            "atlas_field_notebook.tsv",
            "atlas_nfc_hce_vault.json",
            "atlas_wol_hosts.tsv"
        ).forEach { name ->
            AtlasSecurityGuards.secureDeleteFile(File(dir, name))
        }
        return keysDeleted
    }

    // --- 4. Persistent Titan M2 OpenSSH ecdsa-sha2-nistp256 Identity & Forensic Signer ---
    private fun inspectExistingIdentity(ctx: Context): Pair<String, String> {
        return try {
            val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
            if (!ks.containsAlias(IDENTITY_EC_ALIAS)) return "" to "Not initialized"
            val cert = ks.getCertificate(IDENTITY_EC_ALIAS) ?: return "" to "Not initialized"
            val priv = ks.getKey(IDENTITY_EC_ALIAS, null)
            val pub = cert.publicKey as? ECPublicKey ?: return "" to "Not initialized"
            TitanAttestationParser.formatOpenSshNistP256(pub) to privateKeyLevelLabel(priv)
        } catch (_: Exception) { "" to "Not initialized" }
    }

    fun ensureOpenSshIdentity(ctx: Context): Pair<String, String> {
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        if (!ks.containsAlias(IDENTITY_EC_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KS_PROVIDER)
            fun buildSpec(sb: Boolean) = KeyGenParameterSpec.Builder(
                IDENTITY_EC_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setIsStrongBoxBacked(sb)
                .build()
            try {
                kpg.initialize(buildSpec(hasStrongBox(ctx)))
                kpg.generateKeyPair()
            } catch (_: Exception) {
                kpg.initialize(buildSpec(false))
                kpg.generateKeyPair()
            }
        }
        return inspectExistingIdentity(ctx)
    }

    /** Explicitly deletes the existing Titan M2 identity key and mints a brand-new EC P-256 keypair inside StrongBox. */
    fun rotateOpenSshIdentity(ctx: Context): Pair<String, String> {
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        if (ks.containsAlias(IDENTITY_EC_ALIAS)) ks.deleteEntry(IDENTITY_EC_ALIAS)
        return ensureOpenSshIdentity(ctx)
    }

    fun signPayloadWithIdentity(ctx: Context, payloadText: String): Triple<String, Float, Boolean> {
        ensureOpenSshIdentity(ctx)
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        val entry = ks.getEntry(IDENTITY_EC_ALIAS, null) as KeyStore.PrivateKeyEntry
        val bytes = payloadText.toByteArray(Charsets.UTF_8)
        val t0 = SystemClock.elapsedRealtimeNanos()
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(entry.privateKey)
            update(bytes)
        }.sign()
        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
        val verified = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(entry.certificate.publicKey)
            update(bytes)
        }.verify(sig)
        return Triple(Base64.getEncoder().encodeToString(sig), ms, verified)
    }

    fun buildSignedFieldBundle(ctx: Context, snapshot: FieldSnapshot): String {
        val (sshPub, level) = ensureOpenSshIdentity(ctx)
        val canonical = "${snapshot.timestampLabel}|${snapshot.note}|${snapshot.thermalLine}|${snapshot.rfNetLine}|${snapshot.sensorLine}"
        val sha256 = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val (sigB64, ms, valid) = signPayloadWithIdentity(ctx, canonical)
        return buildString {
            appendLine("=== ATLAS HARDWARE-SIGNED FIELD EVIDENCE ===")
            appendLine("Signer HSM: $level (${"%.1f".format(ms)} ms · Self-Verify: ${if (valid) "VALID ✓" else "FAIL"})")
            appendLine("Timestamp:  ${snapshot.timestampLabel}")
            appendLine("Note:       ${snapshot.note}")
            appendLine("Thermal:    ${snapshot.thermalLine}")
            appendLine("RF / Net:   ${snapshot.rfNetLine}")
            appendLine("Sensors:    ${snapshot.sensorLine}")
            appendLine("SHA-256:    $sha256")
            appendLine("ECDSA-P256: $sigB64")
            appendLine("OpenSSH PK: $sshPub")
        }
    }

    // --- 5. Titan M2 Hardware ECDH Key Agreement (PURPOSE_AGREE_KEY) ---
    private fun inspectExistingEcdh(ctx: Context): Pair<String, String> {
        return try {
            val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
            if (!ks.containsAlias(ECDH_EC_ALIAS)) return "" to "Not initialized"
            val cert = ks.getCertificate(ECDH_EC_ALIAS) ?: return "" to "Not initialized"
            val priv = ks.getKey(ECDH_EC_ALIAS, null)
            Base64.getEncoder().encodeToString(cert.publicKey.encoded) to privateKeyLevelLabel(priv)
        } catch (_: Exception) { "" to "Not initialized" }
    }

    fun ensureEcdhKey(ctx: Context): Pair<String, String> {
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        if (!ks.containsAlias(ECDH_EC_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KS_PROVIDER)
            fun buildSpec(sb: Boolean) = KeyGenParameterSpec.Builder(
                ECDH_EC_ALIAS,
                KeyProperties.PURPOSE_AGREE_KEY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setIsStrongBoxBacked(sb)
                .build()
            try {
                kpg.initialize(buildSpec(hasStrongBox(ctx)))
                kpg.generateKeyPair()
            } catch (_: Exception) {
                kpg.initialize(buildSpec(false))
                kpg.generateKeyPair()
            }
        }
        return inspectExistingEcdh(ctx)
    }

    /** Explicitly deletes the existing Titan M2 ECDH key and mints a brand-new P-256 key agreement pair inside StrongBox. */
    fun rotateEcdhKey(ctx: Context): Pair<String, String> {
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        if (ks.containsAlias(ECDH_EC_ALIAS)) ks.deleteEntry(ECDH_EC_ALIAS)
        return ensureEcdhKey(ctx)
    }

    /** Derives a 256-bit shared session key fingerprint inside Titan M2 against either a pasted Base64 X.509 P-256 key or a fresh ephemeral local peer. */
    fun deriveEcdhSharedSecret(ctx: Context, peerPubKeyB64: String?): Pair<String, Boolean> {
        val (myPubB64, level) = ensureEcdhKey(ctx)
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        val entry = ks.getEntry(ECDH_EC_ALIAS, null) as KeyStore.PrivateKeyEntry

        val isDemo = peerPubKeyB64.isNullOrBlank()
        val peerKeyPair = if (isDemo) {
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        } else null

        val peerPub = peerKeyPair?.public ?: run {
            val decoded = Base64.getDecoder().decode(peerPubKeyB64!!.trim())
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoded))
        }

        val t0 = SystemClock.elapsedRealtimeNanos()
        val ka = KeyAgreement.getInstance("ECDH", KS_PROVIDER)
        ka.init(entry.privateKey)
        ka.doPhase(peerPub, true)
        val titanShared = ka.generateSecret()
        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
        val fpHex = MessageDigest.getInstance("SHA-256").digest(titanShared).joinToString("") { "%02x".format(it) }

        var matched = true
        try {
            if (peerKeyPair != null) {
                val myPub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(myPubB64)))
                val peerKa = KeyAgreement.getInstance("ECDH")
                peerKa.init(peerKeyPair.private)
                peerKa.doPhase(myPub, true)
                val peerShared = peerKa.generateSecret()
                try {
                    matched = titanShared.contentEquals(peerShared)
                } finally {
                    AtlasSecurityGuards.wipeBytes(peerShared)
                }
            }
        } finally {
            AtlasSecurityGuards.wipeBytes(titanShared)
        }

        val modeTag = if (isDemo) "Ephemeral Peer Demo (Bit-Match: ${if (matched) "EXACT ✓" else "MISMATCH"})" else "Remote Peer Key"
        return "$modeTag · $level (${"%.1f".format(ms)} ms) · Session SHA-256: ${fpHex.take(32)}…" to matched
    }

    private fun secretKeyLevelLabel(key: SecretKey): String {
        return try {
            val factory = SecretKeyFactory.getInstance(key.algorithm, KS_PROVIDER)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            levelName(info.securityLevel)
        } catch (_: Exception) { "Hardware Keystore" }
    }

    private fun privateKeyLevelLabel(key: java.security.Key?): String {
        if (key == null) return "Unknown"
        return try {
            val factory = KeyFactory.getInstance(key.algorithm, KS_PROVIDER)
            val info = factory.getKeySpec(key, KeyInfo::class.java)
            levelName(info.securityLevel)
        } catch (_: Exception) { "Hardware Keystore" }
    }

    private fun levelName(lvl: Int): String = when (lvl) {
        KeyProperties.SECURITY_LEVEL_STRONGBOX -> "Titan M2 StrongBox"
        KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE Hardware"
        KeyProperties.SECURITY_LEVEL_SOFTWARE -> "Software"
        else -> if (Build.VERSION.SDK_INT >= 31) "Hardware ($lvl)" else "Hardware"
    }
}

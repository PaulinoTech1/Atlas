package dev.paulinotech.atlas.security

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Transparent Hardware-Backed AES-256-GCM File Envelope (Titan M2 StrongBox / TEE)
 * for local app-private files (Field Notebook, NFC HCE Vault, WoL Hosts).
 *
 * Format: "ATLS1:<ivBase64>:<ciphertextBase64>"
 * - Provides authenticated encryption at rest (tamper-evident GCM tag) + 0600 POSIX permissions.
 * - Seamlessly reads legacy plaintext files and upgrades them to encrypted storage on next save.
 */
object TitanFileEnvelope {
    const val MAGIC_PREFIX = "ATLS1:"
    private const val KS_PROVIDER = "AndroidKeyStore"
    private const val ENVELOPE_ALIAS = "atlas_titan_file_envelope_aes256"
    private const val DB_KEY_FILE = "atlas_db_key.atls1"

    /**
     * Generates (once) and hardware-seals a 256-bit CSPRNG SQLCipher database passphrase inside Titan M2 StrongBox.
     * Caller MUST zero the returned ByteArray via [AtlasSecurityGuards.wipeBytes] right after handing it to SQLCipher.
     */
    @Synchronized
    fun getOrCreateDatabasePassphrase(context: Context): ByteArray {
        val f = File(context.applicationContext.filesDir, DB_KEY_FILE)
        val existing = readTextWithLegacyMigration(context, f)
        if (f.isFile) {
            check(!existing.isNullOrBlank() && existing.length >= 32) {
                "Existing Atlas database key is unreadable; encrypted telemetry was left untouched."
            }
            return existing.toByteArray(Charsets.UTF_8)
        }
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val hex = raw.joinToString("") { "%02x".format(it) }
        AtlasSecurityGuards.wipeBytes(raw)
        writeEncryptedText(context, f, hex)
        return hex.toByteArray(Charsets.UTF_8)
    }

    /** Verifies whether an app-private file on disk is sealed with the ATLS1 AES-256-GCM envelope. */
    fun auditFileEncryptionStatus(file: File): String {
        if (!file.isFile || file.length() == 0L) return "Empty (not yet written)"
        return try {
            val head = file.inputStream().use { inp ->
                val b = ByteArray(MAGIC_PREFIX.length)
                val n = inp.read(b)
                if (n > 0) String(b, 0, n, Charsets.UTF_8) else ""
            }
            if (head == MAGIC_PREFIX) "ATLS1 AES-256-GCM ✓" else "Legacy plaintext (auto-upgrades on read)"
        } catch (_: Exception) {
            "Unreadable"
        }
    }

    fun shredEnvelopeKey(context: Context) {
        try {
            val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
            if (ks.containsAlias(ENVELOPE_ALIAS)) ks.deleteEntry(ENVELOPE_ALIAS)
        } catch (_: Exception) { }
        AtlasSecurityGuards.secureDeleteFile(File(context.applicationContext.filesDir, DB_KEY_FILE))
    }

    fun formatEnvelope(iv: ByteArray, ciphertext: ByteArray): String {
        val enc = Base64.getEncoder()
        return "$MAGIC_PREFIX${enc.encodeToString(iv)}:${enc.encodeToString(ciphertext)}"
    }

    fun parseEnvelope(raw: String): Pair<ByteArray, ByteArray>? {
        if (!raw.startsWith(MAGIC_PREFIX)) return null
        val rest = raw.removePrefix(MAGIC_PREFIX).trim()
        val idx = rest.indexOf(':')
        if (idx <= 0 || idx >= rest.lastIndex) return null
        return try {
            val dec = Base64.getDecoder()
            dec.decode(rest.substring(0, idx)) to dec.decode(rest.substring(idx + 1))
        } catch (_: Exception) {
            null
        }
    }

    /** Pure AES-GCM encrypt/decrypt helper using any SecretKey (directly JVM unit-testable!). */
    fun encryptWithKey(key: SecretKey, plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return formatEnvelope(cipher.iv, ct)
    }

    fun decryptWithKey(key: SecretKey, envelope: String): String {
        val (iv, ct) = parseEnvelope(envelope) ?: throw IllegalArgumentException("Not a valid ATLS1 envelope")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ct).toString(Charsets.UTF_8)
    }

    fun writeEncryptedText(context: Context, file: File, plaintext: String) {
        writeEncryptedText(file, plaintext) { value ->
            val key = getOrCreateEnvelopeKey(context.applicationContext)
            encryptWithKey(key, value)
        }
    }

    /** The encryption step must succeed before any file is opened for writing. */
    internal fun writeEncryptedText(file: File, plaintext: String, encrypt: (String) -> String) {
        val payload = encrypt(plaintext)
        check(payload.startsWith(MAGIC_PREFIX)) { "Atlas file encryption did not produce an envelope." }
        val parent = requireNotNull(file.parentFile) { "Atlas file has no parent directory." }
        check(parent.isDirectory || parent.mkdirs()) { "Cannot create Atlas private directory." }
        val temporary = File.createTempFile(".atlas-sealed-", ".tmp", parent)
        try {
            AtlasSecurityGuards.hardenPrivateFilePermissions(temporary)
            FileOutputStream(temporary).use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            AtlasSecurityGuards.hardenPrivateFilePermissions(file)
        } finally {
            temporary.delete()
        }
    }

    /**
     * Reads [file] transparently:
     * - If ATLS1-encrypted, decrypts with Titan M2 StrongBox/TEE key.
     * - If legacy plaintext, returns it seamlessly and upgrades the file on disk to ATLS1 ciphertext!
     */
    fun readTextWithLegacyMigration(context: Context, file: File): String? {
        if (!file.isFile) return null
        val raw = try { file.readText(Charsets.UTF_8) } catch (e: Exception) {
            throw IllegalStateException("Existing Atlas private file is unreadable: ${file.name}", e)
        }
        if (raw.isEmpty()) return ""
        return if (raw.startsWith(MAGIC_PREFIX)) {
            try {
                val key = getOrCreateEnvelopeKey(context.applicationContext)
                decryptWithKey(key, raw)
            } catch (e: Exception) {
                throw IllegalStateException("Existing Atlas encrypted file could not be decrypted: ${file.name}", e)
            }
        } else {
            // Seamless one-time migration of legacy plaintext file into Titan M2 encrypted envelope
            writeEncryptedText(context, file, raw)
            raw
        }
    }

    private fun getOrCreateEnvelopeKey(ctx: Context): SecretKey {
        val ks = KeyStore.getInstance(KS_PROVIDER).apply { load(null) }
        (ks.getKey(ENVELOPE_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS_PROVIDER)
        val hasStrongBox = try { ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE) } catch (_: Exception) { false }
        fun spec(sb: Boolean) = KeyGenParameterSpec.Builder(
            ENVELOPE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setIsStrongBoxBacked(sb)
            .build()
        return try {
            kg.init(spec(hasStrongBox))
            kg.generateKey()
        } catch (_: Exception) {
            kg.init(spec(false))
            kg.generateKey()
        }
    }
}

package dev.paulinotech.atlas.telemetry

import dev.paulinotech.atlas.security.AtlasSecurityGuards
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.Writer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Two-phase export: snapshot into a private staging file, then copy (or AES-256-GCM encrypt) to destination with no lock held. */
object TelemetryExport {
    const val ENCRYPTED_FORMAT = "ATLS_EXP1"
    const val PBKDF2_ITERATIONS = 210_000

    /** The chosen document was opened (and truncated) but not completely written; it must not be treated as an export. */
    class DestinationException(cause: Throwable) :
        IOException("Export failed while writing the chosen document; it is incomplete and not a valid export. Delete it or export again", cause)

    /**
     * [snapshot] writes the whole document to [staging] and returns the record count; the caller holds its locks only there.
     * [destination] is opened only after the snapshot completed, so snapshot failures never touch the chosen document.
     * When [passphraseChars] is non-null, encrypts the staged payload with PBKDF2-HMAC-SHA256 (210k iters) + AES-256-GCM
     * before writing a single byte to [destination], and wipes all sensitive key/passphrase buffers in `finally`.
     * [staging] is always securely overwritten and deleted.
     */
    suspend fun stageThenCopy(
        staging: File,
        snapshot: suspend (Writer) -> Int,
        requireEncryption: Boolean = false,
        passphraseChars: CharArray? = null,
        destination: () -> OutputStream
    ): Int {
        try {
            // Fail-closed invariant: if encryption was requested, NEVER fall back to plain JSON!
            if (requireEncryption) {
                check(passphraseChars != null && passphraseChars.size >= 8) {
                    "Encrypted export aborted: passphrase unavailable or shorter than 8 characters — no document was written."
                }
            }
            val shouldEncrypt = requireEncryption || passphraseChars != null
            val count = staging.bufferedWriter(Charsets.UTF_8).use { writer -> snapshot(writer) }
            currentCoroutineContext().ensureActive()
            if (shouldEncrypt) {
                val plainBytes = staging.readBytes()
                val encryptedJson = try {
                    encryptBytesWithPassphrase(plainBytes, requireNotNull(passphraseChars))
                } finally {
                    AtlasSecurityGuards.wipeBytes(plainBytes)
                }
                val encBytes = encryptedJson.toByteArray(Charsets.UTF_8)
                try {
                    destination().use { output ->
                        output.write(encBytes)
                        output.flush()
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { throw DestinationException(failure) }
                finally { AtlasSecurityGuards.wipeBytes(encBytes) }
                return count
            }
            try {
                destination().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    try {
                        staging.inputStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                            }
                        }
                        output.flush()
                    } finally {
                        AtlasSecurityGuards.wipeBytes(buffer)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { throw DestinationException(failure) }
            return count
        } finally {
            AtlasSecurityGuards.wipeChars(passphraseChars)
            AtlasSecurityGuards.secureDeleteFile(staging)
        }
    }

    /** Encrypts export bytes into an authenticated JSON envelope using PBKDF2-HMAC-SHA256 + AES-256-GCM. */
    fun encryptBytesWithPassphrase(plaintext: ByteArray, passphrase: CharArray): String {
        require(passphrase.size >= 8) { "Export encryption passphrase must be at least 8 characters." }
        val rng = SecureRandom()
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val keySpec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, 256)
        val keyBytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(keySpec).encoded
        } finally {
            keySpec.clearPassword()
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"))
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext)
            val b64 = Base64.getEncoder()
            buildJsonObject {
                put("format", ENCRYPTED_FORMAT)
                put("kdf", "PBKDF2WithHmacSHA256")
                put("iterations", PBKDF2_ITERATIONS)
                put("cipher", "AES-256-GCM")
                put("saltB64", b64.encodeToString(salt))
                put("ivB64", b64.encodeToString(iv))
                put("ciphertextB64", b64.encodeToString(ct))
            }.toString()
        } finally {
            AtlasSecurityGuards.wipeBytes(keyBytes)
        }
    }

    /** Decrypts an [ENCRYPTED_FORMAT] export envelope with [passphrase], verifying GCM authentication tag. */
    fun decryptBytesWithPassphrase(envelopeJson: String, passphrase: CharArray): ByteArray {
        val obj = Json.parseToJsonElement(envelopeJson).jsonObject
        check(obj["format"]?.jsonPrimitive?.content == ENCRYPTED_FORMAT) { "Not an Atlas encrypted export envelope." }
        val iters = obj.getValue("iterations").jsonPrimitive.int
        require(iters in 100_000..1_000_000) { "Unsupported PBKDF2 iteration count." }
        val dec = Base64.getDecoder()
        val salt = dec.decode(obj.getValue("saltB64").jsonPrimitive.content)
        val iv = dec.decode(obj.getValue("ivB64").jsonPrimitive.content)
        val ct = dec.decode(obj.getValue("ciphertextB64").jsonPrimitive.content)
        val keySpec = PBEKeySpec(passphrase, salt, iters, 256)
        val keyBytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(keySpec).encoded
        } finally {
            keySpec.clearPassword()
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        } finally {
            AtlasSecurityGuards.wipeBytes(keyBytes)
        }
    }
}

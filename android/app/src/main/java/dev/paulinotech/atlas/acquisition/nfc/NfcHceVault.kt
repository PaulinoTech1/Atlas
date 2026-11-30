package dev.paulinotech.atlas.acquisition.nfc

import android.content.Context
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.acquisition.bluetooth.hex
import dev.paulinotech.atlas.security.TitanFileEnvelope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.ByteBuffer

@Immutable
data class HceToken(
    val id: String,
    val label: String,
    val kind: String, // "URI", "TEXT", "RAW_NDEF"
    val payload: String,
    val ndefHex: String,
    val createdAtMillis: Long
)

@Immutable
data class HceApduLog(
    val atMillis: Long,
    val commandHex: String,
    val responseHex: String,
    val note: String
)

@Immutable
data class HceUiState(
    val enabled: Boolean = false,
    val activeTokenId: String? = null,
    val tokens: List<HceToken> = emptyList(),
    val apduLogs: List<HceApduLog> = emptyList(),
    val status: String = "HCE emulator off (Google Wallet untouched)",
    val error: String? = null,
    val storageReadOnly: Boolean = false
)

/**
 * Pure-Kotlin NFC Forum Type 4 Tag (ISO 7816-4) HCE state machine + private on-device Token Vault.
 * Strictly emulates NDEF Type 4 tags (AID D2760000850101) and Atlas Diagnostic AID (F041544C415301).
 * Never emulates payment/EMV AIDs.
 */
object NfcHceEngine {
    val NDEF_AID = byteArrayOf(0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01)
    val ATLAS_TEST_AID = byteArrayOf(0xF0.toByte(), 0x41, 0x54, 0x4C, 0x41, 0x53, 0x01)
    val SW_OK = byteArrayOf(0x90.toByte(), 0x00)
    val SW_NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
    val SW_WRONG_P1P2 = byteArrayOf(0x6A, 0x86.toByte())
    val SW_INS_NOT_SUPPORTED = byteArrayOf(0x6D, 0x00)

    // NFC Forum Type 4 Capability Container (15 bytes): MLe=0x00FF, MLc=0x00FF, NDEF File ID=E104, Max=0x0800 (2048B), Read=00, Write=FF (RO)
    val CC_FILE = byteArrayOf(
        0x00, 0x0F, 0x20, 0x00, 0xFF.toByte(), 0x00, 0xFF.toByte(),
        0x04, 0x06, 0xE1.toByte(), 0x04, 0x08, 0x00, 0x00, 0xFF.toByte()
    )

    enum class SelectedFile { NONE, CC, NDEF, ATLAS_TEST }

    data class ExchangeResult(val response: ByteArray, val nextFile: SelectedFile, val note: String)

    fun buildType4NdefFile(ndefBytes: ByteArray): ByteArray {
        val len = ndefBytes.size.coerceAtMost(2040)
        return ByteBuffer.allocate(2 + len)
            .putShort(len.toShort())
            .put(ndefBytes, 0, len)
            .array()
    }

    fun buildUriNdefBytes(uri: String): ByteArray {
        val cleaned = uri.trim()
        val prefixes = listOf(
            "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:"
        )
        var code = 0
        var rest = cleaned
        for (i in 1 until prefixes.size) {
            if (cleaned.startsWith(prefixes[i], ignoreCase = true)) {
                code = i
                rest = cleaned.substring(prefixes[i].length)
                break
            }
        }
        val payload = byteArrayOf(code.toByte()) + rest.toByteArray(Charsets.UTF_8)
        return buildSingleWellKnownNdefRecord("U", payload)
    }

    fun buildTextNdefBytes(text: String, lang: String = "en"): ByteArray {
        val langBytes = lang.toByteArray(Charsets.US_ASCII)
        val textBytes = text.trim().toByteArray(Charsets.UTF_8)
        val payload = byteArrayOf((langBytes.size and 0x3F).toByte()) + langBytes + textBytes
        return buildSingleWellKnownNdefRecord("T", payload)
    }

    private fun buildSingleWellKnownNdefRecord(typeChar: String, payload: ByteArray): ByteArray {
        val typeBytes = typeChar.toByteArray(Charsets.US_ASCII)
        val shortRecord = payload.size < 256
        val header = (0x80 or 0x40 or (if (shortRecord) 0x10 else 0) or 0x01).toByte() // MB|ME|SR?|TNF=1
        return if (shortRecord) {
            byteArrayOf(header, typeBytes.size.toByte(), payload.size.toByte()) + typeBytes + payload
        } else {
            val lenBuf = ByteBuffer.allocate(4).putInt(payload.size).array()
            byteArrayOf(header, typeBytes.size.toByte()) + lenBuf + typeBytes + payload
        }
    }

    fun processCommand(apdu: ByteArray, currentFile: SelectedFile, ndefMessageBytes: ByteArray): ExchangeResult {
        if (apdu.size < 4) return ExchangeResult(SW_WRONG_P1P2, currentFile, "Malformed APDU (<4B)")
        val ins = apdu[1].toInt() and 0xFF
        val p1 = apdu[2].toInt() and 0xFF
        val p2 = apdu[3].toInt() and 0xFF

        return when (ins) {
            0xA4 -> { // SELECT
                val lc = if (apdu.size >= 5) apdu[4].toInt() and 0xFF else 0
                if (apdu.size < 5 + lc) return ExchangeResult(SW_WRONG_P1P2, currentFile, "Truncated SELECT")
                val data = apdu.copyOfRange(5, 5 + lc)
                when {
                    p1 == 0x04 && data.contentEquals(NDEF_AID) ->
                        ExchangeResult(SW_OK, SelectedFile.NONE, "SELECT NFC Forum Type 4 NDEF App")
                    p1 == 0x04 && data.contentEquals(ATLAS_TEST_AID) ->
                        ExchangeResult("ATLAS-G5-HCE".toByteArray(Charsets.US_ASCII) + SW_OK, SelectedFile.ATLAS_TEST, "SELECT Atlas Diagnostic AID")
                    p1 == 0x00 && data.size == 2 && data[0] == 0xE1.toByte() && data[1] == 0x03.toByte() ->
                        ExchangeResult(SW_OK, SelectedFile.CC, "SELECT Capability Container (E103)")
                    p1 == 0x00 && data.size == 2 && data[0] == 0xE1.toByte() && data[1] == 0x04.toByte() ->
                        ExchangeResult(SW_OK, SelectedFile.NDEF, "SELECT NDEF File (E104)")
                    else -> ExchangeResult(SW_NOT_FOUND, SelectedFile.NONE, "SELECT unknown AID/File (${data.hex()})")
                }
            }
            0xB0 -> { // READ BINARY
                val offset = (p1 shl 8) or p2
                val le = if (apdu.size >= 5) {
                    val raw = apdu[4].toInt() and 0xFF
                    if (raw == 0) 256 else raw
                } else 256
                val file = when (currentFile) {
                    SelectedFile.CC -> CC_FILE
                    SelectedFile.NDEF -> buildType4NdefFile(ndefMessageBytes)
                    SelectedFile.ATLAS_TEST -> "ATLAS-PIXEL-HCE-OK".toByteArray(Charsets.US_ASCII)
                    SelectedFile.NONE -> return ExchangeResult(SW_NOT_FOUND, currentFile, "READ BINARY with no file selected")
                }
                if (offset >= file.size) return ExchangeResult(SW_WRONG_P1P2, currentFile, "READ BINARY offset $offset out of bounds")
                val end = (offset + le).coerceAtMost(file.size)
                val slice = file.copyOfRange(offset, end)
                ExchangeResult(slice + SW_OK, currentFile, "READ BINARY ${currentFile.name} [${offset}..${end - 1}] (${slice.size}B)")
            }
            else -> ExchangeResult(SW_INS_NOT_SUPPORTED, currentFile, "Unsupported INS 0x${ins.toString(16).uppercase()}")
        }
    }
}

/** Singleton in-process bridge between Atlas UI and Android's [AtlasHceService] HostApduService. */
object NfcHceVault {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val mutable = MutableStateFlow(HceUiState())
    val state = mutable.asStateFlow()
    private var vaultFile: File? = null
    private var appContext: Context? = null
    private var storageReader: (File) -> String? = { file ->
        val ctx = requireNotNull(appContext) { "NFC vault not initialized." }
        TitanFileEnvelope.readTextWithLegacyMigration(ctx, file)
    }
    private var storageWriter: (File, String) -> Unit = { file, payload ->
        val ctx = requireNotNull(appContext) { "NFC vault not initialized." }
        TitanFileEnvelope.writeEncryptedText(ctx, file, payload)
    }

    @Synchronized
    fun init(context: Context) {
        if (vaultFile != null) return
        val app = context.applicationContext
        appContext = app
        storageReader = { file -> TitanFileEnvelope.readTextWithLegacyMigration(app, file) }
        storageWriter = { file, payload -> TitanFileEnvelope.writeEncryptedText(app, file, payload) }
        loadFromFile(File(app.filesDir, "atlas_nfc_hce_vault.json"))
    }

    /** Safely retries reading the persisted NFC vault file without overwriting existing data. */
    @Synchronized
    fun reload(context: Context) {
        val app = context.applicationContext
        appContext = app
        val file = vaultFile ?: File(app.filesDir, "atlas_nfc_hce_vault.json")
        loadFromFile(file)
    }

    @Synchronized
    internal fun initForTest(
        file: File,
        reader: (File) -> String?,
        writer: (File, String) -> Unit
    ) {
        storageReader = reader
        storageWriter = writer
        loadFromFile(file)
    }

    @Synchronized
    internal fun resetForTest() {
        vaultFile = null
        appContext = null
        mutable.value = HceUiState()
    }

    private fun loadFromFile(file: File) {
        vaultFile = file
        val fileHasData = file.isFile && file.length() > 0L
        if (!fileHasData) {
            val defaults = defaultTokens()
            try {
                persistOrThrow(defaults)
                mutable.update {
                    it.copy(
                        tokens = defaults,
                        activeTokenId = defaults.firstOrNull()?.id,
                        error = null,
                        storageReadOnly = false
                    )
                }
            } catch (e: Exception) {
                dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
                    "NFC_VAULT_INIT_SAVE_FAILED",
                    "Could not write initial encrypted NFC vault (${e.javaClass.simpleName})"
                )
                mutable.update {
                    it.copy(
                        tokens = defaults,
                        activeTokenId = defaults.firstOrNull()?.id,
                        error = "NFC vault storage could not be initialized (${e.message ?: e.javaClass.simpleName}). Changes cannot be saved.",
                        storageReadOnly = false
                    )
                }
            }
            return
        }

        val raw = try {
            storageReader(file)
        } catch (e: Exception) {
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
                "NFC_VAULT_READ_FAILED",
                "Preserved unreadable encrypted NFC vault untouched (${e.javaClass.simpleName})"
            )
            mutable.update {
                it.copy(
                    enabled = false,
                    tokens = emptyList(),
                    activeTokenId = null,
                    status = "NFC vault locked — existing encrypted file could not be read and was preserved untouched.",
                    error = "Existing NFC vault file could not be decrypted/read (${e.message ?: e.javaClass.simpleName}). File preserved untouched; writes disabled to prevent data loss.",
                    storageReadOnly = true
                )
            }
            return
        }

        val loaded = try {
            if (raw.isNullOrBlank()) throw IllegalStateException("Existing NFC vault file decoded empty.")
            decodeTokensJson(raw)
        } catch (e: Exception) {
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
                "NFC_VAULT_DECODE_FAILED",
                "Preserved malformed NFC vault JSON untouched (${e.javaClass.simpleName})"
            )
            mutable.update {
                it.copy(
                    enabled = false,
                    tokens = emptyList(),
                    activeTokenId = null,
                    status = "NFC vault locked — malformed token data preserved untouched.",
                    error = "Existing NFC vault JSON is malformed (${e.message ?: e.javaClass.simpleName}). File preserved untouched instead of replacing with defaults.",
                    storageReadOnly = true
                )
            }
            return
        }

        mutable.update {
            it.copy(
                tokens = loaded,
                activeTokenId = loaded.firstOrNull()?.id,
                error = null,
                storageReadOnly = false
            )
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled && mutable.value.storageReadOnly) {
            mutable.update {
                it.copy(enabled = false, status = "NFC vault is read-only after a storage error — resolve vault error before enabling HCE.")
            }
            return
        }
        if (enabled && dev.paulinotech.atlas.security.AtlasSecurityGuards.isAirGapEnabled()) {
            try { dev.paulinotech.atlas.security.AtlasSecurityGuards.assertActiveRfTxAllowed("NFC HCE Emulation") } catch (_: SecurityException) {}
            mutable.update { cur ->
                cur.copy(
                    enabled = false,
                    status = "Blocked by App TX/Net Lock — disable lock to enable NFC HCE emulation."
                )
            }
            return
        }
        mutable.update { cur ->
            val tok = cur.tokens.firstOrNull { it.id == cur.activeTokenId } ?: cur.tokens.firstOrNull()
            cur.copy(
                enabled = enabled && tok != null,
                activeTokenId = tok?.id,
                status = if (enabled && tok != null) "Emulating '${tok.label}' (Type 4 NDEF) — tap another phone or NFC reader to Pixel back"
                else "HCE emulator off (Google Wallet untouched)"
            )
        }
    }

    fun selectToken(id: String) {
        mutable.update { cur ->
            val tok = cur.tokens.firstOrNull { it.id == id } ?: return@update cur
            cur.copy(
                activeTokenId = tok.id,
                status = if (cur.enabled) "Emulating '${tok.label}' (Type 4 NDEF) — tap another phone or NFC reader"
                else "Selected '${tok.label}' (HCE off)"
            )
        }
    }

    @Synchronized
    fun addToken(label: String, isUri: Boolean, content: String): HceToken? {
        val cur = mutable.value
        if (cur.storageReadOnly) {
            mutable.update {
                it.copy(error = "Cannot add token: existing NFC vault file is unreadable and was preserved untouched.")
            }
            return null
        }
        val cleaned = content.trim().take(256)
        val ndefBytes = if (isUri) NfcHceEngine.buildUriNdefBytes(cleaned) else NfcHceEngine.buildTextNdefBytes(cleaned)
        val tok = HceToken(
            id = "tok-${System.currentTimeMillis()}",
            label = label.trim().ifBlank { if (isUri) "URI Token" else "Text Token" }.take(40),
            kind = if (isUri) "URI" else "TEXT",
            payload = cleaned,
            ndefHex = ndefBytes.hex(),
            createdAtMillis = System.currentTimeMillis()
        )
        val next = (listOf(tok) + cur.tokens).take(24)
        return try {
            persistOrThrow(next)
            mutable.update {
                it.copy(tokens = next, activeTokenId = tok.id, error = null)
            }
            tok
        } catch (e: Exception) {
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
                "NFC_VAULT_SAVE_FAILED",
                "Token add failed; prior tokens preserved (${e.javaClass.simpleName})"
            )
            mutable.update {
                it.copy(error = "Failed to save encrypted NFC token (prior tokens preserved): ${e.message ?: e.javaClass.simpleName}")
            }
            null
        }
    }

    fun saveFromScannedTag(tag: NfcTagReport): HceToken? {
        val firstRec = tag.ndefRecords.firstOrNull() ?: return null
        val decoded = NfcProtocolDecoder.decodeNdef(firstRec)
        val isUri = decoded.kind == "URI"
        return addToken(
            label = "Tag ${tag.idHex?.takeLast(6) ?: "NDEF"} (${decoded.kind})",
            isUri = isUri,
            content = decoded.summary
        )
    }

    @Synchronized
    fun deleteToken(id: String): Boolean {
        val cur = mutable.value
        if (cur.storageReadOnly) {
            mutable.update {
                it.copy(error = "Cannot delete token: existing NFC vault file is unreadable and was preserved untouched.")
            }
            return false
        }
        val next = cur.tokens.filterNot { it.id == id }
        return try {
            persistOrThrow(next)
            val newActive = if (cur.activeTokenId == id) next.firstOrNull()?.id else cur.activeTokenId
            mutable.update {
                it.copy(
                    tokens = next,
                    activeTokenId = newActive,
                    enabled = it.enabled && newActive != null,
                    status = if (newActive == null) "HCE emulator off (no tokens saved)" else it.status,
                    error = null
                )
            }
            true
        } catch (e: Exception) {
            dev.paulinotech.atlas.security.AtlasSecurityAuditLog.record(
                "NFC_VAULT_SAVE_FAILED",
                "Token delete failed; prior tokens preserved (${e.javaClass.simpleName})"
            )
            mutable.update {
                it.copy(error = "Failed to update encrypted NFC vault (prior tokens preserved): ${e.message ?: e.javaClass.simpleName}")
            }
            false
        }
    }

    fun activeNdefBytes(): ByteArray? {
        if (dev.paulinotech.atlas.security.AtlasSecurityGuards.isAirGapEnabled()) return null
        val cur = mutable.value
        if (!cur.enabled || cur.storageReadOnly) return null
        val tok = cur.tokens.firstOrNull { it.id == cur.activeTokenId } ?: return null
        return hexToBytes(tok.ndefHex)
    }

    fun recordApdu(commandHex: String, responseHex: String, note: String) {
        val entry = HceApduLog(System.currentTimeMillis(), commandHex, responseHex, note)
        mutable.update { cur -> cur.copy(apduLogs = (listOf(entry) + cur.apduLogs).take(30)) }
    }

    fun clearLogs() {
        mutable.update { it.copy(apduLogs = emptyList()) }
    }

    private fun persistOrThrow(tokens: List<HceToken>) {
        val file = vaultFile ?: return
        val encoded = encodeTokensJson(tokens)
        storageWriter(file, encoded)
    }

    internal fun encodeTokensJson(tokens: List<HceToken>): String = buildJsonArray {
        tokens.forEach { t ->
            add(buildJsonObject {
                put("id", t.id)
                put("label", t.label)
                put("kind", t.kind)
                put("payload", t.payload)
                put("ndefHex", t.ndefHex)
                put("createdAtMillis", t.createdAtMillis)
            })
        }
    }.toString()

    internal fun decodeTokensJson(raw: String): List<HceToken> {
        val arr = json.parseToJsonElement(raw).jsonArray
        return arr.map { elem ->
            val o = elem.jsonObject
            HceToken(
                id = o.getValue("id").jsonPrimitive.content,
                label = o.getValue("label").jsonPrimitive.content,
                kind = o.getValue("kind").jsonPrimitive.content,
                payload = o.getValue("payload").jsonPrimitive.content,
                ndefHex = o.getValue("ndefHex").jsonPrimitive.content,
                createdAtMillis = o["createdAtMillis"]?.jsonPrimitive?.longOrNull ?: 0L
            )
        }
    }

    private fun defaultTokens(): List<HceToken> {
        val textBytes = NfcHceEngine.buildTextNdefBytes("Atlas RF Virtual NFC Type 4 Token (Pixel Tensor G5)")
        val uriBytes = NfcHceEngine.buildUriNdefBytes("https://developer.android.com/develop/connectivity/nfc/hce")
        return listOf(
            HceToken("default-atlas-text", "Atlas Test Card (Text)", "TEXT", "Atlas RF Virtual NFC Type 4 Token (Pixel Tensor G5)", textBytes.hex(), 0L),
            HceToken("default-hce-uri", "Android HCE Spec (URI)", "URI", "https://developer.android.com/develop/connectivity/nfc/hce", uriBytes.hex(), 0L)
        )
    }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length / 2
        return ByteArray(len) { i ->
            val hi = hex[i * 2].digitToIntOrNull(16) ?: 0
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: 0
            ((hi shl 4) or lo).toByte()
        }
    }
}

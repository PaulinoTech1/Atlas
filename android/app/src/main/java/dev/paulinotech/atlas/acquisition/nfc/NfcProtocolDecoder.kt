package dev.paulinotech.atlas.acquisition.nfc

import java.nio.charset.Charset

/**
 * Human-readable NFC NDEF record decoder, ISO-7816 SW1/SW2 status word dictionary,
 * NTAG/MIFARE Ultralight Capability Container identifier, and read-only diagnostic APDU presets.
 */
object NfcProtocolDecoder {
    data class DecodedNdef(val kind: String, val summary: String)
    data class ApduPreset(val label: String, val hex: String, val note: String)

    private val URI_PREFIXES = listOf(
        "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
        "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://",
        "nfs://", "ftp://", "dav://", "news:", "telnet://", "imap:", "rtsp://",
        "urn:", "pop:", "sip:", "sips:", "tftp:", "btspp://", "btl2cap://",
        "btgoep://", "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
        "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:"
    )

    /** Safe, read-only ISO-7816 SELECT/READ diagnostic commands (never modifies tag state). */
    val READ_ONLY_APDU_PRESETS = listOf(
        ApduPreset("Select NDEF App", "00A4040007D276000085010100", "ISO-7816 SELECT NFC Forum Type 4 NDEF"),
        ApduPreset("Select FIDO2 / U2F", "00A4040008A0000006472F0001", "Detect FIDO2 / CTAP / YubiKey applet"),
        ApduPreset("Select PIV", "00A4040009A00000030800001000", "Detect NIST PIV smartcard applet"),
        ApduPreset("Select PPSE", "00A404000E325041592E5359532E444446303100", "List contactless payment directory (read-only)")
    )

    fun decodeNdef(record: NdefRecordReport): DecodedNdef {
        val typeBytes = hexToBytes(record.typeHex)
        val payload = hexToBytes(record.payloadHex)
        val typeStr = typeBytes.toString(Charsets.UTF_8)
        return when (record.tnf) {
            1 -> when (typeStr) {
                "U" -> decodeUri(payload)
                "T" -> decodeText(payload)
                "Sp" -> DecodedNdef("Smart Poster", "Nested NDEF Smart Poster (${record.payloadBytes} B)")
                else -> DecodedNdef("Well-Known ($typeStr)", safeAscii(payload))
            }
            2 -> {
                val preview = when {
                    typeStr.equals("application/vnd.wfa.wsc", true) -> "Wi-Fi Simple Config (WSC) record (${record.payloadBytes} B)"
                    typeStr.startsWith("text/", true) || typeStr.contains("json", true) || typeStr.contains("vcard", true) ->
                        safeAscii(payload)
                    else -> "${record.payloadBytes} B binary MIME payload"
                }
                DecodedNdef("MIME ($typeStr)", preview)
            }
            3 -> DecodedNdef("Absolute URI", typeStr.ifBlank { safeAscii(payload) })
            4 -> DecodedNdef("External ($typeStr)", safeAscii(payload))
            0 -> DecodedNdef("Empty", "Empty NDEF record")
            else -> DecodedNdef("TNF ${record.tnf}", "${record.payloadBytes} B payload")
        }
    }

    fun decodeStatusWord(swHex: String?): String {
        if (swHex == null || swHex.length != 4) return "No status word"
        val sw = swHex.uppercase()
        return when {
            sw == "9000" -> "9000 · OK (Command succeeded)"
            sw.startsWith("61") -> "$sw · More data available (${sw.substring(2).toIntOrNull(16) ?: 0} B)"
            sw.startsWith("6C") -> "$sw · Wrong Le (expected ${sw.substring(2).toIntOrNull(16) ?: 0} B)"
            sw == "6283" -> "6283 · Selected file invalidated"
            sw == "6300" -> "6300 · Verification failed / no info"
            sw == "6700" -> "6700 · Wrong length (Lc/Le)"
            sw == "6982" -> "6982 · Security status not satisfied"
            sw == "6983" -> "6983 · Authentication method blocked"
            sw == "6985" -> "6985 · Conditions of use not satisfied"
            sw == "6A80" -> "6A80 · Incorrect parameters in data field"
            sw == "6A81" -> "6A81 · Function not supported"
            sw == "6A82" -> "6A82 · File or application not found"
            sw == "6A86" -> "6A86 · Incorrect P1/P2 parameters"
            sw == "6D00" -> "6D00 · Instruction (INS) not supported"
            sw == "6E00" -> "6E00 · Class (CLA) not supported"
            sw == "6F00" -> "6F00 · Internal card error"
            else -> "$sw · ISO-7816 status"
        }
    }

    /** Decode NTAG / MIFARE Ultralight Page 3 Capability Container (4 bytes: E1, version, size*8, access). */
    fun identifyUltralightChip(pagesHex: List<String>): String? {
        if (pagesHex.size < 4) return null
        val cc = hexToBytes(pagesHex[3])
        if (cc.size < 4) return null
        val magic = cc[0].toInt() and 0xFF
        val sizeByte = cc[2].toInt() and 0xFF
        val access = cc[3].toInt() and 0xFF
        if (magic != 0xE1) return "MIFARE Ultralight / non-NDEF CC (page 3: ${pagesHex[3]})"
        val chip = when (sizeByte) {
            0x12 -> "NTAG213 (144 B user)"
            0x3E -> "NTAG215 (504 B user)"
            0x6D -> "NTAG216 (888 B user)"
            0x06 -> "MIFARE Ultralight (48 B user)"
            else -> "Type 2 Tag (${sizeByte * 8} B NDEF)"
        }
        val rw = if ((access and 0x0F) == 0x00) "Read/Write" else "Read-Only / Locked"
        return "$chip · $rw"
    }

    private fun decodeUri(payload: ByteArray): DecodedNdef {
        if (payload.isEmpty()) return DecodedNdef("URI", "(empty)")
        val code = payload[0].toInt() and 0xFF
        val prefix = URI_PREFIXES.getOrElse(code) { "" }
        val rest = payload.copyOfRange(1, payload.size).toString(Charsets.UTF_8).filterNot { it.isISOControl() }
        return DecodedNdef("URI", "$prefix$rest")
    }

    private fun decodeText(payload: ByteArray): DecodedNdef {
        if (payload.isEmpty()) return DecodedNdef("Text", "(empty)")
        val status = payload[0].toInt() and 0xFF
        val isUtf16 = (status and 0x80) != 0
        val langLen = (status and 0x3F).coerceAtMost((payload.size - 1).coerceAtLeast(0))
        val lang = payload.copyOfRange(1, 1 + langLen).toString(Charsets.US_ASCII)
        val charset = if (isUtf16) Charset.forName("UTF-16") else Charsets.UTF_8
        val text = payload.copyOfRange(1 + langLen, payload.size).toString(charset).filterNot { it.isISOControl() && it != '\n' }
        return DecodedNdef("Text ($lang)", text)
    }

    private fun safeAscii(bytes: ByteArray): String =
        bytes.toString(Charsets.UTF_8).filterNot { it.isISOControl() && it != '\n' }.take(240).ifBlank { "(binary ${bytes.size} B)" }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length / 2
        return ByteArray(len) { i ->
            val hi = hex[i * 2].digitToIntOrNull(16) ?: 0
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: 0
            ((hi shl 4) or lo).toByte()
        }
    }
}

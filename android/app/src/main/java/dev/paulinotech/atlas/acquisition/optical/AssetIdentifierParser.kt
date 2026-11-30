package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.lab.QrBarcodeToolkit
import dev.paulinotech.atlas.acquisition.optical.model.ExtractedIdentifier
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierKind
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierSource
import dev.paulinotech.atlas.acquisition.optical.model.NormalizedBoundingBox
import java.util.Locale

/**
 * Pure-Kotlin, adversarial-hardened optical identifier parser & normalizer for infrastructure labels.
 *
 * Strictly distinguishes:
 * - [ExtractedIdentifier.ocrConfidence]: recognition score from OCR/barcode engine (0..1)
 * - [ExtractedIdentifier.syntaxValid]: structural validity against strict format rules
 * - [ExtractedIdentifier.validationConfidence]: conservative composite validation score
 *
 * Treats all recognized text & barcode strings as untrusted data (never executes/opens URIs).
 */
object AssetIdentifierParser {

    // All 4 standard MAC formatting conventions:
    // AA:BB:CC:DD:EE:FF, AA-BB-CC-DD-EE-FF, AABB.CCDD.EEFF, AABBCCDDEEFF (labeled or delimited)
    private val MAC_COLON_DASH_RE = Regex("""\b([0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5})\b""")
    private val MAC_CISCO_DOT_RE = Regex("""\b([0-9A-Fa-f]{4}\.[0-9A-Fa-f]{4}\.[0-9A-Fa-f]{4})\b""")
    private val MAC_BARE_LABELED_RE = Regex(
        """(?i)(?:MAC|ETH|LAN|WLAN|BSSID|WAN|CM\s*MAC|HFC\s*MAC|MGMT)\s*(?:ADDR(?:ESS)?)?\s*[:#=\-]?\s*([0-9A-Fa-f]{12})\b"""
    )

    private val SERIAL_RE = Regex(
        """(?i)(?:\bS/?N\b|\bSER(?:IAL)?(?:\s*NO\.?|\s*NUM(?:BER)?)?)\s*[:#=\-]?\s*([A-Za-z0-9][A-Za-z0-9\-_]{5,25})\b"""
    )
    private val MODEL_RE = Regex(
        """(?i)(?:\bMODEL\b|\bM/?N\b|\bPID\b|\bTYPE\b)\s*[:#=\-]?\s*([A-Za-z0-9][A-Za-z0-9\-_./]{2,31})\b"""
    )
    private val PART_NUM_RE = Regex(
        """(?i)(?:\bP/?N\b|\bPART\s*(?:NO\.?|NUM(?:BER)?))\s*[:#=\-]?\s*([A-Za-z0-9][A-Za-z0-9\-_./]{3,27})\b"""
    )
    private val ASSET_TAG_RE = Regex(
        """(?i)(?:\bASSET(?:\s*(?:TAG|ID|NO\.?))?|\bINV(?:ENTORY)?(?:\s*ID)?)\s*[:#=\-]?\s*([A-Za-z0-9][A-Za-z0-9\-_]{2,24})\b"""
    )
    private val FCC_ID_RE = Regex(
        """(?i)\bFCC\s*ID\s*[:#=\-]?\s*([A-Z0-9]{3,5}-?[A-Z0-9\-]{2,14})\b"""
    )
    private val HW_REV_RE = Regex(
        """(?i)(?:\bH/?W\s*(?:VER|REV)?|\bREV(?:ISION)?|\bVER(?:SION)?)\s*[:#=\-]?\s*(V?\d+(?:\.\d+){0,2}[A-Za-z]?)\b"""
    )
    private val HOSTNAME_RE = Regex(
        """(?i)(?:\bHOST(?:NAME)?\b|\bFQDN\b|\bSYSNAME\b)\s*[:#=\-]?\s*([a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?)*)\b"""
    )
    private val IPV4_RE = Regex("""\b((?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3})\b""")
    private val IPV6_RE = Regex("""\b((?:[0-9A-Fa-f]{1,4}:){2,7}[0-9A-Fa-f]{1,4}|(?:[0-9A-Fa-f]{1,4}:){1,6}:[0-9A-Fa-f]{0,4})\b""")

    private val KNOWN_MANUFACTURERS: Map<String, String> = linkedMapOf(
        "cisco" to "Cisco",
        "meraki" to "Cisco Meraki",
        "ubiquiti" to "Ubiquiti",
        "unifi" to "Ubiquiti",
        "aruba" to "Aruba / HPE",
        "hewlett packard" to "HPE",
        "hpe" to "HPE",
        "juniper" to "Juniper Networks",
        "mikrotik" to "MikroTik",
        "netgear" to "NETGEAR",
        "tp-link" to "TP-Link",
        "tplink" to "TP-Link",
        "fortinet" to "Fortinet",
        "fortigate" to "Fortinet",
        "palo alto" to "Palo Alto Networks",
        "dell" to "Dell",
        "supermicro" to "Supermicro",
        "synology" to "Synology",
        "raspberry pi" to "Raspberry Pi",
        "arduino" to "Arduino",
        "espressif" to "Espressif",
        "nordic" to "Nordic Semiconductor",
        "arris" to "ARRIS",
        "motorola" to "Motorola",
        "asus" to "ASUS",
        "linksys" to "Linksys",
        "d-link" to "D-Link",
        "zyxel" to "Zyxel",
        "brocade" to "Brocade",
        "ruckus" to "Ruckus",
        "axis" to "Axis Communications",
        "zebra" to "Zebra",
        "brother" to "Brother",
        "google" to "Google",
        "intel" to "Intel",
        "realtek" to "Realtek",
        "broadcom" to "Broadcom"
    )

    // Curated offline OUI prefix table (first 3 octets uppercase "AA:BB:CC") for common infrastructure gear
    private val INFRA_OUI_TABLE: Map<String, String> = mapOf(
        "00:1A:2B" to "Ayecom",
        "00:1B:63" to "Apple",
        "00:1C:B3" to "Apple",
        "00:1E:13" to "Cisco",
        "00:1F:CA" to "Cisco",
        "00:24:14" to "Cisco",
        "3C:CE:73" to "Cisco",
        "F4:CF:E2" to "Cisco",
        "00:18:0A" to "Cisco Meraki",
        "0C:8D:DB" to "Cisco Meraki",
        "E0:55:3D" to "Cisco Meraki",
        "00:15:6D" to "Ubiquiti",
        "04:18:D6" to "Ubiquiti",
        "18:E8:29" to "Ubiquiti",
        "24:5A:4C" to "Ubiquiti",
        "44:D9:E7" to "Ubiquiti",
        "68:72:51" to "Ubiquiti",
        "74:83:C2" to "Ubiquiti",
        "78:8A:20" to "Ubiquiti",
        "80:2A:A8" to "Ubiquiti",
        "B4:FB:E4" to "Ubiquiti",
        "D0:21:F9" to "Ubiquiti",
        "DC:9F:DB" to "Ubiquiti",
        "E0:63:DA" to "Ubiquiti",
        "F0:9F:C2" to "Ubiquiti",
        "FC:EC:DA" to "Ubiquiti",
        "00:0B:86" to "Aruba / HPE",
        "24:DE:C6" to "Aruba / HPE",
        "9C:1C:12" to "Aruba / HPE",
        "D8:C7:C8" to "Aruba / HPE",
        "00:1B:78" to "HPE",
        "3C:D9:2B" to "HPE",
        "00:05:85" to "Juniper Networks",
        "28:C0:DA" to "Juniper Networks",
        "00:0C:42" to "MikroTik",
        "2C:C8:1B" to "MikroTik",
        "48:8F:5A" to "MikroTik",
        "4C:5E:0C" to "MikroTik",
        "64:D1:54" to "MikroTik",
        "74:4D:28" to "MikroTik",
        "B8:69:F4" to "MikroTik",
        "C4:AD:34" to "MikroTik",
        "CC:2D:E0" to "MikroTik",
        "D4:CA:6D" to "MikroTik",
        "E4:8D:8C" to "MikroTik",
        "00:09:0F" to "Fortinet",
        "08:5B:0E" to "Fortinet",
        "70:4C:A5" to "Fortinet",
        "90:6C:AC" to "Fortinet",
        "00:1B:17" to "Palo Alto Networks",
        "B4:0C:25" to "Palo Alto Networks",
        "20:4E:7F" to "NETGEAR",
        "28:C6:8E" to "NETGEAR",
        "A0:04:60" to "NETGEAR",
        "C4:04:15" to "NETGEAR",
        "14:CC:20" to "TP-Link",
        "50:C7:BF" to "TP-Link",
        "B0:BE:76" to "TP-Link",
        "C0:25:E9" to "TP-Link",
        "B8:27:EB" to "Raspberry Pi",
        "DC:A6:32" to "Raspberry Pi",
        "E4:5F:01" to "Raspberry Pi",
        "28:CD:C1" to "Raspberry Pi",
        "D8:3A:DD" to "Raspberry Pi",
        "2C:CF:67" to "Raspberry Pi",
        "24:0A:C4" to "Espressif",
        "30:AE:A4" to "Espressif",
        "7C:9E:BD" to "Espressif",
        "A4:CF:12" to "Espressif",
        "C8:2B:96" to "Espressif",
        "00:11:32" to "Synology",
        "90:09:D0" to "Synology",
        "00:25:90" to "Supermicro",
        "AC:1F:6B" to "Supermicro",
        "00:14:22" to "Dell",
        "18:03:73" to "Dell",
        "F8:BC:12" to "Dell",
        "3C:5A:B4" to "Google",
        "F4:F5:D8" to "Google"
    )

    /**
     * Normalizes a candidate MAC string in any of the 4 standard formats into uppercase `AA:BB:CC:DD:EE:FF`.
     * Rejects malformed lengths, non-hex characters, all-zero (`00:00:00:00:00:00`), broadcast (`FF:FF:FF:FF:FF:FF`),
     * and multicast MACs (LSB of first octet = 1).
     */
    fun normalizeMacAddress(raw: String): String? {
        val trimmed = raw.trim()
        val validShape = trimmed.matches(Regex("""^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$""")) ||
            trimmed.matches(Regex("""^[0-9A-Fa-f]{2}(-[0-9A-Fa-f]{2}){5}$""")) ||
            trimmed.matches(Regex("""^[0-9A-Fa-f]{4}\.[0-9A-Fa-f]{4}\.[0-9A-Fa-f]{4}$""")) ||
            trimmed.matches(Regex("""^[0-9A-Fa-f]{12}$"""))
        if (!validShape) return null
        val hex = trimmed.uppercase(Locale.US).replace(Regex("[^0-9A-F]"), "")
        if (hex.length != 12) return null
        if (hex == "000000000000" || hex == "FFFFFFFFFFFF") return null
        val firstOctet = hex.substring(0, 2).toInt(16)
        // Bit 0 of first octet = 1 indicates multicast / group address (not a physical unicast NIC MAC)
        if ((firstOctet and 0x01) != 0) return null
        return hex.chunked(2).joinToString(":")
    }

    /** True when the IEEE 802 locally-administered bit (bit 1 of octet 0) is set (often randomized/virtual MAC). */
    fun isLocallyAdministeredMac(normalizedMac: String): Boolean {
        val first = normalizedMac.substringBefore(':').toIntOrNull(16) ?: return false
        return (first and 0x02) != 0
    }

    fun lookupOuiVendor(normalizedMac: String): String? {
        if (normalizedMac.length < 8) return null
        return INFRA_OUI_TABLE[normalizedMac.substring(0, 8).uppercase(Locale.US)]
    }

    fun normalizeIpAddress(raw: String): String? {
        val t = raw.trim()
        val v4 = t.split('.')
        if (v4.size == 4) {
            val octets = v4.map { it.toIntOrNull() }
            if (octets.any { it == null || it !in 0..255 }) return null
            if (octets[0] == 0 && octets[1] == 0 && octets[2] == 0 && octets[3] == 0) return null
            return octets.joinToString(".")
        }
        if (t.contains(':') && t.length in 3..39 && t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) {
            if (t.count { it == ':' } >= 2 && !t.contains(":::")) return t.lowercase(Locale.US)
        }
        return null
    }

    /**
     * Extracts all supported identifiers from multi-line OCR text.
     * Deduplicates by `(kind, normalizedValue)` while keeping the highest-confidence observation.
     */
    fun parseOcrText(
        rawText: String,
        ocrConfidence: Float = 0.75f,
        source: IdentifierSource = IdentifierSource.OCR,
        boundingBox: NormalizedBoundingBox? = null
    ): List<ExtractedIdentifier> {
        val clean = OpticalSecurityPolicy.sanitizeUntrustedText(rawText, maxLen = 4096)
        if (clean.isBlank()) return emptyList()
        val conf = ocrConfidence.coerceIn(0f, 1f)
        val out = linkedMapOf<Pair<IdentifierKind, String>, ExtractedIdentifier>()

        fun add(item: ExtractedIdentifier) {
            val key = item.kind to item.normalizedValue
            val existing = out[key]
            if (existing == null || item.validationConfidence > existing.validationConfidence) {
                out[key] = item
            }
        }

        // 1. MAC addresses (colon/dash, Cisco dot, and labeled bare 12-hex)
        val macMatches = buildList {
            MAC_COLON_DASH_RE.findAll(clean).forEach { add(it.groupValues[1] to 0.94f) }
            MAC_CISCO_DOT_RE.findAll(clean).forEach { add(it.groupValues[1] to 0.92f) }
            MAC_BARE_LABELED_RE.findAll(clean).forEach { add(it.groupValues[1] to 0.88f) }
        }
        for ((rawMac, formatWeight) in macMatches) {
            val norm = normalizeMacAddress(rawMac) ?: continue
            val laa = isLocallyAdministeredMac(norm)
            val vendor = if (laa) null else lookupOuiVendor(norm)
            val valConf = (conf * formatWeight * if (laa) 0.72f else 1.0f).coerceIn(0f, 1f)
            val note = buildString {
                append("Valid unicast 48-bit MAC")
                if (laa) append(" (locally administered / possibly virtual or randomized)")
                if (vendor != null) append(" · OUI: $vendor")
            }
            add(
                ExtractedIdentifier(
                    id = "mac-$norm",
                    kind = IdentifierKind.MAC_ADDRESS,
                    rawText = rawMac,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = valConf,
                    validationNote = note,
                    source = source,
                    isLocallyAdministeredMac = laa,
                    ouiVendorHint = vendor,
                    boundingBox = boundingBox
                )
            )
            if (vendor != null) {
                add(
                    ExtractedIdentifier(
                        id = "mfg-oui-${vendor.lowercase(Locale.US)}",
                        kind = IdentifierKind.MANUFACTURER,
                        rawText = norm.take(8),
                        normalizedValue = vendor,
                        displayValue = vendor,
                        ocrConfidence = conf,
                        syntaxValid = true,
                        validationConfidence = (conf * 0.75f).coerceIn(0f, 1f),
                        validationNote = "Derived from MAC OUI ${norm.take(8)} (OUI is non-unique across OEMs)",
                        source = source,
                        ouiVendorHint = vendor,
                        boundingBox = boundingBox
                    )
                )
            }
        }

        // 2. Serial numbers
        SERIAL_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.uppercase(Locale.US)
            if (norm.length in 6..26 && norm.any { it.isDigit() } && normalizeMacAddress(norm) == null) {
                add(
                    ExtractedIdentifier(
                        id = "sn-$norm",
                        kind = IdentifierKind.SERIAL_NUMBER,
                        rawText = raw,
                        normalizedValue = norm,
                        displayValue = norm,
                        ocrConfidence = conf,
                        syntaxValid = true,
                        validationConfidence = (conf * 0.85f).coerceIn(0f, 1f),
                        validationNote = "Labeled alphanumeric serial (${norm.length} chars)",
                        source = source,
                        boundingBox = boundingBox
                    )
                )
            }
        }

        // 3. Model numbers
        MODEL_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.uppercase(Locale.US)
            if (norm.length in 3..32 && norm.any { it.isLetterOrDigit() }) {
                add(
                    ExtractedIdentifier(
                        id = "model-$norm",
                        kind = IdentifierKind.MODEL_NUMBER,
                        rawText = raw,
                        normalizedValue = norm,
                        displayValue = norm,
                        ocrConfidence = conf,
                        syntaxValid = true,
                        validationConfidence = (conf * 0.82f).coerceIn(0f, 1f),
                        validationNote = "Labeled model / PID token",
                        source = source,
                        boundingBox = boundingBox
                    )
                )
            }
        }

        // 4. Part numbers
        PART_NUM_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.uppercase(Locale.US)
            add(
                ExtractedIdentifier(
                    id = "pn-$norm",
                    kind = IdentifierKind.PART_NUMBER,
                    rawText = raw,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = (conf * 0.82f).coerceIn(0f, 1f),
                    validationNote = "Labeled part number",
                    source = source,
                    boundingBox = boundingBox
                )
            )
        }

        // 5. Asset tags
        ASSET_TAG_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.uppercase(Locale.US)
            add(
                ExtractedIdentifier(
                    id = "asset-$norm",
                    kind = IdentifierKind.ASSET_TAG,
                    rawText = raw,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = (conf * 0.84f).coerceIn(0f, 1f),
                    validationNote = "Organization asset / inventory tag",
                    source = source,
                    boundingBox = boundingBox
                )
            )
        }

        // 6. FCC IDs
        FCC_ID_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.uppercase(Locale.US)
            add(
                ExtractedIdentifier(
                    id = "fcc-$norm",
                    kind = IdentifierKind.FCC_ID,
                    rawText = raw,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = (conf * 0.88f).coerceIn(0f, 1f),
                    validationNote = "Valid FCC grantee-product format",
                    source = source,
                    boundingBox = boundingBox
                )
            )
        }

        // 7. Hardware revisions
        HW_REV_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.uppercase(Locale.US)
            add(
                ExtractedIdentifier(
                    id = "rev-$norm",
                    kind = IdentifierKind.HARDWARE_REVISION,
                    rawText = raw,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = (conf * 0.78f).coerceIn(0f, 1f),
                    validationNote = "Hardware revision token",
                    source = source,
                    boundingBox = boundingBox
                )
            )
        }

        // 8. Hostnames
        HOSTNAME_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1].trim()
            val norm = raw.lowercase(Locale.US)
            if (norm.length in 2..63 && normalizeIpAddress(norm) == null) {
                add(
                    ExtractedIdentifier(
                        id = "host-$norm",
                        kind = IdentifierKind.HOSTNAME,
                        rawText = raw,
                        normalizedValue = norm,
                        displayValue = norm,
                        ocrConfidence = conf,
                        syntaxValid = true,
                        validationConfidence = (conf * 0.80f).coerceIn(0f, 1f),
                        validationNote = "RFC 1123 hostname label",
                        source = source,
                        boundingBox = boundingBox
                    )
                )
            }
        }

        // 9. IPv4 & IPv6 addresses
        IPV4_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1]
            val norm = normalizeIpAddress(raw) ?: return@forEach
            add(
                ExtractedIdentifier(
                    id = "ip-$norm",
                    kind = IdentifierKind.IP_ADDRESS,
                    rawText = raw,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = (conf * 0.76f).coerceIn(0f, 1f),
                    validationNote = "IPv4 literal (non-permanent address; verify DHCP/VLAN)",
                    source = source,
                    boundingBox = boundingBox
                )
            )
        }
        IPV6_RE.findAll(clean).forEach { m ->
            val raw = m.groupValues[1]
            // Avoid matching MAC addresses as IPv6!
            if (normalizeMacAddress(raw) != null) return@forEach
            val norm = normalizeIpAddress(raw) ?: return@forEach
            add(
                ExtractedIdentifier(
                    id = "ip6-$norm",
                    kind = IdentifierKind.IP_ADDRESS,
                    rawText = raw,
                    normalizedValue = norm,
                    displayValue = norm,
                    ocrConfidence = conf,
                    syntaxValid = true,
                    validationConfidence = (conf * 0.76f).coerceIn(0f, 1f),
                    validationNote = "IPv6 literal (non-permanent address)",
                    source = source,
                    boundingBox = boundingBox
                )
            )
        }

        // 10. Known infrastructure manufacturers in text
        val lower = clean.lowercase(Locale.US)
        for ((token, canonical) in KNOWN_MANUFACTURERS) {
            if (Regex("""\b${Regex.escape(token)}\b""").containsMatchIn(lower)) {
                add(
                    ExtractedIdentifier(
                        id = "mfg-${canonical.lowercase(Locale.US)}",
                        kind = IdentifierKind.MANUFACTURER,
                        rawText = token,
                        normalizedValue = canonical,
                        displayValue = canonical,
                        ocrConfidence = conf,
                        syntaxValid = true,
                        validationConfidence = (conf * 0.86f).coerceIn(0f, 1f),
                        validationNote = "Recognized equipment manufacturer keyword",
                        source = source,
                        boundingBox = boundingBox
                    )
                )
            }
        }

        return out.values.toList()
    }

    /**
     * Parses a decoded barcode / QR payload securely (reusing Atlas's secret-masking QrBarcodeToolkit)
     * and ALSO extracts any embedded MAC, serial, model, IP, or asset tag inside the barcode!
     */
    fun parseBarcodePayload(
        rawPayload: String,
        formatName: String,
        boundingBox: NormalizedBoundingBox? = null
    ): List<ExtractedIdentifier> {
        val clean = OpticalSecurityPolicy.sanitizeUntrustedText(rawPayload, maxLen = 1024)
        if (clean.isBlank()) return emptyList()
        val parsed = QrBarcodeToolkit.parsePayload(clean, formatName)
        val kind = when (formatName.uppercase(Locale.US)) {
            "QR_CODE" -> IdentifierKind.QR_CODE
            "DATA_MATRIX" -> IdentifierKind.DATA_MATRIX
            else -> IdentifierKind.LINEAR_BARCODE
        }
        val out = mutableListOf<ExtractedIdentifier>()
        out += ExtractedIdentifier(
            id = "bc-$formatName-${clean.hashCode()}",
            kind = kind,
            rawText = if (parsed.containsSecret) "[MASKED — ${parsed.kind}]" else clean,
            normalizedValue = if (parsed.containsSecret) parsed.summary else clean,
            displayValue = parsed.summary,
            ocrConfidence = 0.99f,
            syntaxValid = true,
            validationConfidence = 0.96f,
            validationNote = if (parsed.containsSecret) {
                "Credential-bearing $formatName masked by security policy (never auto-executed)"
            } else {
                "Checksum/symbol decoded ($formatName · ${parsed.kind}); treated as untrusted text"
            },
            source = IdentifierSource.BARCODE,
            containsSensitiveSecret = parsed.containsSecret,
            boundingBox = boundingBox
        )

        // If barcode is NOT credential-bearing, also extract structured hardware identifiers inside it
        if (!parsed.containsSecret) {
            val bareMac = normalizeMacAddress(clean)
            if (bareMac != null) {
                val laa = isLocallyAdministeredMac(bareMac)
                val vendor = if (laa) null else lookupOuiVendor(bareMac)
                out += ExtractedIdentifier(
                    id = "bc-mac-$bareMac",
                    kind = IdentifierKind.MAC_ADDRESS,
                    rawText = clean,
                    normalizedValue = bareMac,
                    displayValue = bareMac,
                    ocrConfidence = 0.99f,
                    syntaxValid = true,
                    validationConfidence = if (laa) 0.78f else 0.98f,
                    validationNote = "Barcode-encoded unicast MAC" + (vendor?.let { " · OUI: $it" } ?: ""),
                    source = IdentifierSource.BARCODE,
                    isLocallyAdministeredMac = laa,
                    ouiVendorHint = vendor,
                    boundingBox = boundingBox
                )
            } else {
                out += parseOcrText(clean, ocrConfidence = 0.96f, source = IdentifierSource.BARCODE, boundingBox = boundingBox)
            }
        }
        return out.distinctBy { it.kind to it.normalizedValue }
    }
}

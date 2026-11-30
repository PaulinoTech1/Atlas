package dev.paulinotech.atlas.acquisition.cellular

import androidx.compose.runtime.Immutable

@Immutable
data class DecodedCellRadio(
    val bandLabel: String,
    val freqMhzLabel: String,
    val spectrumTier: String,
    val carrierName: String?,
    val nodeLabel: String?,
    val signalGrade: String?,
    val distanceEstimate: String? = null,
    val rolePlainEnglish: String = "",
    val rsrpDbm: Int? = null,
    val cellMapperUrl: String? = null
)

/**
 * Pure-Kotlin offline 3GPP cellular RF decoder:
 * - LTE EARFCN + reported bands -> Band (B1..B71) + exact Downlink MHz (3GPP TS 36.101)
 * - 5G NR ARFCN + reported bands -> Band (n2..n261) + exact Frequency MHz/GHz + Spectrum Tier (3GPP TS 38.104)
 * - Timing Advance (5G NR µs or LTE TA index) -> Speed-of-light physical tower distance estimate
 * - Carrier Aggregation bandwidth summary (MHz + CC count)
 * - MCC/MNC & tower operator name -> Physical host carrier vs MVNO clarity
 * - LTE CI -> eNodeB ID + Sector ID; 5G NR NCI -> gNodeB ID + Sector ID
 */
object CellularBandDecoder {
    private data class LteBandRange(val band: Int, val name: String, val fDlLowMhz: Float, val nOffsDl: Int, val nMin: Int, val nMax: Int, val tier: String)

    private val LTE_BANDS = listOf(
        LteBandRange(1, "B1 (2100)", 2110f, 0, 0, 599, "Mid-Band"),
        LteBandRange(2, "B2 (1900 PCS)", 1930f, 600, 600, 1199, "Mid-Band"),
        LteBandRange(3, "B3 (1800)", 1805f, 1200, 1200, 1949, "Mid-Band"),
        LteBandRange(4, "B4 (1700/2100 AWS)", 2110f, 1950, 1950, 2399, "Mid-Band"),
        LteBandRange(5, "B5 (850 CLR)", 869f, 2400, 2400, 2649, "Low-Band"),
        LteBandRange(7, "B7 (2600)", 2620f, 2750, 2750, 3449, "Mid-Band"),
        LteBandRange(8, "B8 (900)", 925f, 3450, 3450, 3799, "Low-Band"),
        LteBandRange(12, "B12 (700 Lower)", 729f, 5010, 5010, 5179, "Low-Band"),
        LteBandRange(13, "B13 (700 Upper)", 746f, 5180, 5180, 5279, "Low-Band"),
        LteBandRange(14, "B14 (700 FirstNet)", 758f, 5280, 5280, 5379, "Low-Band"),
        LteBandRange(17, "B17 (700bc)", 734f, 5730, 5730, 5849, "Low-Band"),
        LteBandRange(20, "B20 (800 DD)", 791f, 6150, 6150, 6449, "Low-Band"),
        LteBandRange(25, "B25 (1900+ PCS)", 1930f, 8040, 8040, 8689, "Mid-Band"),
        LteBandRange(26, "B26 (850+)", 859f, 8690, 8690, 9039, "Low-Band"),
        LteBandRange(28, "B28 (700 APT)", 758f, 9210, 9210, 9659, "Low-Band"),
        LteBandRange(30, "B30 (2300 WCS)", 2350f, 9770, 9770, 9869, "Mid-Band"),
        LteBandRange(38, "B38 (2600 TDD)", 2570f, 37750, 37750, 38249, "Mid-Band TDD"),
        LteBandRange(40, "B40 (2300 TDD)", 2300f, 38650, 38650, 39649, "Mid-Band TDD"),
        LteBandRange(41, "B41 (2500 BRS TDD)", 2496f, 39650, 39650, 41589, "Mid-Band TDD"),
        LteBandRange(42, "B42 (3500 TDD)", 3400f, 41590, 41590, 43589, "C-Band TDD"),
        LteBandRange(46, "B46 (5200 LAA)", 5150f, 46790, 46790, 54539, "Unlicensed 5 GHz"),
        LteBandRange(48, "B48 (3550 CBRS)", 3550f, 55240, 55240, 56739, "C-Band CBRS"),
        LteBandRange(66, "B66 (AWS-3)", 2110f, 66436, 66436, 67335, "Mid-Band"),
        LteBandRange(71, "B71 (600 DD)", 617f, 68586, 68586, 68935, "Low-Band Sub-1GHz")
    )

    private val NR_BAND_NAMES = mapOf(
        2 to ("n2 (1900 PCS)" to "5G Mid-Band"),
        5 to ("n5 (850 MHz)" to "5G Low-Band"),
        12 to ("n12 (700 MHz)" to "5G Low-Band"),
        25 to ("n25 (1900+ PCS)" to "5G Mid-Band"),
        28 to ("n28 (700 MHz)" to "5G Low-Band"),
        41 to ("n41 (2.5 GHz UC)" to "5G Mid-Band TDD"),
        48 to ("n48 (3.55 GHz CBRS)" to "5G C-Band CBRS"),
        66 to ("n66 (AWS)" to "5G Mid-Band"),
        71 to ("n71 (600 MHz)" to "5G Low-Band Sub-1GHz"),
        77 to ("n77 (3.7 GHz C-Band)" to "5G C-Band UW"),
        78 to ("n78 (3.5 GHz C-Band)" to "5G C-Band"),
        258 to ("n258 (26 GHz)" to "5G mmWave"),
        260 to ("n260 (39 GHz)" to "5G mmWave"),
        261 to ("n261 (28 GHz)" to "5G mmWave")
    )

    private val CARRIERS = mapOf(
        "310-260" to "T-Mobile US",
        "310-240" to "T-Mobile US",
        "310-160" to "T-Mobile US",
        "310-800" to "T-Mobile US",
        "311-490" to "T-Mobile US",
        "312-250" to "T-Mobile US",
        "311-480" to "Verizon Wireless",
        "310-004" to "Verizon Wireless",
        "310-012" to "Verizon Wireless",
        "310-410" to "AT&T Mobility",
        "310-150" to "AT&T Mobility",
        "310-170" to "AT&T Mobility",
        "310-680" to "AT&T Mobility",
        "313-100" to "FirstNet (AT&T)",
        "313-340" to "Dish / Boost 5G",
        "311-580" to "UScellular",
        "302-720" to "Rogers Canada",
        "302-610" to "Bell Canada",
        "302-220" to "Telus Canada",
        "234-10" to "O2 UK",
        "234-15" to "Vodafone UK",
        "234-30" to "EE UK",
        "262-01" to "Telekom DE",
        "262-02" to "Vodafone DE"
    )

    fun decode(row: CellRecord): DecodedCellRadio {
        val carrier = row.operatorLong ?: lookupCarrier(row.mcc, row.mnc)
        val (bandFromCh, freq, tierFromCh) = when (row.rat) {
            "LTE" -> decodeEarfcn(row.channel)
            "NR" -> decodeNrarfcn(row.channel)
            else -> Triple(row.rat, row.channel?.let { "Ch $it" } ?: "—", "Legacy")
        }
        // Prefer explicit hardware-reported band numbers when modem supplies them (e.g. mBands=[77] or [2])
        val (band, tier) = if (row.reportedBands.isNotEmpty()) {
            val b0 = row.reportedBands.first()
            if (row.rat == "NR") {
                val info = NR_BAND_NAMES[b0] ?: ("n$b0" to tierFromCh)
                val extra = if (row.reportedBands.size > 1) " + ${row.reportedBands.drop(1).joinToString { "n$it" }}" else ""
                (info.first + extra) to info.second
            } else if (row.rat == "LTE") {
                val match = LTE_BANDS.firstOrNull { it.band == b0 }
                val label = match?.name ?: "B$b0"
                val extra = if (row.reportedBands.size > 1) " + ${row.reportedBands.drop(1).joinToString { "B$it" }}" else ""
                (label + extra) to (match?.tier ?: tierFromCh)
            } else bandFromCh to tierFromCh
        } else {
            bandFromCh to tierFromCh
        }

        val node = when {
            row.rat == "LTE" && row.cellId != null -> {
                val enb = row.cellId shr 8
                val sec = row.cellId and 0xFF
                "eNB $enb · Sector $sec"
            }
            row.rat == "NR" && row.cellId != null -> {
                val gnb = row.cellId shr 14
                val sec = row.cellId and 0x3FFF
                "gNB $gnb · Sector $sec"
            }
            else -> null
        }
        val rsrp = row.metrics.firstOrNull { it.name.contains("RSRP", true) }?.value
        val sinr = row.metrics.firstOrNull { it.name.contains("SINR", true) || it.name.contains("RSSNR", true) }?.value
        val grade = gradeSignal(rsrp, sinr)
        val dist = estimateDistanceFromTa(row.timingAdvance, row.timingAdvanceIsMicros)
        val role = when {
            row.connectionStatus == 1 || (row.registered && row.connectionStatus == 0) -> "Primary Serving Tower (active link)"
            row.connectionStatus == 2 -> "Secondary Serving Cell (Carrier Aggregation)"
            else -> "Neighbor Tower (standby handoff candidate)"
        }
        val url = if (!row.mcc.isNullOrBlank() && !row.mnc.isNullOrBlank()) {
            val type = if (row.rat == "NR") "NR" else "LTE"
            "https://www.cellmapper.net/map?MCC=${row.mcc}&MNC=${row.mnc}&type=$type"
        } else null

        return DecodedCellRadio(band, freq, tier, carrier, node, grade, dist, role, rsrp, url)
    }

    /**
     * Converts Timing Advance round-trip propagation delay into approximate physical distance to the serving tower.
     * - 5G NR getTimingAdvanceMicros(): c / 2 = 149.896 meters per microsecond.
     * - LTE getTimingAdvance(): 1 TA unit = 16 Ts (~0.5208 µs round-trip) = 78.12 meters one-way.
     */
    fun estimateDistanceFromTa(ta: Int?, isMicros: Boolean): String? {
        if (ta == null || ta < 0) return null
        val meters = if (isMicros) ta * 149.9 else ta * 78.12
        val miles = meters / 1609.34
        val distStr = if (meters >= 1000.0) "${"%.2f".format(meters / 1000.0)} km (${"%.2f".format(miles)} mi)"
        else "${meters.toInt()} m"
        val unit = if (isMicros) "$ta µs" else "TA $ta"
        return "~$distStr ($unit)"
    }

    fun formatCaBandwidths(bandwidthsKhz: List<Int>): String? {
        val valid = bandwidthsKhz.filter { it > 0 }
        if (valid.isEmpty()) return null
        val totalMhz = valid.sum() / 1000f
        val parts = valid.joinToString(" + ") { if (it % 1000 == 0) "${it / 1000}" else "${"%.1f".format(it / 1000f)}" }
        val ccTag = if (valid.size > 1) "${valid.size}CC Carrier Aggregation · " else "Single Carrier · "
        return "$ccTag${"%.0f".format(totalMhz)} MHz ($parts MHz)"
    }

    fun decodeEarfcn(earfcn: Int?): Triple<String, String, String> {
        if (earfcn == null || earfcn < 0) return Triple("LTE (unknown ch)", "—", "LTE")
        val match = LTE_BANDS.firstOrNull { earfcn in it.nMin..it.nMax }
            ?: return Triple("LTE EARFCN $earfcn", "—", "LTE")
        val freqMhz = match.fDlLowMhz + 0.1f * (earfcn - match.nOffsDl)
        return Triple(match.name, "${"%.1f".format(freqMhz)} MHz", match.tier)
    }

    /** 3GPP TS 38.104 Section 5.4.2.1 Global Frequency Raster for 5G NR-ARFCN. */
    fun nrarfcnToMhz(nrarfcn: Int): Float? = when {
        nrarfcn in 0..599_999 -> nrarfcn * 0.005f
        nrarfcn in 600_000..2_016_666 -> 3000f + (nrarfcn - 600_000) * 0.015f
        nrarfcn in 2_016_667..3_279_165 -> 24250.08f + (nrarfcn - 2_016_667) * 0.060f
        else -> null
    }

    fun decodeNrarfcn(nrarfcn: Int?): Triple<String, String, String> {
        if (nrarfcn == null || nrarfcn < 0) return Triple("5G NR (unknown ch)", "—", "5G NR")
        val mhz = nrarfcnToMhz(nrarfcn) ?: return Triple("5G NR ch $nrarfcn", "—", "5G NR")
        val freqStr = if (mhz >= 10_000f) "${"%.2f".format(mhz / 1000f)} GHz" else "${"%.1f".format(mhz)} MHz"
        val (band, tier) = when {
            mhz in 617f..652f -> "n71 (600 MHz)" to "5G Low-Band"
            mhz in 729f..746f -> "n12 (700 MHz)" to "5G Low-Band"
            mhz in 758f..803f -> "n28 (700 MHz)" to "5G Low-Band"
            mhz in 869f..894f -> "n5 (850 MHz)" to "5G Low-Band"
            mhz in 1805f..1880f -> "n3 (1800 MHz)" to "5G Mid-Band"
            mhz in 1930f..1995f -> "n2/n25 (1900 PCS)" to "5G Mid-Band"
            mhz in 2110f..2200f -> "n66 (AWS)" to "5G Mid-Band"
            mhz in 2496f..2690f -> "n41 (2.5 GHz UC)" to "5G Mid-Band TDD"
            mhz in 3300f..3550f -> "n78 (3.5 GHz)" to "5G C-Band"
            mhz in 3550f..3700f -> "n48 / n77 (CBRS/C)" to "5G C-Band"
            mhz in 3700f..4200f -> "n77 (3.7 GHz C-Band)" to "5G C-Band UW"
            mhz in 24250f..27500f -> "n258 (26 GHz)" to "5G mmWave"
            mhz in 27500f..28350f -> "n261 (28 GHz)" to "5G mmWave"
            mhz in 37000f..40000f -> "n260 (39 GHz)" to "5G mmWave"
            else -> "5G NR ($freqStr)" to if (mhz < 1000f) "5G Low-Band" else if (mhz < 7125f) "5G Mid-Band" else "5G mmWave"
        }
        return Triple(band, freqStr, tier)
    }

    fun lookupCarrier(mcc: String?, mnc: String?): String? {
        if (mcc.isNullOrBlank() || mnc.isNullOrBlank()) return null
        return CARRIERS["$mcc-$mnc"] ?: CARRIERS["$mcc-${mnc.padStart(3, '0')}"]
    }

    fun gradeSignal(rsrpDbm: Int?, sinrDb: Int?): String? {
        if (rsrpDbm == null) return null
        val base = when {
            rsrpDbm >= -80 -> "Excellent"
            rsrpDbm >= -95 -> "Good"
            rsrpDbm >= -108 -> "Fair"
            else -> "Weak / Cell Edge"
        }
        return if (sinrDb != null) "$base (SINR ${sinrDb} dB)" else base
    }
}

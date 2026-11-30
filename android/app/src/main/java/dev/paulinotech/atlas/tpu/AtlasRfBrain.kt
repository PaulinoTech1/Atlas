package dev.paulinotech.atlas.tpu

import android.content.Context
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleProtocolDecoder
import dev.paulinotech.atlas.acquisition.bluetooth.BleSignalAnalysis
import dev.paulinotech.atlas.acquisition.bluetooth.FlipperSignature
import dev.paulinotech.atlas.acquisition.cellular.CellularUiState
import dev.paulinotech.atlas.acquisition.wifi.WifiUiState
import dev.paulinotech.atlas.acquisition.wifi.WifiValues
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

enum class TpuBackendKind(val label: String) {
    UNLOADED("Unloaded (model released)"),
    TENSOR_G5_NPU("Tensor G5 TPU (NPU)"),
    CPU_XNNPACK("LiteRT CPU (XNNPACK)"),
    FALLBACK_RULES("Deterministic fallback")
}

data class RfBrainResult(
    val topArchetype: String,
    val topConfidence: Float,
    val archetypeScores: List<Pair<String, Float>>,
    val bleSpamRisk: Float,
    val trackerPersistenceRisk: Float,
    val wifiAnomalyRisk: Float,
    val cellularAnomalyRisk: Float,
    val denoisedRssiDbm: Int,
    val proximityConfidence: Float,
    val directionalStability: Float,
    val trendConfidence: Float,
    val latencyMs: Float,
    val backend: TpuBackendKind
)

interface RfBrainBackend {
    val kind: TpuBackendKind
    fun open(context: Context, g5ModelPath: String, cpuModelPath: String): Boolean
    fun run(input64: FloatArray, output16: FloatArray): Boolean
    fun close()
}

object AtlasRfBrain {
    const val INPUT_FLOATS = 64
    const val OUTPUT_FLOATS = 16
    const val G5_ASSET = "tpu/atlas_rf_brain_g5.tflite"
    const val CPU_ASSET = "tpu/atlas_rf_brain_cpu.tflite"

    val ARCHETYPES = listOf(
        "Apple / FindMy",
        "Tracker (Tile / SmartTag)",
        "Flipper / RF Tool",
        "DevBoard / IoT",
        "Audio / Wearable",
        "Smart Home / Beacon",
        "Wi-Fi / Infrastructure",
        "Generic / Unknown"
    )

    fun extractFeatures(
        device: BleDeviceHistory?,
        bleHistory: List<BleObservation>,
        wifi: WifiUiState? = null,
        cellular: CellularUiState? = null
    ): FloatArray {
        val f = FloatArray(INPUT_FLOATS)
        val envStats = BleProtocolDecoder.assessEnvironment(bleHistory)

        if (device != null) {
            val latest = device.latest
            val ad = latest.advertisement
            val decoded = BleProtocolDecoder.decode(latest)
            val flipper = FlipperSignature.assess(device)
            val targetObs = bleHistory.filter { it.address == device.latest.address }
            val rssis = targetObs.mapNotNull { it.rssiDbm }

            // [0..7] BLE identity & protocol indicators
            f[0] = if (!ad.name.isNullOrBlank()) 1f else 0f
            f[1] = if (flipper != null && ad.name?.contains("flipper", ignoreCase = true) == true) 1f else 0f
            f[2] = if (ad.serviceUuids.any { it.equals(FlipperSignature.SERIAL_SERVICE, true) }) 1f else 0f
            f[3] = if (ad.manufacturerData.any { it.companyId == 0x004C }) 1f else 0f
            f[4] = if (decoded.tags.any { it.contains("Fast Pair", true) }) 1f else 0f
            f[5] = if (decoded.tags.any { it.contains("Tile", true) || it.contains("SmartTag", true) || it.contains("AirTag", true) }) 1f else 0f
            f[6] = if (decoded.tags.any { it.contains("Espressif", true) || it.contains("Nordic", true) || it.contains("Dev", true) }) 1f else 0f
            f[7] = if (decoded.tags.any { it.contains("Audio", true) || it.contains("AirPods", true) || it.contains("Wearable", true) || it.contains("Heart", true) }) 1f else 0f

            // [8..15] Subtypes & payload structure
            f[8] = if (decoded.tags.any { it.contains("FindMy", true) || it.contains("AirTag", true) }) 1f else 0f
            f[9] = if (decoded.tags.any { it.contains("Continuity", true) || it.contains("AirDrop", true) || it.contains("Nearby", true) }) 1f else 0f
            f[10] = if (decoded.tags.any { it.contains("iBeacon", true) }) 1f else 0f
            f[11] = if (decoded.tags.any { it.contains("Eddystone", true) }) 1f else 0f
            f[12] = if (latest.connectable) 1f else 0f
            f[13] = if (ad.malformed || ad.truncated) 1f else 0f
            f[14] = (ad.serviceUuids.size / 8f).coerceIn(0f, 1f)
            f[15] = payloadEntropyNorm(ad.rawHex)

            // [16..23] Signal & temporal statistics
            val latestRssi = latest.rssiDbm ?: -90
            val bestRssi = rssis.maxOrNull() ?: latestRssi
            val meanRssi = if (rssis.isNotEmpty()) rssis.average().toFloat() else latestRssi.toFloat()
            val stdRssi = if (rssis.size >= 2) {
                val variance = rssis.map { (it - meanRssi) * (it - meanRssi) }.average().toFloat()
                sqrt(variance.coerceAtLeast(0f))
            } else 4f
            val spanSec = ((latest.observedAtMillis - device.firstSeenMillis).coerceAtLeast(1000L)) / 1000f
            val pktRateHz = device.receivedCount / spanSec

            f[16] = ((latestRssi + 100f) / 70f).coerceIn(0f, 1f)
            f[17] = ((bestRssi + 100f) / 70f).coerceIn(0f, 1f)
            f[18] = ((meanRssi + 100f) / 70f).coerceIn(0f, 1f)
            f[19] = (stdRssi / 20f).coerceIn(0f, 1f)
            f[20] = (((ad.txPowerDbm ?: latest.resultTxPowerDbm ?: -10) + 40f) / 60f).coerceIn(0f, 1f)
            f[21] = (pktRateHz / 15f).coerceIn(0f, 1f)
            f[22] = (spanSec / 60f).coerceIn(0f, 1f)
            f[23] = (device.receivedCount / 64f).coerceIn(0f, 1f)

            // [24..31] Environment & spam/persistence
            f[24] = (envStats.uniqueAddresses / 64f).coerceIn(0f, 1f)
            f[25] = (envStats.packetsPerSecond / 40f).coerceIn(0f, 1f)
            f[26] = envStats.unnamedRatio.coerceIn(0f, 1f)
            f[27] = envStats.dominantCompanyRatio.coerceIn(0f, 1f)
            f[28] = if (envStats.burstWarning) 1f else 0f
            f[29] = ((device.receivedCount / 25f) * (spanSec / 20f)).coerceIn(0f, 1f)
            val trend = if (rssis.size >= 6) {
                val recent = rssis.take(3).average().toFloat()
                val older = rssis.drop(3).take(3).average().toFloat()
                ((recent - older) / 20f).coerceIn(-1f, 1f)
            } else 0f
            f[30] = trend
            val ageMs = latest.ageMillis(latest.receivedElapsedNanos) ?: 5000L
            f[31] = (1f - (ageMs / 30_000f)).coerceIn(0f, 1f)

            // [32..39] 3D Orientation / Locator features
            val summary = BleSignalAnalysis.summarize(bleHistory, latest.address)
            f[32] = (summary.pairedSamples / 32f).coerceIn(0f, 1f)
            f[33] = (summary.comparableSectors.size / 12f).coerceIn(0f, 1f)
            f[34] = if (summary.repeatableCoverage) 1f else 0f
            val avgSpread = summary.sectors.takeIf { it.isNotEmpty() }?.map { it.spreadDb }?.average()?.toFloat() ?: 12f
            f[35] = (avgSpread / 20f).coerceIn(0f, 1f)
            val bestSec = summary.sectors.maxOfOrNull { it.medianDbm } ?: latestRssi
            f[36] = ((bestSec + 100f) / 70f).coerceIn(0f, 1f)
            f[37] = (summary.sectors.map { it.azimuthBin }.distinct().size / 12f).coerceIn(0f, 1f)
            val topSec = summary.sectors.firstOrNull()
            f[38] = (topSec?.x ?: 0f).coerceIn(-1f, 1f)
            f[39] = (topSec?.z ?: 0f).coerceIn(-1f, 1f)
        } else {
            f[24] = (envStats.uniqueAddresses / 64f).coerceIn(0f, 1f)
            f[25] = (envStats.packetsPerSecond / 40f).coerceIn(0f, 1f)
            f[26] = envStats.unnamedRatio.coerceIn(0f, 1f)
            f[27] = envStats.dominantCompanyRatio.coerceIn(0f, 1f)
            f[28] = if (envStats.burstWarning) 1f else 0f
        }

        // [40..55] Wi-Fi survey context
        if (wifi != null && wifi.rows.isNotEmpty()) {
            val rows = wifi.rows
            val total = rows.size.toFloat()
            f[40] = (total / 40f).coerceIn(0f, 1f)
            f[41] = rows.count { WifiValues.band(it.frequencyMhz) == "2.4 GHz" } / total
            f[42] = rows.count { WifiValues.band(it.frequencyMhz) == "5 GHz" } / total
            f[43] = rows.count { WifiValues.band(it.frequencyMhz) == "6 GHz" } / total
            f[44] = rows.count { cap -> val c = cap.capabilities.orEmpty(); !c.contains("WPA", true) && !c.contains("RSN", true) && !c.contains("SAE", true) } / total
            val maxChan = rows.mapNotNull { it.channel }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
            f[45] = (maxChan / 10f).coerceIn(0f, 1f)
            val named = rows.mapNotNull { it.ssid?.takeIf(String::isNotBlank) }
            val dupSsids = if (named.isNotEmpty()) (named.size - named.distinct().size) / named.size.toFloat() else 0f
            f[46] = dupSsids.coerceIn(0f, 1f)
            f[47] = rows.count { it.ssid.isNullOrBlank() } / total
            val conn = wifi.connections.firstOrNull()
            f[48] = (((conn?.rssiDbm ?: -75) + 100f) / 70f).coerceIn(0f, 1f)
            f[49] = ((conn?.linkSpeedMbps ?: 0) / 1200f).coerceIn(0f, 1f)
            f[53] = if (wifi.osScanThrottlingEnabled == true) 1f else 0f
            f[54] = (f[45] * 0.7f + f[46] * 0.3f).coerceIn(0f, 1f)
            f[55] = (f[44] * 0.5f + f[46] * 0.5f).coerceIn(0f, 1f)
        }

        // [56..63] Cellular context
        if (cellular != null) {
            val cells = cellular.cells?.rows.orEmpty()
            val primary = cells.firstOrNull { it.registered } ?: cells.firstOrNull()
            if (primary != null) {
                val rat = primary.rat.uppercase()
                f[56] = if (rat.contains("NR")) 1f else 0f
                f[57] = if (rat.contains("LTE")) 1f else 0f
                f[58] = if (!rat.contains("NR") && !rat.contains("LTE")) 1f else 0f
                val rsrp = primary.metrics.firstOrNull { it.name.contains("RSRP", true) }?.value ?: -105
                val rsrq = primary.metrics.firstOrNull { it.name.contains("RSRQ", true) }?.value ?: -12
                val sinr = primary.metrics.firstOrNull { it.name.contains("SINR", true) || it.name.contains("RSSNR", true) }?.value ?: 5
                f[59] = ((rsrp + 140f) / 90f).coerceIn(0f, 1f)
                f[60] = ((rsrq + 25f) / 25f).coerceIn(0f, 1f)
                f[61] = ((sinr + 10f) / 40f).coerceIn(0f, 1f)
                f[62] = (cells.size / 12f).coerceIn(0f, 1f)
                f[63] = if (cells.isNotEmpty()) cells.count { !it.registered } / cells.size.toFloat() else 0f
            }
        }
        return f
    }

    fun decodeOutput(raw16: FloatArray, latencyMs: Float, backend: TpuBackendKind): RfBrainResult {
        val logits = FloatArray(8) { raw16.getOrElse(it) { 0f } }
        val maxLogit = logits.maxOrNull() ?: 0f
        val exps = FloatArray(8) { exp((logits[it] - maxLogit).toDouble()).toFloat() }
        val sumExp = exps.sum().coerceAtLeast(1e-6f)
        val probs = ARCHETYPES.mapIndexed { idx, label -> label to (exps[idx] / sumExp) }
            .sortedByDescending { it.second }
        val top = probs.first()
        val denoisedNorm = raw16.getOrElse(12) { 0.3f }.coerceIn(0f, 1f)
        return RfBrainResult(
            topArchetype = top.first,
            topConfidence = top.second,
            archetypeScores = probs,
            bleSpamRisk = raw16.getOrElse(8) { 0f }.coerceIn(0f, 1f),
            trackerPersistenceRisk = raw16.getOrElse(9) { 0f }.coerceIn(0f, 1f),
            wifiAnomalyRisk = raw16.getOrElse(10) { 0f }.coerceIn(0f, 1f),
            cellularAnomalyRisk = raw16.getOrElse(11) { 0f }.coerceIn(0f, 1f),
            denoisedRssiDbm = (-100f + denoisedNorm * 70f).toInt().coerceIn(-100, -30),
            proximityConfidence = raw16.getOrElse(13) { 0f }.coerceIn(0f, 1f),
            directionalStability = raw16.getOrElse(14) { 0f }.coerceIn(0f, 1f),
            trendConfidence = raw16.getOrElse(15) { 0.5f }.coerceIn(0f, 1f),
            latencyMs = latencyMs,
            backend = backend
        )
    }

    /** Deterministic pure-Kotlin fallback when running in JVM unit tests or if LiteRT cannot initialize. */
    fun fallbackPredict(f: FloatArray): RfBrainResult {
        val out = FloatArray(OUTPUT_FLOATS)
        val idx = when {
            f[1] > 0.5f || f[2] > 0.5f -> 2
            f[5] > 0.5f -> 1
            f[3] > 0.5f || f[8] > 0.5f || f[9] > 0.5f -> 0
            f[6] > 0.5f -> 3
            f[7] > 0.5f || f[4] > 0.5f -> 4
            f[10] > 0.5f || f[11] > 0.5f -> 5
            f[40] > 0.25f && f[16] == 0f -> 6
            else -> 7
        }
        out[idx] = 3.0f
        out[8] = (0.45f * f[28] + 0.30f * f[25] * f[26] + 0.25f * f[13]).coerceIn(0f, 1f)
        out[9] = (0.50f * f[29] + 0.30f * maxOf(f[5], f[8]) + 0.20f * f[22]).coerceIn(0f, 1f)
        out[10] = (0.45f * f[45] + 0.30f * f[46] + 0.25f * f[44]).coerceIn(0f, 1f)
        out[11] = (0.45f * f[58] + 0.35f * (1f - f[59]) + 0.20f * (1f - f[61])).coerceIn(0f, 1f)
        out[12] = (0.65f * f[16] + 0.25f * f[18] + 0.10f * f[17]).coerceIn(0f, 1f)
        out[13] = (0.45f * f[31] + 0.30f * (1f - f[19]) + 0.25f * f[23]).coerceIn(0f, 1f)
        out[14] = (0.40f * f[34] + 0.35f * (1f - f[35]) + 0.25f * f[32]).coerceIn(0f, 1f)
        out[15] = (0.5f + 0.5f * f[30]).coerceIn(0f, 1f)
        return decodeOutput(out, latencyMs = 0.05f, backend = TpuBackendKind.FALLBACK_RULES)
    }

    private fun payloadEntropyNorm(hex: String): Float {
        if (hex.length < 4) return 0f
        val counts = IntArray(256)
        var n = 0
        var i = 0
        while (i + 1 < hex.length) {
            val hi = hex[i].digitToIntOrNull(16) ?: break
            val lo = hex[i + 1].digitToIntOrNull(16) ?: break
            counts[(hi shl 4) or lo]++
            n++
            i += 2
        }
        if (n == 0) return 0f
        var h = 0.0
        for (c in counts) {
            if (c > 0) {
                val p = c.toDouble() / n.toDouble()
                h -= p * (ln(p) / ln(2.0))
            }
        }
        return (h / 8.0).toFloat().coerceIn(0f, 1f)
    }
}

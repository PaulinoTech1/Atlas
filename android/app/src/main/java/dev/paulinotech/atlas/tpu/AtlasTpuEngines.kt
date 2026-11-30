package dev.paulinotech.atlas.tpu

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.acquisition.cellular.CellBatch
import dev.paulinotech.atlas.acquisition.cellular.CellularBandDecoder
import dev.paulinotech.atlas.acquisition.cellular.CellularIntelligenceEngine
import dev.paulinotech.atlas.acquisition.cellular.SignalReport
import dev.paulinotech.atlas.acquisition.lab.BlueTeamUiState
import dev.paulinotech.atlas.acquisition.lab.EmfUiState
import dev.paulinotech.atlas.acquisition.lab.NetOpsUiState
import dev.paulinotech.atlas.acquisition.lab.OpticalEnvUiState
import dev.paulinotech.atlas.acquisition.lab.RfDefenseAuditor
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerUiState
import dev.paulinotech.atlas.acquisition.lab.VibrationUiState
import dev.paulinotech.atlas.acquisition.wifi.WifiConnection
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation
import dev.paulinotech.atlas.acquisition.wifi.WifiRoamingSnapshot
import java.io.File
import kotlin.math.ln

@Immutable
data class TpuTriageResult(
    val engineTitle: String = "",
    val backendLabel: String = "Unloaded (0.00 mW)",
    val topLabel: String = "Idle — tap Run to infer on Tensor G5 TPU",
    val confidencePct: Int = 0,
    val primaryScoreLabel: String = "",
    val primaryScorePct: Int = 0,
    val secondaryScoreLabel: String = "",
    val secondaryScorePct: Int = 0,
    val inferenceMs: Float = 0f,
    val summaryDetail: String = "",
    val classScores: List<Pair<String, Float>> = emptyList(),
    val error: String? = null
)

/**
 * Pure feature-extraction + one-shot Tensor G5 NPU inference for Atlas's 3 newest TPU engines:
 * - TPU #4: Multi-Band Wireless RF & Security Brain (48 -> 8)
 * - TPU #5: Multi-Sensor Physical Environment & Electronics Fusion Brain (32 -> 8)
 * - TPU #6: NetOps & Blue-Team Posture Triage Brain (32 -> 8)
 * Every call strictly closes the backend in finally {} so SSWRP_TPU returns to 0.00 mW idle.
 */
object AtlasTpuEngines {
    const val WIRELESS_G5 = "tpu/atlas_wireless_tpu_g5.tflite"
    const val WIRELESS_CPU = "tpu/atlas_wireless_tpu_cpu.tflite"
    const val ENV_G5 = "tpu/atlas_env_fusion_g5.tflite"
    const val ENV_CPU = "tpu/atlas_env_fusion_cpu.tflite"
    const val NETOPS_G5 = "tpu/atlas_netops_tpu_g5.tflite"
    const val NETOPS_CPU = "tpu/atlas_netops_tpu_cpu.tflite"

    val WIRELESS_LABELS = listOf(
        "Clean Enterprise / Home RF",
        "Dense Urban Co-Channel Congestion",
        "Cell-Edge / Indoor Attenuation",
        "Rogue-AP / Evil-Twin Risk Pattern",
        "Cellular Downgrade / Isolated-Cell Anomaly",
        "High-Noise / Broadband Interference"
    )

    val ENV_LABELS = listOf(
        "Quiet Ambient / Open Air",
        "Office / LED Workspace",
        "Server Rack / Data Center Environment",
        "High-Current Power Conduit / Wiring Closet",
        "Vehicle / Transit Cabin",
        "Active Concealed Electronics / Motor Proximity"
    )

    val NETOPS_LABELS = listOf(
        "Healthy Low-Latency Hardened Stack",
        "Local Wi-Fi / LAN Gateway Bottleneck",
        "Upstream ISP / Bufferbloat Congestion",
        "DNS / TLS Handshake Latency Bottleneck",
        "Crypto / TLS Certificate Hygiene Risk",
        "Web / Email Spoofing Exposure (OWASP/DMARC)"
    )

    fun extractWirelessFeatures(
        wifiRows: List<WifiObservation>,
        wifiConn: WifiConnection?,
        roaming: WifiRoamingSnapshot?,
        cellBatch: CellBatch?,
        cellSignal: SignalReport?
    ): FloatArray {
        val f = FloatArray(48) { 0.25f }
        val wifiAudit = RfDefenseAuditor.auditWifi(wifiRows)
        val nAp = wifiRows.size.coerceAtLeast(1)
        f[0] = (wifiRows.size / 40f).coerceIn(0f, 1f)
        f[1] = wifiRows.count { (it.frequencyMhz ?: 0) in 2400..2500 }.toFloat() / nAp
        f[2] = wifiRows.count { (it.frequencyMhz ?: 0) in 5000..5900 }.toFloat() / nAp
        f[3] = wifiRows.count { (it.frequencyMhz ?: 0) >= 5925 }.toFloat() / nAp
        val rssis = wifiRows.mapNotNull { it.rssiDbm }
        val maxRssi = rssis.maxOrNull() ?: -75
        f[4] = ((maxRssi + 100f) / 60f).coerceIn(0f, 1f)
        val meanRssi = if (rssis.isNotEmpty()) rssis.average().toFloat() else -75f
        val stdRssi = if (rssis.size >= 2) kotlin.math.sqrt(rssis.map { (it - meanRssi) * (it - meanRssi) }.average()).toFloat() else 5f
        f[5] = (stdRssi / 25f).coerceIn(0f, 1f)
        f[6] = ((wifiAudit.wpa3Count + wifiAudit.wpa2Count).toFloat() / nAp).coerceIn(0f, 1f)
        f[7] = (wifiAudit.openCount.toFloat() / nAp).coerceIn(0f, 1f)
        f[8] = (wifiAudit.legacyWeakCount.toFloat() / nAp).coerceIn(0f, 1f)
        f[9] = (wifiAudit.hiddenCount.toFloat() / nAp).coerceIn(0f, 1f)
        f[10] = if (wifiAudit.findings.any { it.title.contains("Evil-Twin", true) }) 1f else 0f
        f[11] = if (wifiAudit.findings.any { it.title.contains("Multi-Vendor", true) }) 0.8f else 0f
        val maxOnSameCh = wifiRows.mapNotNull { it.channel }.groupingBy { it }.eachCount().values.maxOrNull() ?: 1
        f[12] = (maxOnSameCh / 10f).coerceIn(0f, 1f)
        f[13] = wifiRows.count { it.channelWidth.contains("80") || it.channelWidth.contains("160") || it.channelWidth.contains("320") }.toFloat() / nAp
        f[14] = wifiRows.count { it.is80211mcResponder }.toFloat() / nAp
        f[15] = (((wifiConn?.rssiDbm ?: maxRssi) + 100f) / 60f).coerceIn(0f, 1f)
        f[16] = if (roaming?.stickyClientAlert != null) 0.9f else 0.1f

        val serving = cellBatch?.rows?.firstOrNull { it.connectionStatus == 1 || it.registered }
        val neighbors = cellBatch?.rows?.filter { it !== serving && !it.registered }.orEmpty()
        val dec = serving?.let { CellularBandDecoder.decode(it) }
        val deep = cellSignal?.deepSignals?.firstOrNull()
        val rsrp = dec?.rsrpDbm ?: -95
        val rsrq = serving?.metrics?.firstOrNull { it.name.contains("RSRQ", true) }?.value ?: -11
        val sinr = cellSignal?.signals?.flatMap { it.metrics }?.firstOrNull { (it.name.contains("SINR", true) || it.name.contains("RSSNR", true)) && it.value != null }?.value
            ?: serving?.metrics?.firstOrNull { it.name.contains("SINR", true) || it.name.contains("RSSNR", true) }?.value ?: 10
        val cqi = deep?.cqiReport?.firstOrNull() ?: 10

        f[24] = when (serving?.rat) { "NR" -> 1.0f; "LTE" -> 0.55f; null -> 0.7f; else -> 0.0f }
        f[25] = ((rsrp + 135f) / 75f).coerceIn(0f, 1f)
        f[26] = ((rsrq + 25f) / 22f).coerceIn(0f, 1f)
        f[27] = ((sinr + 10f) / 40f).coerceIn(0f, 1f)
        f[28] = (cqi / 15f).coerceIn(0f, 1f)
        f[29] = if (deep?.cqiTableIndex == 2) 1f else 0.3f
        val taKm = serving?.timingAdvance?.let { if (serving.timingAdvanceIsMicros) it * 0.1499f else it * 0.0781f } ?: 1.5f
        f[30] = (taKm / 12f).coerceIn(0f, 1f)
        f[31] = (neighbors.size / 12f).coerceIn(0f, 1f)
        f[36] = 0f
        f[37] = if (serving != null && neighbors.isEmpty() && rsrp >= -78) 1f else 0f
        f[38] = if (serving != null && serving.rat !in setOf("NR", "LTE")) 1f else 0f
        return f
    }

    fun extractEnvFusionFeatures(
        emf: EmfUiState,
        thermal: ThermalPowerUiState,
        optical: OpticalEnvUiState,
        vib: VibrationUiState,
        splDb: Float?
    ): FloatArray {
        val f = FloatArray(32) { 0.2f }
        val hist = emf.historyUt
        val rippleUt = if (hist.size >= 4) {
            val mean = hist.average().toFloat()
            kotlin.math.sqrt(hist.map { (it - mean) * (it - mean) }.average()).toFloat()
        } else 0f
        f[0] = (emf.magnitudeUt / 180f).coerceIn(0f, 1f)
        f[1] = (kotlin.math.abs(emf.deltaUt) / 100f).coerceIn(0f, 1f)
        f[2] = (rippleUt / 25f).coerceIn(0f, 1f)
        f[3] = (emf.peakUt / 220f).coerceIn(0f, 1f)

        val dieC = thermal.imuDieTempC ?: thermal.baroDieTempC ?: thermal.batteryTempC ?: 30f
        f[8] = ((dieC - 20f) / 45f).coerceIn(0f, 1f)
        f[9] = (((thermal.batteryTempC ?: 28f) - 20f) / 35f).coerceIn(0f, 1f)
        f[11] = ((kotlin.math.abs(thermal.thermalGradientC ?: 1f)) / 10f).coerceIn(0f, 1f)
        f[12] = ((kotlin.math.abs(thermal.powerWatts ?: 1.5f)) / 12f).coerceIn(0f, 1f)

        val lux = (optical.lux ?: 100f).coerceAtLeast(0.1f)
        f[16] = (ln(lux + 1f) / ln(10_001f)).coerceIn(0f, 1f)
        f[17] = 0.45f
        f[18] = if (optical.lightFlickerHint.contains("flicker", true) || optical.lightFlickerHint.contains("Hz", true)) 0.65f else 0.1f
        f[19] = 0.15f
        f[20] = (((optical.pressureHpa ?: 1013f) - 950f) / 100f).coerceIn(0f, 1f)
        f[21] = 0.1f

        val spl = splDb ?: 42f
        f[24] = ((spl - 25f) / 65f).coerceIn(0f, 1f)
        f[25] = if (spl > 62f) 0.65f else 0.15f
        f[26] = ((vib.rmsMs2 / 9.81f) / 0.35f).coerceIn(0f, 1f)
        f[27] = if (vib.dominantHz in 8f..45f) 0.7f else 0.15f
        return f
    }

    fun extractNetOpsFeatures(netOps: NetOpsUiState, blueTeam: BlueTeamUiState): FloatArray {
        val f = FloatArray(32) { 0.15f }
        val sl = netOps.splitLatency
        val wf = netOps.waterfall
        f[0] = ((sl.gatewayAvgMs ?: 5.0) / 50.0).toFloat().coerceIn(0f, 1f)
        f[1] = ((sl.gatewayJitterMs ?: 2.0) / 25.0).toFloat().coerceIn(0f, 1f)
        f[2] = (sl.gatewayLossPct / 100f).coerceIn(0f, 1f)
        f[3] = ((sl.ispAvgMs ?: 25.0) / 150.0).toFloat().coerceIn(0f, 1f)
        f[4] = ((sl.ispJitterMs ?: 5.0) / 50.0).toFloat().coerceIn(0f, 1f)
        f[5] = (sl.ispLossPct / 100f).coerceIn(0f, 1f)

        f[8] = ((wf.dnsMs ?: 25L) / 300f).coerceIn(0f, 1f)
        f[9] = ((wf.tcpMs ?: 25L) / 250f).coerceIn(0f, 1f)
        f[10] = ((wf.tlsMs ?: 60L) / 350f).coerceIn(0f, 1f)
        f[11] = ((wf.ttfbMs ?: 60L) / 400f).coerceIn(0f, 1f)

        val tlsScore = (blueTeam.tls.score ?: 90) / 100f
        val httpScore = (blueTeam.http.score ?: 85) / 100f
        val dnsScore = (blueTeam.dns.score ?: 85) / 100f
        val postureScore = (if (blueTeam.posture.score > 0) blueTeam.posture.score else 90) / 100f
        f[16] = tlsScore.coerceIn(0f, 1f)
        f[17] = httpScore.coerceIn(0f, 1f)
        f[18] = dnsScore.coerceIn(0f, 1f)
        f[19] = postureScore.coerceIn(0f, 1f)
        f[20] = (kotlin.math.abs(netOps.ntp.offsetMs ?: 20L) / 1000f).coerceIn(0f, 1f)
        f[21] = if ((blueTeam.tls.daysRemaining ?: 90L) < 21L || blueTeam.tls.protocol?.contains("1.0") == true) 1f else 0f
        f[22] = if (tlsScore < 0.65f) 0.9f else 0f
        f[23] = if (httpScore < 0.60f || dnsScore < 0.60f) 0.9f else 0f
        return f
    }

    fun runOneShot(
        context: Context,
        engineTitle: String,
        g5Asset: String,
        cpuAsset: String,
        cachePrefix: String,
        features: FloatArray,
        labels: List<String>,
        primaryScoreLabel: String,
        secondaryScoreLabel: String
    ): TpuTriageResult {
        val app = context.applicationContext
        val g5 = ensureAsset(app, g5Asset, "${cachePrefix}_g5.tflite")
        val cpu = ensureAsset(app, cpuAsset, "${cachePrefix}_cpu.tflite")
        val backend = LiteRtGenericTpuBackend()
        return try {
            if (!backend.open(app, g5.absolutePath, cpu.absolutePath)) {
                return TpuTriageResult(engineTitle = engineTitle, error = "Unable to open TPU/CPU model ($g5Asset)")
            }
            val out = FloatArray(8)
            backend.run(features, out) // warm-up
            val t0 = SystemClock.elapsedRealtimeNanos()
            val ok = backend.run(features, out)
            val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            if (!ok) return TpuTriageResult(engineTitle = engineTitle, error = "Inference failed")

            val pairs = labels.indices.map { i -> labels[i] to out[i].coerceIn(0f, 1f) }
                .sortedByDescending { it.second }
            val top = pairs.first()
            val p1 = (out[6].coerceIn(0f, 1f) * 100f).toInt()
            val p2 = (out[7].coerceIn(0f, 1f) * 100f).toInt()

            TpuTriageResult(
                engineTitle = engineTitle,
                backendLabel = backend.kind.label,
                topLabel = top.first,
                confidencePct = (top.second * 100f).toInt(),
                primaryScoreLabel = primaryScoreLabel,
                primaryScorePct = p1,
                secondaryScoreLabel = secondaryScoreLabel,
                secondaryScorePct = p2,
                inferenceMs = ms,
                summaryDetail = "${top.first} (${(top.second * 100).toInt()}%) · $primaryScoreLabel $p1% · $secondaryScoreLabel $p2% · ${"%.2f".format(ms)} ms on ${backend.kind.label} (unloaded to 0.00 mW)",
                classScores = pairs
            )
        } catch (e: Exception) {
            TpuTriageResult(engineTitle = engineTitle, error = e.message ?: e.javaClass.simpleName)
        } finally {
            backend.close()
        }
    }

    fun ensureAsset(app: Context, assetPath: String, fileName: String): File {
        val dir = File(app.filesDir, "atlas_tpu").apply { mkdirs() }
        val dst = File(dir, fileName)
        if (dst.exists() && dst.length() > 1024L) return dst
        try {
            app.assets.open(assetPath).use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } }
        } catch (_: Exception) { }
        return dst
    }
}

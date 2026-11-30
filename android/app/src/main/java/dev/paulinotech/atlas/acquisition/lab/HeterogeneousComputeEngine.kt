package dev.paulinotech.atlas.acquisition.lab

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import dev.paulinotech.atlas.tpu.AtlasRfBrain
import dev.paulinotech.atlas.tpu.AtlasTpuEngines
import dev.paulinotech.atlas.tpu.LiteRtGenericTpuBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Immutable
data class CpuCoreFreq(
    val coreIndex: Int,
    val cluster: String,
    val curMhz: Int,
    val maxMhz: Int
)

@Immutable
data class TpuVsCpuRow(
    val engineName: String,
    val npuBackend: String,
    val npuP50Ms: Float,
    val cpuP50Ms: Float,
    val npuInfPerSec: Int,
    val speedupX: Float
)

@Immutable
data class CpuComputeResult(
    val running: Boolean = false,
    val status: String = "Benchmarks all 8 Tensor G5 ARMv9 CPU cores: Parallel 4096-pt FFT DSP + Hardware AES-256-GCM & SHA-256.",
    val cores: List<CpuCoreFreq> = emptyList(),
    val fft1CoreFftsPerSec: Int? = null,
    val fftMultiCoreFftsPerSec: Int? = null,
    val sha256MbPerSec: Float? = null,
    val aesGcmMbPerSec: Float? = null,
    val summary: String = ""
)

@Immutable
data class ParallelLanHost(
    val ip: String,
    val openPorts: List<Int>,
    val fastestRttMs: Long
)

@Immutable
data class ParallelLanSweepResult(
    val running: Boolean = false,
    val status: String = "Uses all 8 CPU cores to sweep your active /24 subnet across IT ports (22/80/443/445/3389/8080/9100) in ~2s.",
    val subnetPrefix: String = "",
    val elapsedMs: Long = 0L,
    val hosts: List<ParallelLanHost> = emptyList(),
    val error: String? = null
)

@Immutable
data class ComputeCenterUiState(
    val duelRunning: Boolean = false,
    val duelStatus: String = "Runs ALL 6 Tensor G5 TPU models head-to-head against ARMv9 CPU XNNPACK, then releases the models.",
    val duelRows: List<TpuVsCpuRow> = emptyList(),
    val duelSummary: String = "",
    val cpuBench: CpuComputeResult = CpuComputeResult(),
    val fastSweep: ParallelLanSweepResult = ParallelLanSweepResult()
)

/**
 * Pure-Kotlin 1D Kalman Filter for jitter-free RF RSSI & RTT latency smoothing on CPU worker threads.
 */
class KalmanSignalFilter(
    private val processNoiseQ: Double = 0.25,
    private val measurementNoiseR: Double = 4.0
) {
    private var initialized = false
    var estimate: Double = 0.0
        private set
    private var errorCovarianceP: Double = 1.0

    fun update(measurement: Double): Double {
        if (!initialized) {
            estimate = measurement
            errorCovarianceP = 1.0
            initialized = true
            return estimate
        }
        val predictedP = errorCovarianceP + processNoiseQ
        val gainK = predictedP / (predictedP + measurementNoiseR)
        estimate += gainK * (measurement - estimate)
        errorCovarianceP = (1.0 - gainK) * predictedP
        return estimate
    }

    fun reset() {
        initialized = false
        estimate = 0.0
        errorCovarianceP = 1.0
    }
}

/**
 * Heterogeneous Tensor G5 Compute Engine:
 * - Reads live 8-core ARMv9 CPU cluster clocks (Little / Mid / Prime)
 * - Runs Head-to-Head 6-Engine Tensor G5 NPU vs ARMv9 CPU XNNPACK Duel
 * - Runs 8-Core Parallel 4096-pt Radix-2 FFT + Hardware AES-256-GCM & SHA-256 Crypto Suite
 * - Runs 8-Core Parallel /24 Fast Subnet & IT-Port Sweeper
 */
object HeterogeneousComputeEngine {

    fun readCpuTopology(): List<CpuCoreFreq> {
        val count = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)
        val raw = (0 until count).map { idx ->
            val cur = readIntFile("/sys/devices/system/cpu/cpu$idx/cpufreq/scaling_cur_freq")?.div(1000) ?: 0
            val max = readIntFile("/sys/devices/system/cpu/cpu$idx/cpufreq/cpuinfo_max_freq")?.div(1000) ?: 0
            Triple(idx, cur, max)
        }
        val distinctMax = raw.map { it.third }.filter { it > 0 }.distinct().sorted()
        return raw.map { (idx, cur, max) ->
            val cluster = when {
                distinctMax.size >= 3 && max == distinctMax.last() -> "Prime (X4)"
                distinctMax.size >= 3 && max == distinctMax.first() -> "Little (A520)"
                distinctMax.size >= 2 && max == distinctMax.last() -> "Prime"
                distinctMax.size >= 2 && max == distinctMax.first() -> "Little"
                else -> "Mid (A725)"
            }
            CpuCoreFreq(idx, cluster, cur, max)
        }
    }

    /** Head-to-head 6-Engine Tensor G5 NPU vs ARMv9 CPU XNNPACK Duel (releases all six models afterwards). */
    suspend fun runSixEngineTpuVsCpuDuel(context: Context, iterations: Int = 40): Triple<String, String, List<TpuVsCpuRow>> =
        withContext(Dispatchers.Default) {
            val app = context.applicationContext
            val batMgr = app.getSystemService(BatteryManager::class.java)
            val curBefore = try { batMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) } catch (_: Exception) { null }
            val totalT0 = SystemClock.elapsedRealtime()

            data class Spec(val name: String, val g5: String, val cpu: String, val cache: String, val inLen: Int, val outLen: Int)
            val specs = listOf(
                Spec("1. RF Signature Brain (32→10)", AtlasRfBrain.G5_ASSET, AtlasRfBrain.CPU_ASSET, "atlas_rf_brain", 32, 10),
                Spec("2. Ultrasonic Acoustic (64→8)", AcousticSpectrumMath.G5_ASSET, AcousticSpectrumMath.CPU_ASSET, "atlas_audio", 64, 8),
                Spec("3. Mechanical Vib IMU (64→8)", VibrationFftAnalyzer.G5_ASSET, VibrationFftAnalyzer.CPU_ASSET, "atlas_vib_v2", 64, 8),
                Spec("4. Wireless Wi-Fi/Cell (48→8)", AtlasTpuEngines.WIRELESS_G5, AtlasTpuEngines.WIRELESS_CPU, "atlas_wireless_tpu", 48, 8),
                Spec("5. Multi-Sensor Fusion (32→8)", AtlasTpuEngines.ENV_G5, AtlasTpuEngines.ENV_CPU, "atlas_env_fusion", 32, 8),
                Spec("6. NetOps/Sec Triage (32→8)", AtlasTpuEngines.NETOPS_G5, AtlasTpuEngines.NETOPS_CPU, "atlas_netops_tpu", 32, 8)
            )

            val rows = mutableListOf<TpuVsCpuRow>()
            for (spec in specs) {
                val g5File = AtlasTpuEngines.ensureAsset(app, spec.g5, "${spec.cache}_g5.tflite")
                val cpuFile = AtlasTpuEngines.ensureAsset(app, spec.cpu, "${spec.cache}_cpu.tflite")
                val x = FloatArray(spec.inLen) { 0.35f + (it % 5) * 0.1f }
                val y = FloatArray(spec.outLen)

                // NPU run
                var npuP50 = 0f
                var npuKind = TpuBackendKind.UNLOADED
                val npuBackend = LiteRtGenericTpuBackend()
                try {
                    if (npuBackend.open(app, g5File.absolutePath, cpuFile.absolutePath)) {
                        npuKind = npuBackend.kind
                        repeat(5) { npuBackend.run(x, y) }
                        npuP50 = medianMs(iterations) { npuBackend.run(x, y) }
                    }
                } finally {
                    npuBackend.close()
                }

                // Explicit CPU XNNPACK run for apples-to-apples comparison
                var cpuP50 = 0f
                val cpuBackend = LiteRtGenericTpuBackend()
                try {
                    if (cpuBackend.openCpuOnly(app, cpuFile.absolutePath)) {
                        repeat(5) { cpuBackend.run(x, y) }
                        cpuP50 = medianMs(iterations) { cpuBackend.run(x, y) }
                    }
                } finally {
                    cpuBackend.close()
                }

                val ips = if (npuP50 > 0.001f) (1000f / npuP50).toInt() else 0
                val speedup = if (npuP50 > 0.001f && cpuP50 > 0f) cpuP50 / npuP50 else 1f
                rows += TpuVsCpuRow(spec.name, npuKind.label, npuP50, cpuP50, ips, speedup)
            }

            val elapsed = SystemClock.elapsedRealtime() - totalT0
            val curAfter = try { batMgr?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) } catch (_: Exception) { null }
            val deltaMa = if (curBefore != null && curAfter != null && curBefore != Int.MIN_VALUE && curAfter != Int.MIN_VALUE) {
                " · ΔI ${"%.0f".format(abs(curAfter - curBefore) / 1000f)} mA"
            } else ""
            val npuCount = rows.count { it.npuBackend.contains("Tensor G5") }
            val meanNpu = rows.map { it.npuP50Ms }.filter { it > 0f }.average().toFloat()
            val meanCpu = rows.map { it.cpuP50Ms }.filter { it > 0f }.average().toFloat()

            val status = "Completed ${rows.size * iterations * 2} NPU+CPU inferences in ${elapsed} ms — all 6 TPUs unloaded (model released)"
            val summary = "$npuCount/6 on Tensor G5 NPU · Mean NPU ${"%.2f".format(meanNpu)} ms vs CPU ${"%.2f".format(meanCpu)} ms$deltaMa"
            Triple(status, summary, rows)
        }

    /** 8-Core ARMv9 CPU DSP (4096-pt Radix-2 FFT) & Hardware Crypto (SHA-256 + AES-256-GCM) Benchmark. */
    suspend fun runCpuComputeSuite(): CpuComputeResult = withContext(Dispatchers.Default) {
        val cores = readCpuTopology()
        val nThreads = cores.size.coerceIn(1, 8)

        // 1. Single-core 4096-pt FFT throughput
        val fftRounds = 60
        val t1 = SystemClock.elapsedRealtimeNanos()
        runFftWorkload(fftRounds)
        val dt1Sec = ((SystemClock.elapsedRealtimeNanos() - t1) / 1e9).coerceAtLeast(1e-4)
        val fft1Core = (fftRounds / dt1Sec).toInt()

        // 2. Multi-core parallel 4096-pt FFT across all CPU cores
        val tMulti = SystemClock.elapsedRealtimeNanos()
        coroutineScope {
            (0 until nThreads).map {
                async(Dispatchers.Default) { runFftWorkload(fftRounds) }
            }.awaitAll()
        }
        val dtMultiSec = ((SystemClock.elapsedRealtimeNanos() - tMulti) / 1e9).coerceAtLeast(1e-4)
        val fftMulti = ((fftRounds * nThreads) / dtMultiSec).toInt()

        // 3. Hardware ARMv8/v9 Crypto SHA-256 throughput (32 MiB across cores)
        val block = ByteArray(1024 * 1024) { (it * 31).toByte() }
        val tSha = SystemClock.elapsedRealtimeNanos()
        coroutineScope {
            (0 until nThreads).map {
                async(Dispatchers.Default) {
                    val md = MessageDigest.getInstance("SHA-256")
                    repeat(8) { md.update(block) }
                    md.digest()
                }
            }.awaitAll()
        }
        val shaSec = ((SystemClock.elapsedRealtimeNanos() - tSha) / 1e9).coerceAtLeast(1e-4)
        val shaMbPerSec = ((nThreads * 8.0) / shaSec).toFloat()

        // 4. Hardware ARMv8/v9 AES-256-GCM throughput (multi-core)
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val keySpec = SecretKeySpec(keyBytes, "AES")
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val aesBlock = ByteArray(512 * 1024) { (it * 17).toByte() }
        val tAes = SystemClock.elapsedRealtimeNanos()
        try {
            coroutineScope {
                (0 until nThreads).map { worker ->
                    async(Dispatchers.Default) {
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        val localIv = iv.copyOf().also { it[0] = worker.toByte() }
                        try {
                            repeat(8) { r ->
                                localIv[1] = r.toByte()
                                cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, localIv))
                                cipher.doFinal(aesBlock)
                            }
                        } finally {
                            localIv.fill(0)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            keyBytes.fill(0)
            iv.fill(0)
        }
        val aesSec = ((SystemClock.elapsedRealtimeNanos() - tAes) / 1e9).coerceAtLeast(1e-4)
        val aesMbPerSec = ((nThreads * 4.0) / aesSec).toFloat()

        val scale = if (fft1Core > 0) fftMulti.toFloat() / fft1Core else 1f
        val liveCores = readCpuTopology()
        CpuComputeResult(
            running = false,
            status = "$nThreads-core ARMv9 CPU suite complete (${"%.1f".format(scale)}× FFT scaling)",
            cores = liveCores,
            fft1CoreFftsPerSec = fft1Core,
            fftMultiCoreFftsPerSec = fftMulti,
            sha256MbPerSec = shaMbPerSec,
            aesGcmMbPerSec = aesMbPerSec,
            summary = "4096-pt FFT: $fftMulti/s ($nThreads cores, ${"%.1f".format(scale)}×) · SHA-256: ${"%.0f".format(shaMbPerSec)} MB/s · AES-256-GCM: ${"%.0f".format(aesMbPerSec)} MB/s"
        )
    }

    /** 8-Core Parallel Fast /24 LAN Subnet & IT-Port Sweeper (~1.5–2.5s for 254 hosts!). */
    suspend fun runFastParallelLanSweep(context: Context): ParallelLanSweepResult = withContext(Dispatchers.IO) {
        try { dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("8-Core LAN Sweep") } catch (e: SecurityException) {
            return@withContext ParallelLanSweepResult(status = "Blocked by App TX/Net Lock", error = e.message)
        }
        val (_, localIp) = NetOpsNetworkEngine.detectGatewayAndLocalIp(context)
        if (localIp == null) {
            return@withContext ParallelLanSweepResult(error = "Connect to Wi-Fi with an IPv4 address to sweep your local /24 subnet.")
        }
        val prefix = localIp.substringBeforeLast('.')
        val ports = listOf(80, 443, 22, 445, 3389, 8080, 9100)
        val targets = (1..254).map { "$prefix.$it" }
        runFastParallelSweepTargets(
            subnetPrefix = "$prefix.0/24",
            targets = targets,
            ports = ports
        )
    }

    /**
     * Guarded parallel TCP sweep that re-checks App TX/Net Lock AND coroutine cancellation BEFORE EVERY SINGLE
     * TCP connect attempt, ensuring toggling the lock mid-sweep stops all remaining probes immediately.
     */
    internal suspend fun runFastParallelSweepTargets(
        subnetPrefix: String,
        targets: List<String>,
        ports: List<Int>,
        connectProbe: (String, Int) -> Long? = { ip, port ->
            val pt0 = SystemClock.elapsedRealtime()
            try {
                dev.paulinotech.atlas.security.AtlasSecurityGuards.createDirectSocket().use { s ->
                    s.connect(InetSocketAddress(ip, port), 160)
                }
                (SystemClock.elapsedRealtime() - pt0).coerceAtLeast(1L)
            } catch (_: Exception) {
                null
            }
        }
    ): ParallelLanSweepResult = withContext(Dispatchers.IO) {
        try { dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("8-Core LAN Sweep") } catch (e: SecurityException) {
            return@withContext ParallelLanSweepResult(running = false, status = "Blocked by App TX/Net Lock", error = e.message)
        }
        val t0 = System.nanoTime()
        val found = mutableListOf<ParallelLanHost>()
        val chunkSize = ((targets.size + 31) / 32).coerceAtLeast(1)
        val chunks = targets.chunked(chunkSize)

        val results = try {
            coroutineScope {
                chunks.map { chunk ->
                    async(Dispatchers.IO) {
                        val localFound = mutableListOf<ParallelLanHost>()
                        for (ip in chunk) {
                            coroutineContext.ensureActive()
                            dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("8-Core LAN Sweep")
                            val open = mutableListOf<Int>()
                            var bestRtt = Long.MAX_VALUE
                            for (port in ports) {
                                coroutineContext.ensureActive()
                                dev.paulinotech.atlas.security.AtlasSecurityGuards.assertNetworkAllowed("8-Core LAN Sweep")
                                val rtt = connectProbe(ip, port)
                                if (rtt != null) {
                                    open += port
                                    if (rtt < bestRtt) bestRtt = rtt
                                }
                            }
                            if (open.isNotEmpty()) {
                                localFound += ParallelLanHost(ip, open, bestRtt)
                            }
                        }
                        localFound
                    }
                }.awaitAll().flatten()
            }
        } catch (sec: SecurityException) {
            return@withContext ParallelLanSweepResult(
                running = false,
                status = "Stopped immediately by App TX/Net Lock",
                subnetPrefix = subnetPrefix,
                error = sec.message
            )
        }
        found.addAll(results.sortedBy { it.ip.substringAfterLast('.').toIntOrNull() ?: 999 })
        val elapsed = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        ParallelLanSweepResult(
            running = false,
            status = "Swept $subnetPrefix (${targets.size * ports.size} TCP probes) in ${"%.2f".format(elapsed / 1000f)}s · ${found.size} active service host(s)",
            subnetPrefix = subnetPrefix,
            elapsedMs = elapsed,
            hosts = found
        )
    }

    /** In-place iterative Cooley-Tukey Radix-2 FFT (4096 points). */
    fun radix2Fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n ushr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len ushr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun runFftWorkload(rounds: Int) {
        val n = 4096
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        repeat(rounds) { r ->
            for (i in 0 until n) {
                re[i] = sin(2.0 * PI * (12 + (r % 7)) * i / n)
                im[i] = 0.0
            }
            radix2Fft(re, im)
        }
    }

    private inline fun medianMs(n: Int, block: () -> Boolean): Float {
        val times = DoubleArray(n)
        for (i in 0 until n) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            block()
            times[i] = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
        }
        times.sort()
        return times[n / 2].toFloat()
    }

    private fun readIntFile(path: String): Int? = try {
        File(path).takeIf { it.canRead() }?.readText()?.trim()?.toIntOrNull()
    } catch (_: Exception) { null }
}

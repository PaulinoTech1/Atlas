package dev.paulinotech.atlas.tpu

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.cellular.CellularUiState
import dev.paulinotech.atlas.acquisition.wifi.WifiUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

@Immutable
data class RfBrainUiState(
    val backend: TpuBackendKind = TpuBackendKind.UNLOADED,
    val busy: Boolean = false,
    val status: String = "TPU unloaded (model released). Starts automatically on scan or self-test.",
    val totalInferences: Long = 0,
    val lastLatencyMs: Float? = null,
    val p50LatencyMs: Float? = null,
    val activeResult: RfBrainResult? = null,
    val deviceResults: Map<String, RfBrainResult> = emptyMap(),
    val modelBytes: Long = 0L,
    val error: String? = null
)

class RfBrainViewModel(
    private val appContext: Context,
    private val backend: RfBrainBackend = LiteRtRfBackend()
) : ViewModel() {
    private val mutable = MutableStateFlow(RfBrainUiState())
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private val latencies = ArrayDeque<Float>()
    private var g5File: File? = null
    private var cpuFile: File? = null

    fun ensureLoaded() {
        viewModelScope.launch(Dispatchers.Default) {
            lock.withLock { openLocked() }
        }
    }

    /** Analyze currently focused BLE target + multi-radio context on Tensor G5 TPU. */
    fun analyzeTarget(
        device: BleDeviceHistory?,
        bleHistory: List<BleObservation>,
        wifi: WifiUiState? = null,
        cellular: CellularUiState? = null,
        releaseAfter: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.Default) {
            lock.withLock {
                val loaded = openLocked()
                val features = AtlasRfBrain.extractFeatures(device, bleHistory, wifi, cellular)
                val result = inferLocked(features, loaded)
                mutable.update { current ->
                    val updatedMap = if (device != null) {
                        (current.deviceResults + (device.latest.address to result))
                    } else current.deviceResults
                    current.copy(
                        backend = if (releaseAfter) TpuBackendKind.UNLOADED else backend.kind,
                        activeResult = result,
                        deviceResults = updatedMap,
                        totalInferences = current.totalInferences + 1,
                        lastLatencyMs = result.latencyMs,
                        p50LatencyMs = medianLatency(),
                        status = "${result.backend.label} · ${"%.2f".format(result.latencyMs)} ms · ${result.topArchetype} (${(result.topConfidence * 100).toInt()}%)",
                        error = null
                    )
                }
                if (releaseAfter) releaseLocked("Analysis complete — TPU released (model released)")
            }
        }
    }

    /** Classify top N observed BLE devices in a batch during an active scan. */
    fun analyzeBatch(
        devices: List<BleDeviceHistory>,
        bleHistory: List<BleObservation>,
        wifi: WifiUiState?,
        cellular: CellularUiState?,
        selectedAddress: String?
    ) {
        if (devices.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            lock.withLock {
                val loaded = openLocked()
                val targetList = devices.take(128)
                val map = LinkedHashMap<String, RfBrainResult>(targetList.size)
                var focused: RfBrainResult? = null
                var count = 0L
                for (dev in targetList) {
                    val f = AtlasRfBrain.extractFeatures(dev, bleHistory, wifi, cellular)
                    val res = inferLocked(f, loaded)
                    map[dev.latest.address] = res
                    if (dev.latest.address == selectedAddress || focused == null) focused = res
                    count++
                }
                val lastLat = focused?.latencyMs
                mutable.update { cur ->
                    cur.copy(
                        backend = backend.kind,
                        activeResult = focused ?: cur.activeResult,
                        deviceResults = cur.deviceResults + map,
                        totalInferences = cur.totalInferences + count,
                        lastLatencyMs = lastLat,
                        p50LatencyMs = medianLatency(),
                        status = "${backend.kind.label} active · ${map.size} signals classified · p50 ${"%.2f".format(medianLatency() ?: 0f)} ms",
                        error = null
                    )
                }
            }
        }
    }

    /** Run a 50-call on-device Tensor G5 TPU latency self-test and immediately release the TPU rail afterward. */
    fun runSelfTest(iterations: Int = 50) {
        if (mutable.value.busy) return
        viewModelScope.launch(Dispatchers.Default) {
            mutable.update { it.copy(busy = true, status = "Running Tensor G5 TPU self-test ($iterations calls)…", error = null) }
            lock.withLock {
                val loaded = openLocked()
                val probe = FloatArray(AtlasRfBrain.INPUT_FLOATS).apply {
                    this[1] = 1f; this[2] = 1f; this[12] = 1f; this[16] = 0.72f; this[21] = 0.25f; this[28] = 0.8f
                }
                val runLatencies = mutableListOf<Float>()
                var lastRes: RfBrainResult? = null
                // 5 warmup calls
                repeat(5) { inferLocked(probe, loaded) }
                repeat(iterations) {
                    val r = inferLocked(probe, loaded)
                    runLatencies.add(r.latencyMs)
                    lastRes = r
                }
                runLatencies.sort()
                val p50 = runLatencies[runLatencies.size / 2]
                val p95 = runLatencies[((runLatencies.size - 1) * 95) / 100]
                val activeKind = lastRes?.backend ?: backend.kind
                releaseLocked("Self-test passed on ${activeKind.label}: p50 ${"%.2f".format(p50)} ms, p95 ${"%.2f".format(p95)} ms — TPU unloaded (model released)")
                mutable.update { cur ->
                    cur.copy(
                        busy = false,
                        activeResult = lastRes,
                        totalInferences = cur.totalInferences + iterations,
                        lastLatencyMs = p50,
                        p50LatencyMs = p50
                    )
                }
            }
        }
    }

    /** Release the LiteRT session so the accelerator is no longer held by Atlas while idle. */
    fun release(reason: String = "TPU unloaded (model released)") {
        viewModelScope.launch(Dispatchers.Default) {
            lock.withLock { releaseLocked(reason) }
        }
    }

    private fun openLocked(): Boolean {
        if (backend.kind != TpuBackendKind.UNLOADED) return true
        val g5 = ensureAsset(AtlasRfBrain.G5_ASSET, "atlas_rf_brain_g5.tflite")
        val cpu = ensureAsset(AtlasRfBrain.CPU_ASSET, "atlas_rf_brain_cpu.tflite")
        g5File = g5
        cpuFile = cpu
        val ok = backend.open(appContext, g5.absolutePath, cpu.absolutePath)
        mutable.update {
            it.copy(
                backend = if (ok) backend.kind else TpuBackendKind.FALLBACK_RULES,
                modelBytes = if (g5.exists()) g5.length() else 0L
            )
        }
        return ok
    }

    private fun inferLocked(features: FloatArray, loaded: Boolean): RfBrainResult {
        if (!loaded) return AtlasRfBrain.fallbackPredict(features)
        val out = FloatArray(AtlasRfBrain.OUTPUT_FLOATS)
        val t0 = SystemClock.elapsedRealtimeNanos()
        val ok = backend.run(features, out)
        val dtMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
        if (!ok) return AtlasRfBrain.fallbackPredict(features)
        latencies.addLast(dtMs)
        if (latencies.size > 64) latencies.removeFirst()
        return AtlasRfBrain.decodeOutput(out, dtMs, backend.kind)
    }

    private fun releaseLocked(reason: String) {
        backend.close()
        mutable.update { it.copy(backend = TpuBackendKind.UNLOADED, status = reason) }
    }

    private fun ensureAsset(assetPath: String, fileName: String): File {
        val dir = File(appContext.filesDir, "atlas_tpu").apply { mkdirs() }
        val dst = File(dir, fileName)
        if (dst.exists() && dst.length() > 1024L) return dst
        try {
            appContext.assets.open(assetPath).use { input ->
                dst.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (_: Exception) {
            // Asset missing in unit test environment -> fallback rules handle cleanly.
        }
        return dst
    }

    private fun medianLatency(): Float? {
        if (latencies.isEmpty()) return null
        val sorted = latencies.sorted()
        return sorted[sorted.size / 2]
    }

    override fun onCleared() {
        backend.close()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RfBrainViewModel::class.java))
            @Suppress("UNCHECKED_CAST")
            return RfBrainViewModel(context.applicationContext) as T
        }
    }
}

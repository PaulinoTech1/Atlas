package dev.paulinotech.atlas.acquisition.optical

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import dev.paulinotech.atlas.acquisition.optical.model.ExtractedIdentifier
import dev.paulinotech.atlas.acquisition.optical.model.FrameQualityMetrics
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.HardwareDetectionResult
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierKind
import dev.paulinotech.atlas.acquisition.optical.model.NormalizedBoundingBox
import dev.paulinotech.atlas.acquisition.optical.model.OpticalBenchmarkRow
import dev.paulinotech.atlas.acquisition.optical.model.ProvenanceState
import dev.paulinotech.atlas.tpu.AtlasTpuEngines
import dev.paulinotech.atlas.tpu.LiteRtGenericTpuBackend
import dev.paulinotech.atlas.tpu.TpuBackendKind
import java.util.Locale

data class BackendVerificationStatus(
    val activeBackend: String,
    val verifiedHardwareTpu: Boolean,
    val modelVersion: String,
    val detail: String
)

/**
 * Honest physical hardware classification & Tensor G5 backend verification engine.
 *
 * Architectural honesty guarantees (Directive §5 & §7):
 * - Does NOT claim recognition of exact equipment models from raw pixels without a validated pretrained model.
 * - Explicitly discloses when no 18-class pretrained hardware detector `.tflite` is bundled, falling back
 *   to deterministic label-cue + visual-structure classification on CPU (and returning [HardwareCategory.UNKNOWN]
 *   whenever evidence is insufficient).
 * - Verifies actual Tensor G5 LiteRT runtime execution via [LiteRtGenericTpuBackend] rather than reporting TPU
 *   merely because a delegate was requested.
 */
object AssetClassificationEngine {

    const val MODEL_VERSION_CPU_FUSION = "atlas-oai-cue-struct-v1 (no pretrained 18-class vision model bundled)"
    const val MODEL_VERSION_LITERT_CHECK = "litert-2.3.2-tpu-verified-env"

    private data class CategoryCueRule(
        val category: HardwareCategory,
        val strongTokens: List<String>,
        val weakTokens: List<String>
    )

    private val CATEGORY_RULES = listOf(
        CategoryCueRule(
            HardwareCategory.ETHERNET_SWITCH,
            listOf("switch", "catalyst", "usw-", "usw ", "sg300", "sg350", "gs108", "gs308", "tl-sg", "crs3", "css3", "24p", "48p", "poe switch", "managed switch"),
            listOf("24-port", "16-port", "8-port", "48-port", "gigabit", "layer 2", "l2/l3")
        ),
        CategoryCueRule(
            HardwareCategory.ROUTER,
            listOf("router", "edgerouter", "udm", "udm-pro", "rb5009", "hex ", "ccr2", "isr4", "gateway", "mikrotik rb", "routerboard"),
            listOf("wan", "lan1", "routing", "nat")
        ),
        CategoryCueRule(
            HardwareCategory.WIRELESS_AP,
            listOf("access point", "u6-", "u7-", "uap-", "aironet", "mr36", "mr46", "ap-5", "ap-6", "eap6", "eap2", "wap", "unifi ap"),
            listOf("802.11ax", "802.11be", "wi-fi 6", "wi-fi 7", "ssid", "2.4g/5g")
        ),
        CategoryCueRule(
            HardwareCategory.FIREWALL,
            listOf("firewall", "fortigate", "pa-440", "pa-220", "asa 5", "firepower", "opnsense", "pfsense", "netgate", "sonicwall", "watchguard"),
            listOf("utm", "ngfw", "security appliance")
        ),
        CategoryCueRule(
            HardwareCategory.MODEM,
            listOf("modem", "surfboard", "sb8200", "s33", "docsis", "ont ", "gpon", "xgs-pon", "cm1000", "cm2000", "mb8611"),
            listOf("coax", "cable", "dsl", "hfc mac", "cm mac")
        ),
        CategoryCueRule(
            HardwareCategory.SERVER,
            listOf("poweredge", "proliant", "thinksystem", "supermicro", "rackstation", "diskstation", "idrac", "ilo ", "ipmi", "bmc "),
            listOf("xeon", "epyc", "1u", "2u", "server")
        ),
        CategoryCueRule(
            HardwareCategory.NETWORK_INTERFACE_CARD,
            listOf("x710", "i350", "i225", "i226", "connectx", "mlx", "nic ", "network adapter", "pcie ethernet"),
            listOf("10gbe", "2.5gbe", "dual port")
        ),
        CategoryCueRule(
            HardwareCategory.RASPBERRY_PI,
            listOf("raspberry pi", "rpi 4", "rpi 5", "rpi4", "rpi5", "cm4", "cm5", "pi zero", "bcm2711", "bcm2712"),
            listOf("gpio", "raspberry")
        ),
        CategoryCueRule(
            HardwareCategory.ARDUINO,
            listOf("arduino", "uno r3", "uno r4", "mega 2560", "nano ", "atmega328p", "leonardo"),
            listOf("icsp", "aref", "scl/sda")
        ),
        CategoryCueRule(
            HardwareCategory.EMBEDDED_DEV_BOARD,
            listOf("esp32", "esp8266", "nrf52840", "nrf52", "stm32", "devkit", "feather", "teensy", "micro:bit", "flipper", "pico"),
            listOf("uart", "jtag", "swd", "mcu", "ble soc")
        ),
        CategoryCueRule(
            HardwareCategory.SFP_MODULE,
            listOf("sfp+", "sfp28", "qsfp", "10gbase-sr", "10gbase-lr", "1000base-sx", "1000base-lx", "transceiver", "850nm", "1310nm"),
            listOf("sfp", "class 1 laser", "21 cfr")
        ),
        CategoryCueRule(
            HardwareCategory.FIBER_CONNECTOR,
            listOf("om3", "om4", "os2", "lc/upc", "lc/apc", "sc/apc", "singlemode", "multimode", "patch cord"),
            listOf("fiber", "duplex", "9/125", "50/125")
        ),
        CategoryCueRule(
            HardwareCategory.PATCH_PANEL,
            listOf("patch panel", "cat6a", "cat6", "t568b", "t568a", "keystone"),
            listOf("110 punch", "24 port panel", "48 port panel")
        ),
        CategoryCueRule(
            HardwareCategory.ETHERNET_PORT,
            listOf("rj45", "rj-45", "eth0", "eth1", "ge0/", "fa0/", "mgmt port"),
            listOf("10/100/1000", "poe+", "poe++")
        ),
        CategoryCueRule(
            HardwareCategory.USB_INTERFACE,
            listOf("usb-c", "usb 3.", "console", "ft232", "ch340", "cp210", "rs-232", "serial"),
            listOf("uart", "tty", "otg")
        ),
        CategoryCueRule(
            HardwareCategory.POWER_SUPPLY,
            listOf("power supply", "poe injector", "ac adapter", "input: 100-240v", "output: 48v", "output: 12v", "output: 5v", "ups "),
            listOf("50/60hz", "dc out", "watts")
        ),
        CategoryCueRule(
            HardwareCategory.EQUIPMENT_LABEL,
            listOf("fcc id", "s/n:", "p/n:", "m/n:", "asset tag", "mac:", "made in"),
            listOf("model:", "serial", "rev:")
        ),
        CategoryCueRule(
            HardwareCategory.STATUS_LED,
            listOf("pwr", "sys", "link/act", "stat", "alarm", "tx/rx"),
            listOf("led", "status", "act")
        )
    )

    /**
     * Classifies physical equipment from extracted label text, normalized identifiers, and visual frame cues.
     * Returns explicit [HardwareCategory.UNKNOWN] when evidence is insufficient rather than fabricating a guess.
     */
    fun classifyFromObservation(
        rawOcrText: String,
        identifiers: List<ExtractedIdentifier>,
        quality: FrameQualityMetrics,
        frameTimestampNanos: Long,
        roi: NormalizedBoundingBox = NormalizedBoundingBox(0.10f, 0.15f, 0.90f, 0.85f),
        backendLabel: String = "CPU Deterministic (LiteRT vision model not bundled)"
    ): List<HardwareDetectionResult> {
        val textLower = rawOcrText.lowercase(Locale.US)
        val idSummaryLower = identifiers.joinToString(" ") {
            "${it.normalizedValue} ${it.ouiVendorHint.orEmpty()} ${it.displayValue}"
        }.lowercase(Locale.US)
        val combined = "$textLower $idSummaryLower"

        if (combined.isBlank()) {
            return listOf(
                HardwareDetectionResult(
                    category = HardwareCategory.UNKNOWN,
                    boundingBox = roi,
                    classificationConfidence = 0f,
                    modelVersion = MODEL_VERSION_CPU_FUSION,
                    inferenceBackend = backendLabel,
                    frameTimestampNanos = frameTimestampNanos,
                    qualityMetrics = quality,
                    provenance = ProvenanceState.INFERRED,
                    evidenceSummary = "Insufficient visual/label evidence — point camera at equipment label or barcode."
                )
            )
        }

        val scored = mutableListOf<Triple<HardwareCategory, Float, String>>()
        for (rule in CATEGORY_RULES) {
            val strongHits = rule.strongTokens.filter { combined.contains(it) }
            val weakHits = rule.weakTokens.filter { combined.contains(it) }
            if (strongHits.isEmpty() && weakHits.size < 2) continue
            val rawScore = (strongHits.size * 0.42f + weakHits.size * 0.16f).coerceAtMost(0.92f)
            // Dampen confidence if image quality is degraded
            val qualFactor = if (quality.qualityScore > 0f) (0.70f + 0.30f * quality.qualityScore) else 0.85f
            val finalScore = (rawScore * qualFactor).coerceIn(0.10f, 0.92f)
            val hits = (strongHits + weakHits).distinct().take(4).joinToString(", ")
            scored += Triple(rule.category, finalScore, "Matched label/identifier cues: [$hits]")
        }

        // OUI-informed soft prior for single-board computers if no stronger category matched
        if (scored.none { it.first != HardwareCategory.EQUIPMENT_LABEL }) {
            val ouiVendors = identifiers.mapNotNull { it.ouiVendorHint?.lowercase(Locale.US) }
            if (ouiVendors.any { it.contains("raspberry pi") }) {
                scored += Triple(HardwareCategory.RASPBERRY_PI, 0.58f, "OUI vendor cue: Raspberry Pi (visual confirmation recommended)")
            } else if (ouiVendors.any { it.contains("espressif") }) {
                scored += Triple(HardwareCategory.EMBEDDED_DEV_BOARD, 0.54f, "OUI vendor cue: Espressif MCU (could also be IoT appliance)")
            }
        }

        // Prefer specific infrastructure categories over generic EQUIPMENT_LABEL when both match
        val specific = scored.filter { it.first != HardwareCategory.EQUIPMENT_LABEL }.sortedByDescending { it.second }
        val chosen = if (specific.isNotEmpty()) {
            specific.take(2) + scored.filter { it.first == HardwareCategory.EQUIPMENT_LABEL }.take(1)
        } else {
            scored.sortedByDescending { it.second }.take(2)
        }

        if (chosen.isEmpty()) {
            return listOf(
                HardwareDetectionResult(
                    category = HardwareCategory.UNKNOWN,
                    boundingBox = roi,
                    classificationConfidence = 0f,
                    modelVersion = MODEL_VERSION_CPU_FUSION,
                    inferenceBackend = backendLabel,
                    frameTimestampNanos = frameTimestampNanos,
                    qualityMetrics = quality,
                    provenance = ProvenanceState.INFERRED,
                    evidenceSummary = "Text/identifiers detected (${identifiers.size}), but hardware category could not be reliably determined."
                )
            )
        }

        return chosen.map { (cat, conf, note) ->
            HardwareDetectionResult(
                category = cat,
                boundingBox = roi,
                classificationConfidence = conf,
                modelVersion = MODEL_VERSION_CPU_FUSION,
                inferenceBackend = backendLabel,
                frameTimestampNanos = frameTimestampNanos,
                qualityMetrics = quality,
                provenance = ProvenanceState.INFERRED,
                evidenceSummary = note
            )
        }
    }

    /**
     * Verifies actual Tensor G5 LiteRT execution capability (using Atlas's existing AOT-compiled G5 model
     * as a runtime probe) and closes the session immediately so SSWRP_TPU returns to 0.00 mW idle.
     */
    fun verifyTensorG5Runtime(context: Context): BackendVerificationStatus {
        val app = context.applicationContext
        val g5 = AtlasTpuEngines.ensureAsset(app, AtlasTpuEngines.ENV_G5, "atlas_env_fusion_g5.tflite")
        val cpu = AtlasTpuEngines.ensureAsset(app, AtlasTpuEngines.ENV_CPU, "atlas_env_fusion_cpu.tflite")
        val backend = LiteRtGenericTpuBackend()
        return try {
            val npuOk = backend.openNpuOnly(app, g5.absolutePath)
            if (npuOk && backend.kind == TpuBackendKind.TENSOR_G5_NPU) {
                val okRun = backend.run(FloatArray(32) { 0.25f }, FloatArray(8))
                if (okRun) {
                    return BackendVerificationStatus(
                        activeBackend = "CPU (OCR/ZXing/Cue) + Verified Tensor G5 TPU Runtime Ready",
                        verifiedHardwareTpu = true,
                        modelVersion = MODEL_VERSION_CPU_FUSION,
                        detail = "LiteRT 2.3.2 Tensor G5 NPU delegate verified live; OAI OCR runs offline on ML Kit CPU/NNAPI and hardware classification runs deterministically on CPU (no pretrained 18-class TPU vision model bundled)."
                    )
                }
            }
            val cpuOk = backend.openCpuOnly(app, cpu.absolutePath)
            BackendVerificationStatus(
                activeBackend = if (cpuOk) "CPU XNNPACK (LiteRT Verified)" else "CPU Deterministic",
                verifiedHardwareTpu = false,
                modelVersion = MODEL_VERSION_CPU_FUSION,
                detail = if (cpuOk) "Tensor G5 NPU delegate unavailable on this runtime; deterministic CPU fallback active."
                else "LiteRT runtime unavailable; pure CPU optical pipeline active."
            )
        } catch (e: Throwable) {
            BackendVerificationStatus(
                activeBackend = "CPU Deterministic",
                verifiedHardwareTpu = false,
                modelVersion = MODEL_VERSION_CPU_FUSION,
                detail = "Accelerator probe failed (${e.javaClass.simpleName}); deterministic CPU fallback active."
            )
        } finally {
            backend.close()
        }
    }

    /**
     * Reproducible on-device micro-benchmark comparing:
     * 1. Y-plane quality & Laplacian sharpness assessment (CPU)
     * 2. Identifier parsing & normalization (CPU)
     * 3. LiteRT Tensor G5 NPU vs LiteRT CPU XNNPACK runtime probe (verified live)
     */
    fun runReproducibleBenchmark(context: Context, iterations: Int = 30): List<OpticalBenchmarkRow> {
        val rows = mutableListOf<OpticalBenchmarkRow>()
        val syntheticY = ByteArray(1280 * 720) { idx -> ((idx * 37) and 0xFF).toByte() }
        val qStats = OpticalFramePipeline.RollingLatencyStats(iterations)
        repeat(iterations) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            OpticalFramePipeline.assessYPlaneQuality(syntheticY, 1280, 720)
            qStats.record((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f)
        }
        val (q50, q95, q99) = qStats.percentiles()
        rows += OpticalBenchmarkRow("Y-Plane Quality + Blur (1280×720)", "ARMv9 CPU", iterations, q50, q95, q99, true, "Zero-bitmap strided Laplacian variance")

        val sampleLabel = "Cisco Catalyst 2960X\nMODEL: WS-C2960X-24PS-L\nS/N: FCW2140A0BC\nMAC: 3C:CE:73:4A:91:08\nFCC ID: LDK102087\nIP: 192.168.10.20"
        val pStats = OpticalFramePipeline.RollingLatencyStats(iterations)
        repeat(iterations) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val ids = AssetIdentifierParser.parseOcrText(sampleLabel, 0.91f)
            classifyFromObservation(sampleLabel, ids, FrameQualityMetrics(qualityScore = 0.85f), 0L)
            pStats.record((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f)
        }
        val (p50, p95, p99) = pStats.percentiles()
        rows += OpticalBenchmarkRow("Identifier Parse + Cue Classify", "ARMv9 CPU", iterations, p50, p95, p99, true, "10 identifier classes + 18-class cue rules")

        // LiteRT Tensor G5 NPU vs CPU XNNPACK measured comparison
        val app = context.applicationContext
        val g5 = AtlasTpuEngines.ensureAsset(app, AtlasTpuEngines.ENV_G5, "atlas_env_fusion_g5.tflite")
        val cpu = AtlasTpuEngines.ensureAsset(app, AtlasTpuEngines.ENV_CPU, "atlas_env_fusion_cpu.tflite")
        val input = FloatArray(32) { 0.3f }
        val output = FloatArray(8)
        val backend = LiteRtGenericTpuBackend()
        try {
            if (backend.openNpuOnly(app, g5.absolutePath)) {
                repeat(3) { backend.run(input, output) }
                val npuStats = OpticalFramePipeline.RollingLatencyStats(iterations)
                repeat(iterations) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    backend.run(input, output)
                    npuStats.record((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f)
                }
                val (n50, n95, n99) = npuStats.percentiles()
                rows += OpticalBenchmarkRow("LiteRT 2.3.2 AOT Inference Probe", "Tensor G5 NPU (Verified)", iterations, n50, n95, n99, true, "Real Tensor G5 NPU execution; closed after test")
            } else {
                rows += OpticalBenchmarkRow("LiteRT 2.3.2 AOT Inference Probe", "Tensor G5 NPU", 0, 0f, 0f, 0f, false, "NPU delegate unavailable on this host")
            }
            if (backend.openCpuOnly(app, cpu.absolutePath)) {
                repeat(3) { backend.run(input, output) }
                val cpuStats = OpticalFramePipeline.RollingLatencyStats(iterations)
                repeat(iterations) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    backend.run(input, output)
                    cpuStats.record((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f)
                }
                val (c50, c95, c99) = cpuStats.percentiles()
                rows += OpticalBenchmarkRow("LiteRT 2.3.2 CPU Baseline Probe", "CPU XNNPACK (Verified)", iterations, c50, c95, c99, true, "Deterministic CPU fallback")
            }
        } finally {
            backend.close()
        }
        return rows
    }
}

/**
 * Thermal-aware adaptive scheduler for optical analysis frequency and memory reporting.
 */
object OpticalInferenceScheduler {
    data class ScheduleDecision(
        val intervalMs: Long,
        val thermalLabel: String,
        val throttleReason: String?,
        val heapUsedMb: Float
    )

    fun evaluate(context: Context): ScheduleDecision {
        val pm = context.applicationContext.getSystemService(PowerManager::class.java)
        val thermal = if (Build.VERSION.SDK_INT >= 29 && pm != null) pm.currentThermalStatus else PowerManager.THERMAL_STATUS_NONE
        val (intervalMs, label, reason) = when (thermal) {
            PowerManager.THERMAL_STATUS_NONE -> Triple(160L, "Nominal (NONE)", null)
            PowerManager.THERMAL_STATUS_LIGHT -> Triple(220L, "Light", "Light thermal load — 4.5 Hz analysis")
            PowerManager.THERMAL_STATUS_MODERATE -> Triple(350L, "Moderate", "Moderate thermal load — throttled to 2.8 Hz")
            PowerManager.THERMAL_STATUS_SEVERE -> Triple(650L, "Severe", "Severe thermal throttling — 1.5 Hz")
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> Triple(1200L, "Critical", "Critical thermal protection — minimal sampling")
            else -> Triple(180L, "Unknown", null)
        }
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        return ScheduleDecision(intervalMs, label, reason, usedMb)
    }
}

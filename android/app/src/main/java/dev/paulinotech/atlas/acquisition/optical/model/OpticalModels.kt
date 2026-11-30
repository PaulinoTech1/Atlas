package dev.paulinotech.atlas.acquisition.optical.model

import androidx.compose.runtime.Immutable

/**
 * Physical infrastructure hardware categories targeted by Atlas Optical Asset Intelligence (OAI).
 * Includes an explicit [UNKNOWN] category returned whenever visual or label evidence is insufficient.
 */
enum class HardwareCategory(val displayName: String, val shortTag: String) {
    ETHERNET_SWITCH("Managed / Unmanaged Ethernet Switch", "SWITCH"),
    ROUTER("Router / Gateway", "ROUTER"),
    WIRELESS_AP("Wireless Access Point", "AP"),
    FIREWALL("Firewall / Security Appliance", "FW"),
    MODEM("Cable / Fiber / Cellular Modem", "MODEM"),
    SERVER("Rack / Edge Server", "SERVER"),
    NETWORK_INTERFACE_CARD("Network Interface Card (NIC)", "NIC"),
    RASPBERRY_PI("Raspberry Pi SBC", "RPI"),
    ARDUINO("Arduino Board", "ARDUINO"),
    EMBEDDED_DEV_BOARD("Embedded Dev Board (ESP32 / nRF / MCU)", "DEVBOARD"),
    ETHERNET_PORT("Ethernet RJ-45 Port / Jack", "ETH-PORT"),
    SFP_MODULE("SFP / SFP+ / QSFP Transceiver", "SFP"),
    FIBER_CONNECTOR("Optical Fiber Connector (LC / SC)", "FIBER"),
    PATCH_PANEL("Structured Patch Panel", "PATCH"),
    USB_INTERFACE("USB / Serial Debug Interface", "USB"),
    POWER_SUPPLY("Power Supply / PoE Injector", "PSU"),
    EQUIPMENT_LABEL("Equipment Identification Label", "LABEL"),
    STATUS_LED("Status Indicator LED Array", "LED"),
    UNKNOWN("Unknown / Unclassified Hardware", "UNKNOWN")
}

enum class IdentifierKind(val displayName: String) {
    MAC_ADDRESS("MAC Address"),
    SERIAL_NUMBER("Serial Number"),
    MANUFACTURER("Manufacturer"),
    MODEL_NUMBER("Model Number"),
    ASSET_TAG("Asset Tag"),
    HOSTNAME("Hostname"),
    IP_ADDRESS("IP Address"),
    FCC_ID("FCC ID"),
    HARDWARE_REVISION("Hardware Revision"),
    PART_NUMBER("Part Number"),
    QR_CODE("QR Code"),
    DATA_MATRIX("Data Matrix"),
    LINEAR_BARCODE("Linear Barcode")
}

enum class IdentifierSource(val label: String) {
    OCR("On-Device OCR"),
    BARCODE("Barcode / QR"),
    MANUAL("Operator Edited")
}

enum class ProvenanceState(val label: String) {
    OBSERVED("Directly Observed"),
    INFERRED("Inferred"),
    OPERATOR_CONFIRMED("Operator Confirmed")
}

@Immutable
data class NormalizedBoundingBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

@Immutable
data class FrameQualityMetrics(
    val lumaMean: Float = 0f,
    val contrastStd: Float = 0f,
    val laplacianSharpness: Float = 0f,
    val motionBlurDetected: Boolean = false,
    val lowLightDetected: Boolean = false,
    val overexposedDetected: Boolean = false,
    val qualityScore: Float = 0f,
    val usableForOcr: Boolean = false,
    val qualityNote: String = "No frame evaluated"
)

/**
 * Extracted identifier with explicit separation between OCR recognition confidence
 * and syntactic/semantic identifier validation confidence.
 */
@Immutable
data class ExtractedIdentifier(
    val id: String,
    val kind: IdentifierKind,
    val rawText: String,
    val normalizedValue: String,
    val displayValue: String,
    val ocrConfidence: Float,
    val syntaxValid: Boolean,
    val validationConfidence: Float,
    val validationNote: String,
    val source: IdentifierSource,
    val containsSensitiveSecret: Boolean = false,
    val isLocallyAdministeredMac: Boolean = false,
    val ouiVendorHint: String? = null,
    val boundingBox: NormalizedBoundingBox? = null
)

@Immutable
data class HardwareDetectionResult(
    val category: HardwareCategory,
    val boundingBox: NormalizedBoundingBox,
    val classificationConfidence: Float,
    val modelVersion: String,
    val inferenceBackend: String,
    val frameTimestampNanos: Long,
    val qualityMetrics: FrameQualityMetrics,
    val provenance: ProvenanceState = ProvenanceState.INFERRED,
    val evidenceSummary: String = ""
)

@Immutable
data class OpticalObservation(
    val observationId: String,
    val frameTimestampNanos: Long,
    val wallTimeMillis: Long,
    val quality: FrameQualityMetrics,
    val detections: List<HardwareDetectionResult> = emptyList(),
    val identifiers: List<ExtractedIdentifier> = emptyList(),
    val rawOcrLineCount: Int = 0,
    val replaySourceTag: String? = null
)

enum class DigitalAssetSource(val label: String) {
    LAN_TCP("LAN TCP Discovery"),
    LAN_MDNS("LAN mDNS / Bonjour"),
    NETOPS_SSDP("NetOps SSDP / UPnP"),
    WIFI_AP("Wi-Fi Survey AP"),
    BLE_ADV("BLE Advertisement"),
    AUTHORIZED_INVENTORY("Authorized Inventory")
}

@Immutable
data class DigitalAsset(
    val digitalId: String,
    val source: DigitalAssetSource,
    val displayName: String,
    val ipAddresses: List<String> = emptyList(),
    val macAddress: String? = null,
    val isRandomizedMac: Boolean = false,
    val hostnames: List<String> = emptyList(),
    val vendorName: String? = null,
    val modelHint: String? = null,
    val serialHint: String? = null,
    val advertisedServices: List<String> = emptyList(),
    val openPorts: List<Int> = emptyList(),
    val networkRole: String? = null,
    val firstSeenMillis: Long,
    val lastSeenMillis: Long,
    val discoveryReliability: Float,
    val unavailableFields: List<String> = emptyList()
)

enum class AssociationState(val label: String, val badgeCode: String) {
    UNMATCHED("Unmatched", "UNM"),
    POSSIBLE_MATCH("Possible Match", "POS"),
    STRONG_CANDIDATE("Strong Candidate", "STR"),
    CONFLICTING_EVIDENCE("Conflicting Evidence", "CNF"),
    OPERATOR_CONFIRMED("Operator Confirmed", "CFM"),
    PREVIOUSLY_CONFIRMED_STALE("Previously Confirmed (Stale / Changed)", "STL")
}

@Immutable
data class EvidenceFactor(
    val title: String,
    val detail: String,
    val scoreDelta: Float,
    val isPositive: Boolean
)

/**
 * Physical-to-digital correlation result preserving distinct statistical quantities
 * rather than conflating OCR, classification, network reliability, and association evidence scores.
 */
@Immutable
data class AssetAssociation(
    val associationId: String,
    val physicalAssetId: String,
    val digitalAssetId: String,
    val digitalDisplayName: String,
    val digitalSummary: String,
    val state: AssociationState,
    /** Uncalibrated interpretable evidence score in 0f..1f (NOT a calibrated probability). */
    val evidenceScore: Float,
    val opticalClassificationConfidence: Float,
    val ocrConfidence: Float,
    val identifierValidationConfidence: Float,
    val networkDiscoveryReliability: Float,
    val positiveEvidence: List<EvidenceFactor> = emptyList(),
    val contradictoryEvidence: List<EvidenceFactor> = emptyList(),
    val uncertaintyPenalties: List<EvidenceFactor> = emptyList(),
    val explanation: String,
    val evaluatedAtMillis: Long,
    val confirmedAtMillis: Long? = null,
    val operatorConfirmed: Boolean = false,
    val observedDigitalIpAtConfirm: String? = null
)

@Immutable
data class AssetHistoryEntry(
    val timestampMillis: Long,
    val eventType: String,
    val detail: String,
    val observedDigitalIp: String? = null,
    val associationState: AssociationState? = null
)

@Immutable
data class PhysicalAsset(
    val atlasAssetId: String,
    val category: HardwareCategory,
    val categoryProvenance: ProvenanceState = ProvenanceState.INFERRED,
    val manufacturer: String? = null,
    val model: String? = null,
    val serialNumber: String? = null,
    val hardwareRevision: String? = null,
    val partNumber: String? = null,
    val fccId: String? = null,
    val assetTag: String? = null,
    val physicalMacs: List<String> = emptyList(),
    val observedHostnames: List<String> = emptyList(),
    val observedIps: List<String> = emptyList(),
    val classificationConfidence: Float = 0f,
    val ocrConfidence: Float = 0f,
    val modelVersion: String = "",
    val inferenceBackend: String = "",
    val securityClassification: String = "INTERNAL_INFRASTRUCTURE",
    val operatorNotes: String = "",
    val firstObservedMillis: Long,
    val lastObservedMillis: Long,
    val associatedDigitalIds: List<String> = emptyList(),
    val associationState: AssociationState = AssociationState.UNMATCHED,
    val lastConfirmedDigitalIp: String? = null,
    val history: List<AssetHistoryEntry> = emptyList(),
    val retainedEvidenceImagePath: String? = null
)

@Immutable
data class InferenceMetrics(
    val cameraFps: Float = 0f,
    val inferenceFps: Float = 0f,
    val p50LatencyMs: Float = 0f,
    val p95LatencyMs: Float = 0f,
    val p99LatencyMs: Float = 0f,
    val ocrP95LatencyMs: Float = 0f,
    val totalFramesReceived: Long = 0L,
    val totalFramesAnalyzed: Long = 0L,
    val droppedFrames: Long = 0L,
    val queueDepth: Int = 0,
    val maxQueueCapacity: Int = 3,
    val activeBackend: String = "Idle (Unloaded)",
    val backendVerificationNote: String = "No inference session active",
    val modelVersion: String = "atlas-oai-v1",
    val thermalStatusLabel: String = "Nominal",
    val heapUsedMb: Float = 0f,
    val adaptiveIntervalMs: Long = 180L,
    val adaptiveThrottleReason: String? = null
)

@Immutable
data class CameraCapabilityReport(
    val available: Boolean = false,
    val cameraId: String? = null,
    val hardwareLevel: String = "Unavailable",
    val timestampSource: String = "Unknown",
    val timestampRealtimeCompatible: Boolean = false,
    val sensorSizeMm: String = "—",
    val focalLengthsMm: List<Float> = emptyList(),
    val minFocusDistanceDiopters: Float = 0f,
    val macroSupported: Boolean = false,
    val flashSupported: Boolean = false,
    val exposureCompRange: String = "—",
    val intrinsicsAvailable: Boolean = false,
    val intrinsicsSummary: String = "Not reported",
    val supportedYuvResolutions: List<String> = emptyList(),
    val selectedAnalysisResolution: String = "1280x720",
    val sensorOrientationDeg: Int = 90,
    val statusNote: String = "Not inspected"
)

@Immutable
data class OpticalBenchmarkRow(
    val stage: String,
    val backend: String,
    val iterations: Int,
    val p50Ms: Float,
    val p95Ms: Float,
    val p99Ms: Float,
    val verified: Boolean,
    val note: String
)

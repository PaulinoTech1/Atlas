package dev.paulinotech.atlas.acquisition.optical

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.Surface
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.lab.DiscoveredService
import dev.paulinotech.atlas.acquisition.optical.model.AssetAssociation
import dev.paulinotech.atlas.acquisition.optical.model.AssetHistoryEntry
import dev.paulinotech.atlas.acquisition.optical.model.AssociationState
import dev.paulinotech.atlas.acquisition.optical.model.CameraCapabilityReport
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAsset
import dev.paulinotech.atlas.acquisition.optical.model.ExtractedIdentifier
import dev.paulinotech.atlas.acquisition.optical.model.FrameQualityMetrics
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierKind
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierSource
import dev.paulinotech.atlas.acquisition.optical.model.InferenceMetrics
import dev.paulinotech.atlas.acquisition.optical.model.NormalizedBoundingBox
import dev.paulinotech.atlas.acquisition.optical.model.OpticalBenchmarkRow
import dev.paulinotech.atlas.acquisition.optical.model.OpticalObservation
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import dev.paulinotech.atlas.acquisition.optical.model.ProvenanceState
import dev.paulinotech.atlas.acquisition.wifi.LanDiscoveryState
import dev.paulinotech.atlas.acquisition.wifi.WifiUiState
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

enum class OpticalOperationalView(val label: String) {
    LIVE("Live ID"),
    LABEL("Label"),
    CORRELATION("Correlate"),
    INVENTORY("Inventory"),
    DIAGNOSTICS("Diagnostics")
}

@Immutable
data class OpticalAssetUiState(
    val activeView: OpticalOperationalView = OpticalOperationalView.LIVE,
    val cameraActive: Boolean = false,
    val cameraStatus: String = "Rear camera idle — tap Start Live Acquisition or load a deterministic Replay fixture.",
    val cameraError: String? = null,
    val afState: String = "IDLE",
    val torchEnabled: Boolean = false,
    val macroEnabled: Boolean = false,
    val exposureComp: Int = 0,
    val roiBox: NormalizedBoundingBox = NormalizedBoundingBox(0.10f, 0.20f, 0.90f, 0.78f),
    val capabilities: CameraCapabilityReport = CameraCapabilityReport(),
    val latestObservation: OpticalObservation? = null,
    val latestRawOcrText: String = "",
    val inspectedLabelBitmap: Bitmap? = null,
    val activePhysicalDraft: PhysicalAsset? = null,
    val digitalCandidates: List<DigitalAsset> = emptyList(),
    val associations: List<AssetAssociation> = emptyList(),
    val inventory: List<PhysicalAsset> = emptyList(),
    val selectedInventoryId: String? = null,
    val inventorySearch: String = "",
    val showUnmatchedOnly: Boolean = false,
    val storageReadOnly: Boolean = false,
    val storageError: String? = null,
    val revealSensitiveIdentifiers: Boolean = false,
    val metrics: InferenceMetrics = InferenceMetrics(),
    val benchmarkRunning: Boolean = false,
    val benchmarkRows: List<OpticalBenchmarkRow> = emptyList(),
    val activeReplayFixtureId: String? = null,
    val notice: String? = null
)

class OpticalAssetViewModel(context: Context) : ViewModel() {
    private val app = context.applicationContext
    private val capabilitiesRepo = CameraCapabilityRepository(app)
    private val camera = CameraAcquisition(app)
    private val textRecognizer = AssetTextRecognizer()
    private val barcodeRecognizer = AssetBarcodeRecognizer()
    private val evidenceRepo = AssetEvidenceRepository(app)

    private val totalLatencyStats = OpticalFramePipeline.RollingLatencyStats(128)
    private val ocrLatencyStats = OpticalFramePipeline.RollingLatencyStats(128)
    private val framesAnalyzed = AtomicLong(0L)
    private val sessionStartMs = AtomicLong(0L)
    private var lastFrameYPlane: ByteArray? = null
    private var lastFrameWidth: Int = 0
    private var lastFrameHeight: Int = 0
    private var activeSurface: Surface? = null
    private var verifiedBackend = BackendVerificationStatus(
        activeBackend = "CPU Deterministic",
        verifiedHardwareTpu = false,
        modelVersion = AssetClassificationEngine.MODEL_VERSION_CPU_FUSION,
        detail = "Not yet probed"
    )

    private val mutable = MutableStateFlow(OpticalAssetUiState())
    val state = mutable.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val caps = capabilitiesRepo.inspectRearCamera()
            val loaded = evidenceRepo.loadAll()
            val backend = AssetClassificationEngine.verifyTensorG5Runtime(app)
            verifiedBackend = backend
            val sched = OpticalInferenceScheduler.evaluate(app)
            mutable.update {
                it.copy(
                    capabilities = caps,
                    inventory = loaded,
                    storageReadOnly = evidenceRepo.storageReadOnly,
                    storageError = evidenceRepo.lastStorageError,
                    metrics = it.metrics.copy(
                        activeBackend = backend.activeBackend,
                        backendVerificationNote = backend.detail,
                        modelVersion = backend.modelVersion,
                        thermalStatusLabel = sched.thermalLabel,
                        heapUsedMb = sched.heapUsedMb,
                        adaptiveIntervalMs = sched.intervalMs,
                        adaptiveThrottleReason = sched.throttleReason
                    )
                )
            }
        }
    }

    fun selectView(view: OpticalOperationalView) {
        mutable.update { it.copy(activeView = view) }
    }

    fun attachPreviewSurface(surface: Surface?) {
        if (activeSurface === surface) return
        val previous = activeSurface
        activeSurface = surface
        // Camera2 cannot add a preview target to an existing capture session.
        // Reopen with the new surface (or headless when the TextureView disappears).
        if (mutable.value.cameraActive) {
            startLiveAcquisition()
        }
        previous?.release()
    }

    fun startLiveAcquisition() {
        val caps = mutable.value.capabilities
        val parts = caps.selectedAnalysisResolution.split('x')
        val w = parts.getOrNull(0)?.toIntOrNull() ?: 1280
        val h = parts.getOrNull(1)?.toIntOrNull() ?: 720
        totalLatencyStats.reset()
        ocrLatencyStats.reset()
        framesAnalyzed.set(0L)
        sessionStartMs.set(SystemClock.elapsedRealtime())
        mutable.update { it.copy(activeReplayFixtureId = null, cameraError = null, notice = null) }

        val started = camera.start(
            preview = activeSurface,
            width = w,
            height = h,
            onFrame = { frame -> processLiveFrame(frame) },
            onAfState = { af -> mutable.update { it.copy(afState = af) } },
            onStatus = { active, status, err ->
                mutable.update {
                    it.copy(
                        cameraActive = active,
                        cameraStatus = status,
                        cameraError = err
                    )
                }
            }
        )
        if (!started) {
            mutable.update { it.copy(cameraActive = false) }
        }
    }

    fun stopLiveAcquisition(reason: String = "Rear camera stopped — hardware released") {
        camera.stop()
        lastFrameYPlane = null
        mutable.update {
            it.copy(
                cameraActive = false,
                afState = "IDLE",
                cameraStatus = reason
            )
        }
    }

    fun clearSensitiveState() {
        mutable.update {
            it.copy(
                revealSensitiveIdentifiers = false,
                inspectedLabelBitmap = null
            )
        }
    }

    fun toggleTorch() {
        val next = !mutable.value.torchEnabled
        camera.setTorch(next)
        mutable.update { it.copy(torchEnabled = next) }
    }

    fun toggleMacro() {
        val next = !mutable.value.macroEnabled
        camera.setMacroMode(next)
        mutable.update { it.copy(macroEnabled = next) }
    }

    fun adjustExposure(delta: Int) {
        val next = (mutable.value.exposureComp + delta).coerceIn(-6, 6)
        camera.setExposureCompensation(next)
        mutable.update { it.copy(exposureComp = next) }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        camera.triggerTapToFocus(normX, normY)
    }

    fun setRevealSensitive(reveal: Boolean, externalDisplays: List<String> = emptyList()) {
        if (reveal) {
            val (allowed, reason) = OpticalSecurityPolicy.canRevealSensitiveOpticalData(externalDisplays)
            if (!allowed) {
                mutable.update { it.copy(revealSensitiveIdentifiers = false, notice = reason) }
                return
            }
        }
        mutable.update { it.copy(revealSensitiveIdentifiers = reveal, notice = null) }
    }

    private fun processLiveFrame(frame: AcquiredYuvFrame) {
        val tStart = SystemClock.elapsedRealtimeNanos()
        val roi = mutable.value.roiBox
        val sched = OpticalInferenceScheduler.evaluate(app)
        camera.setAdaptiveIntervalMs(sched.intervalMs)

        // Retain volatile copy only for current ROI inspection (never written to disk!)
        lastFrameYPlane = frame.yPlane
        lastFrameWidth = frame.width
        lastFrameHeight = frame.height

        val quality = OpticalFramePipeline.assessYPlaneQuality(frame.yPlane, frame.width, frame.height, roi)
        val barcodes = barcodeRecognizer.decodeYPlane(frame.yPlane, frame.width, frame.height, roi)
        val ocrResult = if (quality.usableForOcr || framesAnalyzed.get() % 3L == 0L) {
            textRecognizer.recognizeNv21(frame.nv21, frame.width, frame.height, frame.sensorOrientationDeg)
        } else {
            OcrRecognitionResult("", 0, 0f, emptyList(), 0f)
        }
        if (ocrResult.latencyMs > 0f) ocrLatencyStats.record(ocrResult.latencyMs)

        val allIds = (barcodes + ocrResult.identifiers)
            .groupBy { it.kind to it.normalizedValue }
            .values
            .map { group -> group.maxBy { it.validationConfidence } }

        val detections = AssetClassificationEngine.classifyFromObservation(
            rawOcrText = ocrResult.fullText,
            identifiers = allIds,
            quality = quality,
            frameTimestampNanos = frame.timestampNanos,
            roi = roi,
            backendLabel = verifiedBackend.activeBackend
        )

        val obs = OpticalObservation(
            observationId = "obs-${frame.timestampNanos}",
            frameTimestampNanos = frame.timestampNanos,
            wallTimeMillis = System.currentTimeMillis(),
            quality = quality,
            detections = detections,
            identifiers = allIds,
            rawOcrLineCount = ocrResult.lineCount
        )

        val totalMs = (SystemClock.elapsedRealtimeNanos() - tStart) / 1_000_000f
        totalLatencyStats.record(totalMs)
        val analyzed = framesAnalyzed.incrementAndGet()
        val elapsedSec = ((SystemClock.elapsedRealtime() - sessionStartMs.get()).coerceAtLeast(250L)) / 1000f
        val (p50, p95, p99) = totalLatencyStats.percentiles()
        val (_, ocrP95, _) = ocrLatencyStats.percentiles()

        val draft = buildOrUpdateDraftAsset(obs, mutable.value.activePhysicalDraft)
        val assocs = if (draft != null) {
            correlateDraft(draft, mutable.value.digitalCandidates)
        } else mutable.value.associations

        mutable.update { cur ->
            cur.copy(
                latestObservation = obs,
                latestRawOcrText = if (ocrResult.fullText.isNotBlank()) ocrResult.fullText else cur.latestRawOcrText,
                activePhysicalDraft = draft ?: cur.activePhysicalDraft,
                associations = assocs,
                metrics = cur.metrics.copy(
                    cameraFps = camera.receivedFrameCount() / elapsedSec,
                    inferenceFps = analyzed / elapsedSec,
                    p50LatencyMs = p50,
                    p95LatencyMs = p95,
                    p99LatencyMs = p99,
                    ocrP95LatencyMs = ocrP95,
                    totalFramesReceived = camera.receivedFrameCount(),
                    totalFramesAnalyzed = analyzed,
                    droppedFrames = camera.droppedFrameCount(),
                    queueDepth = camera.currentQueueDepth(),
                    thermalStatusLabel = sched.thermalLabel,
                    heapUsedMb = sched.heapUsedMb,
                    adaptiveIntervalMs = sched.intervalMs,
                    adaptiveThrottleReason = sched.throttleReason
                )
            )
        }
    }

    /** Captures a RAM-only perspective-rectified ROI preview of the current label for Label Inspection. */
    fun captureRectifiedLabelPreview() {
        val y = lastFrameYPlane
        val w = lastFrameWidth
        val h = lastFrameHeight
        val roi = mutable.value.roiBox
        if (y == null || w < 16 || h < 16) {
            mutable.update { it.copy(notice = "Start Live Acquisition first to capture a rectified ROI label preview.") }
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            val outW = 480
            val outH = 260
            val rectY = OpticalFramePipeline.rectifyPerspectiveQuad(
                yPlane = y,
                srcWidth = w,
                srcHeight = h,
                topLeft = roi.left to roi.top,
                topRight = roi.right to roi.top,
                bottomRight = roi.right to roi.bottom,
                bottomLeft = roi.left to roi.bottom,
                outWidth = outW,
                outHeight = outH
            )
            val pixels = IntArray(outW * outH) { idx ->
                val lum = rectY[idx].toInt() and 0xFF
                Color.rgb(lum, lum, lum)
            }
            val bmp = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
            mutable.update {
                it.copy(
                    inspectedLabelBitmap = bmp,
                    activeView = OpticalOperationalView.LABEL,
                    notice = "Captured RAM-only rectified ROI label preview (zero disk persistence)."
                )
            }
        }
    }

    /** Refreshes candidate digital assets from Atlas's existing LAN, Wi-Fi, BLE & NetOps subsystems (zero duplicate scans). */
    fun syncDigitalObservations(
        lanState: LanDiscoveryState?,
        wifiState: WifiUiState?,
        bleDevices: List<BleDeviceHistory>,
        netOpsServices: List<DiscoveredService>
    ) {
        val cur = mutable.value
        val replayExtra = cur.activeReplayFixtureId?.let { id ->
            OpticalTelemetry.builtInFixtures().firstOrNull { it.id == id }?.simulatedDigitalAssets
        }.orEmpty()
        val digital = NetworkAssetCorrelator.collectDigitalAssets(
            lanState = lanState,
            wifiState = wifiState,
            bleDevices = bleDevices,
            netOpsServices = netOpsServices,
            extraInventory = replayExtra
        )
        val assocs = cur.activePhysicalDraft?.let { correlateDraft(it, digital) }.orEmpty()
        mutable.update {
            it.copy(digitalCandidates = digital, associations = assocs)
        }
    }

    /** Loads a deterministic offline replay fixture (requires no physical camera, live LAN, or TPU). */
    fun loadReplayFixture(fixtureId: String) {
        stopLiveAcquisition("Deterministic replay fixture active")
        val fixture = OpticalTelemetry.builtInFixtures().firstOrNull { it.id == fixtureId } ?: return
        val obs = OpticalTelemetry.replayFixtureToObservation(fixture)
        val draft = buildOrUpdateDraftAsset(obs, null)
        val assocs = draft?.let { correlateDraft(it, fixture.simulatedDigitalAssets) }.orEmpty()
        mutable.update {
            it.copy(
                activeReplayFixtureId = fixture.id,
                latestObservation = obs,
                latestRawOcrText = fixture.rawOcrText,
                activePhysicalDraft = draft,
                digitalCandidates = fixture.simulatedDigitalAssets,
                associations = assocs,
                inspectedLabelBitmap = null,
                notice = "Loaded deterministic replay: ${fixture.title}"
            )
        }
    }

    /** Operator manual correction of extracted label identifiers in Label Inspection view. */
    fun applyManualCorrection(
        category: HardwareCategory,
        manufacturer: String,
        model: String,
        serial: String,
        mac: String,
        hostname: String,
        assetTag: String,
        notes: String
    ) {
        val now = System.currentTimeMillis()
        val normMac = mac.trim().takeIf { it.isNotBlank() }?.let { AssetIdentifierParser.normalizeMacAddress(it) }
        if (mac.isNotBlank() && normMac == null) {
            mutable.update { it.copy(notice = "Rejected malformed MAC address '$mac'. Use AA:BB:CC:DD:EE:FF, AA-BB-CC-DD-EE-FF, AABB.CCDD.EEFF, or 12 hex digits.") }
            return
        }
        val base = mutable.value.activePhysicalDraft
        val updated = PhysicalAsset(
            atlasAssetId = base?.atlasAssetId ?: "OAI-${UUID.randomUUID().toString().take(8).uppercase()}",
            category = category,
            categoryProvenance = ProvenanceState.OPERATOR_CONFIRMED,
            manufacturer = manufacturer.trim().ifBlank { null },
            model = model.trim().ifBlank { null },
            serialNumber = serial.trim().uppercase().ifBlank { null },
            hardwareRevision = base?.hardwareRevision,
            partNumber = base?.partNumber,
            fccId = base?.fccId,
            assetTag = assetTag.trim().uppercase().ifBlank { null },
            physicalMacs = listOfNotNull(normMac).ifEmpty { base?.physicalMacs.orEmpty() },
            observedHostnames = listOfNotNull(hostname.trim().lowercase().ifBlank { null }).ifEmpty { base?.observedHostnames.orEmpty() },
            observedIps = base?.observedIps.orEmpty(),
            classificationConfidence = if (category == HardwareCategory.UNKNOWN) 0f else 1.0f,
            ocrConfidence = base?.ocrConfidence ?: 1.0f,
            modelVersion = base?.modelVersion?.ifBlank { verifiedBackend.modelVersion } ?: verifiedBackend.modelVersion,
            inferenceBackend = base?.inferenceBackend?.ifBlank { verifiedBackend.activeBackend } ?: verifiedBackend.activeBackend,
            operatorNotes = notes.trim().take(500),
            firstObservedMillis = base?.firstObservedMillis ?: now,
            lastObservedMillis = now,
            associatedDigitalIds = base?.associatedDigitalIds.orEmpty(),
            associationState = base?.associationState ?: AssociationState.UNMATCHED,
            lastConfirmedDigitalIp = base?.lastConfirmedDigitalIp,
            history = (listOf(AssetHistoryEntry(now, "MANUAL_EDIT", "Operator verified/edited label identifiers")) + base?.history.orEmpty()).take(OpticalSecurityPolicy.MAX_OBSERVATION_HISTORY_PER_ASSET)
        )
        val assocs = correlateDraft(updated, mutable.value.digitalCandidates)
        mutable.update {
            it.copy(
                activePhysicalDraft = updated,
                associations = assocs,
                notice = "Updated active physical asset draft (${updated.category.shortTag})."
            )
        }
    }

    /** Operator confirms or rejects a candidate physical-to-digital association and persists encrypted record. */
    fun setAssociationDecision(association: AssetAssociation, confirm: Boolean) {
        val draft = mutable.value.activePhysicalDraft ?: return
        val now = System.currentTimeMillis()
        val digital = mutable.value.digitalCandidates.firstOrNull { it.digitalId == association.digitalAssetId }
        val digIp = digital?.ipAddresses?.firstOrNull()

        val nextAssociated = if (confirm) {
            (draft.associatedDigitalIds + association.digitalAssetId).distinct()
        } else {
            draft.associatedDigitalIds.filterNot { it == association.digitalAssetId }
        }
        val nextState = if (confirm) AssociationState.OPERATOR_CONFIRMED else AssociationState.UNMATCHED
        val eventDetail = if (confirm) {
            "Operator confirmed association with ${association.digitalDisplayName} (score ${(association.evidenceScore * 100).toInt()}/100)"
        } else {
            "Operator rejected candidate ${association.digitalDisplayName}"
        }
        val updated = draft.copy(
            associatedDigitalIds = nextAssociated,
            associationState = nextState,
            lastConfirmedDigitalIp = if (confirm) (digIp ?: draft.lastConfirmedDigitalIp) else draft.lastConfirmedDigitalIp,
            lastObservedMillis = now,
            history = (listOf(AssetHistoryEntry(now, if (confirm) "ASSOC_CONFIRMED" else "ASSOC_REJECTED", eventDetail, digIp, nextState)) + draft.history)
                .take(OpticalSecurityPolicy.MAX_OBSERVATION_HISTORY_PER_ASSET)
        )
        OpticalSecurityPolicy.auditAssociationDecision(updated.atlasAssetId, association.digitalAssetId, confirm)
        persistAsset(updated)
    }

    fun saveActiveDraftToInventory() {
        val draft = mutable.value.activePhysicalDraft ?: run {
            mutable.update { it.copy(notice = "No active physical asset observation to save.") }
            return
        }
        persistAsset(draft)
    }

    private fun persistAsset(asset: PhysicalAsset) {
        viewModelScope.launch(Dispatchers.IO) {
            val existing = mutable.value.inventory
            val prior = existing.firstOrNull { it.atlasAssetId == asset.atlasAssetId }
            val merged = if (prior != null) {
                val ipChanged = prior.lastConfirmedDigitalIp != null &&
                    asset.lastConfirmedDigitalIp != null &&
                    prior.lastConfirmedDigitalIp != asset.lastConfirmedDigitalIp
                val hist = if (ipChanged) {
                    listOf(
                        AssetHistoryEntry(
                            System.currentTimeMillis(),
                            "NETWORK_IDENTITY_CHANGED",
                            "Digital IP changed from ${prior.lastConfirmedDigitalIp} to ${asset.lastConfirmedDigitalIp}",
                            asset.lastConfirmedDigitalIp,
                            AssociationState.PREVIOUSLY_CONFIRMED_STALE
                        )
                    ) + asset.history
                } else asset.history
                asset.copy(
                    firstObservedMillis = prior.firstObservedMillis,
                    history = hist.distinctBy { it.timestampMillis to it.eventType }.take(OpticalSecurityPolicy.MAX_OBSERVATION_HISTORY_PER_ASSET)
                )
            } else {
                asset.copy(
                    history = (listOf(AssetHistoryEntry(asset.lastObservedMillis, "RECORDED", "Saved to encrypted Atlas OAI inventory")) + asset.history)
                        .take(OpticalSecurityPolicy.MAX_OBSERVATION_HISTORY_PER_ASSET)
                )
            }
            val nextList = (listOf(merged) + existing.filterNot { it.atlasAssetId == merged.atlasAssetId })
                .take(OpticalSecurityPolicy.MAX_INVENTORY_ASSETS)
            val saved = evidenceRepo.saveAll(nextList)
            val assocs = correlateDraft(merged, mutable.value.digitalCandidates)
            mutable.update {
                it.copy(
                    activePhysicalDraft = merged,
                    inventory = if (saved) nextList else it.inventory,
                    associations = assocs,
                    storageReadOnly = evidenceRepo.storageReadOnly,
                    storageError = evidenceRepo.lastStorageError,
                    notice = if (saved) "Saved ${merged.atlasAssetId} to Titan M2 encrypted inventory (ATLS1)." else evidenceRepo.lastStorageError
                )
            }
        }
    }

    fun deleteInventoryAsset(assetId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val next = mutable.value.inventory.filterNot { it.atlasAssetId == assetId }
            val saved = evidenceRepo.saveAll(next)
            if (saved) OpticalSecurityPolicy.auditInventoryMutation("OAI_ASSET_DELETED", "Removed asset $assetId")
            mutable.update {
                it.copy(
                    inventory = if (saved) next else it.inventory,
                    selectedInventoryId = if (it.selectedInventoryId == assetId) null else it.selectedInventoryId,
                    storageError = evidenceRepo.lastStorageError,
                    notice = if (saved) "Removed asset $assetId from encrypted inventory." else evidenceRepo.lastStorageError
                )
            }
        }
    }

    fun shredAllInventory() {
        viewModelScope.launch(Dispatchers.IO) {
            evidenceRepo.secureClearAll()
            mutable.update {
                it.copy(
                    inventory = emptyList(),
                    selectedInventoryId = null,
                    storageReadOnly = false,
                    storageError = null,
                    notice = "Encrypted OAI inventory overwritten and securely deleted."
                )
            }
        }
    }

    fun loadInventoryAssetForReview(asset: PhysicalAsset) {
        val assocs = correlateDraft(asset, mutable.value.digitalCandidates)
        mutable.update {
            it.copy(
                activePhysicalDraft = asset,
                selectedInventoryId = asset.atlasAssetId,
                associations = assocs,
                activeView = OpticalOperationalView.CORRELATION,
                notice = "Loaded ${asset.atlasAssetId} for correlation & historical comparison."
            )
        }
    }

    fun updateInventoryFilter(search: String, unmatchedOnly: Boolean) {
        mutable.update { it.copy(inventorySearch = search, showUnmatchedOnly = unmatchedOnly) }
    }

    fun copyInventoryJsonToClipboard(redact: Boolean) {
        val json = evidenceRepo.exportInventoryJson(mutable.value.inventory, redact = redact)
        AtlasSecurityGuards.copyToClipboard(
            context = app,
            label = if (redact) "Atlas OAI Inventory (Redacted)" else "Atlas OAI Inventory (Unredacted)",
            text = json,
            sensitive = true
        )
        mutable.update {
            it.copy(
                notice = if (redact) "Copied REDACTED inventory JSON to sensitive clipboard (30s auto-clear)."
                else "Copied UNREDACTED inventory JSON to sensitive clipboard (30s auto-clear)."
            )
        }
    }

    fun runPerformanceBenchmark() {
        if (mutable.value.benchmarkRunning) return
        mutable.update { it.copy(benchmarkRunning = true, notice = "Running reproducible CPU vs Tensor G5 LiteRT benchmark…") }
        viewModelScope.launch(Dispatchers.Default) {
            val rows = AssetClassificationEngine.runReproducibleBenchmark(app, iterations = 30)
            mutable.update {
                it.copy(
                    benchmarkRunning = false,
                    benchmarkRows = rows,
                    notice = "Benchmark complete (${rows.size} stages measured live)."
                )
            }
        }
    }

    private fun buildOrUpdateDraftAsset(obs: OpticalObservation, existing: PhysicalAsset?): PhysicalAsset? {
        val top = obs.detections.firstOrNull()
        val ids = obs.identifiers
        if (top == null && ids.isEmpty()) return existing
        val now = obs.wallTimeMillis
        val macs = ids.filter { it.kind == IdentifierKind.MAC_ADDRESS && it.syntaxValid }.map { it.normalizedValue }
        val serial = ids.firstOrNull { it.kind == IdentifierKind.SERIAL_NUMBER }?.normalizedValue
        val mfg = ids.firstOrNull { it.kind == IdentifierKind.MANUFACTURER }?.normalizedValue
        val model = ids.firstOrNull { it.kind == IdentifierKind.MODEL_NUMBER }?.normalizedValue
        val rev = ids.firstOrNull { it.kind == IdentifierKind.HARDWARE_REVISION }?.normalizedValue
        val pn = ids.firstOrNull { it.kind == IdentifierKind.PART_NUMBER }?.normalizedValue
        val fcc = ids.firstOrNull { it.kind == IdentifierKind.FCC_ID }?.normalizedValue
        val tag = ids.firstOrNull { it.kind == IdentifierKind.ASSET_TAG }?.normalizedValue
        val hosts = ids.filter { it.kind == IdentifierKind.HOSTNAME }.map { it.normalizedValue }
        val ips = ids.filter { it.kind == IdentifierKind.IP_ADDRESS }.map { it.normalizedValue }
        val meanOcr = ids.map { it.ocrConfidence }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f

        val isManualCategory = existing?.categoryProvenance == ProvenanceState.OPERATOR_CONFIRMED
        val chosenCategory = when {
            isManualCategory -> existing!!.category
            top != null && top.category != HardwareCategory.UNKNOWN -> top.category
            else -> existing?.category ?: (top?.category ?: HardwareCategory.UNKNOWN)
        }

        return PhysicalAsset(
            atlasAssetId = existing?.atlasAssetId ?: "OAI-${UUID.randomUUID().toString().take(8).uppercase()}",
            category = chosenCategory,
            categoryProvenance = if (isManualCategory) ProvenanceState.OPERATOR_CONFIRMED else ProvenanceState.INFERRED,
            manufacturer = mfg ?: existing?.manufacturer,
            model = model ?: existing?.model,
            serialNumber = serial ?: existing?.serialNumber,
            hardwareRevision = rev ?: existing?.hardwareRevision,
            partNumber = pn ?: existing?.partNumber,
            fccId = fcc ?: existing?.fccId,
            assetTag = tag ?: existing?.assetTag,
            physicalMacs = (macs + existing?.physicalMacs.orEmpty()).distinct().take(8),
            observedHostnames = (hosts + existing?.observedHostnames.orEmpty()).distinct().take(6),
            observedIps = (ips + existing?.observedIps.orEmpty()).distinct().take(6),
            classificationConfidence = top?.classificationConfidence ?: existing?.classificationConfidence ?: 0f,
            ocrConfidence = meanOcr.takeIf { it > 0f } ?: existing?.ocrConfidence ?: 0f,
            modelVersion = top?.modelVersion ?: verifiedBackend.modelVersion,
            inferenceBackend = top?.inferenceBackend ?: verifiedBackend.activeBackend,
            operatorNotes = existing?.operatorNotes.orEmpty(),
            firstObservedMillis = existing?.firstObservedMillis ?: now,
            lastObservedMillis = now,
            associatedDigitalIds = existing?.associatedDigitalIds.orEmpty(),
            associationState = existing?.associationState ?: AssociationState.UNMATCHED,
            lastConfirmedDigitalIp = existing?.lastConfirmedDigitalIp,
            history = existing?.history.orEmpty()
        )
    }

    private fun correlateDraft(draft: PhysicalAsset, digital: List<DigitalAsset>): List<AssetAssociation> {
        val confirmedIds = draft.associatedDigitalIds.toSet()
        val confirmedIps = draft.lastConfirmedDigitalIp?.let { ip ->
            confirmedIds.associateWith { ip }
        }.orEmpty()
        return NetworkAssetCorrelator.correlate(
            physical = draft,
            digitalAssets = digital,
            confirmedDigitalIds = confirmedIds,
            confirmedIpsByDigitalId = confirmedIps
        )
    }

    override fun onCleared() {
        stopLiveAcquisition("Optical Intelligence ViewModel cleared")
        textRecognizer.close()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(OpticalAssetViewModel::class.java))
            @Suppress("UNCHECKED_CAST")
            return OpticalAssetViewModel(context.applicationContext) as T
        }
    }
}

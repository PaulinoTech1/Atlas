package dev.paulinotech.atlas.acquisition.bluetooth.spatial

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.fusion.SpatialFusionEngine
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.CooperativeRangeObservation
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.FilteredRssiState
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.LocalizedTargetEstimate
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.OpticalRfCorrelationSummary
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.PoseEstimate
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SensorCapabilityItem
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialAblationRow
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialCalibrationProfile
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialDiagnostics
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialHeatmapCell
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialOperationalState
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatiallyRegisteredRfPoint
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Vec3
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.pose.InertialStateEstimator
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiFilterBank
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiPropagationModel
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialObservationRepository
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialReplayEngine
import dev.paulinotech.atlas.acquisition.lab.PixelRangingMonitor
import dev.paulinotech.atlas.acquisition.lab.PixelRangingUiState
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class BluetoothOperationalMode(val label: String) {
    DISCOVERY("Discovery"),
    SPATIAL_SURVEY("Spatial Survey"),
    ASSET_CORRELATE("Asset Correlate"),
    PRECISION_RANGING("Ranging"),
    SENSOR_LAB("Sensor Lab"),
    OPTICAL_RF("Optical-RF"),
    DIAGNOSTICS("Diagnostics")
}

@Immutable
data class BluetoothSpatialUiState(
    val mode: BluetoothOperationalMode = BluetoothOperationalMode.DISCOVERY,
    val active: Boolean = false,
    val operationalState: SpatialOperationalState = SpatialOperationalState.UNAVAILABLE,
    val status: String = "Spatial acquisition idle — activate to fuse IMU, magnetometer, barometer & BLE observations.",
    val capabilities: List<SensorCapabilityItem> = emptyList(),
    val pose: PoseEstimate = PoseEstimate(),
    val trajectory: List<Vec3> = emptyList(),
    val filteredRssi: List<FilteredRssiState> = emptyList(),
    val registeredPoints: List<SpatiallyRegisteredRfPoint> = emptyList(),
    val heatmapCells: List<SpatialHeatmapCell> = emptyList(),
    val selectedTargetAddress: String? = null,
    val localizedTarget: LocalizedTargetEstimate? = null,
    val rangingCapabilities: PixelRangingUiState = PixelRangingUiState(),
    val cooperativeRanges: List<CooperativeRangeObservation> = emptyList(),
    val opticalRfSummary: OpticalRfCorrelationSummary = OpticalRfCorrelationSummary(),
    val calibration: SpatialCalibrationProfile = SpatialCalibrationProfile(),
    val ablationRows: List<SpatialAblationRow> = emptyList(),
    val ablationRunning: Boolean = false,
    val diagnostics: SpatialDiagnostics = SpatialDiagnostics(),
    val activeReplayId: String? = null,
    val notice: String? = null
)

/**
 * Multimodal Bluetooth Spatial Intelligence (BSI) ViewModel integrated directly inside Atlas's Bluetooth screen.
 * Reuses existing BluetoothViewModel BLE observations, PixelRangingMonitor, OAI optical assets,
 * and TitanFileEnvelope encryption — zero duplicate BLE scanners or databases.
 */
class BluetoothSpatialViewModel(context: Context) : ViewModel() {
    private val app = context.applicationContext
    private val sensorManager = app.getSystemService(SensorManager::class.java)
    private val capabilityRegistry = SensorCapabilityRegistry(app)
    private val poseEstimator = InertialStateEstimator()
    private val rssiFilters = RssiFilterBank(windowSize = 32)
    private val rangingMonitor = PixelRangingMonitor(app)
    private val sessionRepo = SpatialObservationRepository(app)

    private val registeredBuffer = ArrayDeque<SpatiallyRegisteredRfPoint>()
    private val trajectoryBuffer = ArrayDeque<Vec3>()
    private val imuEventsCount = AtomicLong(0L)
    private val bleEventsCount = AtomicLong(0L)
    private val fusionUpdatesCount = AtomicLong(0L)
    private val droppedCount = AtomicLong(0L)
    private var startedElapsedMs = 0L
    private var lastUiPublishMs = 0L
    private var lastIngestedBleEventId: String? = null
    private var sensorsRegistered = false

    private val mutable = MutableStateFlow(BluetoothSpatialUiState())
    val state = mutable.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val caps = capabilityRegistry.enumerateAll()
            mutable.update { it.copy(capabilities = caps) }
        }
    }

    fun selectMode(mode: BluetoothOperationalMode) {
        mutable.update { it.copy(mode = mode) }
    }

    fun refreshCapabilities() {
        viewModelScope.launch(Dispatchers.IO) {
            val caps = capabilityRegistry.enumerateAll()
            mutable.update { it.copy(capabilities = caps, notice = "Enumerated ${caps.size} hardware & radio capabilities.") }
        }
    }

    fun startSpatialAcquisition() {
        if (sensorsRegistered) return
        val sm = sensorManager
        if (sm == null) {
            mutable.update {
                it.copy(
                    active = false,
                    operationalState = SpatialOperationalState.UNAVAILABLE,
                    status = "Android SensorManager unavailable on this device."
                )
            }
            return
        }
        poseEstimator.reset()
        imuEventsCount.set(0L)
        bleEventsCount.set(0L)
        fusionUpdatesCount.set(0L)
        droppedCount.set(0L)
        startedElapsedMs = SystemClock.elapsedRealtime()

        // Bounded 50-100 Hz acquisition (SENSOR_DELAY_GAME = ~50 Hz, optimal accuracy/battery tradeoff)
        val sensorTypes = listOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_PRESSURE,
            Sensor.TYPE_LIGHT,
            Sensor.TYPE_PROXIMITY,
            Sensor.TYPE_STEP_DETECTOR
        )
        var attached = 0
        for (t in sensorTypes) {
            val s = sm.getDefaultSensor(t) ?: continue
            val delay = if (t == Sensor.TYPE_PRESSURE || t == Sensor.TYPE_LIGHT || t == Sensor.TYPE_PROXIMITY) {
                SensorManager.SENSOR_DELAY_NORMAL
            } else {
                SensorManager.SENSOR_DELAY_GAME
            }
            if (sm.registerListener(sensorListener, s, delay)) attached++
        }
        sensorsRegistered = attached > 0
        AtlasSecurityAuditLog.record("BSI_SPATIAL_START", "Started multimodal BSI acquisition ($attached Android sensors registered)")
        mutable.update {
            it.copy(
                active = sensorsRegistered,
                activeReplayId = null,
                operationalState = if (sensorsRegistered) SpatialOperationalState.VISUAL_INERTIAL_ONLY else SpatialOperationalState.UNAVAILABLE,
                status = if (sensorsRegistered) "Spatial sensors live ($attached active) — start BLE scan in Discovery to fuse RF observations."
                else "No motion sensors could be registered."
            )
        }
    }

    fun stopSpatialAcquisition(reason: String = "Spatial acquisition stopped — all sensors released") {
        if (sensorsRegistered) {
            try { sensorManager?.unregisterListener(sensorListener) } catch (_: Exception) { }
            sensorsRegistered = false
            AtlasSecurityAuditLog.record("BSI_SPATIAL_STOP", reason)
        }
        rangingMonitor.stop()
        mutable.update {
            it.copy(
                active = false,
                operationalState = SpatialOperationalState.UNAVAILABLE,
                status = reason
            )
        }
    }

    fun probeCooperativeRangingCapabilities() {
        try {
            AtlasSecurityGuards.assertActiveRfTxAllowed("Cooperative Ranging Probe")
        } catch (e: SecurityException) {
            mutable.update { it.copy(notice = e.message) }
            return
        }
        rangingMonitor.probe { next ->
            mutable.update { it.copy(rangingCapabilities = next) }
        }
    }

    fun anchorOriginHere() {
        poseEstimator.anchorPosition(Vec3(0f, 0f, 0f), anchorUncertaintyMeters = 0.08f)
        synchronized(trajectoryBuffer) { trajectoryBuffer.clear(); trajectoryBuffer.addLast(Vec3()) }
        mutable.update { it.copy(pose = poseEstimator.snapshot(), trajectory = listOf(Vec3()), notice = "Anchored local ENU origin (0, 0, 0) at current position.") }
    }

    fun selectEnvironmentPreset(preset: RssiPropagationModel.EnvironmentPreset) {
        mutable.update {
            it.copy(
                calibration = it.calibration.copy(
                    version = "atlas-bsi-preset (${preset.label})",
                    referenceRssiAt1m = preset.refRssiAt1m,
                    pathLossExponentN = preset.pathLossN,
                    environmentPreset = preset.label,
                    calibratedAtMillis = System.currentTimeMillis()
                ),
                notice = "Updated path-loss model: ${preset.label} (A=${preset.refRssiAt1m.toInt()} dBm, n=${preset.pathLossN})."
            )
        }
    }

    fun selectTarget(address: String?) {
        mutable.update { it.copy(selectedTargetAddress = address) }
        recomputeFusion()
    }

    /** Ingests live BLE observations from existing Atlas BluetoothViewModel without creating a second BLE scanner. */
    fun ingestBleObservations(devices: List<BleDeviceHistory>, history: List<BleObservation>, selectedBleAddress: String?) {
        if (mutable.value.activeReplayId != null) return
        val newest = history.firstOrNull() ?: return
        if (newest.eventId == lastIngestedBleEventId) return
        lastIngestedBleEventId = newest.eventId

        val rssi = newest.rssiDbm ?: return
        val pose = poseEstimator.snapshot(newest.sourceElapsedNanos ?: newest.receivedElapsedNanos)
        val cal = mutable.value.calibration
        val name = newest.advertisement.name?.takeIf { it.isNotBlank() } ?: newest.address
        val filtered = rssiFilters.ingest(newest.address, name, rssi, newest.receivedElapsedNanos, cal)
        bleEventsCount.incrementAndGet()

        val pt = SpatiallyRegisteredRfPoint(
            timestampNanos = newest.sourceElapsedNanos ?: newest.receivedElapsedNanos,
            pose = pose.positionMeters,
            orientation = pose.orientation,
            address = newest.address,
            rawRssiDbm = rssi,
            filteredRssiDbm = filtered.kalmanRssiDbm,
            measurementStdMeters = filtered.rangeUncertaintyMeters
        )
        synchronized(registeredBuffer) {
            if (registeredBuffer.size >= 512) {
                registeredBuffer.removeFirst()
                droppedCount.incrementAndGet()
            }
            registeredBuffer.addLast(pt)
        }

        val target = selectedBleAddress ?: mutable.value.selectedTargetAddress ?: devices.firstOrNull()?.latest?.address
        if (target != mutable.value.selectedTargetAddress) {
            mutable.update { it.copy(selectedTargetAddress = target) }
        }
        recomputeFusion()
    }

    fun loadReplayFixture(fixtureId: String) {
        stopSpatialAcquisition("Deterministic BSI replay active")
        val fixture = SpatialReplayEngine.builtInFixtures().firstOrNull { it.id == fixtureId } ?: return
        synchronized(registeredBuffer) {
            registeredBuffer.clear()
            registeredBuffer.addAll(fixture.points)
        }
        synchronized(trajectoryBuffer) {
            trajectoryBuffer.clear()
            fixture.points.forEach { trajectoryBuffer.addLast(it.pose) }
        }
        rssiFilters.clear()
        val cal = mutable.value.calibration
        fixture.points.forEach { p ->
            rssiFilters.ingest(p.address, fixture.targetLabel, p.rawRssiDbm, p.timestampNanos, cal)
        }
        val est = SpatialFusionEngine.localizeStationaryTarget(fixture.targetAddress, fixture.targetLabel, fixture.points, cal)
        val heat = SpatialFusionEngine.buildSpatialHeatmap(fixture.points, fixture.targetAddress)
        val optRf = if (fixture.opticalPulses.isNotEmpty() && fixture.rfBursts.isNotEmpty()) {
            SpatialFusionEngine.correlateOpticalAndRfSeries(fixture.opticalPulses, fixture.rfBursts)
        } else OpticalRfCorrelationSummary()

        val opState = when {
            fixture.magneticDisturbanceSimulated -> SpatialOperationalState.DEGRADED
            fixture.points.any { it.cooperativeRangeMeters != null } -> SpatialOperationalState.COOPERATIVE_RANGING_ONLY
            else -> SpatialOperationalState.FULL_FUSION
        }
        mutable.update {
            it.copy(
                activeReplayId = fixture.id,
                operationalState = opState,
                selectedTargetAddress = fixture.targetAddress,
                trajectory = fixture.points.map { p -> p.pose },
                registeredPoints = fixture.points,
                filteredRssi = rssiFilters.snapshotAll(fixture.points.lastOrNull()?.timestampNanos ?: 0L, cal),
                localizedTarget = est,
                heatmapCells = heat,
                opticalRfSummary = optRf,
                status = "Replay loaded: ${fixture.title}",
                notice = fixture.description
            )
        }
    }

    fun runAblationBenchmark() {
        if (mutable.value.ablationRunning) return
        mutable.update { it.copy(ablationRunning = true, notice = "Running reproducible Baseline A–F spatial ablation study…") }
        viewModelScope.launch(Dispatchers.Default) {
            val rows = SpatialFusionEngine.runReproducibleAblationStudy(trials = 24)
            mutable.update {
                it.copy(
                    ablationRunning = false,
                    ablationRows = rows,
                    notice = "Ablation benchmark complete (${rows.size} sensor configurations evaluated)."
                )
            }
        }
    }

    fun saveEncryptedSession() {
        viewModelScope.launch(Dispatchers.IO) {
            val cur = mutable.value
            val res = sessionRepo.saveEncryptedSession(cur.registeredPoints, cur.localizedTarget, cur.calibration)
            mutable.update {
                it.copy(notice = res.getOrElse { err -> "Encrypted BSI save failed (fail-closed): ${err.message}" })
            }
        }
    }

    fun copyRedactedSessionJson() {
        val cur = mutable.value
        val json = sessionRepo.buildSessionExportJson(cur.registeredPoints, cur.localizedTarget, cur.calibration, redactAddresses = true)
        AtlasSecurityGuards.copyToClipboard(app, "Atlas BSI Session (Redacted)", json, sensitive = true)
        mutable.update { it.copy(notice = "Copied REDACTED spatial session JSON to sensitive clipboard (30s auto-clear).") }
    }

    fun clearSpatialSession() {
        synchronized(registeredBuffer) { registeredBuffer.clear() }
        synchronized(trajectoryBuffer) { trajectoryBuffer.clear() }
        rssiFilters.clear()
        poseEstimator.reset()
        mutable.update {
            it.copy(
                activeReplayId = null,
                trajectory = emptyList(),
                registeredPoints = emptyList(),
                filteredRssi = emptyList(),
                heatmapCells = emptyList(),
                localizedTarget = null,
                notice = "Cleared volatile spatial survey buffer."
            )
        }
    }

    private fun recomputeFusion() {
        val points = synchronized(registeredBuffer) { registeredBuffer.toList() }
        val traj = synchronized(trajectoryBuffer) { trajectoryBuffer.toList() }
        val cur = mutable.value
        val target = cur.selectedTargetAddress
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val filtered = rssiFilters.snapshotAll(nowNanos, cur.calibration)
        val label = filtered.firstOrNull { it.address == target }?.displayName ?: target ?: "Unknown"
        val est = target?.let { SpatialFusionEngine.localizeStationaryTarget(it, label, points, cur.calibration) }
        val heat = SpatialFusionEngine.buildSpatialHeatmap(points, target)
        fusionUpdatesCount.incrementAndGet()

        val pose = poseEstimator.snapshot(nowNanos)
        val elapsedSec = ((SystemClock.elapsedRealtime() - startedElapsedMs).coerceAtLeast(500L)) / 1000f
        val warnings = buildList {
            if (pose.magneticDisturbanceDetected) add("Magnetometer disturbance (${pose.magneticFieldUt?.toInt()} µT) — magnetic heading attenuated")
            if (est?.underconstrained == true) add("Target geometry underconstrained (GDOP ${"%.1f".format(est.gdop)})")
            if (!sensorsRegistered && cur.activeReplayId == null) add("IMU sensors idle (RF-only mode)")
        }
        val opState = when {
            pose.magneticDisturbanceDetected -> SpatialOperationalState.DEGRADED
            sensorsRegistered && points.isNotEmpty() -> SpatialOperationalState.FULL_FUSION
            sensorsRegistered -> SpatialOperationalState.VISUAL_INERTIAL_ONLY
            points.isNotEmpty() -> SpatialOperationalState.RF_ONLY
            else -> SpatialOperationalState.UNAVAILABLE
        }
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        val pm = app.getSystemService(PowerManager::class.java)
        val thermal = if (Build.VERSION.SDK_INT >= 29 && pm != null) "Status ${pm.currentThermalStatus}" else "Nominal"

        mutable.update {
            it.copy(
                operationalState = opState,
                pose = pose,
                trajectory = traj,
                filteredRssi = filtered,
                registeredPoints = points,
                localizedTarget = est,
                heatmapCells = heat,
                diagnostics = it.diagnostics.copy(
                    imuHz = if (sensorsRegistered) imuEventsCount.get() / elapsedSec else 0f,
                    bleObsHz = bleEventsCount.get() / elapsedSec,
                    fusionHz = fusionUpdatesCount.get() / elapsedSec,
                    queueDepth = points.size,
                    droppedObservations = droppedCount.get(),
                    thermalStatus = thermal,
                    heapUsedMb = usedMb,
                    healthWarnings = warnings
                )
            )
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            imuEventsCount.incrementAndGet()
            when (event.sensor.type) {
                Sensor.TYPE_GYROSCOPE -> if (event.values.size >= 3) {
                    poseEstimator.onGyroscope(event.values[0], event.values[1], event.values[2], event.timestamp)
                }
                Sensor.TYPE_ACCELEROMETER -> if (event.values.size >= 3) {
                    poseEstimator.onAccelerometer(event.values[0], event.values[1], event.values[2], event.timestamp)
                }
                Sensor.TYPE_MAGNETIC_FIELD -> if (event.values.size >= 3) {
                    poseEstimator.onMagnetometer(event.values[0], event.values[1], event.values[2])
                }
                Sensor.TYPE_ROTATION_VECTOR -> if (event.values.size >= 4) {
                    poseEstimator.onRotationVector(event.values[0], event.values[1], event.values[2], event.values[3], fromMagnetometer = true)
                }
                Sensor.TYPE_GAME_ROTATION_VECTOR -> if (event.values.size >= 4) {
                    poseEstimator.onRotationVector(event.values[0], event.values[1], event.values[2], event.values[3], fromMagnetometer = false)
                }
                Sensor.TYPE_PRESSURE -> if (event.values.isNotEmpty()) poseEstimator.onBarometer(event.values[0])
                Sensor.TYPE_LIGHT -> if (event.values.isNotEmpty()) poseEstimator.onAmbientLight(event.values[0])
                Sensor.TYPE_PROXIMITY -> if (event.values.isNotEmpty()) poseEstimator.onProximity(event.values[0])
                Sensor.TYPE_STEP_DETECTOR -> {
                    poseEstimator.onHardwareStepDetected()
                    val pos = poseEstimator.snapshot(event.timestamp).positionMeters
                    synchronized(trajectoryBuffer) {
                        if (trajectoryBuffer.size >= 512) trajectoryBuffer.removeFirst()
                        trajectoryBuffer.addLast(pos)
                    }
                }
            }
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastUiPublishMs >= 160L) {
                lastUiPublishMs = nowMs
                val pose = poseEstimator.snapshot(event.timestamp)
                val traj = synchronized(trajectoryBuffer) { trajectoryBuffer.toList() }
                mutable.update { it.copy(pose = pose, trajectory = traj) }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun onCleared() {
        stopSpatialAcquisition("Bluetooth Spatial ViewModel cleared")
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(BluetoothSpatialViewModel::class.java))
            @Suppress("UNCHECKED_CAST")
            return BluetoothSpatialViewModel(context.applicationContext) as T
        }
    }
}

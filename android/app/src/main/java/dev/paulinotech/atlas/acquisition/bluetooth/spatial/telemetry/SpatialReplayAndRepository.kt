package dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry

import android.content.Context
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.LocalizedTargetEstimate
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Quaternion
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialCalibrationProfile
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatiallyRegisteredRfPoint
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Vec3
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.TitanFileEnvelope
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SpatialReplayFixture(
    val id: String,
    val title: String,
    val description: String,
    val targetAddress: String,
    val targetLabel: String,
    val truePosition: Vec3?,
    val points: List<SpatiallyRegisteredRfPoint>,
    val opticalPulses: List<Pair<Long, Float>> = emptyList(),
    val rfBursts: List<Pair<Long, Float>> = emptyList(),
    val magneticDisturbanceSimulated: Boolean = false
)

/**
 * Deterministic BSI spatial replay fixtures + Titan M2 ATLS1 encrypted session persistence.
 * Enables full automated verification of localization, GDOP rejection, cooperative ranging,
 * magnetic disturbance gating, and optical-RF correlation without physical hardware.
 */
object SpatialReplayEngine {

    fun builtInFixtures(): List<SpatialReplayFixture> {
        val truePos = Vec3(2.8f, 2.2f, 0f)
        // 1. Authorized calibration beacon surveyed along a 12-point circular arc (RSSI only)
        val arcPoints = (0 until 12).map { i ->
            val a = 2.0 * PI * i / 12.0
            val rx = (2.8 + 2.0 * cos(a)).toFloat()
            val ry = (2.2 + 2.0 * sin(a)).toFloat()
            val d = sqrt((truePos.x - rx) * (truePos.x - rx) + (truePos.y - ry) * (truePos.y - ry))
            val rssi = (-59.0 - 24.0 * log10(d.toDouble())).roundToInt() + (if (i % 3 == 0) 1 else -1)
            SpatiallyRegisteredRfPoint(
                timestampNanos = (i + 1) * 300_000_000L,
                pose = Vec3(rx, ry, 0f),
                orientation = Quaternion(),
                address = "24:0A:C4:11:22:33",
                rawRssiDbm = rssi,
                filteredRssiDbm = rssi.toFloat(),
                measurementStdMeters = 1.2f
            )
        }

        // 2. Cooperative precision ranging survey (BLE 6.0 CS / UWB authorized peer)
        val coopPoints = (0 until 10).map { i ->
            val a = 2.0 * PI * i / 10.0
            val rx = (2.8 + 2.5 * cos(a)).toFloat()
            val ry = (2.2 + 2.5 * sin(a)).toFloat()
            val d = sqrt((truePos.x - rx) * (truePos.x - rx) + (truePos.y - ry) * (truePos.y - ry))
            SpatiallyRegisteredRfPoint(
                timestampNanos = (i + 1) * 250_000_000L,
                pose = Vec3(rx, ry, 0f),
                orientation = Quaternion(),
                address = "DC:A6:32:AA:BB:CC",
                rawRssiDbm = (-59.0 - 22.0 * log10(d.toDouble())).roundToInt(),
                filteredRssiDbm = (-59.0 - 22.0 * log10(d.toDouble())).toFloat(),
                cooperativeRangeMeters = d + (if (i % 2 == 0) 0.08f else -0.06f),
                measurementStdMeters = 0.15f
            )
        }

        // 3. Collinear straight-line walk (must trigger underconstrained rejection — no fabricated pinpoint!)
        val collinearPoints = (0 until 8).map { i ->
            SpatiallyRegisteredRfPoint(
                timestampNanos = (i + 1) * 300_000_000L,
                pose = Vec3(i * 0.5f, 0f, 0f),
                orientation = Quaternion(),
                address = "7C:9E:BD:55:66:77",
                rawRssiDbm = -68 - (i % 3),
                filteredRssiDbm = (-68 - (i % 3)).toFloat(),
                measurementStdMeters = 1.6f
            )
        }

        // 4. Controlled LED-pulse + BLE advert burst synchronization experiment
        val optPulses = (0 until 20).map { i -> (i * 100L) to if (i % 4 == 0) 0.95f else 0.15f }
        val rfBursts = (0 until 20).map { i -> (i * 100L + 100L) to if (i % 4 == 0) -48f else -74f }

        return listOf(
            SpatialReplayFixture(
                id = "bsi-replay-arc-rssi",
                title = "Authorized ESP32 Beacon — 12-Point Survey Arc (RSSI)",
                description = "Circular walk around authorized calibration beacon at (2.8m, 2.2m); verifies weighted NLS convergence + uncertainty ellipse.",
                targetAddress = "24:0A:C4:11:22:33",
                targetLabel = "ESP32-LabBeacon-01",
                truePosition = truePos,
                points = arcPoints,
                opticalPulses = optPulses,
                rfBursts = rfBursts
            ),
            SpatialReplayFixture(
                id = "bsi-replay-coop-ranging",
                title = "Authorized RPi5 Peer — Cooperative Ranging (CS/UWB)",
                description = "Sub-meter cooperative range observations at 10 positions verifying tight uncertainty ellipse & <0.25m residual.",
                targetAddress = "DC:A6:32:AA:BB:CC",
                targetLabel = "RPi5-RangingPeer",
                truePosition = truePos,
                points = coopPoints
            ),
            SpatialReplayFixture(
                id = "bsi-replay-collinear",
                title = "Collinear Hallway Walk (Underconstrained Rejection)",
                description = "Straight-line trajectory verifying Atlas withholds point estimate and reports underconstrained geometry honestly.",
                targetAddress = "7C:9E:BD:55:66:77",
                targetLabel = "Collinear-Test-Node",
                truePosition = null,
                points = collinearPoints,
                magneticDisturbanceSimulated = true
            )
        )
    }
}

class SpatialObservationRepository(
    private val storageFile: File,
    private val encryptedReader: (File) -> String?,
    private val encryptedWriter: (File, String) -> Unit
) {
    constructor(context: Context) : this(
        storageFile = File(context.applicationContext.filesDir, SESSION_FILE),
        encryptedReader = { f -> TitanFileEnvelope.readTextWithLegacyMigration(context.applicationContext, f) },
        encryptedWriter = { f, text -> TitanFileEnvelope.writeEncryptedText(context.applicationContext, f, text) }
    )

    fun buildSessionExportJson(
        points: List<SpatiallyRegisteredRfPoint>,
        estimate: LocalizedTargetEstimate?,
        calibration: SpatialCalibrationProfile,
        redactAddresses: Boolean
    ): String {
        fun safeAddr(addr: String): String = if (redactAddresses && addr.length >= 8) "${addr.take(8)}:••:••:••" else addr
        return buildJsonObject {
            put("schema", JsonPrimitive("atlas-bsi-session-v1"))
            put("identifiersRedacted", JsonPrimitive(redactAddresses))
            put("savedAtMillis", JsonPrimitive(System.currentTimeMillis()))
            put("calibrationVersion", JsonPrimitive(calibration.version))
            put("pointCount", JsonPrimitive(points.size))
            if (estimate != null) {
                put("targetAddress", JsonPrimitive(safeAddr(estimate.targetAddress)))
                put("underconstrained", JsonPrimitive(estimate.underconstrained))
                put("uncertaintyRadiusMeters", JsonPrimitive(estimate.uncertaintyRadiusMeters))
                put("gdop", JsonPrimitive(estimate.gdop))
                put("method", JsonPrimitive(estimate.methodLabel))
                estimate.positionMeters?.let { pos ->
                    put("estX", JsonPrimitive(pos.x))
                    put("estY", JsonPrimitive(pos.y))
                    put("estZ", JsonPrimitive(pos.z))
                }
            }
            put("points", buildJsonArray {
                points.takeLast(256).forEach { p ->
                    add(buildJsonObject {
                        put("tsNanos", JsonPrimitive(p.timestampNanos))
                        put("x", JsonPrimitive(p.pose.x))
                        put("y", JsonPrimitive(p.pose.y))
                        put("z", JsonPrimitive(p.pose.z))
                        put("addr", JsonPrimitive(safeAddr(p.address)))
                        put("rawRssi", JsonPrimitive(p.rawRssiDbm))
                        put("filtRssi", JsonPrimitive(p.filteredRssiDbm))
                        p.cooperativeRangeMeters?.let { put("coopRangeM", JsonPrimitive(it)) }
                    })
                }
            })
        }.toString()
    }

    fun saveEncryptedSession(
        points: List<SpatiallyRegisteredRfPoint>,
        estimate: LocalizedTargetEstimate?,
        calibration: SpatialCalibrationProfile
    ): Result<String> {
        return try {
            val payload = buildSessionExportJson(points, estimate, calibration, redactAddresses = false)
            encryptedWriter(storageFile, payload)
            AtlasSecurityAuditLog.record("BSI_SESSION_SAVED", "Encrypted BSI session saved (${points.size} spatial RF points)")
            Result.success("Saved ${points.size} spatial observations to Titan M2 encrypted ATLS1 storage.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun loadEncryptedSessionRaw(): String? = try {
        encryptedReader(storageFile)
    } catch (_: Exception) {
        null
    }

    fun secureDeleteSession() {
        AtlasSecurityGuards.secureDeleteFile(storageFile)
        AtlasSecurityAuditLog.record("BSI_SESSION_SHREDDED", "Encrypted BSI session overwritten and removed")
    }

    companion object {
        const val SESSION_FILE = "atlas_bsi_sessions.atls1"
    }
}

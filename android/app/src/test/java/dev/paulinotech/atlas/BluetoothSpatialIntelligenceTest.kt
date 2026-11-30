package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.spatial.fusion.SpatialFusionEngine
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Quaternion
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialCalibrationProfile
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Vec3
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.pose.InertialStateEstimator
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.pose.QuaternionMath
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiFilterBank
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.radio.RssiPropagationModel
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialObservationRepository
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialReplayEngine
import dev.paulinotech.atlas.security.TitanFileEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Deterministic automated verification suite for Atlas Bluetooth Spatial Intelligence (BSI):
 * quaternion math, coordinate transforms, ZUPT inertial estimator, magnetometer disturbance gating,
 * Hampel + Kalman RSSI filtering, weighted NLS localization + GDOP rejection, heatmap bounds,
 * optical-RF correlation, Baseline A-F ablation study, encrypted persistence, and replay fixtures.
 */
class BluetoothSpatialIntelligenceTest {

    @Test
    fun quaternionAlgebraCoordinateTransformsAndIntegrationAreExact() {
        val q90Yaw = QuaternionMath.fromEulerDegrees(yawDeg = 90f, pitchDeg = 0f, rollDeg = 0f)
        val rotated = QuaternionMath.rotateVector(q90Yaw, Vec3(1f, 0f, 0f))
        assertEquals(0f, rotated.x, 1e-4f)
        assertEquals(1f, rotated.y, 1e-4f)
        assertEquals(0f, rotated.z, 1e-4f)

        val (yaw, pitch, roll) = QuaternionMath.toEulerDegrees(q90Yaw)
        assertEquals(90f, yaw, 0.2f)
        assertEquals(0f, pitch, 0.2f)
        assertEquals(0f, roll, 0.2f)

        // Integrating pi/2 rad/s around Z for 1.0 s in 100 steps must equal 90 deg yaw
        var q = Quaternion()
        val omega = Vec3(0f, 0f, (PI / 2.0).toFloat())
        repeat(100) { q = QuaternionMath.integrateAngularVelocity(q, omega, 0.01f) }
        val (intYaw, _, _) = QuaternionMath.toEulerDegrees(q)
        assertEquals(90f, intYaw, 0.5f)

        // Device <-> Rear Camera optical transform is an exact involution
        val v = Vec3(1.5f, -2.2f, 3.7f)
        val roundTrip = QuaternionMath.cameraOpticalToDevice(QuaternionMath.deviceToCameraOptical(v))
        assertEquals(v.x, roundTrip.x, 1e-5f)
        assertEquals(v.y, roundTrip.y, 1e-5f)
        assertEquals(v.z, roundTrip.z, 1e-5f)

        // Non-finite quaternion normalizes safely to identity
        val safe = QuaternionMath.normalize(Quaternion(Float.NaN, 0f, 0f, 0f))
        assertEquals(1f, safe.w, 1e-6f)
    }

    @Test
    fun inertialEstimatorEnforcesZuptMagneticDisturbanceGateAndBaroAltitude() {
        val est = InertialStateEstimator()
        // Stationary gravity reading -> ZUPT keeps velocity zero
        est.onAccelerometer(0f, 0f, 9.81f, 1_000_000_000L)
        est.onGyroscope(0.01f, -0.01f, 0.005f, 1_000_000_000L)
        est.onGyroscope(0.01f, -0.01f, 0.005f, 1_020_000_000L)
        assertTrue(est.snapshot().stationary)
        assertEquals(0f, est.snapshot().velocityMps.norm(), 1e-5f)

        // Strong metallic rack magnetic disturbance (~145 uT) must set disturbed flag & reject mag rotation vector
        est.onMagnetometer(120f, 80f, 10f)
        val disturbedSnap = est.snapshot()
        assertTrue(disturbedSnap.magneticDisturbanceDetected)
        assertTrue(disturbedSnap.magneticTrustFactor < 0.5f)

        val yawBefore = disturbedSnap.yawDeg
        val badMagQ = QuaternionMath.fromEulerDegrees(170f, 0f, 0f)
        est.onRotationVector(badMagQ.x, badMagQ.y, badMagQ.z, badMagQ.w, fromMagnetometer = true)
        assertEquals("Magnetically corrupted rotation vector must be gated during steel-rack disturbance", yawBefore, est.snapshot().yawDeg, 0.5f)

        // Barometer drop of ~0.12 hPa corresponds to ~+1 m elevation gain
        est.onBarometer(1013.25f)
        repeat(10) { est.onBarometer(1013.13f) }
        val alt = est.snapshot().relativeAltitudeMeters
        assertNotNull(alt)
        assertTrue("Expected positive relative altitude ~1 m, got $alt", alt!! > 0.4f && alt < 2.0f)

        // Step detection advances position and increases uncertainty monotonically
        val uBefore = est.snapshot().positionUncertaintyMeters
        est.onHardwareStepDetected(0.70f)
        assertTrue(est.snapshot().positionUncertaintyMeters > uBefore)
        assertEquals(1, est.snapshot().stepCount)

        // NaN/Inf inputs never corrupt state
        est.onAccelerometer(Float.NaN, Float.POSITIVE_INFINITY, 0f, 2_000_000_000L)
        est.onGyroscope(Float.NaN, 0f, 0f, 2_020_000_000L)
        assertTrue(est.snapshot().positionMeters.x.isFinite())
    }

    @Test
    fun rssiFilterRejectsMultipathSpikeOutliersAndPropagatesRangeUncertainty() {
        val bank = RssiFilterBank(windowSize = 16)
        val cal = SpatialCalibrationProfile(referenceRssiAt1m = -59f, pathLossExponentN = 2.4f)
        var last = bank.ingest("AA:BB:CC:00:00:01", "Beacon", -65, 100L, cal)
        for (i in 1..10) {
            last = bank.ingest("AA:BB:CC:00:00:01", "Beacon", -65 + (i % 2), (i + 1) * 100_000_000L, cal)
        }
        // Inject a severe -108 dBm multipath/coexistence outlier spike
        val afterSpike = bank.ingest("AA:BB:CC:00:00:01", "Beacon", -108, 1_500_000_000L, cal)
        assertTrue("Hampel filter must flag and reject extreme -108 dBm spike", afterSpike.outliersRejected >= 1)
        assertTrue("Kalman estimate must remain near -65 dBm (got ${afterSpike.kalmanRssiDbm})", abs(afterSpike.kalmanRssiDbm - (-65f)) < 4f)

        val (dNear, _) = RssiPropagationModel.estimateDistanceAndUncertainty(-59f, 3f, -59f, 2.4f)
        val (dFar, stdFar) = RssiPropagationModel.estimateDistanceAndUncertainty(-83f, 5f, -59f, 2.4f)
        assertEquals(1.0f, dNear, 0.1f)
        assertTrue("Weaker RSSI must map to larger estimated range ($dFar > $dNear)", dFar > dNear * 5f)
        assertTrue("Range uncertainty must be explicit and positive", stdFar >= 1.0f)
    }

    @Test
    fun spatialFusionConvergesOnArcAndCoopRangingWhileRejectingCollinearGeometry() {
        val fixtures = SpatialReplayEngine.builtInFixtures()
        val cal = SpatialCalibrationProfile(referenceRssiAt1m = -59f, pathLossExponentN = 2.4f, isDeviceCalibrated = true)

        // 1. Cooperative ranging 10-point arc converges tightly (< 0.35 m error)
        val coopFix = fixtures.first { it.id == "bsi-replay-coop-ranging" }
        val coopEst = SpatialFusionEngine.localizeStationaryTarget(coopFix.targetAddress, coopFix.targetLabel, coopFix.points, cal)
        assertFalse(coopEst.underconstrained)
        assertNotNull(coopEst.positionMeters)
        val truePos = coopFix.truePosition!!
        val errCoop = sqrt(
            (coopEst.positionMeters!!.x - truePos.x) * (coopEst.positionMeters!!.x - truePos.x) +
                (coopEst.positionMeters!!.y - truePos.y) * (coopEst.positionMeters!!.y - truePos.y)
        )
        assertTrue("Cooperative ranging localization error must be < 0.35 m (got $errCoop m)", errCoop < 0.35f)

        // 2. RSSI 12-point arc converges within ~1.0 m with valid uncertainty ellipse
        val rssiFix = fixtures.first { it.id == "bsi-replay-arc-rssi" }
        val rssiEst = SpatialFusionEngine.localizeStationaryTarget(rssiFix.targetAddress, rssiFix.targetLabel, rssiFix.points, cal)
        assertFalse(rssiEst.underconstrained)
        assertNotNull(rssiEst.positionMeters)
        val errRssi = sqrt(
            (rssiEst.positionMeters!!.x - truePos.x) * (rssiEst.positionMeters!!.x - truePos.x) +
                (rssiEst.positionMeters!!.y - truePos.y) * (rssiEst.positionMeters!!.y - truePos.y)
        )
        assertTrue("Calibrated circular RSSI survey error should be < 1.0 m (got $errRssi m)", errRssi < 1.0f)

        // 3. Collinear straight-line walk MUST be rejected as underconstrained (no fabricated point!)
        val colFix = fixtures.first { it.id == "bsi-replay-collinear" }
        val colEst = SpatialFusionEngine.localizeStationaryTarget(colFix.targetAddress, colFix.targetLabel, colFix.points, cal)
        assertTrue("Collinear geometry MUST be marked underconstrained", colEst.underconstrained)
        assertNull("Underconstrained geometry MUST withhold fabricated point estimate", colEst.positionMeters)

        // 4. Spatial heatmap distinguishes directly sampled vs interpolated cells and leaves far space unsampled
        val heat = SpatialFusionEngine.buildSpatialHeatmap(rssiFix.points, rssiFix.targetAddress)
        assertTrue(heat.any { it.directlySampled })
        assertTrue(heat.any { !it.directlySampled })

        // 5. Controlled optical-RF pulse correlation detects exact +100 ms lag
        val corr = SpatialFusionEngine.correlateOpticalAndRfSeries(rssiFix.opticalPulses, rssiFix.rfBursts)
        assertTrue("Expected statistically consistent optical-RF correlation (r=${corr.pearsonR})", corr.statisticallyConsistent)
        assertEquals(100L, corr.bestLagMs)
    }

    @Test
    fun reproducibleAblationStudyAndEncryptedSessionExportWorkCleanly() {
        val rows = SpatialFusionEngine.runReproducibleAblationStudy(trials = 12)
        assertEquals(5, rows.size)
        val rawRssi = rows.first()
        val coop = rows.last()
        assertTrue(
            "Cooperative ranging RMSE (${coop.rmseMeters}m) must beat raw RSSI RMSE (${rawRssi.rmseMeters}m)",
            coop.rmseMeters < rawRssi.rmseMeters
        )

        // Encrypted session repository round-trip & address redaction
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val file = File.createTempFile("atlas-bsi-", ".atls1")
        try {
            val repo = SpatialObservationRepository(
                storageFile = file,
                encryptedReader = { f -> TitanFileEnvelope.decryptWithKey(key, f.readText()) },
                encryptedWriter = { f, plain -> TitanFileEnvelope.writeEncryptedText(f, plain) { TitanFileEnvelope.encryptWithKey(key, it) } }
            )
            val fix = SpatialReplayEngine.builtInFixtures().first()
            val cal = SpatialCalibrationProfile()
            val est = SpatialFusionEngine.localizeStationaryTarget(fix.targetAddress, fix.targetLabel, fix.points, cal)
            assertTrue(repo.saveEncryptedSession(fix.points, est, cal).isSuccess)
            assertTrue(file.readText().startsWith(TitanFileEnvelope.MAGIC_PREFIX))
            assertFalse(file.readText().contains("24:0A:C4:11:22:33"))

            val redacted = repo.buildSessionExportJson(fix.points, est, cal, redactAddresses = true)
            assertTrue(redacted.contains("\"identifiersRedacted\":true"))
            assertFalse(redacted.contains("24:0A:C4:11:22:33"))
            assertTrue(redacted.contains("24:0A:C4:••:••:••"))
        } finally {
            file.delete()
        }
    }
}

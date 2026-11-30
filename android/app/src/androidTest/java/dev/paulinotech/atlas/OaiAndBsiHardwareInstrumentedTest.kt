package dev.paulinotech.atlas

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.SensorCapabilityRegistry
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.fusion.SpatialFusionEngine
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.SpatialCalibrationProfile
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialObservationRepository
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.telemetry.SpatialReplayEngine
import dev.paulinotech.atlas.acquisition.optical.AssetClassificationEngine
import dev.paulinotech.atlas.acquisition.optical.AssetEvidenceRepository
import dev.paulinotech.atlas.acquisition.optical.CameraCapabilityRepository
import dev.paulinotech.atlas.acquisition.optical.OpticalTelemetry
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import dev.paulinotech.atlas.security.TitanFileEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live Pixel 10 Pro XL hardware characterization & Titan M2 encrypted persistence test for OAI + BSI.
 */
@RunWith(AndroidJUnit4::class)
class OaiAndBsiHardwareInstrumentedTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    @Test
    fun pixelCamera2AndTensorG5RuntimeAndSensorCapabilitiesCharacterizeCleanly() {
        val camCaps = CameraCapabilityRepository(app).inspectRearCamera()
        assertTrue("Rear camera must be enumerated on Pixel", camCaps.available)
        assertNotNull(camCaps.cameraId)
        android.util.Log.i("AtlasOaiBsiHW", "CAMERA2 id=${camCaps.cameraId} level=${camCaps.hardwareLevel} ts=${camCaps.timestampSource} macro=${camCaps.macroSupported} intr=${camCaps.intrinsicsSummary}")

        val backend = AssetClassificationEngine.verifyTensorG5Runtime(app)
        android.util.Log.i("AtlasOaiBsiHW", "BACKEND active=${backend.activeBackend} verifiedTpu=${backend.verifiedHardwareTpu}")
        val bench = AssetClassificationEngine.runReproducibleBenchmark(app, iterations = 15)
        assertTrue("Expected at least 3 benchmark stages", bench.size >= 3)
        bench.forEach { b ->
            android.util.Log.i("AtlasOaiBsiHW", "BENCH ${b.stage} [${b.backend}] verified=${b.verified} p50=${"%.2f".format(b.p50Ms)}ms p95=${"%.2f".format(b.p95Ms)}ms")
        }

        val sensors = SensorCapabilityRegistry(app).enumerateAll()
        assertTrue("Expected >=18 capability items enumerated", sensors.size >= 18)
        val operationalCount = sensors.count { it.availability.code == "OK" }
        android.util.Log.i("AtlasOaiBsiHW", "SENSORS total=${sensors.size} operational=$operationalCount")
        assertTrue("Pixel must expose operational IMU/environmental sensors", operationalCount >= 10)
    }

    @Test
    fun oaiAndBsiEncryptedTitanPersistenceAndReplayPassOnPixel() {
        val oaiFile = File(app.cacheDir, "test_oai_pixel.atls1")
        val bsiFile = File(app.cacheDir, "test_bsi_pixel.atls1")
        try {
            val oaiRepo = AssetEvidenceRepository(
                storageFile = oaiFile,
                encryptedReader = { f -> TitanFileEnvelope.readTextWithLegacyMigration(app, f) },
                encryptedWriter = { f, t -> TitanFileEnvelope.writeEncryptedText(app, f, t) }
            )
            val asset = PhysicalAsset(
                atlasAssetId = "OAI-PX-01",
                category = HardwareCategory.ETHERNET_SWITCH,
                manufacturer = "Cisco",
                model = "WS-C2960X-24PS-L",
                serialNumber = "FCW2140A0BC",
                physicalMacs = listOf("3C:CE:73:4A:91:08"),
                firstObservedMillis = 1000L,
                lastObservedMillis = 2000L
            )
            assertTrue(oaiRepo.saveAll(listOf(asset)))
            assertTrue(oaiFile.readText().startsWith(TitanFileEnvelope.MAGIC_PREFIX))
            assertFalse(oaiFile.readText().contains("FCW2140A0BC"))
            assertEquals("FCW2140A0BC", oaiRepo.loadAll().first().serialNumber)

            val bsiRepo = SpatialObservationRepository(
                storageFile = bsiFile,
                encryptedReader = { f -> TitanFileEnvelope.readTextWithLegacyMigration(app, f) },
                encryptedWriter = { f, t -> TitanFileEnvelope.writeEncryptedText(app, f, t) }
            )
            val fix = SpatialReplayEngine.builtInFixtures().first()
            val cal = SpatialCalibrationProfile()
            val est = SpatialFusionEngine.localizeStationaryTarget(fix.targetAddress, fix.targetLabel, fix.points, cal)
            assertFalse(est.underconstrained)
            assertTrue(bsiRepo.saveEncryptedSession(fix.points, est, cal).isSuccess)
            assertTrue(bsiFile.readText().startsWith(TitanFileEnvelope.MAGIC_PREFIX))

            // OAI replay sanity
            val oaiFix = OpticalTelemetry.builtInFixtures().first()
            val obs = OpticalTelemetry.replayFixtureToObservation(oaiFix)
            assertEquals(HardwareCategory.ETHERNET_SWITCH, obs.detections.first().category)
        } finally {
            oaiFile.delete()
            bsiFile.delete()
        }
    }
}

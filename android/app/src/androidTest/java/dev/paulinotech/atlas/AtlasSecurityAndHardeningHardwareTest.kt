package dev.paulinotech.atlas

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleSpatialAnalyzer
import dev.paulinotech.atlas.acquisition.bluetooth.PhoneOrientation
import dev.paulinotech.atlas.acquisition.lab.EmfUiState
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.PhoneSelfNoiseArbitrator
import dev.paulinotech.atlas.acquisition.lab.SignalGenUiState
import dev.paulinotech.atlas.acquisition.lab.ThermalPowerUiState
import dev.paulinotech.atlas.security.AtlasRuntimeDefense
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.TitanFileEnvelope
import dev.paulinotech.atlas.telemetry.TelemetryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live Pixel 10 Pro XL Hardware Security, Hardening, Claim-Check & Spatial Solver Suite:
 * 1) SQLCipher AES-256 + Titan M2 StrongBox database encryption verification on real disk file
 * 2) TitanFileEnvelope (ATLS1 AES-256-GCM) real hardware encrypt / decrypt / tamper rejection
 * 3) AtlasRuntimeDefense security dossier inspection on real device
 * 4) App TX/Net Lock enforcement + kernel TrafficStats.getUidTxBytes delta + OS Airplane Mode readback
 * 5) HMAC-SHA256 chained RAM Security Audit Log integrity verification
 * 6) PhoneSelfNoiseArbitrator cross-talk detection sanity check
 * 7) BleSpatialAnalyzer 256-pt Geodesic Fibonacci-Sphere Bayesian + MAD outlier rejection on Tensor G5 ARMv9
 */
@RunWith(AndroidJUnit4::class)
class AtlasSecurityAndHardeningHardwareTest {

    @Test
    fun sqlCipherAtls1RuntimeDefenseAndAppTxNetLockVerifyOnPixel() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        // 1. SQLCipher AES-256 Encrypted Room Database on Pixel 10 Pro XL (16KB page aligned)
        val repo = TelemetryRepository.get(ctx)
        assertNotNull(repo)
        val encActive = TelemetryRepository.isEncryptedStorageActive(ctx)
        val encDbFile = ctx.getDatabasePath("atlas-telemetry-enc.db")
        val dbKeyFile = File(ctx.filesDir, "atlas_db_key.atls1")
        assertTrue("Expected SQLCipher encrypted storage active", encActive)
        assertTrue("Expected atlas-telemetry-enc.db on disk", encDbFile.isFile)
        assertTrue("Expected ATLS1 sealed DB key on disk", TitanFileEnvelope.auditFileEncryptionStatus(dbKeyFile).startsWith("ATLS1"))
        val header = encDbFile.inputStream().use { inp ->
            val buf = ByteArray(16)
            val n = inp.read(buf)
            if (n > 0) String(buf, 0, n, Charsets.US_ASCII) else ""
        }
        assertFalse("Encrypted SQLCipher DB must NOT start with plaintext SQLite header!", header.startsWith("SQLite format 3"))
        Log.i("AtlasHardeningHW", "SQLCIPHER active=$encActive dbBytes=${encDbFile.length()} keyStatus=${TitanFileEnvelope.auditFileEncryptionStatus(dbKeyFile)} headerPlaintext=false")

        // 2. TitanFileEnvelope ATLS1 real StrongBox round-trip + GCM tamper detection
        val tmpFile = File(ctx.cacheDir, "atlas_hw_envelope_probe_${System.currentTimeMillis()}.atls1")
        try {
            val payload = "TitanM2-Envelope-Hardware-Test-Payload-OK"
            TitanFileEnvelope.writeEncryptedText(ctx, tmpFile, payload)
            val diskRaw = tmpFile.readText(Charsets.UTF_8)
            assertTrue("Disk content must start with ATLS1:", diskRaw.startsWith(TitanFileEnvelope.MAGIC_PREFIX))
            assertFalse("Plaintext must never appear on disk", diskRaw.contains(payload))
            assertEquals(payload, TitanFileEnvelope.readTextWithLegacyMigration(ctx, tmpFile))

            // Flip last ciphertext character to confirm AES-GCM tag rejects tampering
            val tampered = diskRaw.dropLast(1) + if (diskRaw.last() == 'A') 'B' else 'A'
            tmpFile.writeText(tampered, Charsets.UTF_8)
            try {
                TitanFileEnvelope.readTextWithLegacyMigration(ctx, tmpFile)
                fail("Tampered ATLS1 ciphertext must fail GCM authentication")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message?.contains("could not be decrypted") == true)
            }
            assertEquals("Tampered file must remain untouched", tampered, tmpFile.readText(Charsets.UTF_8))
            Log.i("AtlasHardeningHW", "ATLS1_ENVELOPE roundTrip=OK tamperRejected=OK")
        } finally {
            AtlasSecurityGuards.secureDeleteFile(tmpFile)
            assertFalse("secureDeleteFile must remove temp file", tmpFile.exists())
        }

        // 3. AtlasRuntimeDefense security dossier
        val defense = AtlasRuntimeDefense.inspect(ctx)
        assertTrue("Expected APK signing SHA-256", defense.apkSigningSha256.length >= 64)
        assertTrue("Expected telemetryDbEncrypted=true", defense.telemetryDbEncrypted)
        assertEquals("Expected zero user MITM root CAs on stock test device", 0, defense.userRootCaCount)
        Log.i(
            "AtlasHardeningHW",
            "RUNTIME_DEFENSE verdict=${defense.verdict} tracerPid=${defense.tracerPid} dbg=${defense.debuggerAttached} extDisplays=${defense.externalDisplays.size} userCAs=${defense.userRootCaCount} proxy=${defense.activeHttpProxy} debuggable=${defense.buildDebuggable} airplane=${defense.osAirplaneModeOn} apkSha=${defense.apkSigningSha256.take(23)}..."
        )

        // 4. App TX/Net Lock enforcement + kernel TrafficStats UID TX delta
        val priorLock = AtlasSecurityGuards.isAirGapEnabled()
        try {
            AtlasSecurityGuards.setAirGapMode(true)
            assertTrue(AtlasSecurityGuards.isAirGapEnabled())
            var netBlocked = false
            try { AtlasSecurityGuards.assertNetworkAllowed("HWTestSocket") } catch (_: SecurityException) { netBlocked = true }
            var rfBlocked = false
            try { AtlasSecurityGuards.assertActiveRfTxAllowed("HWTestBleAdv") } catch (_: SecurityException) { rfBlocked = true }
            assertTrue("assertNetworkAllowed must throw when App TX/Net Lock is ON", netBlocked)
            assertTrue("assertActiveRfTxAllowed must throw when App TX/Net Lock is ON", rfBlocked)
            val txDelta = AtlasSecurityGuards.uidTxBytesSinceLock()
            assertNotNull("Expected kernel TrafficStats UID TX byte delta on Pixel", txDelta)
            assertEquals("Expected 0 UID TX bytes while locked and idle", 0L, txDelta)
            Log.i("AtlasHardeningHW", "APP_TX_NET_LOCK netBlocked=true rfBlocked=true uidTxDelta=$txDelta airplane=${AtlasSecurityGuards.isOsAirplaneModeOn(ctx)}")
        } finally {
            AtlasSecurityGuards.setAirGapMode(priorLock)
        }

        // 5. HMAC-SHA256 Chained RAM Security Audit Log integrity
        AtlasSecurityAuditLog.record("HW_TEST_PROBE", "Pixel 10 Pro XL on-device audit chain verification")
        assertTrue("HMAC-SHA256 audit chain integrity must hold", AtlasSecurityAuditLog.verifyChainIntegrity())
        Log.i("AtlasHardeningHW", "AUDIT_CHAIN entries=${AtlasSecurityAuditLog.entries.value.size} integrity=VERIFIED")

        // 6. PhoneSelfNoiseArbitrator live scenario sanity
        val noisy = PhoneSelfNoiseArbitrator.evaluate(
            HardwareLabUiState(
                thermalPower = ThermalPowerUiState(running = true, chargeSource = "USB-PD Charging", powerWatts = 6.2f),
                emf = EmfUiState(running = true),
                signalGen = SignalGenUiState(playing = true, freqHz = 1000)
            ),
            bleScanning = true
        )
        assertTrue("Expected active charging/EMF cross-talk advisory", noisy.advisories.isNotEmpty())
        Log.i("AtlasHardeningHW", "SELF_NOISE sources=${noisy.activeSources.size} advisories=${noisy.advisories.size}")

        // 7. BleSpatialAnalyzer 3D Bayesian + MAD outlier rejection timing on Tensor G5 ARMv9
        val now = 1_700_000_000_000L
        fun obs(id: Int, rssi: Int, x: Float, y: Float, z: Float, t: Long) = BleObservation(
            eventId = "hw-$id",
            address = "AA:BB:CC:DD:EE:01",
            observedAtMillis = t,
            receivedElapsedNanos = t * 1_000_000L,
            sourceElapsedNanos = t * 1_000_000L,
            rssiDbm = rssi,
            connectable = true,
            advertisement = Advertisement(name = "TestBeacon", txPowerDbm = -59),
            phoneOrientation = PhoneOrientation(x, y, z, t * 1_000_000L),
            orientationSessionId = "hw-s1",
            scanSequence = id.toLong(),
            resultTxPowerDbm = -59
        )
        val samples = mutableListOf<BleObservation>()
        // Realistic 360° directional sweep: strong East (+X) at -50 dBm, body-shadowed N/S/W at -70..-76 dBm,
        // plus a single -18 dBm glitch spike pointing West (-X) that MAD outlier rejection must discard!
        for (i in 0 until 8) {
            samples += obs(i, -50 + (i % 3) - 1, 1f, 0f, 0f, now - i * 100L) // East (+X) strong
        }
        for (i in 0 until 4) {
            samples += obs(10 + i, -70, 0f, 0f, 1f, now - i * 100L)  // North (+Z) shadowed
            samples += obs(20 + i, -72, 0f, 0f, -1f, now - i * 100L) // South (-Z) shadowed
            samples += obs(30 + i, -76, -1f, 0f, 0f, now - i * 100L) // West (-X) torso-blocked
        }
        samples += obs(99, -18, -1f, 0f, 0f, now) // Impossible -18 dBm glitch spike pointing West
        // Warmup + measure
        BleSpatialAnalyzer.analyze(samples, "AA:BB:CC:DD:EE:01", now)
        val sol = BleSpatialAnalyzer.analyze(samples, "AA:BB:CC:DD:EE:01", now)
        assertNotNull(sol)
        assertTrue("Expected MAD outlier rejection on -18 dBm glitch spike", sol!!.outliersRejected >= 1)
        assertTrue("Expected bearing close to East (90 deg), got ${sol.azimuthDeg}", kotlin.math.abs(sol.azimuthDeg - 90) <= 20)
        Log.i("AtlasHardeningHW", "BLE_SPATIAL_3D az=${sol.azimuthDeg}deg el=${sol.elevationDeg}deg conf=${sol.confidencePct}% outliersRejected=${sol.outliersRejected} solveUs=${sol.solveMicros}")
    }
}

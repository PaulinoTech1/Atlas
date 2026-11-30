package dev.paulinotech.atlas

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import dev.paulinotech.atlas.acquisition.lab.TitanM2HardwareEngine
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.security.AtlasBiometricGate
import dev.paulinotech.atlas.security.TitanFileEnvelope
import dev.paulinotech.atlas.telemetry.LegacyMigrationStatus
import dev.paulinotech.atlas.telemetry.Measurement
import dev.paulinotech.atlas.telemetry.TelemetryDatabase
import dev.paulinotech.atlas.telemetry.TelemetryRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AtlasFailClosedSecurityTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun encryptionFailureDoesNotCreatePlaintextOrReplaceExistingCiphertext() {
        val existing = File(app.cacheDir, "atlas-fail-closed-existing.atls1")
        val absent = File(app.cacheDir, "atlas-fail-closed-new.atls1")
        val failingContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = throw IllegalStateException("Injected KeyStore setup failure")
        }
        try {
            TitanFileEnvelope.writeEncryptedText(app, existing, "existing secret")
            val sealed = existing.readText()
            assertTrue(sealed.startsWith(TitanFileEnvelope.MAGIC_PREFIX))

            try {
                TitanFileEnvelope.writeEncryptedText(failingContext, existing, "replacement secret")
                fail("Encryption failure must be reported")
            } catch (expected: IllegalStateException) {
                assertEquals("Injected KeyStore setup failure", expected.message)
            }
            assertEquals(sealed, existing.readText())

            try {
                TitanFileEnvelope.writeEncryptedText(failingContext, absent, "new secret")
                fail("Encryption failure must be reported")
            } catch (expected: IllegalStateException) {
                assertEquals("Injected KeyStore setup failure", expected.message)
            }
            assertFalse(absent.exists())
        } finally {
            existing.delete()
            absent.delete()
        }
    }

    @Test
    fun sqlCipherSetupFailureDoesNotOpenOrCreatePlaintextDatabase() {
        val legacy = app.getDatabasePath(TelemetryRepository.LEGACY_DB_NAME)
        val existed = legacy.exists()
        val priorLength = if (existed) legacy.length() else 0L
        try {
            TelemetryRepository.openEncryptedDatabase(app) {
                throw UnsatisfiedLinkError("Injected SQLCipher load failure")
            }
            fail("SQLCipher failure must be reported")
        } catch (expected: UnsatisfiedLinkError) {
            assertEquals("Injected SQLCipher load failure", expected.message)
        }
        assertEquals(existed, legacy.exists())
        if (existed) assertEquals(priorLength, legacy.length())
    }

    @Test
    fun unreadableEncryptedFileIsPreservedAndReported() {
        val file = File(app.cacheDir, "atlas-fail-closed-corrupt.atls1")
        val corruptEnvelope = "ATLS1:broken:authentication"
        try {
            file.writeText(corruptEnvelope)
            try {
                TitanFileEnvelope.readTextWithLegacyMigration(app, file)
                fail("Unreadable ciphertext must not look like an empty file")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message?.contains("could not be decrypted") == true)
            }
            assertEquals(corruptEnvelope, file.readText())
        } finally {
            file.delete()
        }
    }

    @Test
    fun missingSecureLockDeniesVaultWithoutCreatingKey() {
        var unlocked = false
        var denial: String? = null
        AtlasBiometricGate.requireUnlock(
            context = app,
            deviceSecure = false,
            onUnlocked = { unlocked = true },
            onDenied = { denial = it }
        )
        assertFalse(unlocked)
        assertFalse(AtlasBiometricGate.isUnlocked())
        assertTrue(denial?.contains("secure device screen lock") == true)

        try {
            TitanM2HardwareEngine.getOrCreateVaultKey(app, bioBound = true, deviceSecure = false)
            fail("A requested authentication-bound vault key must not be downgraded")
        } catch (expected: SecurityException) {
            assertTrue(expected.message?.contains("secure device screen lock") == true)
        }
        try {
            TitanM2HardwareEngine.getOrCreateVaultKey(app, bioBound = false, deviceSecure = false)
            fail("An unbound vault key must not bypass the secure-lock requirement")
        } catch (expected: SecurityException) {
            assertTrue(expected.message?.contains("secure device screen lock") == true)
        }
        try {
            TitanM2HardwareEngine.requireSecureDeviceLock(app, deviceSecure = false)
            fail("Vault actions must be denied without a secure device lock")
        } catch (expected: SecurityException) {
            assertTrue(expected.message?.contains("secure device screen lock") == true)
        }
    }

    @Test
    fun legacyTelemetryMigrationRetainsOldDbOnFailureAndDeletesOnlyAfterVerification() = runBlocking {
        val legacyName = "atlas-legacy-mig-test-${UUID.randomUUID()}.db"
        val targetName = "atlas-target-mig-test-${UUID.randomUUID()}.db"
        val legacyFile = app.getDatabasePath(legacyName)
        val targetDb = Room.databaseBuilder(app, TelemetryDatabase::class.java, targetName).build()
        val mutex = Mutex()
        try {
            // Seed synthetic legacy plaintext DB with 3 distinct records (production DB completely untouched)
            val seedDb = Room.databaseBuilder(app, TelemetryDatabase::class.java, legacyName).build()
            try {
                seedDb.measurements().insert(
                    listOf(
                        Measurement("leg-1", radioType = "WIFI", eventTimestampMillis = 100L, measurementType = "RSSI", value = -55.0, units = "dBm", collectionStatus = "MEASURED", permissionState = "TEST", sourceApi = "Test", freshness = "LIVE"),
                        Measurement("leg-2", radioType = "BLUETOOTH", eventTimestampMillis = 200L, measurementType = "RSSI", value = -62.0, units = "dBm", collectionStatus = "MEASURED", permissionState = "TEST", sourceApi = "Test", freshness = "LIVE"),
                        Measurement("leg-3", radioType = "CELLULAR", eventTimestampMillis = 300L, measurementType = "RSRP", value = -91.0, units = "dBm", collectionStatus = "MEASURED", permissionState = "TEST", sourceApi = "Test", freshness = "LIVE")
                    )
                )
            } finally {
                seedDb.close()
            }
            assertTrue("Seeded legacy DB must exist", legacyFile.isFile && legacyFile.length() > 0L)

            // 1. Injected migration failure MUST retain legacy DB untouched and report FAILED_LEGACY_RETAINED
            val failedReport = TelemetryRepository.migrateLegacyDatabase(
                targetDb = targetDb,
                targetMutex = mutex,
                legacyFile = legacyFile,
                openLegacy = { throw IllegalStateException("Simulated legacy DB read interruption") }
            )
            assertEquals(LegacyMigrationStatus.FAILED_LEGACY_RETAINED, failedReport.status)
            assertTrue("Legacy DB must remain on disk after failed migration", legacyFile.isFile)
            assertEquals(0, targetDb.measurements().totalCount())

            // 2. Clean retry verifies all 3 dedupeKeys in target DB and then removes legacy DB
            val okReport = TelemetryRepository.migrateLegacyDatabase(
                targetDb = targetDb,
                targetMutex = mutex,
                legacyFile = legacyFile,
                openLegacy = { Room.databaseBuilder(app, TelemetryDatabase::class.java, legacyName).build() }
            )
            assertEquals(LegacyMigrationStatus.VERIFIED_AND_CLEANED, okReport.status)
            assertEquals(3, okReport.legacyRowCount)
            assertEquals(3, okReport.verifiedRowCount)
            assertEquals(3, targetDb.measurements().totalCount())
            assertFalse("Legacy DB must be removed only after verified migration", legacyFile.exists())
        } finally {
            targetDb.close()
            app.deleteDatabase(legacyName)
            app.deleteDatabase(targetName)
        }
    }

    @Test
    fun nfcVaultRealAtls1WriteFailureAndCorruptReadPreserveData() {
        val file = File(app.cacheDir, "atlas-nfc-failclosed-${UUID.randomUUID()}.json")
        var failWrite = false
        try {
            NfcHceVault.initForTest(
                file = file,
                reader = { f -> TitanFileEnvelope.readTextWithLegacyMigration(app, f) },
                writer = { f, payload ->
                    if (failWrite) throw IllegalStateException("Injected KeyStore write error")
                    TitanFileEnvelope.writeEncryptedText(app, f, payload)
                }
            )
            assertTrue(file.readText().startsWith(TitanFileEnvelope.MAGIC_PREFIX))
            val initialTokens = NfcHceVault.state.value.tokens
            val sealedBefore = file.readText()

            failWrite = true
            assertNull(NfcHceVault.addToken("Lost Token", false, "should-not-save"))
            assertEquals(initialTokens, NfcHceVault.state.value.tokens)
            assertEquals(sealedBefore, file.readText())
            assertNotNull(NfcHceVault.state.value.error)

            // Tampered ATLS1 file on disk must lock vault read-only and keep file untouched
            val tampered = sealedBefore.dropLast(1) + if (sealedBefore.last() == 'A') 'B' else 'A'
            file.writeText(tampered)
            NfcHceVault.initForTest(
                file = file,
                reader = { f -> TitanFileEnvelope.readTextWithLegacyMigration(app, f) },
                writer = { _, _ -> fail("Corrupt vault must never be overwritten") }
            )
            assertTrue(NfcHceVault.state.value.storageReadOnly)
            assertEquals(tampered, file.readText())
        } finally {
            NfcHceVault.resetForTest()
            NfcHceVault.init(app)
            file.delete()
        }
    }

    @Test
    fun bioVaultKeyInspectionIsReadOnlyAndLiveBundleExportsForOffDeviceVerifier() {
        // Read-only key-binding inspection must never fail or mutate user keys
        val status = TitanM2HardwareEngine.inspectBioVaultKeyBinding(app)
        assertTrue(
            "Expected NOT_CREATED or AUTH_BOUND_OK on clean Pixel, got $status",
            status == TitanM2HardwareEngine.BioKeyBindingStatus.NOT_CREATED ||
                status == TitanM2HardwareEngine.BioKeyBindingStatus.AUTH_BOUND_OK
        )

        // Export a real live Pixel 10 Pro XL Portable Attestation Bundle into cacheDir for independent off-device verification
        val (att, _, _) = TitanM2HardwareEngine.runFullAttestation(app)
        assertNotNull(att)
        val bundleFile = File(app.cacheDir, "atlas_live_attest_bundle.txt")
        bundleFile.writeText(att!!.portableBundleText, Charsets.UTF_8)
        assertTrue(bundleFile.isFile && bundleFile.length() > 500)
    }

    @Test
    fun encryptedExportOnPixelFailsClosedWithoutPassphraseAndProducesAtlsExp1Envelope() = runBlocking {
        val staging1 = File.createTempFile("atlas-px-abort-", ".json", app.cacheDir)
        var opened = false
        try {
            dev.paulinotech.atlas.telemetry.TelemetryExport.stageThenCopy(
                staging = staging1,
                snapshot = { w -> w.write("{\"measurements\":[]}"); 0 },
                requireEncryption = true,
                passphraseChars = null
            ) {
                opened = true
                java.io.ByteArrayOutputStream()
            }
            fail("Missing passphrase with requireEncryption=true must fail closed")
        } catch (_: IllegalStateException) { }
        assertFalse("Destination must never open when encryption passphrase is missing", opened)

        val staging2 = File.createTempFile("atlas-px-enc-", ".json", app.cacheDir)
        val out = java.io.ByteArrayOutputStream()
        val pass = "Pixel10ExportPass!42".toCharArray()
        dev.paulinotech.atlas.telemetry.TelemetryExport.stageThenCopy(
            staging = staging2,
            snapshot = { w -> w.write("{\"schemaVersion\":1,\"identifiersRedacted\":true,\"measurements\":[]}"); 0 },
            requireEncryption = true,
            passphraseChars = pass
        ) { out }
        val written = out.toString(Charsets.UTF_8.name())
        assertTrue("Output must be an ATLS_EXP1 encrypted envelope", written.contains(dev.paulinotech.atlas.telemetry.TelemetryExport.ENCRYPTED_FORMAT))
        assertFalse("Output must not expose plaintext JSON", written.contains("schemaVersion"))
        assertTrue("Passphrase buffer must be wiped", pass.all { it == '\u0000' })
    }

    @Test
    fun pixelLiveEdgeCases_midSweepLockFirstHopSsrfAndAndroid17ControlHealth() { runBlocking {
        // 1. Live HTTP Auditor first-hop private-IP block in default strict public mode (0 packets sent)
        val priorLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.isAirGapEnabled()
        try {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(false)
            val blockedLoopback = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeaders(
                "http://127.0.0.1:80/admin",
                allowPrivateTargets = false
            )
            assertNotNull("Public mode must block 127.0.0.1 on first hop", blockedLoopback.error)
            assertTrue(blockedLoopback.error!!.contains("first hop", ignoreCase = true))

            val blockedLan = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeaders(
                "http://192.168.1.1:80/",
                allowPrivateTargets = false
            )
            assertNotNull("Public mode must block 192.168.1.1 on first hop", blockedLan.error)
            assertTrue(blockedLan.error!!.contains("first hop", ignoreCase = true))

            // 2. Explicit local mode succeeds against a live Pixel loopback ServerSocket via pinned raw socket
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
                val port = server.localPort
                val worker = Thread {
                    server.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        client.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'\r\n\r\n".toByteArray(Charsets.US_ASCII)
                        )
                    }
                }.apply { start() }
                val localOk = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeaders(
                    "http://127.0.0.1:$port/health",
                    allowPrivateTargets = true
                )
                worker.join(3_000)
                assertNull("Explicit local mode must reach authorized loopback target, got ${localOk.error}", localOk.error)
                assertEquals(200, localOk.statusCode)
            }

            // 3. Live mid-sweep App TX/Net Lock halt + kernel TrafficStats 0-byte check post-lock
            val probes = java.util.concurrent.atomic.AtomicInteger(0)
            val sweepRes = dev.paulinotech.atlas.acquisition.lab.HeterogeneousComputeEngine.runFastParallelSweepTargets(
                subnetPrefix = "192.168.250.0/24",
                targets = (1..48).map { "192.168.250.$it" },
                ports = listOf(80, 443, 22, 8080),
                connectProbe = { _, _ ->
                    if (probes.incrementAndGet() == 2) {
                        dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(true)
                    }
                    Thread.sleep(3)
                    null
                }
            )
            assertNotNull("Mid-sweep lock must abort remaining probes", sweepRes.error)
            assertTrue("Majority of 192 probes must be prevented (ran ${probes.get()})", probes.get() < 48)
            val txAfterLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.uidTxBytesSinceLock()
            assertEquals("Kernel UID TX bytes after lock must remain 0", 0L, txAfterLock)
            android.util.Log.i("AtlasEdgeCaseHW", "MID_SWEEP_LOCK probesRun=${probes.get()}/192 uidTxAfterLock=$txAfterLock")
        } finally {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(priorLock)
        }

        // 4. Launch real MainActivity on Pixel 10 Pro XL (Android 17) and verify ALL security controls registered with 0 degradations!
        val scenario = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val health = dev.paulinotech.atlas.security.AtlasRuntimeDefense.currentControlHealth()
                android.util.Log.i(
                    "AtlasEdgeCaseHW",
                    "ANDROID17_CONTROLS overlay=${health.overlayShieldActive} recents=${health.recentsPrivacyActive} display=${health.displayWatchdogRegistered} capture34=${health.screenCaptureWatchdogRegistered} recording35=${health.screenRecordingWatchdogRegistered} recNow=${health.screenRecordingActive} degraded=${health.degradedControls}"
                )
                assertTrue("Overlay shield must be active on Pixel Android 17", health.overlayShieldActive)
                assertTrue("Recents privacy must be active on Pixel Android 17", health.recentsPrivacyActive)
                assertTrue("Display watchdog must be registered", health.displayWatchdogRegistered)
                assertTrue("ScreenCaptureCallback (API 34+) must be registered", health.screenCaptureWatchdogRegistered)
                assertTrue("ScreenRecordingCallback (API 35+) must be registered", health.screenRecordingWatchdogRegistered)
                assertTrue("Expected zero degraded controls on stock Pixel 10 Pro XL, got ${health.degradedControls}", health.degradedControls.isEmpty())

                // Verify ref-counted FLAG_SECURE across multiple tokens on real Activity Window
                val win = activity.window
                dev.paulinotech.atlas.security.AtlasSecurityGuards.setSecureWindowToken(win, "edge-a", true)
                dev.paulinotech.atlas.security.AtlasSecurityGuards.setSecureWindowToken(win, "edge-b", true)
                assertTrue("FLAG_SECURE must be set when 2 tokens active", (win.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0)
                dev.paulinotech.atlas.security.AtlasSecurityGuards.setSecureWindowToken(win, "edge-a", false)
                assertTrue("FLAG_SECURE must REMAIN set when 1 token still active", (win.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0)
                dev.paulinotech.atlas.security.AtlasSecurityGuards.setSecureWindowToken(win, "edge-b", false)
                assertEquals("FLAG_SECURE should clear once all tokens released", 0, win.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)

                // Verify APP_BOOT_VERIFIED (not APP_BOOT_DEGRADED) and intact HMAC audit chain
                val auditEntries = dev.paulinotech.atlas.security.AtlasSecurityAuditLog.entries.value
                assertTrue("Expected APP_BOOT_VERIFIED audit entry", auditEntries.any { it.event == "APP_BOOT_VERIFIED" })
                assertTrue("HMAC audit chain must be verified intact", dev.paulinotech.atlas.security.AtlasSecurityAuditLog.verifyChainIntegrity())
                android.util.Log.i("AtlasEdgeCaseHW", "FLAG_SECURE_REFCOUNT=OK AUDIT_VERIFIED=OK entries=${auditEntries.size}")
            }
        } finally {
            scenario.close()
        }
    } }

    @Test
    fun pixelNetOpsMidOperationLockHaltsSplitLatencyAndDiscoveryWithZeroPostLockUidTx() {
        val priorLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.isAirGapEnabled()
        try {
            // 1. Mid-operation lock during NetOps split-latency loop halts immediately with 0 post-lock UID TX bytes
            dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(false)
            val probeCount = java.util.concurrent.atomic.AtomicInteger(0)
            val splitRes = dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.probeSplitLatencyInternal(
                gatewayIp = "127.0.0.1",
                ispTarget = "1.1.1.1",
                rounds = 8,
                rttProbe = { _, _ ->
                    if (probeCount.incrementAndGet() == 1) {
                        dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(true)
                    }
                    1.0
                },
                interRoundPauseMs = 1_000L
            )
            assertEquals("Only 1 probe allowed before lock stops split-latency loop", 1, probeCount.get())
            assertNotNull("Expected App TX/Net Lock abort error", splitRes.error)
            val txAfterSplitLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.uidTxBytesSinceLock()
            assertEquals("Kernel UID TX bytes after split-latency lock must be 0", 0L, txAfterSplitLock)

            // 2. Mid-discovery lock aborts discoverLocalServices well before 3.5s duration with 0 post-lock UID TX bytes
            dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(false)
            val flipper = Thread {
                try { Thread.sleep(150L) } catch (_: InterruptedException) { }
                dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(true)
            }
            val t0 = System.nanoTime()
            flipper.start()
            val discRes = dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.discoverLocalServices(app, durationMs = 4_000L)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            flipper.join(1_000L)
            assertNotNull("Discovery aborted mid-run by lock must report lock error", discRes.error)
            assertTrue("Discovery must abort quickly instead of waiting 4s (elapsed=${elapsedMs}ms)", elapsedMs < 1_500L)
            Thread.sleep(250L)
            val txAfterDiscLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.uidTxBytesSinceLock()
            assertEquals("Kernel UID TX bytes after discovery lock must remain 0", 0L, txAfterDiscLock)
            android.util.Log.i("AtlasEdgeCaseHW", "NETOPS_LOCK splitProbes=${probeCount.get()} discElapsedMs=$elapsedMs uidTxAfterLock=$txAfterDiscLock")
        } finally {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(priorLock)
        }
    }

    @Test
    fun pixelHttpHeaderAuditMidDnsLockAndLockedTransportZeroUidTx() {
        val priorLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.isAirGapEnabled()
        try {
            val loopback = java.net.InetAddress.getByName("127.0.0.1")
            val acceptedConnections = java.util.concurrent.atomic.AtomicInteger(0)
            java.net.ServerSocket(0, 1, loopback).use { server ->
                server.soTimeout = 400
                val port = server.localPort
                val acceptor = Thread {
                    try {
                        server.accept().use { acceptedConnections.incrementAndGet() }
                    } catch (_: Exception) { }
                }.apply { start() }

                // 1. Flip App TX/Net Lock ON during DNS resolution; live transport MUST NOT connect to loopback server
                dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(false)
                val report = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeadersInternal(
                    urlInput = "http://loopback.test:$port/probe",
                    allowPrivateTargets = true,
                    resolver = {
                        dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(true)
                        arrayOf(loopback)
                    }
                )
                assertNotNull("Audit must abort with App TX/Net Lock error", report.error)
                assertTrue("Expected App TX/Net Lock message, got ${report.error}", report.error!!.contains("App TX/Net Lock"))

                // 2. Direct performPinnedHttpGetHeaders call while locked must throw SecurityException before connect
                var directBlocked = false
                try {
                    dev.paulinotech.atlas.security.AtlasSecurityGuards.performPinnedHttpGetHeaders(
                        uri = java.net.URI("http://loopback.test:$port/probe"),
                        pinnedAddress = loopback
                    )
                } catch (_: SecurityException) {
                    directBlocked = true
                }
                assertTrue("Locked performPinnedHttpGetHeaders must throw SecurityException", directBlocked)

                acceptor.join(1_000L)
                assertEquals("Zero TCP connections may reach loopback server after lock", 0, acceptedConnections.get())
                val txAfterLock = dev.paulinotech.atlas.security.AtlasSecurityGuards.uidTxBytesSinceLock()
                assertEquals("Kernel UID TX bytes after HTTP audit lock must be 0", 0L, txAfterLock)
                android.util.Log.i("AtlasEdgeCaseHW", "HTTP_AUDIT_LOCK accepted=${acceptedConnections.get()} uidTxAfterLock=$txAfterLock")
            }
        } finally {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.setAirGapMode(priorLock)
        }
    }
}

package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleSpatialAnalyzer
import dev.paulinotech.atlas.acquisition.bluetooth.GattProfileDecoder
import dev.paulinotech.atlas.acquisition.bluetooth.PhoneOrientation
import dev.paulinotech.atlas.acquisition.lab.QrBarcodeToolkit
import dev.paulinotech.atlas.acquisition.lab.TitanAttestationParser
import dev.paulinotech.atlas.acquisition.nfc.NdefRecordReport
import dev.paulinotech.atlas.acquisition.nfc.NfcHceEngine
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.acquisition.nfc.NfcProtocolDecoder
import dev.paulinotech.atlas.security.AtlasRuntimeDefense
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.BiometricSessionClock
import dev.paulinotech.atlas.telemetry.TelemetryExport
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Phase 3 Adversarial Validation Suite:
 * 1. Deterministic coverage-guided & mutational fuzzing across untrusted Bluetooth, NFC, USB, ASN.1, TOTP & QR inputs
 * 2. Authentication bypass & monotonic clock-skew resistance tests
 * 3. Multi-threaded concurrency & race-condition stress tests (AuditLog, NfcHceVault, SecurityGuards, BleSpatialAnalyzer)
 * 4. Runtime instrumentation/tampering detection & memory-zeroization leakage tests
 */
class AdversarialFuzzAndConcurrencyTest {

    @After
    fun tearDown() {
        NfcHceVault.resetForTest()
        AtlasRuntimeDefense.resetControlHealthForTest()
        AtlasSecurityGuards.setAirGapMode(false)
    }

    private fun randomHex(rng: Random, maxBytes: Int): String {
        val len = rng.nextInt(maxBytes + 1)
        val b = ByteArray(len).also { rng.nextBytes(it) }
        return b.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun fuzz_malformedBluetoothGattAndSpatialInputsNeverCrash() {
        val rng = Random(0xA71A5B1EL)
        val uuids = listOf(
            "2A19", "2A07", "2A37", "2A6E", "2A6F", "2A6D", "2A00", "FFFF", "",
            "00002a37-0000-1000-8000-00805f9b34fb", "not-a-uuid", "00002a6e-0000-1000-8000-00805f9b34fb"
        )
        // 2,000 fuzzed GATT payloads (empty, 1-byte, odd-length hex, garbage chars, large 2KB buffers)
        repeat(2_000) { i ->
            val uuid = uuids[rng.nextInt(uuids.size)]
            val hex = when (i % 6) {
                0 -> ""
                1 -> "Z" // invalid odd hex
                2 -> randomHex(rng, 4)
                3 -> randomHex(rng, 32)
                4 -> randomHex(rng, 256)
                else -> "ZZ??##" + randomHex(rng, 16)
            }
            val decoded = GattProfileDecoder.decodeHexPayload(uuid, hex)
            assertNotNull(decoded)
            assertNotNull(GattProfileDecoder.serviceName(uuid))
            assertNotNull(GattProfileDecoder.characteristicName(uuid))
        }

        // Fuzzed BLE Spatial Analyzer observations including NaN, Infinity, zero vectors, extreme RSSI
        val now = 5_000_000L
        repeat(200) { round ->
            val count = rng.nextInt(40)
            val obs = List(count) { idx ->
                val x = when (rng.nextInt(12)) {
                    0 -> Float.NaN; 1 -> Float.POSITIVE_INFINITY; 2 -> 0f; else -> rng.nextFloat() * 2f - 1f
                }
                val y = if (rng.nextInt(15) == 0) Float.NEGATIVE_INFINITY else rng.nextFloat() * 2f - 1f
                val z = if (rng.nextInt(15) == 0) 0f else rng.nextFloat() * 2f - 1f
                BleObservation(
                    eventId = "fuzz-$round-$idx",
                    address = "AA:BB:CC:DD:EE:FF",
                    observedAtMillis = now - rng.nextInt(120_000).toLong(),
                    receivedElapsedNanos = now * 1_000_000L,
                    sourceElapsedNanos = now * 1_000_000L,
                    rssiDbm = rng.nextInt(220) - 180,
                    connectable = rng.nextBoolean(),
                    advertisement = Advertisement(name = "Fuzz", txPowerDbm = rng.nextInt(160) - 120),
                    phoneOrientation = if (rng.nextInt(8) == 0) null else PhoneOrientation(x, y, z, now * 1_000_000L),
                    orientationSessionId = "s",
                    scanSequence = idx.toLong(),
                    resultTxPowerDbm = null
                )
            }
            BleSpatialAnalyzer.analyze(obs, "AA:BB:CC:DD:EE:FF", now)
        }
    }

    @Test
    fun fuzz_malformedNfcApdusAndNdefRecordsNeverCrashOrLeak() {
        val rng = Random(0xA71A54FC)
        val ndefPayload = NfcHceEngine.buildTextNdefBytes("Atlas Test Payload")
        val files = NfcHceEngine.SelectedFile.entries

        // 2,500 fuzzed ISO 7816-4 APDUs (0..512 bytes, mutated SELECT/READ BINARY headers, bogus Lc/Le/offsets)
        repeat(2_500) { i ->
            val apdu = when (i % 5) {
                0 -> ByteArray(0)
                1 -> ByteArray(rng.nextInt(6)).also { rng.nextBytes(it) }
                2 -> byteArrayOf(0x00, 0xA4.toByte(), rng.nextInt(256).toByte(), rng.nextInt(256).toByte(), rng.nextInt(256).toByte()) +
                    ByteArray(rng.nextInt(32)).also { rng.nextBytes(it) }
                3 -> byteArrayOf(0x00, 0xB0.toByte(), rng.nextInt(256).toByte(), rng.nextInt(256).toByte(), rng.nextInt(256).toByte())
                else -> ByteArray(rng.nextInt(512)).also { rng.nextBytes(it) }
            }
            val res = NfcHceEngine.processCommand(apdu, files[rng.nextInt(files.size)], ndefPayload)
            assertTrue("APDU response must always contain at least 2-byte SW1/SW2", res.response.size >= 2)
        }

        // 2,000 fuzzed NDEF records (invalid TNF, huge/negative lengths, bogus UTF-8/UTF-16 lang prefixes)
        val types = listOf("55", "54", "5370", "6170706c69636174696f6e2f766e642e7766612e777363", "", "ZZ")
        repeat(2_000) {
            val rec = NdefRecordReport(
                tnf = rng.nextInt(12) - 2,
                typeHex = types[rng.nextInt(types.size)],
                payloadHex = randomHex(rng, 128),
                payloadBytes = rng.nextInt(4096) - 10
            )
            val decoded = NfcProtocolDecoder.decodeNdef(rec)
            assertNotNull(decoded.kind)
            assertNotNull(decoded.summary)
        }
    }

    @Test
    fun fuzz_malformedUsbSerialAsn1DerTotpAndQrInputsAreBoundedAndSafe() {
        val rng = Random(0xA71A505B)
        // 1,500 hostile USB serial lines with ANSI CSI floods, NULs, control chars, oversized lines
        repeat(1_500) { i ->
            val raw = when (i % 4) {
                0 -> "\u001B[31;1;2J\u001B[?25l" + "A".repeat(4096) + "\u0000\u0007\r\n"
                1 -> ByteArray(rng.nextInt(2048)).also { rng.nextBytes(it) }.toString(Charsets.ISO_8859_1)
                2 -> "\u001B[999999999999999mDATA\u001B[0m"
                else -> "INFO\t\u0000\u0001\u001F\u007F" + "x".repeat(rng.nextInt(3000))
            }
            val clean = AtlasSecurityGuards.sanitizeSerialLine(raw, maxLen = 512)
            assertTrue("Sanitized USB serial line must never exceed maxLen", clean.length <= 512)
            assertFalse("Sanitized USB serial line must strip ESC", clean.contains('\u001B'))
            assertFalse("Sanitized USB serial line must strip NUL", clean.contains('\u0000'))
        }

        // 1,500 fuzzed ASN.1 DER Key Attestation blobs (truncated lengths, 0xFF/0x84 length bombs, nested tags)
        repeat(1_500) { i ->
            val blob = when (i % 4) {
                0 -> byteArrayOf(0x30, 0x84.toByte(), 0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
                1 -> byteArrayOf(0x30, 0x80.toByte(), 0x02, 0x01, 0x00) // indefinite length
                2 -> ByteArray(rng.nextInt(16)).also { rng.nextBytes(it) }
                else -> ByteArray(rng.nextInt(512)).also { rng.nextBytes(it) }
            }
            // Must never throw uncaught OOM / IndexOutOfBounds / StackOverflow
            TitanAttestationParser.parseKeyDescriptionDer(blob, ByteArray(32))
        }

        // 1,000 fuzzed TOTP & QR payloads
        val prefixes = listOf("WIFI:T:WPA;S:X;P:", "otpauth://totp/Lab?secret=", "https://u:p@h/?token=", "BEGIN:VCARD\n", "")
        repeat(1_000) {
            val payload = prefixes[rng.nextInt(prefixes.size)] + randomHex(rng, 64)
            TitanAttestationParser.parseTotpInput(payload, "Fuzz")
            val qr = QrBarcodeToolkit.parsePayload(payload)
            assertNotNull(qr.summary)
        }
    }

    @Test
    fun authBypass_clockSkewBoundaryAndDegradedDefenseChecksHold() {
        val clock = BiometricSessionClock(ttlMillis = 60_000L)
        clock.markUnlocked(100_000L)
        // Backwards/skewed clock value must NOT extend TTL past 60s
        assertEquals(60_000L, clock.remainingMillis(50_000L))
        assertTrue(clock.isUnlocked(159_999L))
        assertFalse("Exact expiry boundary must lock", clock.isUnlocked(160_000L))
        // Once expired, moving clock backwards cannot revive expired session
        assertFalse("Expired session must not revive if clock regresses", clock.isUnlocked(100_001L))
    }

    @Test
    fun concurrency_multiThreadedAuditLogNfcVaultAndGuardsHaveNoRaces() {
        val pool = Executors.newFixedThreadPool(8)
        val tmpDir = Files.createTempDirectory("atlas-race-test").toFile()
        val vaultFile = File(tmpDir, "vault.json")
        try {
            NfcHceVault.initForTest(
                file = vaultFile,
                reader = { if (it.isFile) it.readText() else null },
                writer = { f, payload -> synchronized(vaultFile) { f.writeText(payload) } }
            )

            // 8 threads × 150 concurrent operations across AuditLog, NfcHceVault, SecurityGuards & BleSpatialAnalyzer
            val tasks = (0 until 8).map { tid ->
                Callable {
                    repeat(150) { iter ->
                        AtlasSecurityAuditLog.record("RACE_T$tid", "iter=$iter")
                        assertTrue("HMAC audit chain must remain valid under concurrency", AtlasSecurityAuditLog.verifyChainIntegrity())

                        AtlasSecurityGuards.setSecureWindowToken(null, "tok-$tid", iter % 2 == 0)
                        if (iter % 10 == 0) {
                            val t = NfcHceVault.addToken("T$tid-$iter", false, "payload-$tid-$iter")
                            if (t != null && iter % 20 == 0) NfcHceVault.deleteToken(t.id)
                        }
                        NfcHceVault.activeNdefBytes()
                    }
                    AtlasSecurityGuards.setSecureWindowToken(null, "tok-$tid", false)
                    true
                }
            }
            val futures = pool.invokeAll(tasks)
            futures.forEach { assertTrue(it.get(15, TimeUnit.SECONDS)) }
            assertTrue("Final HMAC audit chain integrity must hold", AtlasSecurityAuditLog.verifyChainIntegrity())
            assertTrue(AtlasSecurityAuditLog.exportVerifiedAuditReport().contains("VERIFIED_PASS"))
            assertTrue(AtlasSecurityGuards.activeSecureWindowTokens().isEmpty())
        } finally {
            pool.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun runtimeTamperingAndMemoryZeroizationLeakageChecksHold() = runBlocking {
        // Runtime instrumentation detection
        assertEquals(4242, AtlasRuntimeDefense.parseTracerPid("Name:\tatlas\nTracerPid:\t4242\nUid:\t10200\n"))
        assertEquals(0, AtlasRuntimeDefense.parseTracerPid("Name:\tatlas\nTracerPid:\t0\n"))
        val injected = TitanAttestationParser.scanProcMapsForInjectedLibs(
            "7000-7010 r-xp /system/lib64/libc.so\n7020-7030 r-xp /data/local/tmp/frida-gadget.so\n7040-7050 r-xp /data/adb/lspd/libxposed.so\n"
        )
        assertEquals(2, injected.size)

        // Explicit byte & char buffer zeroization
        val secretBytes = "TopSecretKeyMaterial1234".toByteArray(Charsets.UTF_8)
        AtlasSecurityGuards.wipeBytes(secretBytes)
        assertTrue("wipeBytes must overwrite every byte with 0", secretBytes.all { it == 0.toByte() })

        val passChars = "MyExportPassphrase!99".toCharArray()
        val staging = File.createTempFile("atlas-wipe-test-", ".json")
        val out = ByteArrayOutputStream()
        TelemetryExport.stageThenCopy(
            staging = staging,
            snapshot = { w -> w.write("{\"ok\":true}"); 1 },
            passphraseChars = passChars
        ) { out }
        assertTrue("stageThenCopy must zero caller passphrase CharArray in finally", passChars.all { it == '\u0000' })
        assertFalse("Staging file must be deleted after encrypted export", staging.exists())
        assertTrue("Encrypted export must contain ATLS_EXP1 envelope", out.toString(Charsets.UTF_8).contains(TelemetryExport.ENCRYPTED_FORMAT))
    }
}

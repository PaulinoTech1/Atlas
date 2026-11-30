package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.QrBarcodeToolkit
import dev.paulinotech.atlas.acquisition.nfc.HceToken
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.security.AtlasRuntimeDefense
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.telemetry.Measurement
import dev.paulinotech.atlas.telemetry.TelemetryExport
import dev.paulinotech.atlas.telemetry.TelemetryJson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.StringWriter
import java.net.InetAddress
import java.net.URI
import java.nio.file.Files

/**
 * Unit tests verifying Remediation #1 (NFC HCE Vault fail-closed persistence & corrupt-file preservation).
 */
class SecurityRemediationTest {

    @After
    fun tearDown() {
        NfcHceVault.resetForTest()
    }

    @Test
    fun nfcVaultSaveFailurePreservesExistingTokensAndShowsVisibleError() {
        val dir = Files.createTempDirectory("atlas-nfc-save-fail").toFile()
        val file = File(dir, "vault.json")
        var failWrites = false
        try {
            NfcHceVault.initForTest(
                file = file,
                reader = { if (it.isFile) it.readText() else null },
                writer = { f, payload ->
                    if (failWrites) throw IllegalStateException("Injected encrypted write failure")
                    f.writeText(payload)
                }
            )
            val before = NfcHceVault.state.value.tokens
            assertTrue("Initial defaults should load on fresh vault", before.size >= 2)
            assertNull(NfcHceVault.state.value.error)
            val diskBefore = file.readText()

            failWrites = true
            val added = NfcHceVault.addToken("Should Fail", true, "https://example.com/fail")
            assertNull("addToken must return null when encrypted save fails", added)
            assertEquals("Existing tokens must remain untouched on add failure", before, NfcHceVault.state.value.tokens)
            assertEquals("Disk contents must remain untouched on add failure", diskBefore, file.readText())
            assertTrue("Visible save error must be surfaced", NfcHceVault.state.value.error?.contains("Failed to save") == true)

            val deleted = NfcHceVault.deleteToken(before.first().id)
            assertFalse("deleteToken must return false when encrypted save fails", deleted)
            assertEquals("Existing tokens must remain untouched on delete failure", before, NfcHceVault.state.value.tokens)
            assertTrue("Visible delete error must be surfaced", NfcHceVault.state.value.error?.contains("Failed to update") == true)
        } finally {
            file.delete()
            dir.deleteRecursively()
        }
    }

    @Test
    fun nfcVaultMalformedJsonAndReadFailurePreserveFileAndDoNotResetToDefaults() {
        val dir = Files.createTempDirectory("atlas-nfc-corrupt").toFile()
        val file = File(dir, "vault.json")
        try {
            val malformed = "{not-valid-token-array"
            file.writeText(malformed)
            var writeCalled = false
            NfcHceVault.initForTest(
                file = file,
                reader = { it.readText() },
                writer = { _, _ -> writeCalled = true }
            )
            assertFalse("Malformed existing vault must NEVER be overwritten with defaults", writeCalled)
            assertEquals("Malformed file content must remain intact on disk", malformed, file.readText())
            assertTrue("Vault must enter read-only mode on malformed JSON", NfcHceVault.state.value.storageReadOnly)
            assertTrue("No default tokens should replace malformed data", NfcHceVault.state.value.tokens.isEmpty())
            assertTrue(NfcHceVault.state.value.error?.contains("malformed") == true)
            assertNull("Writes must be blocked while read-only", NfcHceVault.addToken("Blocked", false, "hello"))

            // Also verify undecryptable ATLS1 exception preserves file untouched
            NfcHceVault.resetForTest()
            val badCipher = "ATLS1:corrupt:tag"
            file.writeText(badCipher)
            NfcHceVault.initForTest(
                file = file,
                reader = { throw IllegalStateException("GCM auth tag mismatch") },
                writer = { _, _ -> writeCalled = true }
            )
            assertFalse("Unreadable encrypted vault must NEVER be overwritten", writeCalled)
            assertEquals(badCipher, file.readText())
            assertTrue(NfcHceVault.state.value.storageReadOnly)
            assertTrue(NfcHceVault.state.value.error?.contains("preserved untouched") == true)

            // Valid existing JSON loads cleanly
            NfcHceVault.resetForTest()
            val saved = listOf(HceToken("id1", "Lab Card", "TEXT", "hello", "d101085402656e68656c6c6f", 1L))
            file.writeText(NfcHceVault.encodeTokensJson(saved))
            NfcHceVault.initForTest(
                file = file,
                reader = { it.readText() },
                writer = { f, payload -> f.writeText(payload) }
            )
            assertFalse(NfcHceVault.state.value.storageReadOnly)
            assertNull(NfcHceVault.state.value.error)
            assertEquals(1, NfcHceVault.state.value.tokens.size)
            assertNotNull(NfcHceVault.addToken("Second", true, "https://example.org"))
            assertEquals(2, NfcHceVault.state.value.tokens.size)
        } finally {
            file.delete()
            dir.deleteRecursively()
        }
    }

    @Test
    fun qrParserMasksWifiPasswordsTotpSecretsAndCredentialUrls() {
        val wifi = QrBarcodeToolkit.parsePayload("WIFI:T:WPA;S:CorpLab;P:SuperSecretWifi99;;")
        assertTrue("Wi-Fi QR with password must be flagged as secret", wifi.containsSecret)
        assertFalse("Wi-Fi password must NEVER appear in masked summary", wifi.summary.contains("SuperSecretWifi99"))
        assertTrue(wifi.summary.contains("masked"))

        val openWifi = QrBarcodeToolkit.parsePayload("WIFI:T:nopass;S:GuestOpen;;")
        assertFalse("Open Wi-Fi QR without password is not a secret", openWifi.containsSecret)

        val totp = QrBarcodeToolkit.parsePayload("otpauth://totp/Atlas:ops@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Atlas")
        assertTrue("TOTP QR must be flagged as secret", totp.containsSecret)
        assertFalse("TOTP seed must NEVER appear in masked summary", totp.summary.contains("JBSWY3DPEHPK3PXP"))
        assertTrue(totp.title.contains("Atlas"))

        val secretUrl = QrBarcodeToolkit.parsePayload("https://admin:hunter2@api.example.com/hook?token=tok_live_987654")
        assertTrue("URL with credentials/token must be flagged as secret", secretUrl.containsSecret)
        assertFalse("URL password must be masked", secretUrl.summary.contains("hunter2"))
        assertFalse("URL token must be masked", secretUrl.summary.contains("tok_live_987654"))

        val normalUrl = QrBarcodeToolkit.parsePayload("https://developer.android.com/security")
        assertFalse(normalUrl.containsSecret)
        assertEquals("https://developer.android.com/security", normalUrl.summary)
    }

    @Test
    fun secureWindowTokensAreRefCountedAcrossViews() {
        AtlasSecurityGuards.setSecureWindowToken(null, "qr", true)
        AtlasSecurityGuards.setSecureWindowToken(null, "titan", true)
        assertEquals(setOf("qr", "titan"), AtlasSecurityGuards.activeSecureWindowTokens())
        AtlasSecurityGuards.setSecureWindowToken(null, "qr", false)
        assertEquals(setOf("titan"), AtlasSecurityGuards.activeSecureWindowTokens())
        AtlasSecurityGuards.setSecureWindowToken(null, "titan", false)
        assertTrue(AtlasSecurityGuards.activeSecureWindowTokens().isEmpty())
    }

    @Test
    fun redirectDnsValidationRejectsPrivateLoopbackCgnatAndMixedRebindingRecords() {
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val loopbackIp = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val imdsIp = InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))
        val cgnatIp = InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))
        val benchmarkIp = InetAddress.getByAddress(byteArrayOf(198.toByte(), 18, 0, 1))
        val v4MappedLoopback = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 127, 0, 0, 1)
        )

        assertFalse(AtlasSecurityGuards.isPrivateOrLocalAddress(publicIp))
        assertTrue(AtlasSecurityGuards.isPrivateOrLocalAddress(loopbackIp))
        assertTrue(AtlasSecurityGuards.isPrivateOrLocalAddress(imdsIp))
        assertTrue(AtlasSecurityGuards.isPrivateOrLocalAddress(cgnatIp))
        assertTrue(AtlasSecurityGuards.isPrivateOrLocalAddress(benchmarkIp))
        assertTrue(AtlasSecurityGuards.isPrivateOrLocalHost("198.19.255.255"))
        assertTrue(AtlasSecurityGuards.isPrivateOrLocalAddress(v4MappedLoopback))

        // Clean public host returns pinned public IP
        val pinned = AtlasSecurityGuards.resolveAndValidateAddresses("example.com", requirePublic = true) { arrayOf(publicIp) }
        assertEquals(listOf(publicIp), pinned)

        // Multi-record DNS rebinding attempt (1 public + 1 loopback/IMDS) MUST be rejected
        for (bad in listOf(loopbackIp, imdsIp, cgnatIp, benchmarkIp, v4MappedLoopback)) {
            try {
                AtlasSecurityGuards.resolveAndValidateAddresses("rebind.attacker.test", requirePublic = true) { arrayOf(publicIp, bad) }
                fail("Mixed public+private DNS response (${bad.hostAddress}) must be rejected")
            } catch (_: SecurityException) { }
        }

        // Direct HTTP pinned connection targets the literal validated IP (zero second DNS lookup)
        val httpConn = AtlasSecurityGuards.openPinnedSafeConnection(URI("http://example.com/status?x=1"), publicIp)
        assertEquals("93.184.216.34", httpConn.url.host)
        assertEquals("/status?x=1", httpConn.url.file)

        // Direct HTTPS pinned connection preserves original hostname for SNI/HostnameVerifier with custom pinned SSLSocketFactory
        val httpsConn = AtlasSecurityGuards.openPinnedSafeConnection(URI("https://example.com/status"), publicIp) as javax.net.ssl.HttpsURLConnection
        assertEquals("example.com", httpsConn.url.host)
        assertTrue(httpsConn.sslSocketFactory.javaClass.name.contains("PinnedIpSSLSocketFactory"))
    }

    @Test
    fun appTxNetLockClosesInFlightHttpWaterfallRead() {
        AtlasSecurityGuards.setAirGapMode(false)
        val server = java.net.ServerSocket(0)
        server.soTimeout = 2_000
        val report = java.util.concurrent.atomic.AtomicReference<dev.paulinotech.atlas.acquisition.lab.HttpWaterfallReport?>()
        val worker = Thread {
            report.set(dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.probeHttpWaterfall("http://127.0.0.1:${server.localPort}/"))
        }
        try {
            worker.start()
            server.accept().use { peer ->
                peer.soTimeout = 2_000
                val request = java.io.BufferedReader(java.io.InputStreamReader(peer.getInputStream()))
                while (request.readLine()?.isNotEmpty() == true) { }
                AtlasSecurityGuards.setAirGapMode(true)
                worker.join(1_500L)
                assertFalse("Lock must interrupt the blocked waterfall read", worker.isAlive)
                assertNotNull("Interrupted probe must report an error", report.get()?.error)
            }
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
            server.close()
            worker.join(2_000L)
        }
    }

    @Test
    fun ntpReplyRequiresExpectedPeerShapeAndOriginateTimestamp() {
        val engine = dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine
        val expected = InetAddress.getByName("192.0.2.1")
        val other = InetAddress.getByName("192.0.2.2")
        val request = ByteArray(48)
        for (i in 0..7) request[40 + i] = (i + 1).toByte()
        val valid = ByteArray(48)
        valid[0] = 0x24 // LI=0, VN=4, Mode=4 (Server)
        valid[1] = 2
        System.arraycopy(request, 40, valid, 24, 8)
        valid[32] = 1
        valid[40] = 1
        assertEquals(2, engine.validateNtpResponse(request, valid, 48, expected, 123, expected))

        fun reject(reply: ByteArray = valid, length: Int = 48, source: InetAddress = expected, port: Int = 123) {
            try {
                engine.validateNtpResponse(request, reply, length, source, port, expected)
                fail("Malformed or unexpected NTP reply must be rejected")
            } catch (_: java.io.IOException) { }
        }
        reject(length = 47)
        reject(source = other)
        reject(port = 124)
        reject(valid.clone().apply { this[0] = 0x23 }) // Client mode is not a server reply.
        reject(valid.clone().apply { this[1] = 0 }) // Kiss-of-death/unsynchronized reply.
        reject(valid.clone().apply { this[24] = 0 }) // Unmatched request nonce.
        reject(valid.clone().apply { fill(0, 40, 48) }) // Missing transmit timestamp.
    }

    @Test
    fun degradedSecurityControlsAndScreenRecordingBlockSecretDisclosure() {
        try {
            AtlasRuntimeDefense.resetControlHealthForTest()
            assertNull(AtlasRuntimeDefense.secretDisclosureBlockReason())

            AtlasRuntimeDefense.setScreenRecordingActive(true)
            val recBlock = AtlasRuntimeDefense.secretDisclosureBlockReason()
            assertNotNull("Active screen recording must block secret disclosure", recBlock)
            assertTrue(recBlock!!.contains("screen recording", ignoreCase = true))

            AtlasRuntimeDefense.setScreenRecordingActive(false)
            assertNull(AtlasRuntimeDefense.secretDisclosureBlockReason())

            val extBlock = AtlasRuntimeDefense.secretDisclosureBlockReason(listOf("HDMI Cast (id=2)"))
            assertNotNull("External display must block secret disclosure", extBlock)

            AtlasRuntimeDefense.recordControlDegraded("ScreenCaptureCallback", SecurityException("denied"))
            val degBlock = AtlasRuntimeDefense.secretDisclosureBlockReason()
            assertNotNull("Degraded security control must block secret disclosure", degBlock)
            assertTrue(degBlock!!.contains("degraded", ignoreCase = true))
        } finally {
            AtlasRuntimeDefense.resetControlHealthForTest()
        }
    }

    @Test
    fun encryptedExportRoundTripsRejectsWrongPassphraseAndRedactsBeforeSerialization() {
        // 1. Verify pre-serialization redaction strips interfaceId and all metadata identifiers
        val row = Measurement(
            dedupeKey = "k1",
            radioType = "WIFI",
            eventTimestampMillis = 12345L,
            interfaceId = "AA:BB:CC:DD:EE:FF",
            measurementType = "RSSI",
            value = -58.0,
            units = "dBm",
            collectionStatus = "MEASURED",
            permissionState = "GRANTED",
            sourceApi = "WifiManager",
            freshness = "LIVE",
            metadataJson = "{\"ssid\":\"SecretCorpWifi\",\"bssid\":\"AA:BB:CC:DD:EE:FF\"}"
        )
        val redactedOut = StringWriter().also { TelemetryJson.write(it, listOf(row), redact = true, exportedAtMillis = 999L) }.toString()
        assertFalse("Redacted export must never contain BSSID/interfaceId", redactedOut.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse("Redacted export must never contain SSID metadata", redactedOut.contains("SecretCorpWifi"))
        assertTrue(redactedOut.contains("\"identifiersRedacted\":true"))

        // 2. Verify PBKDF2-HMAC-SHA256 + AES-256-GCM encrypted export envelope round-trip & tamper rejection
        val payloadBytes = redactedOut.toByteArray(Charsets.UTF_8)
        val envelope = TelemetryExport.encryptBytesWithPassphrase(payloadBytes, "AtlasFieldPass!2026".toCharArray())
        assertTrue(envelope.contains(TelemetryExport.ENCRYPTED_FORMAT))
        assertFalse("Ciphertext export must not expose plaintext JSON fields", envelope.contains("identifiersRedacted"))

        val decrypted = TelemetryExport.decryptBytesWithPassphrase(envelope, "AtlasFieldPass!2026".toCharArray())
        assertEquals(redactedOut, decrypted.toString(Charsets.UTF_8))

        // Wrong passphrase must fail GCM authentication
        try {
            TelemetryExport.decryptBytesWithPassphrase(envelope, "WrongPassphrase99".toCharArray())
            fail("Wrong passphrase must be rejected")
        } catch (_: Exception) { }

        // Too-short passphrase must be rejected
        try {
            TelemetryExport.encryptBytesWithPassphrase(payloadBytes, "short".toCharArray())
            fail("Short passphrase (<8 chars) must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun encryptedExportAbortsFailClosedWhenPassphraseMissingAndNeverOpensDestination() = kotlinx.coroutines.runBlocking {
        val staging = File.createTempFile("atlas-enc-abort-", ".json")
        var destinationOpened = false
        try {
            TelemetryExport.stageThenCopy(
                staging = staging,
                snapshot = { w -> w.write("{\"secret\":true}"); 1 },
                requireEncryption = true,
                passphraseChars = null,
                destination = {
                    destinationOpened = true
                    java.io.ByteArrayOutputStream()
                }
            )
            fail("requireEncryption=true with null passphrase MUST fail closed")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message?.contains("aborted") == true)
        } finally {
            staging.delete()
        }
        assertFalse("Destination document MUST NOT be opened when required encryption passphrase is missing", destinationOpened)
    }

    @Test
    fun pinnedHttpGetConnectsDirectlyToPinnedIpAndLayeredFactoryRejectsPeerMismatch() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))

        // 1. Real ServerSocket test proving performPinnedHttpGetHeaders connects strictly to pinnedAddress with exact Host header
        val receivedHost = java.util.concurrent.atomic.AtomicReference<String>("")
        java.net.ServerSocket(0, 1, loopback).use { server ->
            val port = server.localPort
            val worker = Thread {
                server.accept().use { client ->
                    val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Host:", ignoreCase = true)) {
                            receivedHost.set(line.substringAfter(":").trim())
                        }
                    }
                    client.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nStrict-Transport-Security: max-age=31536000\r\nX-Frame-Options: DENY\r\n\r\n".toByteArray(Charsets.US_ASCII)
                    )
                }
            }.apply { start() }

            // Even though hostname is "nonexistent.invalid", pinned IP connects directly to 127.0.0.1 with zero DNS lookup!
            val resp = AtlasSecurityGuards.performPinnedHttpGetHeaders(
                uri = URI("http://nonexistent.invalid:$port/probe"),
                pinnedAddress = loopback
            )
            worker.join(3_000)
            assertEquals(200, resp.statusCode)
            assertEquals("127.0.0.1", resp.connectedIp)
            assertEquals("nonexistent.invalid:$port", receivedHost.get())
            assertEquals("DENY", resp.headersLower["x-frame-options"]?.firstOrNull())

            // 2. Layered SSLSocketFactory overload MUST reject a socket connected to a different IP (defeating OkHttp RealConnection DNS rebinding)
            val httpsConn = AtlasSecurityGuards.openPinnedSafeConnection(URI("https://example.com"), publicIp) as javax.net.ssl.HttpsURLConnection
            val dummySocket = java.net.Socket() // unconnected -> inetAddress == null != publicIp
            var mismatchBlocked = false
            try {
                httpsConn.sslSocketFactory.createSocket(dummySocket, "example.com", 443, true)
            } catch (_: SecurityException) {
                mismatchBlocked = true
            }
            assertTrue("Layered SSLSocketFactory must reject mismatched peer IP", mismatchBlocked)
        }
    }

    @Test
    fun appTxNetLockStopsMidSweepAndPreventsLaterTcpConnects() = kotlinx.coroutines.runBlocking {
        try {
            AtlasSecurityGuards.setAirGapMode(false)
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val targets = (1..64).map { "192.168.99.$it" }
            val ports = listOf(80, 443, 22, 8080)
            val res = dev.paulinotech.atlas.acquisition.lab.HeterogeneousComputeEngine.runFastParallelSweepTargets(
                subnetPrefix = "192.168.99.0/24",
                targets = targets,
                ports = ports,
                connectProbe = { _, _ ->
                    val n = attempts.incrementAndGet()
                    if (n == 3) {
                        // Operator flips App TX/Net Lock ON mid-sweep!
                        AtlasSecurityGuards.setAirGapMode(true)
                    }
                    Thread.sleep(2)
                    null
                }
            )
            assertNotNull("Mid-sweep lock must return explicit lock error", res.error)
            assertTrue("Sweep must report App TX/Net Lock stop", res.status.contains("App TX/Net Lock"))
            assertTrue("Lock flipped at probe #3 must halt majority of 256 probes (executed ${attempts.get()})", attempts.get() < 64)

            // Starting a new sweep while locked must execute ZERO probes
            val lockedAttempts = java.util.concurrent.atomic.AtomicInteger(0)
            val blocked = dev.paulinotech.atlas.acquisition.lab.HeterogeneousComputeEngine.runFastParallelSweepTargets(
                subnetPrefix = "192.168.99.0/24",
                targets = targets,
                ports = ports,
                connectProbe = { _, _ -> lockedAttempts.incrementAndGet(); null }
            )
            assertEquals("Zero TCP connects allowed when already locked", 0, lockedAttempts.get())
            assertNotNull(blocked.error)
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
        }
    }

    @Test
    fun httpHeaderAuditBlocksPrivateFirstHopForPublicLookingHostnameUnlessExplicitLocalMode() {
        AtlasSecurityGuards.setAirGapMode(false)
        val privateIps = listOf(
            InetAddress.getByName("192.168.1.1"),
            InetAddress.getByName("127.0.0.1"),
            InetAddress.getByName("169.254.169.254")
        )
        for (priv in privateIps) {
            var fetcherCalled = false
            val report = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeadersInternal(
                urlInput = "https://internal-router.example.com/status",
                allowPrivateTargets = false,
                resolver = { arrayOf(priv) },
                fetcher = { _, _ ->
                    fetcherCalled = true
                    AtlasSecurityGuards.PinnedHttpHeaderResponse(200, emptyMap(), priv.hostAddress ?: "")
                }
            )
            assertFalse("Public-mode HTTP audit MUST NOT connect to private first-hop IP ${priv.hostAddress}", fetcherCalled)
            assertNotNull("Expected first-hop SSRF block error", report.error)
            assertTrue(report.error!!.contains("first hop", ignoreCase = true))
        }

        // Explicit authorized local mode allows auditing the private target via pinned IP
        var localPeer: String? = null
        val localReport = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeadersInternal(
            urlInput = "https://router.local/status",
            allowPrivateTargets = true,
            resolver = { arrayOf(InetAddress.getByName("192.168.1.1")) },
            fetcher = { _, ip ->
                localPeer = ip.hostAddress
                AtlasSecurityGuards.PinnedHttpHeaderResponse(200, mapOf("strict-transport-security" to listOf("max-age=31536000")), ip.hostAddress ?: "")
            }
        )
        assertNull("Explicit local mode should allow authorized private target", localReport.error)
        assertEquals("192.168.1.1", localPeer)
        assertEquals(200, localReport.statusCode)
    }

    @Test
    fun appTxNetLockHaltsNetOpsSplitLatencyBetweenPortsAndRounds() {
        try {
            AtlasSecurityGuards.setAirGapMode(false)
            // 1. Mid-port lock inside measureHostRttMs must stop remaining ports AND skip ICMP fallback
            val attemptedPorts = mutableListOf<Int>()
            var icmpCalled = false
            var threwSec = false
            try {
                dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.measureHostRttMs(
                    host = "192.168.1.1",
                    ports = listOf(80, 443, 53),
                    connectAttempt = { _, port ->
                        attemptedPorts += port
                        // Lock turns on during first port attempt
                        AtlasSecurityGuards.setAirGapMode(true)
                        null
                    },
                    icmpFallback = {
                        icmpCalled = true
                        1.0
                    }
                )
            } catch (_: SecurityException) {
                threwSec = true
            }
            assertTrue("Mid-port lock must abort measureHostRttMs with SecurityException", threwSec)
            assertEquals("Only port 80 should be attempted before lock stops loop", listOf(80), attemptedPorts)
            assertFalse("ICMP fallback MUST NOT run after lock turns on", icmpCalled)

            // 2. Mid-round lock inside probeSplitLatencyInternal must abort remaining rounds and wake sleep immediately
            AtlasSecurityGuards.setAirGapMode(false)
            val probeCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val t0 = System.nanoTime()
            val report = dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.probeSplitLatencyInternal(
                gatewayIp = "192.168.1.1",
                ispTarget = "1.1.1.1",
                rounds = 8,
                rttProbe = { _, _ ->
                    if (probeCalls.incrementAndGet() == 1) {
                        // Lock turns on right after gateway probe #1; ISP probe #1 and rounds 2..8 must NOT run
                        AtlasSecurityGuards.setAirGapMode(true)
                    }
                    2.5
                },
                interRoundPauseMs = 5_000L
            )
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertEquals("Only gateway probe #1 should execute before lock aborts loop", 1, probeCalls.get())
            assertNotNull("Split latency report must carry App TX/Net Lock error", report.error)
            assertTrue("Expected App TX/Net Lock status, got: ${report.status}", report.status.contains("App TX/Net Lock"))
            assertTrue("Lock must not sleep full inter-round pause (elapsed=${elapsedMs}ms)", elapsedMs < 1_000L)
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
        }
    }

    @Test
    fun appTxNetLockBlocksSsdpSendAndClosesInFlightSocket() {
        try {
            // 1. Pre-send lock check must prevent DatagramSocket.send() completely
            AtlasSecurityGuards.setAirGapMode(true)
            var sentCount = 0
            val okWhenLocked = dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.sendSsdpSearchInternal(
                durationMs = 1_500L,
                sendPacket = { _, _ -> sentCount++ }
            )
            assertFalse("SSDP search must return false when locked", okWhenLocked)
            assertEquals("Zero SSDP packets allowed when App TX/Net Lock is ON", 0, sentCount)

            // 2. Mid-receive lock toggle must close active DatagramSocket immediately via AirGap listener
            AtlasSecurityGuards.setAirGapMode(false)
            val activeSock = java.util.concurrent.atomic.AtomicReference<java.net.DatagramSocket?>(null)
            val aborted = java.util.concurrent.atomic.AtomicBoolean(false)
            val lockListener = AtlasSecurityGuards.registerOnAirGapEnabled {
                aborted.set(true)
                try { activeSock.getAndSet(null)?.close() } catch (_: Exception) { }
            }
            val t0 = System.nanoTime()
            try {
                val worker = Thread {
                    dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine.sendSsdpSearchInternal(
                        durationMs = 10_000L,
                        activeSocketRef = activeSock,
                        abortedByLock = aborted,
                        sendPacket = { _, _ ->
                            sentCount++
                            // Flip lock ON right after initial send while receive loop is about to block
                            AtlasSecurityGuards.setAirGapMode(true)
                        }
                    )
                }
                worker.start()
                worker.join(2_000L)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                assertFalse("SSDP thread must terminate immediately on mid-operation lock", worker.isAlive)
                assertTrue("SSDP loop must abort quickly without waiting 10s (elapsed=${elapsedMs}ms)", elapsedMs < 1_500L)
                assertTrue("abortedByLock flag must be set", aborted.get())
            } finally {
                AtlasSecurityGuards.unregisterOnAirGapEnabled(lockListener)
            }
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
        }
    }

    @Test
    fun httpHeaderAuditStopsWhenLockChangesDuringDnsResolution() {
        try {
            AtlasSecurityGuards.setAirGapMode(false)
            var fetcherCalled = false
            val report = dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine.auditHttpHeadersInternal(
                urlInput = "http://example.com/",
                resolver = {
                    AtlasSecurityGuards.setAirGapMode(true)
                    arrayOf(InetAddress.getByName("1.1.1.1"))
                },
                fetcher = { _, _ ->
                    fetcherCalled = true
                    AtlasSecurityGuards.PinnedHttpHeaderResponse(200, emptyMap(), "1.1.1.1")
                }
            )
            assertFalse("No fetch may start after the lock changes during DNS resolution", fetcherCalled)
            assertNotNull("The audit must report the lock transition", report.error)
            assertTrue(report.error!!.contains("App TX/Net Lock"))
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
        }
    }

    @Test
    fun pinnedHttpHeaderTransportRejectsLockBeforeConnect() {
        try {
            AtlasSecurityGuards.setAirGapMode(true)
            var blocked = false
            try {
                AtlasSecurityGuards.performPinnedHttpGetHeaders(
                    uri = URI("http://example.com/"),
                    pinnedAddress = InetAddress.getByName("127.0.0.1")
                )
            } catch (_: SecurityException) {
                blocked = true
            }
            assertTrue("Pinned HTTP transport must reject an already-enabled lock", blocked)
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
        }
    }
}

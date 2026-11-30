package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.optical.AssetClassificationEngine
import dev.paulinotech.atlas.acquisition.optical.AssetConfidenceEngine
import dev.paulinotech.atlas.acquisition.optical.AssetEvidenceRepository
import dev.paulinotech.atlas.acquisition.optical.AssetIdentifierParser
import dev.paulinotech.atlas.acquisition.optical.NetworkAssetCorrelator
import dev.paulinotech.atlas.acquisition.optical.OpticalFramePipeline
import dev.paulinotech.atlas.acquisition.optical.OpticalSecurityPolicy
import dev.paulinotech.atlas.acquisition.optical.OpticalTelemetry
import dev.paulinotech.atlas.acquisition.optical.model.AssociationState
import dev.paulinotech.atlas.acquisition.optical.model.AssetHistoryEntry
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAsset
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAssetSource
import dev.paulinotech.atlas.acquisition.optical.model.FrameQualityMetrics
import dev.paulinotech.atlas.acquisition.optical.model.HardwareCategory
import dev.paulinotech.atlas.acquisition.optical.model.IdentifierKind
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import dev.paulinotech.atlas.security.TitanFileEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator

/**
 * Comprehensive JVM unit, integration & adversarial validation suite for Atlas Optical Asset Intelligence (OAI).
 * Executes deterministically without requiring a physical camera, live network, or TPU.
 */
class OpticalAssetIntelligenceTest {

    @Test
    fun macNormalizationSupportsAllFourFormatsAndRejectsInvalidOrMulticast() {
        assertEquals("AA:BB:CC:DD:EE:FF", AssetIdentifierParser.normalizeMacAddress("aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", AssetIdentifierParser.normalizeMacAddress("AA-BB-CC-DD-EE-FF"))
        assertEquals("AA:BB:CC:DD:EE:FF", AssetIdentifierParser.normalizeMacAddress("aabb.ccdd.eeff"))
        assertEquals("AA:BB:CC:DD:EE:FF", AssetIdentifierParser.normalizeMacAddress("AABBCCDDEEFF"))

        // Reject all-zero, broadcast, multicast (LSB of octet 0 == 1), malformed
        assertNull(AssetIdentifierParser.normalizeMacAddress("00:00:00:00:00:00"))
        assertNull(AssetIdentifierParser.normalizeMacAddress("FF:FF:FF:FF:FF:FF"))
        assertNull(AssetIdentifierParser.normalizeMacAddress("01:00:5E:00:00:01")) // multicast
        assertNull(AssetIdentifierParser.normalizeMacAddress("AA:BB:CC:DD:EE"))
        assertNull(AssetIdentifierParser.normalizeMacAddress("GG:BB:CC:DD:EE:FF"))

        // Locally administered bit check (bit 1 of octet 0)
        assertTrue(AssetIdentifierParser.isLocallyAdministeredMac("02:11:22:33:44:55"))
        assertFalse(AssetIdentifierParser.isLocallyAdministeredMac("3C:CE:73:4A:91:08"))
        assertEquals("Cisco", AssetIdentifierParser.lookupOuiVendor("3C:CE:73:4A:91:08"))
    }

    @Test
    fun ocrParserExtractsAllStructuredIdentifiersAndSeparatesOcrConfidenceFromSyntaxValidity() {
        val label = """
            Cisco Catalyst 2960X
            MODEL: WS-C2960X-24PS-L
            P/N: 73-15512-04
            S/N: FCW2140A0BC
            ASSET TAG: IT-SW-042
            MAC: 3cce.734a.9108
            HOSTNAME: sw-core-01.corp.local
            IP: 192.168.10.20
            FCC ID: LDK102087
            REV: V04
        """.trimIndent()

        val parsed = AssetIdentifierParser.parseOcrText(label, ocrConfidence = 0.60f)
        fun find(kind: IdentifierKind) = parsed.firstOrNull { it.kind == kind }

        val mac = find(IdentifierKind.MAC_ADDRESS)
        assertNotNull(mac)
        assertEquals("3C:CE:73:4A:91:08", mac!!.normalizedValue)
        assertTrue(mac.syntaxValid)
        // OCR confidence (0.60) is preserved separately from syntax validity (true) and validationConfidence!
        assertEquals(0.60f, mac.ocrConfidence, 0.001f)
        assertTrue(mac.validationConfidence < mac.ocrConfidence)

        assertEquals("FCW2140A0BC", find(IdentifierKind.SERIAL_NUMBER)?.normalizedValue)
        assertEquals("WS-C2960X-24PS-L", find(IdentifierKind.MODEL_NUMBER)?.normalizedValue)
        assertEquals("73-15512-04", find(IdentifierKind.PART_NUMBER)?.normalizedValue)
        assertEquals("IT-SW-042", find(IdentifierKind.ASSET_TAG)?.normalizedValue)
        assertEquals("sw-core-01.corp.local", find(IdentifierKind.HOSTNAME)?.normalizedValue)
        assertEquals("192.168.10.20", find(IdentifierKind.IP_ADDRESS)?.normalizedValue)
        assertEquals("LDK102087", find(IdentifierKind.FCC_ID)?.normalizedValue)
        assertEquals("V04", find(IdentifierKind.HARDWARE_REVISION)?.normalizedValue)
        assertEquals("Cisco", find(IdentifierKind.MANUFACTURER)?.normalizedValue)
    }

    @Test
    fun adversarialBarcodeAndSecretQrPayloadsAreMaskedAndNeverLeaked() {
        val wifiQr = AssetIdentifierParser.parseBarcodePayload("WIFI:T:WPA;S:CorpBackbone;P:TopSecret!2026;;", "QR_CODE")
        assertEquals(1, wifiQr.size)
        assertTrue(wifiQr[0].containsSensitiveSecret)
        assertFalse("Raw Wi-Fi password must never appear in displayValue", wifiQr[0].displayValue.contains("TopSecret!2026"))
        assertFalse("Raw Wi-Fi password must never appear in rawText summary", wifiQr[0].rawText.contains("TopSecret!2026"))

        val otpQr = AssetIdentifierParser.parseBarcodePayload("otpauth://totp/NetOps:admin?secret=JBSWY3DPEHPK3PXP&issuer=Atlas", "QR_CODE")
        assertTrue(otpQr[0].containsSensitiveSecret)
        assertFalse(otpQr[0].displayValue.contains("JBSWY3DPEHPK3PXP"))

        val macBarcode = AssetIdentifierParser.parseBarcodePayload("7483C2112233", "CODE_128")
        assertTrue(macBarcode.any { it.kind == IdentifierKind.MAC_ADDRESS && it.normalizedValue == "74:83:C2:11:22:33" })
    }

    @Test
    fun frameQualityDetectsSharpVsBlurryLowLightAndPerspectiveWarpStaysBounded() {
        val w = 160
        val h = 120
        // Sharp high-contrast checkerboard
        val sharp = ByteArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (((x / 2) + (y / 2)) % 2 == 0) 210.toByte() else 45.toByte()
        }
        val sharpQ = OpticalFramePipeline.assessYPlaneQuality(sharp, w, h)
        assertTrue("Sharp frame must be usable for OCR: $sharpQ", sharpQ.usableForOcr)
        assertFalse(sharpQ.motionBlurDetected)

        // Flat dark blurry frame
        val blurryDark = ByteArray(w * h) { 20.toByte() }
        val darkQ = OpticalFramePipeline.assessYPlaneQuality(blurryDark, w, h)
        assertFalse(darkQ.usableForOcr)
        assertTrue(darkQ.motionBlurDetected)
        assertTrue(darkQ.lowLightDetected)

        // Perspective quad rectification output size & bounds
        val rect = OpticalFramePipeline.rectifyPerspectiveQuad(
            sharp, w, h,
            topLeft = 0.1f to 0.1f, topRight = 0.9f to 0.15f,
            bottomRight = 0.85f to 0.9f, bottomLeft = 0.15f to 0.85f,
            outWidth = 64, outHeight = 48
        )
        assertEquals(64 * 48, rect.size)

        // Rolling latency stats stays bounded (ring buffer) and orders P50 <= P95 <= P99
        val stats = OpticalFramePipeline.RollingLatencyStats(capacity = 32)
        for (i in 1..200) stats.record(i.toFloat())
        val (p50, p95, p99) = stats.percentiles()
        assertTrue(p50 <= p95 && p95 <= p99)
        assertTrue("Ring buffer should retain newest samples (169..200), got p50=$p50", p50 >= 169f)
    }

    @Test
    fun hardwareClassificationReturnsUnknownWhenEvidenceIsInsufficient() {
        val empty = AssetClassificationEngine.classifyFromObservation("", emptyList(), FrameQualityMetrics(), 100L)
        assertEquals(HardwareCategory.UNKNOWN, empty.first().category)
        assertEquals(0f, empty.first().classificationConfidence, 0.001f)

        val vague = AssetClassificationEngine.classifyFromObservation("CE FCC RoHS", emptyList(), FrameQualityMetrics(), 200L)
        assertEquals(HardwareCategory.UNKNOWN, vague.first().category)
    }

    @Test
    fun correlationEngineEnforcesEvidenceScoringConflictPenaltiesAndNeverInfersFromVendorAlone() {
        val now = 1_700_000_000_000L
        val physicalSwitch = PhysicalAsset(
            atlasAssetId = "OAI-TEST01",
            category = HardwareCategory.ETHERNET_SWITCH,
            manufacturer = "Cisco",
            model = "WS-C2960X-24PS-L",
            serialNumber = "FCW2140A0BC",
            physicalMacs = listOf("3C:CE:73:4A:91:08"),
            observedHostnames = listOf("sw-core-01"),
            classificationConfidence = 0.86f,
            ocrConfidence = 0.92f,
            firstObservedMillis = now,
            lastObservedMillis = now
        )

        // 1. Exact MAC + vendor + compatible service => STRONG_CANDIDATE with clear explanation
        val matchingDigital = DigitalAsset(
            digitalId = "dig-match",
            source = DigitalAssetSource.AUTHORIZED_INVENTORY,
            displayName = "sw-core-01",
            ipAddresses = listOf("192.168.10.20"),
            macAddress = "3C:CE:73:4A:91:08",
            hostnames = listOf("sw-core-01"),
            vendorName = "Cisco",
            modelHint = "WS-C2960X-24PS-L",
            openPorts = listOf(22, 443),
            firstSeenMillis = now - 5_000L,
            lastSeenMillis = now - 1_000L,
            discoveryReliability = 0.90f
        )
        val strong = AssetConfidenceEngine.evaluateAssociation(physicalSwitch, matchingDigital, now)
        assertEquals(AssociationState.STRONG_CANDIDATE, strong.state)
        assertTrue(strong.evidenceScore >= 0.62f)
        assertTrue(strong.explanation.contains("Exact normalized MAC match"))

        // 2. Vendor-only match (NO MAC, NO serial, NO hostname, NO IP) MUST NEVER become STRONG_CANDIDATE!
        val vendorOnlyDigital = DigitalAsset(
            digitalId = "dig-vendor-only",
            source = DigitalAssetSource.LAN_TCP,
            displayName = "192.168.10.99",
            ipAddresses = listOf("192.168.10.99"),
            macAddress = null,
            vendorName = "Cisco",
            openPorts = listOf(443),
            firstSeenMillis = now - 5_000L,
            lastSeenMillis = now - 1_000L,
            discoveryReliability = 0.70f
        )
        val vendorOnly = AssetConfidenceEngine.evaluateAssociation(physicalSwitch, vendorOnlyDigital, now)
        assertTrue("Vendor-only score must stay strictly capped <= 0.34", vendorOnly.evidenceScore <= 0.34f)
        assertFalse(vendorOnly.state == AssociationState.STRONG_CANDIDATE)

        // 3. Conflicting MAC & vendor => UNMATCHED or CONFLICTING_EVIDENCE (never STRONG_CANDIDATE)
        val conflictingDigital = matchingDigital.copy(
            digitalId = "dig-conflict",
            macAddress = "74:83:C2:99:88:77",
            vendorName = "Ubiquiti",
            hostnames = listOf("ap-lobby-02")
        )
        val conflict = AssetConfidenceEngine.evaluateAssociation(physicalSwitch, conflictingDigital, now)
        assertTrue(conflict.contradictoryEvidence.isNotEmpty())
        assertTrue(conflict.state == AssociationState.UNMATCHED || conflict.state == AssociationState.CONFLICTING_EVIDENCE)

        // 4. Previously confirmed asset whose digital IP changed => PREVIOUSLY_CONFIRMED_STALE
        val movedDigital = matchingDigital.copy(ipAddresses = listOf("192.168.10.99"))
        val stale = AssetConfidenceEngine.evaluateAssociation(
            physical = physicalSwitch,
            digital = movedDigital,
            nowMillis = now,
            previouslyConfirmed = true,
            previousConfirmedIp = "192.168.10.20"
        )
        assertEquals(AssociationState.PREVIOUSLY_CONFIRMED_STALE, stale.state)
    }

    @Test
    fun encryptedEvidenceRepositoryFailsClosedOnCorruptDiskAndRedactsExportsByDefault() {
        val kg = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = kg.generateKey()
        val file = File.createTempFile("atlas-oai-inv-", ".atls1")
        try {
            val repo = AssetEvidenceRepository(
                storageFile = file,
                encryptedReader = { f -> if (!f.isFile || f.length() == 0L) null else TitanFileEnvelope.decryptWithKey(key, f.readText()) },
                encryptedWriter = { f, plain -> TitanFileEnvelope.writeEncryptedText(f, plain) { TitanFileEnvelope.encryptWithKey(key, it) } }
            )
            val asset = PhysicalAsset(
                atlasAssetId = "OAI-SEC01",
                category = HardwareCategory.ROUTER,
                manufacturer = "MikroTik",
                model = "RB5009UG",
                serialNumber = "HDA08912345",
                physicalMacs = listOf("48:8F:5A:11:22:33"),
                observedHostnames = listOf("edge-gw-01"),
                observedIps = listOf("10.42.0.1"),
                operatorNotes = "Rack B3 cabinet key 4412",
                associatedDigitalIds = listOf("lan-10.42.0.1", "wifi-ap-48:8F:5A:11:22:33", "ble-48:8F:5A:11:22:33"),
                lastConfirmedDigitalIp = "10.42.0.1",
                history = listOf(
                    AssetHistoryEntry(1500L, "ASSOC_CONFIRMED", "Operator confirmed association with edge-gw-01", "10.42.0.1"),
                    AssetHistoryEntry(1600L, "NETWORK_IDENTITY_CHANGED", "Digital IP changed from 10.42.0.1 to 10.42.0.2", "10.42.0.2")
                ),
                firstObservedMillis = 1000L,
                lastObservedMillis = 2000L
            )
            assertTrue(repo.saveAll(listOf(asset)))
            val onDisk = file.readText()
            assertTrue("Storage file must use ATLS1 ciphertext envelope", onDisk.startsWith(TitanFileEnvelope.MAGIC_PREFIX))
            assertFalse("Plaintext serial must never appear on disk", onDisk.contains("HDA08912345"))

            val loaded = repo.loadAll()
            assertEquals(1, loaded.size)
            assertEquals("HDA08912345", loaded[0].serialNumber)

            // Redacted export must strip serial, full MAC, hostname, IP, and notes
            val redactedJson = repo.exportInventoryJson(loaded, redact = true)
            assertTrue(redactedJson.contains("\"identifiersRedacted\":true"))
            assertFalse(redactedJson.contains("HDA08912345"))
            assertFalse(redactedJson.contains("48:8F:5A:11:22:33"))
            assertFalse(redactedJson.contains("edge-gw-01"))
            assertFalse(redactedJson.contains("lan-10.42.0.1"))
            assertFalse(redactedJson.contains("wifi-ap-48:8F:5A:11:22:33"))
            assertFalse(redactedJson.contains("ble-48:8F:5A:11:22:33"))
            assertTrue(redactedJson.contains("\"associatedDigitalIds\":[]"))
            assertTrue(redactedJson.contains("\"type\":\"NETWORK_IDENTITY_CHANGED\""))
            assertTrue(redactedJson.contains("\"ip\":\"10.42.x.x\""))
            assertTrue(redactedJson.contains("\"detail\":\"[REDACTED]\""))
            assertFalse(redactedJson.contains("10.42.0.1"))
            assertFalse(redactedJson.contains("10.42.0.2"))
            assertFalse(redactedJson.contains("Rack B3"))
            val fullJson = repo.exportInventoryJson(loaded, redact = false)
            assertTrue(fullJson.contains("lan-10.42.0.1"))
            assertTrue(fullJson.contains("Digital IP changed from 10.42.0.1 to 10.42.0.2"))

            // Corrupt ciphertext on disk must lock read-only and NEVER overwrite the corrupt file
            val tampered = onDisk.dropLast(1) + if (onDisk.last() == 'A') 'B' else 'A'
            file.writeText(tampered)
            val afterCorrupt = repo.loadAll()
            assertTrue(afterCorrupt.isEmpty())
            assertTrue("Corrupt file must trigger read-only fail-closed lock", repo.storageReadOnly)
            assertFalse("Refuse to overwrite corrupt encrypted inventory", repo.saveAll(listOf(asset)))
            assertEquals(tampered, file.readText())
        } finally {
            file.delete()
        }
    }

    @Test
    fun deterministicReplayFixturesExecuteEndToEndWithoutCameraNetworkOrTpu() {
        val fixtures = OpticalTelemetry.builtInFixtures(nowMillis = 1_700_000_000_000L)
        assertTrue(fixtures.size >= 4)

        val switchFix = fixtures.first { it.id == "replay-managed-switch" }
        val obs = OpticalTelemetry.replayFixtureToObservation(switchFix, nowMillis = 1_700_000_000_000L)
        assertEquals(HardwareCategory.ETHERNET_SWITCH, obs.detections.first().category)
        assertTrue(obs.identifiers.any { it.kind == IdentifierKind.MAC_ADDRESS && it.normalizedValue == "3C:CE:73:4A:91:08" })

        val rpiFix = fixtures.first { it.id == "replay-rpi-qr-secret" }
        val rpiObs = OpticalTelemetry.replayFixtureToObservation(rpiFix, nowMillis = 1_700_000_000_000L)
        assertTrue(OpticalSecurityPolicy.shouldProtectWindow(rpiObs.identifiers, revealSensitive = false))
        assertFalse(rpiObs.identifiers.any { it.displayValue.contains("SuperSecretBenchPass!99") })

        val blurryFix = fixtures.first { it.id == "replay-blurry-unknown" }
        val blurryObs = OpticalTelemetry.replayFixtureToObservation(blurryFix, nowMillis = 1_700_000_000_000L)
        assertEquals(HardwareCategory.UNKNOWN, blurryObs.detections.first().category)
    }
}

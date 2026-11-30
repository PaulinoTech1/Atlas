package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.optical.model.DigitalAsset
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAssetSource
import dev.paulinotech.atlas.acquisition.optical.model.FrameQualityMetrics
import dev.paulinotech.atlas.acquisition.optical.model.OpticalObservation

data class OpticalReplayFixture(
    val id: String,
    val title: String,
    val description: String,
    val rawOcrText: String,
    val ocrConfidence: Float,
    val barcodePayload: String? = null,
    val barcodeFormat: String = "QR_CODE",
    val quality: FrameQualityMetrics,
    val simulatedDigitalAssets: List<DigitalAsset>
)

/**
 * Deterministic optical replay fixtures allowing full end-to-end testing and demonstration of
 * OCR identifier extraction, classification, conflict detection, secret masking, and network correlation
 * WITHOUT requiring a physical camera, live LAN, or TPU.
 */
object OpticalTelemetry {

    fun builtInFixtures(nowMillis: Long = System.currentTimeMillis()): List<OpticalReplayFixture> = listOf(
        OpticalReplayFixture(
            id = "replay-managed-switch",
            title = "Managed Switch (Exact MAC + Service Match)",
            description = "Cisco Catalyst 2960X label with valid MAC, S/N, FCC ID & matching LAN switch candidate.",
            rawOcrText = "Cisco Catalyst 2960X\nMODEL: WS-C2960X-24PS-L\nS/N: FCW2140A0BC\nMAC: 3C:CE:73:4A:91:08\nHOSTNAME: sw-core-01\nFCC ID: LDK102087\nREV: V04",
            ocrConfidence = 0.93f,
            quality = FrameQualityMetrics(142f, 48f, 320f, false, false, false, 0.91f, true, "Deterministic sharp lab fixture"),
            simulatedDigitalAssets = listOf(
                DigitalAsset(
                    digitalId = "replay-dig-sw-01",
                    source = DigitalAssetSource.AUTHORIZED_INVENTORY,
                    displayName = "sw-core-01 (192.168.10.20)",
                    ipAddresses = listOf("192.168.10.20"),
                    macAddress = "3C:CE:73:4A:91:08",
                    hostnames = listOf("sw-core-01"),
                    vendorName = "Cisco",
                    modelHint = "WS-C2960X-24PS-L",
                    serialHint = "FCW2140A0BC",
                    advertisedServices = listOf("SSH", "HTTPS Mgmt"),
                    openPorts = listOf(22, 443),
                    firstSeenMillis = nowMillis - 120_000L,
                    lastSeenMillis = nowMillis - 5_000L,
                    discoveryReliability = 0.92f
                ),
                DigitalAsset(
                    digitalId = "replay-dig-other",
                    source = DigitalAssetSource.LAN_TCP,
                    displayName = "192.168.10.55",
                    ipAddresses = listOf("192.168.10.55"),
                    macAddress = "74:83:C2:AA:BB:CC",
                    vendorName = "Ubiquiti",
                    openPorts = listOf(80, 443),
                    firstSeenMillis = nowMillis - 60_000L,
                    lastSeenMillis = nowMillis - 10_000L,
                    discoveryReliability = 0.75f
                )
            )
        ),
        OpticalReplayFixture(
            id = "replay-unifi-ap-conflict",
            title = "Wi-Fi AP (MAC Conflict + Same Vendor)",
            description = "Ubiquiti U6-Pro label compared against another Ubiquiti AP with different MAC to test conflict penalties.",
            rawOcrText = "Ubiquiti UniFi\nMODEL: U6-PRO\nMAC: 74-83-C2-11-22-33\nS/N: 2411G7483C2",
            ocrConfidence = 0.89f,
            quality = FrameQualityMetrics(130f, 44f, 260f, false, false, false, 0.84f, true, "Deterministic fixture"),
            simulatedDigitalAssets = listOf(
                DigitalAsset(
                    digitalId = "replay-dig-ap-mismatch",
                    source = DigitalAssetSource.WIFI_AP,
                    displayName = "Corp-WLAN (74:83:C2:99:88:77)",
                    macAddress = "74:83:C2:99:88:77",
                    vendorName = "Ubiquiti",
                    advertisedServices = listOf("Wi-Fi 6E", "Ch 36"),
                    firstSeenMillis = nowMillis - 30_000L,
                    lastSeenMillis = nowMillis - 2_000L,
                    discoveryReliability = 0.88f
                )
            )
        ),
        OpticalReplayFixture(
            id = "replay-rpi-qr-secret",
            title = "Raspberry Pi + Sensitive Wi-Fi QR (Masking Test)",
            description = "Raspberry Pi 5 label + Wi-Fi setup QR verifying credential masking & FLAG_SECURE without auto-connect.",
            rawOcrText = "Raspberry Pi 5\nMODEL: RPI5-8GB\nMAC: 2C:CF:67:10:20:30\nHOST: lab-pi5",
            ocrConfidence = 0.87f,
            barcodePayload = "WIFI:T:WPA;S:LabBench-5G;P:SuperSecretBenchPass!99;;",
            barcodeFormat = "QR_CODE",
            quality = FrameQualityMetrics(125f, 40f, 240f, false, false, false, 0.82f, true, "Deterministic fixture"),
            simulatedDigitalAssets = listOf(
                DigitalAsset(
                    digitalId = "replay-dig-rpi",
                    source = DigitalAssetSource.LAN_MDNS,
                    displayName = "lab-pi5.local",
                    ipAddresses = listOf("192.168.10.42"),
                    macAddress = "2C:CF:67:10:20:30",
                    hostnames = listOf("lab-pi5.local"),
                    vendorName = "Raspberry Pi",
                    advertisedServices = listOf("_ssh._tcp", "_workstation._tcp"),
                    openPorts = listOf(22),
                    firstSeenMillis = nowMillis - 20_000L,
                    lastSeenMillis = nowMillis - 1_000L,
                    discoveryReliability = 0.86f
                )
            )
        ),
        OpticalReplayFixture(
            id = "replay-blurry-unknown",
            title = "Low-Quality / Unclassified Frame (Unknown Fallback)",
            description = "Blurry, unreadable label verifying Atlas returns UNKNOWN and never forces a false association.",
            rawOcrText = "12V DC 2A CE",
            ocrConfidence = 0.31f,
            quality = FrameQualityMetrics(35f, 10f, 28f, true, true, false, 0.14f, false, "Blurry low-light fixture"),
            simulatedDigitalAssets = listOf(
                DigitalAsset(
                    digitalId = "replay-dig-gw",
                    source = DigitalAssetSource.LAN_TCP,
                    displayName = "192.168.1.1",
                    ipAddresses = listOf("192.168.1.1"),
                    openPorts = listOf(80, 443),
                    networkRole = "Default gateway (Android route)",
                    firstSeenMillis = nowMillis - 10_000L,
                    lastSeenMillis = nowMillis - 1_000L,
                    discoveryReliability = 0.70f
                )
            )
        )
    )

    fun replayFixtureToObservation(
        fixture: OpticalReplayFixture,
        nowMillis: Long = System.currentTimeMillis(),
        frameTimestampNanos: Long = nowMillis * 1_000_000L
    ): OpticalObservation {
        val ocrIds = AssetIdentifierParser.parseOcrText(fixture.rawOcrText, fixture.ocrConfidence)
        val bcIds = fixture.barcodePayload?.let { AssetIdentifierParser.parseBarcodePayload(it, fixture.barcodeFormat) }.orEmpty()
        val combinedIds = (ocrIds + bcIds).distinctBy { it.kind to it.normalizedValue }
        val detections = AssetClassificationEngine.classifyFromObservation(
            rawOcrText = fixture.rawOcrText,
            identifiers = combinedIds,
            quality = fixture.quality,
            frameTimestampNanos = frameTimestampNanos,
            backendLabel = "Deterministic Replay (CPU)"
        )
        return OpticalObservation(
            observationId = "obs-${fixture.id}-$nowMillis",
            frameTimestampNanos = frameTimestampNanos,
            wallTimeMillis = nowMillis,
            quality = fixture.quality,
            detections = detections,
            identifiers = combinedIds,
            rawOcrLineCount = fixture.rawOcrText.lines().count { it.isNotBlank() },
            replaySourceTag = fixture.id
        )
    }
}

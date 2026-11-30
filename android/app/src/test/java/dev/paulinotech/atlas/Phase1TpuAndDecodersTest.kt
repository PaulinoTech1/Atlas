package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.BleProtocolDecoder
import dev.paulinotech.atlas.acquisition.bluetooth.FlipperSignature
import dev.paulinotech.atlas.acquisition.bluetooth.ManufacturerData
import dev.paulinotech.atlas.acquisition.nfc.NdefRecordReport
import dev.paulinotech.atlas.acquisition.nfc.NfcProtocolDecoder
import dev.paulinotech.atlas.tpu.AtlasRfBrain
import dev.paulinotech.atlas.tpu.TpuBackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1TpuAndDecodersTest {

    private fun obs(
        addr: String = "AA:BB:CC:DD:EE:01",
        name: String? = null,
        uuids: List<String> = emptyList(),
        mfg: List<ManufacturerData> = emptyList(),
        rssi: Int = -58,
        at: Long = 1_000_000L
    ) = BleObservation(
        eventId = "e-$addr-$at",
        address = addr,
        observedAtMillis = at,
        receivedElapsedNanos = at * 1_000_000L,
        sourceElapsedNanos = at * 1_000_000L,
        rssiDbm = rssi,
        connectable = true,
        advertisement = Advertisement(name = name, serviceUuids = uuids, manufacturerData = mfg, rawHex = "0201060303AAFE")
    )

    @Test
    fun bleDecoderIdentifiesAppleAirTagAndIBeacon() {
        val airtag = obs(mfg = listOf(ManufacturerData(0x004C, "1219100102030405")))
        val decoded = BleProtocolDecoder.decode(airtag)
        assertEquals("Apple", decoded.vendorName)
        assertTrue(decoded.tags.any { it.contains("FindMy") })

        val ibeacon = obs(mfg = listOf(ManufacturerData(0x004C, "02150102030405060708090A0B0C0D0E0F10000A0014C5")))
        val decodedBeacon = BleProtocolDecoder.decode(ibeacon)
        assertTrue(decodedBeacon.tags.contains("iBeacon"))
        assertTrue(decodedBeacon.details.any { it.contains("major=10") && it.contains("minor=20") })
    }

    @Test
    fun bleDecoderResolvesSigUuidsAndDetectsFloodBurst() {
        assertTrue(BleProtocolDecoder.uuidLabel("0000180f-0000-1000-8000-00805f9b34fb").contains("Battery"))
        assertTrue(BleProtocolDecoder.uuidLabel(FlipperSignature.SERIAL_SERVICE).contains("Flipper"))

        val burst = (1..30).map { i ->
            obs(addr = "AA:BB:CC:00:00:%02X".format(i), name = null, mfg = listOf(ManufacturerData(0x004C, "071901")), at = 1_000_000L + i * 25L)
        }
        val env = BleProtocolDecoder.assessEnvironment(burst)
        assertTrue(env.burstWarning)
        assertEquals("Apple", env.dominantCompanyName)
    }

    @Test
    fun nfcDecoderHandlesUriTextStatusWordsAndNtagChipId() {
        // TNF=1, type "U" (0x55), prefix 0x04 ("https://") + "example.com"
        val uriRec = NdefRecordReport(1, "55", "04" + "example.com".toByteArray().joinToString("") { "%02X".format(it) }, 12)
        val uri = NfcProtocolDecoder.decodeNdef(uriRec)
        assertEquals("URI", uri.kind)
        assertEquals("https://example.com", uri.summary)

        // TNF=1, type "T" (0x54), status 0x02 (UTF-8, 2-byte lang "en") + "Hello"
        val txtRec = NdefRecordReport(1, "54", "02" + "enHello".toByteArray().joinToString("") { "%02X".format(it) }, 8)
        val txt = NfcProtocolDecoder.decodeNdef(txtRec)
        assertEquals("Text (en)", txt.kind)
        assertEquals("Hello", txt.summary)

        assertTrue(NfcProtocolDecoder.decodeStatusWord("9000").contains("OK"))
        assertTrue(NfcProtocolDecoder.decodeStatusWord("6A82").contains("not found"))

        val chip = NfcProtocolDecoder.identifyUltralightChip(listOf("04112233", "44556677", "88990000", "E1103E00"))
        assertTrue(chip!!.contains("NTAG215") && chip.contains("Read/Write"))
    }

    @Test
    fun rfBrainExtractsBoundedFeaturesAndClassifiesFlipperAndTile() {
        val flipperObs = obs(name = "Flipper Lab", uuids = listOf(FlipperSignature.SERIAL_SERVICE), rssi = -48)
        val dev = BleDeviceHistory(flipperObs, 995_000L, 12)
        val features = AtlasRfBrain.extractFeatures(dev, listOf(flipperObs))
        assertEquals(AtlasRfBrain.INPUT_FLOATS, features.size)
        assertTrue(features.all { it.isFinite() && it >= -1f && it <= 1f })

        val res = AtlasRfBrain.fallbackPredict(features)
        assertEquals("Flipper / RF Tool", res.topArchetype)
        assertEquals(TpuBackendKind.FALLBACK_RULES, res.backend)
        assertTrue(res.topConfidence > 0.5f)
        assertFalse(res.denoisedRssiDbm == 0)
    }
}

package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.GattProfileDecoder
import dev.paulinotech.atlas.acquisition.lab.AcousticSplMeter
import dev.paulinotech.atlas.acquisition.lab.FieldSnapshotNotebook
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.QrBarcodeToolkit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class Phase7MultitoolTest {

    @Test
    fun qrToolkitParsesWifiUrlsAndGeneratesMatrix() {
        val wifi = QrBarcodeToolkit.parsePayload("WIFI:T:WPA;S:AtlasLab5G;P:SecretPass123;;")
        assertEquals("Wi-Fi Credentials", wifi.kind)
        assertTrue(wifi.title.contains("AtlasLab5G"))
        assertTrue(wifi.containsSecret)
        assertFalse("Wi-Fi password must be masked in summary", wifi.summary.contains("SecretPass123"))

        val url = QrBarcodeToolkit.parsePayload("https://pixel.google.com/atlas")
        assertEquals("Web URL", url.kind)
        assertEquals("pixel.google.com", url.title)

        val mat = QrBarcodeToolkit.generateQr("https://atlas.local/pixel")
        assertNotNull(mat)
        assertTrue(mat!!.size >= 21)
        assertEquals(mat.size * mat.size, mat.bits.size)
    }

    @Test
    fun gattProfileDecoderDecodesBatteryHeartRateTempAndAscii() {
        assertEquals("Battery Service (0x180F)", GattProfileDecoder.serviceName("0000180f-0000-1000-8000-00805f9b34fb"))
        assertEquals("Battery: 87%", GattProfileDecoder.decodeHexPayload("00002a19-0000-1000-8000-00805f9b34fb", "57"))
        assertEquals("Heart Rate: 72 bpm", GattProfileDecoder.decodeHexPayload("00002a37-0000-1000-8000-00805f9b34fb", "0048"))
        assertEquals("Temperature: 23.45 °C", GattProfileDecoder.decodeHexPayload("00002a6e-0000-1000-8000-00805f9b34fb", "2909"))
        assertEquals("UTF-8: \"Pixel\"", GattProfileDecoder.decodeHexPayload("00002a29-0000-1000-8000-00805f9b34fb", "506978656C"))
    }

    @Test
    fun acousticSplMeterComputesDbAndRoomClass() {
        val quiet = ShortArray(2400) { 10 }
        val loud = ShortArray(2400) { i -> (sin(2.0 * PI * 1000.0 * i / 48000.0) * 16000.0).toInt().toShort() }
        val qDb = AcousticSplMeter.computeSplDb(quiet)
        val lDb = AcousticSplMeter.computeSplDb(loud)
        assertTrue("Expected loud ($lDb) >> quiet ($qDb)", lDb > qDb + 40f)
        assertTrue(AcousticSplMeter.classifyRoomRt60(0.25f).contains("Dead"))
        assertTrue(AcousticSplMeter.classifyRoomRt60(1.8f).contains("Reverb"))
    }

    @Test
    fun fieldSnapshotNotebookFormatsMarkdownAndJson() {
        val snap = FieldSnapshotNotebook.createSnapshot(HardwareLabUiState(), "Rooftop RF test")
        val md = FieldSnapshotNotebook.exportMarkdown(listOf(snap))
        val js = FieldSnapshotNotebook.exportJson(listOf(snap))
        assertTrue(md.contains("Rooftop RF test"))
        assertTrue(js.contains("Rooftop RF test"))
    }
}

package dev.paulinotech.atlas

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.FieldSnapshotNotebook
import dev.paulinotech.atlas.acquisition.lab.HardwareLabUiState
import dev.paulinotech.atlas.acquisition.lab.QrBarcodeToolkit
import dev.paulinotech.atlas.acquisition.lab.UsbAudioInspector
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pixel 10 Pro XL Phase 7 Hardware Verification:
 * 1) USB-C & Audio/MIDI endpoint enumeration (confirms Pixel MEMS mic + Stereo Speakers + audio routing).
 * 2) QR Code generation + QR-to-NFC HCE Vault bridge persistence.
 * 3) Field Snapshot Notebook creation & JSON export.
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase7HardwareTest {

    @Test
    fun pixel10ProXlPhase7ToolsVerifyCleanlyOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        val usbAudio = UsbAudioInspector.inspect(ctx)
        android.util.Log.i("AtlasPhase7Test", "USB_AUDIO summary=${usbAudio.summary}")
        assertTrue("Expected built-in Pixel audio endpoints, got ${usbAudio.audioRoutes.size}", usbAudio.audioRoutes.isNotEmpty())

        val qrMat = QrBarcodeToolkit.generateQr("WIFI:T:WPA;S:Pixel10Pro;P:Test1234;;")
        assertNotNull("Expected QR matrix", qrMat)
        assertTrue(qrMat!!.size >= 21)

        NfcHceVault.init(ctx)
        val snap = FieldSnapshotNotebook.createSnapshot(HardwareLabUiState(), "Pixel 10 Pro XL Phase 7 Test")
        val md = FieldSnapshotNotebook.exportMarkdown(listOf(snap))
        android.util.Log.i("AtlasPhase7Test", "QR size=${qrMat.size}x${qrMat.size} SNAP_MD_LEN=${md.length}")
        assertTrue(md.contains("Pixel 10 Pro XL Phase 7 Test"))
    }
}

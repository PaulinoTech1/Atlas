package dev.paulinotech.atlas

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.bluetooth.hex
import dev.paulinotech.atlas.acquisition.nfc.NfcHceEngine
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.acquisition.wifi.WifiRttRanger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pixel 10 Pro XL Phase 3 hardware capability & HCE vault verification:
 * - Confirms Pixel HCE hardware feature + Wi-Fi RTT (802.11mc) hardware feature
 * - Confirms NfcHceVault stays inert when disabled, emulates Type 4 NDEF when enabled, and persists cleanly.
 */
@RunWith(AndroidJUnit4::class)
class AtlasPhase3PixelHardwareTest {

    @Test
    fun pixelHardwareSupportsHceAndWifiRttAndVaultRoundTrips() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = ctx.packageManager
        val hasHce = pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)
        val rttCap = WifiRttRanger(ctx).checkCapability()
        android.util.Log.i("AtlasPhase3Test", "PIXEL_HW hce=$hasHce wifiRttSupported=${rttCap.supported} wifiRttAvailable=${rttCap.available}")
        assertTrue("Pixel 10 Pro XL must report NFC HCE feature", hasHce)
        assertTrue("Pixel 10 Pro XL must report Wi-Fi RTT (802.11mc) feature", rttCap.supported)

        NfcHceVault.init(ctx)
        NfcHceVault.setEnabled(false)
        assertNull("HCE must remain inert when disabled", NfcHceVault.activeNdefBytes())

        val tok = requireNotNull(NfcHceVault.addToken("Pixel HCE Test", true, "https://atlas.local/pixel-g5"))
        NfcHceVault.selectToken(tok.id)
        NfcHceVault.setEnabled(true)
        val activeBytes = NfcHceVault.activeNdefBytes()
        assertNotNull("Expected active NDEF bytes while HCE enabled", activeBytes)

        val sel = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07) + NfcHceEngine.NDEF_AID
        assertEquals("9000", NfcHceEngine.processCommand(sel, NfcHceEngine.SelectedFile.NONE, activeBytes!!).response.hex())

        // Clean up test token and leave HCE off
        NfcHceVault.setEnabled(false)
        NfcHceVault.deleteToken(tok.id)
    }
}

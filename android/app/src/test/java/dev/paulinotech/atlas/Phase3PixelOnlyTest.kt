package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.hex
import dev.paulinotech.atlas.acquisition.lab.GnssSkyplotMonitor
import dev.paulinotech.atlas.acquisition.nfc.NfcHceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3PixelOnlyTest {

    @Test
    fun hceType4NdefStateMachineRoundTripsUriAndRejectsPaymentAid() {
        val ndef = NfcHceEngine.buildUriNdefBytes("https://pixel.example/atlas")

        // 1. SELECT NFC Forum Type 4 NDEF App (D2760000850101)
        val selApp = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07) + NfcHceEngine.NDEF_AID
        val r1 = NfcHceEngine.processCommand(selApp, NfcHceEngine.SelectedFile.NONE, ndef)
        assertEquals("9000", r1.response.hex())

        // 2. SELECT CC File (E103) + READ BINARY CC (15 bytes)
        val selCc = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x03)
        val r2 = NfcHceEngine.processCommand(selCc, r1.nextFile, ndef)
        assertEquals(NfcHceEngine.SelectedFile.CC, r2.nextFile)
        val readCc = byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00, 0x0F)
        val r3 = NfcHceEngine.processCommand(readCc, r2.nextFile, ndef)
        assertTrue(r3.response.hex().endsWith("9000"))
        assertEquals(17, r3.response.size) // 15B CC + 2B SW

        // 3. SELECT NDEF File (E104) + READ BINARY NLEN (2B) + NDEF payload
        val selNdef = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x04)
        val r4 = NfcHceEngine.processCommand(selNdef, r3.nextFile, ndef)
        assertEquals(NfcHceEngine.SelectedFile.NDEF, r4.nextFile)
        val readNdef = byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00, 0x40)
        val r5 = NfcHceEngine.processCommand(readNdef, r4.nextFile, ndef)
        assertTrue(r5.response.hex().endsWith("9000"))
        val payloadLen = ((r5.response[0].toInt() and 0xFF) shl 8) or (r5.response[1].toInt() and 0xFF)
        assertEquals(ndef.size, payloadLen)
        val bodyStr = r5.response.copyOfRange(2, 2 + payloadLen).toString(Charsets.UTF_8)
        assertTrue("Expected URI body in emulated NDEF, got $bodyStr", bodyStr.contains("pixel.example/atlas"))

        // 4. Atlas custom diagnostic AID returns ATLAS-G5-HCE + 9000
        val selAtlas = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07) + NfcHceEngine.ATLAS_TEST_AID
        val rAtlas = NfcHceEngine.processCommand(selAtlas, NfcHceEngine.SelectedFile.NONE, ndef)
        assertTrue(rAtlas.response.toString(Charsets.US_ASCII).startsWith("ATLAS-G5-HCE"))

        // 5. Payment / PPSE AID MUST be rejected (6A82)
        val ppse = "325041592E5359532E4444463031".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val selPpse = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, ppse.size.toByte()) + ppse
        val rPpse = NfcHceEngine.processCommand(selPpse, NfcHceEngine.SelectedFile.NONE, ndef)
        assertEquals("6A82", rPpse.response.hex())
    }

    @Test
    fun gnssBandClassifierDistinguishesL1AndL5() {
        assertEquals("L5 / E5a", GnssSkyplotMonitor.classifyBand(1176.45f))
        assertEquals("L1 / E1", GnssSkyplotMonitor.classifyBand(1575.42f))
    }
}

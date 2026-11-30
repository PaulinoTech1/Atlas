package dev.paulinotech.atlas.acquisition.nfc

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.os.SystemClock
import dev.paulinotech.atlas.acquisition.bluetooth.hex
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog

/**
 * Stock Android Host Card Emulation (HCE) service for NFC Forum Type 4 NDEF tokens & Atlas Diagnostic AID.
 * Registered under category="other" and requireDeviceUnlock="true" so it never conflicts with Google Wallet
 * and never responds while the Pixel is locked. Enforces APDU size caps & burst rate limiting against reader DoS.
 */
class AtlasHceService : HostApduService() {
    private var selectedFile = NfcHceEngine.SelectedFile.NONE
    private var windowStartMs = 0L
    private var windowCount = 0

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        val cmd = commandApdu ?: return NfcHceEngine.SW_WRONG_P1P2
        if (cmd.size > MAX_APDU_BYTES) {
            AtlasSecurityAuditLog.record("HCE_OVERSIZE_APDU", "Rejected ${cmd.size}B APDU (> $MAX_APDU_BYTES B cap)")
            return NfcHceEngine.SW_WRONG_P1P2
        }
        val now = SystemClock.elapsedRealtime()
        if (now - windowStartMs >= 1_000L) {
            windowStartMs = now
            windowCount = 1
        } else if (++windowCount > MAX_APDUS_PER_SEC) {
            if (windowCount == MAX_APDUS_PER_SEC + 1) {
                AtlasSecurityAuditLog.record("HCE_RATE_LIMITED", "Throttled NFC reader burst (> $MAX_APDUS_PER_SEC APDU/s)")
            }
            return NfcHceEngine.SW_WRONG_P1P2
        }
        NfcHceVault.init(applicationContext)
        val ndefBytes = NfcHceVault.activeNdefBytes()
        if (ndefBytes == null) {
            selectedFile = NfcHceEngine.SelectedFile.NONE
            return NfcHceEngine.SW_NOT_FOUND
        }
        val res = NfcHceEngine.processCommand(cmd, selectedFile, ndefBytes)
        selectedFile = res.nextFile
        NfcHceVault.recordApdu(cmd.hex(), res.response.hex(), res.note)
        return res.response
    }

    override fun onDeactivated(reason: Int) {
        selectedFile = NfcHceEngine.SelectedFile.NONE
    }

    companion object {
        const val MAX_APDU_BYTES = 261
        const val MAX_APDUS_PER_SEC = 60
    }
}

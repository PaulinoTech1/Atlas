package dev.paulinotech.atlas

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.BlueTeamOfflineAuditor
import dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BlueTeamHardwareTest {

    @Test
    fun pixelBlueTeamDefenseAuditorsRunCleanlyOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        // 1. Local Pixel Security Posture Audit
        val posture = BlueTeamOfflineAuditor.auditDevicePosture(ctx)
        assertTrue("Posture should produce multiple checks", posture.findings.size >= 5)
        Log.i("AtlasBlueTeamHW", "POSTURE=${posture.summary}")

        // 2. Passive TLS / X.509 Handshake Audit
        val tls = BlueTeamSecurityEngine.auditTls("example.com")
        assertNotNull("TLS protocol should negotiate", tls.protocol)
        assertNotNull("TLS grade should compute", tls.grade)
        Log.i("AtlasBlueTeamHW", "TLS=host=${tls.host}, proto=${tls.protocol}, cipher=${tls.cipherSuite}, key=${tls.keyAlgorithm}, daysLeft=${tls.daysRemaining}, grade=${tls.grade} (${tls.score})")

        // 3. Read-only HTTP OWASP Header Audit
        val http = BlueTeamSecurityEngine.auditHttpHeaders("https://example.com")
        assertNotNull("HTTP status code expected", http.statusCode)
        assertNotNull("HTTP grade expected", http.grade)
        Log.i("AtlasBlueTeamHW", "HTTP=url=${http.finalUrl}, code=${http.statusCode}, grade=${http.grade} (${http.score}), findings=${http.findings.size}")

        // 4. DNS-over-HTTPS Hygiene Audit (SPF/DMARC/CAA/DNSSEC)
        val dns = BlueTeamSecurityEngine.auditDnsHygiene("cloudflare.com")
        assertNotNull("DNS grade expected", dns.grade)
        assertTrue("Expected A records for cloudflare.com", dns.aRecords.isNotEmpty())
        Log.i("AtlasBlueTeamHW", "DNS=domain=${dns.domain}, resolver=${dns.resolverUsed}, dnssec=${dns.dnssecValidated}, spf=${dns.spfRecord != null}, dmarc=${dns.dmarcRecord != null}, caa=${dns.caaRecords.size}, grade=${dns.grade} (${dns.score})")
    }
}

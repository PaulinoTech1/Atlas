package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.bluetooth.Advertisement
import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.bluetooth.BleObservation
import dev.paulinotech.atlas.acquisition.bluetooth.ManufacturerData
import dev.paulinotech.atlas.acquisition.lab.AuditSeverity
import dev.paulinotech.atlas.acquisition.lab.BlueTeamOfflineAuditor
import dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine
import dev.paulinotech.atlas.acquisition.lab.RfDefenseAuditor
import dev.paulinotech.atlas.acquisition.wifi.WifiDelivery
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class BlueTeamAuditTest {

    @Test
    fun tlsGraderScoresModernTls13HighAndFlagsDeprecatedOrExpired() {
        val (goodScore, goodGrade, goodFindings) = BlueTeamSecurityEngine.gradeTls(
            protocol = "TLSv1.3",
            cipher = "TLS_AES_256_GCM_SHA384",
            daysRemaining = 80,
            keyAlgorithm = "ECDSA 256-bit",
            keyBits = 256,
            sigAlg = "SHA256withECDSA",
            chainDepth = 3
        )
        assertEquals(100, goodScore)
        assertEquals("A+", goodGrade)
        assertTrue(goodFindings.all { it.severity == AuditSeverity.PASS })

        val (badScore, badGrade, badFindings) = BlueTeamSecurityEngine.gradeTls(
            protocol = "TLSv1.0",
            cipher = "TLS_RSA_WITH_AES_128_CBC_SHA",
            daysRemaining = -5,
            keyAlgorithm = "RSA 1024-bit",
            keyBits = 1024,
            sigAlg = "SHA1withRSA",
            chainDepth = 1
        )
        assertTrue("Expected low score, got $badScore", badScore < 40)
        assertEquals("F", badGrade)
        assertTrue(badFindings.any { it.severity == AuditSeverity.WARNING && it.title.contains("EXPIRED") })
        assertTrue(badFindings.any { it.severity == AuditSeverity.WARNING && it.title.contains("Deprecated") })
    }

    @Test
    fun httpOwaspGraderRewardsHardenedHeadersAndFlagsMissingDefenses() {
        val hardened = BlueTeamSecurityEngine.gradeHttpHeaders(
            finalUrl = "https://secure.example",
            statusCode = 200,
            headersLower = mapOf(
                "strict-transport-security" to listOf("max-age=31536000; includeSubDomains"),
                "content-security-policy" to listOf("default-src 'self'; frame-ancestors 'none'"),
                "x-content-type-options" to listOf("nosniff"),
                "referrer-policy" to listOf("strict-origin-when-cross-origin"),
                "permissions-policy" to listOf("geolocation=(), camera=()"),
                "set-cookie" to listOf("sid=abc; Secure; HttpOnly; SameSite=Strict")
            )
        )
        assertEquals("A+", hardened.grade)
        assertEquals(100, hardened.score)

        val weak = BlueTeamSecurityEngine.gradeHttpHeaders(
            finalUrl = "http://legacy.example",
            statusCode = 200,
            headersLower = mapOf(
                "x-powered-by" to listOf("PHP/5.6"),
                "set-cookie" to listOf("sid=plain")
            )
        )
        assertTrue("Expected low score for unhardened HTTP, got ${weak.score}", (weak.score ?: 100) < 40)
        assertTrue(weak.findings.any { it.title.contains("Missing HSTS") })
        assertTrue(weak.findings.any { it.title.contains("Missing Content-Security-Policy") })
        assertTrue(weak.findings.any { it.title.contains("Cookie Hygiene") })
    }

    @Test
    fun dnsHygieneGraderDetectsStrictPolicyVsMissingSpfDmarc() {
        val strict = BlueTeamSecurityEngine.gradeDnsHygiene(
            domain = "example.com", resolverUsed = "Cloudflare DoH", dnssecValidated = true,
            aRecords = listOf("93.184.216.34"), aaaaRecords = listOf("2606:2800::1"),
            mxRecords = listOf("10 mail.example.com."), nsRecords = listOf("ns1.example.com."),
            spfRecord = "v=spf1 include:_spf.example.com -all",
            dmarcRecord = "v=DMARC1; p=reject; rua=mailto:dmarc@example.com",
            caaRecords = listOf("0 issue \"letsencrypt.org\"")
        )
        assertEquals("A+", strict.grade)
        assertEquals(100, strict.score)

        val exposed = BlueTeamSecurityEngine.gradeDnsHygiene(
            domain = "spoofable.test", resolverUsed = "Cloudflare DoH", dnssecValidated = false,
            aRecords = listOf("1.2.3.4"), aaaaRecords = emptyList(),
            mxRecords = emptyList(), nsRecords = emptyList(),
            spfRecord = "v=spf1 +all", dmarcRecord = null, caaRecords = emptyList()
        )
        assertTrue((exposed.score ?: 100) <= 45)
        assertTrue(exposed.findings.any { it.title.contains("Permissive SPF") })
        assertTrue(exposed.findings.any { it.title.contains("Missing DMARC") })
    }

    @Test
    fun offlineJwtAuditorFlagsAlgNoneExpiredAndLeakedSecrets() {
        fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        val badJwt = "${b64("""{"alg":"none","typ":"JWT"}""")}.${b64("""{"sub":"u1","password":"123","exp":1600000000}""")}."
        val res = BlueTeamOfflineAuditor.inspectJwt(badJwt, nowEpochSec = 1_750_000_000L)
        assertTrue(res.validFormat)
        assertTrue(res.findings.any { it.severity == AuditSeverity.WARNING && it.title.contains("alg=none") })
        assertTrue(res.findings.any { it.severity == AuditSeverity.WARNING && it.title.contains("EXPIRED") })
        assertTrue(res.findings.any { it.severity == AuditSeverity.WARNING && it.title.contains("Sensitive Key") })
    }

    @Test
    fun passwordEntropyDifferentiatesWeakVsPassphraseGrade() {
        val weak = BlueTeamOfflineAuditor.analyzePasswordStrength("password123")
        val strong = BlueTeamOfflineAuditor.analyzePasswordStrength("T!ger-749-Orbit#Quartz-88")
        assertTrue("Expected weak effective bits < 32, got ${weak.effectiveBits}", weak.effectiveBits < 32.0)
        assertTrue("Expected strong effective bits > 90, got ${strong.effectiveBits}", strong.effectiveBits > 90.0)
        assertTrue(strong.strengthTier.contains("Passphrase-Grade") || strong.strengthTier.contains("Very Strong"))
    }

    @Test
    fun wifiDefenseDetectsEvilTwinOpenCloneAndWeakWep() {
        val wpa3 = WifiObservation("1", "CorpNet", "AA:BB:CC:11:22:33", -55, 5180, 36, "80 MHz", null, null, "[WPA2-PSK-CCMP][SAE-CCMP][ESS]", 1000, 1000, 900, 0, WifiDelivery.UPDATED_BROADCAST)
        val openClone = wpa3.copy(eventId = "2", bssid = "DE:AD:BE:EF:00:01", capabilities = "[ESS]")
        val wep = wpa3.copy(eventId = "3", ssid = "OldPrinter", bssid = "11:22:33:44:55:66", capabilities = "[WEP][ESS]")

        val report = RfDefenseAuditor.auditWifi(listOf(wpa3, openClone, wep))
        assertEquals(1, report.wpa3Count)
        assertEquals(1, report.openCount)
        assertEquals(1, report.legacyWeakCount)
        assertTrue(report.findings.any { it.severity == AuditSeverity.WARNING && it.title.contains("Evil-Twin") })
        assertTrue(report.findings.any { it.severity == AuditSeverity.WARNING && it.title.contains("WEP") })
    }

    @Test
    fun bleDefenseDetectsFindMyTrackerAndMacPrivacyBit() {
        assertTrue(RfDefenseAuditor.isRandomizedMac("F2:11:22:33:44:55"))
        assertFalse(RfDefenseAuditor.isRandomizedMac("00:1A:7D:DA:71:13"))

        val airTagObs = BleObservation(
            eventId = "e1", address = "F2:AA:BB:CC:DD:EE", observedAtMillis = 1000,
            receivedElapsedNanos = 1000, sourceElapsedNanos = 1000, rssiDbm = -58, connectable = false,
            advertisement = Advertisement(manufacturerData = listOf(ManufacturerData(0x004C, "121900112233")))
        )
        val staticIoT = BleObservation(
            eventId = "e2", address = "00:1A:7D:DA:71:13", observedAtMillis = 1000,
            receivedElapsedNanos = 1000, sourceElapsedNanos = 1000, rssiDbm = -62, connectable = true,
            advertisement = Advertisement(name = "SmartLock")
        )
        val report = RfDefenseAuditor.auditBle(listOf(
            BleDeviceHistory(airTagObs, 100, 8),
            BleDeviceHistory(staticIoT, 100, 12)
        ))
        assertEquals(1, report.randomizedMacCount)
        assertEquals(1, report.publicStaticMacCount)
        assertTrue(report.trackerCandidates.any { it.label.contains("FindMy") })
        assertTrue(report.trackerCandidates.any { it.label == "SmartLock" })
    }
}

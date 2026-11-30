package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.ArduinoUnoProtocol
import dev.paulinotech.atlas.acquisition.lab.AuditSeverity
import dev.paulinotech.atlas.acquisition.lab.BlueTeamOfflineAuditor
import dev.paulinotech.atlas.acquisition.lab.BlueTeamSecurityEngine
import dev.paulinotech.atlas.acquisition.lab.FieldSnapshot
import dev.paulinotech.atlas.acquisition.lab.FieldSnapshotNotebook
import dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine
import dev.paulinotech.atlas.acquisition.nfc.NfcHceEngine
import dev.paulinotech.atlas.security.AtlasRuntimeDefense
import dev.paulinotech.atlas.security.AtlasSecurityAuditLog
import dev.paulinotech.atlas.security.AtlasSecurityGuards
import dev.paulinotech.atlas.security.BiometricSessionClock
import dev.paulinotech.atlas.security.TitanFileEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

/**
 * Automated OWASP MASVS v2.1 Security & Maintainability Regression Suite for Atlas.
 *
 * Runs on every `:app:testDebugUnitTest` invocation to guarantee Atlas introduces ZERO
 * security regressions to the host Pixel 10 Pro XL across:
 *   - MASVS-STORAGE  (backup exclusion, sensitive clipboard, volatile secret inputs, no hardcoded secrets)
 *   - MASVS-CRYPTO   (no ECB/MD5/weak PRNG, AES-256-GCM + StrongBox hygiene)
 *   - MASVS-NETWORK  (no TrustManager/HostnameVerifier bypass, cleartext blocked, bounded reads, CRLF & scheme guards)
 *   - MASVS-PLATFORM (no WebView/exec, explicit mutable PendingIntents, HCE Wallet isolation, minimal attack surface)
 *   - MASVS-CODE     (adversarial fuzzing of NFC APDU, Arduino serial, JWT, URL, and maintainability invariants)
 */
class OwaspMasvsSecurityAuditTest {

    private fun appMainDir(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main from ${File(".").absolutePath}")
    }

    private fun allSourceFiles(): List<File> =
        File(appMainDir(), "java").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .toList()

    // =========================================================================
    // PART 1: OWASP MASVS STATIC APPLICATION SECURITY TESTING (SAST INVARIANTS)
    // =========================================================================

    @Test
    fun masvsStorage_manifestAndBackupRulesBlockCloudAndDeviceExtraction() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue("Manifest must set allowBackup=false", manifest.contains("""android:allowBackup="false""""))
        assertTrue("Manifest must set usesCleartextTraffic=false", manifest.contains("""android:usesCleartextTraffic="false""""))

        val extractionRules = File(appMainDir(), "res/xml/data_extraction_rules.xml").readText()
        listOf("root", "file", "database", "sharedpref", "external").forEach { domain ->
            assertTrue("data_extraction_rules.xml must exclude $domain", extractionRules.contains("""<exclude domain="$domain" path="." />"""))
        }

        val backupRules = File(appMainDir(), "res/xml/backup_rules.xml").readText()
        listOf("root", "file", "database", "sharedpref", "external").forEach { domain ->
            assertTrue("backup_rules.xml must exclude $domain", backupRules.contains("""<exclude domain="$domain" path="." />"""))
        }
    }

    @Test
    fun masvsStorage_noHardcodedPrivateKeysOrWorldReadableStorage() {
        val forbidden = listOf(
            Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
            Regex("""MODE_WORLD_READABLE|MODE_WORLD_WRITEABLE"""),
            Regex("""AIza[0-9A-Za-z\-_]{35}"""), // Google API key pattern
            Regex("""AKIA[0-9A-Z]{16}""")         // AWS access key pattern
        )
        allSourceFiles().forEach { f ->
            val text = f.readText()
            forbidden.forEach { rx ->
                assertFalse("Forbidden secret/storage pattern ${rx.pattern} found in ${f.name}", rx.containsMatchIn(text))
            }
        }
    }

    @Test
    fun masvsStorage_sensitiveSecretsNeverUseRememberSaveableAndMaskClipboard() {
        val labScreen = File(appMainDir(), "java/dev/paulinotech/atlas/ui/LabScreen.kt").readText()
        assertFalse("vaultSecret must use volatile remember{}, NOT rememberSaveable", labScreen.contains("var vaultSecret by rememberSaveable"))
        assertFalse("totpSecret must use volatile remember{}, NOT rememberSaveable", labScreen.contains("var totpSecret by rememberSaveable"))
        assertTrue("Titan copy helper must mark clipboard EXTRA_IS_SENSITIVE", labScreen.contains("copyToClipboard(ctx, label, text, sensitive = true)"))

        val unoCard = File(appMainDir(), "java/dev/paulinotech/atlas/ui/ArduinoUnoCard.kt").readText()
        assertFalse("eepromInput must use volatile remember{}, NOT rememberSaveable", unoCard.contains("var eepromInput by rememberSaveable"))

        val guards = File(appMainDir(), "java/dev/paulinotech/atlas/security/AtlasSecurityGuards.kt").readText()
        assertTrue("AtlasSecurityGuards must set ClipDescription.EXTRA_IS_SENSITIVE", guards.contains("ClipDescription.EXTRA_IS_SENSITIVE"))
    }

    @Test
    fun masvsCrypto_noInsecureCiphersWeakHashesOrInsecurePrng() {
        val forbidden = listOf(
            Regex("""Cipher\.getInstance\(\s*"[^"]*ECB"""),
            Regex("""Cipher\.getInstance\(\s*"DES"""),
            Regex("""Cipher\.getInstance\(\s*"RC4"""),
            Regex("""MessageDigest\.getInstance\(\s*"MD5""""),
            Regex("""MessageDigest\.getInstance\(\s*"SHA-?1""""),
            Regex("""import\s+java\.util\.Random\b""")
        )
        allSourceFiles().forEach { f ->
            val text = f.readText()
            forbidden.forEach { rx ->
                assertFalse("Insecure crypto pattern ${rx.pattern} found in ${f.name}", rx.containsMatchIn(text))
            }
        }
    }

    @Test
    fun masvsNetwork_zeroTlsTrustBypassOrUnboundedNetworkStreamReads() {
        val forbidden = listOf(
            Regex("""implements\s+X509TrustManager|:\s*X509TrustManager"""),
            Regex("""HostnameVerifier\s*\{[^}]*true"""),
            Regex("""ALLOW_ALL_HOSTNAME_VERIFIER"""),
            Regex("""conn\.inputStream\)\)\.use\s*\{\s*it\.readText\(\)""")
        )
        allSourceFiles().forEach { f ->
            val text = f.readText()
            forbidden.forEach { rx ->
                assertFalse("Unsafe network pattern ${rx.pattern} found in ${f.name}", rx.containsMatchIn(text))
            }
        }
    }

    @Test
    fun masvsPlatform_noWebViewShellExecOrRawSqlInjection() {
        val forbidden = listOf(
            Regex("""\bWebView\b"""),
            Regex("""addJavascriptInterface"""),
            Regex("""Runtime\.getRuntime\(\)\.exec"""),
            Regex("""\bProcessBuilder\b"""),
            Regex("""\brawQuery\s*\(|\bexecSQL\s*\(""")
        )
        allSourceFiles().forEach { f ->
            val text = f.readText()
            forbidden.forEach { rx ->
                assertFalse("High-risk platform sink ${rx.pattern} found in ${f.name}", rx.containsMatchIn(text))
            }
        }
    }

    @Test
    fun masvsPlatform_zeroBackgroundPersistencePermissionsAndWalletSafeHce() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android.permission.WAKE_LOCK" tools:node="remove""""))
        assertTrue(manifest.contains("""android.permission.RECEIVE_BOOT_COMPLETED" tools:node="remove""""))
        assertTrue(manifest.contains("""android.permission.FOREGROUND_SERVICE" tools:node="remove""""))
        assertTrue("AtlasHceService must enforce BIND_NFC_SERVICE", manifest.contains("""android:permission="android.permission.BIND_NFC_SERVICE""""))

        val hceXml = File(appMainDir(), "res/xml/atlas_hce_aid_list.xml").readText()
        assertTrue("HCE must be category=other only", hceXml.contains("""android:category="other""""))
        assertFalse("HCE must never claim payment category", hceXml.contains("""android:category="payment""""))
        // Strictly exclude Visa, Mastercard, Amex, PPSE/PSE payment AIDs
        listOf("A000000003", "A000000004", "A000000025", "32504159", "31504159").forEach { emvAid ->
            assertFalse("Payment/EMV AID $emvAid must never appear in HCE config", hceXml.contains(emvAid, ignoreCase = true))
        }
    }

    @Test
    fun masvsPlatform_mutablePendingIntentsAreExplicitlyPackageScoped() {
        allSourceFiles().forEach { f ->
            val text = f.readText()
            if (text.contains("FLAG_MUTABLE")) {
                assertTrue(
                    "Android 14+ security: ${f.name} uses FLAG_MUTABLE and MUST set explicit .setPackage(app.packageName)",
                    text.contains(".setPackage(")
                )
            }
        }
    }

    @Test
    fun masvsCode_zeroSensitiveDataLoggedToLogcat() {
        val sensitiveLog = Regex("""Log\.[divwe]\([^)]*(secret|password|totp|plaintext|privateKey|vault|cipher|token)""", RegexOption.IGNORE_CASE)
        allSourceFiles().forEach { f ->
            val text = f.readText()
            assertFalse("Potential sensitive data logged in ${f.name}", sensitiveLog.containsMatchIn(text))
        }
    }

    // =========================================================================
    // PART 2: DYNAMIC ADVERSARIAL & FUZZ SECURITY TESTS
    // =========================================================================

    @Test
    fun securityGuards_blockNonHttpSchemesAndCrlfRequestSplitting() {
        val maliciousUrls = listOf(
            "file:///etc/passwd",
            "jar:file:///data/app.apk!/META-INF/MANIFEST.MF",
            "javascript:alert(1)",
            "ftp://192.168.1.1/file",
            "https://example.com/\r\nX-Injected: evil",
            "https://example.com/\nHost: evil.com",
            "https://example.com/\u0000nullbyte",
            "",
            "https://" + "a".repeat(2500) + ".com"
        )
        maliciousUrls.forEach { bad ->
            assertNull("Must reject unsafe URL: $bad", AtlasSecurityGuards.validateHttpUrl(bad))
        }
        assertNotNull(AtlasSecurityGuards.validateHttpUrl("https://example.com/status?ok=1"))
        assertNotNull(AtlasSecurityGuards.validateHttpUrl("http://192.168.1.1:8080/health"))
        assertEquals("clean-header", AtlasSecurityGuards.sanitizeHttpToken("clean-\r\nheader\u0000"))
    }

    @Test
    fun securityGuards_boundedStreamPreventsOomDosOnHugePayload() {
        val hugeBytes = ByteArray(1024 * 1024) { 'A'.code.toByte() } // 1 MiB attack stream
        val read = AtlasSecurityGuards.readBoundedUtf8(ByteArrayInputStream(hugeBytes), maxBytes = 16 * 1024)
        assertEquals("Must truncate strictly at 16 KiB cap", 16 * 1024, read.length)
    }

    @Test
    fun blueTeamEngine_rejectsMaliciousUrlsAndFlagsTlsHostnameMismatch() {
        val badHttp = BlueTeamSecurityEngine.auditHttpHeaders("file:///etc/hosts")
        assertNotNull("auditHttpHeaders must reject file://", badHttp.error)

        val badWaterfall = NetOpsNetworkEngine.probeHttpWaterfall("https://example.com/\r\nX-Evil: 1")
        assertNotNull("probeHttpWaterfall must reject CRLF injection", badWaterfall.error)

        val (score, _, findings) = BlueTeamSecurityEngine.gradeTls(
            protocol = "TLSv1.3",
            cipher = "TLS_AES_256_GCM_SHA384",
            daysRemaining = 90,
            keyAlgorithm = "ECDSA 256-bit",
            keyBits = 256,
            sigAlg = "SHA256withECDSA",
            chainDepth = 2,
            hostnameMatches = false
        )
        assertTrue("Hostname mismatch must heavily penalize TLS score (got $score)", score <= 60)
        assertTrue(findings.any { it.severity == AuditSeverity.WARNING && it.title.contains("Hostname Mismatch") })
    }

    @Test
    fun nfcHceEngine_rejectsPaymentEmvAidsAndSurvivesMalformedApduFuzzing() {
        val sampleNdef = NfcHceEngine.buildTextNdefBytes("Atlas Test")
        // 2PAY.SYS.DDF01 (Google Wallet / EMV PPSE) must ALWAYS return 6A82 (Not Found)
        val ppseSelect = byteArrayOf(
            0x00, 0xA4.toByte(), 0x04, 0x00, 0x0E,
            0x32, 0x50, 0x41, 0x59, 0x2E, 0x53, 0x59, 0x53, 0x2E, 0x44, 0x44, 0x46, 0x30, 0x31
        )
        val resPpse = NfcHceEngine.processCommand(ppseSelect, NfcHceEngine.SelectedFile.NONE, sampleNdef)
        assertTrue("EMV PPSE must be rejected with 6A82", resPpse.response.contentEquals(NfcHceEngine.SW_NOT_FOUND))

        // Fuzz malformed, truncated, oversized offset, and unknown INS APDUs — must NEVER throw!
        val fuzzCases = listOf(
            byteArrayOf(),
            byteArrayOf(0x00, 0xA4.toByte()),
            byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x7F), // Lc=127 but 0 payload bytes
            byteArrayOf(0x00, 0xB0.toByte(), 0x7F, 0xFF.toByte(), 0xFF.toByte()), // Huge offset
            byteArrayOf(0x80.toByte(), 0xDE.toByte(), 0x00, 0x00, 0x00) // Unsupported INS
        )
        fuzzCases.forEach { apdu ->
            val r = NfcHceEngine.processCommand(apdu, NfcHceEngine.SelectedFile.NDEF, sampleNdef)
            assertTrue("APDU response must always contain 2-byte status word", r.response.size >= 2)
        }
    }

    @Test
    fun arduinoAndJwtParsers_surviveMalformedAdversarialInputsWithoutThrowing() {
        val junkLines = listOf("", "TSCOPE ch=0 hex=ZZZZ", "LOGIC hex=1", "CABLE ", "BAUD pin=D2", "SPIID ", "EEREAD ", "INFO ???")
        junkLines.forEach { line ->
            ArduinoUnoProtocol.parseInfo(line)
            ArduinoUnoProtocol.parseAdc(line)
            ArduinoUnoProtocol.parseTurboScopeWithFft(line)
            ArduinoUnoProtocol.parseLogic(line)
            ArduinoUnoProtocol.parseCable(line)
            ArduinoUnoProtocol.parseBaud(line)
            ArduinoUnoProtocol.parseSpiId(line)
            ArduinoUnoProtocol.parseEeRead(line)
        }

        val badJwts = listOf("", "not.a.jwt", "!!!.@@@.###", "a.b.c.d", "eyJ.eyJ.")
        badJwts.forEach { bad ->
            val res = BlueTeamOfflineAuditor.inspectJwt(bad)
            assertFalse("Malformed JWT '$bad' must not validate", res.validFormat)
        }
    }

    // =========================================================================
    // PART 3: MAINTAINABILITY & ARCHITECTURAL HYGIENE INVARIANTS
    // =========================================================================

    @Test
    fun maintainability_everyTpuModelAssetExistsAndMatchesExpectedPair() {
        val tpuDir = File(appMainDir(), "assets/tpu")
        val required = listOf(
            "atlas_rf_brain_g5.tflite", "atlas_rf_brain_cpu.tflite",
            "atlas_audio_g5.tflite", "atlas_audio_cpu.tflite",
            "atlas_vib_g5.tflite", "atlas_vib_cpu.tflite",
            "atlas_wireless_tpu_g5.tflite", "atlas_wireless_tpu_cpu.tflite",
            "atlas_env_fusion_g5.tflite", "atlas_env_fusion_cpu.tflite",
            "atlas_netops_tpu_g5.tflite", "atlas_netops_tpu_cpu.tflite"
        )
        required.forEach { name ->
            val f = File(tpuDir, name)
            assertTrue("Missing TPU/CPU model asset: $name", f.isFile && f.length() > 16 * 1024L)
        }
    }

    @Test
    fun maintainability_mainActivityStopsAllRadiosAndUnloadsTpusOnStop() {
        val main = File(appMainDir(), "java/dev/paulinotech/atlas/MainActivity.kt").readText()
        val onStopBody = main.substringAfter("override fun onStop()")
        listOf(
            "bluetooth.stopAll()",
            "wifiSurvey.stop(",
            "cellular.stop(",
            "nfc.stop(",
            "NfcHceVault.setEnabled(false)",
            "rfBrain.release(",
            "hardwareLab.stopAll()"
        ).forEach { cleanupCall ->
            assertTrue("MainActivity.onStop() must clean up $cleanupCall", onStopBody.contains(cleanupCall))
        }
    }

    // =========================================================================
    // PART 4: OWASP MASVS L2 DEEP HARDENING INVARIANTS (PHASES 1–6)
    // =========================================================================

    @Test
    fun masvsL2_networkSecurityConfigEnforcesSystemCasAndBlocksCleartext() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue(
            "Manifest must reference network_security_config",
            manifest.contains("""android:networkSecurityConfig="@xml/network_security_config"""")
        )
        val nsc = File(appMainDir(), "res/xml/network_security_config.xml").readText()
        assertTrue("network_security_config must block cleartext", nsc.contains("""cleartextTrafficPermitted="false""""))
        assertTrue("network_security_config must trust system CAs", nsc.contains("""src="system""""))
        assertFalse("network_security_config must NOT trust user-installed MITM CAs", nsc.contains("""src="user""""))
    }

    @Test
    fun masvsL2_redirectBoundarySsrfBlocksPublicToPrivateHops() {
        assertFalse(
            "Public -> loopback redirect must be blocked",
            AtlasSecurityGuards.isSafeRedirectTarget("example.com", URI("http://127.0.0.1/admin"))
        )
        assertFalse(
            "Public -> cloud metadata 169.254.169.254 redirect must be blocked",
            AtlasSecurityGuards.isSafeRedirectTarget("example.com", URI("http://169.254.169.254/latest/meta-data/"))
        )
        assertFalse(
            "Public -> RFC1918 LAN redirect must be blocked",
            AtlasSecurityGuards.isSafeRedirectTarget("example.com", URI("http://192.168.1.1/"))
        )
        assertFalse(
            "Public -> IPv6 loopback redirect must be blocked",
            AtlasSecurityGuards.isSafeRedirectTarget("example.com", URI("http://[::1]:8080/"))
        )
        assertTrue(
            "Public -> public redirect must be allowed",
            AtlasSecurityGuards.isSafeRedirectTarget("example.com", URI("https://www.example.com/login"))
        )
        assertTrue(
            "Direct local LAN audit redirecting within LAN must remain usable",
            AtlasSecurityGuards.isSafeRedirectTarget("192.168.1.1", URI("https://192.168.1.1/status"))
        )
    }

    @Test
    fun masvsL2_biometricSessionClockEnforcesSixtySecondMonotonicTtlAndManualLock() {
        val clock = BiometricSessionClock()
        assertEquals(60_000L, clock.ttlMillis)
        assertFalse(clock.isUnlocked(10_000L))

        clock.markUnlocked(10_000L)
        assertTrue(clock.isUnlocked(10_000L + 30_000L))
        assertTrue(clock.isUnlocked(10_000L + clock.ttlMillis - 1L))
        assertFalse("Must auto-expire at exact 60-second boundary", clock.isUnlocked(10_000L + clock.ttlMillis))

        clock.markUnlocked(50_000L)
        assertTrue(clock.isUnlocked(60_000L))
        clock.lock()
        assertFalse("Manual lock must clear session immediately", clock.isUnlocked(60_001L))
    }

    @Test
    fun masvsL2_titanFileEnvelopeEncryptsRoundTripAndRejectsTampering() {
        val kg = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = kg.generateKey()
        val secretPayload = "atlas_field_notebook_top_secret\t37.42200, -122.08400"
        val envelope = TitanFileEnvelope.encryptWithKey(key, secretPayload)
        assertTrue(envelope.startsWith(TitanFileEnvelope.MAGIC_PREFIX))
        assertFalse("Plaintext must never appear in ciphertext envelope", envelope.contains("37.42200"))
        assertEquals(secretPayload, TitanFileEnvelope.decryptWithKey(key, envelope))

        // Flip a character in the ciphertext to verify GCM tag authentication rejects tampering
        val tampered = envelope.dropLast(2) + (if (envelope.last() == 'A') "BB" else "AA")
        var rejected = false
        try {
            TitanFileEnvelope.decryptWithKey(key, tampered)
        } catch (_: AEADBadTagException) {
            rejected = true
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue("Tampered ATLS1 ciphertext must be rejected", rejected)
    }

    @Test
    fun masvsL2_serialSanitizerStripsAnsiEscapesAndBoundsLineLength() {
        val evil = "\u001B[31mINFO fw=2.0\u001B[0m\u0007\u0000 vcc_mv=5000"
        assertEquals("INFO fw=2.0 vcc_mv=5000", AtlasSecurityGuards.sanitizeSerialLine(evil))
        val oversized = "A".repeat(4000)
        assertEquals(1024, AtlasSecurityGuards.sanitizeSerialLine(oversized).length)
    }

    @Test
    fun masvsL2_mainActivityHardensRecentsAndUsesFragmentActivityForBiometrics() {
        val main = File(appMainDir(), "java/dev/paulinotech/atlas/MainActivity.kt").readText()
        assertTrue("MainActivity must extend FragmentActivity for BiometricPrompt", main.contains("class MainActivity : FragmentActivity()"))
        assertTrue("MainActivity must disable Recents screenshots on API 33+", main.contains("setRecentsScreenshotEnabled(false)"))
    }

    @Test
    fun masvsL2_fieldNotebookRedactsGpsByDefaultAndAllowsExplicitOptIn() {
        val snap = FieldSnapshot(
            id = 1L,
            timestampLabel = "2026-11-27 12:00:00",
            note = "Roof Check",
            summary = "Roof Check",
            thermalLine = "IMU 32C",
            rfNetLine = "Wi-Fi 6E | GNSS 18/24 fix (37.42201, -122.08409)",
            sensorLine = "EMF 45.2 uT"
        )
        val mdRedacted = FieldSnapshotNotebook.exportMarkdown(listOf(snap))
        assertFalse("Default Markdown export must redact GPS", mdRedacted.contains("37.42201"))
        assertTrue(mdRedacted.contains("[GPS REDACTED]"))

        val jsonRedacted = FieldSnapshotNotebook.exportJson(listOf(snap))
        assertFalse("Default JSON export must redact GPS", jsonRedacted.contains("-122.08409"))

        val mdWithGps = FieldSnapshotNotebook.exportMarkdown(listOf(snap), includeGps = true)
        assertTrue("Opt-in export must include GPS", mdWithGps.contains("37.42201, -122.08409"))
    }

    // =========================================================================
    // PART 5: PARANOID-GRADE SELF-INTEGRITY, AIR-GAP & HARDWARE SILICON TESTS
    // =========================================================================

    @Test
    fun masvsParanoid_manifestHidesOverlayWindowsAndDisablesTaskReparenting() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue(
            "Manifest must declare HIDE_OVERLAY_WINDOWS for tapjacking defense",
            manifest.contains("android.permission.HIDE_OVERLAY_WINDOWS")
        )
        assertTrue(
            "MainActivity must disable task reparenting",
            manifest.contains("""android:allowTaskReparenting="false"""")
        )
    }

    @Test
    fun masvsParanoid_airGapModeHardBlocksAllOutboundNetworkEngines() {
        try {
            AtlasSecurityGuards.setAirGapMode(true)
            assertTrue(AtlasSecurityGuards.isAirGapEnabled())

            val tls = BlueTeamSecurityEngine.auditTls("example.com")
            assertNotNull(tls.error)
            assertTrue(tls.error!!.contains("App TX/Net Lock", ignoreCase = true))

            val http = BlueTeamSecurityEngine.auditHttpHeaders("https://example.com")
            assertNotNull(http.error)
            assertTrue(http.error!!.contains("App TX/Net Lock", ignoreCase = true))

            val wf = NetOpsNetworkEngine.probeHttpWaterfall("https://cloudflare.com")
            assertNotNull(wf.error)
            assertTrue(wf.error!!.contains("App TX/Net Lock", ignoreCase = true))

            val banner = NetOpsNetworkEngine.grabTcpBanner("192.168.1.1", 22)
            assertNotNull(banner.error)
            assertTrue(banner.error!!.contains("App TX/Net Lock", ignoreCase = true))

            val ntp = NetOpsNetworkEngine.checkNtpDrift("time.google.com")
            assertNotNull(ntp.error)
            assertTrue(ntp.error!!.contains("App TX/Net Lock", ignoreCase = true))
        } finally {
            AtlasSecurityGuards.setAirGapMode(false)
        }
        assertFalse(AtlasSecurityGuards.isAirGapEnabled())
    }

    @Test
    fun masvsClaimCheck_everySocketAndActiveRfTransmitterIsGatedByAppTxNetLock() {
        val networkOrActiveTxPatterns = listOf(
            Regex("""\.openConnection\s*\("""),
            Regex("""\bSocket\s*\("""),
            Regex("""\bDatagramSocket\s*\("""),
            Regex("""\.createSocket\s*\("""),
            Regex("""\.discoverServices\s*\("""),
            Regex("""\.startAdvertising\s*\("""),
            Regex("""\.connectGatt\s*\("""),
            Regex("""\.startRanging\s*\("""),
            Regex("""\bWifiAwareSession\b""")
        )
        val allowlist = setOf("AtlasSecurityGuards.kt")
        allSourceFiles().forEach { f ->
            if (f.name in allowlist) return@forEach
            val text = f.readText()
            val hit = networkOrActiveTxPatterns.firstOrNull { it.containsMatchIn(text) }
            if (hit != null) {
                val isGated = text.contains("assertNetworkAllowed") ||
                    text.contains("assertActiveRfTxAllowed") ||
                    text.contains("isAirGapEnabled")
                assertTrue(
                    "CLAIM-CHECK VIOLATION: ${f.name} performs network/active-RF TX (${hit.pattern}) without gating on AtlasSecurityGuards App TX/Net Lock!",
                    isGated
                )
            }
        }
    }

    @Test
    fun masvsParanoid_runtimeDefenseParsesTracerPidCleanly() {
        val cleanProc = "Name:\tdev.paulinotech.atlas\nState:\tR (running)\nTracerPid:\t0\nUid:\t10245\n"
        assertEquals(0, AtlasRuntimeDefense.parseTracerPid(cleanProc))
        val tracedProc = "Name:\tdev.paulinotech.atlas\nTracerPid:\t1337\n"
        assertEquals(1337, AtlasRuntimeDefense.parseTracerPid(tracedProc))
    }

    @Test
    fun masvsParanoid_byteAndCharZeroizationWipesBuffersCompletely() {
        val secretBytes = "TopSecretKey123!".toByteArray(Charsets.UTF_8)
        AtlasSecurityGuards.wipeBytes(secretBytes)
        assertTrue("All secret bytes must be zeroed", secretBytes.all { it == 0.toByte() })

        val secretChars = "Hunter2!".toCharArray()
        AtlasSecurityGuards.wipeChars(secretChars)
        assertTrue("All secret chars must be zeroed", secretChars.all { it == '\u0000' })
    }

    @Test
    fun masvsParanoid_mainActivityEnforcesTapjackingShieldAndOnStopRamScrub() {
        val main = File(appMainDir(), "java/dev/paulinotech/atlas/MainActivity.kt").readText()
        assertTrue(main.contains("window.setHideOverlayWindows(true)"))
        assertTrue(main.contains("filterTouchesWhenObscured = true"))
        assertTrue(main.substringAfter("override fun onStop()").contains("hardwareLab.hideRevealedSecrets()"))
    }

    @Test
    fun masvsParanoid_hardwareKeyMintBioBindingSqlCipherStrictModeAndNoProxyWired() {
        val titan = File(appMainDir(), "java/dev/paulinotech/atlas/acquisition/lab/TitanM2HardwareEngine.kt").readText()
        assertTrue("TitanM2HardwareEngine must bind KeyMint 2h auth parameters", titan.contains("setUserAuthenticationParameters("))
        assertTrue("TitanM2HardwareEngine must wipe secret byte buffers", titan.contains("AtlasSecurityGuards.wipeBytes("))

        val repo = File(appMainDir(), "java/dev/paulinotech/atlas/telemetry/TelemetryRepository.kt").readText()
        assertTrue("TelemetryRepository must use SQLCipher SupportOpenHelperFactory", repo.contains("SupportOpenHelperFactory"))

        val app = File(appMainDir(), "java/dev/paulinotech/atlas/AtlasApplication.kt").readText()
        assertTrue("AtlasApplication must enable debug StrictMode", app.contains("StrictMode.setVmPolicy("))

        val guards = File(appMainDir(), "java/dev/paulinotech/atlas/security/AtlasSecurityGuards.kt").readText()
        assertTrue("AtlasSecurityGuards must bypass proxies with Proxy.NO_PROXY", guards.contains("Proxy.NO_PROXY"))
    }

    // =========================================================================
    // PART 6: TIER-2 HARDENING EXTENSION (IME, CAPTURE CALLBACKS, HMAC AUDIT, HCE DOS)
    // =========================================================================

    @Test
    fun masvsTier2_hmacAuditLogVerifiesChainIntegrityAndDetectsTampering() {
        AtlasSecurityAuditLog.resetForEmergencyShred()
        val e1 = AtlasSecurityAuditLog.record("BOOT_CHECK", "Zero risks")
        val e2 = AtlasSecurityAuditLog.record("VAULT_UNLOCKED_2H", "Biometric verified")
        assertTrue("Intact HMAC chain must verify cleanly", AtlasSecurityAuditLog.verifyChainIntegrity())
        assertEquals(e1.macTagHex, e2.prevTagHex)

        // Tamper with a single character in detail and verify chain detects forgery
        val key = ByteArray(32) { it.toByte() }
        val tag1 = AtlasSecurityAuditLog.computeTag(key, "0000000000000000", 1, "12:00:00", "EVT", "ok")
        val tag2 = AtlasSecurityAuditLog.computeTag(key, tag1, 2, "12:00:01", "EVT2", "ok2")
        val validChain = listOf(
            dev.paulinotech.atlas.security.SecurityAuditEntry(1, "12:00:00", "EVT", "ok", "0000000000000000", tag1),
            dev.paulinotech.atlas.security.SecurityAuditEntry(2, "12:00:01", "EVT2", "ok2", tag1, tag2)
        )
        assertTrue(AtlasSecurityAuditLog.verifyChain(validChain, "0000000000000000", key))
        val tamperedChain = listOf(validChain[0].copy(detail = "FORGED"), validChain[1])
        assertFalse("Tampered HMAC audit chain MUST fail verification", AtlasSecurityAuditLog.verifyChain(tamperedChain, "0000000000000000", key))
    }

    @Test
    fun masvsTier2_manifestDeclaresScreenCaptureDetectionAndHceRequiresDeviceUnlock() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue("Manifest must declare DETECT_SCREEN_CAPTURE", manifest.contains("android.permission.DETECT_SCREEN_CAPTURE"))

        val hceXml = File(appMainDir(), "res/xml/atlas_hce_aid_list.xml").readText()
        assertTrue("HCE must enforce android:requireDeviceUnlock=\"true\"", hceXml.contains("""android:requireDeviceUnlock="true""""))
    }

    @Test
    fun masvsTier2_secretInputsDisableKeyboardLearningAndNeverPersistJwt() {
        val lab = File(appMainDir(), "java/dev/paulinotech/atlas/ui/LabScreen.kt").readText()
        assertTrue("LabScreen secret fields must disable IME autoCorrect", lab.contains("autoCorrectEnabled = false"))
        assertTrue("LabScreen secret fields must mask with PasswordVisualTransformation", lab.contains("PasswordVisualTransformation()"))

        val uno = File(appMainDir(), "java/dev/paulinotech/atlas/ui/ArduinoUnoCard.kt").readText()
        assertTrue("Arduino EEPROM secret input must disable IME autoCorrect", uno.contains("autoCorrectEnabled = false"))
        assertTrue("Arduino EEPROM secret input must mask with PasswordVisualTransformation", uno.contains("PasswordVisualTransformation()"))

        val bt = File(appMainDir(), "java/dev/paulinotech/atlas/ui/BlueTeamCards.kt").readText()
        assertFalse("jwtText must NOT use rememberSaveable", bt.contains("var jwtText by rememberSaveable"))
        assertTrue("BlueTeam passphrase input must disable IME autoCorrect", bt.contains("autoCorrectEnabled = false"))
    }

    @Test
    fun masvsTier2_telemetryExportSecurelyShredsStagingAndWipesBuffer() {
        val exportSrc = File(appMainDir(), "java/dev/paulinotech/atlas/telemetry/TelemetryExport.kt").readText()
        assertTrue("TelemetryExport must overwrite staging file via secureDeleteFile", exportSrc.contains("AtlasSecurityGuards.secureDeleteFile(staging)"))
        assertTrue("TelemetryExport must wipe copy buffer in finally", exportSrc.contains("AtlasSecurityGuards.wipeBytes(buffer)"))
    }

    @Test
    fun masvsTier2_hceServiceEnforcesApduSizeCapAndRateLimit() {
        val hceSrc = File(appMainDir(), "java/dev/paulinotech/atlas/acquisition/nfc/AtlasHceService.kt").readText()
        assertTrue(hceSrc.contains("MAX_APDU_BYTES"))
        assertTrue(hceSrc.contains("MAX_APDUS_PER_SEC"))
    }

    @Test
    fun masvsTier2_mainActivityRegistersScreenCaptureAndDisplayWatchdogs() {
        val main = File(appMainDir(), "java/dev/paulinotech/atlas/MainActivity.kt").readText()
        assertTrue(main.contains("registerScreenCaptureCallback"))
        assertTrue(main.contains("addScreenRecordingCallback"))
        assertTrue(main.contains("registerDisplayListener"))
        assertTrue(main.contains("ACTION_SCREEN_OFF"))
        assertTrue(main.contains("RECEIVER_NOT_EXPORTED"))
    }

    @Test
    fun masvsPlatform_manifestComponentBoundariesAndIpcAreLockedDown() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue("allowBackup must be false", manifest.contains("""android:allowBackup="false""""))
        assertTrue("usesCleartextTraffic must be false", manifest.contains("""android:usesCleartextTraffic="false""""))
        assertTrue("allowTaskReparenting must be false", manifest.contains("""android:allowTaskReparenting="false""""))
        assertFalse("Manifest must never hardcode debuggable=true", manifest.contains("""android:debuggable="true""""))
        assertTrue("Manifest must declare DETECT_SCREEN_RECORDING", manifest.contains("android.permission.DETECT_SCREEN_RECORDING"))
        assertTrue("HCE service must require BIND_NFC_SERVICE", manifest.contains("""android:permission="android.permission.BIND_NFC_SERVICE""""))
        assertFalse("No broadcast receivers should be declared in manifest", manifest.contains("<receiver"))
        assertFalse("No content providers should be declared in manifest", manifest.contains("<provider"))

        // Only MainActivity (launcher) and AtlasHceService (BIND_NFC_SERVICE) may be exported="true"
        val exportedMatches = Regex("""android:exported\s*=\s*"true"""").findAll(manifest).count()
        assertEquals("Exactly 2 exported components allowed (MainActivity + BIND_NFC_SERVICE AtlasHceService)", 2, exportedMatches)
    }
}

package dev.paulinotech.atlas

import dev.paulinotech.atlas.acquisition.lab.NetOpsCalculators
import dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine
import dev.paulinotech.atlas.acquisition.wifi.WifiConnection
import dev.paulinotech.atlas.acquisition.wifi.WifiDelivery
import dev.paulinotech.atlas.acquisition.wifi.WifiObservation
import dev.paulinotech.atlas.acquisition.wifi.WifiRoamingSnapshot
import dev.paulinotech.atlas.acquisition.wifi.WifiRoamingTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetOpsSuiteTest {

    @Test
    fun ipv4CidrCalculatorComputesNetworkBroadcastWildcardAndSplits() {
        val r = NetOpsCalculators.calculateIpv4Cidr("10.42.18.130/26")
        assertTrue(r.valid)
        assertEquals("10.42.18.128/26", r.cidrNotation)
        assertEquals("10.42.18.128", r.networkAddress)
        assertEquals("10.42.18.191", r.broadcastAddress)
        assertEquals("255.255.255.192", r.subnetMask)
        assertEquals("0.0.0.63", r.wildcardMask)
        assertEquals("10.42.18.129", r.firstUsable)
        assertEquals("10.42.18.190", r.lastUsable)
        assertEquals(62L, r.usableHosts)
        assertTrue(r.ipClassAndScope.contains("RFC 1918"))
        assertEquals(4, r.childSubnets.size)

        // Mask format input & RFC 3021 /31 P2P link
        val p2p = NetOpsCalculators.calculateIpv4Cidr("100.64.1.2/31")
        assertTrue(p2p.valid)
        assertEquals(2L, p2p.usableHosts)
        assertTrue(p2p.ipClassAndScope.contains("CGNAT"))
    }

    @Test
    fun ipv6AndMacConvertersHandleCiscoFormatsAndEui64() {
        val v6 = NetOpsCalculators.calculateIpv6("2001:db8:85a3::8a2e:370:7334/64")
        assertTrue(v6.valid)
        assertEquals("2001:0db8:85a3:0000:0000:8a2e:0370:7334", v6.expanded)
        assertEquals("ff02::1:ff70:7334", v6.solicitedNodeMulticast)
        assertTrue(v6.scope.contains("Global Unicast"))

        val mac = NetOpsCalculators.convertMac("7483.c211.2233")
        assertTrue(mac.valid)
        assertEquals("74:83:C2:11:22:33", mac.colonFormat)
        assertEquals("7483.c211.2233", mac.ciscoFormat)
        assertEquals("74-83-C2-11-22-33", mac.dashFormat)
        assertEquals("Ubiquiti UniFi", mac.vendor)
        assertEquals("fe80::7683:c2ff:fe11:2233", mac.ipv6LinkLocalEui64)
    }

    @Test
    fun wolMagicPacketAndCronReferenceDecoderWorkAccurately() {
        val magic = NetOpsNetworkEngine.buildMagicPacket("AA:BB:CC:11:22:33")!!
        assertEquals(102, magic.size)
        for (i in 0 until 6) assertEquals(0xFF.toByte(), magic[i])
        assertEquals(0xAA.toByte(), magic[6])
        assertEquals(0x33.toByte(), magic[101])
        assertNull(NetOpsNetworkEngine.buildMagicPacket("bad-mac"))

        val cron = NetOpsCalculators.explainCron("*/15 9-17 * * 1-5")!!
        assertTrue(cron.contains("every 15 minutes"))
        assertTrue(cron.contains("Monday–Friday"))

        val refs = NetOpsCalculators.searchReference("445")
        assertTrue(refs.any { it.key == "445" && it.title.contains("SMB") })
    }

    @Test
    fun wifiRoamingTrackerLogsRoamsAndDetectsStickyClients() {
        val ap1 = WifiConnection("k1", "OfficeWiFi", "AA:BB:CC:00:00:01", -78, 5180, 36, 144, 144, 144, 6, true, 1000L)
        val ap2Scan = WifiObservation("e1", "OfficeWiFi", "AA:BB:CC:00:00:02", -52, 5220, 44, "80 MHz", null, null, "[WPA2-PSK-CCMP]", 1000L, 1000L, 900L, 0L, WifiDelivery.UPDATED_BROADCAST)

        val s1 = WifiRoamingTracker.update(WifiRoamingSnapshot(), ap1, listOf(ap2Scan))
        assertEquals(0, s1.roamCount)
        assertNotNull("Expected sticky-client alert at -78 vs -52 dBm", s1.stickyClientAlert)
        assertTrue(s1.stickyClientAlert!!.contains("STICKY CLIENT"))

        val ap2Conn = ap1.copy(bssid = "AA:BB:CC:00:00:02", rssiDbm = -52, frequencyMhz = 5220, channel = 44, linkSpeedMbps = 866, observedAtMillis = 5000L)
        val s2 = WifiRoamingTracker.update(s1, ap2Conn, listOf(ap2Scan))
        assertEquals(1, s2.roamCount)
        assertNull(s2.stickyClientAlert)
        assertEquals(-78, s2.minRssiDbm)
        assertEquals(-52, s2.maxRssiDbm)
        assertTrue(s2.roamEvents.first().summary.contains("AP Roam #1"))
    }
}

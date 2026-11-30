package dev.paulinotech.atlas

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.lab.NetOpsNetworkEngine
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NetOpsHardwareTest {

    @Test
    fun pixelNetOpsProbesRunCleanlyOnLiveHardware() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext

        // 1. Gateway vs ISP Split Latency (4 rounds for fast test)
        val split = NetOpsNetworkEngine.probeSplitLatency(ctx, ispTarget = "1.1.1.1", rounds = 4)
        assertNotNull("Expected ISP avg ms", split.ispAvgMs)
        Log.i("AtlasNetOpsHW", "SPLIT_LAT=gw=${split.gatewayIp}(${split.gatewayAvgMs?.let { "%.1f".format(it) }}ms) isp=${split.ispTarget}(${"%.1f".format(split.ispAvgMs)}ms, jitter=${split.ispJitterMs?.let { "%.1f".format(it) }}ms) verdict=${split.verdict}")

        // 2. HTTP Waterfall Timing
        val wf = NetOpsNetworkEngine.probeHttpWaterfall("https://cloudflare.com")
        assertNotNull("Expected waterfall totalMs", wf.totalMs)
        Log.i("AtlasNetOpsHW", "WATERFALL=ip=${wf.resolvedIp} dns=${wf.dnsMs}ms tcp=${wf.tcpMs}ms tls=${wf.tlsMs}ms ttfb=${wf.ttfbMs}ms total=${wf.totalMs}ms status=${wf.statusLine}")

        // 3. NTP UDP 123 Clock Drift
        val ntp = NetOpsNetworkEngine.checkNtpDrift("time.google.com")
        assertNotNull("Expected NTP offsetMs", ntp.offsetMs)
        Log.i("AtlasNetOpsHW", "NTP=server=${ntp.server} offset=${ntp.offsetMs}ms rtt=${ntp.rttMs}ms stratum=${ntp.stratum} verdict=${ntp.verdict}")

        // 4. Public Egress IP / ASN / CGNAT & RDAP
        val eg = NetOpsNetworkEngine.inspectPublicEgress(ctx)
        assertNotNull("Expected public IP", eg.publicIp)
        val rdap = NetOpsNetworkEngine.queryRdap("1.1.1.1")
        assertTrue("Expected RDAP response", rdap.contains("RDAP"))
        Log.i("AtlasNetOpsHW", "EGRESS=pub=${eg.publicIp} local=${eg.localIpv4} asn=${eg.asn} isp=${eg.ispOrg} cgnat=${eg.cgnatNote}")
        Log.i("AtlasNetOpsHW", "RDAP=${rdap.replace('\n', ' ')}")

        // 5. Local mDNS + SSDP Service Discovery
        val disc = NetOpsNetworkEngine.discoverLocalServices(ctx, durationMs = 2_500L)
        Log.i("AtlasNetOpsHW", "DISCOVERY=${disc.status}")
    }
}

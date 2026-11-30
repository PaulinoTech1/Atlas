package dev.paulinotech.atlas

import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.paulinotech.atlas.acquisition.cellular.*
import dev.paulinotech.atlas.permissions.RadioPermissionManager
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CellularDeepCaptureHardwareTest {

    @Test
    fun pixelLiveDeepCellularTelemetryStreamsWorkCleanly() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val perms = RadioPermissionManager(ctx)
        assumeTrue("Cellular runtime permissions not granted yet", perms.missingForCellular().isEmpty())

        ActivityScenario.launch(MainActivity::class.java).use {
            runBlocking {
                val repo = AndroidCellularRepository(ctx, perms)
                var profile: ModemProfileReport? = null
                var dataLink: DataLinkReport? = null
                var signal: SignalReport? = null
                var batch: CellBatch? = null
                var service: ServiceReport? = null
                var channels: List<PhysicalChannelReport> = emptyList()
                var barring: BarringReport? = null

                withTimeoutOrNull(8_000) {
                    repo.observe(null).takeWhile {
                        profile == null || dataLink == null || signal == null || batch == null || batch!!.rows.isEmpty() || service == null
                    }.collect { ev ->
                        when (ev) {
                            is CellularEvent.ModemProfile -> profile = ev.profile
                            is CellularEvent.DataLink -> dataLink = ev.report
                            is CellularEvent.Signal -> signal = ev.report
                            is CellularEvent.Cells -> if (ev.batch.rows.isNotEmpty() || batch == null) batch = ev.batch
                            is CellularEvent.Update -> ev.result.batch?.let { b -> if (b.rows.isNotEmpty() || batch == null) batch = b }
                            is CellularEvent.Service -> service = ev.report
                            is CellularEvent.PhysicalChannels -> channels = ev.channels
                            is CellularEvent.Barring -> barring = ev.report
                            else -> Unit
                        }
                    }
                }

                val deepNr = signal?.deepSignals?.firstOrNull()
                val cqi = deepNr?.cqiReport?.firstOrNull()?.let { CellularIntelligenceEngine.decodeCqi(it, deepNr.cqiTableIndex) }
                Log.i("AtlasDeepCellHW", "ENABLED_LISTENERS=${profile?.enabledListeners}")
                Log.i("AtlasDeepCellHW", "RESTRICTED_LISTENERS=${profile?.restrictedListeners}")
                Log.i("AtlasDeepCellHW", "MODEM=sim=${profile?.simOperatorName}, eSIM=${profile?.isEmbeddedSim}, modems=${profile?.activeModemCount}/${profile?.supportedModemCount}, voice=${profile?.voiceNetworkType}, data=${profile?.dataNetworkType}")
                Log.i("AtlasDeepCellHW", "DATALINK=state=${dataLink?.connectionState}, act=${dataLink?.activity}, dlKbps=${dataLink?.dlCapacityKbps}, ulKbps=${dataLink?.ulCapacityKbps}, iface=${dataLink?.interfaceName}, mtu=${dataLink?.mtu}, ip=${dataLink?.ipStack}")
                Log.i("AtlasDeepCellHW", "DEEP_SIG=rat=${deepNr?.rat}, csiRsrp=${deepNr?.csiRsrpDbm}, cqi=${cqi?.summary}, sigTa=${deepNr?.timingAdvance}, asu=${deepNr?.asuLevel}")
                Log.i("AtlasDeepCellHW", "SERVICE=voice=${service?.voiceState}, op=${service?.operatorName}, bws=${service?.cellBandwidthsKhz}, regs=${service?.registrations?.size}")
                Log.i("AtlasDeepCellHW", "PHYS_CH=${channels.size}, BARRING=${barring?.entries?.size ?: 0}, CELLS=${batch?.rows?.size ?: 0}")

                assertNotNull("ModemProfile should emit immediately", profile)
                assertNotNull("DataLink should emit immediately", dataLink)
                assertNotNull("SignalReport should emit", signal)
                assertNotNull("ServiceReport should emit", service)
                assertNotNull("CellBatch should emit", batch)
                assertTrue("Expected at least 1 cell row while foregrounded", batch!!.rows.isNotEmpty())
            }
        }
    }
}

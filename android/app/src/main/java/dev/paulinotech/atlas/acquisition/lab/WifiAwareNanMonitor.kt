package dev.paulinotech.atlas.acquisition.lab

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat

@Immutable
data class NanPeerEntry(
    val peerId: Int,
    val info: String,
    val distanceMm: Int? = null,
    val lastSeenMs: Long = System.currentTimeMillis()
)

@Immutable
data class WifiAwareUiState(
    val supported: Boolean = false,
    val available: Boolean = false,
    val active: Boolean = false,
    val publishing: Boolean = false,
    val subscribing: Boolean = false,
    val capabilitiesSummary: String = "Checking Wi-Fi Aware (NAN) hardware…",
    val status: String = "Wi-Fi Aware NAN idle",
    val peers: List<NanPeerEntry> = emptyList(),
    val messages: List<String> = emptyList(),
    val error: String? = null
)

/**
 * Pixel-native Wi-Fi Aware (NAN / Neighbor Awareness Networking) peer discovery & direct messaging engine.
 * Works completely peer-to-peer with ZERO router or access point required.
 */
class WifiAwareNanMonitor(context: Context) {
    private val app = context.applicationContext
    private val mgr = app.getSystemService(WifiAwareManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var session: WifiAwareSession? = null
    private var pubSession: PublishDiscoverySession? = null
    private var subSession: SubscribeDiscoverySession? = null
    private val peerHandles = LinkedHashMap<Int, PeerHandle>()
    @Volatile private var current = WifiAwareUiState()

    fun inspectHardware(): WifiAwareUiState {
        val supported = app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
        val available = supported && (mgr?.isAvailable == true)
        val summary = buildString {
            if (!supported || mgr == null) {
                append("Wi-Fi Aware hardware not present")
            } else {
                val c = try { mgr.characteristics } catch (_: Exception) { null }
                val res = try { mgr.availableAwareResources } catch (_: Exception) { null }
                append(if (available) "NAN Ready" else "NAN Hardware Present (Wi-Fi disabled/busy)")
                if (c != null) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        append(" · Pub/Sub max ${c.numberOfSupportedPublishSessions}/${c.numberOfSupportedSubscribeSessions}")
                        append(" · DataPaths ${c.numberOfSupportedDataPaths}")
                    }
                    if (c.isInstantCommunicationModeSupported) append(" · InstantComm")
                    if (Build.VERSION.SDK_INT >= 34 && c.isAwarePairingSupported) append(" · Pairing")
                }
                if (res != null) {
                    append(" · Free pub/sub ${res.availablePublishSessionsCount}/${res.availableSubscribeSessionsCount}")
                }
            }
        }
        current = current.copy(supported = supported, available = available, capabilitiesSummary = summary)
        return current
    }

    @SuppressLint("MissingPermission")
    fun start(beaconTag: String = "Atlas-Pixel", onUpdate: (WifiAwareUiState) -> Unit): Boolean {
        stop()
        val info = inspectHardware()
        fun emit(next: WifiAwareUiState) {
            current = next
            onUpdate(next)
        }
        try {
            dev.paulinotech.atlas.security.AtlasSecurityGuards.assertActiveRfTxAllowed("Wi-Fi Aware NAN")
        } catch (e: SecurityException) {
            emit(info.copy(active = false, error = e.message))
            return false
        }
        if (!info.supported || mgr == null) {
            emit(info.copy(active = false, error = "Wi-Fi Aware (NAN) is not supported on this device."))
            return false
        }
        if (!hasNanPermission()) {
            emit(info.copy(active = false, error = "Grant Nearby Wi-Fi Devices permission to start Wi-Fi Aware NAN discovery."))
            return false
        }
        if (!mgr.isAvailable) {
            emit(info.copy(active = false, error = "Wi-Fi Aware is temporarily unavailable. Ensure Wi-Fi is ON."))
            return false
        }

        emit(info.copy(active = true, status = "Attaching to Pixel Wi-Fi Aware (NAN) baseband…", error = null, peers = emptyList()))

        try {
            mgr.attach(object : AttachCallback() {
                override fun onAttached(awareSession: WifiAwareSession) {
                    session = awareSession
                    emit(current.copy(active = true, status = "NAN attached — starting publish + subscribe on '$SERVICE_NAME'…"))
                    startPublishAndSubscribe(awareSession, beaconTag, ::emit)
                }

                override fun onAttachFailed() {
                    emit(current.copy(active = false, publishing = false, subscribing = false, error = "Wi-Fi Aware attach failed (check Wi-Fi & Location state)."))
                }

                override fun onAwareSessionTerminated() {
                    emit(current.copy(active = false, publishing = false, subscribing = false, status = "Wi-Fi Aware session terminated by OS"))
                }
            }, handler)
            return true
        } catch (sec: SecurityException) {
            emit(info.copy(active = false, error = "Permission denied for Wi-Fi Aware: ${sec.message}"))
            return false
        } catch (err: Exception) {
            emit(info.copy(active = false, error = err.message ?: err.javaClass.simpleName))
            return false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startPublishAndSubscribe(
        awareSession: WifiAwareSession,
        beaconTag: String,
        emit: (WifiAwareUiState) -> Unit
    ) {
        val pubCfg = PublishConfig.Builder()
            .setServiceName(SERVICE_NAME)
            .setServiceSpecificInfo(beaconTag.take(48).toByteArray(Charsets.UTF_8))
            .setPublishType(PublishConfig.PUBLISH_TYPE_UNSOLICITED)
            .build()

        val subCfg = SubscribeConfig.Builder()
            .setServiceName(SERVICE_NAME)
            .setSubscribeType(SubscribeConfig.SUBSCRIBE_TYPE_PASSIVE)
            .build()

        try {
            awareSession.publish(pubCfg, object : DiscoverySessionCallback() {
                override fun onPublishStarted(session: PublishDiscoverySession) {
                    pubSession = session
                    emit(current.copy(publishing = true, status = "NAN active: Publishing '$SERVICE_NAME' & scanning for peers (zero-router P2P)"))
                }

                override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                    val txt = message.toString(Charsets.UTF_8).take(120)
                    val id = peerHandle.hashCode()
                    peerHandles[id] = peerHandle
                    val msgs = (listOf("RX [peer ${id.toString(16).takeLast(4)}]: $txt") + current.messages).take(16)
                    emit(current.copy(messages = msgs))
                }

                override fun onSessionConfigFailed() {
                    emit(current.copy(publishing = false, error = "Wi-Fi Aware publish config rejected by hardware."))
                }
            }, handler)

            awareSession.subscribe(subCfg, object : DiscoverySessionCallback() {
                override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
                    subSession = session
                    emit(current.copy(subscribing = true, status = "NAN active: Publishing & Subscribing on '$SERVICE_NAME' (${current.peers.size} peers)"))
                }

                override fun onServiceDiscovered(peerHandle: PeerHandle, serviceSpecificInfo: ByteArray?, matchFilter: MutableList<ByteArray>?) {
                    recordPeer(peerHandle, serviceSpecificInfo, null, emit)
                }

                override fun onServiceDiscoveredWithinRange(
                    peerHandle: PeerHandle,
                    serviceSpecificInfo: ByteArray?,
                    matchFilter: MutableList<ByteArray>?,
                    distanceMm: Int
                ) {
                    recordPeer(peerHandle, serviceSpecificInfo, distanceMm, emit)
                }

                override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                    val txt = message.toString(Charsets.UTF_8).take(120)
                    val id = peerHandle.hashCode()
                    peerHandles[id] = peerHandle
                    val msgs = (listOf("RX [peer ${id.toString(16).takeLast(4)}]: $txt") + current.messages).take(16)
                    emit(current.copy(messages = msgs))
                }
            }, handler)
        } catch (err: Exception) {
            emit(current.copy(error = "NAN session error: ${err.message}"))
        }
    }

    private fun recordPeer(peerHandle: PeerHandle, ssi: ByteArray?, distanceMm: Int?, emit: (WifiAwareUiState) -> Unit) {
        val id = peerHandle.hashCode()
        peerHandles[id] = peerHandle
        val label = ssi?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() } ?: "NAN Peer"
        val updated = (current.peers.filterNot { it.peerId == id } + NanPeerEntry(id, label, distanceMm)).takeLast(32)
        emit(current.copy(peers = updated, status = "NAN active · ${updated.size} peer(s) discovered on '$SERVICE_NAME'"))
    }

    fun sendPingToPeers(text: String, onUpdate: (WifiAwareUiState) -> Unit) {
        val msg = text.ifBlank { "Atlas NAN ping" }.take(120)
        val payload = msg.toByteArray(Charsets.UTF_8)
        val targets = peerHandles.values.toList()
        if (targets.isEmpty()) {
            val next = current.copy(messages = (listOf("TX skipped: no NAN peers discovered yet") + current.messages).take(16))
            current = next
            onUpdate(next)
            return
        }
        val activeSess = subSession ?: pubSession
        targets.forEachIndexed { idx, handle ->
            try { activeSess?.sendMessage(handle, idx + 1, payload) } catch (_: Exception) {}
        }
        val next = current.copy(messages = (listOf("TX [${targets.size} peer(s)]: $msg") + current.messages).take(16))
        current = next
        onUpdate(next)
    }

    fun hasNanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(app, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun stop() {
        try { pubSession?.close() } catch (_: Exception) {}
        try { subSession?.close() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        pubSession = null
        subSession = null
        session = null
        peerHandles.clear()
    }

    companion object {
        const val SERVICE_NAME = "atlas_nan_diag"
    }
}

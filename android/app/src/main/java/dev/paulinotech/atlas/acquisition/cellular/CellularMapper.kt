package dev.paulinotech.atlas.acquisition.cellular

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.telephony.*
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.UUID

object CellularMapper {
    fun batch(cells: List<CellInfo>, subscription: Int?, delivery: CellDelivery, reference: Long): CellBatch = CellBatch(
        UUID.randomUUID().toString(), cells.take(64).map(::cell), cells.size, subscription, delivery,
        System.currentTimeMillis(), SystemClock.elapsedRealtime(), reference,
        when (delivery) { CellDelivery.DEVICE_CACHE -> "TelephonyManager.getAllCellInfo"
            CellDelivery.CALLBACK -> "TelephonyCallback.CellInfoListener"
            CellDelivery.REQUEST_RESPONSE -> "TelephonyManager.requestCellInfoUpdate" }
    )

    fun cell(info: CellInfo): CellRecord {
        val identity = info.cellIdentity
        val lte = identity as? CellIdentityLte
        val nr = identity as? CellIdentityNr
        val sig = info.cellSignalStrength
        val lteSig = sig as? CellSignalStrengthLte
        val nrSig = sig as? CellSignalStrengthNr
        val rat = when (info) {
            is CellInfoLte -> "LTE"; is CellInfoNr -> "NR"; is CellInfoGsm -> "GSM"
            is CellInfoWcdma -> "WCDMA"; is CellInfoTdscdma -> "TD-SCDMA"; else -> "Other (${info.javaClass.simpleName.take(40)})"
        }
        val bands = when {
            lte != null -> try { lte.bands.filter { it > 0 } } catch (_: Exception) { emptyList() }
            nr != null -> try { nr.bands.filter { it > 0 } } catch (_: Exception) { emptyList() }
            else -> emptyList()
        }
        val bwKhz = lte?.bandwidth?.takeIf { it in 1000..100_000 }
        val (ta, taMicros) = when {
            nrSig != null && Build.VERSION.SDK_INT >= 34 -> {
                val raw = try { nrSig.timingAdvanceMicros } catch (_: Exception) { CellInfo.UNAVAILABLE }
                raw.takeIf { it in 1..200_000 } to true
            }
            lteSig != null -> {
                val raw = lteSig.timingAdvance
                raw.takeIf { it in 0..1282 } to false
            }
            else -> null to false
        }
        val opLong = identity.operatorAlphaLong?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val opShort = identity.operatorAlphaShort?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val addPlmns = when {
            nr != null -> try { nr.additionalPlmns.filter { it.isNotBlank() }.sorted() } catch (_: Exception) { emptyList() }
            lte != null -> try { lte.additionalPlmns.filter { it.isNotBlank() }.sorted() } catch (_: Exception) { emptyList() }
            else -> emptyList()
        }
        val csg = lte?.let {
            try {
                it.closedSubscriberGroupInfo?.let { infoCsg ->
                    val name = infoCsg.homeNodebName?.takeIf { n -> n.isNotBlank() } ?: "CSG"
                    "$name (ID ${infoCsg.csgIdentity}, member=${infoCsg.csgIndicator})"
                }
            } catch (_: Exception) { null }
        }
        val level = try { sig.level.takeIf { it in 0..4 } } catch (_: Exception) { null }
        val asu = try { sig.asuLevel.takeIf { it in 0..99 } } catch (_: Exception) { null }
        val lteRssi = lteSig?.let { CellularValues.metric(it.rssi, -113..-51) }
        val (cqiList, cqiTable) = extractCqi(nrSig, lteSig)

        return CellRecord(
            rat = rat,
            registered = info.isRegistered,
            connectionStatus = info.cellConnectionStatus,
            cellId = lte?.let { CellularValues.identifier(it.ci, 0x0fffffff)?.toLong() }
                ?: nr?.let { CellularValues.identifier(it.nci, 0xfffffffffL) },
            pci = lte?.let { CellularValues.identifier(it.pci, 503) } ?: nr?.let { CellularValues.identifier(it.pci, 1007) },
            areaCode = lte?.let { CellularValues.identifier(it.tac, 65535) } ?: nr?.let { CellularValues.identifier(it.tac, 0xffffff) },
            channel = lte?.let { CellularValues.identifier(it.earfcn) } ?: nr?.let { CellularValues.identifier(it.nrarfcn) },
            mcc = lte?.mccString ?: nr?.mccString,
            mnc = lte?.mncString ?: nr?.mncString,
            metrics = metrics(sig),
            sourceElapsedMillis = info.timestampMillis.takeIf { it > 0 && it != Long.MAX_VALUE },
            operatorLong = opLong,
            operatorShort = opShort,
            reportedBands = bands,
            bandwidthKhz = bwKhz,
            timingAdvance = ta,
            timingAdvanceIsMicros = taMicros,
            additionalPlmns = addPlmns,
            csgInfo = csg,
            signalLevel = level,
            asuLevel = asu,
            lteRssiDbm = lteRssi,
            cqiValues = cqiList,
            cqiTableIndex = cqiTable
        )
    }

    private fun extractCqi(nrSig: CellSignalStrengthNr?, lteSig: CellSignalStrengthLte?): Pair<List<Int>, Int?> = when {
        nrSig != null -> {
            val report = try { nrSig.csiCqiReport.filter { it in 1..15 } } catch (_: Exception) { emptyList() }
            val table = try { nrSig.csiCqiTableIndex.takeIf { it in 1..3 } } catch (_: Exception) { null }
            report to table
        }
        lteSig != null -> {
            val cqi = try { lteSig.cqi.takeIf { it in 1..15 } } catch (_: Exception) { null }
            val table = try { lteSig.cqiTableIndex.takeIf { it in 1..3 } } catch (_: Exception) { null }
            (listOfNotNull(cqi)) to table
        }
        else -> emptyList<Int>() to null
    }

    fun metrics(value: CellSignalStrength): List<CellularMetric> = when (value) {
        is CellSignalStrengthLte -> CellularValues.lte(value.rsrp, value.rsrq, value.rssnr)
        is CellSignalStrengthNr -> CellularValues.nr(value.ssRsrp, value.ssRsrq, value.ssSinr)
        else -> listOf(CellularMetric("Reported signal", CellularValues.metric(value.dbm, -200..0), "dBm"))
    }

    fun deepSignal(value: CellSignalStrength): DeepRadioSignal? = when (value) {
        is CellSignalStrengthNr -> {
            val (cqi, table) = extractCqi(value, null)
            val ta = if (Build.VERSION.SDK_INT >= 34) {
                try { value.timingAdvanceMicros.takeIf { it in 1..200_000 } } catch (_: Exception) { null }
            } else null
            DeepRadioSignal(
                rat = "NR",
                level = try { value.level.takeIf { it in 0..4 } } catch (_: Exception) { null },
                asuLevel = try { value.asuLevel.takeIf { it in 0..99 } } catch (_: Exception) { null },
                csiRsrpDbm = CellularValues.metric(value.csiRsrp, -156..-31),
                csiRsrqDb = CellularValues.metric(value.csiRsrq, -43..20),
                csiSinrDb = CellularValues.metric(value.csiSinr, -23..40),
                cqiTableIndex = table,
                cqiReport = cqi,
                timingAdvance = ta,
                timingAdvanceIsMicros = true
            )
        }
        is CellSignalStrengthLte -> {
            val (cqi, table) = extractCqi(null, value)
            DeepRadioSignal(
                rat = "LTE",
                level = try { value.level.takeIf { it in 0..4 } } catch (_: Exception) { null },
                asuLevel = try { value.asuLevel.takeIf { it in 0..99 } } catch (_: Exception) { null },
                cqiTableIndex = table,
                cqiReport = cqi,
                lteRssiDbm = CellularValues.metric(value.rssi, -113..-51),
                timingAdvance = value.timingAdvance.takeIf { it in 0..1282 },
                timingAdvanceIsMicros = false
            )
        }
        else -> null
    }

    fun signal(value: SignalStrength, subscription: Int?): SignalReport {
        val list = value.cellSignalStrengths.take(8)
        return SignalReport(
            signals = list.map {
                SubscriptionSignal(
                    when (it) { is CellSignalStrengthLte -> "LTE"; is CellSignalStrengthNr -> "NR"; else -> it.javaClass.simpleName.removePrefix("CellSignalStrength") },
                    metrics(it)
                )
            },
            receivedAtMillis = System.currentTimeMillis(),
            receivedElapsedMillis = SystemClock.elapsedRealtime(),
            sourceElapsedMillis = value.timestampMillis.takeIf { it > 0 && it != Long.MAX_VALUE },
            subscriptionContext = subscription,
            deepSignals = list.mapNotNull(::deepSignal)
        )
    }

    fun service(value: ServiceState): ServiceReport {
        val op = try {
            value.operatorAlphaLong?.trim()?.takeIf { it.isNotEmpty() }
                ?: value.operatorAlphaShort?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: SecurityException) { null }
        val bws = try { value.cellBandwidths.filter { it > 0 } } catch (_: Exception) { emptyList() }
        val duplex = when (try { value.duplexMode } catch (_: Exception) { 0 }) {
            ServiceState.DUPLEX_MODE_FDD -> "FDD (Paired UL/DL)"
            ServiceState.DUPLEX_MODE_TDD -> "TDD (Time-Division)"
            else -> null
        }
        val ch = try { value.channelNumber.takeIf { it > 0 && it != Int.MAX_VALUE } } catch (_: Exception) { null }
        val ntn = if (Build.VERSION.SDK_INT >= 35) {
            try { value.isUsingNonTerrestrialNetwork } catch (_: Exception) { false }
        } else false
        val manual = try { value.isManualSelection } catch (_: Exception) { false }

        return ServiceReport(
            voiceState = when (value.state) { 0 -> "In service"; 1 -> "Out of service"; 2 -> "Emergency only"; 3 -> "Radio powered off"; else -> "Unknown" },
            registrations = value.networkRegistrationInfoList.take(8).map { info ->
                val services = try {
                    info.availableServices.map { s ->
                        when (s) {
                            NetworkRegistrationInfo.SERVICE_TYPE_VOICE -> "VOICE"
                            NetworkRegistrationInfo.SERVICE_TYPE_DATA -> "DATA"
                            NetworkRegistrationInfo.SERVICE_TYPE_SMS -> "SMS"
                            NetworkRegistrationInfo.SERVICE_TYPE_VIDEO -> "VIDEO"
                            NetworkRegistrationInfo.SERVICE_TYPE_EMERGENCY -> "EMERGENCY"
                            NetworkRegistrationInfo.SERVICE_TYPE_MMS -> "MMS"
                            else -> "SVC($s)"
                        }
                    }
                } catch (_: Exception) { emptyList() }
                val plmn = try { info.registeredPlmn?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }
                val reject = if (Build.VERSION.SDK_INT >= 35) {
                    try { info.rejectCause } catch (_: Exception) { 0 }
                } else 0
                val regNtn = if (Build.VERSION.SDK_INT >= 35) {
                    try { info.isNonTerrestrialNetwork } catch (_: Exception) { false }
                } else false

                RegistrationReport(
                    domain = when (info.domain) { NetworkRegistrationInfo.DOMAIN_CS -> "CS"; NetworkRegistrationInfo.DOMAIN_PS -> "PS"; NetworkRegistrationInfo.DOMAIN_CS_PS -> "CS+PS"; else -> "Unknown" },
                    transport = when (info.transportType) { AccessNetworkConstants.TRANSPORT_TYPE_WWAN -> "WWAN (cellular)"; AccessNetworkConstants.TRANSPORT_TYPE_WLAN -> "WLAN"; else -> "Unknown" },
                    technology = CellularValues.technology(info.accessNetworkTechnology),
                    registered = registered(info),
                    searching = searching(info),
                    roaming = roaming(info),
                    availableServices = services,
                    registeredPlmn = plmn,
                    rejectCause = reject,
                    nonTerrestrial = regNtn
                )
            },
            receivedAtMillis = System.currentTimeMillis(),
            operatorName = op,
            cellBandwidthsKhz = bws,
            duplexMode = duplex,
            channelNumber = ch,
            usingNonTerrestrial = ntn,
            manualSelection = manual
        )
    }

    fun physicalChannels(configs: List<PhysicalChannelConfig>): List<PhysicalChannelReport> = configs.take(16).map { cfg ->
        val role = when (cfg.connectionStatus) {
            CellInfo.CONNECTION_PRIMARY_SERVING -> "Primary Serving"
            CellInfo.CONNECTION_SECONDARY_SERVING -> "Secondary CA"
            else -> "Channel"
        }
        val band = try { cfg.band.takeIf { it > 0 && it != PhysicalChannelConfig.BAND_UNKNOWN } } catch (_: Exception) { null }
        val pci = try { cfg.physicalCellId.takeIf { it in 0..1007 } } catch (_: Exception) { null }
        val dlFreq = try { cfg.downlinkFrequencyKhz.takeIf { it > 0 } } catch (_: Exception) { null }
        val ulFreq = try { cfg.uplinkFrequencyKhz.takeIf { it > 0 } } catch (_: Exception) { null }
        val dlBw = try { cfg.cellBandwidthDownlinkKhz.takeIf { it > 0 } } catch (_: Exception) { null }
        val ulBw = try { cfg.cellBandwidthUplinkKhz.takeIf { it > 0 } } catch (_: Exception) { null }
        val dlCh = try { cfg.downlinkChannelNumber.takeIf { it > 0 && it != PhysicalChannelConfig.CHANNEL_NUMBER_UNKNOWN } } catch (_: Exception) { null }
        val ulCh = try { cfg.uplinkChannelNumber.takeIf { it > 0 && it != PhysicalChannelConfig.CHANNEL_NUMBER_UNKNOWN } } catch (_: Exception) { null }
        PhysicalChannelReport(
            connectionRole = role,
            rat = CellularValues.technology(cfg.networkType),
            band = band,
            pci = pci,
            dlFreqKhz = dlFreq,
            ulFreqKhz = ulFreq,
            dlBandwidthKhz = dlBw,
            ulBandwidthKhz = ulBw,
            dlChannel = dlCh,
            ulChannel = ulCh
        )
    }

    fun barring(info: BarringInfo): BarringReport {
        val types = listOf(
            BarringInfo.BARRING_SERVICE_TYPE_EMERGENCY to "Emergency",
            BarringInfo.BARRING_SERVICE_TYPE_MO_DATA to "Mobile Data (MO)",
            BarringInfo.BARRING_SERVICE_TYPE_MO_SIGNALLING to "Signalling (MO)",
            BarringInfo.BARRING_SERVICE_TYPE_MMTEL_VOICE to "VoLTE / VoNR Voice",
            BarringInfo.BARRING_SERVICE_TYPE_MMTEL_VIDEO to "Video Call",
            BarringInfo.BARRING_SERVICE_TYPE_SMS to "SMS",
            BarringInfo.BARRING_SERVICE_TYPE_PS_SERVICE to "Packet Switched",
            BarringInfo.BARRING_SERVICE_TYPE_CS_VOICE to "CS Voice"
        )
        val entries = types.mapNotNull { (type, label) ->
            try {
                val b = info.getBarringServiceInfo(type)
                when (b.barringType) {
                    BarringInfo.BarringServiceInfo.BARRING_TYPE_NONE -> BarringEntry(label, "Open (No Barring)")
                    BarringInfo.BarringServiceInfo.BARRING_TYPE_UNCONDITIONAL -> BarringEntry(label, "Unconditionally Barred")
                    BarringInfo.BarringServiceInfo.BARRING_TYPE_CONDITIONAL -> BarringEntry(
                        label,
                        "Conditionally Barred (${b.conditionalBarringFactor}% · ${b.conditionalBarringTimeSeconds}s)",
                        b.conditionalBarringFactor,
                        b.conditionalBarringTimeSeconds
                    )
                    else -> null
                }
            } catch (_: Exception) { null }
        }
        return BarringReport(entries = entries, receivedAtMillis = System.currentTimeMillis())
    }

    fun dataStateLabel(state: Int): String = when (state) {
        TelephonyManager.DATA_CONNECTED -> "Connected"
        TelephonyManager.DATA_CONNECTING -> "Connecting"
        TelephonyManager.DATA_DISCONNECTED -> "Disconnected"
        TelephonyManager.DATA_DISCONNECTING -> "Disconnecting"
        TelephonyManager.DATA_SUSPENDED -> "Suspended"
        TelephonyManager.DATA_HANDOVER_IN_PROGRESS -> "Handover in progress"
        else -> "Unknown"
    }

    fun dataActivityLabel(activity: Int): String = when (activity) {
        TelephonyManager.DATA_ACTIVITY_NONE -> "Idle (No TX/RX)"
        TelephonyManager.DATA_ACTIVITY_IN -> "RX (Downloading)"
        TelephonyManager.DATA_ACTIVITY_OUT -> "TX (Uploading)"
        TelephonyManager.DATA_ACTIVITY_INOUT -> "RX + TX (Active)"
        TelephonyManager.DATA_ACTIVITY_DORMANT -> "Dormant (RRC Idle)"
        else -> "Unknown"
    }

    fun snapshotDataLink(
        connectivity: ConnectivityManager?,
        connectionState: String,
        dataNetworkType: String,
        activity: String
    ): DataLinkReport {
        var dlKbps: Int? = null
        var ulKbps: Int? = null
        var iface: String? = null
        var mtu: Int? = null
        var ipStack: String? = null
        var validated: Boolean? = null
        var metered: Boolean? = null
        var vpn: Boolean? = null
        try {
            if (connectivity != null) {
                @Suppress("DEPRECATION")
                val allNets = connectivity.allNetworks
                val cellNet = allNets.firstOrNull { net ->
                    connectivity.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                } ?: connectivity.activeNetwork?.takeIf { net ->
                    connectivity.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                }
                val caps = cellNet?.let { connectivity.getNetworkCapabilities(it) }
                if (caps != null) {
                    dlKbps = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }
                    ulKbps = caps.linkUpstreamBandwidthKbps.takeIf { it > 0 }
                    validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                }
                val lp = cellNet?.let { connectivity.getLinkProperties(it) }
                if (lp != null) {
                    iface = lp.interfaceName?.takeIf { it.isNotBlank() }
                    mtu = lp.mtu.takeIf { it > 0 }
                    val hasV4 = lp.linkAddresses.any { it.address is Inet4Address }
                    val hasV6 = lp.linkAddresses.any { it.address is Inet6Address }
                    ipStack = when {
                        hasV4 && hasV6 -> "Dual-Stack (IPv4 + IPv6)"
                        hasV6 -> "IPv6-Only (CLAT/NAT64)"
                        hasV4 -> "IPv4-Only"
                        else -> null
                    }
                }
            }
        } catch (_: Exception) { }
        return DataLinkReport(
            connectionState = connectionState,
            dataNetworkType = dataNetworkType,
            activity = activity,
            dlCapacityKbps = dlKbps,
            ulCapacityKbps = ulKbps,
            interfaceName = iface,
            mtu = mtu,
            ipStack = ipStack,
            validated = validated,
            metered = metered,
            vpnActive = vpn,
            receivedAtMillis = System.currentTimeMillis()
        )
    }

    @Suppress("DEPRECATION")
    private fun registered(info: NetworkRegistrationInfo) = if (Build.VERSION.SDK_INT >= 34) info.isNetworkRegistered else info.isRegistered
    @Suppress("DEPRECATION")
    private fun searching(info: NetworkRegistrationInfo) = if (Build.VERSION.SDK_INT >= 34) info.isNetworkSearching else info.isSearching
    @Suppress("DEPRECATION")
    private fun roaming(info: NetworkRegistrationInfo) = if (Build.VERSION.SDK_INT >= 34) info.isNetworkRoaming else info.isRoaming
}

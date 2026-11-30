package dev.paulinotech.atlas.acquisition.optical

import dev.paulinotech.atlas.acquisition.bluetooth.BleDeviceHistory
import dev.paulinotech.atlas.acquisition.bluetooth.BleProtocolDecoder
import dev.paulinotech.atlas.acquisition.lab.DiscoveredService
import dev.paulinotech.atlas.acquisition.optical.model.AssetAssociation
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAsset
import dev.paulinotech.atlas.acquisition.optical.model.DigitalAssetSource
import dev.paulinotech.atlas.acquisition.optical.model.PhysicalAsset
import dev.paulinotech.atlas.acquisition.wifi.LanDeviceEvidence
import dev.paulinotech.atlas.acquisition.wifi.LanDiscoveryState
import dev.paulinotech.atlas.acquisition.wifi.WifiUiState

/**
 * Integrates existing Atlas LAN discovery, Wi-Fi surveys, NetOps mDNS/SSDP, and BLE advertisements
 * into independent [DigitalAsset] observations and correlates them against physical optical assets.
 *
 * Explicitly models Android visibility constraints (no unrestricted ARP table on Android 11+,
 * randomized BLE/Wi-Fi MACs, and VLAN isolation).
 */
object NetworkAssetCorrelator {

    fun collectDigitalAssets(
        lanState: LanDiscoveryState? = null,
        wifiState: WifiUiState? = null,
        bleDevices: List<BleDeviceHistory> = emptyList(),
        netOpsServices: List<DiscoveredService> = emptyList(),
        extraInventory: List<DigitalAsset> = emptyList(),
        nowMillis: Long = System.currentTimeMillis()
    ): List<DigitalAsset> {
        val out = linkedMapOf<String, DigitalAsset>()

        // 1. Existing Atlas Wi-Fi LAN TCP + mDNS discovery
        val target = lanState?.target
        val progress = lanState?.progress
        if (target != null) {
            val merged = LanDeviceEvidence.merge(target, progress?.hosts.orEmpty(), lanState.services)
            for (dev in merged) {
                val id = "lan-${dev.address}"
                val svcLabels = dev.services.map { "${it.serviceName} (${it.serviceType})" }
                out[id] = DigitalAsset(
                    digitalId = id,
                    source = if (dev.services.isNotEmpty()) DigitalAssetSource.LAN_MDNS else DigitalAssetSource.LAN_TCP,
                    displayName = dev.hostnames.firstOrNull() ?: dev.networkRole ?: dev.address,
                    ipAddresses = listOf(dev.address),
                    macAddress = null,
                    hostnames = dev.hostnames,
                    advertisedServices = svcLabels,
                    openPorts = dev.respondingPorts,
                    networkRole = dev.networkRole,
                    firstSeenMillis = nowMillis,
                    lastSeenMillis = nowMillis,
                    discoveryReliability = if (dev.services.isNotEmpty()) 0.85f else 0.72f,
                    unavailableFields = listOf("Peer MAC unavailable via public Android API (ARP restricted on Android 11+)")
                )
            }
        }

        // 2. NetOps mDNS / SSDP UPnP services
        for (svc in netOpsServices) {
            if (svc.hostIp == "—" || svc.hostIp == "unresolved") continue
            val id = "netops-${svc.hostIp}"
            val existing = out[id] ?: out["lan-${svc.hostIp}"]
            val serviceDesc = "${svc.protocol}: ${svc.name} (${svc.serviceType})"
            if (existing != null) {
                out[existing.digitalId] = existing.copy(
                    advertisedServices = (existing.advertisedServices + serviceDesc).distinct(),
                    modelHint = existing.modelHint ?: svc.name.takeIf { it.isNotBlank() && it != "UPnP Device" },
                    openPorts = (existing.openPorts + listOfNotNull(svc.port)).distinct()
                )
            } else {
                out[id] = DigitalAsset(
                    digitalId = id,
                    source = if (svc.protocol.startsWith("SSDP")) DigitalAssetSource.NETOPS_SSDP else DigitalAssetSource.LAN_MDNS,
                    displayName = svc.name.ifBlank { svc.hostIp },
                    ipAddresses = listOf(svc.hostIp),
                    macAddress = null,
                    modelHint = svc.name.takeIf { it != "UPnP Device" },
                    advertisedServices = listOf(serviceDesc),
                    openPorts = listOfNotNull(svc.port),
                    firstSeenMillis = nowMillis,
                    lastSeenMillis = nowMillis,
                    discoveryReliability = 0.80f,
                    unavailableFields = listOf("Peer MAC unavailable via public Android API")
                )
            }
        }

        // 3. Existing Atlas Wi-Fi Survey AP observations (BSSIDs ARE real radio MACs!)
        if (wifiState != null) {
            for (ap in wifiState.rows.take(80)) {
                val bssid = ap.bssid?.let { AssetIdentifierParser.normalizeMacAddress(it) } ?: continue
                val id = "wifi-ap-$bssid"
                val laa = AssetIdentifierParser.isLocallyAdministeredMac(bssid)
                val vendor = if (laa) null else AssetIdentifierParser.lookupOuiVendor(bssid)
                val bandLabel = when {
                    (ap.frequencyMhz ?: 0) >= 5925 -> "6 GHz"
                    (ap.frequencyMhz ?: 0) >= 4900 -> "5 GHz"
                    (ap.frequencyMhz ?: 0) >= 2400 -> "2.4 GHz"
                    else -> "RF"
                }
                out[id] = DigitalAsset(
                    digitalId = id,
                    source = DigitalAssetSource.WIFI_AP,
                    displayName = ap.ssid?.takeIf { it.isNotBlank() } ?: "Hidden AP ($bssid)",
                    macAddress = bssid,
                    isRandomizedMac = laa,
                    vendorName = vendor,
                    advertisedServices = listOfNotNull(
                        "Wi-Fi $bandLabel",
                        ap.channel?.let { "Ch $it" },
                        if (ap.is80211mcResponder) "802.11mc RTT" else null
                    ),
                    firstSeenMillis = ap.observedAtMillis,
                    lastSeenMillis = ap.observedAtMillis,
                    discoveryReliability = 0.88f,
                    unavailableFields = listOf("Management IP not exposed in passive 802.11 beacons")
                )
            }
        }

        // 4. Existing Atlas BLE discovered devices
        for (ble in bleDevices.take(80)) {
            val obs = ble.latest
            val mac = AssetIdentifierParser.normalizeMacAddress(obs.address)
            val id = "ble-${obs.address}"
            val decoded = BleProtocolDecoder.decode(obs)
            val laa = mac?.let { AssetIdentifierParser.isLocallyAdministeredMac(it) } ?: true
            out[id] = DigitalAsset(
                digitalId = id,
                source = DigitalAssetSource.BLE_ADV,
                displayName = obs.advertisement.name?.takeIf { it.isNotBlank() }
                    ?: decoded.vendorName?.let { "$it BLE (${obs.address})" }
                    ?: obs.address,
                macAddress = mac,
                isRandomizedMac = laa,
                vendorName = decoded.vendorName ?: mac?.takeIf { !laa }?.let { AssetIdentifierParser.lookupOuiVendor(it) },
                advertisedServices = obs.advertisement.serviceUuids.take(4),
                firstSeenMillis = ble.firstSeenMillis,
                lastSeenMillis = obs.observedAtMillis,
                discoveryReliability = if (laa) 0.55f else 0.78f,
                unavailableFields = buildList {
                    add("IPv4/IPv6 not carried in BLE advertisements")
                    if (laa) add("BLE address appears locally-administered / rotating")
                }
            )
        }

        // 5. Authorized inventory / deterministic replay records
        for (inv in extraInventory) {
            out[inv.digitalId] = inv
        }

        return out.values.toList()
    }

    fun correlate(
        physical: PhysicalAsset,
        digitalAssets: List<DigitalAsset>,
        confirmedDigitalIds: Set<String> = emptySet(),
        confirmedIpsByDigitalId: Map<String, String> = emptyMap(),
        nowMillis: Long = System.currentTimeMillis()
    ): List<AssetAssociation> {
        if (digitalAssets.isEmpty()) return emptyList()
        return digitalAssets.map { digital ->
            AssetConfidenceEngine.evaluateAssociation(
                physical = physical,
                digital = digital,
                nowMillis = nowMillis,
                previouslyConfirmed = digital.digitalId in confirmedDigitalIds,
                previousConfirmedIp = confirmedIpsByDigitalId[digital.digitalId]
            )
        }.sortedWith(
            compareByDescending<AssetAssociation> { it.operatorConfirmed }
                .thenByDescending { it.evidenceScore }
                .thenBy { it.digitalDisplayName }
        )
    }
}

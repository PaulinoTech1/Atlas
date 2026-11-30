package dev.paulinotech.atlas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * First-principles ("Richard Feynman–style") field manual covering every single tool in Atlas.
 * Goal: demystify defense-grade RF, sensor, acoustic, optical, and hardware-security physics
 * into clear, accurate, accessible intuition with zero black-box jargon.
 */
enum class AtlasToolGuide(
    val title: String,
    val domainTag: String,
    val feynmanPicture: String,
    val pixelHardware: String,
    val readingNumbers: String,
    val defenseFieldUse: String
) {
    RF_BRAIN_TPU(
        title = "Tensor G5 TPU · RF Brain",
        domainTag = "Electronic Support (ES) · On-Device AI",
        feynmanPicture = "Imagine standing in a crowded dark room where 50 people are clapping at different speeds and volumes. Your ears don't just hear 'noise' — your brain instantly separates a steady metronome from someone clapping frantically to distract you. This tool does the same thing for invisible radio packets: it turns raw Bluetooth, Wi-Fi, and Cellular bursts into a 32-number fingerprint and asks a tiny neural network 'what kind of emitter is this, and is it behaving suspiciously?'",
        pixelHardware = "Runs an Ahead-Of-Time compiled INT8 neural network directly on Google Tensor G5's dedicated TPU (buenos_b0) in under ~1.2 milliseconds per batch. When scanning stops, Atlas unloads the model so both TPU power rails drop back to 0.00 mW.",
        readingNumbers = "• Latency (p50 ~1 ms): time for the TPU silicon to classify a target.\n• Archetype + %: best-fit emitter family (Apple FindMy, Flipper/RF Tool, IoT DevBoard, Audio, etc.).\n• Denoised RSSI: smoothed signal estimate that rejects single-packet multipath spikes.\n• Risk meters (0–100%): highlight BLE advertisement floods, persistent trackers, or congested channels.",
        defenseFieldUse = "In defense Electronic Support (ES), automatic emitter classification separates routine consumer clutter from anomalous transmitters (like BLE spam tools or persistent tracking beacons). Honest limit: radio frames can be spoofed, so classifications are triage clues, not legal proof of physical identity."
    ),
    BLE_SCANNER(
        title = "BLE Survey, Protocol Decoder & Signal Isolation",
        domainTag = "2.4 GHz ISM · Short-Range SIGINT",
        feynmanPicture = "Bluetooth Low Energy devices are like tiny lighthouses blinking 2.4 GHz radio flashes on three 'announcement channels' (37, 38, 39) to say 'I'm an AirTag!' or 'I'm a pair of headphones!' Even without pairing, those public blinks carry vendor IDs, service codes, and signal strength. Selecting one device in Atlas activates Signal Isolation — like putting on narrowband goggles that black out every other lighthouse so you can watch just one beacon cleanly.",
        pixelHardware = "Uses your Pixel's 2.4 GHz BLE transceiver via Android's passive BluetoothLeScanner. Atlas decodes Bluetooth SIG manufacturer IDs, Apple Continuity (AirTag/AirPods/iBeacon), Google Fast Pair, SmartTag, Tile, and Flipper signatures entirely offline.",
        readingNumbers = "• RSSI (dBm): negative logarithmic power. -40 dBm is inches away; -65 dBm is same room; -90 dBm is faint/through walls. Every 6 dB drop roughly doubles free-space distance.\n• pkt/s: packets per second — sudden spikes (>40 pkt/s) often mean a BLE spam/flood broadcast.\n• Rotating MAC: modern phones randomize addresses every ~15 minutes for privacy.",
        defenseFieldUse = "Used in counter-surveillance (TSCM) to spot unknown tracking tags, rogue IoT dev boards, or BLE spoofing/flood attacks, and in engineering to audit device advertisement intervals. Honest limit: passive reception only — Android does not expose raw encrypted BLE link payloads."
    ),
    BLE_ORIENTATION_LOCATOR(
        title = "3D BLE Spatial Analyzer, Heatmap Globe & Geiger Locator",
        domainTag = "Real-Time 3D Radio Direction Finding (CPU + GPU)",
        feynmanPicture = "Your phone doesn't have a giant spinning radar dish — it has one tiny antenna. So how can you tell which direction a hidden transmitter is? By using YOU as a radio shield! Water in the human body absorbs 2.4 GHz microwaves. As you slowly sweep in a circle holding the phone out, Atlas solves a 256-point 3D probability sphere around your body in under 150 microseconds on the ARMv9 CPU, weighting fresh packets and modeling your torso shadow, while your GPU paints a glowing volumetric 3D heatmap and uncertainty cone pointing straight toward the transmitter.",
        pixelHardware = "Fuses live BLE RSSI packets with Pixel's 9-axis ICM45631 IMU orientation vector into a 256-point Geodesic Fibonacci-Sphere Bayesian solver on the ARMv9 CPU (< 0.15 ms) + 120 Hz hardware-accelerated Compose Canvas volumetric heatmap, uncertainty cone, log-distance range estimator, multipath jitter detector, and linear haptic Geiger motor.",
        readingNumbers = "• Glowing amber/red patches + 3D uncertainty cone (±°) show the highest-probability transmitter direction.\n• Live Turn/Tilt cues guide you onto target; Lock Confidence % climbs as you sweep more angles.\n• Multipath warning fires if RSSI jitters heavily at one fixed heading (wall reflection — step sideways 2 paces).",
        defenseFieldUse = "Classic single-antenna field RDF supercharged with real-time Bayesian spatial estimation for search-and-rescue, lost-tag recovery, and locating hidden 2.4 GHz transmitters indoors. Honest limit: metal walls and furniture bounce microwaves (multipath), so always confirm peaks from two different spots in the room."
    ),
    BLE_GATT_PRO(
        title = "BLE GATT Explorer & Profile Decoder",
        domainTag = "Bluetooth Protocol Inspection · Embedded Audit",
        feynmanPicture = "If BLE advertisements are the cover of a book, GATT (Generic Attribute Profile) is the table of contents inside. Once you connect to a device you own, it organizes its live data into numbered 'drawers' (Services) containing labeled 'index cards' (Characteristics) — like drawer 0x180F holding Battery Level (0x2A19). Instead of staring at raw hex like '57', Atlas translates it straight into 'Battery: 87%'.",
        pixelHardware = "Opens an explicit, read/notify-only BluetoothGatt link over your Pixel's BLE controller and runs Atlas's offline Bluetooth SIG profile decoder (40+ standard services/characteristics, Nordic UART, Flipper Serial, plus UTF-8/integer fallback).",
        readingNumbers = "• UUID 0x180F / 0x2A19: Battery %.\n• 0x180A: Device Info (Manufacturer, Model, Firmware).\n• 0x2A37: Heart Rate (bpm); 0x2A6E/6F/6D: Temp/Humidity/Pressure.\n• Read = pull once; Notify = device pushes live updates automatically.",
        defenseFieldUse = "Essential for IoT hardware engineers and security auditors inspecting what telemetry a wearable, sensor node, or embedded board exposes without encryption. Honest limit: Atlas intentionally never forces pairing or writes arbitrary state to unknown devices."
    ),
    WIFI_SURVEY(
        title = "Wi-Fi Spectrum Analyzer, Channel Advisor & Isolation",
        domainTag = "2.4 / 5 / 6 GHz RF Spectrum Management",
        feynmanPicture = "Wi-Fi channels are lanes on an invisible highway. On 2.4 GHz, there are really only three lanes that don't crash into each other (Channels 1, 6, and 11). If six routers pile onto Channel 6, every packet has to wait in traffic — even if your signal bars look full! Atlas draws every router as a glowing 'hill' showing how wide its lane is (20–320 MHz) and how loud it shouts, then calculates the quietest lane for you.",
        pixelHardware = "Queries your Pixel's tri-band Wi-Fi 7/6E radio via WifiManager scan frames, decodes MAC OUI vendor prefixes offline, tags 802.11mc RTT responders, and lets you isolate any single BSSID to watch its RSSI history.",
        readingNumbers = "• -45 to -60 dBm: strong, clean link.\n• -75 to -85 dBm: weak edge, high retransmissions.\n• Channel width (20/40/80/160/320 MHz): wider = faster peak speed, but eats more lanes and catches more interference.\n• Advisor score (0–100): higher = cleaner channel.",
        defenseFieldUse = "Used in RF site surveys, spotting rogue/evil-twin access points (unexpected BSSID/OUI broadcasting your SSID), and optimizing mesh backhaul placement. Honest limit: Android rate-limits active scans (4 per 2 minutes) and does not expose raw 802.11 monitor-mode packet injection."
    ),
    WIFI_RTT(
        title = "Wi-Fi RTT · 802.11mc Time-of-Flight Ranging",
        domainTag = "Precision RF Positioning · Speed-of-Light Timing",
        feynmanPicture = "Radio waves travel at the speed of light — roughly one foot (30 centimeters) every single nanosecond. Instead of guessing distance from loudness (which walls ruin), Wi-Fi RTT plays a ultra-fast game of ping-pong with compatible routers: your Pixel sends a pulse, the router bounces it right back, and the silicon measures the round-trip time to billionths of a second. Divide by two, multiply by the speed of light — and you have meter-accurate distance indoors where GPS fails!",
        pixelHardware = "Uses Pixel's dedicated IEEE 802.11mc Fine Timing Measurement (FTM) hardware timestamps via WifiRttManager — works without even connecting to the router's Wi-Fi network.",
        readingNumbers = "• Distance (m) ± StdDev (m): typical indoor accuracy is 1–2 meters.\n• Successful/Attempted: how many FTM bursts returned cleanly (e.g. 8/8).\n• Only routers advertising '802.11mc RTT' in the Wi-Fi list will respond.",
        defenseFieldUse = "Indoor tactical navigation, warehouse/hospital asset trilateration, and physical-layer proximity verification (distance bounding). Honest limit: requires 802.11mc-capable APs (like Google Nest Wifi, enterprise Cisco/Aruba/Ubiquiti APs, or Android RTT responders)."
    ),
    LAN_DISCOVERY(
        title = "LAN Device & mDNS Service Discovery",
        domainTag = "Local Network Reconnaissance · Zero-Conf",
        feynmanPicture = "Whenever smart TVs, printers, laptops, and IoT hubs join a Wi-Fi network, most of them politely raise their hand using mDNS (Multicast DNS) and shout 'Hey everyone, I'm a Chromecast!' or 'I'm an SSH server!' This tool listens to those local announcements and checks common service ports across your private subnet so you can map everything sharing your router.",
        pixelHardware = "Uses Android's NsdManager multicast listener (with WifiManager MulticastLock) plus bounded parallel TCP reachability checks over your Pixel's active Wi-Fi interface.",
        readingNumbers = "• Service types (_http._tcp, _ssh._tcp, _airplay._tcp, _googlecast._tcp) reveal what protocols a host advertises.\n• Hostnames and advertised roles are self-reported claims, not cryptographic proof of identity.",
        defenseFieldUse = "Home & field network hygiene — rapidly discovering unauthorized devices, forgotten IoT cameras, or exposed admin consoles on a trusted LAN. Honest limit: devices behind AP client isolation or strict firewalls will stay invisible."
    ),
    TCP_PORT_SCAN(
        title = "Authorized TCP Port Reachability Scanner",
        domainTag = "Network Diagnostics · Transport Layer",
        feynmanPicture = "Think of an IP address as an apartment building and TCP ports (1 to 65,535) as numbered doors inside. Port 80 is usually web (HTTP), 443 is encrypted web (HTTPS), 22 is SSH, 53 is DNS. This tool knocks politely on a range of doors on a host you own and notes whether a door answers ('Open'), slams shut ('Closed/RST'), or stays completely silent behind a firewall ('Timed out').",
        pixelHardware = "Runs bounded, non-blocking Kotlin coroutine TCP connect() probes from your Pixel's network stack with strict IPv4 validation and explicit per-scan authorization.",
        readingNumbers = "• Open: a service completed the TCP 3-way handshake.\n• No connection (RST): host is reachable, port is closed.\n• Timeout: packet dropped by firewall or host unreachable.",
        defenseFieldUse = "Verifying firewall rules, checking whether a homelab service is actually listening, and auditing exposed ports on your own equipment. Always scan only hosts and networks you own or have explicit permission to test."
    ),
    CELLULAR_PRO(
        title = "Cellular LTE / 5G NR Deep PHY Capture & Tower Dossier",
        domainTag = "WWAN RF Engineering · 5G NR / LTE Baseband",
        feynmanPicture = "Your phone is juggling invisible radio beams from cell towers miles away — low frequencies (600–850 MHz) bend around hills and punch through walls like bass, while high frequencies (3.7 GHz C-Band / 28 GHz mmWave) carry firehose data speeds using tightly focused beams. To keep everyone's packets from colliding in mid-air, the tower measures how many microseconds light takes to bounce to your phone and back (Timing Advance) — letting Atlas estimate tower distance from the speed of light! Meanwhile, your Pixel grades the airwaves every few milliseconds (CQI) to tell the tower whether to pack 2 bits per symbol (QPSK) or 8 bits per symbol (256-QAM).",
        pixelHardware = "Taps your Pixel's 5G modem via TelephonyManager, multi-listener TelephonyCallback (CellInfo, SignalStrength, ServiceState, PhysicalChannelConfig, DataActivity, BarringInfo, Satellite NTN), and ConnectivityManager cellular link capabilities — decoding 3GPP TS 36.101/38.104 frequencies and TS 38.214 CQI modulation tables offline.",
        readingNumbers = "• RSRP / CSI-RSRP (dBm): broadcast SSB vs beamformed data-channel power (-75 dBm = under tower; -95 = good; -115 = weak edge).\n• SINR (dB) & CQI (1–15): clarity and live QAM order (CQI 12–15 on Table 2 = 256-QAM; CQI 1–3 = QPSK).\n• Timing Advance: light-speed distance (~150 m/µs on 5G NR; ~78 m/unit on LTE).\n• Carrier Aggregation (CC): total bonded spectrum across primary + secondary carriers (e.g., 4CC 180 MHz).\n• eNB / gNB ID + PCI + TAC: physical tower, directional antenna sector, and tracking area.",
        defenseFieldUse = "RF walk-testing (1-min or 5-min mode), handoff logging, verifying true 5G SA vs NSA and MVNO host towers, inspecting 3GPP access barring/MOCN sharing/femtocells, and watching honest RF security heuristics (legacy 2G/3G downgrades, isolated strong cells with 0 neighbors, or sudden TAC jumps). Honest limit: never accesses IMSI/IMEI/phone numbers; stock Android restricts raw L3 NAS/RRC signaling frames and may gate privileged callbacks like BarringInfo."
    ),
    NFC_READER(
        title = "NFC 13.56 MHz Field Reader & Tag Inspector",
        domainTag = "Near-Field Inductive Coupling · RFID",
        feynmanPicture = "NFC doesn't really shoot radio waves across a room — it acts like the two halves of a tiny transformer! A copper coil inside your Pixel oscillates a 13.56 MHz magnetic field. When you hold a passive keycard or sticker within ~3 centimeters, its tiny coil harvests power straight out of your phone's magnetic field, wakes up a microscopic computer chip with zero battery, and talks back by rhythmically loading the field.",
        pixelHardware = "Drives your Pixel's rear NFC controller in explicit foreground Reader Mode. Automatically parses NDEF records (URLs, text, MIME), identifies NTAG213/215/216 chips from Capability Container bytes, and dumps MifareUltralight memory pages 0–15.",
        readingNumbers = "• Tag ID (UID): 4- or 7-byte hardware identifier (some secure cards randomize UID).\n• Technologies: NfcA (ISO 14443-3A), IsoDep (ISO 14443-4 smartcards), Ndef, MifareUltralight.\n• Pages P00–P15: raw 4-byte EEPROM blocks on ultralight/NTAG tags.",
        defenseFieldUse = "Inspecting access badges, supply-chain NFC stickers, hardware security keys (use metadata-only mode so you don't trigger OTPs), and verifying whether tags are write-locked. Honest limit: cannot crack encrypted MIFARE Classic sectors or extract secure-element secrets."
    ),
    NFC_HCE_VAULT(
        title = "NFC Forum Type 4 HCE Virtual Token Vault",
        domainTag = "Host Card Emulation · ISO 7816-4",
        feynmanPicture = "Normally your Pixel is the reader asking questions. Host Card Emulation (HCE) flips the roles: your Pixel pretends to BE a passive NFC smartcard! When another phone or NFC reader touches the back of your Pixel, Android routes the reader's commands straight to Atlas's software smartcard engine, which serves back your saved NDEF URL, business card, or diagnostic token — completely separate from Google Wallet.",
        pixelHardware = "Registers AtlasHceService under Android's non-payment category=\"other\" for NFC Forum Type 4 NDEF AID (D2760000850101) and Atlas Diagnostic AID (F041544C415301). Strictly rejects all payment/EMV AIDs (SW 6A82) so Google Wallet tap-to-pay is never touched.",
        readingNumbers = "• RX / TX APDU Monitor: watch the live byte-level conversation as a reader selects AID -> reads Capability Container (E104) -> reads your NDEF payload.\n• SW 9000 = command succeeded cleanly.",
        defenseFieldUse = "Cloning non-encrypted NDEF tags (Wi-Fi/URL/text tokens), bridging scanned QR codes to tap-to-share NFC, and testing custom ISO-7816 NFC readers with live APDU telemetry. Honest limit: Android randomizes the HCE UID on every tap, so UID-only legacy door readers cannot be cloned."
    ),
    NFC_APDU_CONSOLE(
        title = "ISO 7816-4 APDU Smartcard Command Console",
        domainTag = "Smartcard Protocol Engineering",
        feynmanPicture = "Smartcards (passports, transit cards, PIV/CAC IDs, YubiKeys) don't speak English — they speak tiny structured telegrams called APDUs (Application Protocol Data Units). Every command is a 4-byte header (Class, Instruction, Param1, Param2) plus optional data, and the card always ends its reply with a 2-byte 'mood ring' called the Status Word (SW1 SW2) telling you whether it understood, succeeded, or needs authentication.",
        pixelHardware = "Transceives raw ISO-DEP (ISO 14443-4) APDU hex frames over Pixel's NFC controller and translates standard ISO-7816 Status Words offline.",
        readingNumbers = "• 9000: OK / Success.\n• 6A82: File or Applet not found.\n• 6982: Security status not satisfied (PIN/auth required).\n• 6D00: Instruction not supported.\n• Read-only SELECT presets safely check if an applet exists without changing tag state.",
        defenseFieldUse = "Embedded smartcard research, verifying which applets (NDEF, PIV, FIDO/U2F, OpenPGP) are present on an authorized hardware token, and debugging custom NFC firmware."
    ),
    NFC_NDEF_WRITER(
        title = "Authorized NDEF Tag Writer",
        domainTag = "NFC Provisioning · Type 2/4 Tags",
        feynmanPicture = "An unlocked NTAG sticker is like a tiny rewritable sticky note that holds 144 to 888 bytes of structured NDEF data. When you hold your own blank or unlocked tag against the Pixel's NFC coil, Atlas formats a valid NFC Forum NDEF record (URI or plain text) and flashes it into the tag's EEPROM memory.",
        pixelHardware = "Uses Android's Ndef.writeNdefMessage() during an active foreground reader session with an explicit confirmation prompt before any write.",
        readingNumbers = "• Writable: true means the tag's lock bits are still open.\n• Max bytes: NTAG213 (~137 B), NTAG215 (~492 B), NTAG216 (~868 B).",
        defenseFieldUse = "Rapidly provisioning physical asset tags, automation triggers, emergency contact tags, or lab test cards in the field."
    ),
    THERMAL_WATTMETER(
        title = "Thermal Multi-Die Thermometer & Live Wattmeter",
        domainTag = "Thermodynamics · Power Forensics",
        feynmanPicture = "Every watt of electricity your phone uses eventually turns into heat — energy can't disappear, it just changes costume! By watching three separate physical thermometers inside your Pixel at once (the IMU die near the mainboard, the barometer die, and the battery pack) alongside real-time Voltage × Current (Watts), you can literally see heat flowing through the chassis in real time and measure how hard any workload or charger is pushing your hardware.",
        pixelHardware = "Reads Pixel's unrestricted Goermicro SPL07003 Baro Die Temp (type 65539), InvenSense ICM45631 IMU Die Temp (type 65538), Battery Pack Thermistor, PowerManager Thermal Headroom & Throttling Thresholds, and BatteryManager current/voltage/cycle counters. Also detects your rear Melexis MLX90632 far-infrared non-contact thermometer and provides 1-tap launch to Pixel Thermometer.",
        readingNumbers = "• Power (W = V × I): idle screen ~1–2 W; heavy load ~5–9 W; USB-PD fast charge +15–35 W IN.\n• ΔT (IMU − Battery): shows whether heat is coming from the SoC/radios (positive) or battery charging (negative).\n• Headroom (0.0 → 1.0+): approaches 1.0 right before thermal throttling kicks in.",
        defenseFieldUse = "Diagnosing rogue background battery drain, verifying USB-PD / Qi charger wattage claims, monitoring SoC thermal budgets during sustained RF/AI workloads, and checking thermal soak. Honest limit: stock Android restricts raw MLX90632 FIR sensor reads to Google's signed Thermometer app."
    ),
    TPU_TRIPLE_BENCH(
        title = "Tensor G5 Triple-Engine TPU Benchmark",
        domainTag = "Edge AI Silicon Telemetry",
        feynmanPicture = "A normal CPU thinks like one brilliant professor solving math problems one line at a time. A TPU (Tensor Processing Unit) is a stadium full of thousands of tiny calculators doing matrix multiplications all in the exact same clock tick! This benchmark fires all three of Atlas's AOT-compiled INT8 neural networks (RF Brain, Ultrasonic, Vibration) back-to-back on your Tensor G5 NPU so you can measure real-world latency, throughput, and battery current draw — then powers the TPU right back down to 0.00 mW.",
        pixelHardware = "Loads atlas_rf_brain_g5.tflite, atlas_audio_g5.tflite, and atlas_vib_g5.tflite onto Tensor G5 (buenos_b0) via LiteRT 2.3.2 NPU runtime (single DISPATCH_OP partition each), measures p50/p95 ms + ΔI mA, and calls close() on all three.",
        readingNumbers = "• p50 ~0.9–1.5 ms means ~700–1,000 neural inferences per second.\n• p95 shows worst-case tail latency (DVFS ramp / scheduling).\n• '0.00 mW idle' confirms zero background power leak after completion.",
        defenseFieldUse = "Validating real-time edge-AI inference budgets on tactical mobile silicon — proving a device can classify RF, acoustic, and seismic anomalies at ~1 kHz with zero cloud connectivity."
    ),
    ACOUSTIC_TPU(
        title = "0–24 kHz Ultrasonic & Acoustic Tensor G5 TPU",
        domainTag = "Acoustic SIGINT · Ultrasonic Tracking",
        feynmanPicture = "Human ears fade out around 16–18 kHz, but your Pixel's microphones hear cleanly all the way up to 24,000 vibrations per second! Retailers, smart-TV ad trackers, and cross-device beacons sometimes hide inaudible 'dog-whistle' tones between 18 and 22 kHz to link devices together silently. Atlas chops sound into 64 frequency slices with a Fast Fourier Transform (FFT) and feeds them to a dedicated Tensor G5 TPU model that catches ultrasonic beacons, DTMF phone tones, FSK chirps, and power-supply coil whine in ~1 ms.",
        pixelHardware = "Streams 48 kHz UNPROCESSED 16-bit PCM from Pixel's MEMS mics into RAM only (never writes audio to disk), computes a 2048-point Hann FFT, and runs atlas_audio_g5.tflite on Tensor G5 NPU.",
        readingNumbers = "• Purple zone (right side of chart): 18–22 kHz ultrasonic band.\n• Peak Hz & dBFS: strongest frequency and loudness relative to full scale (0 dBFS = max).\n• Coil whine typically sits at 10–17 kHz; DTMF phone tones pair two frequencies between 697 and 1633 Hz.",
        defenseFieldUse = "Counter-surveillance detection of hidden ultrasonic cross-device tracking beacons (SilverPush-style), diagnosing failing switching power supplies via ultrasonic whine, and acoustic telemetry decoding."
    ),
    GNSS_SKYPLOT(
        title = "GNSS Dual-Frequency L1 / L5 Satellite Skyplot",
        domainTag = "PNT (Positioning, Navigation & Timing)",
        feynmanPicture = "Twenty thousand kilometers above your head, dozens of satellites carrying atomic clocks are broadcasting the exact time down to billionths of a second. Your phone listens to four or more of them at once: by seeing how slightly 'late' each satellite's radio timestamp arrives, it triangulates your exact spot on Earth! Dual-frequency L5/E5a signals have a much sharper pulse shape than legacy L1, which lets your Pixel shrug off urban canyon reflections and resist spoofing far better.",
        pixelHardware = "Wakes Pixel's multi-constellation dual-frequency GNSS receiver (GPS, Galileo, GLONASS, BeiDou, QZSS, NavIC) via active GPS_PROVIDER updates + GnssStatus.Callback, plotting real azimuth/elevation on a polar horizon chart.",
        readingNumbers = "• Center of circle = straight overhead (90° zenith); outer ring = horizon (0°).\n• Solid dot = actively used in fix; highlighted color = L5/E5a dual-frequency lock.\n• C/N0 (dB-Hz): signal quality — <20 is faint/indoors, 30–40 is strong outdoors, >45 is pristine open sky.",
        defenseFieldUse = "PNT integrity monitoring: spotting GNSS jamming (all C/N0 suddenly crashing across constellations) or basic spoofing (unnatural identical C/N0 across every satellite, or sudden elevation anomalies), plus verifying clear skyview for precision timing."
    ),
    UNIFIED_RANGING(
        title = "Android 17 Unified Ranging (BLE 6.0 CS · UWB · RTT)",
        domainTag = "Next-Gen Centimeter Precision Ranging",
        feynmanPicture = "Knowing 'how loud' a signal is only tells you rough distance. Modern flagship radios measure distance directly from wave physics! Ultra-Wideband (UWB) fires razor-thin nanosecond radio pulses to measure distance within centimeters AND angle-of-arrival (AoA) using multiple antennas. Bluetooth 6.0 Channel Sounding hops across dozens of frequencies and measures tiny wave-phase shifts to range sub-meter over regular BLE!",
        pixelHardware = "Queries Android 17's native android.ranging.RangingManager directly for live hardware & regulatory status of BLE_CS (security levels), UWB (channels 5/9, Az/El AoA, DL-TDoA, min interval), Wi-Fi STA RTT, Wi-Fi NAN RTT, and Wi-Fi PD.",
        readingNumbers = "• ENABLED = radio silicon and country regulatory domain are ready.\n• UWB Az-AoA / El-AoA = hardware can measure both horizontal and vertical angle to a target.\n• BLE CS L1/L4 = cryptographic security tiers preventing relay attacks on car/door keys.",
        defenseFieldUse = "Auditing anti-relay secure-ranging readiness (preventing key-fob relay theft), verifying UWB regulatory state when traveling across countries, and surveying next-gen PNT hardware capabilities."
    ),
    WIFI_AWARE_NAN(
        title = "Wi-Fi Aware (NAN) Zero-Router Peer Discovery",
        domainTag = "Off-Grid Peer-to-Peer Mesh RF",
        feynmanPicture = "Most Wi-Fi requires a router in the middle — if the power grid or cell towers go down, regular Wi-Fi stops. Wi-Fi Aware (Neighbor Awareness Networking) lets phones synchronize their internal clocks into tiny 'discovery windows' directly in the air, wake up together for a few milliseconds, spot nearby peers, and exchange short messages or high-speed links with ZERO router, ZERO cell tower, and ZERO internet!",
        pixelHardware = "Attaches directly to Pixel's Wi-Fi Aware baseband (up to 8 publish + 8 subscribe sessions, 8 data paths, InstantComm & Pairing), simultaneously publishing and subscribing on 'atlas_nan_diag' with direct P2P sendMessage().",
        readingNumbers = "• Pub/Sub max 8/8: concurrent discovery channels supported by your Pixel Wi-Fi silicon.\n• Distance (m): when supported by peer, NAN can even estimate peer range.",
        defenseFieldUse = "Disaster/off-grid team discovery, local peer-to-peer tactical beacon exchange without infrastructure, and testing router-less mesh communications."
    ),
    BLE_BEACON_SANDBOX(
        title = "BLE Diagnostic Beacon Sandbox",
        domainTag = "Controlled RF Test Emitter",
        feynmanPicture = "To test a radio receiver or train yourself on Direction Finding, you need a known, predictable signal you control. This tool turns your Pixel into a safe, non-connectable Bluetooth lighthouse using the official Bluetooth SIG 'Test Manufacturer ID' (0xFFFF) with custom Major/Minor numbers, automatically shutting itself off after 60 seconds.",
        pixelHardware = "Uses BluetoothLeAdvertiser at balanced foreground power, broadcasting a standards-compliant non-connectable diagnostic payload.",
        readingNumbers = "• Major / Minor: 16-bit IDs you set so a second phone running Atlas can recognize your exact test beacon immediately.\n• Auto-stops after 60 seconds or when leaving Lab.",
        defenseFieldUse = "Calibrating your own BLE scanners, testing signal attenuation through walls/Faraday bags, and practicing RDF body-shadowing drills with a friend."
    ),
    ACOUSTIC_SPL_RT60(
        title = "Sound Level Meter (dB SPL) & Room RT60 Echo Sonar",
        domainTag = "Acoustics · Architectural Reverberation",
        feynmanPicture = "Sound is tiny pressure ripples in air. Because human ears span an enormous range from a leaf falling to a jet engine, we measure sound on the logarithmic decibel (dB) scale — every +10 dB sounds roughly twice as loud, and carries 10× the acoustic energy! When you clap sharply, sound bounces off every wall until it fades away. RT60 is how long it takes that echo to drop by 60 dB: a carpeted studio dies in 0.2 seconds; a concrete bunker rings for 2+ seconds.",
        pixelHardware = "Samples Pixel's 48 kHz UNPROCESSED MEMS microphone in RAM only, converts RMS amplitude to approximate dB SPL, tracks Min/Avg/Peak Hold, and detects >18 dB clap impulses to extrapolate T20 decay into RT60.",
        readingNumbers = "• 30–40 dB: quiet room.\n• 60 dB: normal speech.\n• 85+ dB: sustained exposure risks hearing damage.\n• RT60 < 0.35s = acoustically dead/treated; 0.4–0.7s = living room; >1.4s = hard reflective hall.",
        defenseFieldUse = "Environmental noise compliance, evaluating room acoustics for clean voice/comms intel (high RT60 destroys speech clarity), and spotting mechanical noise floor changes. Honest limit: phone mics aren't NIST-calibrated Class-1 meters (±3–5 dB typical)."
    ),
    COMPASS_CLINOMETER(
        title = "360° Magnetic / True-North Compass & Clinometer",
        domainTag = "Land Navigation · Azimuth Telemetry",
        feynmanPicture = "Earth is a giant bar magnet, so a tiny Hall/AMR magnetic sensor inside your Pixel feels which way the planet's invisible field lines point. One catch: Magnetic North isn't quite True Geographic North! The angle between them (Magnetic Declination) changes depending on where you stand on Earth. Once GNSS knows your coordinates, Atlas uses NASA/NOAA's World Magnetic Model (GeomagneticField) to automatically compute True North — and warns you if nearby steel or wiring is bending the compass needle.",
        pixelHardware = "Fuses Pixel's MEMSIC MMC5616 3-axis magnetometer with the ICM45631 gyroscope/accelerometer via Android's Rotation Vector sensor for tilt-compensated 360° heading + Pitch/Roll clinometer.",
        readingNumbers = "• 0°/360° = North, 90° = East, 180° = South, 270° = West.\n• Normal Earth |B| is 25–65 µT; readings below 18 µT or above 85 µT trigger the magnetic distortion warning.\n• Lock Bearing gives live Left/Right turn guidance to stay on a target azimuth.",
        defenseFieldUse = "Field navigation, aiming directional RF/satellite/microwave antennas onto exact azimuth & elevation angles, and logging bearing lines to distant landmarks."
    ),
    PROXIMITY_TRIPWIRE(
        title = "Proximity & Motion Tripwire + Kelvin Color Temp (CCT)",
        domainTag = "Physical Security · Optical Photometry",
        feynmanPicture = "Two clever sensors working together: First, an invisible infrared proximity beam under your screen glass notices the instant anything passes within a few centimeters — combined with your 400 Hz accelerometer, your Pixel becomes a silent tamper & doorway tripwire that logs exact timestamps if anyone moves your gear or crosses the sensor. Second, the RGB color sensor measures the ratio of red, green, and blue light hitting the glass and calculates its 'blackbody temperature' in Kelvin — like how glowing iron turns from warm orange (2700K) to blue-white (6500K).",
        pixelHardware = "Combines Pixel's AMS TMD3743 Proximity (type 8), TMD3743 RGB Color (type 65544), and InvenSense ICM45631 Linear Acceleration with McCamy's cubic CIE chromaticity equation.",
        readingNumbers = "• 2700–3200K: Warm incandescent / cozy LED.\n• 4000K: Neutral office LED/fluorescent.\n• 5500–6500K: Daylight sun or cool monitor backlight.\n• Motion trigger fires above 1.8 m/s² acceleration.",
        defenseFieldUse = "Unattended equipment tamper detection in hotel rooms/field sites, doorway passage counting, and verifying lighting spectrum / color matching for photography or optical lab tests."
    ),
    VIBRATION_TPU(
        title = "400 Hz Seismometer, Vibration FFT & Tensor G5 TPU",
        domainTag = "MASINT · Seismic & Mechanical Signatures",
        feynmanPicture = "Inside your Pixel sits a microscopic silicon weight suspended on tiny springs (a MEMS accelerometer). When you set your phone on a desk, car hood, HVAC unit, or server rack, vibrations shake that weight up to 400 times a second. An FFT splits that wiggle into pure frequencies (Hz × 60 = RPM of a spinning motor or fan!). Then Atlas's 3rd Tensor G5 TPU model looks at the full spectrum and impulse sharpness (crest factor) to tell a steady 3,600 RPM motor apart from footsteps, engine idle, bearing roughness, or a sharp knock.",
        pixelHardware = "Streams Pixel's high-rate InvenSense ICM45631 IMU (200–400 Hz) into a 256-point Hann FFT, extracts 64 spectral + kinematic features, and classifies them on Tensor G5 NPU (atlas_vib_g5.tflite) in ~1 ms.",
        readingNumbers = "• Hz & RPM: dominant mechanical oscillation rate (e.g. 60 Hz = 3,600 RPM).\n• RMS (m/s²): continuous vibration intensity; Peak (g): hardest shock (1 g = Earth gravity).\n• Anomaly % vs Rotational %: separates smooth spinning machinery from impacts or worn bearings.",
        defenseFieldUse = "Measurement & Signature Intelligence (MASINT) — predictive maintenance on pumps/fans/generators, vehicle engine-idle detection, structural tremor monitoring, and precision spirit-level alignment."
    ),
    IR_CAMERA_DETECTOR(
        title = "Near-IR (940 nm) Remote & Hidden-IR-LED Detector",
        domainTag = "Electro-Optical Counter-Surveillance (TSCM)",
        feynmanPicture = "Your eyes can only see light wavelengths from about 400 nm (violet) to 700 nm (deep red). TV remotes and night-vision security cameras shine bright 'invisible flashlights' at 850–940 nm (Near-Infrared). Silicon camera chips naturally see up to ~1,000 nm — phones put an IR-cut glass filter over the lens, but a tiny sliver of bright 940 nm light still leaks through (especially on front selfie cameras!), showing up as a flickering pinkish-purple hotspot.",
        pixelHardware = "Opens Pixel's Front or Rear camera via Camera2 YUV_420_888 at low resolution in RAM only (zero photos saved), scores frame-to-frame localized luminance flicker + purple/magenta UV chroma leakage, and renders a live 24×18 hotspot heatmap.",
        readingNumbers = "• Bright yellow/magenta cell + crosshair = strongest localized hotspot.\n• IR Flicker Pulse (>28%): catches 38 kHz pulsed TV/AC remote LEDs.\n• Tip: test it by pointing any TV remote at the Front Camera and holding a button!",
        defenseFieldUse = "Quick TSCM room sweep in dim/dark rooms to spot active night-vision IR illuminators, hidden pinhole cameras using 850/940 nm LEDs, or verify whether an IR remote/emitter is actually firing. Honest limit: passive cameras with no IR LEDs won't glow."
    ),
    EMF_MAGNETOMETER(
        title = "3-Axis Magnetometer · EMF & Coil Detector",
        domainTag = "Magnetometry · Hidden Electronics & Wiring",
        feynmanPicture = "Every wire carrying electrical current wraps itself in an invisible doughnut of magnetic force, and every speaker, motor, relay, wireless charger, or steel stud bends Earth's steady ~45 µT magnetic blanket. Tap 'Zero baseline' to subtract Earth's background field — now your Pixel acts like a sensitive magnetic stethoscope that ticks faster via Geiger haptics whenever you sweep near hidden magnets, power transformers, live DC currents, or concealed speaker/mic coils.",
        pixelHardware = "Streams Pixel's 3-axis MEMSIC MMC5616 Magnetometer at 100 Hz (X, Y, Z in microtesla µT), computes total field magnitude |B| = √(X²+Y²+Z²), tracks Δ|B| from your zeroed baseline, and drives proportional haptic clicks.",
        readingNumbers = "• ~25–65 µT: normal Earth background.\n• Δ|B| 15–40 µT: mild anomaly (wall stud, laptop edge, small magnet).\n• Δ|B| > 80 µT: strong ferromagnetic object, speaker coil, power supply, or magnet inches away.",
        defenseFieldUse = "Finding wall studs/rebar/screws, detecting hidden magnetic mounts (like magnetic GPS trackers under vehicles), verifying wireless charging coils, and locating hidden speakers or powered electronics."
    ),
    OPTICAL_BARO_ENV(
        title = "VD6282 Rear Spectral, TMD3743 Color & Barometer",
        domainTag = "Environmental Physics · Barometric Altimetry",
        feynmanPicture = "You live at the bottom of an ocean of air! Every time you climb one flight of stairs (~3 meters), there is slightly less air pressing down on your phone — about 0.35 hPa less pressure. Your Pixel's barometer is so sensitive it can detect raising your arm from waist to head! Meanwhile, the hidden rear STMicro VD6282 light sensor (built to stop camera banding under flickering LEDs) and front TMD3743 RGB sensor let you probe ambient light intensity and modulation directly.",
        pixelHardware = "Unlocks four unrestricted Pixel vendor sensors (zero permissions): STMicro VD6282 Rear Light (type 65545), AMS TMD3743 Color (65544) & Lux (5), Goermicro SPL07003 Barometer (6) + Die Temp (65539), and ICM45631 Gyro Temp (65538).",
        readingNumbers = "• 1013.25 hPa = standard sea-level pressure; dropping pressure often signals an incoming storm.\n• Zero floor (Δh=0): locks your current floor as 0.00 m so you can measure exact floor-to-floor elevation change.\n• Rear Optical hint detects steady vs modulated/flickering light sources.",
        defenseFieldUse = "Indoor multi-story altitude tracking (knowing which floor of a building you're on where GPS fails), weather trend monitoring, and optical flicker/ambient light profiling."
    ),
    FIELD_NOTEBOOK(
        title = "RF & Sensor Field Snapshot Notebook",
        domainTag = "Tactical Logging · Evidence Documentation",
        feynmanPicture = "In real field engineering, a measurement you didn't write down might as well never have happened. Instead of juggling screenshots across five tabs, one tap freezes a clean, structured timestamped record of every live sensor — temperatures, wattage, Wi-Fi PHY, GNSS coordinates, EMF, barometer, compass, vibration, and SPL — ready to paste as Markdown or JSON, or cryptographically sign with Titan M2.",
        pixelHardware = "Persists up to 50 snapshots locally in app-private storage (zero cloud upload, zero backup) and integrates directly with TitanM2HardwareEngine for ECDSA hardware signing.",
        readingNumbers = "• Copy Markdown: clean human-readable report for docs/tickets.\n• Copy JSON: machine-readable structured array for Python/Jupyter analysis.\n• Sign Field Snapshot (in Titan M2 Suite): attaches a tamper-evident hardware signature.",
        defenseFieldUse = "Maintaining chain-of-custody style site-survey logs, RF baseline comparisons over time, and reproducible hardware test reports."
    ),
    QR_NFC_BRIDGE(
        title = "QR / Barcode Scanner, Generator & NFC Bridge",
        domainTag = "Optical Data Encoding · Cross-Medium Bridge",
        feynmanPicture = "A QR code is just binary zeros and ones painted as black and white squares with built-in Reed-Solomon error correction (so up to 30% can be scratched off and it still reads!). Atlas reads QR codes & industrial barcodes in RAM, unpacks hidden fields inside Wi-Fi QRs and 2FA OTP links, generates fresh QR codes on screen, and bridges optical→radio: one tap clones any scanned QR directly into your NFC HCE Vault (or Titan M2 2FA)!",
        pixelHardware = "Uses Pixel's rear camera via Camera2 YUV_420_888 luma plane fed straight into pure-Java ZXing Core (RAM-only, zero saved images) + Compose Canvas QR matrix renderer.",
        readingNumbers = "• Supports QR, Code128, Code39, EAN-13/8, UPC-A, DataMatrix, PDF417, Aztec.\n• Wi-Fi QR (WIFI:T:WPA;S:...;P:...) reveals exact SSID, encryption & passphrase before joining.\n• otpauth://totp/... shows an instant 'Import to Titan M2 2FA' button.",
        defenseFieldUse = "Safely inspecting unknown QR codes BEFORE opening links (anti-quishing), auditing Wi-Fi guest QR credentials, cloning physical QR labels into NFC tap tokens, and offline air-gapped key/public-key transfer."
    ),
    USB_AUDIO_INSPECTOR(
        title = "USB-C Peripherals & Audio / MIDI Route Inspector",
        domainTag = "Hardware Bus & I/O Forensics",
        feynmanPicture = "Every time you plug something into USB-C or connect Bluetooth audio, the hardware introduces itself with a Vendor ID (VID), Product ID (PID), and Device Class — like a passport saying 'I'm an Audio DAC' vs 'Wait, why is this charging cable claiming to be a USB Keyboard (HID)?!' This passive inspector lists every USB-C peripheral, audio sink/source, and MIDI port your Pixel sees.",
        pixelHardware = "Passively queries Android's UsbManager, AudioManager (all input/output endpoints & sample rates), and MidiManager with zero runtime permissions.",
        readingNumbers = "• VID:PID (hex): 4-digit vendor & product IDs (e.g., 18D1 = Google).\n• USB Class HID on a 'charger' or 'flash drive' is a classic BadUSB red flag!\n• [IN] / [OUT] / [I/O] shows exact active audio routes and kHz rates.",
        defenseFieldUse = "Spotting suspicious USB-C HID injection cables/adapters, verifying USB-C audio DAC sample rates, and auditing active Bluetooth/wired microphone routing."
    ),
    TITAN_M2_SUITE(
        title = "Titan M2 StrongBox Hardware Security Suite",
        domainTag = "Hardware Security Module (HSM) · KeyMint 3.0",
        feynmanPicture = "Inside your Pixel 10 Pro XL sits a completely separate, tamper-resistant mini-computer called Titan M2 — think of it like a bank vault with a tiny mail slot. You can ask Titan M2 to invent a secret key inside the vault, and it will NEVER let the key come out. Instead, you slip a document through the slot to be encrypted (AES-256-GCM), signed (ECDSA), turned into a 6-digit 2FA code (HMAC-SHA1), or combined with a friend's public key (ECDH) — and only the finished result slides back out! Even Google's factory certificate inside the chip proves your phone's bootloader and OS are verified (GREEN).",
        pixelHardware = "Talks directly to Google's discrete Titan M2 StrongBox coprocessor (android.hardware.strongbox_keystore=300) via AndroidKeyStore KeyMint 3.0. Protected by a 1-time 2-hour BiometricPrompt unlock session, dynamic FLAG_SECURE anti-capture while secrets/2FA are visible, 30s clipboard auto-wipe, 1-tap Quick-Lock Panic, and ATLS1 AES-256-GCM envelope encryption for local files.",
        readingNumbers = "• 14-Point Attest checks: 11 GrapheneOS-inspired hardware checks (32B nonce echo, full X.509 signatures, StrongBox ↔ TEE cross-check, GENERATED origin, AVB vbmeta hash, KeyMint [724] moduleHash, App ID [709], patch coherence & TOFU pin) + 3 Amnesty MVT-inspired sandboxed OS triage checks (Settings tamper flags, active Accessibility/Device Admins, visible su & /proc/self/maps).\n• Honest scope: never claims full MVT forensic coverage — unrooted apps cannot read dumpsys, SMS/Chrome DBs, or SELinux enforce; export the Portable Bundle or run off-device mvt-android check-bugreport for full forensics.",
        defenseFieldUse = "Hardware-backed credential storage, verifiable hardware-attested field evidence, phishing-resistant hardware TOTP, OpenSSH P-256 device identity, and zero-trust P2P ECDH key exchange."
    ),
    NETWORK_TOOLKIT(
        title = "Wi-Fi 7/6E PHY · Ping · DNS · LAN /24 Sweeper",
        domainTag = "NetOps & Link-Layer Telemetry",
        feynmanPicture = "A Wi-Fi link has two layers: the physical radio bridge (how fast symbols fly through the air in Mbps, MHz, and Wi-Fi 7 Multi-Link channels) and the IP highway running across it (your IP, gateway router, DNS phonebook, and round-trip ping latency). Jitter is how much your ping wobbles from packet to packet — low jitter matters far more for smooth calls and live control links than raw download speed!",
        pixelHardware = "Reads live WifiInfo (802.11be/ax/ac, associated MLO links, TX/RX PHY speeds, RSSI), ConnectivityManager LinkProperties (IPv4/IPv6, Gateway, DNS, MTU), and executes parallel ICMP/TCP RTT probes across private RFC-1918 /24 subnets.",
        readingNumbers = "• Ping < 5 ms to Gateway = healthy Wi-Fi; > 30 ms to Gateway = Wi-Fi interference/bufferbloat.\n• Jitter < 5 ms = rock-solid link.\n• LAN /24 Sweep discovers live neighbors even if they don't advertise mDNS.",
        defenseFieldUse = "Rapidly diagnosing Wi-Fi vs ISP slowdowns (Ping Gateway vs 1.1.1.1), checking DNS hijacking/resolvers, confirming Wi-Fi 6E/7 PHY negotiation, and mapping active hosts on a local network."
    ),
    TITAN_CRYPTO_TOOLS(
        title = "Titan M2 Quick HSM Test, True-RNG & Offline Hasher",
        domainTag = "Applied Cryptography · Entropy & Digests",
        feynmanPicture = "A cryptographic hash (like SHA-256) is a one-way digital blender: drop in a password, file, or message and you get a unique 64-character hex fingerprint. Change even ONE single letter, and the entire fingerprint scrambles completely — making it impossible to forge or reverse! Combined with hardware-seeded randomness (SecureRandom) and a 1-tap Titan M2 ECDSA check, this is your pocket crypto workbench.",
        pixelHardware = "Runs an ephemeral EC P-256 StrongBox self-test (auto-deleted immediately), pulls OS/hardware CSPRNG entropy for 24-char passwords / 256-bit hex keys / UUIDs, and computes SHA-256, SHA-512, and Base64 completely offline.",
        readingNumbers = "• SHA-256 = 64 hex chars (256 bits).\n• 256-bit random hex key has 2²⁵⁶ possibilities — more than atoms in the observable universe.\n• Base64 is encoding (reversible), NOT encryption.",
        defenseFieldUse = "Generating unguessable pre-shared keys / Wi-Fi passphrases offline, verifying checksums, encoding payloads, and quick-checking StrongBox HSM health."
    ),
    SIGNAL_GENERATOR(
        title = "48 kHz Audio / Ultrasonic / DTMF Function Generator",
        domainTag = "Waveform Synthesis · Acoustic Testing",
        feynmanPicture = "Every musical note, modem chirp, or telephone button press is just a mathematical wave vibrating a speaker cone back and forth. A Sine wave is one pure frequency; a Square wave snaps sharply between high and low, packing rich odd harmonics (3×, 5×, 7×). A telephone keypad (DTMF) plays two exact notes simultaneously — one row frequency + one column frequency — so switching equipment can decode every digit even over noisy lines!",
        pixelHardware = "Synthesizes real-time 48 kHz 16-bit PCM waveforms directly into Android's AudioTrack from 20 Hz sub-bass up to 21 kHz ultrasonic, plus a full 16-key telecom DTMF matrix (including military/priority A–D keys!).",
        readingNumbers = "• 440 Hz = concert A4.\n• 19,500 Hz = inaudible ultrasonic test tone (try detecting it with Atlas's Acoustic TPU on a second phone!).\n• DTMF A/B/C/D = historic Autovon / telecom control tones.",
        defenseFieldUse = "Testing microphone/speaker frequency response, verifying ultrasonic beacon detectors, diagnosing speaker rattle/resonance, and generating clean DTMF test tones for radio repeaters and IVR hardware."
    ),
    OPTICAL_MORSE_TX(
        title = "Rear LED Optical Flash Morse Transmitter",
        domainTag = "Free-Space Optical Signaling · Visual Comms",
        feynmanPicture = "When radio bands are jammed, monitored, or dead, light still travels straight across miles of dark night air at 300,000 km/s! Morse code encodes every letter into short pulses ('dits') and 3× longer pulses ('dahs'). Using the classic PARIS timing standard, 12 Words Per Minute means each dot flashes for exactly 100 milliseconds — clean, machine-readable, and visible line-of-sight.",
        pixelHardware = "Modulates your Pixel's high-output rear camera LED flash directly via CameraManager.setTorchMode() with coroutine timing (requires zero camera permission!).",
        readingNumbers = "• 8 WPM (150 ms dit): easy for humans to read visually.\n• 12 WPM (100 ms dit): standard field pace.\n• 18 WPM (66 ms dit): rapid optical burst.",
        defenseFieldUse = "RF-silent line-of-sight emergency signaling (SOS), off-grid visual beacon drills, and testing optical light/flicker sensors like Atlas's own VD6282 rear optical monitor."
    ),
    PIXEL_SILICON_PROBE(
        title = "Pixel Silicon & Radio Capability Inventory",
        domainTag = "Platform Hardware Reconnaissance",
        feynmanPicture = "Think of this as lifting the hood of your Pixel 10 Pro XL to read every stamp on the engine block. Instead of guessing from marketing specs, Atlas asks Android's PackageManager, SensorManager, and PowerManager directly which physical radios, security chips, hypervisors, and vendor sensors are actually wired up and alive on this exact build.",
        pixelHardware = "Audits all 43 physical sensors, thermal status/headroom, and 9 flagship feature flags: BT 6.0 Channel Sounding, UWB, Thread/802.15.4, Wi-Fi Aware & RTT, Titan M2 StrongBox & NFC eSE, HCE + HCE-F, VD6282 Rear Spectral, MLX90632 FIR Thermo, and Android Virtualization Framework (pKVM).",
        readingNumbers = "• ✓ = hardware feature present and declared by OS.\n• Thermal Nominal (0) = cool & unthrottled; Headroom < 1.0 means thermal budget remaining.",
        defenseFieldUse = "Instant platform capability verification before a field test — confirming exact silicon, radio generations, and virtualization/HSM support on any Android device."
    ),
    BLUE_TEAM_TLS(
        title = "TLS / X.509 Certificate & Cipher Auditor",
        domainTag = "Blue-Team Transport Cryptography",
        feynmanPicture = "Before your browser ever sends a password, it performs a secret mathematical handshake called TLS. The server hands over a digital passport (an X.509 certificate) signed by a trusted authority and agrees on a scrambling recipe (a cipher suite). If the server still accepts ancient TLS 1.0, uses non-forward-secret ciphers, or lets its passport expire, eavesdroppers gain leverage. Atlas runs a pure read-only handshake and grades the exact math negotiated on the wire.",
        pixelHardware = "Opens a standard SNI-enabled Android Conscrypt/BoringSSL SSLSocket handshake on port 443 (or custom port), extracts peer X.509 certificates, public key bit-lengths, SANs, and SHA-256 fingerprint, then closes immediately without sending application payloads.",
        readingNumbers = "• Protocol: TLSv1.3 = modern gold standard; TLSv1.2 = acceptable with ECDHE+GCM; <1.2 = deprecated.\n• AEAD + PFS: GCM or ChaCha20-Poly1305 with ephemeral keys protects past recordings even if a server key leaks later.\n• Days Remaining: <21 days means automated certificate renewal may be broken.",
        defenseFieldUse = "Auditing your own servers, homelab reverse proxies, and APIs for expiring certs, missing intermediate chains, weak RSA/SHA-1 keys, and TLS 1.3 readiness before outages or security audits."
    ),
    BLUE_TEAM_HTTP_OWASP(
        title = "HTTP Security Header & OWASP Posture Auditor",
        domainTag = "Blue-Team Web Defense · OWASP",
        feynmanPicture = "Every time a web server answers your browser, it sends invisible instruction slips called HTTP response headers. Those headers tell the browser how to defend you: 'Never downgrade me to plain HTTP' (HSTS), 'Only run scripts from these exact origins' (CSP), 'Never trap me inside an invisible clickjacking frame' (X-Frame-Options), and 'Lock session cookies so JavaScript cannot steal them' (HttpOnly + Secure). Atlas checks those exact defensive seatbelts.",
        pixelHardware = "Performs a safe, read-only GET request via Android's HttpURLConnection (following up to 5 redirects to verify HTTP→HTTPS upgrades) and grades response headers against OWASP secure-header benchmarks.",
        readingNumbers = "• Grade A+/A (88–100): HSTS, strict CSP, clickjacking defense, nosniff, and hardened cookies in place.\n• WARN: missing HSTS/CSP/XFO or cookies lacking Secure/HttpOnly.\n• NOTE: optional hardening like Permissions-Policy, Referrer-Policy, or removing X-Powered-By banners.",
        defenseFieldUse = "Blue-team hardening checks on websites, dashboards, and web apps you own or are authorized to assess — catching missing XSS/clickjacking/SSL-strip defenses in seconds from your phone."
    ),
    BLUE_TEAM_DNS_HYGIENE(
        title = "DNS Security & Domain Hygiene Inspector (DoH)",
        domainTag = "Blue-Team Email & Domain Defense",
        feynmanPicture = "Email spoofing works because the original internet had no return-address check — anyone could write your domain on the envelope. Modern defenders publish three public rulebooks inside DNS: SPF ('only these mail servers may send for us'), DMARC ('reject or quarantine fakes that fail SPF/DKIM'), and CAA ('only these Certificate Authorities are allowed to mint HTTPS certificates for our domain'). Atlas reads all three over encrypted DNS-over-HTTPS.",
        pixelHardware = "Queries Cloudflare/Google DNS-over-HTTPS (RFC 8484 JSON) over HTTPS from your Pixel for A, AAAA, MX, NS, TXT (SPF), _dmarc TXT, and CAA records while checking the resolver's DNSSEC Authenticated Data (AD) bit.",
        readingNumbers = "• SPF -all = strict hardfail; ~all = softfail; +all = dangerously wide open.\n• DMARC p=reject / p=quarantine = enforced anti-spoofing; p=none = monitoring only.\n• CAA present = blocks rogue certificate issuance; DNSSEC AD=1 = cryptographically signed DNS.",
        defenseFieldUse = "Rapidly auditing domains you manage for phishing/spoofing exposure, missing DMARC enforcement, unauthorized CA exposure, and DNSSEC/IPv6 readiness."
    ),
    BLUE_TEAM_OFFLINE_POSTURE(
        title = "Offline Blue-Team Workbench (Pixel Posture, JWT & Entropy)",
        domainTag = "Endpoint Hardening & Token Hygiene",
        feynmanPicture = "Three everyday defense checks that never touch the internet: (1) auditing your own Pixel's lock, patch level, Private DNS, Titan M2 StrongBox, and ADB exposure; (2) opening up JWT login tokens — which are merely Base64-encoded, NOT encrypted! — to spot expired tokens, missing expiration dates, or the infamous 'alg: none' bypass bug; and (3) measuring true mathematical entropy bits of a passphrase in RAM so you see how length beats clever substitutions.",
        pixelHardware = "Runs 100% locally on your Pixel CPU using Android KeyguardManager, ConnectivityManager LinkProperties (Private DNS/VPN), PackageManager (StrongBox), Base64URL decoding, and Shannon information-entropy math. Passphrases stay masked in volatile RAM only.",
        readingNumbers = "• Pixel Posture Grade A/B: StrongBox active, screen lock set, Private DNS encrypted, ADB off when traveling.\n• JWT: never put passwords/secrets in payload; always require 'exp' and reject 'alg: none'.\n• Entropy: <40 bits = crackable offline; >72 bits = strong; >95 bits = passphrase-grade.",
        defenseFieldUse = "Personal OPSEC hardening before travel, debugging auth tokens offline without pasting secrets into sketchy web decoders, and verifying passphrase strength locally."
    ),
    SECURITY_DOSSIER(
        title = "Security & Trust Dossier (Paranoia HUD & App TX/Net Lock)",
        domainTag = "Runtime Self-Integrity · Scoped Threat Boundaries",
        feynmanPicture = "Real engineering discipline means knowing — and proving — exact boundaries instead of making vague security claims. This dashboard audits Atlas live: build debuggability, Linux TracerPid, virtual capture displays, user MITM CAs, live ATLS1/SQLCipher encryption, an HMAC-SHA256 chained audit trail, and an App TX/Net Lock verified against the Android kernel's own per-UID TrafficStats egress counter. It also states its exact failure modes openly: an app switch is NOT a hardware air-gap unless OS Airplane Mode is also enabled.",
        pixelHardware = "Audits /proc/self/status TracerPid, DisplayManager virtual displays, Android 14+ ScreenCaptureCallback, TrafficStats.getUidTxBytes(), Settings.Global.AIRPLANE_MODE_ON, AndroidCAStore user CAs, PackageManager signing SHA-256, HIDE_OVERLAY_WINDOWS, SQLCipher 16KB AES-256 (key sealed in Titan M2), and ATLS1 file envelopes.",
        readingNumbers = "• Build Mode RELEASE + TracerPid 0 + External Displays None = clean runtime.\n• App TX/Net Lock ON blocks 100% of Atlas IP sockets & active RF TX (BLE Beacon, Wi-Fi NAN, Wi-Fi RTT, NFC HCE) and displays live kernel UID TX delta bytes.\n• Known limits: OS/baseband/other apps still transmit unless Android Airplane Mode is ON; UFS flash overwrite is best-effort (confidentiality relies on Titan M2 crypto-shredding).",
        defenseFieldUse = "Defensible OPSEC verification under rigorous technical review: proves what Atlas enforces, measures kernel UID egress empirically, documents exact OS/hardware boundaries honestly, and provides 2-step Emergency Crypto-Shred."
    ),
    WIFI_DEFENSE_WATCH(
        title = "Passive Wi-Fi Defense & Rogue-AP Watch",
        domainTag = "Blue-Team Wireless Defense · 802.11",
        feynmanPicture = "An 'Evil Twin' attack is remarkably simple: someone sets up a portable hotspot with the exact same Wi-Fi name as a coffee shop or office network, often dropping encryption to Open so your phone or laptop happily joins. By passively watching every beacon frame already in the air, Atlas flags duplicate network names that mix Open and encrypted security, highlights ancient WEP/TKIP routers, and summarizes WPA3 adoption — without ever transmitting a single packet.",
        pixelHardware = "Analyzes the passive ScanResult beacon list already delivered by your Pixel's Wi-Fi 7 baseband via WifiManager — zero monitor mode, zero packet injection, zero active probing.",
        readingNumbers = "• WARN (Evil-Twin Mismatch): same SSID seen as both OPEN and WPA2/WPA3 — verify before connecting.\n• WARN (WEP/TKIP): broken legacy Wi-Fi encryption.\n• WPA3 / SAE count: higher is stronger (resists offline handshake cracking).",
        defenseFieldUse = "Situational awareness on travel/public Wi-Fi, auditing office/home WLAN migrations to WPA3, and passively spotting unauthorized open clones or rogue repeaters."
    ),
    BLE_PRIVACY_WATCH(
        title = "Passive BLE Tracker & MAC Privacy Watch",
        domainTag = "Blue-Team RF Privacy · Bluetooth LE",
        feynmanPicture = "Every Bluetooth device shouts tiny status postcards into the air. Modern phones shuffle their return address (Randomized Private MAC) every ~15 minutes so strangers can't track you across town, while many cheap gadgets and dedicated trackers shout recognizable service IDs (FindMy, Tile, SmartTag) or permanent factory MAC addresses. Atlas passively reads those public postcards to count randomized vs. static MACs and highlight nearby tracker beacons.",
        pixelHardware = "Inspects IEEE 802 locally-administered address bits (bit 1 of octet 0) and standard Bluetooth SIG manufacturer/service UUIDs directly from your Pixel's passive BLE scan buffer.",
        readingNumbers = "• Private/Random MAC: rotating address (good privacy hygiene).\n• Public Static MAC: fixed factory hardware address (trackable if persistent).\n• Tracker Watchlist: standard FindMy/Tile/SmartTag/Fast Pair beacon signatures ranked by RSSI proximity.",
        defenseFieldUse = "Personal privacy sweeps (pair with Atlas's 3D Orientation Scanner if an unknown tracker appears to follow you) and auditing whether IoT gear leaks persistent static MAC identifiers."
    ),
    NETOPS_SUBNET_CALC(
        title = "IPv4 / IPv6 Subnet, Wildcard & MAC Calculator",
        domainTag = "Network Engineering · L2/L3 Addressing",
        feynmanPicture = "An IPv4 address is just a 32-bit street address split into two halves by a sliding bookmark called the CIDR prefix (/24, /26, /30): the left bits name the neighborhood (the subnet), and the right bits number the houses inside it. Move that bookmark two bits to the right and you slice one neighborhood into four smaller subnets. Wildcard masks simply flip every 1 and 0 so Cisco/Juniper ACLs know which bits to ignore.",
        pixelHardware = "Runs 100% offline bitwise arithmetic on your Pixel CPU — zero network traffic — computing IPv4 CIDR boundaries, Cisco wildcard masks, VLSM child splits, IPv6 128-bit expansion/compression, Solicited-Node Multicast, and MAC Linux/Cisco/Windows/EUI-64 conversions.",
        readingNumbers = "• Network / Broadcast: first and last IP of the subnet (unusable for hosts except /31 P2P links).\n• Wildcard Mask: exact bitwise inverse of subnet mask (used in OSPF network statements & ACLs).\n• EUI-64: flips the 7th MAC bit and inserts ff:fe to derive an IPv6 link-local address.",
        defenseFieldUse = "Instant wiring-closet subnetting, firewall ACL wildcard verification, VLAN/VLSM planning, and converting switch MAC tables between Cisco, Linux, and Windows formats offline."
    ),
    NETOPS_SPLIT_LATENCY(
        title = "Gateway vs. ISP Latency & HTTP Waterfall",
        domainTag = "Network Troubleshooting · Fault Isolation",
        feynmanPicture = "When someone says 'the internet is slow,' there are really two completely different roads: the driveway from your device to your local router (the Gateway), and the highway from your router out to the ISP. Probing both simultaneously instantly tells you where the traffic jam is! Then the HTTP Waterfall breaks a web load into four timed legs — DNS lookup, TCP handshake, TLS encryption, and server thinking time (TTFB).",
        pixelHardware = "Auto-detects your active default gateway from Android ConnectivityManager LinkProperties, runs 8 lockstep RTT/jitter probes to Gateway vs. Upstream (1.1.1.1), and times raw Socket + SSLSocket DNS/TCP/TLS/TTFB phases in nanoseconds.",
        readingNumbers = "• Local Gateway <5 ms + Upstream >80 ms = ISP/WAN issue.\n• Local Gateway >25 ms or loss >0% = local Wi-Fi interference, bad cable, or overloaded AP.\n• High DNS ms = slow resolver; High TTFB = sluggish backend server.",
        defenseFieldUse = "Eliminating blame-shifting during outages — proving within 3 seconds whether slowness lives in Wi-Fi/LAN, DNS, TLS, ISP upstream, or the remote application server."
    ),
    NETOPS_MDNS_SSDP(
        title = "mDNS / Bonjour & SSDP / UPnP Service Browser",
        domainTag = "LAN Discovery · Zero-Conf & UPnP",
        feynmanPicture = "Modern network devices love introducing themselves when they plug into a LAN. Apple/Linux gear, printers, and SSH servers broadcast multicast hello-cards over mDNS (UDP 5353), while routers, NAS boxes, cameras, and smart TVs answer SSDP M-SEARCH roll calls (UDP 1900). Listening to both roll calls reveals what services are actually alive on a subnet without guessing IP addresses.",
        pixelHardware = "Acquires a short Wi-Fi MulticastLock, drives Android's native NsdManager across 7 common IT service types (_http, _ssh, _smb, _ipp, _workstation, Cast, AirPlay) simultaneously with a pure-Kotlin UDP SSDP M-SEARCH listener.",
        readingNumbers = "• mDNS entries show advertised service name, IP, port, and TXT metadata.\n• SSDP entries show UPnP server stack, device type, and XML descriptor URL.\n• Zero results often means Guest Wi-Fi client isolation is properly blocking multicast.",
        defenseFieldUse = "Finding newly plugged-in printers, NAS appliances, headless Raspberry Pis, or IoT gear on a client LAN — and verifying whether Guest/IoT VLANs properly block lateral multicast discovery."
    ),
    NETOPS_EGRESS_RDAP(
        title = "Public Egress IP, CGNAT, ASN & RDAP Inspector",
        domainTag = "WAN Routing · BGP & Registration",
        feynmanPicture = "Your phone's Wi-Fi or 5G interface usually holds a private address (like 192.168.x.x or 100.64.x.x CGNAT), which your router or carrier translates into a public internet IP belonging to an Autonomous System (ASN). Comparing your local IP to your public egress IP reveals NAT/CGNAT and proves whether a VPN tunnel or dual-WAN failover is actually routing your traffic where you expect. RDAP is the modern encrypted-HTTPS replacement for legacy WHOIS.",
        pixelHardware = "Compares Android LinkProperties local IPv4 against HTTPS egress metadata (ASN/ISP/region) and queries rdap.org over TLS for authoritative RIR/registrar ownership records.",
        readingNumbers = "• 100.64.0.0/10 local IP = Carrier-Grade NAT (inbound port-forwarding won't work).\n• ASN (AS#####) identifies the exact ISP or VPN provider routing your egress traffic.\n• RDAP Handle & Range show the authoritative netblock owner and domain status.",
        defenseFieldUse = "Verifying VPN split-tunneling and egress IP allowlists, confirming ISP failover, checking whether a cellular backup is behind CGNAT, and triaging unfamiliar IPs or domains."
    ),
    NETOPS_WOL_NTP_BANNER(
        title = "SysAdmin Field Tools (Wake-on-LAN · NTP · TCP Banner)",
        domainTag = "Systems Administration · L2/L4 Utilities",
        feynmanPicture = "Three classic pocket tools for server rooms: (1) Wake-on-LAN shouts a special 102-byte 'magic packet' (six 0xFF bytes followed by the target MAC repeated 16 times) so a sleeping NIC flips the PC's power supply on; (2) NTP checks your clock against atomic-backed Stratum-1/2 servers down to the millisecond; and (3) TCP Banner Grab reads the polite hello-line (like 'SSH-2.0-OpenSSH') a service speaks when you knock on its port.",
        pixelHardware = "Broadcasts UDP port 9 magic packets over your Pixel's active subnet broadcast + 255.255.255.255, runs an RFC 5905 SNTP v4 client on UDP 123, and performs timed read-only TCP connects with safe ASCII banner sanitization.",
        readingNumbers = "• WoL requires BIOS/NIC 'Wake on Magic Packet' enabled on the target LAN.\n• NTP Offset < ±50 ms = healthy; >5 minutes breaks Active Directory Kerberos & TOTP 2FA!\n• Banner confirms the real daemon/version listening on an authorized LAN port.",
        defenseFieldUse = "Waking lab servers or workstations remotely, diagnosing mysterious Kerberos/TLS/TOTP auth failures caused by clock skew, and confirming exact services running on authorized hosts."
    ),
    NETOPS_OFFLINE_REF(
        title = "Offline Port, HTTP Status & Cron Expression Decoder",
        domainTag = "IT Engineering Quick Reference",
        feynmanPicture = "Half of live incident response happens in basements or air-gapped server rooms with zero cell reception — right when someone asks 'what is port 1812?', 'is 502 the app or the load balancer?', or 'when does */15 9-17 * * 1-5 actually fire?'. Keeping a fast, searchable offline decoder on your phone turns cryptic numbers into instant clarity.",
        pixelHardware = "100% offline in-memory search index and 5-field POSIX cron expression parser running locally on your Pixel with zero network requests.",
        readingNumbers = "• Type any port number or service name (e.g. 445, kerberos, bgp, 51820).\n• Type any HTTP status (401 vs 403, 502 vs 504).\n• Type any 5-field cron schedule (min hour dom mon dow) to translate it into English.",
        defenseFieldUse = "Rapid firewall rule review, load-balancer triage (502 Bad Gateway vs 504 Timeout), and verifying scheduled backup/maintenance cron jobs without needing internet access."
    ),
    WIFI_ROAMING_WALKTEST(
        title = "Wi-Fi Roaming & Sticky-Client Walk-Test",
        domainTag = "Enterprise WLAN Engineering · 802.11k/v/r",
        feynmanPicture = "In a multi-AP office or campus, walking down a hallway should smoothly hand your phone off from the AP behind you to the stronger AP ahead of you. When AP transmit power is turned up too loud or 802.11k/v roaming hints are misconfigured, phones become 'sticky clients' — stubbornly clinging to a faint -80 dBm AP down the hall even while standing right beneath a -52 dBm AP on the exact same Wi-Fi name!",
        pixelHardware = "Continuously correlates live WifiInfo connection snapshots (BSSID, band, channel, RSSI, PHY link Mbps) against passive ScanResult neighbors sharing the same SSID during a 1-minute or 5-minute walk-test.",
        readingNumbers = "• AP Roam #: increments every time your Pixel switches physical BSSIDs.\n• Session RSSI Range: reveals dead-zones (min dBm) along your walk path.\n• STICKY CLIENT Alert: fires when connected RSSI <= -72 dBm and another AP on the same SSID is >= 15 dB stronger.",
        defenseFieldUse = "Validating enterprise Wi-Fi AP placement, tuning 2.4/5/6 GHz transmit power and minimum basic rates, diagnosing VoIP/Zoom drops while walking corridors, and exporting timestamped roam logs."
    ),
    COMPUTE_TPU_CPU_CENTER(
        title = "Tensor G5 TPU (6-Engine) + 8-Core ARMv9 CPU Command Center",
        domainTag = "Heterogeneous Silicon · NPU vs. ARMv9 CPU",
        feynmanPicture = "A modern phone chip isn't one brain — it's a team of specialists! Your Tensor G5 NPU (TPU) is a giant grid of INT8 multiply-accumulate tiles that crushes neural networks in ~1 millisecond while sipping milliwatts. Meanwhile, your 8-core ARMv9 CPU (1× Cortex-X4 Prime + 5× A725 + 2× A520) dominates branching logic, high-precision 64-bit FFT DSP, hardware AES/SHA encryption, and parallel network sockets. Putting each workload on the right silicon makes the whole app dramatically faster and cooler.",
        pixelHardware = "Runs all 6 AOT-compiled Tensor G5 single-DISPATCH_OP models head-to-head against CPU XNNPACK, reads live per-core cpufreq clocks (cpu0..cpu7), benchmarks 8-core 4096-pt Radix-2 FFT + ARMv9 SHA-256/AES-256-GCM crypto, and drives an 8-core parallel /24 subnet sweeper. Strictly unloads all TPUs to 0.00 mW when idle.",
        readingNumbers = "• NPU p50 ms vs CPU p50 ms: direct latency comparison for identical INT8 models.\n• FFT Scaling (×): how cleanly DSP work scales from 1 core to 8 cores.\n• SHA-256 / AES-256-GCM MB/s: measures your Pixel's dedicated ARMv9 hardware crypto pipelines.",
        defenseFieldUse = "Verifying real Tensor G5 NPU acceleration (6/6 engines), stress-testing thermal headroom, and sweeping an entire /24 LAN subnet across IT ports in ~2 seconds using all 8 CPU cores."
    ),
    TPU_WIRELESS_BRAIN(
        title = "Tensor G5 Wireless RF & Security Brain (TPU #4)",
        domainTag = "Edge AI · Multi-Band Wi-Fi & 5G/LTE Triage",
        feynmanPicture = "A single number like '-95 dBm' rarely tells the whole story — is it a weak cell edge, heavy urban Wi-Fi congestion, an Evil-Twin clone, or an isolated cellular anomaly? By feeding 48 simultaneous Wi-Fi and 5G/LTE measurements into a dedicated neural network compiled straight for your Tensor G5 NPU, Atlas classifies the whole RF picture in under a millisecond.",
        pixelHardware = "Extracts a 48-float feature vector from live WifiManager ScanResults and TelephonyManager 5G/LTE telemetry, runs one-shot INT8 inference on Google Tensor G5 (atlas_wireless_tpu_g5.tflite), and immediately closes the session to return TPU rails to 0.00 mW.",
        readingNumbers = "• Top Class & Confidence %: primary diagnosed RF regime across 6 wireless patterns.\n• RF Health %: composite signal & channel quality score.\n• RF Risk %: heuristic anomaly score (elevated for Evil-Twin mismatches, legacy downgrades, or isolated strong cells).",
        defenseFieldUse = "Instant field triage when stepping into a new building or RF environment — spotting co-channel congestion, cell-edge attenuation, or wireless anomaly patterns in a single tap."
    ),
    TPU_ENV_FUSION(
        title = "Tensor G5 Multi-Sensor Environment Fusion Brain (TPU #5)",
        domainTag = "Edge AI · Cross-Sensor Physical Fusion",
        feynmanPicture = "A server rack doesn't just make noise — it simultaneously radiates magnetic AC ripple, blows warm air, hums acoustically, and vibrates! Looking at one sensor alone can fool you, so Atlas fuses 32 live measurements across your Pixel's magnetometer, die thermometers, wattmeter, optical flicker sensor, barometer, IMU, and microphone into a single Tensor G5 NPU model.",
        pixelHardware = "Snapshots live readings from Atlas's EMF, Thermal/Wattmeter, Optical/Baro, Vibration, and Acoustic SPL engines into a 32-float vector, runs on Tensor G5 NPU (atlas_env_fusion_g5.tflite), then unloads cleanly to 0.00 mW.",
        readingNumbers = "• Top Environment Class: Quiet Open Air, Office/LED, Server Rack, Power Conduit, Vehicle Cabin, or Concealed Electronics.\n• EMI Index %: electromagnetic interference intensity.\n• Anomaly %: localized multi-sensor deviation score.",
        defenseFieldUse = "Physical site sweeps — identifying hidden power conduits, server-room thermal/EMI hotspots, or active concealed electronics by fusing multiple independent physics sensors at once."
    ),
    TPU_NETOPS_BRAIN(
        title = "Tensor G5 NetOps & Security Posture Brain (TPU #6)",
        domainTag = "Edge AI · Fault Isolation & Blue-Team Triage",
        feynmanPicture = "After running gateway latency, ISP jitter, HTTP waterfall, TLS cert checks, OWASP headers, DNS DMARC, and NTP drift probes, you have dozens of numbers to correlate. TPU #6 reads all 32 diagnostic metrics together in under a millisecond and points straight at the biggest bottleneck or security gap.",
        pixelHardware = "Synthesizes live outputs from Atlas's NetOps/IT and Blue-Team engines into a 32-float vector, runs INT8 inference on Tensor G5 NPU (atlas_netops_tpu_g5.tflite), and immediately unloads to 0.00 mW.",
        readingNumbers = "• Top Triage Class: pinpoints Healthy Stack vs. Local LAN, Upstream ISP, DNS/TLS Latency, Crypto Hygiene, or Web/Email Spoofing.\n• Net Health % & Hardening %: twin executive scores for latency health vs. cryptographic/OWASP defense.",
        defenseFieldUse = "Rapid incident triage and executive posture scoring — turning raw multi-tool network and Blue-Team probes into an immediate prioritized diagnosis."
    ),
    ARDUINO_UNO_OTG(
        title = "Arduino Uno R3 v2.0 USB-C OTG Hardware Bench",
        domainTag = "Logic Analyzer · ~55kS/s FFT Scope · EEPROM · SPI · I2C",
        feynmanPicture = "Your Pixel has world-class radios, 6 Tensor G5 TPUs, and Titan M2 silicon, but no bare copper pins to clip onto circuit boards! Plugging your flashed Arduino Uno R3 (v2.0) into USB-C turns your Pixel into a full pocket electronics lab: direct AVR Port-D register reads sample 6 digital wires at ~300–500 kS/s like a logic analyzer; ADC prescaler /16 captures ~55 kS/s waveforms that your Pixel's ARMv9 CPU turns into a live 0–28 kHz electrical FFT spectrum; and your Pixel's Titan M2 StrongBox can lock encrypted dead-drop secrets directly into the Uno's 1 KB non-volatile EEPROM!",
        pixelHardware = "Drives your genuine Arduino Uno R3 (ATmega16U2 VID 2341 / PID 0043) via Android UsbManager CDC-ACM Host Mode at 115200 8N1 (zero root), fusing AVR hardware peripherals (PIND, ADCSRA/16, Wire I2C, SPI, EEPROM) with Pixel ARMv9 FFT and Titan M2 AES-256-GCM.",
        readingNumbers = "• Scope + FFT: ~55 kS/s 256-pt waveform + 0–28 kHz spectrum peak Hz & Vpp.\n• 6-Ch Logic: 256 frames across D2–D7 with Rising/Falling edge trigger.\n• Cable/Baud/SPI: D2–D9 continuity/short map, D2 UART baud auto-detect, D10–D13 JEDEC 0x9F SPI Flash ID.\n• Titan EEPROM: ciphertext stored on Uno; only your Pixel's Titan M2 key can decrypt it.",
        defenseFieldUse = "Embedded circuit debugging, inspecting unknown UART/I2C/SPI buses, verifying patch cables & power rails, air-gapped Titan M2 hardware dead-drop storage, and driving physical Geiger/alarm outputs on D9/D13."
    )
}

/**
 * Clean, consistent "What is this" button placed at the foot of every tool card in Atlas.
 * Opens a scrollable Richard Feynman–style field guide dialog explaining the physics, Pixel silicon,
 * how to read the numbers, and real-world defense/field engineering uses.
 */
@Composable
fun WhatIsThisButton(
    guide: AtlasToolGuide,
    modifier: Modifier = Modifier
) {
    var open by rememberSaveable(guide.name) { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            modifier = Modifier.padding(top = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = { open = true },
                modifier = Modifier.testTag("what-is-this-${guide.name.lowercase()}")
            ) {
                Text("What is this")
            }
        }
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(guide.title, style = MaterialTheme.typography.titleMedium)
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            guide.domainTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GuideSection("In Plain English (First Principles)", guide.feynmanPicture)
                    GuideSection("Inside Your Pixel Hardware", guide.pixelHardware)
                    GuideSection("How to Read the Numbers", guide.readingNumbers)
                    GuideSection("Defense & Field Engineering Utility", guide.defenseFieldUse)
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text("Got it") }
            }
        )
    }
}

@Composable
private fun GuideSection(heading: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            heading,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

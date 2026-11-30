# Atlas Optical Asset Intelligence (OAI) — Architecture, Assurance & Hardware Report

Historical feature and validation record. Assurance and device results below
apply to the build and run described here; see [documentation status](README.md).

- **Package:** `com.example.atlas.acquisition.optical` + `com.example.atlas.ui.OpticalIntelligenceScreen`
- **Target Device:** Google Pixel 10 Pro XL (`mustang`, Tensor G5, Titan M2 StrongBox, Android 17 / API 37, unrooted, locked bootloader)
- **Operating Posture:** 100% offline core workflow; zero mandatory cloud services, zero WebViews, zero raw image persistence by default.

---

## 1. Architecture & Data Flow

```mermaid
flowchart LR
    CAM["Camera2 Rear Sensor (YUV_420_888, maxImages=3)"] --> PIPE["OpticalFramePipeline (Quality, Blur, ROI, Quad Rectify)"]
    PIPE --> OCR["AssetTextRecognizer (Bundled Offline ML Kit Latin)"]
    PIPE --> BC["AssetBarcodeRecognizer (ZXing Core 3.5.4 Y-Plane)"]
    OCR --> PARSE["AssetIdentifierParser (MAC/S/N/Model/FCC/IP/Secret Mask)"]
    BC --> PARSE
    PARSE --> CLS["AssetClassificationEngine (18 Categories + UNKNOWN)"]
    LAN["Existing Atlas LAN / Wi-Fi / BLE / NetOps"] --> CORR["NetworkAssetCorrelator + AssetConfidenceEngine"]
    CLS --> CORR
    CORR --> REPO["AssetEvidenceRepository (TitanFileEnvelope ATLS1 AES-256-GCM)"]
    CORR --> UI["5-View OpticalIntelligenceScreen"]
```

### Trust Boundaries
1. **Optical Input (`Camera2` / OCR / Barcode) → `AssetIdentifierParser`:** All decoded text, QR codes, and linear barcodes are treated as untrusted input. Control characters are stripped, credential-bearing payloads (`WIFI:`, `otpauth://`, credential URLs) are masked via `QrBarcodeToolkit.parsePayload`, and Atlas NEVER auto-opens URLs, joins Wi-Fi networks, or executes commands from camera observations.
2. **RAM-Only Acquisition → Encrypted Persistence (`ATLS1`):** Raw frames remain strictly in volatile RAM and are released on `onStop()` or leaving the screen. Operator-saved inventory records are written atomically to `atlas_oai_inventory.atls1` via `TitanFileEnvelope` (Titan M2 StrongBox/TEE AES-256-GCM, `0600` permissions, fail-closed on tamper/unreadable disk).
3. **App Sandbox → Clipboard / Export:** Sensitive views enable ref-counted `FLAG_SECURE`; secret disclosure is blocked during Android 15+ screen recording or external display attachment (`AtlasRuntimeDefense`). Inventory copy defaults to redacted JSON (`EXTRA_IS_SENSITIVE`, 30s auto-clear); unredacted copy requires fresh `AtlasBiometricGate` authentication.

---

## 2. Model Selection, Licensing & Honest Limitations

| Component | Runtime / Library | License | Scope & Honest Limitations |
| :--- | :--- | :--- | :--- |
| **On-Device OCR** | `com.google.mlkit:text-recognition:16.0.1` (bundled Latin) | Google APIs Terms (Apache-2.0 wrapper + bundled offline model) | 100% offline on-device Latin OCR; no network calls. Curved/glossy metallic labels under harsh glare still require tilt/torch or manual inspection. |
| **Barcodes / QR** | `com.google.zxing:core:3.5.4` | Apache-2.0 | Pure-Java Y-plane decoder (QR, Data Matrix, Code 128, Code 39, EAN, UPC, PDF417, Aztec). Zero native libraries. |
| **Hardware Classification** | `AssetClassificationEngine` (`atlas-oai-cue-struct-v1`) | Atlas Project | Deterministic CPU label/identifier cue + visual quality classifier across 18 categories + explicit `UNKNOWN`. **No pretrained 18-class raw-pixel hardware object detector `.tflite` is bundled yet** — Atlas explicitly reports this and NEVER fabricates model recognition from pixels alone. |
| **Tensor G5 Runtime Check** | `com.google.ai.edge.litert:2.3.2` + `litert-npu-runtime-google-tensor` | Apache-2.0 | Verified live via `LiteRtGenericTpuBackend` (closing immediately to 0.00 mW idle). Ready for future INT8/AOT Tensor G5 vision models once a licensed, validated network-hardware dataset & compiled `.tflite` model are introduced. |

---

## 3. Physical-to-Digital Correlation Methodology

- **Separate Entities:** `PhysicalAsset` and `DigitalAsset` remain distinct entities until evidence supports association.
- **Uncalibrated Evidence Score (NOT Probability):** `AssetConfidenceEngine` computes an interpretable evidence score (`0..100`) from positive evidence, contradictory penalties, and uncertainty penalties while displaying optical confidence, OCR confidence, identifier validation confidence, and network reliability separately.
- **Anti-False-Association Guardrails:**
  - Manufacturer similarity alone is strictly capped (`<= 0.34`, never `STRONG_CANDIDATE`).
  - IP addresses are treated as non-permanent DHCP/VLAN hints, never permanent hardware IDs.
  - Locally-administered / randomized MACs receive explicit uncertainty penalties.
  - Android 11+ ARP restrictions are surfaced explicitly (`unavailableFields`) rather than silently ignored.
  - Previously confirmed assets whose observed IP changes transition to `PREVIOUSLY_CONFIRMED_STALE` with a historical timeline entry.

---

## 4. Known Limitations & Pixel 10 Pro XL Validation Checklist

### Known Limitations
1. **No Pretrained Visual 18-Class Hardware Detector:** Visual-only recognition without a visible label/barcode returns `UNKNOWN` rather than guessing.
2. **Android Peer MAC Visibility:** Public unrooted Android APIs restrict `/proc/net/arp`; LAN peer MACs are unavailable unless observed via Wi-Fi BSSID, BLE advertisements, or authorized inventory records.
3. **Uncalibrated Evidence Scores:** Association scores are interpretable evidence scores until calibrated on a labeled multi-environment ground-truth corpus.

### Hardware Validation Checklist (Pixel 10 Pro XL)
- [ ] Verify Camera2 rear capability report (`LEVEL_3`, `SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME`, macro diopters, intrinsics).
- [ ] Verify bounded `ImageReader` queue (`maxImages=3`) + backpressure drop counters under 30 FPS preview.
- [ ] Verify offline ML Kit OCR + ZXing barcode decode with `App TX/Net Lock` ON (0 network bytes).
- [ ] Verify oblique label capture & perspective rectification in Label Inspection view.
- [ ] Verify physical-to-digital correlation against live LAN / Wi-Fi / BLE observations + Confirm/Reject persistence in `atlas_oai_inventory.atls1`.
- [ ] Verify `FLAG_SECURE` active on credential-bearing QR observations and full camera release on `onStop()` / background switch.
- [ ] Run in-app CPU vs Tensor G5 LiteRT reproducible benchmark and inspect P50/P95/P99 latency and thermal throttling behavior.

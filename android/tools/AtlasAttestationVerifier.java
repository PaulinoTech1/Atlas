import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Independent Off-Device Android Key Attestation Verifier for Atlas Portable Bundles (JDK 11+, zero external deps).
 *
 * Run directly on a separate trusted workstation:
 *   java tools/AtlasAttestationVerifier.java <bundle.txt> \
 *     [--expected-nonce-b64 <base64-challenge>] \
 *     [--expected-package dev.paulinotech.atlas] \
 *     [--expected-signer-sha256 <64-hex>] \
 *     [--expected-boot-key-sha256 <64-hex>] \
 *     [--approved-root-sha256 <64-hex> ...] \
 *     [--revocation-list <google-attestation-status.json>] \
 *     [--allow-tee] \
 *     [--allow-unpinned-challenge]
 *
 * Exit codes:
 *   0 = PASS (all required cryptographic, root-pin, revocation, Verified Boot, and binding checks succeeded)
 *   1 = REJECTED (one or more trust checks failed)
 *   2 = Usage / parse error
 */
public class AtlasAttestationVerifier {
    private static final String KEY_ATTESTATION_OID = "1.3.6.1.4.1.11129.2.1.17";

    // Verified official Google Android RKP Key Attestation Root CA SHA-256 digest (lowercase hex).
    // Callers making production trust decisions should ALSO pass --approved-root-sha256 explicitly.
    private static final Set<String> DEFAULT_GOOGLE_ROOT_SHA256 = new HashSet<>(Arrays.asList(
            // Google Android Key Attestation CA1 (CN=Key Attestation CA1, OU=Android, O=Google LLC, C=US — ECDSA P-384 RKP Root)
            "6d9db4ce6c5c0b293166d08986e05774a8776ceb525d9e4329520de12ba4bcc0"
    ));

    private static class DerNode {
        final int tagClass;
        final boolean constructed;
        final int tagNumber;
        final byte[] content;
        final int nextPos;

        DerNode(int tagClass, boolean constructed, int tagNumber, byte[] content, int nextPos) {
            this.tagClass = tagClass;
            this.constructed = constructed;
            this.tagNumber = tagNumber;
            this.content = content;
            this.nextPos = nextPos;
        }
    }

    private static DerNode readNode(byte[] data, int offset) {
        if (offset >= data.length) return null;
        int p = offset;
        int first = data[p++] & 0xFF;
        int tagClass = (first >>> 6) & 0x03;
        boolean constructed = (first & 0x20) != 0;
        int tagNum = first & 0x1F;
        if (tagNum == 0x1F) {
            tagNum = 0;
            while (p < data.length) {
                int b = data[p++] & 0xFF;
                tagNum = (tagNum << 7) | (b & 0x7F);
                if ((b & 0x80) == 0) break;
            }
        }
        if (p >= data.length) return null;
        int lenByte = data[p++] & 0xFF;
        int len;
        if ((lenByte & 0x80) == 0) {
            len = lenByte;
        } else {
            int count = lenByte & 0x7F;
            if (count == 0 || count > 4 || p + count > data.length) return null;
            int v = 0;
            for (int i = 0; i < count; i++) v = (v << 8) | (data[p++] & 0xFF);
            len = v;
        }
        if (len < 0 || len > data.length - p) return null;
        byte[] content = Arrays.copyOfRange(data, p, p + len);
        return new DerNode(tagClass, constructed, tagNum, content, p + len);
    }

    private static List<DerNode> readChildren(byte[] bytes) {
        List<DerNode> out = new ArrayList<>();
        int p = 0;
        while (p < bytes.length) {
            DerNode n = readNode(bytes, p);
            if (n == null || n.nextPos <= p) break;
            out.add(n);
            p = n.nextPos;
        }
        return out;
    }

    private static int readInt(byte[] content) {
        return content.length == 0 ? 0 : new BigInteger(content).intValue();
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xFF));
        return sb.toString();
    }

    private static String sha256Hex(byte[] b) throws Exception {
        return toHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private static byte[] unwrapOctetString(byte[] raw) {
        DerNode n = readNode(raw, 0);
        if (n != null && n.tagClass == 0 && n.tagNumber == 4) return n.content;
        return raw;
    }

    private static Map<String, String> parseRevocationStatusJson(String json) {
        // Minimal parser for Google's https://android.googleapis.com/attestation/status JSON entries:
        // "serialhex": { "status": "REVOKED", "reason": "KEY_COMPROMISE" }
        Map<String, String> map = new HashMap<>();
        Pattern p = Pattern.compile("\"([0-9a-fA-F]+)\"\\s*:\\s*\\{[^}]*\"status\"\\s*:\\s*\"([A-Za-z_]+)\"");
        Matcher m = p.matcher(json);
        while (m.find()) {
            map.put(m.group(1).toLowerCase(Locale.US).replaceFirst("^0+", ""), m.group(2).toUpperCase(Locale.US));
        }
        return map;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || "--help".equals(args[0]) || "-h".equals(args[0])) {
            System.err.println("Usage: java tools/AtlasAttestationVerifier.java <bundle.txt> " +
                    "[--expected-nonce-b64 <b64>] [--expected-package <pkg>] [--expected-signer-sha256 <hex>] " +
                    "[--expected-boot-key-sha256 <hex>] [--approved-root-sha256 <hex>] " +
                    "[--revocation-list <status.json>] [--allow-tee] [--allow-unpinned-challenge]");
            System.exit(2);
        }

        Path bundlePath = Path.of(args[0]);
        String expectedNonceB64 = null;
        String expectedPkg = null;
        String expectedSigner = null;
        String expectedBootKey = null;
        Path revocationPath = null;
        Set<String> approvedRoots = new HashSet<>();
        boolean allowTee = false;
        boolean allowUnpinnedChallenge = false;

        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--expected-nonce-b64": expectedNonceB64 = args[++i]; break;
                case "--expected-package": expectedPkg = args[++i]; break;
                case "--expected-signer-sha256": expectedSigner = args[++i].replace(":", "").toLowerCase(Locale.US); break;
                case "--expected-boot-key-sha256": expectedBootKey = args[++i].replace(":", "").toLowerCase(Locale.US); break;
                case "--approved-root-sha256": approvedRoots.add(args[++i].replace(":", "").toLowerCase(Locale.US)); break;
                case "--revocation-list": revocationPath = Path.of(args[++i]); break;
                case "--allow-tee": allowTee = true; break;
                case "--allow-unpinned-challenge": allowUnpinnedChallenge = true; break;
                default:
                    System.err.println("Unknown option: " + args[i]);
                    System.exit(2);
            }
        }

        String text = Files.readString(bundlePath, StandardCharsets.UTF_8);
        String bundleChallengeB64 = null;
        String bundleSigB64 = null;
        List<String> pemBlocks = new ArrayList<>();
        StringBuilder curPem = null;

        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.startsWith("ChallengeB64:")) {
                bundleChallengeB64 = line.substring("ChallengeB64:".length()).trim();
            } else if (line.startsWith("SignatureB64:")) {
                bundleSigB64 = line.substring("SignatureB64:".length()).trim();
            } else if (line.startsWith("-----BEGIN CERTIFICATE")) {
                curPem = new StringBuilder();
            } else if (line.startsWith("-----END CERTIFICATE")) {
                if (curPem != null) {
                    pemBlocks.add(curPem.toString());
                    curPem = null;
                }
            } else if (curPem != null) {
                curPem.append(line);
            }
        }

        List<String> failures = new ArrayList<>();
        List<String> passes = new ArrayList<>();

        if (pemBlocks.isEmpty()) {
            System.err.println("FAIL: No X.509 certificates found in bundle.");
            System.exit(1);
        }
        if (bundleChallengeB64 == null || bundleSigB64 == null) {
            System.err.println("FAIL: Missing ChallengeB64 or SignatureB64 in bundle.");
            System.exit(1);
        }

        byte[] bundleChallenge = Base64.getDecoder().decode(bundleChallengeB64);
        byte[] sigBytes = Base64.getDecoder().decode(bundleSigB64);
        byte[] expectedChallenge;
        if (expectedNonceB64 != null) {
            expectedChallenge = Base64.getDecoder().decode(expectedNonceB64);
            if (!Arrays.equals(expectedChallenge, bundleChallenge)) {
                failures.add("Challenge mismatch: bundle ChallengeB64 does not match caller --expected-nonce-b64.");
            } else {
                passes.add("Caller-supplied challenge matches bundle ChallengeB64 (" + expectedChallenge.length + " bytes).");
            }
        } else {
            expectedChallenge = bundleChallenge;
            if (!allowUnpinnedChallenge) {
                failures.add("Fresh verifier-generated challenge not supplied (pass --expected-nonce-b64 <b64>, or --allow-unpinned-challenge for offline diagnostic checks).");
            } else {
                passes.add("Using bundle ChallengeB64 in offline diagnostic mode (" + expectedChallenge.length + " bytes).");
            }
        }

        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        List<X509Certificate> chain = new ArrayList<>();
        for (String b64 : pemBlocks) {
            byte[] der = Base64.getDecoder().decode(b64);
            chain.add((X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der)));
        }

        // 1. Verify leaf ECDSA signature over expectedChallenge
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(chain.get(0).getPublicKey());
            s.update(expectedChallenge);
            if (s.verify(sigBytes)) {
                passes.add("Leaf key ECDSA-SHA256 signature over challenge is VALID.");
            } else {
                failures.add("Leaf key ECDSA-SHA256 signature over challenge is INVALID.");
            }
        } catch (Exception e) {
            failures.add("Leaf signature verification threw " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }

        // 2. Verify X.509 certificate chain signatures & validity windows
        Date now = new Date();
        boolean chainSigsOk = true;
        boolean windowsOk = true;
        for (int i = 0; i < chain.size(); i++) {
            X509Certificate cert = chain.get(i);
            try {
                cert.checkValidity(now);
            } catch (Exception e) {
                windowsOk = false;
                failures.add("Certificate[" + i + "] validity check failed: " + e.getMessage());
            }
            X509Certificate issuer = (i + 1 < chain.size()) ? chain.get(i + 1) : cert;
            try {
                cert.verify(issuer.getPublicKey());
            } catch (Exception e) {
                chainSigsOk = false;
                failures.add("Certificate[" + i + "] signature verification against issuer failed: " + e.getMessage());
            }
        }
        if (chainSigsOk && windowsOk) {
            passes.add("X.509 chain (" + chain.size() + " certs) cryptographic signatures & validity windows VALID.");
        }

        // 3. Root CA SHA-256 Pinning
        X509Certificate rootCert = chain.get(chain.size() - 1);
        String rootSha256 = sha256Hex(rootCert.getEncoded());
        Set<String> effectiveApproved = approvedRoots.isEmpty() ? DEFAULT_GOOGLE_ROOT_SHA256 : approvedRoots;
        if (!effectiveApproved.contains(rootSha256)) {
            failures.add("Untrusted Root CA SHA-256: " + rootSha256 + " (Subject: " + rootCert.getSubjectX500Principal().getName() + "). Pass --approved-root-sha256 only for verified Google Hardware Attestation roots.");
        } else {
            passes.add("Root CA SHA-256 pinned & trusted: " + rootSha256 + " (" + rootCert.getSubjectX500Principal().getName() + ").");
        }

        // 4. Optional Certificate Status / Revocation List check
        if (revocationPath != null) {
            Map<String, String> revMap = parseRevocationStatusJson(Files.readString(revocationPath, StandardCharsets.UTF_8));
            boolean anyRevoked = false;
            for (int i = 0; i < chain.size(); i++) {
                String serialHex = chain.get(i).getSerialNumber().toString(16).toLowerCase(Locale.US).replaceFirst("^0+", "");
                String st = revMap.get(serialHex);
                if (st != null) {
                    anyRevoked = true;
                    failures.add("Certificate[" + i + "] serial " + serialHex + " is listed in revocation file with status: " + st);
                }
            }
            if (!anyRevoked) {
                passes.add("Revocation list checked (" + revMap.size() + " entries): 0 certificates revoked.");
            }
        } else {
            passes.add("NOTE: No --revocation-list provided (for production trust decisions, download Google's attestation/status JSON and pass --revocation-list).");
        }

        // 5. Independent ASN.1 DER Key Attestation Extension Parse
        byte[] extRaw = chain.get(0).getExtensionValue(KEY_ATTESTATION_OID);
        if (extRaw == null) {
            failures.add("Leaf certificate lacks Android Key Attestation extension OID " + KEY_ATTESTATION_OID);
        } else {
            byte[] derSeq = unwrapOctetString(extRaw);
            DerNode rootSeq = readNode(derSeq, 0);
            if (rootSeq == null || rootSeq.tagClass != 0 || rootSeq.tagNumber != 16) {
                failures.add("Malformed KeyDescription ASN.1 SEQUENCE.");
            } else {
                List<DerNode> top = readChildren(rootSeq.content);
                if (top.size() < 8) {
                    failures.add("KeyDescription SEQUENCE has fewer than 8 fields (" + top.size() + ").");
                } else {
                    int attVer = readInt(top.get(0).content);
                    int attSecLvl = readInt(top.get(1).content);
                    int kmVer = readInt(top.get(2).content);
                    int kmSecLvl = readInt(top.get(3).content);
                    byte[] attestedChallenge = top.get(4).content;

                    if (!Arrays.equals(attestedChallenge, expectedChallenge)) {
                        failures.add("ASN.1 attestationChallenge does NOT match expected challenge!");
                    } else {
                        passes.add("ASN.1 attestationChallenge matches expected challenge bit-for-bit.");
                    }

                    int minLevel = allowTee ? 1 : 2;
                    if (attSecLvl < minLevel || kmSecLvl < minLevel) {
                        failures.add("Security level below policy (att=" + attSecLvl + ", km=" + kmSecLvl + ", required>=" + minLevel + ").");
                    } else {
                        passes.add("Hardware security level verified: Attestation v" + attVer + " (lvl " + attSecLvl + "), KeyMint v" + kmVer + " (lvl " + kmSecLvl + ").");
                    }

                    // Parse teeEnforced [7] & softwareEnforced [6]
                    Boolean deviceLocked = null;
                    Integer bootState = null;
                    String bootKeyHex = null;
                    String bootHashHex = null;
                    Integer origin = null;
                    List<String> attestedPkgs = new ArrayList<>();
                    List<String> attestedSigners = new ArrayList<>();

                    for (int idx : new int[]{6, 7}) {
                        List<DerNode> authTags = readChildren(top.get(idx).content);
                        for (DerNode tag : authTags) {
                            if (tag.tagClass != 2) continue;
                            DerNode inner = readNode(tag.content, 0);
                            if (inner == null) continue;
                            if (idx == 7 && tag.tagNumber == 704 && inner.tagNumber == 16) {
                                List<DerNode> rot = readChildren(inner.content);
                                if (rot.size() >= 3) {
                                    bootKeyHex = toHex(rot.get(0).content);
                                    deviceLocked = rot.get(1).content.length > 0 && rot.get(1).content[0] != 0;
                                    bootState = readInt(rot.get(2).content);
                                    if (rot.size() >= 4 && rot.get(3).content.length > 0) {
                                        bootHashHex = toHex(rot.get(3).content);
                                    }
                                }
                            } else if (idx == 7 && tag.tagNumber == 702) {
                                origin = readInt(inner.content);
                            } else if (tag.tagNumber == 709 && inner.tagNumber == 4) {
                                DerNode appSeq = readNode(inner.content, 0);
                                if (appSeq != null && appSeq.tagNumber == 16) {
                                    List<DerNode> appParts = readChildren(appSeq.content);
                                    if (appParts.size() >= 1) {
                                        for (DerNode pi : readChildren(appParts.get(0).content)) {
                                            List<DerNode> piFields = readChildren(pi.content);
                                            if (!piFields.isEmpty()) {
                                                attestedPkgs.add(new String(piFields.get(0).content, StandardCharsets.UTF_8));
                                            }
                                        }
                                    }
                                    if (appParts.size() >= 2) {
                                        for (DerNode d : readChildren(appParts.get(1).content)) {
                                            attestedSigners.add(toHex(d.content));
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!Boolean.TRUE.equals(deviceLocked) || !Integer.valueOf(0).equals(bootState)) {
                        failures.add("Verified Boot policy FAILED: deviceLocked=" + deviceLocked + ", verifiedBootState=" + bootState + " (expected true & 0/VERIFIED).");
                    } else {
                        passes.add("Verified Boot VERIFIED (GREEN) & Bootloader LOCKED · BootKey=" + bootKeyHex + " · vbmeta=" + bootHashHex);
                    }
                    if (!Integer.valueOf(0).equals(origin)) {
                        failures.add("Key origin is not GENERATED (0): got " + origin);
                    } else {
                        passes.add("Key origin is hardware GENERATED (0).");
                    }
                    if (expectedBootKey != null && !expectedBootKey.equalsIgnoreCase(bootKeyHex)) {
                        failures.add("VerifiedBootKey mismatch: expected " + expectedBootKey + ", got " + bootKeyHex);
                    }
                    if (expectedPkg != null && !attestedPkgs.contains(expectedPkg)) {
                        failures.add("App package binding mismatch: expected " + expectedPkg + ", attested=" + attestedPkgs);
                    } else if (expectedPkg != null) {
                        passes.add("AttestationApplicationId package binding verified: " + expectedPkg);
                    }
                    if (expectedSigner != null && !attestedSigners.contains(expectedSigner)) {
                        failures.add("App signer SHA-256 binding mismatch: expected " + expectedSigner + ", attested=" + attestedSigners);
                    } else if (expectedSigner != null) {
                        passes.add("AttestationApplicationId signer SHA-256 verified: " + expectedSigner);
                    }
                }
            }
        }

        System.out.println("=== ATLAS INDEPENDENT OFF-DEVICE ATTESTATION VERIFIER ===");
        for (String p : passes) System.out.println("  [PASS] " + p);
        for (String f : failures) System.out.println("  [FAIL] " + f);

        if (failures.isEmpty()) {
            System.out.println("VERDICT: VERIFIED PASS");
            System.exit(0);
        } else {
            System.out.println("VERDICT: REJECTED (" + failures.size() + " failure(s))");
            System.exit(1);
        }
    }
}

package com.google.android.accessibility.talkback.preference.base;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

/**
 * The check of the activation keys without any part of Android. A key is the text (base 32) of 78 bytes:
 * 14 bytes of the data (version, program, code of the phone, last day) and 64 bytes of the signature
 * ECDSA P-256 of the developer. The program has only the public key, so a key cannot be made without the generator.
 */
final class LicenseCore {
    private LicenseCore() { }

    static final int VERSION = 1;
    static final int FOREVER = 0xFFFF;
    /** 2026-01-01 00:00 UTC in milliseconds: the days of the keys are counted from it. */
    static final long EPOCH_MS = 1767225600000L;
    static final long DAY_MS = 86400000L;

    private static final String PUB_X = "564ad6ec15aeb692f567c68bf051679fa695953ebfa1bb56761d162fa8e9dd3c";
    private static final String PUB_Y = "f934dec59824731ebd6f023951496af76aaf303e6196eafc931ba5ffad6f0d96";

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    static String base32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
            buffer &= (1 << bits) - 1;
        }
        if (bits > 0) sb.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        return sb.toString();
    }

    /** The bytes of the text, or null when the text has other letters. */
    static byte[] unbase32(String text) {
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toUpperCase(text.charAt(i));
            if (c == '0') c = 'O';
            if (c == '1') c = 'L';
            if (c == '8') c = 'B';
            if (ALPHABET.indexOf(c) >= 0) {
                clean.append(c);
            } else if (Character.isLetterOrDigit(c)) {
                return null;
            }
        }
        int n = clean.length() * 5 / 8;
        byte[] out = new byte[n];
        int buffer = 0;
        int bits = 0;
        int pos = 0;
        for (int i = 0; i < clean.length() && pos < n; i++) {
            buffer = (buffer << 5) | ALPHABET.indexOf(clean.charAt(i));
            bits += 5;
            if (bits >= 8) {
                out[pos++] = (byte) ((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
                buffer &= (1 << bits) - 1;
            }
        }
        return out;
    }

    /** The code of the phone for the program: 10 bytes of the hash of the identifier of the phone. */
    static byte[] deviceBytes(int product, String androidId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(("nika-lic|" + product + "|" + androidId).getBytes("UTF-8"));
            return Arrays.copyOf(h, 10);
        } catch (Exception e) {
            return new byte[10];
        }
    }

    /** The code of the phone for people: 16 letters in groups of four. */
    static String deviceCode(int product, String androidId) {
        String s = base32(deviceBytes(product, androidId));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && i % 4 == 0) sb.append('-');
            sb.append(s.charAt(i));
        }
        return sb.toString();
    }

    private static byte[] derOf(byte[] p1363) {
        byte[] r = intBytes(Arrays.copyOfRange(p1363, 0, 32));
        byte[] s = intBytes(Arrays.copyOfRange(p1363, 32, 64));
        int len = 2 + r.length + 2 + s.length;
        byte[] der = new byte[2 + len];
        int i = 0;
        der[i++] = 0x30;
        der[i++] = (byte) len;
        der[i++] = 0x02;
        der[i++] = (byte) r.length;
        System.arraycopy(r, 0, der, i, r.length);
        i += r.length;
        der[i++] = 0x02;
        der[i++] = (byte) s.length;
        System.arraycopy(s, 0, der, i, s.length);
        return der;
    }

    /** A number of 32 bytes as the whole number of DER: without leading zeros, with one zero when the first bit is set. */
    private static byte[] intBytes(byte[] v) {
        int start = 0;
        while (start < v.length - 1 && v[start] == 0) start++;
        int length = v.length - start;
        boolean pad = (v[start] & 0x80) != 0;
        byte[] out = new byte[length + (pad ? 1 : 0)];
        System.arraycopy(v, start, out, pad ? 1 : 0, length);
        return out;
    }

    private static boolean verify(byte[] payload, byte[] p1363) {
        try {
            AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
            ap.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec spec = ap.getParameterSpec(ECParameterSpec.class);
            BigInteger x = new BigInteger(PUB_X, 16);
            BigInteger y = new BigInteger(PUB_Y, 16);
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), spec));
            Signature sig = Signature.getInstance("SHA256withECDSA");
            sig.initVerify(key);
            sig.update(payload);
            return sig.verify(derOf(p1363));
        } catch (Exception e) {
            return false;
        }
    }

    /** Result of the check of a key. */
    static final class Result {
        final int status;
        final int lastDay;

        Result(int status, int lastDay) {
            this.status = status;
            this.lastDay = lastDay;
        }
    }

    static final int OK = 0;
    static final int BAD_FORMAT = 1;
    static final int BAD_SIGNATURE = 2;
    static final int OTHER_PROGRAM = 3;
    static final int OTHER_PHONE = 4;

    /** Checks the key for the program and the phone. The day of the end is in the result (FOREVER: no end). */
    static Result check(String key, int product, byte[] device) {
        byte[] raw = key == null ? null : unbase32(key);
        if (raw == null || raw.length != 78 || raw[0] != VERSION) return new Result(BAD_FORMAT, 0);
        byte[] payload = Arrays.copyOfRange(raw, 0, 14);
        byte[] sig = Arrays.copyOfRange(raw, 14, 78);
        if (!verify(payload, sig)) return new Result(BAD_SIGNATURE, 0);
        if ((payload[1] & 0xff) != product) return new Result(OTHER_PROGRAM, 0);
        if (!Arrays.equals(Arrays.copyOfRange(payload, 2, 12), device)) return new Result(OTHER_PHONE, 0);
        int day = ((payload[12] & 0xff) << 8) | (payload[13] & 0xff);
        return new Result(OK, day);
    }
}

package com.dummy.home;

import java.nio.charset.StandardCharsets;

/** Sign-in code for Microsoft's free read-aloud voices (Sec-MS-GEC, version 2). */
public final class Gec {
    private Gec() {}

    private static final int[] SHA_INITIAL = {0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A, 0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19};
    private static final int[] SHA_STATE = {0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A, 0x6C006F49, 0x04BD35AB, 0xFEB0A7E4, 0x03EFFBD2};
    private static final int[] SHA_SCHEDULE = {0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA, 0xA622EE8C, 0xD1DD9491, 0xC0DD25A0, 0xF9E70AB6, 0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33, 0xD258B060, 0x72766564};
    private static final int[] K = {0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5, 0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3, 0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174, 0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA, 0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967, 0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13, 0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85, 0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070, 0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3, 0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208, 0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2};
    private static final int ADJ = 0xC9DC06A7;
    private static final int SIG0_ADJ = 0x059C0B80;
    private static final int SIG1_ADJ = 0x000B92C0;
    private static final int[] CS64_COEF = {0xE82E91B1, 0x44DE24C6, 0x3BEB65BC, 0xC89C5933, 0x8D1EC211, 0x314EF5D5, 0xE92491B1, 0xF0A5B9D5, 0x06064CF3, 0xDA79FA60, 0xBED20560, 0x89F9C9F8, 0x35FA38C6, 0xCB49E3C6,
        0xB32700D0, 0x88DFF51D, 0x29514038, 0xB328CBDF, 0xD405B4D5, 0x26E55F3C, 0x607801C6, 0x82B2C1FB, 0xFA51A3DA, 0x207CC464, 0x3C3C74F3, 0xD2D14B61, 0xBB04A2C1, 0xC5626167};
    private static final int CS64_FACTOR = 0x82893933;
    private static final int CS64_ADJ0 = 0xF2F90B1A;
    private static final int CS64_ADJ1 = 0x0B1A0000;
    private static final long WIN_EPOCH = 11644473600L;
    private static final String TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";

    private static int rol16(int v) { return (v << 16) | (v >>> 16); }
    private static int sigma0(int x) { return (x >>> 7) ^ (x << 25) ^ (x >>> 18) ^ (x << 14) ^ (x >>> 3); }
    private static int sigma1(int x) { return (x >>> 17) ^ (x << 15) ^ (x >>> 19) ^ (x << 13) ^ (x >>> 10); }

    private static int[] rounds(int[] state, int[] w, int first) {
        int a = state[0], b = state[1], c = state[2], d = state[3], e = state[4], f = state[5], g = state[6], h = state[7];
        for (int i = first; i < 64; i++) {
            int k = (first == 14 && i == 14) ? ADJ : K[i];
            int t1 = h + (Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25))
                    + (g ^ (e & (f ^ g))) + k + w[i];
            int t2 = (Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22))
                    + ((a & b) | (c & (a | b)));
            h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
        }
        return new int[]{a, b, c, d, e, f, g, h};
    }

    private static void expand(int[] w, int from) {
        for (int i = from; i < 64; i++) {
            w[i] = sigma1(w[i - 2]) + w[i - 7] + sigma0(w[i - 15]) + w[i - 16];
        }
    }

    private static int be32(byte[] d, int o, int n) {
        int v = 0;
        for (int i = 0; i < n; i++) v = (v << 8) | (d[o + i] & 0xFF);
        return v;
    }

    private static int[] shaInit(byte[] data) {
        int[] w = new int[64];
        w[14] = be32(data, 0, 3);
        w[15] = be32(data, 3, 4);
        for (int i = 16; i < 30; i++) {
            int v = SHA_SCHEDULE[i - 16];
            if (i - 2 >= 14) v += (i == 16) ? (sigma1(w[i - 2]) ^ SIG1_ADJ) : sigma1(w[i - 2]);
            if (i - 7 >= 14) v += w[i - 7];
            if (i - 15 >= 14) v += (i == 29) ? (sigma0(w[i - 15]) ^ SIG0_ADJ) : sigma0(w[i - 15]);
            w[i] = v;
        }
        w[30] = sigma1(w[28]) + w[23] + sigma0(w[15]) + w[14] + ADJ - K[14];
        expand(w, 31);
        int[] working = rounds(SHA_STATE, w, 14);
        int[] out = new int[8];
        for (int i = 0; i < 8; i++) out[i] = SHA_INITIAL[i] + working[i];
        return out;
    }

    private static int[] shaDigest(byte[] data) {
        long length = 57L + data.length;
        int tail = data.length - 7;
        int zeros = (int) (((55 - length) % 64 + 64) % 64);
        byte[] p = new byte[tail + 1 + zeros + 8];
        System.arraycopy(data, 7, p, 0, tail);
        p[tail] = (byte) 0x80;
        long bits = length * 8;
        for (int i = 0; i < 8; i++) p[p.length - 1 - i] = (byte) (bits >>> (8 * i));
        byte[] head = new byte[7];
        System.arraycopy(data, 0, head, 0, 7);
        int[] state = shaInit(head);
        for (int off = 0; off < p.length; off += 64) {
            int[] w = new int[64];
            for (int i = 0; i < 16; i++) w[i] = be32(p, off + i * 4, 4);
            expand(w, 16);
            int[] working = rounds(state, w, 0);
            for (int i = 0; i < 8; i++) state[i] += working[i];
        }
        return state;
    }

    private static int le32(byte[] d, int o) {
        return (d[o] & 0xFF) | ((d[o + 1] & 0xFF) << 8) | ((d[o + 2] & 0xFF) << 16) | ((d[o + 3] & 0xFF) << 24);
    }

    private static int[] cs64(byte[] data, int[] digest) {
        // the first two digest words, written little-endian then read back, are just the words themselves
        int keyA = Integer.reverseBytes(digest[0]) | 1;
        int keyB = Integer.reverseBytes(digest[1]) | 1;
        int[] factors = {keyA * CS64_FACTOR, keyB * CS64_FACTOR};
        int n = CS64_COEF.length / 2;
        byte[] shifted = new byte[1 + data.length];
        System.arraycopy(data, 0, shifted, 1, data.length);
        int wordCount = (shifted.length + 3) / 4;
        if (wordCount % 2 == 1) wordCount++;
        int total = n + wordCount;
        int[] terms = new int[total];
        int[] offsets = new int[total];
        for (int i = 0; i < n; i++) {
            terms[i] = CS64_COEF[i] * factors[i % 2];
            offsets[i] = CS64_COEF[n + i];
        }
        byte[] padded = new byte[wordCount * 4];
        System.arraycopy(shifted, 0, padded, 0, shifted.length);
        for (int i = 0; i < wordCount; i++) {
            int word = le32(padded, i * 4);
            int term = word * (i % 2 == 0 ? keyA : keyB);
            int offset = rol16(word) * (i % 2 == 0 ? 0xEF0569FB : 0xC31713DB);
            if (i == 0) {
                term += CS64_ADJ0 * factors[0];
                offset += CS64_ADJ1;
            }
            terms[n + i] = term;
            offsets[n + i] = offset;
        }
        int swapAcc = 0, swapLast = 0, state = 0, acc = 0;
        for (int i = 0; i < total; i += 2) {
            int x = terms[i], y = terms[i + 1];
            int t = rol16(offsets[i] + x);
            int q = t * 0x76F50F34;
            swapAcc += rol16(q) * 0xC3EFEA97 + q;
            t = rol16(offsets[i + 1] + y);
            q = t * 0x1881CE3C;
            swapLast = rol16(q) * 0x35BD1EC9 + q;
            swapAcc = swapAcc + swapLast;

            state = state * keyA + x;
            state = rol16(state) * 0xCF98B111;
            state = rol16(state) * 0x87085B9F;
            state = rol16(state) * 0x12CEB96D;
            state = rol16(state) * 0x257E1D83;
            acc += state;
            t = state * keyB + y;
            t = rol16(t) * 0xA27416F5;
            t = rol16(t) * 0xD38396FF;
            state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69;
            acc = acc + state;
        }
        return new int[]{swapLast ^ state, swapAcc ^ acc};
    }

    private static String hexLe(int v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) sb.append(String.format("%02X", (v >>> (8 * i)) & 0xFF));
        return sb.toString();
    }

    private static String hexBe(int v) { return String.format("%08X", v); }

    /** The token value for a given unix time in seconds. */
    public static String token(long unixSeconds) {
        long secs = unixSeconds + WIN_EPOCH;
        secs -= secs % 300;
        long ticks = secs * 10_000_000L;
        byte[] data = (Long.toString(ticks) + TOKEN).getBytes(StandardCharsets.US_ASCII);
        int[] digest = shaDigest(data);
        int[] c = cs64(data, digest);
        StringBuilder sb = new StringBuilder();
        sb.append(hexLe(c[0])).append(hexLe(c[1])).append('-');
        for (int v : digest) sb.append(hexBe(v));
        return sb.toString();
    }

    public static void main(String[] args) {
        for (String a : args) System.out.println(a + " " + token((long) Double.parseDouble(a)));
    }
}

/*
 * Copyright 2026 BA3MCP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package wxsat;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * 气象卫星数字下行链路的真实调制解调模型：LRPT（OQPSK 72 ksym/s）、HRIT（BPSK）与 AHRPT（QPSK）。
 *
 * <p>发射端：1024 字节 CCSDS CADU（4 字节 ASM 0x1ACFFC1D + 4×RS(255,223) 交织 1020 字节）→ CCSDS 加扰 →
 * NRZ-M 差分 → K=7 速率 1/2 卷积编码（G1=171 oct / G2=133 oct）→ 符号映射 → 根升余弦脉冲成形
 * （β=0.35，每符号 4 采样，每侧 5 符号）；OQPSK 的 Q 支路延迟半符号（对应 OQPSK 参考实现）。
 *
 * <p>接收端：匹配滤波（同一 RRC 滤波器）后在符号峰值采样 → 载波相位模糊搜索（BPSK 2 种 / QPSK·OQPSK 4 种，
 * 以 ASM 编码前 64 位的相关值最大者锁定）→ 硬判决 Viterbi 译码（64 状态）→ 由重编码与接收硬比特对比估计 BER →
 * NRZ-M 解码 → CCSDS 解扰 → 4 路 RS 码字纠错（每码字最多 16 字节）。每个 RS 码字对应一行 4 个像元分段，
 * 仅不可纠分段产生乱码/丢段；所有统计量（相关值 40..64、BER、逐码字 RS 纠错数、星座点）均来自这条链路。
 */
public final class LrptLink {
    public static final int CADU_BYTES = 1024;
    public static final int ASM_BYTES = 4;
    public static final int PAYLOAD_BYTES = 1020;
    public static final int RS_DATA = 223;
    public static final int RS_PARITY = 32;
    public static final int RS_TOTAL = 255;
    public static final int INTERLEAVE = 4;
    public static final int INFO_BITS = CADU_BYTES * 8;
    public static final int CODED_BITS = INFO_BITS * 2;
    public static final int SYMBOLS = CODED_BITS / 2;
    public static final int SYMBOL_RATE = 72_000;
    public static final byte[] ASM = {0x1A, (byte) 0xCF, (byte) 0xFC, 0x1D};
    /** Modulation family used by the downlink. */
    public enum Mod { BPSK, QPSK, OQPSK }
    /** Samples per symbol for RRC pulse shaping / matched filtering. */
    static final int SPS = 4;
    /** RRC half-span in symbols (taps = 2*RRC_HALF*SPS + 1). */
    static final int RRC_HALF = 5;
    private static final float[] RRC = new float[(2 * RRC_HALF * SPS) + 1];
    /** OQPSK symbol amplitude per quadrature component (unit symbol energy). */
    private static final double INV_SQRT2 = 0.7071067811865476;
    /** Threshold margin → Eb/N0 offset (dB); calibrated so margin 0 dB sits at the RS decoding cliff. */
    private static final double EB_NO_OFFSET_DB = 2.5;
    private static final double CORRELATOR_LOCK = 0.45;
    private static final int MAX_CONSTELLATION = 64;

    // GF(256) with CCSDS primitive polynomial x^8 + x^7 + x^2 + x + 1 = 0x187.
    private static final int PRIM = 0x187;
    private static final int[] EXP = new int[512], LOG = new int[256];
    /** CCSDS RS(255,223) generator polynomial coefficients, high degree first (palindromic, 33 entries). */
    private static final int[] GEN = new int[RS_PARITY + 1];
    private static final byte[] ASM_CODED = new byte[ASM_BYTES * 16];
    // Reusable per-thread scratch buffers: avoid allocating ~1 MB of waveform arrays for every decoded row.
    private static final int WAVE_CAP = (CODED_BITS - 1) * SPS + RRC.length + 8;
    private static final ThreadLocal<double[]> T_SYM_I = ThreadLocal.withInitial(() -> new double[CODED_BITS]);
    private static final ThreadLocal<double[]> T_SYM_Q = ThreadLocal.withInitial(() -> new double[SYMBOLS]);
    private static final ThreadLocal<double[]> T_WAVE_I = ThreadLocal.withInitial(() -> new double[WAVE_CAP]);
    private static final ThreadLocal<double[]> T_WAVE_Q = ThreadLocal.withInitial(() -> new double[SYMBOLS * SPS + SPS + RRC.length + 8]);
    private static final ThreadLocal<double[]> T_OUT_I = ThreadLocal.withInitial(() -> new double[CODED_BITS]);
    private static final ThreadLocal<double[]> T_OUT_Q = ThreadLocal.withInitial(() -> new double[SYMBOLS]);

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            EXP[i + 255] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= PRIM;
        }
        int[] poly = {1};
        for (int i = 112; i < 144; i++) {
            int root = EXP[i];
            int[] next = new int[poly.length + 1];
            for (int j = 0; j < poly.length; j++) {
                next[j] ^= poly[j];
                next[j + 1] ^= mul(poly[j], root);
            }
            poly = next;
        }
        System.arraycopy(poly, 0, GEN, 0, GEN.length);

        // Root-raised-cosine pulse (roll-off 0.35), normalized so matched filtering has unit peak gain.
        double beta = 0.35, sum = 0;
        int len = RRC.length;
        for (int m = 0; m < len; m++) {
            double t = (m - RRC_HALF * SPS) / (double) SPS;
            double v, eps = 1e-9;
            if (Math.abs(t) < eps) {
                v = 1 - beta + 4 * beta / Math.PI;
            } else if (Math.abs(Math.abs(t) - 1 / (4 * beta)) < eps) {
                v = (beta / Math.sqrt(2)) * ((1 + 2 / Math.PI) * Math.sin(Math.PI / (4 * beta))
                        + (1 - 2 / Math.PI) * Math.cos(Math.PI / (4 * beta)));
            } else {
                v = (Math.sin(Math.PI * t * (1 - beta)) + 4 * beta * t * Math.cos(Math.PI * t * (1 + beta)))
                        / (Math.PI * t * (1 - Math.pow(4 * beta * t, 2)));
            }
            RRC[m] = (float) v;
            sum += v * v;
        }
        double norm = Math.sqrt(sum);
        for (int m = 0; m < len; m++) RRC[m] /= (float) norm;

        byte[] asmBits = bytesToBits(ASM);
        nrzmEncode(asmBits);
        byte[] asmCoded = convEncode(bitsToBytes(asmBits));
        System.arraycopy(asmCoded, 0, ASM_CODED, 0, ASM_CODED.length);
    }

    private LrptLink() {}

    /** Releases this thread's waveform scratch buffers (call from Station.stop() on the server thread). */
    static void clearBuffers() {
        T_SYM_I.remove(); T_SYM_Q.remove(); T_WAVE_I.remove(); T_WAVE_Q.remove(); T_OUT_I.remove(); T_OUT_Q.remove();
    }

    private static int mul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[LOG[a] + LOG[b]];
    }

    private static int inv(int a) {
        return a == 0 ? 0 : EXP[255 - LOG[a]];
    }

    /** CCSDS TM randomizer (x^8+x^7+x^5+x^3+1, seed 0xFF), applied in place to [off, off+len). */
    static void ccsdsRandomize(byte[] data, int off, int len) {
        int lfsr = 0xFF;
        for (int i = 0; i < len; i++) {
            int pn = 0;
            for (int b = 0; b < 8; b++) {
                pn = (pn << 1) | ((lfsr >> 7) & 1);
                int fb = (lfsr ^ (lfsr >> 2) ^ (lfsr >> 4) ^ (lfsr >> 7)) & 1;
                lfsr = ((lfsr << 1) | fb) & 0xFF;
            }
            data[off + i] ^= (byte) pn;
        }
    }

    /** Systematic RS(255,223) encode of a 223-byte message block into a 255-byte codeword. */
    static void rsEncode(byte[] msg, int msgOff, byte[] out, int outOff) {
        int[] parity = new int[RS_PARITY];
        System.arraycopy(msg, msgOff, out, outOff, RS_DATA);
        for (int i = 0; i < RS_DATA; i++) {
            int feedback = (msg[msgOff + i] & 0xFF) ^ parity[0];
            System.arraycopy(parity, 1, parity, 0, RS_PARITY - 1);
            parity[RS_PARITY - 1] = 0;
            if (feedback != 0) {
                for (int j = 0; j < RS_PARITY; j++) parity[j] ^= mul(GEN[j + 1], feedback);
            }
        }
        for (int j = 0; j < RS_PARITY; j++) out[outOff + RS_DATA + j] = (byte) parity[j];
    }

    /** RS(255,223) decode in place. Returns corrected symbol count (0..16), or -1 if uncorrectable. */
    static int rsDecode(byte[] cw, int off) {
        int[] s = new int[RS_PARITY];
        int nonzero = 0;
        for (int i = 0; i < RS_PARITY; i++) {
            int root = EXP[112 + i], v = 0;
            for (int k = 0; k < RS_TOTAL; k++) v = mul(v, root) ^ (cw[off + k] & 0xFF);
            s[i] = v;
            if (v != 0) nonzero++;
        }
        if (nonzero == 0) return 0;
        // Berlekamp-Massey error locator Λ(x) = 1 + C1 x + ... + CL x^L.
        int[] c = new int[RS_PARITY + 1], b = new int[RS_PARITY + 1];
        c[0] = 1; b[0] = 1;
        int l = 0, m = 1, bb = 1;
        for (int n = 0; n < RS_PARITY; n++) {
            int d = s[n];
            for (int i = 1; i <= l; i++) d ^= mul(c[i], s[n - i]);
            if (d == 0) { m++; continue; }
            int[] t = c.clone();
            int coef = mul(d, inv(bb));
            for (int i = 0; i + m <= RS_PARITY; i++) {
                if (b[i] != 0) c[i + m] ^= mul(coef, b[i]);
            }
            if (2 * l <= n) { l = n + 1 - l; b = t; bb = d; m = 1; } else m++;
        }
        if (l == 0 || l > RS_PARITY / 2) return -1;
        // Chien search over coefficient positions k=0..254 (degree 254-k).
        int[] pos = new int[l];
        int count = 0;
        for (int k = 0; k < RS_TOTAL; k++) {
            int xInv = EXP[(k + 1) % 255];
            int v = c[l];
            for (int i = l - 1; i >= 0; i--) v = mul(v, xInv) ^ c[i];
            if (v == 0) {
                if (count >= l) return -1;
                pos[count++] = k;
            }
        }
        if (count != l) return -1;
        // Solve Y_j from S_i = Σ Y_j X_j^i (X_j = α^(254-pos_j)); magnitude e_j = Y_j * X_j^-112.
        int[] xj = new int[l];
        for (int j = 0; j < l; j++) xj[j] = EXP[254 - pos[j]];
        int[][] a = new int[l][l + 1];
        for (int i = 0; i < l; i++) {
            for (int j = 0; j < l; j++) a[i][j] = gfPow(xj[j], i);
            a[i][l] = s[i];
        }
        for (int col = 0; col < l; col++) {
            int piv = -1;
            for (int r = col; r < l; r++) if (a[r][col] != 0) { piv = r; break; }
            if (piv < 0) return -1;
            if (piv != col) { int[] tmp = a[piv]; a[piv] = a[col]; a[col] = tmp; }
            int ip = inv(a[col][col]);
            for (int j = col; j <= l; j++) a[col][j] = mul(a[col][j], ip);
            for (int r = 0; r < l; r++) {
                if (r == col || a[r][col] == 0) continue;
                int f = a[r][col];
                for (int j = col; j <= l; j++) a[r][j] ^= mul(f, a[col][j]);
            }
        }
        for (int j = 0; j < l; j++) {
            int y = a[j][l];
            int exp112 = (112 * (254 - pos[j])) % 255;
            int mag = mul(y, EXP[(255 - exp112) % 255]);
            cw[off + pos[j]] ^= (byte) mag;
        }
        // Verify all syndromes vanish after the correction.
        for (int i = 0; i < RS_PARITY; i++) {
            int root = EXP[112 + i], v = 0;
            for (int k = 0; k < RS_TOTAL; k++) v = mul(v, root) ^ (cw[off + k] & 0xFF);
            if (v != 0) return -1;
        }
        return l;
    }

    private static int gfPow(int a, int n) {
        if (n == 0) return 1;
        if (a == 0) return 0;
        return EXP[(LOG[a] * n) % 255];
    }

    /** CCSDS K=7 rate 1/2 convolutional encoder: G1=0x79 (171 oct), G2=0x5B (133 oct), MSB-first bits. */
    static byte[] convEncode(byte[] data) {
        byte[] out = new byte[data.length * 16];
        int reg = 0, n = 0;
        for (int idx = 0; idx < data.length; idx++) {
            int byteVal = data[idx] & 0xFF;
            for (int b = 7; b >= 0; b--) {
                int bit = (byteVal >> b) & 1;
                reg = ((reg << 1) | bit) & 0x7F;
                out[n++] = (byte) (Integer.bitCount(reg & 0x79) & 1);
                out[n++] = (byte) (Integer.bitCount(reg & 0x5B) & 1);
            }
        }
        return out;
    }

    /** Hard-decision K=7 rate 1/2 Viterbi decoder (64 states, known zero start, best-metric tail). */
    static byte[] viterbiDecode(byte[] coded) {
        int steps = coded.length / 2;
        int[] metric = new int[64], next = new int[64];
        Arrays.fill(metric, 1 << 20);
        metric[0] = 0;
        long[] decisions = new long[steps];
        for (int t = 0; t < steps; t++) {
            Arrays.fill(next, 1 << 20);
            int rp = ((coded[2 * t] & 1) << 1) | (coded[2 * t + 1] & 1);
            long dec = 0;
            for (int s = 0; s < 64; s++) {
                int ms = metric[s];
                if (ms >= 1 << 20) continue;
                for (int b = 0; b < 2; b++) {
                    int reg = ((s << 1) | b) & 0x7F;
                    int ns = reg & 0x3F;
                    int out = ((Integer.bitCount(reg & 0x79) & 1) << 1) | (Integer.bitCount(reg & 0x5B) & 1);
                    int val = ms + Integer.bitCount(out ^ rp);
                    if (val < next[ns]) {
                        next[ns] = val;
                        if (((s >> 5) & 1) != 0) dec |= 1L << ns; else dec &= ~(1L << ns);
                    }
                }
            }
            int[] tmp = metric; metric = next; next = tmp;
            decisions[t] = dec;
        }
        int best = 0;
        for (int s = 1; s < 64; s++) if (metric[s] < metric[best]) best = s;
        byte[] out = new byte[steps / 8];
        int state = best;
        for (int t = steps - 1; t >= 0; t--) {
            if ((state & 1) != 0) out[t >> 3] |= (byte) (1 << (7 - (t & 7)));
            int choice = (int) ((decisions[t] >>> state) & 1L);
            state = (state >> 1) | (choice << 5);
        }
        return out;
    }

    /** NRZ-M differential encode/decode in place over MSB-first bits (byte array of 0/1 values). */
    static void nrzmEncode(byte[] bits) {
        int prev = 0;
        for (int i = 0; i < bits.length; i++) {
            prev ^= bits[i] & 1;
            bits[i] = (byte) prev;
        }
    }

    static void nrzmDecode(byte[] bits) {
        int prev = 0;
        for (int i = 0; i < bits.length; i++) {
            int cur = bits[i] & 1;
            bits[i] = (byte) (cur ^ prev);
            prev = cur;
        }
    }

    private static byte[] bytesToBits(byte[] data) {
        byte[] bits = new byte[data.length * 8];
        int n = 0;
        for (int idx = 0; idx < data.length; idx++) {
            int v = data[idx] & 0xFF;
            for (int b = 7; b >= 0; b--) bits[n++] = (byte) ((v >> b) & 1);
        }
        return bits;
    }

    private static byte[] bitsToBytes(byte[] bits) {
        byte[] out = new byte[bits.length / 8];
        for (int i = 0; i < out.length; i++) {
            int v = 0;
            for (int b = 0; b < 8; b++) v = (v << 1) | (bits[i * 8 + b] & 1);
            out[i] = (byte) v;
        }
        return out;
    }

    /** Builds the 1024-byte CADU: 4-byte ASM (not randomized) + randomized interleaved RS(255,223) payload. */
    static byte[] buildCadu(byte[] payload892) {
        if (payload892.length != RS_DATA * INTERLEAVE) throw new IllegalArgumentException("CCSDS payload must be 892 bytes");
        byte[] cw = new byte[INTERLEAVE * RS_TOTAL];
        for (int blk = 0; blk < INTERLEAVE; blk++) rsEncode(payload892, blk * RS_DATA, cw, blk * RS_TOTAL);
        byte[] interleaved = new byte[PAYLOAD_BYTES];
        for (int p = 0; p < RS_TOTAL; p++) {
            for (int blk = 0; blk < INTERLEAVE; blk++) interleaved[p * INTERLEAVE + blk] = cw[blk * RS_TOTAL + p];
        }
        ccsdsRandomize(interleaved, 0, PAYLOAD_BYTES);
        byte[] cadu = new byte[CADU_BYTES];
        System.arraycopy(ASM, 0, cadu, 0, ASM_BYTES);
        System.arraycopy(interleaved, 0, cadu, ASM_BYTES, PAYLOAD_BYTES);
        return cadu;
    }

    /** Full transmit chain: CADU → NRZ-M bits → K=7 convolutional coded bits (16384). */
    static byte[] encodeCodedBits(byte[] payload892) {
        byte[] bits = bytesToBits(buildCadu(payload892));
        nrzmEncode(bits);
        return convEncode(bitsToBytes(bits));
    }

    /** Symbol mapping from the OQPSK reference: (b0,b1) → 45°/135°/-135°/-45°; returns unit-energy {I,Q}. */
    static double[] mapSymbol(int b0, int b1) {
        double i = b1 == 0 ? INV_SQRT2 : -INV_SQRT2;
        double q = b0 == 0 ? INV_SQRT2 : -INV_SQRT2;
        return new double[] {i, q};
    }

    /** Pulse shaping with RRC into a reusable buffer: places each symbol's pulse at k*SPS + qOffset samples. */
    private static void shapeInto(double[] symbols, int kCount, int qOffset, double[] x) {
        int l = RRC.length, len = (kCount - 1) * SPS + qOffset + l;
        Arrays.fill(x, 0, len, 0.0);
        for (int k = 0; k < kCount; k++) {
            double a = symbols[k];
            if (a == 0) continue;
            int base = k * SPS + qOffset;
            for (int j = 0; j < l; j++) x[base + j] += a * RRC[j];
        }
    }

    /** Matched filter output sampled at the symbol peak for a pulse starting at baseSample. */
    private static double matched(double[] x, int baseSample) {
        int n = baseSample + 2 * RRC_HALF * SPS, l = RRC.length;
        double sum = 0;
        for (int j = 0; j < l; j++) sum += RRC[j] * x[n - j];
        return sum;
    }

    /** Demodulated symbol stream after matched filtering, phase-ambiguity resolution and ASM correlation. */
    private record Demod(byte[] hardBits, double correlation, double corrMetric, boolean locked, byte[] constellation) {}

    private static Demod demodulate(byte[] coded, Mod mod, double ebnoDb, SplittableRandom rnd) {
        double ebnoLin = Math.pow(10.0, ebnoDb / 10.0);
        byte[] hardBits = new byte[CODED_BITS];
        int maxC = Math.min(MAX_CONSTELLATION, mod == Mod.BPSK ? CODED_BITS : SYMBOLS);
        byte[] constellation = new byte[maxC * 2];
        double correlation;
        if (mod == Mod.BPSK) {
            // Real BPSK waveform: 1 coded bit per symbol, matched-filter noise std = sqrt(1/EbN0).
            double[] syms = T_SYM_I.get();
            for (int k = 0; k < CODED_BITS; k++) syms[k] = (coded[k] & 1) == 0 ? 1.0 : -1.0;
            double[] x = T_WAVE_I.get();
            shapeInto(syms, CODED_BITS, 0, x);
            double sigma = Math.sqrt(1.0 / ebnoLin);
            double[] v = T_OUT_I.get();
            for (int k = 0; k < CODED_BITS; k++) {
                v[k] = matched(x, k * SPS) + rnd.nextGaussian() * sigma;
                if (k < maxC) {
                    constellation[2 * k] = (byte) Math.clamp(Math.round(v[k] * 127.0), -127, 127);
                    constellation[2 * k + 1] = 0;
                }
            }
            // Carrier phase ambiguity: 0 or 180 degrees; pick the one maximizing ASM correlation.
            double best = -2;
            int bestInv = 0;
            for (int inv = 0; inv < 2; inv++) {
                int matches = 0;
                for (int k = 0; k < ASM_CODED.length; k++) {
                    int bit = (v[k] < 0 ? 1 : 0) ^ inv;
                    if (bit == ASM_CODED[k]) matches++;
                }
                double c = (matches * 2.0 - ASM_CODED.length) / ASM_CODED.length;
                if (c > best) { best = c; bestInv = inv; }
            }
            correlation = best;
            for (int k = 0; k < CODED_BITS; k++) hardBits[k] = (byte) ((v[k] < 0 ? 1 : 0) ^ bestInv);
        } else {
            // QPSK / OQPSK: 2 coded bits per symbol; OQPSK delays the Q branch by half a symbol.
            int offset = mod == Mod.OQPSK ? SPS / 2 : 0;
            double[] si = T_SYM_I.get(), sq = T_SYM_Q.get();
            for (int s = 0; s < SYMBOLS; s++) {
                double[] p = mapSymbol(coded[2 * s] & 1, coded[2 * s + 1] & 1);
                si[s] = p[0];
                sq[s] = p[1];
            }
            double[] xi = T_WAVE_I.get(), xq = T_WAVE_Q.get();
            shapeInto(si, SYMBOLS, 0, xi);
            shapeInto(sq, SYMBOLS, offset, xq);
            double sigma = Math.sqrt(1.0 / (2.0 * ebnoLin));
            double[] vi = T_OUT_I.get(), vq = T_OUT_Q.get();
            for (int s = 0; s < SYMBOLS; s++) {
                vi[s] = matched(xi, s * SPS) + rnd.nextGaussian() * sigma;
                vq[s] = matched(xq, s * SPS + offset) + rnd.nextGaussian() * sigma;
                if (s < maxC) {
                    constellation[2 * s] = (byte) Math.clamp(Math.round(vi[s] * 127.0), -127, 127);
                    constellation[2 * s + 1] = (byte) Math.clamp(Math.round(vq[s] * 127.0), -127, 127);
                }
            }
            // Carrier phase ambiguity: 4 rotations by multiples of 90°; pick best ASM correlation.
            double best = -2;
            int bestRot = 0;
            for (int rot = 0; rot < 4; rot++) {
                int matches = 0;
                for (int s = 0; s < ASM_CODED.length / 2; s++) {
                    double ri, rq;
                    switch (rot) {
                        case 0 -> { ri = vi[s]; rq = vq[s]; }
                        case 1 -> { ri = -vq[s]; rq = vi[s]; }
                        case 2 -> { ri = -vi[s]; rq = -vq[s]; }
                        default -> { ri = vq[s]; rq = -vi[s]; }
                    }
                    int b0 = rq < 0 ? 1 : 0, b1 = ri < 0 ? 1 : 0;
                    if (b0 == ASM_CODED[2 * s]) matches++;
                    if (b1 == ASM_CODED[2 * s + 1]) matches++;
                }
                double c = (matches * 2.0 - ASM_CODED.length) / ASM_CODED.length;
                if (c > best) { best = c; bestRot = rot; }
            }
            correlation = best;
            for (int s = 0; s < SYMBOLS; s++) {
                double ri, rq;
                switch (bestRot) {
                    case 0 -> { ri = vi[s]; rq = vq[s]; }
                    case 1 -> { ri = -vq[s]; rq = vi[s]; }
                    case 2 -> { ri = -vi[s]; rq = -vq[s]; }
                    default -> { ri = vq[s]; rq = -vi[s]; }
                }
                hardBits[2 * s] = (byte) (rq < 0 ? 1 : 0);
                hardBits[2 * s + 1] = (byte) (ri < 0 ? 1 : 0);
            }
        }
        boolean locked = correlation >= CORRELATOR_LOCK;
        double corrMetric = 40.0 + 24.0 * Math.clamp(correlation, 0.0, 1.0);
        return new Demod(hardBits, correlation, corrMetric, locked, constellation);
    }

    /** Full chain receive of one CADU: returns decoded payload, RS errors per codeword and link statistics. */
    record FrameResult(byte[] payload, int[] rsErrors, double ber, double correlation, double corrMetric, boolean locked, byte[] constellation) {}

    /**
     * Transmit a 892-byte payload through the selected real modulation chain with AWGN at the given SNR/threshold
     * and decode it. Statistics (correlator metric 40..64, Viterbi BER, per-codeword RS errors, constellation)
     * come directly from this run.
     */
    static FrameResult runFrame(byte[] payload892, double snrDb, double thresholdDb, long seed, Mod mod) {
        byte[] coded = encodeCodedBits(payload892);
        var rnd = new SplittableRandom(seed);
        double ebnoDb = (snrDb - thresholdDb) + EB_NO_OFFSET_DB;
        Demod dm = demodulate(coded, mod, ebnoDb, rnd);
        byte[] rxBits = dm.hardBits();
        double correlation = dm.correlation(), corrMetric = dm.corrMetric();
        boolean locked = dm.locked();
        byte[] constellation = dm.constellation();

        int[] rsErrors = {-1, -1, -1, -1};
        double ber = 1.0;
        byte[] outPayload = new byte[RS_DATA * INTERLEAVE];
        if (locked) {
            byte[] infoBytes = viterbiDecode(rxBits);
            // Estimate BER by re-encoding decoded bits and counting coded-bit mismatches against received hard bits.
            byte[] reCoded = convEncode(infoBytes);
            int mismatch = 0;
            for (int k = 0; k < CODED_BITS; k++) if (reCoded[k] != rxBits[k]) mismatch++;
            ber = mismatch / (double) CODED_BITS;
            byte[] infoBits = bytesToBits(infoBytes);
            nrzmDecode(infoBits);
            byte[] decodedBytes = bitsToBytes(infoBits);
            byte[] deinter = new byte[PAYLOAD_BYTES];
            System.arraycopy(decodedBytes, ASM_BYTES, deinter, 0, PAYLOAD_BYTES);
            ccsdsRandomize(deinter, 0, PAYLOAD_BYTES);
            int uncorr = 0;
            for (int blk = 0; blk < INTERLEAVE; blk++) {
                byte[] cw = new byte[RS_TOTAL];
                for (int p = 0; p < RS_TOTAL; p++) cw[p] = deinter[p * INTERLEAVE + blk];
                int err = rsDecode(cw, 0);
                rsErrors[blk] = err;
                if (err < 0) uncorr++;
                if (err >= 0) System.arraycopy(cw, 0, outPayload, blk * RS_DATA, RS_DATA);
            }
            if (uncorr == 0) {
                return new FrameResult(outPayload, rsErrors, ber, correlation, corrMetric, true, constellation);
            }
        }
        return new FrameResult(null, rsErrors, ber, correlation, corrMetric, locked, constellation);
    }

    /** Row-level CCSDS link statistics consumed by DigitalLink and the SatDump decoder panel. */
    public record Stats(boolean locked, int[] rsErrors, double ber, double correlation, double corrMetric, int rsCorrected, int uncorrectable, int unitsOk, String stage, byte[] constellation) {}

    /** Packs one scan row's image/mask bytes into the 892-byte CCSDS payload. */
    static byte[] rowPayload(byte[] va, byte[] vb, byte[] vm, int width) {
        byte[] payload = new byte[RS_DATA * INTERLEAVE];
        int n = 0;
        for (int i = 0; i < 297 && n < payload.length; i++) payload[n++] = va[i % width];
        for (int i = 0; i < 297 && n < payload.length; i++) payload[n++] = vb[i % width];
        for (int i = 0; i < 298 && n < payload.length; i++) payload[n++] = vm[Math.min(i, width - 1)];
        return payload;
    }

    /**
     * Runs the real CCSDS/OQPSK-BPSK-QPSK chain for one scan row. The four RS codewords map to four horizontal
     * pixel segments; returns per-codeword results and stage text.
     */
    static Stats decodeRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width, Mod mod) {
        byte[] payload = rowPayload(va, vb, vm, width);
        FrameResult r = runFrame(payload, snrDb, thresholdDb, seed, mod);
        int corrected = 0, uncorr = 0, ok = 0;
        for (int e : r.rsErrors) {
            if (e < 0) uncorr++; else { ok++; corrected += e; }
        }
        boolean rowLocked = r.locked && ok >= 1;
        String stage;
        if (!r.locked) stage = "帧同步未锁定（ASM 相关不足）";
        else if (uncorr > 0) stage = "RS 不可纠 ×" + uncorr + " · BER " + String.format(java.util.Locale.ROOT, "%.4f", r.ber);
        else if (corrected > 0) stage = "Viterbi/RS 锁定 · 已纠正 " + corrected + " 符号";
        else stage = "锁定 · CCSDS 帧校验通过";
        return new Stats(rowLocked, r.rsErrors, r.ber, r.correlation, r.corrMetric, corrected, uncorr, ok, stage, r.constellation);
    }

    static Stats decodeRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width) {
        return decodeRow(va, vb, vm, snrDb, thresholdDb, seed, width, Mod.OQPSK);
    }
}

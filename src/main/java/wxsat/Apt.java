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

import java.util.SplittableRandom;

/**
 * APT 编解码：NOAA 系列 137 MHz 模拟传真的真实行结构。
 *
 * <p>一行 2080 个采样（4160 采样/秒、2 行/秒）：
 * <pre>
 *   Sync A 28  |  可见光 909  |  Sync B 28  |  红外 909  |  遥测 45  |  空白 161
 * </pre>
 * Sync 是 1040 Hz 的 7 个整周期（4160/1040 正好 4 个采样一个周期），
 * A、B 两路 Sync 相位差 90°，接收端就靠这两个同步头判定行边界，
 * 找不到同步头的那一行整行丢弃——真实 APT 就是这样出黑条的。
 *
 * <p>调制是幅度调制：黑电平 15%，白 100%。解调端做包络检波再按
 * 黑/白电平线性拉伸到 0..255。噪声按信噪比折算成高斯白噪声叠在
 * 采样上，低仰角时信噪比掉下去，同步头就抓不住，自然产生丢行。
 */
public final class Apt {
    public static final int RATE = 4160;
    public static final int LINE = 2080;
    public static final int SYNC = 28;
    public static final int VIDEO = 909;
    public static final int TELE = 45;
    public static final int SPACE = LINE - SYNC * 2 - VIDEO * 2 - TELE;
    /** 黑电平与白电平。 */
    private static final double BLACK = 0.15;
    private static final double WHITE = 1.0;
    /** 同步头相关峰的判定门限（相对载波幅度）。 */
    private static final double LOCK = 0.30;

    private Apt() {}

    /** 一行原始数据：A 路、B 路各 909 像素，加 45 字节遥测。 */
    public record Line(byte[] a, byte[] b, byte[] tele) {
        public Line {
            if (a.length != VIDEO || b.length != VIDEO || tele.length != TELE) {
                throw new IllegalArgumentException("APT line size");
            }
        }
    }

    /** 把一行调制成 2080 个基带采样。amp 是到达接收机的载波幅度。 */
    public static float[] modulate(Line ln, double amp, double snrDb, SplittableRandom rnd) {
        float[] s = new float[LINE];
        double sigma = amp * (WHITE - BLACK) * Math.pow(10, -snrDb / 20);
        int i = 0;
        for (int n = 0; n < SYNC; n++, i++) {
            s[i] = (float) (amp * Math.sin(2 * Math.PI * n / 4.0));
        }
        for (int c = 0; c < VIDEO; c++, i++) {
            s[i] = (float) (amp * level(ln.a[c] & 0xff));
        }
        for (int n = 0; n < SYNC; n++, i++) {
            s[i] = (float) (amp * Math.sin(2 * Math.PI * n / 4.0 + Math.PI / 2));
        }
        for (int c = 0; c < VIDEO; c++, i++) {
            s[i] = (float) (amp * level(ln.b[c] & 0xff));
        }
        for (int c = 0; c < TELE; c++, i++) {
            s[i] = (float) (amp * level(ln.tele[c] & 0xff));
        }
        for (; i < LINE; i++) {
            s[i] = (float) (amp * BLACK);
        }
        for (int n = 0; n < LINE; n++) {
            s[n] += (float) (rnd.nextGaussian() * sigma);
        }
        return s;
    }

    private static double level(int v) {
        return BLACK + (WHITE - BLACK) * (v / 255.0);
    }

    /** 5-point binomial video low-pass before envelope detection: suppresses AM carrier white noise without smearing adjacent pixels. */
    private static float[] envelope(float[] s) {
        float[] env = new float[LINE];
        for (int n = 0; n < LINE; n++) {
            int a = (n + LINE - 2) % LINE, b = (n + LINE - 1) % LINE, c = (n + 2) % LINE, d = (n + 1) % LINE;
            env[n] = Math.abs((s[a] + 4 * s[b] + 6 * s[n] + 4 * s[d] + s[c]) * 0.0625f);
        }
        return env;
    }

    /** 解调一行。返回 null 表示这一行的同步头没抓住，整行丢弃。 */
    public static Line demodulate(float[] s, double amp) {
        if (s == null || s.length != LINE) return null;
        float[] env = envelope(s);
        double rms = 0;
        for (float v : s) rms += (double) v * v;
        rms = Math.sqrt(rms / LINE);
        if (rms <= 0) return null;
        if (!locked(s, 0, amp, rms) || !locked(s, SYNC + VIDEO, amp, rms)) return null;
        byte[] a = slice(env, SYNC, amp);
        byte[] b = slice(env, SYNC * 2 + VIDEO, amp);
        byte[] t = new byte[TELE];
        for (int c = 0; c < TELE; c++) {
            int idx = SYNC * 2 + VIDEO * 2 + c;
            t[c] = (byte) Math.clamp(Math.round((env[idx] / amp - BLACK) / (WHITE - BLACK) * 255), 0, 254);
        }
        return new Line(a, b, t);
    }

    /**
     * 同步头判定：1040 Hz 的相关峰既要相对载波幅度够大，也要明显高于本行噪声底。
     * 只用绝对门限的话，噪声大的行会被误判成同步，解出来全是雪花。
     */
    private static boolean locked(float[] s, int at, double amp, double rms) {
        double re = 0, im = 0;
        for (int n = 0; n < SYNC; n++) {
            double ph = 2 * Math.PI * n / 4.0;
            re += s[at + n] * Math.cos(ph);
            im += s[at + n] * Math.sin(ph);
        }
        double peak = Math.hypot(re, im) / SYNC;
        return peak > LOCK * amp && peak > 0.35 * rms;
    }

    public record Searched(Line line, int shift) {}

    /**
     * APT sync acquisition with a +-16 sample search window: weak or slightly mistuned carriers lock with an
     * offset, which produces the classic slanted/shifted APT picture instead of only clean or dropped lines.
     */
    public static Searched demodulateSearched(float[] s, double amp) {
        return demodulateSearched(s, amp, 0, 16);
    }

    /**
     * Sync acquisition bounded to [centerShift-searchRadius, centerShift+searchRadius].
     * Real APT demodulators track subcarrier phase from line to line rather than re-acquiring blind every line,
     * preventing random +-4-sample side-lobe jumps that tear coastlines horizontally.
     */
    public static Searched demodulateSearched(float[] s, double amp, int centerShift, int searchRadius) {
        if (s == null || s.length != LINE) return new Searched(null, 0);
        int shMin = Math.max(-24, centerShift - Math.max(0, searchRadius));
        int shMax = Math.min(24, centerShift + Math.max(0, searchRadius));
        double rms = 0;
        for (float v : s) rms += (double) v * v;
        rms = Math.sqrt(rms / LINE);
        if (rms <= 0) return new Searched(null, 0);
        int bestShift = Integer.MIN_VALUE;
        double bestScore = 0;
        for (int sh = shMin; sh <= shMax; sh++) {
            if (sh + SYNC < 0 || SYNC + VIDEO + sh + SYNC > LINE) continue;
            double re = 0, im = 0;
            for (int n = 0; n < SYNC; n++) { int ia = ((sh + n) % LINE + LINE) % LINE; double ph = 2 * Math.PI * n / 4.0; re += s[ia] * Math.cos(ph); im += s[ia] * Math.sin(ph); }
            double peakA = Math.hypot(re, im) / SYNC;
            if (peakA <= LOCK * amp || peakA <= 0.35 * rms) continue;
            int bAt = SYNC + VIDEO + sh;
            re = 0; im = 0;
            for (int n = 0; n < SYNC; n++) { double ph = 2 * Math.PI * n / 4.0; re += s[bAt + n] * Math.cos(ph); im += s[bAt + n] * Math.sin(ph); }
            double peakB = Math.hypot(re, im) / SYNC;
            if (peakB <= LOCK * amp * 0.9 || peakB <= 0.3 * rms) continue;
            double penalty = searchRadius < 8 ? Math.abs(sh - centerShift) * amp * 0.08 : Math.abs(sh - centerShift) * amp * 0.0015;
            double score = peakA + peakB * 0.8 - penalty;
            if (score > bestScore) { bestScore = score; bestShift = sh; }
        }
        if (bestShift == Integer.MIN_VALUE) return new Searched(null, 0);
        float[] env = envelope(s);
        byte[] a = new byte[VIDEO], b = new byte[VIDEO], t = new byte[TELE];
        double lo = amp * BLACK, span = amp * (WHITE - BLACK);
        for (int c = 0; c < VIDEO; c++) {
            int ia = ((SYNC + bestShift + c) % LINE + LINE) % LINE;
            int ib = ((SYNC * 2 + VIDEO + bestShift + c) % LINE + LINE) % LINE;
            a[c] = (byte) Math.clamp(Math.round((env[ia] - lo) / span * 255), 0, 254);
            b[c] = (byte) Math.clamp(Math.round((env[ib] - lo) / span * 255), 0, 254);
        }
        for (int c = 0; c < TELE; c++) {
            int idx = (SYNC * 2 + VIDEO * 2 + bestShift + c) % LINE;
            if (idx < 0) idx += LINE;
            t[c] = (byte) Math.clamp(Math.round((env[idx] / amp - BLACK) / (WHITE - BLACK) * 255), 0, 254);
        }
        return new Searched(new Line(a, b, t), bestShift);
    }

    private static byte[] slice(float[] s, int at, double amp) {
        byte[] out = new byte[VIDEO];
        double lo = amp * BLACK, span = amp * (WHITE - BLACK);
        for (int c = 0; c < VIDEO; c++) {
            double v = (Math.abs(s[at + c]) - lo) / span;
            out[c] = (byte) Math.clamp(Math.round(v * 255), 0, 254);
        }
        return out;
    }
}

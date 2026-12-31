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
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * APT 编解码：NOAA 系列 137 MHz 模拟传真的真实行结构（双通道 2080 像素/行，2 行/秒，4160 像素/秒）。
 *
 * <p>每行真实排布（A、B 两路各 1040 像素）：
 * <pre>
 *   Sync A 39 | 空白 A 47 | 图像 A 909 | 遥测 A 45 || Sync B 39 | 空白 B 47 | 图像 B 909 | 遥测 B 45
 * </pre>
 * Sync A 是 1040 Hz、Sync B 是 832 Hz 的 7 周期方波（39 个 0/255 幅度条）；空白段是 47 个同值像素，
 * 极性按 120 行周期翻转（每 120 行的前两行相反）；遥测段是 45 个同值像素，按 AVHRR 通道格式
 * （1/2 可见光，3b/4/5 红外）查 16 档灰阶表，每 8 行换一档、128 行循环一轮。
 *
 * <p>调制沿用真实 APT 音频链路：12480 Hz 采样（每像素 3 个采样）、2400 Hz 副载波连续相位调幅
 * （黑电平 15%、白电平 100%）。接收端做正交下变频加低通取包络，在包络上用 39 位同步码做匹配相关
 * 并逐行跟踪采样偏移；同步失败的那一行整行丢弃——真实 APT 就是这样出黑横条的。
 */
public final class Apt {
    /** 解调音频采样率（Hz）：4160 像素/秒 × 每像素 3 采样。 */
    public static final int RATE = 12480;
    /** 每像素音频采样数。 */
    public static final int SPP = 3;
    /** 每行像素数（2 行/秒）。 */
    public static final int LINE = 2080;
    public static final int SYNC = 39;
    public static final int SPACE = 47;
    public static final int VIDEO = 909;
    public static final int TELE = 45;
    /** 单路（Sync+空白+图像+遥测）宽度。 */
    public static final int HALF = 1040;
    /** 每行音频采样数（6240 = 2400 Hz 的 1200 个整周期，行间相位自然连续）。 */
    public static final int SAMPLES = LINE * SPP;
    /** 39 位同步码：Sync A 为 1040 Hz、Sync B 为 832 Hz 的 7 周期 0/255 幅度条。 */
    public static final String SYNC_A = "000011001100110011001100110011000000000";
    public static final String SYNC_B = "000011100111001110011100111001110011100";
    /** 黑电平与白电平（幅度百分比）。 */
    private static final double BLACK = 0.15, WHITE = 1.0, RANGE = WHITE - BLACK;
    /** 同步门限：相对载波幅度，约等于标称图案对比度的 60%。 */
    private static final double LOCK_A = 0.25, LOCK_B = 0.23;
    /** 盲搜窗口 ±16 像素（48 采样）；锁定后的跟踪窗 ±2 像素（6 采样）。 */
    public static final int SEARCH_SAMPLES = 48;
    public static final int TRACK_SAMPLES = SPP * 2;
    private static final int SHIFT_LIMIT = 144;
    /** 接收机视频滤波把 12.48 kHz 音频白噪声折算到画面噪声的系数，保持与既有 SNR 标定一致。 */
    private static final double NOISE_CAL = 0.62;
    private static final int TAPS_HALF = 10;
    private static final float[] LP = new float[TAPS_HALF * 2 + 1];
    /** 2400 Hz / 12480 Hz = 5/26：载波相位以 26 个采样为周期。 */
    private static final float[] CARRIER_SIN = new float[26], CARRIER_COS = new float[26];

    static {
        double f0 = 2500.0 / RATE, sum = 0;
        for (int k = 0; k < LP.length; k++) {
            int m = k - TAPS_HALF;
            double x = 2 * f0 * m;
            double sinc = Math.abs(x) < 1e-12 ? 1.0 : Math.sin(Math.PI * x) / (Math.PI * x);
            double win = 0.54 - 0.46 * Math.cos(2 * Math.PI * k / (double) (TAPS_HALF * 2));
            LP[k] = (float) (2 * f0 * sinc * win);
            sum += LP[k];
        }
        for (int k = 0; k < LP.length; k++) LP[k] /= (float) sum;
        for (int n = 0; n < 26; n++) {
            double a = 2 * Math.PI * 5 * n / 26.0;
            CARRIER_SIN[n] = (float) Math.sin(a);
            CARRIER_COS[n] = (float) Math.cos(a);
        }
    }

    private Apt() {}

    // AVHRR 遥测 16 档灰阶表（与参考 APT 编码器一致；每条 8 行一档，128 行循环）。
    private static final int[] A_12 = {27, 60, 95, 124, 160, 190, 223, 255, 0, 55, 55, 55, 55, 0, 0, 60};
    private static final int[] A_3B = {27, 60, 95, 124, 160, 190, 223, 255, 0, 55, 55, 55, 55, 90, 120, 95};
    private static final int[] A_4 = {27, 60, 95, 124, 160, 190, 223, 255, 0, 55, 55, 55, 55, 120, 160, 124};
    private static final int[] A_5 = {27, 60, 95, 124, 160, 190, 223, 255, 0, 55, 55, 55, 55, 120, 160, 160};
    private static final int[] B_1 = {27, 60, 95, 126, 160, 190, 222, 255, 0, 106, 106, 106, 106, 0, 0, 27};
    private static final int[] B_2 = {27, 60, 95, 126, 160, 190, 222, 255, 0, 106, 106, 106, 106, 0, 0, 60};
    private static final int[] B_3B = {27, 60, 95, 126, 160, 190, 222, 255, 0, 106, 106, 106, 106, 90, 120, 95};
    private static final int[] B_4 = {27, 60, 95, 126, 160, 190, 222, 255, 0, 106, 106, 106, 106, 90, 120, 126};
    private static final int[] B_5 = {27, 60, 95, 126, 160, 190, 222, 255, 0, 106, 106, 106, 106, 90, 120, 160};

    /** 某个 AVHRR 通道格式是否属于红外（3b/4/5）；可见光为 1/2。 */
    public static boolean infrared(String format) {
        String f = format == null ? "" : format.trim().toLowerCase(Locale.ROOT);
        return f.equals("3b") || f.equals("4") || f.equals("5");
    }

    /** AVHRR 遥测 16 档表（返回内部只读表，调用方不要修改）。 */
    public static int[] telemetryTable(boolean channelB, String format) {
        String f = format == null ? "" : format.trim().toLowerCase(Locale.ROOT);
        if (channelB) {
            return switch (f) {
                case "1" -> B_1;
                case "2" -> B_2;
                case "3b" -> B_3B;
                case "4" -> B_4;
                default -> B_5;
            };
        }
        return switch (f) {
            case "1", "2" -> A_12;
            case "3b" -> A_3B;
            case "4" -> A_4;
            default -> A_5;
        };
    }

    /** 第 row 行的遥测段灰阶值：每 8 行换一档，16 档循环（128 行一轮）。 */
    public static int telemetryLevel(boolean channelB, String format, int row) {
        int[] t = telemetryTable(channelB, format);
        return t[Math.floorMod(row / 8, t.length)];
    }

    /**
     * 第 row 行的 47 像素空白段电平：红外格式（3b/4/5）正常为白、可见光（1/2）正常为黑；
     * 每 120 行的前两行极性翻转（真实 APT 的行校准标记）。
     */
    public static int spaceLevel(String format, int row) {
        boolean flip = Math.floorMod(row, 120) <= 1;
        return infrared(format) != flip ? 255 : 0;
    }

    /** 39 位同步码中的第 i 位是否为白条（循环取模）。 */
    public static boolean syncBit(boolean channelB, int i) {
        String p = channelB ? SYNC_B : SYNC_A;
        return p.charAt(Math.floorMod(i, p.length())) == '1';
    }

    /** 一行解调结果：A/B 各 909 像素图像、各 45 像素遥测，以及空白段电平。 */
    public record Line(byte[] a, byte[] b, byte[] teleA, byte[] teleB, int spaceA, int spaceB) {
        public Line {
            if (a == null || a.length != VIDEO || b == null || b.length != VIDEO) throw new IllegalArgumentException("APT video size");
            if (teleA == null || teleA.length != TELE || teleB == null || teleB.length != TELE) throw new IllegalArgumentException("APT telemetry size");
            spaceA = Math.clamp(spaceA, 0, 255);
            spaceB = Math.clamp(spaceB, 0, 255);
        }
    }

    /** 按当前 AVHRR 格式与行号组装一行待发射的 APT 数据（遥测楔表 + 空白段极性）。 */
    public static Line line(byte[] a, byte[] b, String formatA, String formatB, int row) {
        byte[] ta = new byte[TELE], tb = new byte[TELE];
        Arrays.fill(ta, (byte) telemetryLevel(false, formatA, row));
        Arrays.fill(tb, (byte) telemetryLevel(true, formatB, row));
        return new Line(a, b, ta, tb, spaceLevel(formatA, row), spaceLevel(formatB, row));
    }

    /** 组装一行 2080 像素的原始 APT 条带（0..255 幅度值），顺序与 NOAA APT 规范一致。 */
    public static byte[] rawRow(Line ln) {
        byte[] px = new byte[LINE];
        int i = 0;
        for (int k = 0; k < SYNC; k++) px[i++] = SYNC_A.charAt(k) == '1' ? (byte) 255 : 0;
        Arrays.fill(px, i, i + SPACE, (byte) ln.spaceA); i += SPACE;
        System.arraycopy(ln.a, 0, px, i, VIDEO); i += VIDEO;
        System.arraycopy(ln.teleA, 0, px, i, TELE); i += TELE;
        for (int k = 0; k < SYNC; k++) px[i++] = SYNC_B.charAt(k) == '1' ? (byte) 255 : 0;
        Arrays.fill(px, i, i + SPACE, (byte) ln.spaceB); i += SPACE;
        System.arraycopy(ln.b, 0, px, i, VIDEO); i += VIDEO;
        System.arraycopy(ln.teleB, 0, px, i, TELE);
        return px;
    }

    private static double level(int v) {
        return BLACK + RANGE * (v / 255.0);
    }

    /**
     * 把一行调制成 6240 个基带音频采样（12480 Hz、每像素 3 采样、2400 Hz 副载波连续相位调幅）。
     * amp 是到达接收机的载波幅度，snrDb 是音频信噪比。
     */
    public static float[] modulate(Line ln, double amp, double snrDb, SplittableRandom rnd) {
        byte[] px = rawRow(ln);
        double sigma = NOISE_CAL * amp * RANGE * Math.pow(10, -snrDb / 20);
        float[] s = new float[SAMPLES];
        int n = 0;
        for (int p = 0; p < LINE; p++) {
            double a = amp * level(px[p] & 0xff);
            for (int j = 0; j < SPP; j++, n++) {
                s[n] = (float) (a * CARRIER_SIN[n % 26] + rnd.nextGaussian() * sigma);
            }
        }
        return s;
    }

    /** 正交下变频（2400 Hz）+ 低通，取每采样包络幅度；按行循环卷积，与真实行首尾相接一致。 */
    private static float[] envelope(float[] s) {
        float[] env = new float[SAMPLES];
        for (int n = 0; n < SAMPLES; n++) {
            double ir = 0, qr = 0;
            for (int k = -TAPS_HALF; k <= TAPS_HALF; k++) {
                int idx = n + k;
                if (idx < 0) idx += SAMPLES; else if (idx >= SAMPLES) idx -= SAMPLES;
                double x = s[idx] * LP[k + TAPS_HALF];
                int ph = idx % 26;
                ir += x * CARRIER_COS[ph];
                qr += x * CARRIER_SIN[ph];
            }
            env[n] = (float) (2 * Math.sqrt(ir * ir + qr * qr));
        }
        return env;
    }

    private static double rms(float[] s) {
        double sum = 0;
        for (float v : s) sum += (double) v * v;
        return Math.sqrt(sum / s.length);
    }

    /** 包络上与 39 位同步码的匹配对比度：白条均值与黑条均值之差的一半。 */
    private static double syncPeak(float[] env, int shiftSamples, boolean channelB, int pixelOffset) {
        String pat = channelB ? SYNC_B : SYNC_A;
        double white = 0, black = 0;
        int nw = 0, nb = 0;
        for (int i = 0; i < SYNC; i++) {
            int idx = Math.floorMod(shiftSamples + SPP * (pixelOffset + i) + 1, SAMPLES);
            if (pat.charAt(i) == '1') { white += env[idx]; nw++; } else { black += env[idx]; nb++; }
        }
        return 0.5 * (white / nw - black / nb);
    }

    private static boolean syncOk(double peak, double lock, double rmsFactor, double amp, double rms) {
        return peak > lock * amp && peak > rmsFactor * rms;
    }

    private static byte[] extractPixels(float[] env, int shiftSamples, int startPixel, int count, double amp, int max) {
        byte[] out = new byte[count];
        for (int c = 0; c < count; c++) {
            double v = (env[Math.floorMod(shiftSamples + SPP * (startPixel + c) + 1, SAMPLES)] / amp - BLACK) / RANGE * 255.0;
            out[c] = (byte) Math.clamp(Math.round(v), 0, max);
        }
        return out;
    }

    private static int extractRegion(float[] env, int shiftSamples, int startPixel, int count, double amp) {
        double sum = 0;
        for (int c = 0; c < count; c++) {
            sum += (env[Math.floorMod(shiftSamples + SPP * (startPixel + c) + 1, SAMPLES)] / amp - BLACK) / RANGE * 255.0;
        }
        return (int) Math.clamp(Math.round(sum / count), 0, 255);
    }

    private static Line extract(float[] env, int shiftSamples, double amp) {
        byte[] a = extractPixels(env, shiftSamples, SYNC + SPACE, VIDEO, amp, 254);
        byte[] b = extractPixels(env, shiftSamples, HALF + SYNC + SPACE, VIDEO, amp, 254);
        byte[] ta = extractPixels(env, shiftSamples, SYNC + SPACE + VIDEO, TELE, amp, 255);
        byte[] tb = extractPixels(env, shiftSamples, HALF + SYNC + SPACE + VIDEO, TELE, amp, 255);
        int sa = extractRegion(env, shiftSamples, SYNC, SPACE, amp);
        int sb = extractRegion(env, shiftSamples, HALF + SYNC, SPACE, amp);
        return new Line(a, b, ta, tb, sa, sb);
    }

    /** 解调一行（不做偏移搜索）。返回 null 表示同步码没抓住，整行丢弃。 */
    public static Line demodulate(float[] s, double amp) {
        if (s == null || s.length != SAMPLES || amp <= 0) return null;
        float[] env = envelope(s);
        double rms = rms(s);
        if (rms <= 0) return null;
        if (!syncOk(syncPeak(env, 0, false, 0), LOCK_A, 0.35, amp, rms) || !syncOk(syncPeak(env, 0, true, HALF), LOCK_B, 0.30, amp, rms)) return null;
        return extract(env, 0, amp);
    }

    public record Searched(Line line, int shift) {}

    /**
     * APT 同步捕获：默认在 ±16 像素（48 采样）内搜索采样偏移。弱信号或略有频偏时会以偏移量锁定，
     * 表现为真实的行倾斜/横向偏移，而不是只有干净或丢行两种结果。
     */
    public static Searched demodulateSearched(float[] s, double amp) {
        return demodulateSearched(s, amp, 0, SEARCH_SAMPLES);
    }

    /**
     * 限定在 [centerShift-searchRadius, centerShift+searchRadius]（单位：12480 Hz 采样，1 像素 = 3 采样）内搜索。
     * 锁定后跟踪上一行的偏移小窗，避免逐行盲搜在相关副峰间跳动把海岸线横向撕裂。
     */
    public static Searched demodulateSearched(float[] s, double amp, int centerShift, int searchRadius) {
        if (s == null || s.length != SAMPLES || amp <= 0) return new Searched(null, 0);
        float[] env = envelope(s);
        double rms = rms(s);
        if (rms <= 0) return new Searched(null, 0);
        int radius = Math.max(0, searchRadius);
        int lo = Math.max(-SHIFT_LIMIT, centerShift - radius), hi = Math.min(SHIFT_LIMIT, centerShift + radius);
        boolean tracking = radius < SEARCH_SAMPLES / 2;
        double penaltyPerSample = amp * (tracking ? 0.08 : 0.0015) / SPP;
        int bestShift = Integer.MIN_VALUE;
        double bestScore = 0;
        for (int sh = lo; sh <= hi; sh++) {
            double peakA = syncPeak(env, sh, false, 0);
            if (!syncOk(peakA, LOCK_A, 0.35, amp, rms)) continue;
            double peakB = syncPeak(env, sh, true, HALF);
            if (!syncOk(peakB, LOCK_B, 0.30, amp, rms)) continue;
            double score = peakA + peakB * 0.8 - Math.abs(sh - centerShift) * penaltyPerSample;
            if (score > bestScore) { bestScore = score; bestShift = sh; }
        }
        if (bestShift == Integer.MIN_VALUE) return new Searched(null, 0);
        return new Searched(extract(env, bestShift, amp), bestShift);
    }
}

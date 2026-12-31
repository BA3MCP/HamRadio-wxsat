package wxsat;

import java.util.SplittableRandom;

/**
 * Simplified digital link physics for LRPT and HRIT.
 *
 * <p>Not a bit-level demodulator: uses link margin (SNR minus threshold) to model the sharp digital cliff
 * between error-free post-FEC reception and uncorrectable bursts. Failure textures match each downlink:
 * LRPT produces shifted/mis-coloured macroblock bursts; HRIT drops whole CCSDS file segments (rectangular gaps).
 */
public final class DigitalLink {
    public record Result(boolean rowLocked, int rsCorrected, int uncorrectableUnits, int unitsOk, String stage) {}

    /** LRPT: QPSK + rate 1/2 convolutional (Viterbi) + Reed-Solomon(255,223). */
    static Result lrptRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width) {
        double margin = snrDb - thresholdDb;
        if (margin < -4.5) return new Result(false, 0, 1, 0, "Viterbi 失锁");
        var rnd = new SplittableRandom(seed);
        int corrected = 0, uncorr = 0, okUnits = 0;
        // 30 codeword runs per 909-pixel row (~30 pixels per interleaved burst unit).
        int unit = Math.max(16, width / 30);
        for (int start = 0; start < width; start += unit) {
            int end = Math.min(width, start + unit);
            double localMargin = margin + (rnd.nextDouble() - 0.5) * 1.4;
            double pUncorr = logistic(-(localMargin + 0.6) / 1.05);
            if (rnd.nextDouble() < pUncorr) {
                uncorr++;
                // Burst error: RS codeword cannot be repaired, replaced by misaligned/garbled symbol block.
                int shift = (rnd.nextInt(3) - 1) * 37 + rnd.nextInt(18) - 9;
                byte fill = (byte) (60 + rnd.nextInt(160));
                for (int c = start; c < end; c++) {
                    int src = Math.clamp(c + shift, 0, width - 1);
                    byte copied = (rnd.nextDouble() < 0.45 ? va[src] : fill);
                    if (va[c] != Signal.MISSING) va[c] = copied;
                    if (vb[c] != Signal.MISSING) vb[c] = (byte) Math.clamp(Byte.toUnsignedInt(vb[src]) + rnd.nextInt(60) - 30, 0, 254);
                    vm[c] = (byte) (1 + rnd.nextInt(4));
                }
            } else {
                okUnits++;
                if (localMargin < 4.5) corrected++; // Viterbi/RS did real repair work but delivered clean data
            }
        }
        String stage = uncorr > 0 ? "RS 突发不可纠 ×" + uncorr : corrected > 0 ? "Viterbi/RS 锁定（已纠错）" : "QPSK 完全锁定";
        // Digital link does not drop single analog lines for small mosaic errors; only full unlock drops line.
        return new Result(uncorr < width / unit * 0.7, corrected, uncorr, okUnits, stage);
    }

    /** HRIT: BPSK + rate 1/2 K=7 + RS(255,223) interleave 4 + CCSDS segment CRC. */
    static Result hritRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width) {
        double margin = snrDb - thresholdDb;
        if (margin < -5.5) return new Result(false, 0, 8, 0, "HRIT 载波未锁定");
        var rnd = new SplittableRandom(seed);
        int segLost = 0, segOk = 0;
        // 12 CCSDS product segments per row; interleaved RS failure drops whole segments (rectangular holes).
        int seg = Math.max(16, width / 12);
        for (int start = 0; start < width; start += seg) {
            int end = Math.min(width, start + seg);
            double localMargin = margin + (rnd.nextDouble() - 0.5) * 1.1;
            double pLoss = logistic(-(localMargin + 0.4) / 0.85);
            if (rnd.nextDouble() < pLoss) {
                segLost++;
                for (int c = start; c < end; c++) { va[c] = Signal.MISSING; vb[c] = Signal.MISSING; vm[c] = 0; }
            } else segOk++;
        }
        String stage = segLost > 0 ? "HRIT 段 CRC 丢弃 ×" + segLost + "（交织块丢失）" : "HRIT BPSK 锁定 · 段校验通过";
        return new Result(segOk > 0, 0, segLost, segOk, stage);
    }

    private static double logistic(double x) { return 1.0 / (1.0 + Math.exp(-x)); }
    private DigitalLink() {}
}

package wxsat;

import java.util.SplittableRandom;

/**
 * Digital link layer for LRPT, HRIT and AHRPT.
 *
 * <p>三种数字下行全部由 {@link LrptLink} 的真实波形链路驱动：每行扫描封装一个 1024 字节 CADU
 * （4 字节 ASM + 4×RS(255,223) 交织），经对应调制（LRPT OQPSK / HRIT BPSK / AHRPT QPSK）卷积编码调制、
 * 匹配滤波与相位模糊恢复、Viterbi 译码后按 4 个 RS 码字纠错。只有 RS 不可纠的码字对应的像元分段才产生
 * 错位/变色宏块乱码（LRPT）或被丢弃成矩形空洞（HRIT/AHRPT），所有 FEC 统计量直接来自链路。
 */
public final class DigitalLink {
    public record Result(boolean rowLocked, int rsCorrected, int uncorrectableUnits, int unitsOk, String stage,
                         double ber, double corrMetric, int[] rsErrors, byte[] constellation) {
        public Result(boolean rowLocked, int rsCorrected, int uncorrectableUnits, int unitsOk, String stage) {
            this(rowLocked, rsCorrected, uncorrectableUnits, unitsOk, stage, 0, 0, new int[0], new byte[0]);
        }
    }

    /** LRPT: OQPSK 72 ksym/s → ASM 相关同步 → Viterbi(K=7,R=1/2) → NRZ-M → CCSDS 解扰 → RS(255,223) ×4。 */
    static Result lrptRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width) {
        var st = LrptLink.decodeRow(va, vb, vm, snrDb, thresholdDb, seed, width);
        if (!st.locked()) {
            return new Result(false, st.rsCorrected(), Math.max(1, st.uncorrectable()), st.unitsOk(), st.stage(),
                    st.ber(), st.corrMetric(), st.rsErrors(), st.constellation());
        }
        // Uncorrectable RS codewords map to 4 horizontal pixel segments: misaligned / mis-coloured burst blocks.
        var rnd = new SplittableRandom(seed ^ 0x5DEECE66DL);
        int seg = Math.max(1, (width + LrptLink.INTERLEAVE - 1) / LrptLink.INTERLEAVE);
        for (int blk = 0; blk < LrptLink.INTERLEAVE; blk++) {
            if (st.rsErrors()[blk] >= 0) continue;
            int start = blk * seg, end = Math.min(width, start + seg);
            int shift = (rnd.nextInt(3) - 1) * 37 + rnd.nextInt(18) - 9;
            byte fill = (byte) (60 + rnd.nextInt(160));
            for (int c = start; c < end; c++) {
                int src = Math.clamp(c + shift, 0, width - 1);
                byte copied = (byte) (rnd.nextDouble() < 0.45 ? va[src] : fill);
                if (va[c] != Signal.MISSING) va[c] = copied;
                if (vb[c] != Signal.MISSING) vb[c] = (byte) Math.clamp(Byte.toUnsignedInt(vb[src]) + rnd.nextInt(60) - 30, 0, 254);
                vm[c] = (byte) (1 + rnd.nextInt(4));
            }
        }
        return new Result(st.locked(), st.rsCorrected(), st.uncorrectable(), st.unitsOk(), st.stage(),
                st.ber(), st.corrMetric(), st.rsErrors(), st.constellation());
    }

    /** HRIT: real BPSK waveform + CCSDS ASM/Viterbi/RS(255,223); uncorrectable codewords drop image segments. */
    static Result hritRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width) {
        return ccsdsRow(va, vb, vm, snrDb, thresholdDb, seed, width, LrptLink.Mod.BPSK, "HRIT");
    }

    /** AHRPT: real QPSK waveform + same CCSDS FEC chain; uncorrectable codewords drop image segments. */
    static Result ahrptRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width) {
        return ccsdsRow(va, vb, vm, snrDb, thresholdDb, seed, width, LrptLink.Mod.QPSK, "AHRPT");
    }

    private static Result ccsdsRow(byte[] va, byte[] vb, byte[] vm, double snrDb, double thresholdDb, long seed, int width, LrptLink.Mod mod, String label) {
        var st = LrptLink.decodeRow(va, vb, vm, snrDb, thresholdDb, seed, width, mod);
        if (!st.locked()) {
            for (int c = 0; c < width; c++) { va[c] = Signal.MISSING; vb[c] = Signal.MISSING; vm[c] = 0; }
            return new Result(false, st.rsCorrected(), Math.max(LrptLink.INTERLEAVE, st.uncorrectable()), 0, label + " 帧同步未锁定", st.ber(), st.corrMetric(), st.rsErrors(), st.constellation());
        }
        int seg = Math.max(1, (width + LrptLink.INTERLEAVE - 1) / LrptLink.INTERLEAVE);
        int lost = 0, ok = 0;
        for (int blk = 0; blk < LrptLink.INTERLEAVE; blk++) {
            if (st.rsErrors()[blk] >= 0) { ok++; continue; }
            lost++;
            int start = blk * seg, end = Math.min(width, start + seg);
            for (int c = start; c < end; c++) { va[c] = Signal.MISSING; vb[c] = Signal.MISSING; vm[c] = 0; }
        }
        boolean rowLocked = ok >= 1;
        String stage = lost > 0 ? label + " 段校验失败 ×" + lost + " · " + st.stage() : label + " 锁定 · 段校验通过";
        return new Result(rowLocked, st.rsCorrected(), lost, ok, stage, st.ber(), st.corrMetric(), st.rsErrors(), st.constellation());
    }

    private DigitalLink() {}
}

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

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.SplittableRandom;
import javax.imageio.ImageIO;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.LevelResource;

/**
 * 卫星成像：扫描行读取世界地表，叠加多层云物理、地表温度与太阳辐照，再经 APT/LRPT/HRIT 链路解码。
 *
 * <p>尺度：1 格 = 1 米。APT 909 像素 × 4 km 幅宽、LRPT 909 × 3 km、HRIT 局部扇区 909 × 3 km（北向上，
 * 以静止卫星星下点为中心，不做地球曲率形变）。极轨按行时刻 TLE 星下点与轨道航向沿垂直方向铺像素，
 * 默认按 0.5 秒/行采集 {@code pass_lines}（默认 360）行。预览图按真实地面幅宽比例生成（上限 320×180），
 * 经二进制分块包发给客户端；服务端图库存储多模式全分辨率 PNG 与预览 JSON。
 */
public final class Images {
    static final int LEGACY_N = Signal.SIZE;
    static final int LIMIT = 8;
    /** 默认极轨扫描行数（默认 0.5 秒/行 → 约 180 秒）。 */
    static final int DEFAULT_ROWS = 360;
    static final int MAX_PREVIEW_W = 320, MAX_PREVIEW_H = 180;
    static final int W = Apt.VIDEO;
    private static final int MAX_STORED_JSON_BYTES = 4 * 1024 * 1024;

    public record Product(String id, String sat, long utc, int missingRows, int missingPixels,
                          byte[] visible, byte[] infrared, byte[] land, byte[] cloud,
                          String dropped, String night, int width, int height,
                          double metresPerPixelX, double metresPerPixelY,
                          String downlink, String fecInfo, Georef georef) {
        public Product {
            if (id == null) id = "";
            if (sat == null) sat = "";
            if (downlink == null) downlink = "APT";
            if (fecInfo == null) fecInfo = "";
            if (height <= 0) height = dropped != null && !dropped.isEmpty() ? dropped.length() : LEGACY_N;
            if (width <= 0 && visible != null && visible.length > 0 && visible.length % height == 0) width = visible.length / height;
            if (width <= 0) width = LEGACY_N;
            int n = width * height;
            if (visible == null || visible.length != n) visible = filled(n);
            if (infrared == null || infrared.length != n) infrared = filled(n);
            if (land == null || land.length != n) land = new byte[n];
            if (dropped == null || dropped.length() != height) dropped = repeat('0', height);
            if (night == null || night.length() != height) night = repeat('0', height);
            if (cloud == null || cloud.length != n) cloud = estimateCloud(visible, land);
            if (!Double.isFinite(metresPerPixelX) || metresPerPixelX <= 0) metresPerPixelX = 4000;
            if (!Double.isFinite(metresPerPixelY) || metresPerPixelY <= 0) metresPerPixelY = metresPerPixelX;
            if (georef != null && !georef.valid()) georef = null;
        }

        /** 17-arg constructor for callers without a geographic reference (older saved scans/tests). */
        public Product(String id, String sat, long utc, int missingRows, int missingPixels,
                       byte[] visible, byte[] infrared, byte[] land, byte[] cloud,
                       String dropped, String night, int width, int height,
                       double metresPerPixelX, double metresPerPixelY,
                       String downlink, String fecInfo) {
            this(id, sat, utc, missingRows, missingPixels, visible, infrared, land, cloud,
                    dropped, night, width, height, metresPerPixelX, metresPerPixelY, downlink, fecInfo, null);
        }

        /** Legacy JSON constructor: 80×80 square arrays without cloud/night arrays. */
        public Product(String id, String sat, long utc, int missingRows, int missingPixels,
                       byte[] visible, byte[] infrared, byte[] land, String dropped, String downlink, String fecInfo) {
            this(id, sat, utc, missingRows, missingPixels, visible, infrared, land, null, dropped, null, 0, 0, 4000, 4000, downlink, fecInfo, null);
        }

        private static byte[] filled(int n) { byte[] b = new byte[n]; Arrays.fill(b, Signal.MISSING); return b; }
        private static String repeat(char c, int n) { return String.valueOf(c).repeat(Math.max(0, n)); }
        private static byte[] estimateCloud(byte[] vis, byte[] land) {
            byte[] out = new byte[vis.length];
            for (int i = 0; i < out.length; i++) {
                int v = Byte.toUnsignedInt(vis[i]);
                int l = Byte.toUnsignedInt(land[i]);
                out[i] = v == 255 ? Signal.MISSING : (byte) Math.clamp(Math.round((v - 60) * 0.55 * (l == 1 ? 1.0 : 0.6)), 0, 254);
            }
            return out;
        }

        public ImageMeta meta() {
            return new ImageMeta(id, sat, utc, missingRows, missingPixels, downlink, fecInfo, width, height,
                    metresPerPixelX, metresPerPixelY, dropped, night, 4 * width * height, georef);
        }

        public boolean valid() {
            int n = width * height;
            return width > 0 && height > 0 && visible != null && infrared != null && land != null && cloud != null
                    && visible.length == n && infrared.length == n && land.length == n && cloud.length == n
                    && dropped != null && dropped.length() == height && night != null && night.length() == height;
        }

        public int pixel(int mode, int index) {
            if (index < 0 || index >= width * height) return 0;
            return pixel(mode, index % width, index / width);
        }

        public int pixel(int mode, int x, int y) {
            if (x < 0 || x >= width || y < 0 || y >= height) return 0;
            int i = y * width + x;
            return Render.pixel(mode, Byte.toUnsignedInt(visible[i]), Byte.toUnsignedInt(infrared[i]),
                    Byte.toUnsignedInt(land[i]), Byte.toUnsignedInt(cloud[i]),
                    night.charAt(y) == '1', dropped.charAt(y) == '1', x, y, width, height,
                    "APT".equals(downlink), utc);
        }

        public static int size() { return LEGACY_N; }
    }

    /** Ground sampling interval at nadir/cross-track in metres. */
    static double pixelMetres(String mode) {
        return switch (mode == null ? "" : mode) {
            case "LRPT" -> 3000;
            case "AHRPT" -> 3200;
            case "HRIT" -> Geo.HRIT_KM_PER_PIXEL * 1000.0;
            default -> Geo.APT_KM_PER_PIXEL * 1000.0;
        };
    }

    /** Pure preview dimensions preserving ground swath aspect ratio inside MAX_PREVIEW_W × MAX_PREVIEW_H. */
    static int[] previewDims(double widthM, double heightM) {
        if (!Double.isFinite(widthM) || widthM <= 0) widthM = 3636_000;
        if (!Double.isFinite(heightM) || heightM <= 0) heightM = widthM * 0.6;
        double aspect = widthM / heightM;
        int ph = (int) Math.round(MAX_PREVIEW_W / aspect);
        if (ph > MAX_PREVIEW_H) ph = MAX_PREVIEW_H;
        int pw = (int) Math.round(ph * aspect);
        if (pw > MAX_PREVIEW_W) { pw = MAX_PREVIEW_W; ph = (int) Math.round(pw / aspect); }
        return new int[] {Math.clamp(pw, 32, MAX_PREVIEW_W), Math.clamp(ph, 24, MAX_PREVIEW_H)};
    }

    @FunctionalInterface
    interface RowSignal { double snrAt(long rowUtcSec); }

    static final class Scan {
        final UUID id = UUID.randomUUID();
        final BlockPos pos;
        final long started;
        final long seed;
        final String mode;
        final double rowSeconds;
        final boolean geo;
        final double threshold;
        final radio.orbit.Orbit orbit;
        final double centerLat, centerLon;
        final int totalRows;
        final byte[][] a, b, m, cld;
        final boolean[] ok, rowNight;
        int row, col, bad, sample;
        double bearing;
        final double pixel;
        long startMillis;
        int rsCorrected, rsUncorrected, segLost, segOk, nightRows;
        String lastStage = "待机";
        double lrptBer, lrptCorr;
        int[] lrptRs = {-1, -1, -1, -1};
        byte[] lrptConst = new byte[0];
        boolean lrptLock;
        private boolean aptTracking;
        private int lastAptShift;
        private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        private boolean spValid, rowCurInited;
        private double curLat, curLon;
        private double prevLat = Double.NaN, prevLon = Double.NaN, alongSum;
        private int alongCount;

        Scan(BlockPos pos, long utc) {
            this(pos, utc, "APT", 0.5, false, null, 4.0, Geo.latOf(pos.getZ()), Geo.lonOf(pos.getX()), DEFAULT_ROWS);
        }

        Scan(BlockPos pos, long utc, String mode, double rowSeconds, boolean geo, radio.orbit.Orbit orbit, double threshold, double centerLat, double centerLon) {
            this(pos, utc, mode, rowSeconds, geo, orbit, threshold, centerLat, centerLon, DEFAULT_ROWS);
        }

        Scan(BlockPos pos, long utc, String mode, double rowSeconds, boolean geo, radio.orbit.Orbit orbit, double threshold, double centerLat, double centerLon, int totalRows) {
            this.pos = pos;
            this.started = utc;
            this.startMillis = System.currentTimeMillis();
            this.seed = id.getMostSignificantBits() ^ utc;
            this.mode = mode == null ? "APT" : mode;
            this.rowSeconds = Math.max(0.05, rowSeconds);
            this.geo = geo;
            this.orbit = orbit;
            this.threshold = threshold;
            this.pixel = pixelMetres(this.mode);
            this.centerLat = centerLat;
            this.centerLon = centerLon;
            this.totalRows = Math.clamp(totalRows, 1, 900);
            this.a = new byte[this.totalRows][W];
            this.b = new byte[this.totalRows][W];
            this.m = new byte[this.totalRows][W];
            this.cld = new byte[this.totalRows][W];
            this.ok = new boolean[this.totalRows];
            this.rowNight = new boolean[this.totalRows];
        }

        int rows() { return totalRows; }
        boolean full() { return row == totalRows; }

        /** Due rows are driven by real elapsed time and advanced in 32-column slices inside the time budget. */
        void advance(ServerLevel level, RowSignal signal, long budgetNanos) {
            long end = System.nanoTime() + Math.max(0, budgetNanos);
            long elapsedMs = Math.max(0, System.currentTimeMillis() - startMillis);
            int dueRow = Math.min(totalRows - 1, (int) Math.floor(elapsedMs / (rowSeconds * 1000.0)));
            double rain = level != null ? Math.clamp(level.getRainLevel(1.0f), 0, 1) : 0;
            double thunder = level != null ? Math.clamp(level.getThunderLevel(1.0f), 0, 1) : 0;
            while (row < totalRows && row <= dueRow && System.nanoTime() < end) {
                double rowSec = started + row * rowSeconds;
                if (col == 0) {
                    prepareRow(row, rowSec);
                    if (spValid) {
                        if (!Double.isNaN(prevLat)) {
                            double d = Geo.groundMetres(prevLat, prevLon, curLat, curLon);
                            if (d > 10 && d < 500_000) { alongSum += d; alongCount++; }
                        }
                        prevLat = curLat; prevLon = curLon;
                    }
                }
                int cEnd = Math.min(W, col + 32);
                for (int c = col; c < cEnd; c++) sampleColumn(level, row, c, rowSec, rain, thunder);
                col = cEnd;
                if (col >= W) {
                    double rowSn = signal.snrAt((long) Math.floor(rowSec));
                    decodeRow(rowSn, (long) Math.floor(rowSec));
                    row++;
                    col = 0;
                }
            }
        }

        /** Keep old signature safe for any external caller; uses fixed SNR for time-driven rows. */
        void step(ServerLevel level, Orbits.Sat sat, double snr, long millisLimit) { advance(level, t -> snr, millisLimit); }

        private void prepareRow(int r, double rowSec) {
            curRowIndex = r;
            spValid = false;
            curLat = centerLat; curLon = centerLon; bearing = 0;
            if (orbit != null) {
                double[] sp = Orbits.subPointAt(orbit, rowSec);
                double[] sA = Orbits.subPointAt(orbit, rowSec - 3);
                double[] sB = Orbits.subPointAt(orbit, rowSec + 3);
                if (sp != null) {
                    curLat = sp[0]; curLon = sp[1]; spValid = true;
                    if (sA != null && sB != null) bearing = Geo.bearing(sA[0], sA[1], sB[0], sB[1]);
                }
            }
            if (geo && !spValid) { curLat = centerLat; curLon = centerLon; }
            rowNight[r] = Geo.sunUp(curLat, curLon, (long) Math.floor(rowSec)) < 0.03;
            rowCurInited = true;
        }

        /** Pure ground position (lat, lon) of row r, column c: cross-track for polar, north-up sector for GEO/fallback. */
        double[] groundLatLon(int r, int c) {
            if (!rowCurInited || curRowIndex != r) prepareRow(r, started + r * rowSeconds);
            double crossM = (c - (W - 1) / 2.0) * pixel;
            double northM, eastM;
            if (!geo && orbit != null && spValid) {
                double hRad = Math.toRadians(bearing);
                northM = -Math.sin(hRad) * crossM;
                eastM = Math.cos(hRad) * crossM;
            } else {
                northM = ((totalRows - 1) / 2.0 - r) * pixel;
                eastM = crossM;
            }
            return Geo.offset(curLat, curLon, northM, eastM);
        }

        private int curRowIndex = -1;

        private void sampleColumn(ServerLevel level, int r, int c, double rowSec, double rain, double thunder) {
            if (!rowCurInited || curRowIndex != r) prepareRow(r, rowSec);
            double[] ll = groundLatLon(r, c);
            int x = (int) Math.clamp(Math.round(Geo.xOf(ll[1])), -29_999_000, 29_999_000);
            int z = (int) Math.clamp(Math.round(Geo.zOf(ll[0])), -29_999_000, 29_999_000);
            samplePixel(level, x, z, r, c, rowSec, rain, thunder);
        }

        private void samplePixel(ServerLevel level, int x, int z, int r, int c, double rowSec, double rain, double thunder) {
            var chunk = level != null ? level.getChunkSource().getChunkNow(x >> 4, z >> 4) : null;
            if (chunk == null) {
                a[r][c] = Signal.MISSING; b[r][c] = Signal.MISSING; m[r][c] = 0; cld[r][c] = Signal.MISSING;
                return;
            }
            int sy = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
            BlockState state = null;
            for (int k = 0; k < 6 && sy > level.getMinY(); k++, sy--) {
                cursor.set(x, sy, z);
                var s = chunk.getBlockState(cursor);
                if (s.getMapColor(level, cursor) != MapColor.NONE) { state = s; break; }
            }
            if (state == null) {
                a[r][c] = Signal.MISSING; b[r][c] = Signal.MISSING; m[r][c] = 0; cld[r][c] = Signal.MISSING;
                return;
            }
            boolean fluid = !state.getFluidState().isEmpty();
            int mat = fluid ? (state.is(Blocks.LAVA) ? 3 : 1)
                    : state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE) ? 6
                    : state.is(BlockTags.SNOW) ? 2
                    : state.is(BlockTags.LEAVES) || state.is(Blocks.GRASS_BLOCK) ? 4
                    : state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) ? 5 : 0;
            int color = state.getMapColor(level, cursor).col;
            int lum = (int) (.2126 * (color >> 16 & 255) + .7152 * (color >> 8 & 255) + .0722 * (color & 255));

            // Cloud and surface physics evaluated in world-mapped coordinates so game rain at (x,z) matches the image pixel at (x,z).
            double latW = Geo.latOf(z), lonW = Geo.lonOf(x);
            long utcSec = (long) Math.floor(rowSec);
            double distM = Math.hypot(x - (double) pos.getX(), z - (double) pos.getZ());
            double env = Math.exp(-Math.pow(distM / 700_000.0, 2));
            int sc = Earth.sampleScene(latW, lonW, sy, level.getSeaLevel(), mat, lum, rain * env, thunder * env, utcSec);
            a[r][c] = (byte) (sc >> 16);
            b[r][c] = (byte) (sc >> 8);
            cld[r][c] = (byte) sc;
            m[r][c] = (byte) mat;
        }

        void decodeRow(double snr, long rowUtcSec) {
            byte[] va = a[row], vb = b[row], vm = m[row], vc = cld[row];
            boolean[] wasMissing = new boolean[W];
            for (int c = 0; c < W; c++) {
                if (va[c] == Signal.MISSING) { wasMissing[c] = true; vb[c] = Signal.MISSING; vc[c] = Signal.MISSING; }
            }
            var rnd = new SplittableRandom(seed + row * 0x9E37L);
            double amp = 0.35 + 0.65 * Math.clamp((snr + 6) / 24.0, 0, 1);
            if (mode.equals("LRPT")) {
                var res = DigitalLink.lrptRow(va, vb, vm, snr, threshold, seed + row * 0x51F15EEL, W);
                markDigitalLoss(va, vb, vc, vm, wasMissing);
                ok[row] = res.rowLocked();
                lrptLock = res.rowLocked(); lrptBer = res.ber(); lrptCorr = res.corrMetric();
                lrptRs = res.rsErrors(); lrptConst = res.constellation();
                rsCorrected += res.rsCorrected(); rsUncorrected += res.uncorrectableUnits(); lastStage = res.stage();
                if (!ok[row]) bad++;
            } else if (mode.equals("HRIT") || mode.equals("AHRPT")) {
                var res = mode.equals("AHRPT")
                        ? DigitalLink.ahrptRow(va, vb, vm, snr, threshold, seed + row * 0x7F4A7C15L, W)
                        : DigitalLink.hritRow(va, vb, vm, snr, threshold, seed + row * 0x7F4A7C15L, W);
                markDigitalLoss(va, vb, vc, vm, wasMissing);
                ok[row] = res.rowLocked();
                lrptLock = res.rowLocked(); lrptBer = res.ber(); lrptCorr = res.corrMetric();
                lrptRs = res.rsErrors(); lrptConst = res.constellation();
                segLost += res.uncorrectableUnits(); segOk += res.unitsOk(); lastStage = res.stage();
                if (!ok[row]) bad++;
            } else {
                // APT: real 2080-pixel NOAA line framing (Sync 39 + Space 47 + Video 909 + Telemetry 45 per channel).
                // Daytime A = AVHRR visible ch2 (format 2), night A = ch4 IR (format 4); B is always ch4 IR.
                boolean night = rowNight[row];
                if (night) nightRows++;
                String fmtA = night ? "4" : "2", fmtB = "4";
                byte[] ta = new byte[W], tb = new byte[W];
                for (int c = 0; c < W; c++) {
                    byte srcA = night ? vb[c] : va[c];
                    ta[c] = srcA == Signal.MISSING ? 0 : srcA;
                    tb[c] = vb[c] == Signal.MISSING ? 0 : vb[c];
                }
                float[] samples = Apt.modulate(Apt.line(ta, tb, fmtA, fmtB, row), amp, snr, rnd);
                var rx = aptTracking ? Apt.demodulateSearched(samples, amp, lastAptShift, Apt.TRACK_SAMPLES) : Apt.demodulateSearched(samples, amp);
                if (rx.line() == null && aptTracking) {
                    // Tracking window missed: one immediate blind re-acquisition fallback before declaring dropout.
                    rx = Apt.demodulateSearched(samples, amp);
                }
                ok[row] = rx.line() != null;
                if (rx.line() == null) { aptTracking = false; bad++; lastStage = "APT 同步丢失（丢行）"; }
                else {
                    lastAptShift = rx.shift();
                    aptTracking = true;
                    lastStage = lastAptShift != 0 ? "APT 锁定偏移 " + lastAptShift + " 采样（行倾斜）" : "APT 2400 Hz 副载波锁定";
                    for (int c = 0; c < W; c++) {
                        if (!wasMissing[c]) { va[c] = rx.line().a()[c]; vb[c] = rx.line().b()[c]; }
                    }
                }
            }
            for (int c = 0; c < W; c++) if (va[c] != Signal.MISSING) { sample = Byte.toUnsignedInt(va[c]); break; }
        }

        private static void markDigitalLoss(byte[] va, byte[] vb, byte[] vc, byte[] vm, boolean[] wasMissing) {
            for (int c = 0; c < W; c++) {
                if (wasMissing[c]) { va[c] = Signal.MISSING; vb[c] = Signal.MISSING; vc[c] = Signal.MISSING; vm[c] = 0; }
                else if (va[c] == Signal.MISSING) vm[c] = (byte) Render.DIGITAL_LOSS_MAT;
            }
        }

        Product decode(String sat) {
            double avgAlong = alongCount > 0 ? alongSum / alongCount : (!geo && orbit != null ? rowSeconds * 7000.0 : pixel);
            double groundW = W * pixel, groundH = Math.max(1.0, totalRows * avgAlong);
            int[] dims = previewDims(groundW, groundH);
            int pw = dims[0], ph = dims[1];
            byte[] vis = new byte[pw * ph], ir = new byte[pw * ph], mat = new byte[pw * ph], cldOut = new byte[pw * ph];
            Arrays.fill(vis, Signal.MISSING);
            Arrays.fill(ir, Signal.MISSING);
            Arrays.fill(cldOut, Signal.MISSING);
            int missing = 0, gaps = 0;
            var droppedSb = new StringBuilder(ph);
            var nightSb = new StringBuilder(ph);

            for (int pr = 0; pr < ph; pr++) {
                int r0 = Math.min(totalRows - 1, (int) ((long) pr * totalRows / ph));
                int r1 = Math.min(totalRows, Math.max(r0 + 1, (int) ((long) (pr + 1) * totalRows / ph)));
                int okRows = 0;
                for (int sr = r0; sr < r1; sr++) if (ok[sr]) okRows++;
                boolean lineBad = okRows * 2 <= (r1 - r0);
                droppedSb.append(lineBad ? '1' : '0');
                nightSb.append(rowNight[(r0 + r1 - 1) / 2] ? '1' : '0');
                if (lineBad) {
                    gaps++;
                    missing += pw;
                    for (int pc = 0; pc < pw; pc++) {
                        int idx = pr * pw + pc;
                        vis[idx] = 0; ir[idx] = 0; mat[idx] = 0; cldOut[idx] = 0;
                    }
                    continue;
                }
                for (int pc = 0; pc < pw; pc++) {
                    int c0 = Math.min(W - 1, (int) ((long) pc * W / pw));
                    int c1 = Math.min(W, Math.max(c0 + 1, (int) ((long) (pc + 1) * W / pw)));
                    long sv = 0, si = 0, sc = 0;
                    int count = 0;
                    int[] votes = new int[8];
                    for (int sr = r0; sr < r1; sr++) {
                        if (!ok[sr]) continue;
                        byte[] va = a[sr], vb = b[sr], vm = m[sr], vcl = cld[sr];
                        for (int cc = c0; cc < c1; cc++) {
                            if (va[cc] == Signal.MISSING || vb[cc] == Signal.MISSING) continue;
                            sv += Byte.toUnsignedInt(va[cc]);
                            si += Byte.toUnsignedInt(vb[cc]);
                            sc += vcl[cc] == Signal.MISSING ? 0 : Byte.toUnsignedInt(vcl[cc]);
                            votes[Byte.toUnsignedInt(vm[cc]) & 7]++;
                            count++;
                        }
                    }
                    int idx = pr * pw + pc;
                    if (count == 0) {
                        vis[idx] = Signal.MISSING; ir[idx] = Signal.MISSING; mat[idx] = 0; cldOut[idx] = Signal.MISSING;
                        missing++;
                        continue;
                    }
                    vis[idx] = (byte) Math.round((double) sv / count);
                    ir[idx] = (byte) Math.round((double) si / count);
                    cldOut[idx] = (byte) Math.round((double) sc / count);
                    int bestMat = 0, bestVotes = -1;
                    for (int mi = 0; mi < 8; mi++) if (votes[mi] > bestVotes) { bestVotes = votes[mi]; bestMat = mi; }
                    mat[idx] = (byte) bestMat;
                }
            }
            String fec;
            if (mode.equals("LRPT")) fec = String.format(Locale.ROOT, "OQPSK 72k · Viterbi BER %.4f · RS 已纠 %d 符号 · 不可纠 %d 码字 · %s", lrptBer, rsCorrected, rsUncorrected, lastStage);
            else if (mode.equals("HRIT") || mode.equals("AHRPT")) fec = (mode.equals("AHRPT") ? "AHRPT" : "HRIT") + " 段校验通过 " + segOk + " / 丢弃 " + segLost + " 段 · " + lastStage;
            else fec = "2400 Hz 副载波包络解调 · 39 位同步码 · 丢行 " + bad + (nightRows > 0 ? " · 含夜间 A/B 双红外通道" : " · 白天 A 可见 B 红外");
            return new Product(id.toString(), sat, started, gaps, missing, vis, ir, mat, cldOut, droppedSb.toString(), nightSb.toString(),
                    pw, ph, groundW / pw, groundH / ph, mode, fec, georef());
        }

        /** Four-corner geographic reference of this swath, derived from the scan geometry. */
        Georef georef() {
            try {
                double[] a = groundLatLon(0, 0), b = groundLatLon(0, W - 1);
                double[] c = groundLatLon(totalRows - 1, 0), d = groundLatLon(totalRows - 1, W - 1);
                Georef g = new Georef(a[0], a[1], b[0], b[1], c[0], c[1], d[0], d[1]);
                return g.valid() ? g : null;
            } catch (RuntimeException e) {
                return null;
            }
        }

        /** Main full-resolution image: daytime false colour or night IR enhancement. */
        BufferedImage fullImage(boolean falseColor) {
            int mode = falseColor ? 1 : (nightRows * 2 > okRowCount() ? 2 : 1);
            return renderFull(mode);
        }

        private int okRowCount() { int n = 0; for (boolean v : ok) if (v) n++; return n; }

        BufferedImage renderFull(int mode) {
            var img = new BufferedImage(W, totalRows, BufferedImage.TYPE_INT_RGB);
            boolean apt = "APT".equals(this.mode);
            for (int r = 0; r < totalRows; r++) {
                boolean drop = !ok[r];
                boolean night = rowNight[r];
                for (int c = 0; c < W; c++) {
                    int rgb = Render.pixel(mode, Byte.toUnsignedInt(a[r][c]), Byte.toUnsignedInt(b[r][c]),
                            Byte.toUnsignedInt(m[r][c]), Byte.toUnsignedInt(cld[r][c]),
                            night, drop, c, r, W, totalRows, apt, started);
                    img.setRGB(c, r, 0xff000000 | rgb);
                }
            }
            return img;
        }

        /** Legacy entry: writes full-resolution channel-A grayscale PNG (kept for callers). */
        boolean png(Path file) {
            return writePng(file, renderFull(0));
        }

        /** Writes all full-resolution views before JSON is committed so gallery cards always have complete files. */
        boolean writeAllPngs(Path dir, String productId) {
            if (productId == null || productId.isBlank()) return false;
            try {
                Files.createDirectories(dir);
                boolean ok1 = writePng(dir.resolve(productId + ".png"), fullImage(true));
                boolean ok2 = writePng(dir.resolve(productId + "_gray.png"), renderFull(0));
                boolean ok3 = writePng(dir.resolve(productId + "_ir.png"), renderFull(2));
                return ok1 && ok2 && ok3;
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }

        private static boolean writePng(Path file, BufferedImage img) {
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try {
                if (file.getParent() != null) Files.createDirectories(file.getParent());
                ImageIO.write(img, "PNG", tmp.toFile());
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                return true;
            } catch (IOException | RuntimeException e) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
                return false;
            }
        }
    }

    /** Live thumbnail of the in-progress scan (top part filled, remaining rows dark slate). */
    record Thumb(int w, int h, byte[] rgb) {}

    static Thumb liveThumb(Scan scan, int maxW, int maxH) {
        int rows = scan.row;
        if (rows <= 0) return null;
        double avgAlong = scan.alongCount > 0 ? scan.alongSum / scan.alongCount : (!scan.geo && scan.orbit != null ? scan.rowSeconds * 7000.0 : scan.pixel);
        double groundW = W * scan.pixel, groundH = Math.max(1.0, scan.totalRows * avgAlong);
        double aspect = groundW / groundH;
        int ph = (int) Math.round(maxW / aspect);
        if (ph > maxH) ph = maxH;
        if (ph < 8) ph = 8;
        int pw = (int) Math.round(ph * aspect);
        if (pw > maxW) { pw = maxW; ph = Math.max(6, (int) Math.round(pw / aspect)); }
        byte[] rgb = new byte[pw * ph * 3];
        int scanned = Math.max(1, (int) Math.round((double) rows / scan.totalRows * ph));
        for (int pr = 0; pr < ph; pr++) {
            if (pr >= scanned) {
                for (int pc = 0; pc < pw; pc++) {
                    int idx = (pr * pw + pc) * 3;
                    rgb[idx] = 16; rgb[idx + 1] = 20; rgb[idx + 2] = 28;
                }
                continue;
            }
            int r = Math.min(rows - 1, (int) ((long) pr * rows / scanned));
            boolean drop = !scan.ok[r], night = scan.rowNight[r];
            for (int pc = 0; pc < pw; pc++) {
                int c = Math.min(W - 1, (int) ((long) pc * W / pw));
                int col = Render.pixel(1, Byte.toUnsignedInt(scan.a[r][c]), Byte.toUnsignedInt(scan.b[r][c]),
                        Byte.toUnsignedInt(scan.m[r][c]), Byte.toUnsignedInt(scan.cld[r][c]), night, drop, 0, 0, pw, ph, false, scan.started);
                int idx = (pr * pw + pc) * 3;
                rgb[idx] = (byte) (col >> 16); rgb[idx + 1] = (byte) (col >> 8); rgb[idx + 2] = (byte) col;
            }
        }
        return new Thumb(pw, ph, rgb);
    }

    /** Typed transfer metadata carried in each image chunk packet. */
    public record ImageMeta(String id, String sat, long utc, int missingRows, int missingPixels,
                            String downlink, String fecInfo, int width, int height,
                            double metresPerPixelX, double metresPerPixelY, String dropped, String night, int rawLength,
                            Georef georef) {}

    /** Rebuilds a Product from transfer metadata and unpacked channel planes; returns null on any inconsistency. */
    public static Product fromParts(ImageMeta meta, byte[][] planes) {
        if (meta == null || planes == null || planes.length != 4) return null;
        if (meta.width <= 0 || meta.height <= 0 || meta.width * meta.height > ImageTransfer.MAX_SIDE_PIXELS) return null;
        int n = meta.width * meta.height;
        for (byte[] p : planes) if (p == null || p.length != n) return null;
        Product p = new Product(meta.id, meta.sat, meta.utc, meta.missingRows, meta.missingPixels,
                planes[0], planes[1], planes[2], planes[3], meta.dropped, meta.night, meta.width, meta.height,
                meta.metresPerPixelX, meta.metresPerPixelY, meta.downlink, meta.fecInfo, meta.georef);
        return p.valid() ? p : null;
    }

    static Path gallery(MinecraftServer server, UUID owner) {
        return server.getWorldPath(LevelResource.ROOT).resolve("hamradio-wxsat").resolve("gallery").resolve(owner.toString());
    }

    record Card(String id, String sat, long utc, int missingRows, int missingPixels) {}
    record GalleryPage(List<Card> cards, int page, int pages, int total) {}

    static List<Card> cards(MinecraftServer server, UUID owner) { return galleryPage(server, owner, 0).cards(); }

    /** Paged newest-first gallery listing: only JSON files on the requested page are parsed. */
    static GalleryPage galleryPage(MinecraftServer server, UUID owner, int page) {
        var p = gallery(server, owner);
        if (!Files.isDirectory(p)) return new GalleryPage(List.of(), 0, 1, 0);
        try (var list = Files.list(p)) {
            var files = list.filter(q -> isGalleryJson(q.getFileName().toString()))
                    .sorted(Comparator.comparingLong(Images::modified).reversed()).toList();
            int total = files.size(), ps = RecordingRules.pageSize();
            int pages = RecordingRules.pageCount(total, ps);
            int actual = RecordingRules.clampPage(page, total, ps);
            var cards = files.stream().skip((long) actual * ps).limit(ps)
                    .map(Images::read).filter(Objects::nonNull)
                    .map(x -> new Card(x.id, x.sat, x.utc, x.missingRows, x.missingPixels)).toList();
            return new GalleryPage(cards, actual, pages, total);
        } catch (IOException | RuntimeException e) {
            return new GalleryPage(List.of(), 0, 1, 0);
        }
    }

    static Product get(MinecraftServer server, UUID owner, String token) {
        try {
            return read(gallery(server, owner).resolve(UUID.fromString(token) + ".json"));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Product read(Path path) {
        try {
            if (Files.size(path) > MAX_STORED_JSON_BYTES) return null;
            var p = Protocol.JSON.fromJson(Files.readString(path), Product.class);
            return p != null && p.valid() ? p : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * Commits the gallery metadata JSON atomically. By default (gallery_keep=0) never deletes old images, so
     * gallery paging can reach every historical scan. If gallery_keep > 0, prunes only verified UUID-named files.
     */
    static boolean save(MinecraftServer server, UUID owner, Product product) {
        return saveToDir(gallery(server, owner), product, WxConfig.galleryKeep);
    }

    /** Pure filesystem commit (offline-testable): atomic tmp+move JSON and optional UUID-only retention pruning. */
    static boolean saveToDir(Path dir, Product product, int keep) {
        if (product == null || !product.valid() || dir == null) return false;
        try { UUID.fromString(product.id); } catch (IllegalArgumentException ex) { return false; }
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            Path path = dir.resolve(product.id + ".json");
            tmp = dir.resolve(product.id + ".json.tmp");
            Files.writeString(tmp, Protocol.JSON.toJson(product));
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
            if (keep > 0) pruneOld(dir, keep);
            return true;
        } catch (IOException | RuntimeException e) {
            if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            return false;
        }
    }

    /** True only for mod-owned UUID-named gallery metadata files (excludes notes.json and stray temp files). */
    static boolean isGalleryJson(String name) {
        if (name == null || name.length() != 41 || !name.endsWith(".json")) return false;
        try { UUID.fromString(name.substring(0, 36)); return true; } catch (IllegalArgumentException ex) { return false; }
    }

    private static void pruneOld(Path dir, int keep) {
        try (var ls = Files.list(dir)) {
            for (Path q : ls.filter(x -> isGalleryJson(x.getFileName().toString()))
                    .sorted(Comparator.comparingLong(Images::modified).reversed()).skip(keep).toList()) {
                String name = q.getFileName().toString();
                String base = name.substring(0, 36);
                Files.deleteIfExists(q);
                Files.deleteIfExists(dir.resolve(base + ".png"));
                Files.deleteIfExists(dir.resolve(base + "_gray.png"));
                Files.deleteIfExists(dir.resolve(base + "_ir.png"));
            }
        } catch (IOException | RuntimeException ignored) {}
    }

    private Images() {}
}
